package com.muyuchat.mca.agent.projection

/**
 * Turns the runtime's typed stop reason into a sentence the user can act on.
 *
 * ## Why the raw value was not enough
 *
 * A paused run already carries `AgentRun.reason` (`AgentPauseReason`), and every failed tool already
 * carries an `AgentErrorCodes` value. None of it reached the screen: the card said only
 * "Agent 已暂停", which is why a user whose task failed at the accessibility layer reported
 * "打开 QQ 永远是失败的，也看不到具体原因". The information existed; nothing published it.
 *
 * ## Two rules
 *
 * 1. **Say what to do, not what happened internally.** `FOREGROUND_SERVICE_UNAVAILABLE` is not a
 *    user-facing fact; "切回 MCA 后点继续" is.
 * 2. **Never invent.** An unmapped code is shown verbatim rather than replaced by a guess, so a new
 *    code added to the contract stays diagnosable instead of silently reading as a generic failure.
 */
internal object AgentStopReasonText {

    /**
     * 暂停原因的**稳定 token**（`reason:RESOURCE_BUSY` 这类），或空表示"无需解释"。
     *
     * ## 为什么运行卡用 token、交接摘要用文案
     *
     * 两者的生命周期不同，不能用同一套做法：
     *
     * - **运行卡**（`ChatAgentLiveRunUi.reasonLabel`）是瞬时 UI 投影，每秒轮询重建、从不落库，
     *   所以它可以只带 token，由渲染层按当前语言翻译——这正是 i18n 的正确形态；
     * - **停止交接摘要**（`AgentStopHandoffWriter`）会被**写进 `ChatMessage.content` 并存库**，
     *   那段文字一旦写定就固化为当时的语言。想让它跟随语言切换，必须把消息改成"结构化字段 +
     *   渲染期拼装"，那是消息格式演进（要版本边界与旧消息兼容），不属于本切片。
     *
     * 因此 [of] 保留：它服务的是"写入期固化"的那条路径，不是漏改。
     */
    fun tokenOf(reason: String): String = when (reason) {
        "NONE" -> ""
        "RESOURCE_BUSY", "APPROVAL_EXPIRED", "APPROVAL_STALE", "MODEL_PROTOCOL_ERROR",
        "MODEL_BINDING_CHANGED", "CONTEXT_LIMIT", "PERMISSION_DENIED_LOOP", "BUDGET_LIMIT",
        "FOREGROUND_SERVICE_UNAVAILABLE", "USER_REQUESTED", "INTERRUPTED", "UNKNOWN" ->
            "reason:$reason"
        // 未映射的码原样暴露（前面加前缀表明这是未知原因），绝不替换成猜测。
        else -> "reason_raw:$reason"
    }

    /**
     * 工具错误的**稳定 token**（`tool_error:TOOL_TIMEOUT` 这类），或空表示"不是用户可读的失败"。
     *
     * 与 [tokenOf] 同一理由：运行卡瞬时投影走 token。返回空表示这个码不该出现在一句话提示里
     * （内部诊断码留给任务详情页），这个判据同时被 [isUserFacing] 使用。
     */
    fun toolErrorTokenOf(code: String): String = when (code) {
        "TOOL_TIMEOUT", "TOOL_FAILED", "TOOL_RESULT_UNKNOWN", "TOOL_INPUT_INVALID", "TOOL_NOT_FOUND",
        "PERMISSION_DENIED", "PERMISSION_EXPIRED", "PERMISSION_ARGUMENTS_CHANGED",
        "PERMISSION_SCOPE_REVOKED", "SCREEN_SERVICE_DISABLED", "SCREEN_UNAVAILABLE",
        "BUDGET_STEP_LIMIT", "BUDGET_STEP_TIMEOUT", "BUDGET_TOKEN_LIMIT", "BUDGET_TIME_LIMIT",
        "MODEL_PROTOCOL_ERROR", "MODEL_NOT_LOADED", "MODEL_CONTEXT_LIMIT", "RESOURCE_BUSY",
        "POLICY_OFFLINE", "POLICY_EGRESS_DENIED" -> "tool_error:$code"
        "" -> ""
        else -> ""
    }

    /** One line for a run's [reason]. [AgentPauseReason.NONE] means there is nothing to explain. */
    fun of(reason: String): String = when (reason) {
        "NONE" -> ""
        "RESOURCE_BUSY" -> "模型正被其他任务占用"
        "APPROVAL_EXPIRED" -> "授权已超时，请重新发起"
        "APPROVAL_STALE" -> "授权已失效，请重新发起"
        // 真机取证（FINAL_DELIVERY CH/CL）：本地 4B 模型最常见的失败就是「没能按约定输出 JSON」，
        // 且与提示体积强相关。这里同时给出「可重试」和「换模型」两条可行动作，不再只甩一句「格式无法识别」。
        "MODEL_PROTOCOL_ERROR" -> "模型没能按约定输出格式（本地小模型常见），可重试或换更强的模型"
        "MODEL_BINDING_CHANGED" -> "模型已切换，需要重新发起"
        "CONTEXT_LIMIT" -> "对话内容超出模型上限，建议新开一个会话"
        "PERMISSION_DENIED_LOOP" -> "连续拒绝授权，任务已停止"
        "BUDGET_LIMIT" -> "已达到本次任务的步数或时间上限"
        "FOREGROUND_SERVICE_UNAVAILABLE" -> "后台被系统限制，切回 MCA 后可继续"
        "USER_REQUESTED" -> "你已手动停止"
        "INTERRUPTED" -> "进程重启导致中断，未完成的部分需要重新执行"
        "UNKNOWN" -> "原因未知，可查看任务详情"
        else -> reason
    }

    /**
     * One line for a tool failure code, or blank when the code is not a failure the user can act on.
     *
     * Tool-level codes are the ones that actually explain "it did not open QQ": a disabled
     * accessibility service, a rejected argument, a timeout.
     */
    fun ofToolError(code: String): String = when (code) {
        "TOOL_TIMEOUT" -> "工具没有在限定时间内返回"
        "TOOL_FAILED" -> "工具执行失败"
        "TOOL_RESULT_UNKNOWN" -> "工具结果未知，可能有副作用"
        "TOOL_INPUT_INVALID" -> "工具参数不合法"
        "TOOL_NOT_FOUND" -> "找不到这个工具"
        "PERMISSION_DENIED" -> "这次操作没有被授权"
        "PERMISSION_EXPIRED" -> "授权已过期"
        "PERMISSION_ARGUMENTS_CHANGED" -> "授权的内容和实际执行的不一致"
        "PERMISSION_SCOPE_REVOKED" -> "所需权限已被收回"
        "SCREEN_SERVICE_DISABLED" ->
    // 名字必须与「设置 → 无障碍 → 已下载的应用」里显示的一致，否则用户永远找不到。
    // 本应用只声明一个无障碍服务：`DshA11yService`，显示名是「DeepSeek Harness 屏幕助手」。
    // 曾经这里写"MCA 无障碍服务"，但设置里没有这个名字（那个同名服务早已删除，见
    // `AndroidManifest.xml` 的说明），用户会被引到错的条目上。
    "「DeepSeek Harness 屏幕助手」未开启，无法读屏或点击；可在 设置→无障碍→已下载的应用 中开启"
        "SCREEN_UNAVAILABLE" -> "当前屏幕无法读取"
        "BUDGET_STEP_LIMIT" -> "步数用完了"
        "BUDGET_STEP_TIMEOUT" -> "单步超时"
        "BUDGET_TOKEN_LIMIT" -> "token 用完了"
        "BUDGET_TIME_LIMIT" -> "时间用完了"
        "MODEL_PROTOCOL_ERROR" -> "模型返回格式无法识别"
        "MODEL_NOT_LOADED" -> "模型未加载"
        "MODEL_CONTEXT_LIMIT" -> "超出模型上下文上限"
        "RESOURCE_BUSY" -> "模型被占用"
        "POLICY_OFFLINE" -> "当前策略禁止联网"
        "POLICY_EGRESS_DENIED" -> "联网请求被策略拒绝"
        "" -> ""
        else -> ""
    }

    /**
     * True when [code] is something the user can act on and worth showing.
     *
     * Deliberately conservative: internal codes (`INTERNAL_*`, `COMMAND_*`, `STORAGE_*`) are
     * diagnostics for a task page, not a one-line transcript hint, and printing them would train the
     * user to ignore the line.
     */
    fun isUserFacing(code: String): Boolean =
        ofToolError(code).isNotEmpty() || code == "SCREEN_SERVICE_DISABLED"
}
