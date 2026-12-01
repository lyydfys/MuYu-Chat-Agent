package com.muyuchat.mca.speech

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/**
 * 音色清单的候选来源路径（相对 Base URL）；尝试顺序见 [CloudVoiceCatalogLoader.ATTEMPTS]。
 *
 * 三条路径都来自公开的通用约定，没有按渠道域名特判：谁实现了其中任意一条，用户的「获取音色」
 * 就能读到清单；三条都不存在的渠道如实返回 [VoiceCatalogResult.Unsupported]。
 */
internal enum class VoiceCatalogSource(val endpointPath: String) {

    /** `GET {base}/audio/voices`：与音频接口同族的清单路径。 */
    AUDIO_VOICES("audio/voices"),

    /** `GET {base}/voices`：只提供音色清单的网关常用路径。 */
    VOICES("voices"),

    /** `GET {base}/models`：模型清单里可能混着音色/语音条目，按 [VoiceModelRecognition] 挑出来。 */
    MODELS("models");

    /** 拼接最终请求地址：与 [CloudSpeechTarget.urlFor] 同一条规则，不补也不猜 `/v1`。 */
    fun urlFor(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return "$base/$endpointPath"
    }
}

/** 一次发现尝试的结果；`Unsupported` 时用它如实列出“试过什么”。 */
internal data class VoiceCatalogAttempt(
    val source: VoiceCatalogSource,
    /** HTTP 状态码；null 表示没有拿到响应（连接失败等会直接终止为 [VoiceCatalogFailureKind.NETWORK]）。 */
    val statusCode: Int?,
    val outcome: VoiceCatalogAttemptOutcome
)

internal enum class VoiceCatalogAttemptOutcome {
    /** 404/405/501：这条路径在该渠道不存在。 */
    NOT_FOUND,

    /** 2xx，但没有可用音色条目（空清单，或 `/models` 里没有像音色的条目）。 */
    NO_VOICES,

    /** 其它非 2xx（5xx/429/…）。 */
    HTTP_ERROR,

    /** 2xx，但响应体不是任何已知的清单形状。 */
    MALFORMED
}

/** 失败类别：页面据此显示不同原因，日志据此区分“Key 错”“没网”“解析不了”。 */
internal enum class VoiceCatalogFailureKind {
    /** 401/403：密钥缺失、过期或没有该接口权限。 */
    UNAUTHORIZED,

    /** 连接失败、超时、DNS、TLS，或无法构造请求。 */
    NETWORK,

    /** 有 2xx 响应，但响应体不是任何已知清单形状。 */
    PARSE,

    /** 其它非 2xx（5xx/429/…）。 */
    HTTP
}

/**
 * 「获取音色」的唯一结果类型。
 *
 * - [Success]：从某条路径拿到了至少一个音色；[source] 说明是哪条路径（页面如实显示）。
 * - [Unsupported]：三条路径都不存在/都没有音色，即**该渠道没有提供音色清单接口**。
 *   页面必须显示这一句，不得用默认建议伪装成“渠道返回的清单”。
 * - [Failure]：这次发现因某个具体原因失败（401/网络/解析/HTTP），原因可区分并展示。
 */
internal sealed interface VoiceCatalogResult {

    data class Success(
        val voices: List<String>,
        val source: VoiceCatalogSource
    ) : VoiceCatalogResult

    data class Unsupported(
        val attempts: List<VoiceCatalogAttempt>
    ) : VoiceCatalogResult

    data class Failure(
        val kind: VoiceCatalogFailureKind,
        /** 只含状态码与来源路径等诊断信息；**不含** API Key，也不含响应体。 */
        val detail: String
    ) : VoiceCatalogResult
}

/** [VoiceCatalogParser] 的解析结果。 */
internal sealed interface VoiceCatalogParse {

    data class Voices(val voices: List<String>) : VoiceCatalogParse

    /** JSON 合法但没有可用条目（空清单 / `/models` 里没有像音色的条目）。 */
    object None : VoiceCatalogParse

    /** 不是可解析的清单形状（HTML 登录页、纯文本、别的 JSON 结构）。 */
    data class Malformed(val detail: String) : VoiceCatalogParse
}

/**
 * 宽容的音色清单解析：**只看结构，不认渠道**。
 *
 * 支持的形状（任一）：
 * - 根是数组：`["v1","v2"]`、`[{"id":"v1"},{"name":"v2"},{"voice":"v3"}]`；
 * - 根是对象，且 `data` / `voices` / `items` / `results` / `list` / `models` 之一是数组；
 * - 数组元素是字符串（即音色 id），或对象（取 `id` → `name` → `voice` 里第一个非空字符串）。
 *
 * 非法条目（空白、含控制字符、超过 [CloudSpeechPreference.MAX_FIELD_LENGTH]）直接丢弃；
 * 重复 id 只保留第一次出现。`/models` 来源额外经过 [VoiceModelRecognition] 过滤。
 */
internal object VoiceCatalogParser {

    /** 常见清单包装键；顺序即优先顺序。 */
    private val LIST_KEYS = listOf("data", "voices", "items", "results", "list", "models")

    /** 对象元素里可作为音色 id 的字段；顺序即优先顺序。 */
    private val ID_KEYS = listOf("id", "name", "voice")

    /** 对象元素里可作为“这是不是音色”提示的字段（见 [VoiceModelRecognition]）。 */
    private val TYPE_HINT_KEYS = listOf("type", "category", "kind", "object")

    fun parse(bodyText: String, source: VoiceCatalogSource): VoiceCatalogParse {
        val text = bodyText.trim()
        if (text.isEmpty()) return VoiceCatalogParse.None
        val array = listArrayOf(text)
            ?: return VoiceCatalogParse.Malformed(
                "response body is not a JSON array or an object holding a voice list"
            )

        val voices = mutableListOf<String>()
        for (index in 0 until array.length()) {
            val entry = entryOf(array.opt(index)) ?: continue
            if (source == VoiceCatalogSource.MODELS &&
                !VoiceModelRecognition.isVoiceEntry(entry.first, entry.second)
            ) {
                continue
            }
            if (entry.first !in voices) voices += entry.first
        }
        return if (voices.isEmpty()) VoiceCatalogParse.None else VoiceCatalogParse.Voices(voices)
    }

    private fun listArrayOf(text: String): JSONArray? = when {
        text.startsWith("[") -> runCatching { JSONArray(text) }.getOrNull()
        text.startsWith("{") -> runCatching { JSONObject(text) }.getOrNull()?.let { root ->
            LIST_KEYS.firstNotNullOfOrNull { key -> root.optJSONArray(key) }
        }

        else -> null
    }

    /** 数组元素 → (音色 id, 类型提示)。无法当作音色条目时返回 null。 */
    private fun entryOf(element: Any?): Pair<String, List<String>>? = when (element) {
        is String -> element.trim()
            .takeIf { CloudSpeechPreference.isFieldLegal(it) }
            ?.let { it to emptyList() }

        is JSONObject -> {
            val id = ID_KEYS.mapNotNull { key -> stringField(element, key) }.firstOrNull()
            if (id == null) {
                null
            } else {
                id to TYPE_HINT_KEYS.mapNotNull { key -> stringField(element, key) }
            }
        }

        else -> null
    }

    /**
     * 只接受字符串值。
     *
     * 不用 `optString`：它对数字/嵌套对象也会返回文本，会把 `{"id":{"nested":…}}` 这种结构当成
     * 一个“音色名”。字符串之外的类型一律忽略（清单接口的 id 都是字符串）。
     */
    private fun stringField(obj: JSONObject, key: String): String? =
        (obj.opt(key) as? String)?.trim()?.takeIf { CloudSpeechPreference.isFieldLegal(it) }
}

/**
 * `/models` 清单里“哪些条目算音色”的**唯一识别规则**（写清楚、可单测）。
 *
 * 命中任一即算音色：
 * 1. **条目自带类型提示**：`type` / `category` / `kind` / `object` 的值（忽略大小写与首尾空白）
 *    属于 `voice` / `voices` / `speaker` / `speakers` / `tts` / `audio.voice` / `audio.voices`；
 * 2. **标识符命名**：把 `id`/`name`/`voice` 按 `-` `_` `.` `:` `/` 与空白切分成 token，任一 token
 *    含 `voice`/`speaker`，或以 `tts` 开头（例如 `tts-1`、`voice-clone`、`speaker_a`）。
 *
 * 明确**排除**的条目：既没有类型提示、命名里也没有上述标记的模型（例如 `whisper-1`、`gpt-4o`、
 * `text-embedding-3`、`whisper-large-v3`）。宁可少列，也不把普通语言模型伪装成音色。
 */
internal object VoiceModelRecognition {

    /** 类型提示字段允许的取值（小写）。 */
    private val VOICE_TYPE_VALUES = setOf(
        "voice", "voices", "speaker", "speakers", "tts", "audio.voice", "audio.voices"
    )

    /** 标识符切分：连字符/下划线/点/冒号/斜杠/空白。 */
    private val TOKEN_SPLIT = Regex("[-_.:/\\s]+")

    /** 名字里出现这些片段就算音频/语音条目的标记。 */
    private const val VOICE_MARKER = "voice"
    private const val SPEAKER_MARKER = "speaker"
    private const val TTS_PREFIX = "tts"

    /** 模型 id 的标记片段：出现就说明这是模型而不是音色。 */
    private const val MODEL_MARKER = "model"

    /**
     * `/models` 条目里，哪些能当作音色。
     *
     * 2026-11-30 真机发现的问题：原先「id 里含 tts 前缀就算音色」会把**模型名**当成音色列给用户——
     * 实测渠道的 `/models` 返回 `mimo-v2.5-tts`、`mimo-v2.5-tts-voiceclone` 这类**模型** id，
     * 按旧规则会被当成音色清单显示出来。`/models` 本来就是模型清单，靠名字猜音色是猜不准的。
     *
     * 因此收紧为：**必须有显式类型提示**（type/category/kind/object ∈ voice 集合）才算音色；
     * 只有在没有类型提示、且 id 里没有 asr/tts/model 这类模型标记时，才允许按 voice/speaker 词根推断。
     */
    fun isVoiceEntry(id: String, typeHints: List<String>): Boolean {
        if (typeHints.any { it.trim().lowercase() in VOICE_TYPE_VALUES }) return true
        if (typeHints.any { it.isNotBlank() }) {
            // 有类型提示但不在音色集合里（例如 type=model）→ 明确不是音色，不再靠名字猜。
            return false
        }
        val tokens = id.trim().lowercase().split(TOKEN_SPLIT)
        if (tokens.any { token -> token.startsWith(MODEL_MARKER) || token == TTS_PREFIX || token == "asr" }) {
            return false
        }
        return tokens.any { token -> token.contains(VOICE_MARKER) || token.contains(SPEAKER_MARKER) }
    }
}

/**
 * 「获取音色」：**纯网络 + 解析**，从渠道动态发现音色清单。
 *
 * ## 尝试顺序（每个都有独立短超时，失败继续下一个）
 *
 * 1. `GET {base}/audio/voices`
 * 2. `GET {base}/voices`
 * 3. `GET {base}/models`（只保留 [VoiceModelRecognition] 判定为音色的条目）
 *
 * 401/403 立即终止（换路径不会让错误密钥变对）；连接失败/超时也立即终止（后续路径同样不可达）。
 * 404/405/501 与“200 但没有音色条目”继续下一条；5xx/429 记录后继续，最终如实归类。
 *
 * ## 结果诚实性
 *
 * 没有拿到任何音色时**绝不伪造清单**：全部路径都不存在/都为空 → [VoiceCatalogResult.Unsupported]
 * （页面显示“该渠道没有提供音色清单接口”）；有 2xx 但响应体不是清单 → `Failure(PARSE)`；
 * 其它状态码 → `Failure(HTTP)`；网络错误 → `Failure(NETWORK)`。
 *
 * ## 日志与凭据
 *
 * 本类**不写日志**。宿主只允许记录状态码、来源路径与结果类别；响应体与 API Key 永不进入日志，
 * `Failure.detail` 也因此只由状态码/路径/异常类名拼成。
 *
 * ## 测试接缝
 *
 * [callFactory] 可注入任意 [Call.Factory]（单测用带拦截器的 `OkHttpClient` 构造响应），
 * [sources] 可注入尝试顺序；两者都有生产默认值，因此运行路径只有一条。
 */
internal class CloudVoiceCatalogLoader(
    private val callFactory: Call.Factory = defaultVoiceCatalogHttpClient(),
    private val sources: List<VoiceCatalogSource> = ATTEMPTS
) {

    /**
     * 依次尝试 [sources]，返回第一个可用的音色清单或如实归类的原因。
     *
     * 阻塞调用（与 [CloudSpeechClient] 一样由宿主放到 IO 线程），单次调用最多 ~30 s（三条路径 × 10 s）。
     */
    fun load(baseUrl: String, apiKey: String): VoiceCatalogResult {
        val attempts = mutableListOf<VoiceCatalogAttempt>()
        var malformedDetail: String? = null
        var httpErrorDetail: String? = null

        sources.forEach { source ->
            val endpoint = source.urlFor(baseUrl)
            val request = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer $apiKey")
                .header("Accept", "application/json")
                .get()
                .build()

            val call = try {
                callFactory.newCall(request)
            } catch (error: Exception) {
                return networkFailure(endpoint, error)
            }
            val response = try {
                call.execute()
            } catch (io: IOException) {
                return networkFailure(endpoint, io)
            } catch (error: Exception) {
                return networkFailure(endpoint, error)
            }

            response.use { result ->
                val status = result.code
                when {
                    result.isSuccessful -> {
                        val bodyText = try {
                            result.body?.string().orEmpty()
                        } catch (error: Exception) {
                            return VoiceCatalogResult.Failure(
                                VoiceCatalogFailureKind.PARSE,
                                "failed to read the catalog body at $endpoint: " +
                                    error.javaClass.simpleName
                            )
                        }
                        when (val parsed = VoiceCatalogParser.parse(bodyText, source)) {
                            is VoiceCatalogParse.Voices ->
                                return VoiceCatalogResult.Success(parsed.voices, source)

                            VoiceCatalogParse.None ->
                                attempts += VoiceCatalogAttempt(
                                    source,
                                    status,
                                    VoiceCatalogAttemptOutcome.NO_VOICES
                                )

                            is VoiceCatalogParse.Malformed -> {
                                attempts += VoiceCatalogAttempt(
                                    source,
                                    status,
                                    VoiceCatalogAttemptOutcome.MALFORMED
                                )
                                if (malformedDetail == null) {
                                    malformedDetail = "HTTP $status at $endpoint: ${parsed.detail}"
                                }
                            }
                        }
                    }

                    status == 401 || status == 403 ->
                        return VoiceCatalogResult.Failure(
                            VoiceCatalogFailureKind.UNAUTHORIZED,
                            "HTTP $status at $endpoint " +
                                "(check the API key and its permissions)"
                        )

                    status == 404 || status == 405 || status == 501 ->
                        attempts += VoiceCatalogAttempt(
                            source,
                            status,
                            VoiceCatalogAttemptOutcome.NOT_FOUND
                        )

                    else -> {
                        attempts += VoiceCatalogAttempt(
                            source,
                            status,
                            VoiceCatalogAttemptOutcome.HTTP_ERROR
                        )
                        if (httpErrorDetail == null) httpErrorDetail = "HTTP $status at $endpoint"
                    }
                }
            }
        }

        return when {
            malformedDetail != null ->
                VoiceCatalogResult.Failure(VoiceCatalogFailureKind.PARSE, malformedDetail)

            httpErrorDetail != null ->
                VoiceCatalogResult.Failure(VoiceCatalogFailureKind.HTTP, httpErrorDetail)

            else -> VoiceCatalogResult.Unsupported(attempts)
        }
    }

    /** 网络类失败：只带异常类名与异常消息（OkHttp 的异常消息不含请求头/Key）。 */
    private fun networkFailure(endpoint: String, error: Exception): VoiceCatalogResult =
        VoiceCatalogResult.Failure(
            VoiceCatalogFailureKind.NETWORK,
            "network failure calling $endpoint: " +
                "${error.javaClass.simpleName}: ${error.message.orEmpty().take(MAX_DETAIL_CHARS)}"
        )

    internal companion object {

        /** 生产尝试顺序：先两条清单路径，最后从模型清单里挑。 */
        val ATTEMPTS: List<VoiceCatalogSource> = listOf(
            VoiceCatalogSource.AUDIO_VOICES,
            VoiceCatalogSource.VOICES,
            VoiceCatalogSource.MODELS
        )

        /** 连接超时：发现是一次设置页操作，连不上就没必要久等。 */
        const val CONNECT_TIMEOUT_SECONDS: Long = 5

        /** 单条路径的读超时与整体上限（都 ≤10 s，三条路径最坏 ~30 s）。 */
        const val READ_TIMEOUT_SECONDS: Long = 10

        /** 单条路径的整体上限；与读超时同为 10 s，见类注释。 */
        const val CALL_TIMEOUT_SECONDS: Long = 10

        /** 失败 detail 的最大长度：只用于异常类名/消息。 */
        const val MAX_DETAIL_CHARS: Int = 240

        /**
         * 生产 HTTP 客户端：单独一组短超时（不复用语音请求的 60 s 客户端，否则一次发现会卡满
         * 三条路径 × 一分钟）。连接池/线程池按实例共享，只有超时值不同。
         */
        fun defaultVoiceCatalogHttpClient(): OkHttpClient = httpClient

        private val httpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
        }
    }
}
