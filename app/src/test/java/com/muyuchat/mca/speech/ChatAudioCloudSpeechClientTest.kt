package com.muyuchat.mca.speech

import java.io.IOException
import java.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 对话接口风格（`POST {base}/chat/completions`）的请求形状、响应解析与错误透出。
 *
 * ## 固定样本，不含任何真实凭据
 *
 * Base URL 用 `https://gateway.example.com/v1`（示例地址），Key 用 `sk-test-secret` 这种假值；
 * 音频由 [WavPcm.encode] 现场生成。测试不读取用户的任何配置，也不发真实请求。
 *
 * ## 为什么仍然用假 HTTP 拦截器
 *
 * 与 `CloudSpeechClientTest` 同一套做法：拦截器拿到的是**真正会被发出去的** `Request`（方法、
 * URL、头、序列化后的 body），因此请求形状是逐字段断言的，而不是对着构造代码自证。对话接口的
 * 形状尤其关键——`messages[].role`、`input_audio` 内容块、`modalities` 与 `audio.format` 任何
 * 一处变了，服务端都会 400/404，而验收设备当前不在 adb 上，无法靠真机发现。
 */
class ChatAudioCloudSpeechClientTest {

    private val baseUrl = "https://gateway.example.com/v1"
    private val apiKey = "sk-test-secret"

    // -------------------------------------------------------------------------------------------
    // ASR
    // -------------------------------------------------------------------------------------------

    @Test
    fun `识别请求是 chat completions 且音频以 input_audio 内容块上传`() {
        val wav = wav()
        val http = FakeChatHttp {
            ok(
                JSONObject()
                    .put(
                        "choices",
                        JSONArray().put(
                            JSONObject().put(
                                "message",
                                JSONObject().put("content", "开放时间早上九点至下午五点")
                            )
                        )
                    )
                    .toString()
            )
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        val text = client.transcribe(wav, language = "zh", model = "audio-asr")

        assertEquals("开放时间早上九点至下午五点", text)
        val request = http.requests.single()
        assertEquals("POST", request.method)
        assertEquals("$baseUrl/chat/completions", request.url.toString())
        assertEquals("Bearer $apiKey", request.header("Authorization"))
        assertEquals("application/json", request.header("Accept"))
        assertTrue(
            "请求体必须是 JSON",
            request.body?.contentType()?.toString().orEmpty().startsWith("application/json")
        )

        val body = JSONObject(http.rawBodies.single())
        assertEquals("audio-asr", body.getString("model"))
        // 对话接口的识别没有语言字段：多送一个服务端不认识的字段只会在严格网关上失败。
        assertFalse("不能发送 language 字段", body.has("language"))

        val messages = body.getJSONArray("messages")
        assertEquals(1, messages.length())
        val message = messages.getJSONObject(0)
        assertEquals("user", message.getString("role"))
        val content = message.getJSONArray("content")
        assertEquals(
            "本轮只需要一个音频内容块",
            listOf("input_audio"),
            (0 until content.length()).map { content.getJSONObject(it).getString("type") }
        )
        val audio = content.getJSONObject(0).getJSONObject("input_audio")
        assertEquals("wav", audio.getString("format"))
        // base64 必须可解码，且解出来的就是那段 WAV（RIFF 头只可能来自上传的音频）。
        val decoded = Base64.getDecoder().decode(audio.getString("data"))
        assertTrue("上传的音频应就是这段 WAV", decoded.contentEquals(wav))
        assertEquals("RIFF", String(decoded.copyOfRange(0, 4), Charsets.US_ASCII))
    }

    @Test
    fun `识别响应文本为空是合法结果不是异常`() {
        val http = FakeChatHttp {
            ok("""{"choices":[{"message":{"content":"   "}}]}""")
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        assertEquals("", client.transcribe(wav(), language = null, model = "audio-asr"))
    }

    @Test
    fun `识别响应内容是分段数组时拼接文本`() {
        val http = FakeChatHttp {
            ok(
                """{"choices":[{"message":{"content":[
                    {"type":"text","text":"你好"},
                    {"type":"text","text":"，世界"}]}}]}""".trimIndent()
            )
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        assertEquals("你好，世界", client.transcribe(wav(), language = null, model = "audio-asr"))
    }

    @Test
    fun `识别响应 choices 为空归为解析失败`() {
        val http = FakeChatHttp { ok("""{"choices":[]}""") }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = null, model = "audio-asr")
            fail("空 choices 必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            assertTrue("要说明缺 choices：${expected.message}", expected.message.orEmpty().contains("choices"))
            assertTrue(expected.message.orEmpty().contains("$baseUrl/chat/completions"))
        }
    }

    @Test
    fun `识别响应缺少 choices 字段归为解析失败`() {
        val http = FakeChatHttp { ok("""{"result":"你好"}""") }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = null, model = "audio-asr")
            fail("缺 choices 必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            assertTrue(expected.message.orEmpty().contains("choices"))
        }
    }

    @Test
    fun `200 却返回 error 对象时不能当成功也不能当没识别到`() {
        val http = FakeChatHttp {
            ok("""{"error":{"message":"insufficient quota: please top up"}}""")
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = null, model = "audio-asr")
            fail("200 + error 对象必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            val message = expected.message.orEmpty()
            assertTrue("服务端原因必须透出：$message", message.contains("insufficient quota"))
            assertTrue("要说明这是 200 里的 error：$message", message.contains("error object"))
        }
    }

    @Test
    fun `200 响应里 error 为 null 时按成功处理`() {
        // 有的实现用 `"error": null` 表示“没有错误”；把它当失败会让正常识别也被回落。
        val http = FakeChatHttp {
            ok("""{"error":null,"choices":[{"message":{"content":"你好"}}]}""")
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        assertEquals("你好", client.transcribe(wav(), language = null, model = "audio-asr"))
    }

    @Test
    fun `空音频在发请求之前被拒绝`() {
        val http = FakeChatHttp { ok("""{"choices":[]}""") }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        listOf(ByteArray(0), ByteArray(10), WavPcm.encode(ByteArray(0))).forEach { payload ->
            try {
                client.transcribe(payload, language = null, model = "audio-asr")
                fail("空音频（${payload.size} 字节）必须被拒绝")
            } catch (expected: CloudSpeechException.EmptyInput) {
                assertTrue(expected.message.orEmpty().contains("input rejected"))
            }
        }
        assertTrue("拒绝时不得发出请求：${http.requests}", http.requests.isEmpty())
    }

    // -------------------------------------------------------------------------------------------
    // TTS
    // -------------------------------------------------------------------------------------------

    @Test
    fun `朗读请求带 assistant 消息且形状与实测一致`() {
        val audioBytes = WavPcm.encode(
            ByteArray(16) { index -> index.toByte() },
            sampleRate = 24_000,
            channels = 1
        )
        val http = FakeChatHttp { ok(ttsResponse(audioBytes)) }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        val bytes = client.synthesize(text = "开放时间早上九点至下午五点", voice = "voice-a", model = "audio-tts")

        assertTrue("返回值应当是解出来的同一份音频", bytes.contentEquals(audioBytes))
        val request = http.requests.single()
        assertEquals("POST", request.method)
        assertEquals("$baseUrl/chat/completions", request.url.toString())
        assertEquals("Bearer $apiKey", request.header("Authorization"))

        val body = JSONObject(http.rawBodies.single())
        assertEquals("audio-tts", body.getString("model"))
        assertEquals(
            listOf("text", "audio"),
            body.getJSONArray("modalities").let { array -> (0 until array.length()).map { array.getString(it) } }
        )
        val audio = body.getJSONObject("audio")
        assertEquals("voice-a", audio.getString("voice"))
        assertEquals("wav", audio.getString("format"))

        // 硬约束：messages 必须含 assistant 角色，且内容就是待朗读文本；缺了它服务端返回 400。
        val messages = body.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("user", messages.getJSONObject(0).getString("role"))
        assertEquals("assistant", messages.getJSONObject(1).getString("role"))
        assertEquals(
            "开放时间早上九点至下午五点",
            messages.getJSONObject(1).getString("content")
        )
        assertTrue(
            "user 消息是朗读指令，不能把正文放错位置",
            messages.getJSONObject(0).getString("content").isNotBlank()
        )
    }

    @Test
    fun `朗读响应 audio 为 null 时明确报错而不是静默`() {
        val http = FakeChatHttp {
            ok("""{"choices":[{"message":{"audio":null,"content":"done"}}]}""")
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "voice-a", model = "audio-tts")
            fail("audio 为 null 必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            val message = expected.message.orEmpty()
            assertTrue("要说明缺 audio：$message", message.contains("audio"))
            assertTrue(
                "要说明这是对话接口风格的 TTS：$message",
                message.contains("chat-style TTS")
            )
        }
    }

    @Test
    fun `朗读响应 audio data 为空时明确报错`() {
        val http = FakeChatHttp {
            ok("""{"choices":[{"message":{"audio":{"data":""}}}]}""")
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "voice-a", model = "audio-tts")
            fail("audio.data 为空必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            assertTrue(
                "要说明 data 为空：${expected.message}",
                expected.message.orEmpty().contains("audio.data is empty")
            )
        }
    }

    @Test
    fun `朗读响应 audio data 不是合法 base64 时报解析失败`() {
        val http = FakeChatHttp {
            ok("""{"choices":[{"message":{"audio":{"data":"!!!not-base64!!!"}}}]}""")
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "voice-a", model = "audio-tts")
            fail("非法 base64 必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            assertTrue(expected.message.orEmpty().contains("base64"))
        }
    }

    @Test
    fun `朗读响应音频不是 wav 时按解析失败而不是静默播放`() {
        // mp3 的 ID3 标记：Base64 合法、解码成功，但不是 AudioTrack 能直接写的 PCM WAV。
        val mp3 = byteArrayOf(0x49, 0x44, 0x33, 0x04, 0x00, 0x00)
        val http = FakeChatHttp {
            ok(
                JSONObject()
                    .put(
                        "choices",
                        JSONArray().put(
                            JSONObject().put(
                                "message",
                                JSONObject().put(
                                    "audio",
                                    JSONObject().put(
                                        "data",
                                        Base64.getEncoder().encodeToString(mp3)
                                    )
                                )
                            )
                        )
                    )
                    .toString()
            )
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "voice-a", model = "audio-tts")
            fail("非 WAV 音频必须被拒绝")
        } catch (expected: CloudSpeechException.ResponseParse) {
            val message = expected.message.orEmpty()
            assertTrue("要说明要求 wav：$message", message.contains("wav"))
            assertTrue(message.contains("$baseUrl/chat/completions"))
        }
    }

    @Test
    fun `朗读返回的 wav 能解析出真实采样率供 AudioTrack 播放`() {
        val audioBytes = WavPcm.encode(
            ByteArray(32) { index -> index.toByte() },
            sampleRate = 24_000,
            channels = 1
        )
        val http = FakeChatHttp { ok(ttsResponse(audioBytes)) }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        val bytes = client.synthesize("你好", voice = "voice-a", model = "audio-tts")

        // base64 解码后必须真的是一段 RIFF/WAVE；否则 AudioTrack 无从拿到采样率。
        assertEquals("RIFF", String(bytes.copyOfRange(0, 4), Charsets.US_ASCII))
        val info = WavPcm.infoOf(bytes)
        assertEquals(24_000, info?.sampleRate)
        assertEquals(1, info?.channelCount)
        assertTrue(info!!.dataLength > 0)
    }

    @Test
    fun `空文本在发请求之前被拒绝`() {
        val http = FakeChatHttp { ok(ttsResponse(wav())) }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        listOf("", "   ", "\n\t").forEach { text ->
            try {
                client.synthesize(text, voice = "voice-a", model = "audio-tts")
                fail("空文本必须被拒绝")
            } catch (expected: CloudSpeechException.EmptyInput) {
                assertTrue(expected.message.orEmpty().contains("non-blank text"))
            }
        }
        assertTrue("拒绝时不得发出请求：${http.requests}", http.requests.isEmpty())
    }

    // -------------------------------------------------------------------------------------------
    // 错误分类与透出
    // -------------------------------------------------------------------------------------------

    @Test
    fun `400 的未知音色错误把可用音色清单透出来`() {
        // 渠道在音色不被接受时返回 400，并在 message 里列出可用音色；文案必须原样透出。
        val detail = "Unknown voice: alloy. Available voices: [voice-a, 冰糖, 茉莉, 苏打, " +
            "白桦, Mia, Chloe, Milo, Dean]"
        val http = FakeChatHttp {
            failure(
                status = 400,
                body = JSONObject().put("error", JSONObject().put("message", detail)).toString()
            )
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "alloy", model = "audio-tts")
            fail("400 必须抛异常")
        } catch (expected: CloudSpeechException.ClientError) {
            assertEquals(400, expected.statusCode)
            assertEquals("$baseUrl/chat/completions", expected.endpoint)
            val message = expected.message.orEmpty()
            assertTrue("必须透出服务端原因：$message", message.contains("Unknown voice: alloy"))
            assertTrue("必须能直接看到可用音色清单：$message", message.contains("Available voices"))
            assertTrue(message.contains("冰糖"))
            assertTrue("文案要有状态码：$message", message.contains("400"))
        }
    }

    @Test
    fun `401 归为鉴权失败且文案可排查`() {
        val http = FakeChatHttp {
            failure(status = 401, body = """{"error":{"message":"invalid api key"}}""")
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = null, model = "audio-asr")
            fail("401 必须抛异常")
        } catch (expected: CloudSpeechException.Unauthorized) {
            assertEquals(401, expected.statusCode)
            val message = expected.message.orEmpty()
            assertTrue(message.contains("401"))
            assertTrue(message.contains("$baseUrl/chat/completions"))
            assertTrue(message.contains("invalid api key"))
            assertTrue(message.contains("cloud API key"))
        }
    }

    @Test
    fun `429 归为限流并带上 Retry-After`() {
        val http = FakeChatHttp {
            failure(status = 429, body = """{"error":{"message":"rate limit exceeded"}}""", retryAfter = "7")
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "voice-a", model = "audio-tts")
            fail("429 必须抛异常")
        } catch (expected: CloudSpeechException.RateLimited) {
            assertEquals(429, expected.statusCode)
            assertEquals(7L, expected.retryAfterSeconds)
            assertTrue(expected.message.orEmpty().contains("rate limit exceeded"))
        }
    }

    @Test
    fun `5xx 归为服务端错误`() {
        val http = FakeChatHttp { failure(status = 503, body = "upstream unavailable") }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = null, model = "audio-asr")
            fail("503 必须抛异常")
        } catch (expected: CloudSpeechException.ServerError) {
            assertEquals(503, expected.statusCode)
            assertTrue(expected.message.orEmpty().contains("upstream unavailable"))
        }
    }

    @Test
    fun `断网归为网络失败而不是解析失败`() {
        val http = FakeChatHttp { throw IOException("Software caused connection abort") }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.synthesize("你好", voice = "voice-a", model = "audio-tts")
            fail("断网必须抛异常")
        } catch (expected: CloudSpeechException.Network) {
            val message = expected.message.orEmpty()
            assertTrue(message.contains("$baseUrl/chat/completions"))
            assertTrue(message.contains("Software caused connection abort"))
            assertTrue(expected.cause is IOException)
        }
    }

    @Test
    fun `错误文案不回显 API Key`() {
        // 网关可能在错误体里把收到的 Authorization 原样回显；日志与界面都不能看到 Key。
        val http = FakeChatHttp {
            failure(status = 401, body = """{"error":{"message":"bad key: Bearer $apiKey"}}""")
        }
        val client = ChatAudioCloudSpeechClient(baseUrl, apiKey, http.client)

        try {
            client.transcribe(wav(), language = null, model = "audio-asr")
            fail("401 必须抛异常")
        } catch (expected: CloudSpeechException.Unauthorized) {
            val message = expected.message.orEmpty()
            assertFalse("错误文案不得包含 API Key：$message", message.contains(apiKey))
            assertTrue(
                "但必须保留脱敏标记：$message",
                message.contains(OkHttpCloudSpeechClient.MASKED_CREDENTIAL)
            )
        }
    }

    @Test
    fun `生产客户端的超时与 OpenAI 线路同一组硬约束`() {
        // 两套协议必须共用同一个 OkHttpClient 工厂：一次朗读卡住不能超过一分钟。
        val client = OkHttpCloudSpeechClient.defaultCloudSpeechHttpClient()
        assertEquals(60_000, client.callTimeoutMillis)
        assertEquals(15_000, client.connectTimeoutMillis)
        assertEquals(client, OkHttpCloudSpeechClient.defaultCloudSpeechHttpClient())
    }

    // -------------------------------------------------------------------------------------------
    // 假 HTTP 基础设施
    // -------------------------------------------------------------------------------------------

    private fun wav(sampleRate: Int = 16_000): ByteArray =
        WavPcm.encode(ByteArray(64) { index -> index.toByte() }, sampleRate = sampleRate, channels = 1)

    /** 一个形状合法的对话接口 TTS 200 响应（base64 WAV 放在 `choices[0].message.audio.data`）。 */
    private fun ttsResponse(wavBytes: ByteArray): String =
        JSONObject()
            .put(
                "choices",
                JSONArray().put(
                    JSONObject().put(
                        "message",
                        JSONObject().put(
                            "audio",
                            JSONObject()
                                .put("data", Base64.getEncoder().encodeToString(wavBytes))
                                .put("format", "wav")
                        )
                    )
                )
            )
            .toString()

    /** 记录每一次真正被发出的请求（含序列化后的请求体），并把响应伪造成给定的那一份。 */
    private class FakeChatHttp(private val reply: (Request) -> Response) {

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

    private fun ok(body: String): Response =
        okBytes(body.toByteArray(Charsets.UTF_8))

    private fun okBytes(bytes: ByteArray): Response =
        Response.Builder()
            .request(Request.Builder().url("$baseUrl/chat/completions").build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(bytes.toResponseBody("application/json".toMediaType()))
            .build()

    private fun failure(status: Int, body: String, retryAfter: String? = null): Response {
        val builder = Response.Builder()
            .request(Request.Builder().url("$baseUrl/chat/completions").build())
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("Failure")
            .body(body.toResponseBody("application/json".toMediaType()))
        if (retryAfter != null) builder.header("Retry-After", retryAfter)
        return builder.build()
    }
}
