package com.muyuchat.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember

/**
 * 朗读/停止朗读菜单项的真机预览（仅 debug 变体）。
 *
 * 存在的理由：生产聊天页的菜单要在一个真实会话里点开，XSpace 窗口收不到 adb 触摸事件；
 * 而 debug 宿主是普通 Activity，可以用 `adb shell input` 点开菜单并截图。这里用**生产
 * `AssistantActionRow` + 生产 `ReadAloudMenuItem`**，只把朗读端口换成固定 `speaking = true`
 * 的假实现 —— 菜单里因此出现「停止朗读」，用于验证文案与无障碍名，不参与真实播放。
 *
 * 显式组件启动见 `AutoReadProbeActivity`；本文件不进入 product 变体。
 */
@Composable
fun ReadAloudMenuProbe(
    speaking: Boolean = true,
    answerText: String = "预览：这条回答正在朗读。"
) {
    // 固定状态的假朗读端口：不建 TTS 引擎、不发请求、不申请焦点。
    val speech = remember(speaking) {
        object : ChatSpeech {
            override val speaking = mutableStateOf(speaking)
            override fun speak(text: String): Boolean = true
            override fun stop() = Unit
        }
    }
    AssistantActionRow(
        readOnly = false,
        canRegenerate = true,
        onRegenerate = {},
        onDeleteLastTurn = {},
        onQuote = {},
        onCopy = {},
        pinned = false,
        canTogglePinned = true,
        onTogglePinned = {},
        readAloud = speech,
        readAloudText = answerText
    )
}
