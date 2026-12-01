package com.muyuchat.mca.speech

/**
 * 聊天朗读语速（0.5–2.0 倍）到「实际下发参数」的**唯一映射规则**。
 *
 * 现行可听语义（接线以来一直如此，本切片只把它抽成纯函数，不改语义）：
 *
 * 1. `1.0` = 引擎默认；
 * 2. 直接作为 sherpa-onnx `generate(text, sid, speed)` 的 `speed` 参数（以及系统 TTS 的
 *    `setSpeechRate`），**不改 AudioTrack 采样率**——改采样率会变调；
 * 3. 非有限值（`NaN` / `±Infinity`）一律视作 `1.0`；
 * 4. 越界（<0.5 或 >2.0）钳制到边界，其余值原样下发（不做四舍五入或吸附）。
 *
 * 为什么单独抽出来：同一条规则同时被系统 TTS 与离线 sherpa 生成使用，两处各写一遍，
 * 后续调整（例如产品把上限改到 1.5）就会漂移；纯函数也最容易覆盖 0.5 / 1.0 / 2.0 / 越界边界。
 */
object OfflineTtsSpeed {

    /** 产品允许的最慢语速（0.5 倍）。 */
    const val MIN: Float = 0.5f

    /** 产品允许的最快语速（2.0 倍）。 */
    const val MAX: Float = 2.0f

    /** 默认语速：引擎原速。 */
    const val DEFAULT: Float = 1.0f

    /** 规整成 [MIN]..[MAX] 内的有限值；非有限值回落 [DEFAULT]。 */
    fun normalize(rate: Float): Float =
        if (rate.isNaN() || rate.isInfinite()) DEFAULT else rate.coerceIn(MIN, MAX)

    /** sherpa-onnx `generate` 的 `speed` 参数；语义与 [normalize] 完全一致。 */
    fun toSherpaSpeed(rate: Float): Float = normalize(rate)
}
