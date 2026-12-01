package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCodes

/**
 * 把 Agent 的命令拒绝翻译成用户能懂的一句话。
 *
 * ## 为什么必须翻译
 *
 * 2026-11-12 真机实测：用户在聊天里再发一次同样的 Agent 请求，界面上直接出现
 *
 * ```
 * command chat-agent-d0680da372b7142a4d159f3a was already applied with different content
 * ```
 *
 * 这是**内部标识 + 内部措辞**（命令 id、content hash 冲突），对用户毫无意义：他既不知道该改
 * 什么，也看不出"再发一次"这类正常动作为什么会失败。Mika/IRIDIS 不会这样暴露内部术语。
 *
 * ## 为什么不直接用 `safeMessage`
 *
 * `safeMessage` 的"safe"指**不含敏感数据**，不是"面向用户"。它由运行时按内部语义拼写，
 * 并且是英文。真正面向用户的话必须单独写——这也是本项目 i18n 的一贯做法：数据层只产出
 * 稳定 token，译文在渲染层。
 *
 * ## 未知码为什么回退 `safeMessage`
 *
 * 宁可让用户看到一句别扭的英文，也不要吞掉诊断信息（隐藏后无法定位）。这与本项目
 * "未知必须可诊断"的口径一致。
 */
internal object AgentCommandFailureText {

    /**
     * 用户可读的一句话。
     *
     * [code] 为空等同于未知码，回退 [safeMessage]。
     */
    fun of(code: String?, safeMessage: String): String = when (code) {
        // 同一会话里再次提交同样的目标：这不是"内容冲突"这种技术故障，而是重复请求。
        // 幂等键按 (会话, 目标) 生成，所以第二次必然撞上第一次的记录——
        // 对用户来说正确的心智模型是"这条请求刚发过"，而不是"命令已被不同内容应用"。
        AgentErrorCodes.COMMAND_IDEMPOTENCY_CONFLICT ->
            "这条请求刚刚已经发出过。如果你想重新执行，请修改一下措辞再发送。"

        AgentErrorCodes.COMMAND_INVALID_STATE ->
            "当前状态不允许这样做，可能上一个任务还没结束。"

        AgentErrorCodes.COMMAND_NOT_FOUND ->
            "找不到对应的任务或对话记录。"

        AgentErrorCodes.BUDGET_STEP_LIMIT, AgentErrorCodes.BUDGET_TOKEN_LIMIT,
        AgentErrorCodes.BUDGET_TIME_LIMIT, AgentErrorCodes.BUDGET_DISK_LIMIT ->
            "这个任务的预算已经用完，请新建一个任务。"


        AgentErrorCodes.PERMISSION_EXPIRED, AgentErrorCodes.PERMISSION_SCOPE_REVOKED ->
            "这次操作需要重新授权。"

        AgentErrorCodes.RESOURCE_BUSY ->
            "设备或模型正被其他任务占用，稍后再试。"

        AgentErrorCodes.MODEL_NOT_LOADED ->
            "模型还没有加载完成，请稍后再试。"

        AgentErrorCodes.MODEL_CONTEXT_LIMIT ->
            "这一轮的上下文太长了，请缩短要求或新建对话。"

        // 未知或未覆盖的码：保留原文，诊断优先于好看。
        else -> safeMessage
    }

    /** 面向 [AgentError] 的重载，便于调用方直接传端口返回的错误对象。 */
    fun of(error: AgentError): String = of(error.code, error.safeMessage)
}
