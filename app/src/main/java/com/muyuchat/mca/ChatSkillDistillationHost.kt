package com.muyuchat.mca

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.muyuchat.feature.chat.ChatSkillDistillation
import com.muyuchat.feature.chat.LocalChatSkillDistillation

/**
 * 把「沉淀为技能」的实现接到聊天页的 Agent 总结卡片上。
 *
 * 与 [ChatSpeechHost] 同一套做法：`feature:chat` 不能依赖 `app`，
 * 所以实现在根部注入一次，气泡自己取 —— 中间层一行都不用改。
 *
 * 没有注入时（`LocalChatSkillDistillation == null`）卡片上不会出现该入口，
 * 而不是出现一个点了没反应的按钮。
 */
@Composable
internal fun ChatSkillDistillationHost(
    distillation: ChatSkillDistillation,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalChatSkillDistillation provides distillation) {
        content()
    }
}
