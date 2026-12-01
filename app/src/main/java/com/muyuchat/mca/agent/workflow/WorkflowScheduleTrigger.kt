package com.muyuchat.mca.agent.workflow

import com.muyuchat.core.agent.runtime.workflow.WorkflowScheduleCalculator
import java.time.ZoneId
import kotlinx.coroutines.CancellationException

/**
 * 条件门控的观测源。
 *
 * 为什么是"注入的端口"而不是直接读某个具体来源：观测值（例如某文件的指纹、某个计数）属于
 * 调用方拥有的领域数据，调度器不应当知道它从哪来；没有接入观测源时返回 null，
 * 门控会给出明确的 NO_OBSERVATION 不可触发原因，而不是静默按"没变化"放行。
 */
fun interface WorkflowScheduleObservationSource {
    suspend fun observedValue(record: WorkflowScheduleRecord): Double?
}

sealed interface WorkflowTriggerOutcome {
    val definitionId: String
    val version: Long

    data class Seeded(
        override val definitionId: String,
        override val version: Long
    ) : WorkflowTriggerOutcome

    data class Idle(
        override val definitionId: String,
        override val version: Long
    ) : WorkflowTriggerOutcome

    data class Executed(
        override val definitionId: String,
        override val version: Long,
        val slotMillis: Long,
        val result: WorkflowExecutionResult
    ) : WorkflowTriggerOutcome

    data class Skipped(
        override val definitionId: String,
        override val version: Long,
        val reason: String
    ) : WorkflowTriggerOutcome

    data class Failed(
        override val definitionId: String,
        override val version: Long,
        val slotMillis: Long,
        val errorCode: String,
        val safeMessage: String
    ) : WorkflowTriggerOutcome
}

/**
 * Schedule trigger over [WorkflowExecutionService] (N22).
 *
 * Semantics: the first tick only **seeds** an uninitialized schedule (no historical fire); later
 * ticks claim at most the most recent missed slot and start that fixed definition version. The slot
 * is claimed before execution, so at-most-once is preserved even if the workflow fails or the
 * process dies; failures are reported, never silently retried in the same slot.
 */
class WorkflowScheduleTrigger(
    private val store: WorkflowScheduleStore,
    private val executor: suspend (WorkflowExecutionRequest, Long) -> WorkflowExecutionResult,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Deterministic run id for one (definition, version, slot). Production passes a checkpoint-safe
     * id derived from a digest; the default preserves the historical readable form for callers that
     * already guarantee a safe definition id.
     */
    private val runIdFactory: (definitionId: String, version: Long, slotMillis: Long) -> String =
        { definitionId, _, slotMillis -> "wfrun-" + definitionId + "-" + slotMillis },
    /**
     * 门控观测源；null 表示调用方没有接入观测（此时仍按记录的 gate 配置判定，
     * 但阈值门控会因为"无观测值"明确判为不可触发）。
     */
    private val observations: WorkflowScheduleObservationSource? = null,
    /** 区间型计划本身不带时区，"每天最多一次"的自然日边界用它切分。 */
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
) {
    suspend fun runDue(): List<WorkflowTriggerOutcome> {
        val now = clock()
        val records = store.load().sortedWith(compareBy({ it.definitionId }, { it.version }))
        val outcomes = ArrayList<WorkflowTriggerOutcome>(records.size)
        for (record in records) {
            if (!record.enabled) {
                outcomes += WorkflowTriggerOutcome.Skipped(
                    record.definitionId,
                    record.version,
                    "disabled"
                )
                continue
            }
            val last = record.lastDeliveredMillis
            if (last == null) {
                store.seed(record.definitionId, record.version, now)
                outcomes += WorkflowTriggerOutcome.Seeded(record.definitionId, record.version)
                continue
            }
            val slot = WorkflowScheduleCalculator.latestMissedOccurrence(record.schedule, last, now)
            if (slot == null) {
                outcomes += WorkflowTriggerOutcome.Idle(record.definitionId, record.version)
                continue
            }
            // 门控先于认领：被拦下时不消耗时段，下一个 tick 还能重新判定。
            // 若先认领再判断，被门控拦下的时段会被永久消费，计划会悄悄停止执行。
            val gate = record.gate
            val gateActive = gate != null && gate.enabled
            val observed: Double? = if (gateActive) observeValue(record) else null
            // 播种不是一次真正的触发：否则"每天最多一次"会把播种当天判成已触发，
            // 新计划在创建当天永远等不到第一次执行。
            val lastFiredForGate = last.takeIf { record.lastSlotKey != SEED_SLOT_KEY }
            val gateDecision = if (gateActive && gate != null) {
                WorkflowScheduleGateEvaluator.evaluate(
                    gate = gate,
                    candidateMillis = slot,
                    zone = WorkflowScheduleGateEvaluator.zoneOf(record.schedule, zoneProvider()),
                    observedValue = observed,
                    lastFiredMillis = lastFiredForGate,
                    lastObservedAtFire = record.lastGateObserved
                )
            } else {
                WorkflowScheduleGateDecision.Allow()
            }
            if (gateDecision is WorkflowScheduleGateDecision.Block) {
                outcomes += WorkflowTriggerOutcome.Skipped(
                    record.definitionId,
                    record.version,
                    "gate:" + gateDecision.reason.code
                )
                continue
            }
            val slotKey = slot.toString()
            when (store.claim(record.definitionId, record.version, slotKey, slot)) {
                WorkflowScheduleClaim.Stale -> outcomes += WorkflowTriggerOutcome.Skipped(
                    record.definitionId,
                    record.version,
                    "slot already handled"
                )
                WorkflowScheduleClaim.NotFound -> outcomes += WorkflowTriggerOutcome.Skipped(
                    record.definitionId,
                    record.version,
                    "schedule disappeared"
                )
                WorkflowScheduleClaim.Claimed -> {
                    // 认领成功后立刻记下本次的观测基准：这正是刚才"允许触发"的判断依据。
                    // 放到执行之后才写，进程若在执行中死亡，基准会停留在更早一次，阈值比较被放大。
                    persistGateBaseline(record, observed, gate)
                    val result = try {
                        executor(
                            WorkflowExecutionRequest(
                                definitionId = record.definitionId,
                                version = record.version,
                                runId = runIdFactory(record.definitionId, record.version, slot),
                                agentTaskPlan = record.agentTask
                            ),
                            slot
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        outcomes += WorkflowTriggerOutcome.Failed(
                            record.definitionId,
                            record.version,
                            slot,
                            "WF_TRIGGER_FAILED",
                            "The scheduled workflow could not be started."
                        )
                        continue
                    }
                    outcomes += WorkflowTriggerOutcome.Executed(
                        record.definitionId,
                        record.version,
                        slot,
                        result
                    )
                }
            }
        }
        return outcomes
    }

    /** 观测源缺失或抛错时按"没有观测值"处理，让门控给出明确的不可触发原因。 */
    private suspend fun observeValue(record: WorkflowScheduleRecord): Double? {
        val source = observations ?: return null
        return try {
            source.observedValue(record)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 把本次触发时的观测值写成下一次的阈值基准。
     *
     * 必须重新读取该行再写回：认领刚刚改写过 lastDeliveredMillis/lastSlotKey，
     * 用 tick 开始时的旧快照回写会把认领结果抹掉，导致时段被重复执行。
     * 基准写入失败不回滚已完成的触发（时段已经认领、执行已经发生），
     * 只是下一次比较仍用更早的基准——宁可少触发一次，也不重复执行。
     */
    private suspend fun persistGateBaseline(
        record: WorkflowScheduleRecord,
        observed: Double?,
        gate: WorkflowScheduleGate?
    ) {
        if (gate?.deltaThreshold == null || observed == null || !observed.isFinite()) return
        try {
            val fresh = store.load().firstOrNull {
                it.definitionId == record.definitionId && it.version == record.version
            } ?: return
            if (fresh.lastGateObserved == observed) return
            store.put(fresh.copy(lastGateObserved = observed))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 已见文档：基准写入失败只降低下一次比较的精度，不影响 at-most-once 认领权威。
        }
    }
}
