package com.muyuchat.feature.agent.workspace

import java.time.LocalTime

/**
 * Explicitly gated schedule surface for one published workflow recipe version.
 *
 * This is a separate contract from [AgentWorkflowAdminPort] and [AgentWorkflowLaunchPort]: the
 * manual page stays manual, while this port alone may persist a wake plan. The host remains the only
 * writer of schedule rows and the at-most-once slot claim; the page can only describe a plan, ask
 * the host to save/remove it, and render what the host reports back.
 *
 * A saved row pins the recipe version it was created for. Editing the recipe later does not move
 * the schedule; the page shows the frozen version instead of implying an automatic upgrade.
 */

enum class AgentWorkflowScheduleKind { INTERVAL, DAILY, WEEKLY }

enum class AgentWorkflowWeekday { MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY, SATURDAY, SUNDAY }

object AgentWorkflowScheduleLimits {
    const val MIN_INTERVAL_MINUTES = 15
    const val MAX_INTERVAL_MINUTES = 10_080
}

/** One host-reported schedule row, already projected for display. */
data class AgentWorkflowScheduleUi(
    val recipeId: String,
    val definitionVersion: Long,
    val kind: AgentWorkflowScheduleKind,
    val everyMinutes: Int?,
    val timeLabel: String?,
    val weekdays: Set<AgentWorkflowWeekday>,
    val zoneId: String,
    val enabled: Boolean,
    /** Host-provided last-run label; null means the row has never delivered a slot. */
    val lastDeliveredLabel: String? = null,
    /** 已保存的变化量阈值；null 表示该计划没有启用阈值门控。 */
    val deltaThreshold: Double? = null,
    /** 已保存的「每天最多一次」门控。 */
    val atMostOncePerDay: Boolean = false,
    /**
     * 宿主按已保存计划算出的「下次三次」时间标签。
     *
     * 为什么由宿主提供而不是页面自己算：调度算术（DST、跨天、星期）只有宿主侧的纯函数一份，
     * 页面复制一套就会和真实触发时间漂移；空列表表示宿主没有给出预览，页面据此隐藏该行。
     */
    val nextOccurrenceLabels: List<String> = emptyList()
) {
    init {
        require(recipeId.isNotBlank()) { "schedule recipeId must not be blank" }
        require(definitionVersion >= 1L) { "schedule definitionVersion must be positive" }
        require(zoneId.isNotBlank()) { "schedule zoneId must not be blank" }
    }
}

/** One user-authored plan; the host validates it again and remains authoritative. */
data class AgentWorkflowScheduleCommandUi(
    val recipeId: String,
    val kind: AgentWorkflowScheduleKind,
    val everyMinutes: Int = 60,
    /** Local wall-clock `HH:mm`; ignored for [AgentWorkflowScheduleKind.INTERVAL]. */
    val timeLabel: String = "08:00",
    /** Empty for interval/daily plans; weekly plans need at least one day. */
    val weekdays: Set<AgentWorkflowWeekday> = emptySet(),
    val zoneId: String,
    val enabled: Boolean = true,
    /**
     * 变化量阈值的原始文本（`""` 表示不启用该门控）。
     * 为什么传文本而不是 Double：宿主是唯一权威校验点（与既有"宿主重新校验"约定一致），
     * 畸形输入必须在宿主也能被判非法，而不是在页面里被静默四舍五入。
     */
    val deltaThresholdText: String = "",
    val atMostOncePerDay: Boolean = false
) {
    init {
        require(recipeId.isNotBlank()) { "schedule command recipeId must not be blank" }
        require(zoneId.isNotBlank()) { "schedule command zoneId must not be blank" }
    }
}

/** Editable form state; a rejected save keeps the draft and shows only the safe message. */
data class AgentWorkflowScheduleDraftUi(
    val kind: AgentWorkflowScheduleKind = AgentWorkflowScheduleKind.INTERVAL,
    val everyMinutesText: String = DEFAULT_INTERVAL_MINUTES.toString(),
    val timeText: String = DEFAULT_TIME_LABEL,
    val weekdays: Set<AgentWorkflowWeekday> = setOf(AgentWorkflowWeekday.MONDAY),
    val zoneId: String = "UTC",
    val enabled: Boolean = true,
    val validationMessage: String? = null,
    /** 变化量阈值文本；空串表示不启用阈值门控。 */
    val deltaThresholdText: String = "",
    val atMostOncePerDay: Boolean = false,
    /**
     * 本地校验消息的资源 id。新文案一律走资源文件（values/values-en 成对），
     * 因此这里保存 id 而不是拼好的字符串；为 null 时退回 [validationMessage]。
     */
    val validationMessageResId: Int? = null,
    /** [validationMessageResId] 的占位符参数（区间上下限这类数字）。 */
    val validationRangeParams: List<Int> = emptyList()
)

sealed interface AgentWorkflowScheduleListResult {
    data class Loaded(val schedules: List<AgentWorkflowScheduleUi>) : AgentWorkflowScheduleListResult

    data class Rejected(
        val code: String,
        val safeMessage: String
    ) : AgentWorkflowScheduleListResult {
        init {
            require(code.isNotBlank()) { "schedule list rejection code must not be blank" }
            require(safeMessage.isNotBlank()) { "schedule list rejection message must not be blank" }
        }
    }
}

sealed interface AgentWorkflowScheduleOutcome {
    /**
     * The row is durable. [wakeArmed] false means the host persisted the plan but could not install
     * the platform wake, so the page must not claim unattended execution is armed.
     */
    data class Saved(
        val schedule: AgentWorkflowScheduleUi,
        val wakeArmed: Boolean
    ) : AgentWorkflowScheduleOutcome

    data class Removed(val recipeId: String, val removed: Boolean) : AgentWorkflowScheduleOutcome {
        init {
            require(recipeId.isNotBlank()) { "removed recipeId must not be blank" }
        }
    }

    data class Rejected(val code: String, val safeMessage: String) : AgentWorkflowScheduleOutcome {
        init {
            require(code.isNotBlank()) { "schedule rejection code must not be blank" }
            require(safeMessage.isNotBlank()) { "schedule rejection message must not be blank" }
        }
    }
}

/**
 * Narrow schedule port. There is no run-now, no trigger string and no task/run id parameter: a
 * schedule only describes when the existing entry facade may start the pinned recipe version.
 */
interface AgentWorkflowSchedulePort {
    suspend fun list(recipeId: String): AgentWorkflowScheduleListResult

    suspend fun save(command: AgentWorkflowScheduleCommandUi): AgentWorkflowScheduleOutcome

    suspend fun remove(recipeId: String): AgentWorkflowScheduleOutcome

    companion object {
        /** Preview/test fallback only; production wiring must provide the real host adapter. */
        val Unavailable: AgentWorkflowSchedulePort = object : AgentWorkflowSchedulePort {
            override suspend fun list(recipeId: String): AgentWorkflowScheduleListResult =
                AgentWorkflowScheduleListResult.Rejected(
                    code = "WORKFLOW_SCHEDULE_UNAVAILABLE",
                    safeMessage = "定时计划尚未接入。"
                )

            override suspend fun save(
                command: AgentWorkflowScheduleCommandUi
            ): AgentWorkflowScheduleOutcome = AgentWorkflowScheduleOutcome.Rejected(
                code = "WORKFLOW_SCHEDULE_UNAVAILABLE",
                safeMessage = "定时计划尚未接入。"
            )

            override suspend fun remove(recipeId: String): AgentWorkflowScheduleOutcome =
                AgentWorkflowScheduleOutcome.Rejected(
                    code = "WORKFLOW_SCHEDULE_UNAVAILABLE",
                    safeMessage = "定时计划尚未接入。"
                )
        }
    }
}

/** Page state of the one schedule dialog; [visible] is the dialog, not the whole page. */
data class AgentWorkflowScheduleUiState(
    val visible: Boolean = false,
    val recipeId: String? = null,
    val recipeName: String? = null,
    val loading: Boolean = false,
    val busy: Boolean = false,
    val schedule: AgentWorkflowScheduleUi? = null,
    val draft: AgentWorkflowScheduleDraftUi? = null,
    val error: AgentWorkflowErrorUi? = null,
    val notice: String? = null
) {
    val canSave: Boolean get() = !busy && !loading && draft != null

    val canDelete: Boolean get() = !busy && !loading && schedule != null

    val canRetry: Boolean get() = !busy && !loading && recipeId != null
}

internal fun scheduleDraftFrom(schedule: AgentWorkflowScheduleUi): AgentWorkflowScheduleDraftUi =
    AgentWorkflowScheduleDraftUi(
        kind = schedule.kind,
        everyMinutesText = (schedule.everyMinutes ?: DEFAULT_INTERVAL_MINUTES).toString(),
        timeText = schedule.timeLabel ?: DEFAULT_TIME_LABEL,
        weekdays = schedule.weekdays.ifEmpty { setOf(AgentWorkflowWeekday.MONDAY) },
        zoneId = schedule.zoneId,
        enabled = schedule.enabled,
        deltaThresholdText = schedule.deltaThreshold?.let(::formatThresholdText) ?: "",
        atMostOncePerDay = schedule.atMostOncePerDay
    )

/**
 * Local form validation only; the host re-validates and may still reject. The message is shown
 * inline and never replaces a host rejection.
 */
/**
 * 本地校验错误：资源 id + 数字参数 + 中文兜底。
 *
 * 复用既有的 [AgentWorkflowScheduleDraftUi.validationMessageResId] 机制，而不是再造一套码：
 * 表单里这句话必须跟随界面语言，而"先看时区、再看间隔、最后看时间与星期"的判据只该有一处。
 */
internal data class AgentWorkflowScheduleValidationError(
    val resId: Int,
    val fallback: String,
    val rangeParams: List<Int> = emptyList()
)

internal fun scheduleDraftValidationErrorCode(
    draft: AgentWorkflowScheduleDraftUi
): AgentWorkflowScheduleValidationError? {
    if (draft.zoneId.isBlank()) {
        return AgentWorkflowScheduleValidationError(
            resId = R.string.agent_workflow_schedule_error_missing_timezone,
            fallback = "缺少时区，无法保存定时计划。"
        )
    }
    when (draft.kind) {
        AgentWorkflowScheduleKind.INTERVAL -> {
            val minutes = draft.everyMinutesText.trim().toIntOrNull()
                ?: return AgentWorkflowScheduleValidationError(
                    resId = R.string.agent_workflow_schedule_error_interval_not_integer,
                    fallback = "间隔必须是整数分钟。"
                )
            if (minutes !in AgentWorkflowScheduleLimits.MIN_INTERVAL_MINUTES..
                AgentWorkflowScheduleLimits.MAX_INTERVAL_MINUTES
            ) {
                return AgentWorkflowScheduleValidationError(
                    resId = R.string.agent_workflow_schedule_error_interval_range,
                    fallback = "间隔需在 ${AgentWorkflowScheduleLimits.MIN_INTERVAL_MINUTES}–" +
                        "${AgentWorkflowScheduleLimits.MAX_INTERVAL_MINUTES} 分钟之间。",
                    rangeParams = listOf(
                        AgentWorkflowScheduleLimits.MIN_INTERVAL_MINUTES,
                        AgentWorkflowScheduleLimits.MAX_INTERVAL_MINUTES
                    )
                )
            }
        }

        AgentWorkflowScheduleKind.DAILY, AgentWorkflowScheduleKind.WEEKLY -> {
            if (parseScheduleTime(draft.timeText) == null) {
                return AgentWorkflowScheduleValidationError(
                    resId = R.string.agent_workflow_schedule_error_time_format,
                    fallback = "时间需为 24 小时制 HH:mm。"
                )
            }
            if (draft.kind == AgentWorkflowScheduleKind.WEEKLY && draft.weekdays.isEmpty()) {
                return AgentWorkflowScheduleValidationError(
                    resId = R.string.agent_workflow_schedule_error_no_weekday,
                    fallback = "请至少选择一天。"
                )
            }
        }
    }
    return null
}

/** 中文兜底（既有调用方仍在用它；渲染侧应优先用 [scheduleDraftValidationErrorCode]）。 */
internal fun scheduleDraftValidationError(draft: AgentWorkflowScheduleDraftUi): String? =
    scheduleDraftValidationErrorCode(draft)?.fallback


internal fun scheduleCommandFrom(
    recipeId: String,
    draft: AgentWorkflowScheduleDraftUi
): AgentWorkflowScheduleCommandUi = AgentWorkflowScheduleCommandUi(
    recipeId = recipeId,
    kind = draft.kind,
    everyMinutes = draft.everyMinutesText.trim().toIntOrNull() ?: DEFAULT_INTERVAL_MINUTES,
    timeLabel = draft.timeText.trim(),
    weekdays = if (draft.kind == AgentWorkflowScheduleKind.WEEKLY) draft.weekdays else emptySet(),
    zoneId = draft.zoneId,
    enabled = draft.enabled,
    deltaThresholdText = draft.deltaThresholdText.trim(),
    atMostOncePerDay = draft.atMostOncePerDay
)

/**
 * 门控文本的本地校验：阈值要么留空（不启用），要么是大于 0 的数字。
 *
 * 与宿主侧的解析保持同一语义（留空=不启用、0/负数/非数字=非法），页面只是提前反馈；
 * 真正的权威拒绝仍由宿主给出。
 */
internal fun scheduleDraftGateValidationResId(draft: AgentWorkflowScheduleDraftUi): Int? {
    val raw = draft.deltaThresholdText.trim()
    if (raw.isEmpty()) return null
    val value = raw.toDoubleOrNull()
    if (value == null || value <= 0.0) return R.string.agent_workflow_schedule_gates_threshold_invalid
    return null
}

/** 阈值文本的展示形式：整数不带小数点，其余保留原文精度。 */
internal fun formatThresholdText(threshold: Double): String {
    if (threshold == threshold.toLong().toDouble()) return threshold.toLong().toString()
    return threshold.toString()
}

/** One-line description of a saved row; never a promised next-run instant. */
internal fun scheduleSummaryLabel(schedule: AgentWorkflowScheduleUi): String {
    val plan = when (schedule.kind) {
        AgentWorkflowScheduleKind.INTERVAL ->
            "每 ${schedule.everyMinutes ?: DEFAULT_INTERVAL_MINUTES} 分钟"

        AgentWorkflowScheduleKind.DAILY -> "每天 ${schedule.timeLabel ?: DEFAULT_TIME_LABEL}"

        AgentWorkflowScheduleKind.WEEKLY ->
            "每周 " + schedule.weekdays.sorted().joinToString("、", transform = ::weekdayLabel) +
                " " + (schedule.timeLabel ?: DEFAULT_TIME_LABEL)
    }
    val state = if (schedule.enabled) "已启用" else "已停用"
    return "$plan · ${schedule.zoneId} · $state"
}

internal fun weekdayLabel(day: AgentWorkflowWeekday): String = when (day) {
    AgentWorkflowWeekday.MONDAY -> "一"
    AgentWorkflowWeekday.TUESDAY -> "二"
    AgentWorkflowWeekday.WEDNESDAY -> "三"
    AgentWorkflowWeekday.THURSDAY -> "四"
    AgentWorkflowWeekday.FRIDAY -> "五"
    AgentWorkflowWeekday.SATURDAY -> "六"
    AgentWorkflowWeekday.SUNDAY -> "日"
}

internal fun parseScheduleTime(text: String): LocalTime? = runCatching {
    val parts = text.trim().split(':')
    if (parts.size != 2) return null
    if (parts[0].length !in 1..2 || parts[1].length != 2) return null
    LocalTime.of(parts[0].toInt(), parts[1].toInt())
}.getOrNull()

internal fun formatScheduleTime(time: LocalTime): String =
    time.hour.toString().padStart(2, '0') + ":" + time.minute.toString().padStart(2, '0')

internal const val DEFAULT_INTERVAL_MINUTES = 60
internal const val DEFAULT_TIME_LABEL = "08:00"

/** 阈值输入框的字符上限：够表达常见阈值，又能挡住粘贴进来的长串噪音。 */
internal const val MAX_THRESHOLD_CHARS = 8
