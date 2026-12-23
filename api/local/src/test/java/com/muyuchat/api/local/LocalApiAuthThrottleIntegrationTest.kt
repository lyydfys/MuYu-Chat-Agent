package com.muyuchat.api.local

import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end coverage for the Local API authentication throttle.
 *
 * [LocalApiAuthThrottleTest] proves the pure policy; these cases prove the HTTP transport actually
 * calls it. Before the fix the transport threw 401 while parsing headers and the handler's throttle
 * branch was unreachable, so every wrong guess was free and the block never engaged.
 */
class LocalApiAuthThrottleIntegrationTest {

    @Test
    fun `repeated wrong keys trip the throttle and block even a correct key`() {
        withServer { port ->
            repeat(LocalApiAuthThrottle.MAX_FAILURES) { index ->
                val response = rawHttp(port, getWithBearer("/v1/mca/device", "wrong-$index"))
                assertTrue("attempt ${index + 1} must be a 401", response.startsWith("HTTP/1.1 401 Unauthorized"))
                assertTrue(response.contains("\"code\":\"unauthorized\""))
            }

            val blocked = rawHttp(port, getWithBearer("/v1/mca/device", "secret"))
            assertTrue(
                "the address must be blocked after the failure budget: $blocked",
                blocked.startsWith("HTTP/1.1 429 Too Many Requests")
            )
            assertTrue(blocked.contains("\"code\":\"too_many_requests\""))
            assertTrue(blocked.contains("Retry-After:"))
            assertTrue(blocked.contains("X-Retry-After-Ms:"))

            val health = rawHttp(port, "GET /health HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
            assertTrue("public health must stay available during a block", health.startsWith("HTTP/1.1 200 OK"))
        }
    }

    @Test
    fun `a successful authentication clears the failure streak`() {
        withServer { port ->
            repeat(LocalApiAuthThrottle.MAX_FAILURES - 1) { index ->
                assertTrue(
                    rawHttp(port, getWithBearer("/v1/mca/device", "wrong-$index"))
                        .startsWith("HTTP/1.1 401 Unauthorized")
                )
            }
            val success = rawHttp(port, getWithBearer("/v1/mca/device", "secret"))
            assertTrue("a valid key below the limit must still work: $success", success.startsWith("HTTP/1.1 200 OK"))

            repeat(LocalApiAuthThrottle.MAX_FAILURES) { index ->
                assertTrue(
                    "after reset, attempt ${index + 1} must only be a 401",
                    rawHttp(port, getWithBearer("/v1/mca/device", "wrong-again-$index"))
                        .startsWith("HTTP/1.1 401 Unauthorized")
                )
            }
            assertTrue(
                rawHttp(port, getWithBearer("/v1/mca/device", "secret"))
                    .startsWith("HTTP/1.1 429 Too Many Requests")
            )
        }
    }

    @Test
    fun `a2a rpc authentication failures use the same throttle`() {
        withServer(a2aEnabled = true) { port ->
            val body = """{"jsonrpc":"2.0","id":1,"method":"SendMessage","params":{}}"""
            repeat(LocalApiAuthThrottle.MAX_FAILURES) { index ->
                val response = rawHttp(port, a2aPost("wrong-$index", body))
                assertTrue("A2A attempt ${index + 1} must be a 401", response.startsWith("HTTP/1.1 401 Unauthorized"))
            }

            val blocked = rawHttp(port, a2aPost("secret", body))
            assertTrue(
                "A2A RPC must not bypass the shared auth throttle: $blocked",
                blocked.startsWith("HTTP/1.1 429 Too Many Requests")
            )
        }
    }

    @Test
    fun `concurrent wrong keys cannot spend more than the shared failure budget`() {
        val workers = 12
        withServer { port ->
            val pool = Executors.newFixedThreadPool(workers)
            val start = CountDownLatch(1)
            try {
                val futures = (0 until workers).map { index ->
                    pool.submit<String> {
                        start.await(5, TimeUnit.SECONDS)
                        rawHttp(port, getWithBearer("/v1/mca/device", "wrong-$index"))
                    }
                }
                start.countDown()
                val responses = futures.map { it.get(15, TimeUnit.SECONDS) }
                val unauthorized = responses.count { it.startsWith("HTTP/1.1 401 Unauthorized") }
                val blocked = responses.count { it.startsWith("HTTP/1.1 429 Too Many Requests") }

                assertEquals(
                    "exactly the configured budget may reach credential verification",
                    LocalApiAuthThrottle.MAX_FAILURES,
                    unauthorized
                )
                assertEquals(workers - LocalApiAuthThrottle.MAX_FAILURES, blocked)
            } finally {
                pool.shutdownNow()
            }
        }
    }

    private fun withServer(
        apiKey: String = "secret",
        a2aEnabled: Boolean = false,
        block: (Int) -> Unit
    ) {
        val port = ServerSocket(0).use { it.localPort }
        val server = McaLoopbackServer(
            port = port,
            bindHost = "127.0.0.1",
            apiKey = apiKey,
            a2aEnabled = a2aEnabled
        )
        try {
            server.start()
            block(port)
        } finally {
            server.shutdown()
        }
    }

    private fun getWithBearer(path: String, key: String): String =
        "GET $path HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\n" +
            "Authorization: Bearer $key\r\n\r\n"

    private fun a2aPost(key: String, body: String): String =
        "POST /a2a HTTP/1.1\r\n" +
            "Host: 127.0.0.1\r\n" +
            "Authorization: Bearer $key\r\n" +
            "A2A-Version: 1.0\r\n" +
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
