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

    /** One line for a run's [reason]. [AgentPauseReason.NONE] means there is nothing to explain. */
    fun of(reason: String): String = when (reason) {
        "NONE" -> ""
        "RESOURCE_BUSY" -> "模型正被其他任务占用"
        "APPROVAL_EXPIRED" -> "授权已超时，请重新发起"
        "APPROVAL_STALE" -> "授权已失效，请重新发起"
        "MODEL_PROTOCOL_ERROR" -> "模型返回的格式无法识别，换个模型再试"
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
        "SCREEN_SERVICE_DISABLED" -> "MCA 无障碍服务未开启，无法读屏或点击"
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
