package com.muyuchat.mca.speech

import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「获取音色」的发现顺序、宽容解析、识别规则与失败分类（SP-CLOUD-GEN）。
 *
 * ## 固定样本，不含任何真实凭据
 *
 * Base URL 用 `https://gateway.example.com/v1`，Key 用 `sk-test-secret` 这种假值；所有响应都由
 * 拦截器伪造，测试不发真实请求、也不读用户配置。
 *
 * ## 为什么必须钉住这些
 *
 * 「获取音色」把**渠道说什么**直接显示给用户：拿到了哪些音色、用了哪条路径、或者“这个渠道
 * 根本没有清单接口”。因此这里逐项验证：三条路径的尝试顺序、各形状的成功解析、404 全失败归为
 * `Unsupported`（绝不伪造清单）、401/网络/解析失败各自可区分，以及“失败文案只含状态码与路径，
 * 不含 API Key、不含响应体”。
 */
class CloudVoiceCatalogLoaderTest {

    private val baseUrl = "https://gateway.example.com/v1"
    private val apiKey = "sk-test-secret"

    // -------------------------------------------------------------------------------------------
    // 三条路径各自成功
    // -------------------------------------------------------------------------------------------

    @Test
    fun `音频接口的 voices 路径成功解析字符串数组`() {
        val http = FakeCatalogHttp { request ->
            when (request.url.encodedPath) {
                "/v1/audio/voices" -> ok(request, """["alloy","nova"]""")
                else -> status(request, 404)
            }
        }
        val result = loader(http).load(baseUrl, apiKey)

        assertTrue("应成功：$result", result is VoiceCatalogResult.Success)
        result as VoiceCatalogResult.Success
        assertEquals(listOf("alloy", "nova"), result.voices)
        assertEquals(VoiceCatalogSource.AUDIO_VOICES, result.source)
        // 第一条路径就成功：不应再打后面两条。
        assertEquals(listOf("/v1/audio/voices"), http.requests.map { it.url.encodedPath })
    }

    @Test
    fun `voices 路径成功解析 data 包裹的对象数组`() {
        val http = FakeCatalogHttp { request ->
            when (request.url.encodedPath) {
                "/v1/audio/voices" -> status(request, 404)
                "/v1/voices" -> ok(
                    request,
                    """{"data":[{"id":"v1","name":"Narrator"},{"voice":"v2"}]}"""
                )

                else -> status(request, 404)
            }
        }
        val result = loader(http).load(baseUrl, apiKey)

        result as VoiceCatalogResult.Success
        // id 优先于 name，其次是 voice：同一元素只产出一个 id。
        assertEquals(listOf("v1", "v2"), result.voices)
        assertEquals(VoiceCatalogSource.VOICES, result.source)
        assertEquals(
            listOf("/v1/audio/voices", "/v1/voices"),
            http.requests.map { it.url.encodedPath }
        )
    }

    @Test
    fun `models 路径只挑出像音色的条目`() {
        val http = FakeCatalogHttp { request ->
            when (request.url.encodedPath) {
                "/v1/audio/voices" -> status(request, 404)
                "/v1/voices" -> status(request, 501)
                "/v1/models" -> ok(
                    request,
                    """
                    {"data":[
                      {"id":"tts-1","object":"model"},
                      {"id":"whisper-1"},
                      {"id":"gpt-4o"},
                      {"id":"custom-voice-9"},
                      {"id":"speaker_a"},
                      {"id":"model-x","category":"voice"},
                      {"id":"text-embedding-3"}
                    ]}
                    """.trimIndent()
                )

                else -> status(request, 404)
            }
        }
        val result = loader(http).load(baseUrl, apiKey)

        result as VoiceCatalogResult.Success
        // tts-1 是模型名（object=model），不再被当成音色；custom-voice-9 与 speaker_a 无类型提示但含词根；
        // model-x 带 category=voice 显式声明。
        assertEquals(listOf("custom-voice-9", "speaker_a", "model-x"), result.voices)
        assertEquals(VoiceCatalogSource.MODELS, result.source)
    }

    @Test
    fun `请求带 Bearer 头且只做 GET`() {
        val http = FakeCatalogHttp { request -> ok(request, """["alloy"]""") }
        loader(http).load(baseUrl, apiKey)

        val request = http.requests.single()
        assertEquals("GET", request.method)
        assertEquals("Bearer $apiKey", request.header("Authorization"))
        assertEquals("application/json", request.header("Accept"))
        assertFalse("GET 不应有请求体", request.body != null)
    }

    @Test
    fun `地址被规范化后再拼接路径`() {
        val http = FakeCatalogHttp { request -> ok(request, """["alloy"]""") }
        loader(http).load("  $baseUrl///  ", apiKey)

        assertEquals("/v1/audio/voices", http.requests.single().url.encodedPath)
        assertEquals(baseUrl, http.requests.single().url.toString().removeSuffix("/audio/voices"))
    }

    // -------------------------------------------------------------------------------------------
    // 失败分类
    // -------------------------------------------------------------------------------------------

    @Test
    fun `三条路径全部 404 归为 Unsupported 并列出尝试`() {
        val http = FakeCatalogHttp { request -> status(request, 404) }
        val result = loader(http).load(baseUrl, apiKey)

        result as VoiceCatalogResult.Unsupported
        assertEquals(3, result.attempts.size)
        assertEquals(
            listOf(
                VoiceCatalogSource.AUDIO_VOICES,
                VoiceCatalogSource.VOICES,
                VoiceCatalogSource.MODELS
            ),
            result.attempts.map { it.source }
        )
        assertTrue(
            "每条尝试都应记录 404：${result.attempts}",
            result.attempts.all { it.statusCode == 404 }
        )
        assertTrue(
            "每条尝试都应标记为 NOT_FOUND：${result.attempts}",
            result.attempts.all { it.outcome == VoiceCatalogAttemptOutcome.NOT_FOUND }
        )
    }

    @Test
    fun `三条路径都没有音色条目也归为 Unsupported`() {
        val http = FakeCatalogHttp { request ->
            when (request.url.encodedPath) {
                "/v1/audio/voices" -> ok(request, """{"voices":[]}""")
                "/v1/voices" -> ok(request, """[]""")
                "/v1/models" -> ok(request, """{"data":[{"id":"gpt-4o"}]}""")
                else -> status(request, 404)
            }
        }
        val result = loader(http).load(baseUrl, apiKey)

        result as VoiceCatalogResult.Unsupported
        assertEquals(3, result.attempts.size)
        assertEquals(
            listOf(
                VoiceCatalogAttemptOutcome.NO_VOICES,
                VoiceCatalogAttemptOutcome.NO_VOICES,
                VoiceCatalogAttemptOutcome.NO_VOICES
            ),
            result.attempts.map { it.outcome }
        )
    }

    @Test
    fun `401 立即归为 Unauthorized 且不再尝试其余路径`() {
        val http = FakeCatalogHttp { request -> status(request, 401) }
        val result = loader(http).load(baseUrl, apiKey)

        result as VoiceCatalogResult.Failure
        assertEquals(VoiceCatalogFailureKind.UNAUTHORIZED, result.kind)
        assertTrue(result.detail.contains("401"))
        assertTrue("必须点名来源路径：${result.detail}", result.detail.contains("/audio/voices"))
        assertFalse("失败文案不得包含 API Key：${result.detail}", result.detail.contains(apiKey))
        assertEquals(1, http.requests.size)
    }

    @Test
    fun `网络异常归为 Network 且不回显密钥`() {
        val http = FakeCatalogHttp { throw IOException("Software caused connection abort") }
        val result = loader(http).load(baseUrl, apiKey)

        result as VoiceCatalogResult.Failure
        assertEquals(VoiceCatalogFailureKind.NETWORK, result.kind)
        assertTrue("要能看出是网络失败：${result.detail}", result.detail.contains("IOException"))
        assertTrue("要能定位路径：${result.detail}", result.detail.contains("/audio/voices"))
        assertFalse("失败文案不得包含 API Key：${result.detail}", result.detail.contains(apiKey))
    }

    @Test
    fun `200 但响应体不是清单归为 Parse`() {
        val http = FakeCatalogHttp { request -> ok(request, "<html><body>login</body></html>") }
        val result = loader(http).load(baseUrl, apiKey)

        result as VoiceCatalogResult.Failure
        assertEquals(VoiceCatalogFailureKind.PARSE, result.kind)
        assertTrue("要带上状态码与路径：${result.detail}", result.detail.contains("/audio/voices"))
        assertFalse(
            "失败文案不得包含响应体：${result.detail}",
            result.detail.contains("login")
        )
    }

    @Test
    fun `5xx 全失败归为 Http 且不含响应体`() {
        val http = FakeCatalogHttp { request ->
            status(request, 503, """{"error":"upstream secret-body"}""")
        }
        val result = loader(http).load(baseUrl, apiKey)

        result as VoiceCatalogResult.Failure
        assertEquals(VoiceCatalogFailureKind.HTTP, result.kind)
        assertTrue("要带状态码：${result.detail}", result.detail.contains("503"))
        assertFalse(
            "失败文案不得包含响应体：${result.detail}",
            result.detail.contains("secret-body")
        )
    }

    @Test
    fun `401 响应体里回显的密钥也不会进失败文案`() {
        val http = FakeCatalogHttp { request ->
            status(request, 401, """{"error":{"message":"bad key: $apiKey"}}""")
        }
        val result = loader(http).load(baseUrl, apiKey)

        result as VoiceCatalogResult.Failure
        assertEquals(VoiceCatalogFailureKind.UNAUTHORIZED, result.kind)
        assertFalse("失败文案不得包含 API Key：${result.detail}", result.detail.contains(apiKey))
    }

    // -------------------------------------------------------------------------------------------
    // 识别规则（/models 里哪些条目算音色）
    // -------------------------------------------------------------------------------------------

    @Test
    fun `识别规则按命名把音色条目算进来`() {
        // 2026-11-30 收紧：`tts-1` / `audio-tts-2` 这类是**模型名**，不能当音色列给用户。
        listOf(
            "voice-a",
            "myvoice",
            "custom-voice-9",
            "speaker_a",
            "gpt-voice-clone"
        ).forEach { id ->
            assertTrue("id=$id 应被当作音色", VoiceModelRecognition.isVoiceEntry(id, emptyList()))
        }
        listOf("tts-1", "tts", "audio-tts-2", "whisper-1").forEach { id ->
            assertFalse("id=$id 是模型名，不应被当作音色", VoiceModelRecognition.isVoiceEntry(id, emptyList()))
        }
    }

    @Test
    fun `识别规则排除普通语言与嵌入模型`() {
        listOf(
            "whisper-1",
            "whisper-large-v3",
            "gpt-4o",
            "gpt-4o-mini-transcribe",
            "text-embedding-3",
            "chat-model",
            "embedding-2"
        ).forEach { id ->
            assertFalse("id=$id 不该被当作音色", VoiceModelRecognition.isVoiceEntry(id, emptyList()))
        }
    }

    @Test
    fun `识别规则也认条目自带的类型提示`() {
        listOf("voice", "voices", "speaker", "speakers", "tts", "audio.voice", "audio.voices")
            .forEach { hint ->
                assertTrue(
                    "type=$hint 应被当作音色",
                    VoiceModelRecognition.isVoiceEntry("model-x", listOf(hint))
                )
            }
        // 大小写/首尾空白归一化。
        assertTrue(VoiceModelRecognition.isVoiceEntry("model-x", listOf("  VOICE  ")))
        // 无关类型提示不改变命名结论。
        assertFalse(VoiceModelRecognition.isVoiceEntry("model-x", listOf("chat", "text")))
        // 类型提示优先于命名：即使 id 不像音色，明确标注 voice 也算。
        assertTrue(VoiceModelRecognition.isVoiceEntry("gpt-4o", listOf("voice")))
    }

    @Test
    fun `models 解析会丢弃非法与重复条目`() {
        // 用 JSONObject 构造请求体：NUL 必须真的写进 JSON 转义，而不是留在 Kotlin 字面量里。
        val entries = JSONArray()
            .put(JSONObject().put("id", "voice-a"))
            .put(JSONObject().put("id", "voice-a"))
            .put(JSONObject().put("id", "   "))
            .put(JSONObject().put("id", "v".repeat(CloudSpeechPreference.MAX_FIELD_LENGTH + 1)))
            .put(JSONObject().put("id", "voice\u0000name"))
        val body = JSONObject().put("data", entries).toString()

        val parse = VoiceCatalogParser.parse(body, VoiceCatalogSource.MODELS)

        assertTrue("应解析成功：$parse", parse is VoiceCatalogParse.Voices)
        parse as VoiceCatalogParse.Voices
        assertEquals(listOf("voice-a"), parse.voices)
    }

    // -------------------------------------------------------------------------------------------
    // 宽容解析（多种常见形状）
    // -------------------------------------------------------------------------------------------

    @Test
    fun `解析器认识数组字符串与常见包装键`() {
        assertEquals(
            listOf("alloy", "nova"),
            voicesOf("""["alloy"," nova ",""]""")
        )
        assertEquals(listOf("a", "b"), voicesOf("""{"voices":["a","a","b"]}"""))
        assertEquals(listOf("x", "y"), voicesOf("""{"items":["x","y"]}"""))
        assertEquals(listOf("v3", "v4", "v5"), voicesOf("""{"data":[{"voice":"v3"},{"name":"v4"},{"id":"v5"}]}"""))
        assertEquals(listOf("m1"), voicesOf("""{"models":["m1"]}"""))
        assertEquals(listOf("r1"), voicesOf("""{"results":["r1"]}"""))
        assertEquals(listOf("l1"), voicesOf("""{"list":["l1"]}"""))
    }

    @Test
    fun `解析器把空清单与非清单结构区分开`() {
        assertTrue(
            VoiceCatalogParser.parse("""{"data":[]}""", VoiceCatalogSource.VOICES)
                is VoiceCatalogParse.None
        )
        assertTrue(
            VoiceCatalogParser.parse("", VoiceCatalogSource.VOICES) is VoiceCatalogParse.None
        )
        val objectWithoutList = VoiceCatalogParser.parse(
            """{"data":{"id":"x"}}""",
            VoiceCatalogSource.VOICES
        )
        assertTrue("非数组的 data 不能当成清单：$objectWithoutList", objectWithoutList is VoiceCatalogParse.Malformed)
        val errorOnly = VoiceCatalogParser.parse(
            """{"error":{"message":"nope"}}""",
            VoiceCatalogSource.VOICES
        )
        assertTrue("错误对象不是清单：$errorOnly", errorOnly is VoiceCatalogParse.Malformed)
        val html = VoiceCatalogParser.parse("<html></html>", VoiceCatalogSource.VOICES)
        assertTrue("HTML 不是清单：$html", html is VoiceCatalogParse.Malformed)
    }

    @Test
    fun `解析器忽略非字符串 id 字段`() {
        // `optString` 会把嵌套对象变成文本；这里只接受字符串，避免把结构当音色名。
        val parse = VoiceCatalogParser.parse(
            """{"data":[{"id":{"nested":"x"}},{"id":"v1"}]}""",
            VoiceCatalogSource.VOICES
        )
        parse as VoiceCatalogParse.Voices
        assertEquals(listOf("v1"), parse.voices)
    }

    // -------------------------------------------------------------------------------------------
    // 顺序与超时
    // -------------------------------------------------------------------------------------------

    @Test
    fun `生产尝试顺序是三条清单路径`() {
        assertEquals(
            listOf(
                VoiceCatalogSource.AUDIO_VOICES,
                VoiceCatalogSource.VOICES,
                VoiceCatalogSource.MODELS
            ),
            CloudVoiceCatalogLoader.ATTEMPTS
        )
        assertEquals("audio/voices", VoiceCatalogSource.AUDIO_VOICES.endpointPath)
        assertEquals("voices", VoiceCatalogSource.VOICES.endpointPath)
        assertEquals("models", VoiceCatalogSource.MODELS.endpointPath)
    }

    @Test
    fun `发现客户端每条路径的硬超时不超过十秒`() {
        val client = CloudVoiceCatalogLoader.defaultVoiceCatalogHttpClient()
        assertTrue(
            "callTimeout 必须 ≤10 s，否则一次发现会拖住设置页：${client.callTimeoutMillis}",
            client.callTimeoutMillis in 1..10_000
        )
        assertTrue(
            "readTimeout 必须 ≤10 s：${client.readTimeoutMillis}",
            client.readTimeoutMillis in 1..10_000
        )
        assertTrue(
            "connectTimeout 必须 ≤5 s：${client.connectTimeoutMillis}",
            client.connectTimeoutMillis in 1..5_000
        )
        assertEquals(
            "生产客户端复用一个实例",
            client,
            CloudVoiceCatalogLoader.defaultVoiceCatalogHttpClient()
        )
        assertEquals(CloudVoiceCatalogLoader.READ_TIMEOUT_SECONDS, 10L)
    }

    // -------------------------------------------------------------------------------------------
    // 测试基础设施
    // -------------------------------------------------------------------------------------------

    private fun loader(http: FakeCatalogHttp): CloudVoiceCatalogLoader =
        CloudVoiceCatalogLoader(callFactory = http.client)

    private fun voicesOf(body: String): List<String> {
        val parse = VoiceCatalogParser.parse(body, VoiceCatalogSource.VOICES)
        assertTrue("应解析成音色清单：$parse", parse is VoiceCatalogParse.Voices)
        return (parse as VoiceCatalogParse.Voices).voices
    }

    /** 记录真正被发出的请求，并伪造响应（响应必须带着同一个 request，OkHttp 才认为它合法）。 */
    private class FakeCatalogHttp(private val reply: (Request) -> Response) {

        val requests: MutableList<Request> = mutableListOf()

        val client: OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requests += request
                reply(request)
            }
            .build()
    }

    private fun ok(request: Request, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun status(request: Request, code: Int, body: String = ""): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Failure")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
}
