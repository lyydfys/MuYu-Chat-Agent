package com.muyuchat.mca

import com.muyuchat.api.local.McaLoopbackServer
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exercise the installed API providers on the existing load after the timed UI trial.
 * The listener and credential are test-local. No app settings or runtime bindings change.
 */
internal object Qwen4LoopbackSmoke {
    fun checkLoadedModel(modelId: String, readStats: () -> JSONObject): JSONObject {
        val before = readStats()
        val initial = before.getLong("generationSequence")
        check(!before.getBoolean("generationActive"))
        val host = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, host).use { it.localPort }
        val bearer = UUID.randomUUID().toString()
        val server = McaLoopbackServer(port = port, bindHost = "127.0.0.1", apiKey = bearer)
        val endpoint = URL("http://127.0.0.1:$port/v1/chat/completions")
        val body = JSONObject().put("model", modelId)
            .put("messages", JSONArray().put(JSONObject().put("role", "user")
                .put("content", "请只回复一个字：好")))
            .put("stream", false).put("enable_thinking", false).put("max_tokens", 32)
            .toString().toByteArray()
        try {
            server.start()
            check(server.isRunning)
            request(endpoint, body, null)
            check(readStats().getLong("generationSequence") == initial)
            val response = requireNotNull(request(endpoint, body, bearer))
            val choice = response.getJSONArray("choices").getJSONObject(0)
            val message = choice.getJSONObject("message")
            check(message.getString("role") == "assistant" && message.getString("content").isNotBlank())
            check(response.getString("object") == "chat.completion" && choice.getString("finish_reason") == "stop")
            val trace = response.getJSONObject("mca_trace")
            val after = readStats()
            val current = after.getLong("generationSequence")
            check(trace.getString("requestId") == response.getString("id") && response.getString("id").isNotBlank())
            check(current > initial && trace.getLong("generationSequence") == current)
            check(before.getLong("loadGeneration") == after.getLong("loadGeneration"))
            check(before.getString("modelPath") == after.getString("modelPath"))
            val tokens = response.getJSONObject("usage").getInt("completion_tokens")
            check(tokens in 1..32 && tokens == after.getInt("completionTokens"))
            check(!after.getBoolean("generationActive") && after.getString("generationStopReason") == "normal_finished")
            val htp = after.getJSONObject("htpExecutionEvidence")
            val batches = htp.getLong("batchesCompleted")
            check(htp.getBoolean("available") && batches > 0 && batches == htp.getLong("batchesSubmitted"))
            return JSONObject().put("unauthenticated", 401).put("authenticated", 200)
                .put("previousSequence", initial).put("generationSequence", current)
                .put("sameLoad", true).put("nonempty", true).put("completionTokens", tokens)
                .put("htpBatches", batches).put("terminal", after.getString("generationStopReason"))
        } finally {
            server.stop()
            check(!server.isRunning)
        }
    }

    private fun request(url: URL, body: ByteArray, bearer: String?): JSONObject? {
        val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 120_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Connection", "close")
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            check(status == if (bearer == null) 401 else 200) { "API smoke returned HTTP $status" }
            if (bearer == null) {
                connection.errorStream?.close()
                return null
            }
            return connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }
}
