package com.muyuchat.mca.speech

/**
 * 云端语音的**全部判据**，纯函数、无状态、不发请求、不看设备。
 *
 * ## 判据只有四项
 *
 * 1. 该路开关打开（`asrEnabled` / `ttsEnabled`，默认关闭）；
 * 2. Base URL 非空（且是 http(s) 绝对地址——没有 scheme 的字符串不可能发出一次请求）；
 * 3. API Key 非空（来自云端语音**自己的**凭据存储，见 [CloudSpeechConfigStore]）；
 * 4. 该路用到的字段合法（模型名 / 音色，判据见 [CloudSpeechPreference.isFieldLegal]）。
 *
 * **不看机型、芯片、系统版本或网络类型，也不看域名。** 任何“某设备/某域名才允许”的条件都会把
 * 可用能力挡在门外；真实能否出声/出字由一次真实请求给出，不由这里猜。接口风格只由用户的选择
 * （[CloudSpeechStylePreference]）决定，Base URL 不参与判定。
 *
 * ## 为什么单独一个 config 类型
 *
 * [CloudSpeechConfig] 是判据、请求构造、设置页投影共用的窄类型。它现在只由
 * [CloudSpeechRuntime.configOf] 从 [CloudSpeechConfigSource]（生产是 [CloudSpeechConfigStore]，
 * 文件 `mca_cloud_speech.xml`）合成：云端语音的地址与密钥与云端聊天/生图完全独立，
 * 不再借用 `CloudApiConfig` 的字段。测试只需要一个假 source 就能构造任意判据输入。
 */
internal data class CloudSpeechConfig(
    /** 现有云端模型的 Base URL（未规范化）；空串表示用户还没填。 */
    val baseUrl: String = "",
    /** 现有云端模型的 API Key；空串表示还没填。 */
    val apiKey: String = "",
    val asrEnabled: Boolean = false,
    /** 云端转写用的模型名；非法/空会由设置页归一到 [CloudSpeechPreference.DEFAULT_ASR_MODEL]。 */
    val asrModel: String = CloudSpeechPreference.DEFAULT_ASR_MODEL,
    val ttsEnabled: Boolean = false,
    val ttsModel: String = CloudSpeechPreference.DEFAULT_TTS_MODEL,
    /**
     * 朗读音色。只做“字段是否合法”的归一化（空白/控制字符/超长 → 默认建议值）：
     * 音色由渠道定义，代码不再按某种风格的白名单改写用户值。
     */
    val ttsVoice: String = CloudSpeechPreference.DEFAULT_TTS_VOICE,
    /** 用户显式选择的接口风格；设置页据此投影 chip 选中态。 */
    val stylePreference: CloudSpeechStylePreference = CloudSpeechStylePreference.default,
    /**
     * 这一次请求实际使用的接口风格。[stylePreference] 的选择结果。
     *
     * 生产构造入口只有 [CloudSpeechRuntime.configOf]：它保证这里与 [stylePreference] 同源，
     * 客户端与设置页不会各自再判一次。默认 [CloudSpeechStyle.AUDIO] 保持既有行为。
     */
    val interfaceStyle: CloudSpeechStyle = CloudSpeechStyle.AUDIO
) {
    /** 规范化后的 Base URL：去掉首尾空白与末尾的 `/`（与 `addCloudApiKeyHeaders` 的既有口径一致）。 */
    val normalizedBaseUrl: String get() = baseUrl.trim().trimEnd('/')
}

/**
 * 云端语音的固定接口路径（相对 Base URL）。
 *
 * 前两条属于音频接口风格；[CHAT_COMPLETIONS] 属于对话接口风格（识别与朗读都走它）。
 */
internal enum class CloudSpeechTarget(val endpointPath: String) {

    /** `POST {base}/audio/transcriptions`，multipart。 */
    TRANSCRIPTION("audio/transcriptions"),

    /** `POST {base}/audio/speech`，JSON。 */
    SPEECH("audio/speech"),

    /** `POST {base}/chat/completions`：对话接口风格的识别与朗读共用。 */
    CHAT_COMPLETIONS("chat/completions");

    /**
     * 拼接最终请求地址。
     *
     * 唯一规则：`baseUrl.trim().trimEnd('/') + "/" + endpointPath`。既有的云端聊天/生图就是这样
     * 规范化的（见 `CloudChatPayloadSupport` 的 `normalizedForImageRequest`），这里不另立一套：
     * Base URL 填到 `/v1` 与不填到 `/v1` 的差别由用户负责，代码不猜也不补 `/v1`。
     */
    fun urlFor(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return "$base/$endpointPath"
    }
}

/**
 * 一次“能不能用云端”的判定结果。
 *
 * 用枚举而不是布尔：设置页要显示**为什么**不可用（缺 key / 没开 / 模型名非法），而日志里也要
 * 能区分“用户没开”和“开了但没配置”。把原因塞进一句布尔会迫使 UI 猜。
 */
internal enum class CloudSpeechAvailability {
    /** 开关打开、Base URL 与 API Key 都在、字段合法——可以发请求。 */
    READY,

    /** 开关关闭（默认状态）。 */
    DISABLED,

    /** Base URL 空、或不是 http(s) 绝对地址。 */
    MISSING_BASE_URL,

    /** API Key 空。 */
    MISSING_API_KEY,

    /** 该路的模型名字段非法（空、超长、含控制字符）。 */
    INVALID_MODEL,

    /** 该路的音色字段非法。 */
    INVALID_VOICE
}

internal object CloudSpeechRuntime {

    /**
     * 云端语音输入此刻是否可用。
     *
     * 顺序固定：先看开关（用户没开就什么都不做），再看地址/密钥（缺了就不该发请求），
     * 最后看模型名字段。原因由 [asrAvailability] 给出，两者同源。
     */
    fun canUseAsr(config: CloudSpeechConfig): Boolean =
        asrAvailability(config) == CloudSpeechAvailability.READY

    /** 云端语音输出（朗读）此刻是否可用；判据与 [canUseAsr] 同构，多一个音色字段。 */
    fun canUseTts(config: CloudSpeechConfig): Boolean =
        ttsAvailability(config) == CloudSpeechAvailability.READY

    fun asrAvailability(config: CloudSpeechConfig): CloudSpeechAvailability {
        if (!config.asrEnabled) return CloudSpeechAvailability.DISABLED
        endpointUnavailable(config)?.let { return it }
        if (!CloudSpeechPreference.isFieldLegal(config.asrModel)) {
            return CloudSpeechAvailability.INVALID_MODEL
        }
        return CloudSpeechAvailability.READY
    }

    fun ttsAvailability(config: CloudSpeechConfig): CloudSpeechAvailability {
        if (!config.ttsEnabled) return CloudSpeechAvailability.DISABLED
        endpointUnavailable(config)?.let { return it }
        if (!CloudSpeechPreference.isFieldLegal(config.ttsModel)) {
            return CloudSpeechAvailability.INVALID_MODEL
        }
        if (!CloudSpeechPreference.isFieldLegal(config.ttsVoice)) {
            return CloudSpeechAvailability.INVALID_VOICE
        }
        return CloudSpeechAvailability.READY
    }

    /**
     * “云端模型那边已经填好地址与密钥”——与两个开关**无关**。
     *
     * 设置页据此决定画开关还是画一句“先在云端模型里填好地址与密钥”：没配好地址/密钥时给用户
     * 一个点得动、但点了必然失败的开关，比不给开关更糟。「获取音色」按钮也用它作为门槛：
     * 没有地址或密钥时点下去只会得到 401/连接失败。
     */
    fun isConfigured(config: CloudSpeechConfig): Boolean = endpointUnavailable(config) == null

    /**
     * “这一路可以发一次真实的测试请求”——与 [canUseAsr] 同源，但**不看开关**。
     *
     * 设置页的「测试转写」不应该强制用户先打开开关：用户正是想先确认地址/密钥/模型可达，再决定
     * 要不要启用。判据里的其它三项（地址、密钥、字段合法）完全一致，因此测试通过就等价于“打开
     * 开关后 [canUseAsr] 也会通过”。
     */
    fun canTestAsr(config: CloudSpeechConfig): Boolean =
        isConfigured(config) && CloudSpeechPreference.isFieldLegal(config.asrModel)

    /** 同上，朗读这一路多一个音色字段。 */
    fun canTestTts(config: CloudSpeechConfig): Boolean =
        isConfigured(config) &&
            CloudSpeechPreference.isFieldLegal(config.ttsModel) &&
            CloudSpeechPreference.isFieldLegal(config.ttsVoice)

    /** 转写接口的最终请求地址（供客户端与日志使用；不在此发起请求）。 */
    fun transcriptionUrl(config: CloudSpeechConfig): String =
        when (config.interfaceStyle) {
            CloudSpeechStyle.AUDIO -> CloudSpeechTarget.TRANSCRIPTION.urlFor(config.baseUrl)
            CloudSpeechStyle.CHAT -> CloudSpeechTarget.CHAT_COMPLETIONS.urlFor(config.baseUrl)
        }

    /** 朗读接口的最终请求地址；对话接口风格与识别同一条 `chat/completions`。 */
    fun speechUrl(config: CloudSpeechConfig): String =
        when (config.interfaceStyle) {
            CloudSpeechStyle.AUDIO -> CloudSpeechTarget.SPEECH.urlFor(config.baseUrl)
            CloudSpeechStyle.CHAT -> CloudSpeechTarget.CHAT_COMPLETIONS.urlFor(config.baseUrl)
        }

    /**
     * 两种接口共用的“地址/密钥”判据；null 表示这一层通过。
     *
     * Base URL 只接受 http(s) 绝对地址：`""`、`"api.example.com"`、`"//host"` 这类值在 OkHttp
     * 里会直接抛出 IllegalArgumentException，与其让它在 worker 线程炸掉，不如在这里判成
     * “还没填”。这不构成按域名/厂商的放行，只要求一个真实的绝对 URL。
     */
    private fun endpointUnavailable(config: CloudSpeechConfig): CloudSpeechAvailability? {
        if (!isHttpBaseUrl(config.normalizedBaseUrl)) {
            return CloudSpeechAvailability.MISSING_BASE_URL
        }
        if (config.apiKey.isBlank()) return CloudSpeechAvailability.MISSING_API_KEY
        return null
    }

    /**
     * 是否是可直接使用的 http(s) 绝对地址。
     *
     * 只看 scheme 与“scheme 之后还有内容”，不校验域名、不拦内网（自建网关就在局域网里）。
     */
    private fun isHttpBaseUrl(base: String): Boolean {
        val lower = base.lowercase()
        val scheme = when {
            lower.startsWith("https://") -> "https://"
            lower.startsWith("http://") -> "http://"
            else -> return false
        }
        return base.length > scheme.length
    }

    /**
     * 把云端语音自己的存储快照合成一次判据用的配置。
     *
     * [store] 是唯一读取入口（生产实现 `mca_cloud_speech.xml`）：云端语音**不**读 `mca_cloud_api`
     * 的地址或密钥，也不再接受聊天配置作为参数。读取失败（坏文件/无法解密）时 source 应返回
     * “未配置”的默认值，判据因此落在 `MISSING_BASE_URL` / `MISSING_API_KEY`，设置页会显示缺什么。
     *
     * 接口风格只来自用户的选择（[CloudSpeechStoredConfig.style]），Base URL 不参与判定；
     * 音色只做字段合法性归一化，不按风格改写（换风格后旧音色仍是用户的取值）。
     */
    fun configOf(store: CloudSpeechConfigSource): CloudSpeechConfig = configOf(store.read())

    /** 与 [configOf] 同源，直接接受已读回的快照；供 store 内部与测试使用。 */
    fun configOf(stored: CloudSpeechStoredConfig): CloudSpeechConfig {
        val style = stored.style.style
        return CloudSpeechConfig(
            baseUrl = stored.baseUrl,
            apiKey = stored.apiKey,
            asrEnabled = stored.asrEnabled,
            asrModel = stored.asrModel,
            ttsEnabled = stored.ttsEnabled,
            ttsModel = stored.ttsModel,
            ttsVoice = CloudSpeechPreference.normalizeField(
                stored.ttsVoice,
                CloudSpeechPreference.DEFAULT_TTS_VOICE
            ),
            stylePreference = stored.style,
            interfaceStyle = style
        )
    }
}
