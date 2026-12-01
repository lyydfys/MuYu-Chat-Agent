package com.muyuchat.feature.chat

import androidx.compose.runtime.Composable

/**
 * 自动朗读的端到端探测入口（仅 debug 变体）。
 *
 * 直接把生产代码里的 [AutoReadAloudEffect] 跑一遍：宿主提供 `LocalChatSpeech`（真 TTS 引擎）与
 * `LocalMcaChatReading(autoReadAloud = true)`，这里给一段"已完成"的文本。若引擎真的出声，
 * logcat 的 `MCA-TTS` 会依次出现 `speak result=0` 与引擎回调。
 *
 * 存在的理由：XSpace 的窗口收不到 adb 触摸事件，没法用"点一下回复再听"的方式验证；
 * 但**效果函数本身**可以在真机上跑，这条路径和生产里生成结束时走的是同一段代码。
 */
@Composable
fun AutoReadAloudProbe(
    text: String,
    isComplete: Boolean = true,
    messageKey: String = "mca-autoread-probe"
) {
    AutoReadAloudEffect(messageKey = messageKey, text = text, isComplete = isComplete)
}
