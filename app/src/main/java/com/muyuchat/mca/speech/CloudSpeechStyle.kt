package com.muyuchat.mca.speech

/**
 * 云端语音的**接口风格**（SP-CLOUD-GEN）。
 *
 * 同一个渠道的地址 / 密钥 / 模型 / 音色可以按两套通用请求形状使用，两套都**不属于任何一家**：
 * 只要服务端实现了对应形状，任何渠道都能用。
 *
 * - [AUDIO]：**音频接口**。`POST {base}/audio/transcriptions`（multipart：`file` + `model` +
 *   可选 `language`）与 `POST {base}/audio/speech`（JSON：`model` + `input` + `voice` +
 *   `response_format=wav`）。
 * - [CHAT]：**对话接口**。两个调用都走 `POST {base}/chat/completions`：识别把音频作为
 *   `input_audio` 内容块发出去；朗读请求 `modalities=[text,audio]`，并且必须带一条 `assistant`
 *   角色消息（内容就是要朗读的文本）。
 *
 * 为什么把“请求形状”抽成显式枚举：判据（[CloudSpeechStyles]）、请求构造
 * （[OkHttpCloudSpeechClient] / [ChatAudioCloudSpeechClient]）、设置页的接口风格选择都从同一个值
 * 派生，三处不会各自判断，也就不会出现“页面显示音频接口、请求却打到对话接口”的分裂。
 *
 * 默认 [AUDIO]：既有实现只认音频接口那两条路径，未选择过风格的存量配置行为逐字不变。
 */
internal enum class CloudSpeechStyle(
    /** 日志/偏好里使用的稳定短名（中性词，不是厂商名）。 */
    val wireName: String
) {

    /** 音频接口：`/audio/transcriptions` 与 `/audio/speech`（默认）。 */
    AUDIO("audio"),

    /** 对话接口：识别与朗读都走 `/chat/completions`。 */
    CHAT("chat")
}

/**
 * 接口风格的**选择**偏好（配置键 `protocol`）。
 *
 * 与 [CloudSpeechStyle] 分开：偏好是“用户选了什么”，[CloudSpeechStyle] 是“这一次请求用哪套形状”。
 * 两者现在一一对应（不再有“按地址自动判定”的第三种形态），保留两个类型是为了把偏好编解码
 * （容错、历史别名、落盘编码）集中到一处，而不是散在 store 与页面里各写一遍。
 *
 * ## 升级兼容（必须，不能报错、不能清零）
 *
 * 旧版本把同一个键写成 `auto|openai|mimo`，且默认是 `auto`（按主机名判定）。当前版本没有厂商特判，
 * 因此读取规则是：
 *
 * - `mimo`（含 `mimo_chat` / `mimo-chat` / `chat_completions`）→ [CHAT]，视为用户原先选的对话接口；
 * - `openai`（含 `openai_audio` / `openai-audio`）与旧默认 `auto` → [AUDIO]；
 * - 缺键、空串、纯空白、未知值 → [default]（[AUDIO]）；大小写与首尾空白都做归一化；
 * - **绝不抛异常**：升级后的第一次启动不能因为一个坏偏好起不来。
 *
 * 归一只发生在**读取**与就地修复里；音色等其它字段不受影响，**不清零**。
 */
internal enum class CloudSpeechStylePreference(
    /** 持久化的稳定取值；也是设置页 chip 回传给宿主的 id。 */
    val wireName: String,
    /** 这项选择对应的请求形状。 */
    val style: CloudSpeechStyle
) {

    /** 音频接口（默认）。 */
    AUDIO("audio", CloudSpeechStyle.AUDIO),

    /** 对话接口。 */
    CHAT("chat", CloudSpeechStyle.CHAT);

    companion object {

        /** 默认值必须是音频接口：未选择过接口风格的存量配置行为逐字不变。 */
        val default: CloudSpeechStylePreference = CloudSpeechStylePreference.AUDIO

        /**
         * 旧版本写入过的取值 → 当前选择。命中后**不改变**用户意图（`mimo` 仍是对话接口），
         * 也不产生“未知值”警告。
         */
        private val LEGACY_VALUES: Map<String, CloudSpeechStylePreference> = mapOf(
            // 旧默认：曾表示“按地址判定”；厂商特判已删除，统一落回默认的音频接口。
            "auto" to CloudSpeechStylePreference.AUDIO,
            "openai" to CloudSpeechStylePreference.AUDIO,
            "openai_audio" to CloudSpeechStylePreference.AUDIO,
            "openai-audio" to CloudSpeechStylePreference.AUDIO,
            "mimo" to CloudSpeechStylePreference.CHAT,
            "mimo_chat" to CloudSpeechStylePreference.CHAT,
            "mimo-chat" to CloudSpeechStylePreference.CHAT,
            "chat_completions" to CloudSpeechStylePreference.CHAT
        )

        /**
         * 解析落盘值。大小写/首尾空白归一化；空值与未知值回落 [default]；**从不抛异常**。
         */
        fun fromWire(raw: String?): CloudSpeechStylePreference {
            val value = raw?.trim()?.lowercase().orEmpty()
            if (value.isEmpty()) return default
            CloudSpeechStylePreference.entries
                .firstOrNull { it.wireName == value }
                ?.let { return it }
            return LEGACY_VALUES[value] ?: default
        }

        /** 落盘编码：只写规范取值（`audio`/`chat`），历史别名先归一化成当前取值。 */
        fun toWire(preference: CloudSpeechStylePreference): String = preference.wireName
    }
}

/**
 * 两种接口风格共用的**默认音色建议**。
 *
 * 这里刻意只是一份“建议”，不是合法性白名单：音色由渠道定义，用户既可以直接编辑输入框，
 * 也可以点设置页的「获取音色」从渠道动态读取（见 [CloudVoiceCatalogLoader]）。因此任何渠道的
 * 任意音色都能用，本清单只负责让新建配置有一个能立刻成功的起点。
 */
internal object CloudSpeechStyles {

    /** 默认建议音色；用户可编辑，也可被渠道返回的清单替换。 */
    val DEFAULT_VOICES: List<String> = listOf("alloy", "echo", "fable", "nova", "onyx", "shimmer")
}
