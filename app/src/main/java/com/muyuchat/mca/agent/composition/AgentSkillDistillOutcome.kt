package com.muyuchat.mca.agent.composition

/**
 * 「从一次运行提炼技能」的结果。
 *
 * 三种结局必须能被 UI 区分，否则用户按了按钮只会看到"什么都没发生"：
 * - 成功 → 告诉他技能已装进技能库（并注明是否启用）
 * - 不适用 → 这条运行没有工具调用，沉淀不出可执行技能
 * - 失败 → 为什么失败（已是有界的安全措辞，不含异常原文）
 */
sealed interface AgentSkillDistillOutcome {

    data class Installed(
        val skillId: String,
        val name: String,
        /** 是否同时启用了。达到启用上限时会是 false —— 技能已安装但未启用。 */
        val enabled: Boolean
    ) : AgentSkillDistillOutcome

    /** 没有工具调用的运行（纯问答）沉淀不出技能。 */
    data object NotApplicable : AgentSkillDistillOutcome

    data class Failed(val reason: String) : AgentSkillDistillOutcome
}
