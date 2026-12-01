package com.muyuchat.feature.chat

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 把一次成功运行的工具序列提炼成技能并装进技能库。
 *
 * ## 为什么是 CompositionLocal
 *
 * 真正干活的实现要读运行事件（`AgentJournal`）并调用技能安装（`AgentSkillManager`），
 * 两者都在 `app` 层；而入口在 `feature:chat` 的气泡里。**`feature:chat` 不能依赖 `app`**，
 * 若按参数串联，要在 `app → 会话屏 → 消息列表 → 气泡` 每层加一个透传参数。
 *
 * 用 CompositionLocal 后只有两处需要改：宿主提供一次、气泡取一次。
 * （与 `LocalChatSpeech` 完全同构 —— 同一套模式，第二次用就不用再想。）
 *
 * ## 默认 null = 入口不出现
 *
 * 没有提供实现时，「沉淀为技能」这一项**根本不渲染**，而不是显示一个点了没反应的按钮。
 */
interface ChatSkillDistillation {

    /**
     * 从 [runId] 这次运行提炼技能。
     *
     * **目标由实现自己去运行记录里读**（`AgentTask.goal`），不由 UI 传入：
     * 气泡手里只有 assistant 的总结正文，拿它当目标既语义不对，也会因为正文含换行
     * 而撑断技能 frontmatter（真机已复现过）。
     *
     * 调用方应在协程里调用（它做磁盘 IO 与数据库读取）。
     */
    suspend fun distill(runId: String): ChatSkillDistillResult
}

/** UI 只需要区分"成功 / 不适用 / 失败"三种结局，不需要看异常细节。 */
sealed interface ChatSkillDistillResult {

    data class Installed(val name: String, val enabled: Boolean) : ChatSkillDistillResult

    /** 这条运行没有工具调用（纯问答），沉淀不出可执行技能。 */
    data object NotApplicable : ChatSkillDistillResult

    data object Failed : ChatSkillDistillResult
}

val LocalChatSkillDistillation = staticCompositionLocalOf<ChatSkillDistillation?> { null }
