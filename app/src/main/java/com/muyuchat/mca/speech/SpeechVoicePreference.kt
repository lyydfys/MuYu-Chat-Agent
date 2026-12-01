package com.muyuchat.mca.speech

/**
 * 朗读音色在偏好里的持久化编码。
 *
 * ## 编码锁死
 *
 * 只写**十进制整数的字符串**，不写枚举名/JSON/布尔。原因是 `sid` 本身是 sherpa `generate`
 * 的参数，存成字符串只是为了让 SharedPreferences 的键值类型单一；解析失败必须可判定，
 * 而不是靠 `toString()`/类名猜。
 *
 * ## 容错语义（缺一不可）
 *
 * - 缺键（老版本从未写过）、空串、纯空白、非数字（`"zf_001"`、`"abc"`）、小数、越界
 *   （负数、`>= 103`、`Int.MAX_VALUE`）→ 一律回落 [KokoroVoices.DEFAULT_SPEAKER_ID]（sid 3，
 *   官方中文女声 `zf_001`）；
 * - **绝不抛异常**：升级后的第一次启动不能因为一个坏偏好起不来；
 * - **绝不静默变成 0**：0 是 `af_maple`（美式英语女声）。旧实现固定 speaker 0，把中文回复交给
 *   英文音色；容错路径如果也落到 0，等于把这个旧 bug 换个入口复活。
 *
 * 写也做同一套归一化：调用方传越界值时不落盘坏值，直接写默认音色（见 [toWire]）。
 */
object SpeechVoicePreference {

    /** 与 `SpeechTierPreference.KEY` 同一个偏好文件（`mca_speech`），见 `SpeechVoiceStore`。 */
    const val KEY: String = "speech_tts_voice"

    /** 默认音色：官方映射里的中文女声 `zf_001`（sid 3）；依据见 [KokoroVoices]。 */
    const val DEFAULT_SPEAKER_ID: Int = KokoroVoices.DEFAULT_SPEAKER_ID

    /**
     * 把持久化的原始字符串解析成**模型一定支持**的音色 id。
     *
     * 任何一个字符坏掉都回落默认，不做“尽量猜一个接近值”：猜错音色的代价是用户听到另一种
     * 语言/性别的声音，而不是一个可见的错误提示。
     */
    fun fromWire(raw: String?): Int {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return DEFAULT_SPEAKER_ID
        val parsed = text.toIntOrNull() ?: return DEFAULT_SPEAKER_ID
        return KokoroVoices.resolve(parsed)
    }

    /** 落盘编码：无效 id 先归一化成默认音色，绝不把越界值写进偏好。 */
    fun toWire(speakerId: Int): String = KokoroVoices.resolve(speakerId).toString()
}
