package com.muyuchat.core.agent.contract

/**
 * Versioned, platform-free constants shared by the Agent contract, runtime, persistence and UI.
 *
 * Only values that are part of the accepted Agent V1 contract live here. Presentation limits,
 * Room column names and provider quirks belong to their own layers.
 */
object AgentContract {
    /** Every persisted or cross-module record carries this version. Bump only with a migration. */
    const val SCHEMA_VERSION: Int = 1

    /** The only PROMPTED_V1 control protocol name accepted by the strict decoder. */
    const val PROTOCOL_NAME: String = "mca.agent.v1"

    // --- Bounded protocol inputs (architecture 6.3 / 9.2) ---------------------------------
    const val MAX_CONTROL_RESPONSE_BYTES: Int = 64 * 1024
    const val MAX_TOOL_RESULT_TO_MODEL_BYTES: Int = 16 * 1024

    /**
     * 当本 run 的模型**接受图片**时，工具结果可以带上来的更大预算。
     *
     * ## 为什么需要第二个上限（2026-11-14 真机）
     *
     * 16 KiB 是为**纯文本**观察设计的：一行 `device.screen` 的控件树在这个量级足够。
     * 但截图不同 —— 一张真机截图即使压到 512px，data URL 也有几十 KB。用 16 KiB 顶住它，
     * 结果就是图片**永远**被丢弃，模型只能读文字层；实测模型的原话是
     * "像素图因为体积太大没能传回来，所以我看到了什么颜色"。
     *
     * 所以默认值保持 16 KiB 不变（绝大多数 run 与所有非视觉模型继续用它），
     * 只有"模型确实能吃图"的 run 才显式申请更大的预算。这是**按能力付费**，不是普遍放宽。
     *
     * 上界与 [MAX_TOOL_RESULT_PERSIST_BYTES] 对齐：工具结果既要进模型也要落库，
     * 模型预算超过持久化上限时，落库那份会被裁掉图片，模型也就拿不到了。
     */
    const val MAX_TOOL_RESULT_TO_MODEL_BYTES_WITH_IMAGES: Int = 64 * 1024
    const val MAX_TOOL_RESULT_PERSIST_BYTES: Int = 64 * 1024
    const val MAX_FINAL_TEXT_BYTES: Int = 32 * 1024
    const val MAX_FINAL_ARTIFACTS: Int = 20
    const val MAX_PARAMETER_STRING_BYTES: Int = 32 * 1024
    const val MAX_JSON_DEPTH: Int = 16

    // --- Ownership / concurrency (architecture 2.4 / 5.4 / 7.2) ---------------------------
    /**
     * **文档性常量**：它记录"本进程同一时刻只允许一个 run 执行"这条设计决定，
     * 但**没有任何生产代码强制它**（全仓只有定义与一条等值断言）。
     *
     * 真正的单 run 强制点是运行时的 `activeRunIdValue`（单一值）——见
     * `AgentOwnerExecution` 的 "Grants the single admission slot"。
     *
     * 2026-11-13 的教训：这个常量让我几轮误以为"并发只是改一个数字"。实际要支持并发，
     * 必须把单槽改成多槽，并重新审视 `promoteNextWaiting` / `promotePendingResume` 与
     * 停顿恢复语义。设计讨论见 `docs/proposals/NEXT_CAPABILITIES_DESIGN_2026-11-13.md` §3。
     */
    const val MAX_ACTIVE_RUNS_PER_PROCESS: Int = 1
    const val MAX_QUEUED_RUNS: Int = 5
    const val MAX_PENDING_COMMANDS: Int = 64
    const val APPROVAL_TTL_MILLIS: Long = 5 * 60 * 1000L
    const val RESOURCE_WAIT_TIMEOUT_MILLIS: Long = 120 * 1000L

    private val idPattern = Regex("^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$")

    /** Runtime-generated ids are UUID strings; persisted ids must not be free-form user text. */
    fun isValidId(value: String): Boolean = idPattern.matches(value)

    fun requireId(value: String, field: String): String {
        require(isValidId(value)) { "$field is not a stable Agent id: '$value'" }
        return value
    }

    fun requireNotBlank(value: String, field: String): String {
        require(value.isNotBlank()) { "$field must not be blank" }
        return value
    }
}
