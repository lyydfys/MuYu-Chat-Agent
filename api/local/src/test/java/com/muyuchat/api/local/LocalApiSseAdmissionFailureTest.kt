package com.muyuchat.api.local

import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chat SSE route writes its 200 headers before collecting the cold execution flow. An
 * admission conflict can therefore surface only when collection starts; the response must still
 * close with an explicit error frame and [DONE] rather than a truncated 200 stream.
 */
class LocalApiSseAdmissionFailureTest {

    @Test
    fun `cold flow admission failure after sse headers closes with error frame and done`() {
        val port = ServerSocket(0).use { it.localPort }
        val server = McaLoopbackServer(port = port, bindHost = "127.0.0.1", apiKey = "secret")
        try {
            LocalApiRuntime.streamChatWithContextProvider = { _, _ ->
                flow {
                    throw IllegalStateException(
                        "generation_in_progress: Another chat generation is already active."
                    )
                }
            }
            LocalApiRuntime.stopGenerationProvider = {}
            LocalApiRuntime.stopGenerationIfRequestActiveProvider = { false }
            server.start()

            val body = """{"model":"active-model","messages":[{"role":"user","content":"hi"}],"stream":true}"""
            val response = rawHttp(port, chatPost(body))

            assertTrue(response.startsWith("HTTP/1.1 200 OK"))
            assertTrue(
                "the SSE response must include an explicit error frame: $response",
                response.contains("generation_failed")
            )
            assertTrue(response.contains("generation_in_progress"))
            assertTrue(
                "the SSE response must end with the protocol terminator",
                response.contains("data: [DONE]")
            )
        } finally {
            server.shutdown()
            LocalApiRuntime.streamChatWithContextProvider = null
            LocalApiRuntime.stopGenerationProvider = null
            LocalApiRuntime.stopGenerationIfRequestActiveProvider = null
        }
    }

    private fun chatPost(body: String): String =
        "POST /v1/chat/completions HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\n" +
            "Authorization: Bearer secret\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n\r\n" +
            body

    private fun rawHttp(port: Int, request: String): String {
        Socket("127.0.0.1", port).use { socket ->
            socket.getOutputStream().write(request.toByteArray(Charsets.UTF_8))
            socket.getOutputStream().flush()
            socket.shutdownOutput()
            return socket.getInputStream().readBytes().toString(Charsets.UTF_8)
        }
    }
}
