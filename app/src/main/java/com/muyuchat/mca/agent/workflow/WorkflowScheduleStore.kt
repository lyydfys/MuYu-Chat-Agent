package com.muyuchat.mca.agent.workflow

import com.muyuchat.core.agent.runtime.workflow.WorkflowSchedule
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZoneId

/** One durable workflow schedule: which definition version it starts and when it last ran. */
data class WorkflowScheduleRecord(
    val definitionId: String,
    val version: Long,
    val schedule: WorkflowSchedule,
    val enabled: Boolean = true,
    /** Null until the first tick seeds the schedule; seeds never execute the workflow. */
    val lastDeliveredMillis: Long? = null,
    val lastSlotKey: String? = null,
    /**
     * Frozen model plan an `AGENT_TASK` node starts with, persisted with the schedule so a wake
     * after process death cannot fall back to the chat page's current selection. Null means the
     * schedule has no authorized model: an `AGENT_TASK` node stays typed NOT_SUPPORTED.
     */
    val agentTask: WorkflowAgentTaskPlan? = null,
    /**
     * 条件门控配置；null 表示沿用旧的"到点即执行"语义。
     *
     * 兼容性：这是纯追加字段。旧文件没有该键 → 解码为 null → 行为与升级前完全一致；
     * 旧版本应用读到含该键的新文件时会忽略未知键（解码只取已知键），因此不会 fail-closed，
     * 只是退化为"无门控"，这正是唯一安全的降级方向（宁可多触发一次，也不会丢失计划）。
     */
    val gate: WorkflowScheduleGate? = null,
    /**
     * 上次真正触发时记录下来的观测值，作为下一次变化量比较的基准。
     * null 表示还没有基准：门控判定的首次触发会建立基准（见 WorkflowScheduleGateEvaluator）。
     */
    val lastGateObserved: Double? = null
) {
    init {
        require(definitionId.isNotBlank()) { "schedule definitionId must not be blank" }
        require(version >= 1L) { "schedule version must be positive" }
        require(lastGateObserved == null || lastGateObserved.isFinite()) {
            "schedule lastGateObserved must be a finite number"
        }
    }
}

sealed interface WorkflowScheduleClaim {
    data object Claimed : WorkflowScheduleClaim

    /** The slot is not newer than the last delivered one (already handled or clock rollback). */
    data object Stale : WorkflowScheduleClaim

    data object NotFound : WorkflowScheduleClaim
}

/**
 * Durable schedule rows plus an atomic latest-slot claim (N22).
 *
 * The claim is at-most-once per slot: it is committed **before** the workflow starts, so a crash
 * cannot double-fire a slot. A failed execution still consumes the slot; callers must surface the
 * failure instead of silently retrying.
 */
interface WorkflowScheduleStore {
    suspend fun load(): List<WorkflowScheduleRecord>

    suspend fun put(record: WorkflowScheduleRecord)

    /** Deletes one schedule; false when it did not exist. History and receipts are untouched. */
    suspend fun remove(definitionId: String, version: Long): Boolean

    /** Seeds an uninitialized schedule without executing it. */
    suspend fun seed(definitionId: String, version: Long, nowMillis: Long): Boolean

    suspend fun claim(
        definitionId: String,
        version: Long,
        slotKey: String,
        slotMillis: Long
    ): WorkflowScheduleClaim
}

internal object WorkflowScheduleZone {
    fun zone(text: String): ZoneId = ZoneId.of(text)

    fun day(text: String): DayOfWeek = DayOfWeek.valueOf(text)

    fun time(hour: Int, minute: Int): LocalTime = LocalTime.of(hour, minute)
}

/**
 * 播种占位键：`lastSlotKey` 等于它表示"只做过首次种子，从未真正交付"。
 *
 * 为什么必须由门控识别它：播种会把 `lastDeliveredMillis` 填成当前时刻，
 * 若把它当成"上次真正触发"，"每天最多一次"会把播种当天判成"当天已触发"，
 * 导致新计划在创建当天永远不执行；阈值门控也会把不存在的一次触发当作比较基准。
 */
internal const val SEED_SLOT_KEY = "seed"
