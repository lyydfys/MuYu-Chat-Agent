package com.muyuchat.mca.speech

/**
 * 云端语音的短暂“跳过云端”窗口。
 *
 * ## 为什么需要它
 *
 * 云端识别失败后，同一次按键里的回落只能做到“用已经录到的 PCM 再走整段离线”——松手之后不可能
 * 重新开麦，所以**系统识别**永远排不上。真正的最后一级只能在**下一次**按键发生。
 *
 * 如果下一次按键立刻又打同一个坏端点，用户会连着两次卡在同一个网络/配额问题上，最后一级也就
 * 永远到不了。这里用一个很短的时间窗（[DURATION_MS]）让下一次按键直接走
 * 「流式 → 整段离线 → 系统识别」，窗口结束后云端重新参与——既不是永久降级，也不会每次白等。
 *
 * ## 判据
 *
 * 纯函数：`now - failedAt < DURATION_MS`。调用方传入单调时钟（生产是 `SystemClock.elapsedRealtime`），
 * 因此时钟回拨/时区变化都不会让窗口变成“永久跳过”。
 */
internal object CloudSpeechCooldown {

    /** 跳过云端的时长：一次失败后的一分钟。足够用户再按一次，又不至于把能力长期关掉。 */
    const val DURATION_MS: Long = 60_000L

    fun isCoolingDown(nowMs: Long, failedAtMs: Long?): Boolean {
        if (failedAtMs == null) return false
        // 失败时间在“未来”（不可能，除非时钟被改）也按冷却处理，避免立刻重打坏端点。
        val elapsed = nowMs - failedAtMs
        if (elapsed < 0) return true
        return elapsed < DURATION_MS
    }
}
