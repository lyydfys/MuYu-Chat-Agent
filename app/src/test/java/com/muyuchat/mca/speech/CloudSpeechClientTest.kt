package com.muyuchat.mca.speech

import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 云端语音客户端的请求形状与错误分类。
 *
 * ## 为什么用假 HTTP 而不是 MockWebServer
 *
 * 本模块的测试依赖里没有 MockWebServer，也不该为一次单测新增网络依赖。这里在 OkHttp 的
 * `Interceptor` 层伪造响应：拦截器拿到的是**真正会被发出去的** `Request`（方法、URL、头、
 * 序列化后的 body），因此“请求方法/路径/头/字段”是逐字断言的，而不是对着我们自己的构造
 * 代码自证。拦截器还能直接抛 `IOException` 来模拟断网，不需要真的断网。
 *
 * ## 钉住的规则
 *
 * 1. 路径 = `{base}/audio/transcriptions` 与 `{base}/audio/speech`（OpenAI 兼容）；
 * 2. 头 = `Authorization: Bearer <key>`；
 * 3. 转写 body = multipart（`file`/`model`/`language`），朗读 body = JSON（含 `response_format=wav`）；
 * 4. 401/429/4xx/5xx/断网/响应解析各自可区分，且文案里带状态码与地址；
 * 5. 空音频/空文本在**发请求之前**就被拒绝。
 */
class CloudSpeechClientTest {

    private val baseUrl = "https://api.example.com/v1"
    private val apiKey = "sk-test-secret"

    // -------------------------------------------------------------------------------------------
    // 转写（POST /audio/transcriptions，multipart）
    // -------------------------------------------------------------------------------------------

    @Test
    fun `转写请求的方法路径鉴权头与 multipart 字段`() {
        val http = FakeCloudHttp { ok("""{"text":" 你好 "}""") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        val text = client.transcribe(wav(), language = "zh", model = "whisper-1")

        assertEquals("你好", text)
        assertEquals(1, http.requests.size)
        val request = http.requests.single()
        assertEquals("POST", request.method)
        assertEquals("$baseUrl/audio/transcriptions", request.url.toString())
        assertEquals("Bearer $apiKey", request.header("Authorization"))
        assertEquals("application/json", request.header("Accept"))
        assertTrue("必须是 multipart", request.body?.contentType()?.toString().orEmpty().startsWith("multipart/form-data"))

        val body = http.rawBodies.single()
        assertTrue("file 字段", body.contains("name=\"file\""))
        assertTrue("上传文件名固定", body.contains("filename=\"audio.wav\""))
        assertTrue("上传 part 的 Content-Type", body.contains("Content-Type: audio/wav"))
        assertTrue("model 字段", body.contains("name=\"model\""))
        assertTrue("model 值", body.contains("whisper-1"))
        assertTrue("language 字段", body.contains("name=\"language\""))
        assertTrue("language 值", body.contains("zh"))
        // 音频字节确实进了请求体：WAV 头里的 "RIFF" 标记只可能来自上传的 file part。
        assertTrue("音频字节必须进请求体", body.contains("RIFF"))
    }

    @Test
    fun `语言为 auto 时不发送 language 字段`() {
        val http = FakeCloudHttp { ok("""{"text":"hi"}""") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        client.transcribe(wav(), language = null, model = "whisper-1")

        val body = http.rawBodies.single()
        assertFalse("auto 必须不发送 language", body.contains("name=\"language\""))
    }

    @Test
    fun `空音频在发请求之前被拒绝`() {
        val http = FakeCloudHttp { ok("""{"text":"x"}""") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        listOf(ByteArray(0), ByteArray(10), WavPcm.encode(ByteArray(0))).forEach { payload ->
            try {
                client.transcribe(payload, language = "zh", model = "whisper-1")
                fail("空音频（${payload.size} 字节）必须被拒绝")
            } catch (expected: CloudSpeechException.EmptyInput) {
                assertTrue(expected.message.orEmpty().contains("input rejected"))
            }
        }
        assertTrue("拒绝时不得发出请求：${http.requests}", http.requests.isEmpty())
    }

    // -------------------------------------------------------------------------------------------
    // 朗读（POST /audio/speech，JSON）
    // -------------------------------------------------------------------------------------------

    @Test
    fun `朗读请求的方法路径头与 JSON 字段`() {
        val audio = WavPcm.encode(ByteArray(8) { 0x11.toByte() }, sampleRate = 24_000, channels = 1)
        val http = FakeCloudHttp { okBytes(audio) }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        val bytes = client.synthesize(text = "你好，世界", voice = "alloy", model = "tts-1")

        assertTrue("返回值应当是同一份音频字节", bytes.contentEquals(audio))
        val request = http.requests.single()
        assertEquals("POST", request.method)
        assertEquals("$baseUrl/audio/speech", request.url.toString())
        assertEquals("Bearer $apiKey", request.header("Authorization"))
        assertTrue(request.header("Content-Type").orEmpty().startsWith("application/json"))

        val body = http.rawBodies.single()
        assertTrue("model 字段", body.contains("\"model\":\"tts-1\""))
        assertTrue("input 字段", body.contains("\"input\":\"你好，世界\""))
        assertTrue("voice 字段", body.contains("\"voice\":\"alloy\""))
        // 回放侧只认 16-bit PCM WAV：协议里固定的 response_format 必须真的被发送。
        assertTrue("response_format=wav", body.contains("\"response_format\":\"wav\""))
    }

    @Test
    fun `空文本在发请求之前被拒绝`() {
        val http = FakeCloudHttp { okBytes(WavPcm.encode(ByteArray(2))) }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        listOf("", "   ", "\n\t").forEach { text ->
            try {
                client.synthesize(text, voice = "alloy", model = "tts-1")
                fail("空文本必须被拒绝")
            } catch (expected: CloudSpeechException.EmptyInput) {
                assertTrue(expected.message.orEmpty().contains("non-blank text"))
            }
        }
        assertTrue("拒绝时不得发出请求：${http.requests}", http.requests.isEmpty())
    }

    @Test
    fun `朗读返回非 wav 时按解析失败而不是静默播放`() {
        val http = FakeCloudHttp { okBytes(byteArrayOf(0x49, 0x44, 0x33, 0x04)) } // ID3 = mp3
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "alloy", model = "tts-1")
            fail("非 wav 响应必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            assertTrue("要说明要求 wav 返回：${expected.message}", expected.message.orEmpty().contains("wav"))
            assertTrue(expected.message.orEmpty().contains("$baseUrl/audio/speech"))
        }
    }

    @Test
    fun `朗读空响应体按解析失败`() {
        val http = FakeCloudHttp { okBytes(ByteArray(0)) }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "alloy", model = "tts-1")
            fail("空响应体必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            assertTrue(expected.message.orEmpty().contains("empty audio response body"))
        }
    }

    // -------------------------------------------------------------------------------------------
    // 错误分类
    // -------------------------------------------------------------------------------------------

    @Test
    fun `401 归为鉴权失败且文案可排查`() {
        val http = FakeCloudHttp { failure(status = 401, body = """{"error":{"message":"invalid api key"}}""") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = "zh", model = "whisper-1")
            fail("401 必须抛异常")
        } catch (expected: CloudSpeechException.Unauthorized) {
            assertEquals(401, expected.statusCode)
            assertEquals("$baseUrl/audio/transcriptions", expected.endpoint)
            val message = expected.message.orEmpty()
            assertTrue("文案要有状态码：$message", message.contains("401"))
            assertTrue("文案要有接口地址：$message", message.contains("$baseUrl/audio/transcriptions"))
            assertTrue("文案要有服务端摘要：$message", message.contains("invalid api key"))
            assertTrue("文案要说明查 Key：$message", message.contains("cloud API key"))
        }
    }

    @Test
    fun `403 也归为鉴权失败`() {
        val http = FakeCloudHttp { failure(status = 403, body = "forbidden") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "alloy", model = "tts-1")
            fail("403 必须抛异常")
        } catch (expected: CloudSpeechException.Unauthorized) {
            assertEquals(403, expected.statusCode)
        }
    }

    @Test
    fun `429 归为限流并带上 Retry-After`() {
        val http = FakeCloudHttp {
            failure(status = 429, body = """{"error":"rate limit exceeded"}""", retryAfter = "12")
        }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = null, model = "whisper-1")
            fail("429 必须抛异常")
        } catch (expected: CloudSpeechException.RateLimited) {
            assertEquals(429, expected.statusCode)
            assertEquals(12L, expected.retryAfterSeconds)
            val message = expected.message.orEmpty()
            assertTrue("文案要有状态码：$message", message.contains("429"))
            assertTrue("文案要有退避提示：$message", message.contains("retry after 12s"))
            assertTrue("文案要有服务端摘要：$message", message.contains("rate limit exceeded"))
        }
    }

    @Test
    fun `其余 4xx 归为请求错误`() {
        val http = FakeCloudHttp { failure(status = 404, body = "model not found") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "alloy", model = "no-such-model")
            fail("404 必须抛异常")
        } catch (expected: CloudSpeechException.ClientError) {
            assertEquals(404, expected.statusCode)
            assertTrue(expected.message.orEmpty().contains("model not found"))
        }
    }

    @Test
    fun `5xx 归为服务端错误`() {
        val http = FakeCloudHttp { failure(status = 503, body = "upstream unavailable") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = "zh", model = "whisper-1")
            fail("503 必须抛异常")
        } catch (expected: CloudSpeechException.ServerError) {
            assertEquals(503, expected.statusCode)
            assertTrue(expected.message.orEmpty().contains("upstream unavailable"))
        }
    }

    @Test
    fun `断网归为网络失败而不是解析失败`() {
        val http = FakeCloudHttp { throw IOException("Software caused connection abort") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = "zh", model = "whisper-1")
            fail("断网必须抛异常")
        } catch (expected: CloudSpeechException.Network) {
            val message = expected.message.orEmpty()
            assertTrue("文案要有接口地址：$message", message.contains("$baseUrl/audio/transcriptions"))
            assertTrue("文案要有底层原因：$message", message.contains("Software caused connection abort"))
            assertTrue(expected.cause is IOException)
        }
    }

    @Test
    fun `转写响应缺少 text 字段归为解析失败`() {
        val http = FakeCloudHttp { ok("""{"result":"你好"}""") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = "zh", model = "whisper-1")
            fail("缺少 text 字段必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            assertTrue(expected.message.orEmpty().contains("\"text\""))
        }
    }

    @Test
    fun `转写响应不是 JSON 归为解析失败`() {
        val http = FakeCloudHttp { ok("<html>login required</html>") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = "zh", model = "whisper-1")
            fail("非 JSON 响应必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            assertTrue(expected.message.orEmpty().contains("not a JSON object"))
        }
    }

    @Test
    fun `转写返回空文本是合法结果而不是异常`() {
        val http = FakeCloudHttp { ok("""{"text":"   "}""") }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        assertEquals("", client.transcribe(wav(), language = "zh", model = "whisper-1"))
    }

    @Test
    fun `错误文案不回显 API Key`() {
        // 网关常见做法：错误体里把收到的 Authorization 原样回显。日志/界面都不能看到 Key。
        val http = FakeCloudHttp {
            failure(status = 401, body = """{"error":"bad key: Bearer $apiKey"}""")
        }
        val client = OkHttpCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = "zh", model = "whisper-1")
            fail("401 必须抛异常")
        } catch (expected: CloudSpeechException.Unauthorized) {
            val message = expected.message.orEmpty()
            assertFalse("错误文案不得包含 API Key：$message", message.contains(apiKey))
            assertTrue("但必须保留脱敏标记：$message", message.contains(OkHttpCloudSpeechClient.MASKED_CREDENTIAL))
        }
    }

    @Test
    fun `生产 HTTP 客户端的超时不超过 60 秒`() {
        val client = OkHttpCloudSpeechClient.defaultCloudSpeechHttpClient()
        assertEquals(60_000, client.callTimeoutMillis)
        assertEquals(60_000, client.readTimeoutMillis)
        assertEquals(60_000, client.writeTimeoutMillis)
        assertEquals(15_000, client.connectTimeoutMillis)
    }

    // -------------------------------------------------------------------------------------------
    // 假 HTTP 基础设施
    // -------------------------------------------------------------------------------------------

    private fun wav(): ByteArray =
        WavPcm.encode(ByteArray(64) { index -> index.toByte() })

    /** 记录每一次真正被发出的请求（含序列化后的请求体），并把响应伪造成给定的那一份。 */
    private class FakeCloudHttp(private val reply: (Request) -> Response) {

        val requests: MutableList<Request> = mutableListOf()
        val rawBodies: MutableList<String> = mutableListOf()

        val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requests += request
                val buffer = Buffer()
                request.body?.writeTo(buffer)
                rawBodies += buffer.readUtf8()
                reply(request)
            }
            .build()
    }

    private fun ok(body: String): Response = okBytes(body.toByteArray(Charsets.UTF_8), "application/json")

    private fun okBytes(bytes: ByteArray, contentType: String = "audio/wav"): Response =
        Response.Builder()
            .request(Request.Builder().url("$baseUrl/audio/transcriptions").build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(bytes.toResponseBody(contentType.toMediaType()))
            .build()

    private fun failure(status: Int, body: String, retryAfter: String? = null): Response {
        val builder = Response.Builder()
            .request(Request.Builder().url("$baseUrl/audio/transcriptions").build())
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("Failure")
            .body(body.toResponseBody("application/json".toMediaType()))
        if (retryAfter != null) builder.header("Retry-After", retryAfter)
        return builder.build()
    }
}
