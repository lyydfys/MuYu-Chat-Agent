package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentApproval
import com.muyuchat.core.agent.contract.AgentApprovalStatus
import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentContract
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentJournal
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentQuestion
import com.muyuchat.core.agent.contract.AgentQuestionStatus
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentTaskLifecycle
import com.muyuchat.core.agent.contract.AgentTransition
import com.muyuchat.core.agent.contract.AnswerAgentQuestion
import com.muyuchat.core.agent.contract.AnswerQuestionTransition
import com.muyuchat.core.agent.contract.EditUserInterjection
import com.muyuchat.core.agent.contract.RetractUserInterjection
import com.muyuchat.core.agent.contract.AppendEventsTransition
import com.muyuchat.core.agent.contract.AskQuestionTransition
import com.muyuchat.core.agent.contract.CancelAgentRun
import com.muyuchat.core.agent.contract.ConsumeApprovalTransition
import com.muyuchat.core.agent.contract.ContinueAgentTask
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.contract.PauseAgentRun
import com.muyuchat.core.agent.contract.ResolveAgentApproval
import com.muyuchat.core.agent.contract.StartAgentRun
import com.muyuchat.core.agent.contract.UpdateRunTransition
import com.muyuchat.core.agent.contract.UpsertApprovalTransition
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import com.muyuchat.core.agent.runtime.journal.AgentApprovalReader
import com.muyuchat.core.agent.runtime.journal.AgentCommandLedger
import com.muyuchat.core.agent.runtime.journal.AgentCommandRecord
import com.muyuchat.core.agent.runtime.journal.AgentDispatchExecution
import com.muyuchat.core.agent.runtime.journal.AgentDispatchOutboxEntry
import com.muyuchat.core.agent.runtime.journal.AgentJournalRejectedException
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationLedger
import com.muyuchat.core.agent.runtime.journal.NoAgentToolInvocationLedger
import com.muyuchat.core.agent.runtime.journal.AgentQuestionReader
import com.muyuchat.core.agent.runtime.journal.AgentTaskReader
import com.muyuchat.core.agent.runtime.protocol.AgentHashes
import com.muyuchat.core.agent.runtime.protocol.AgentJsonValues
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

class AgentRunOwner(
    internal val journal: AgentJournal,
    internal val ledger: AgentCommandLedger,
    internal val taskReader: AgentTaskReader,
    internal val questionReader: AgentQuestionReader,
    internal val approvalReader: AgentApprovalReader,
    /**
     * Durable tool-invocation ledger. The production composition injects the Room adapter; the
     * fail-closed default can never record or execute a tool call.
     */
    internal val toolLedger: AgentToolInvocationLedger = NoAgentToolInvocationLedger,
    /**
     * One-shot authorization seam. A resume without it is refused, never executed blindly.
     */
    internal val toolAuthorization: AgentToolAuthorizationPort = NoAgentToolAuthorization,
    internal val specProvider: AgentRunSpecProvider,
    internal val executor: AgentRunExecutor,
    internal val processor: AgentCommandProcessor,
    internal val clock: AgentMonotonicClock,
    /**
     * **持久化时间戳**用的墙钟。
     *
     * 为什么两个钟必须共存（而不是统一成一个）：
     * - [clock] 是单调钟，用于**预算/超时**的差值比较——它不受用户改系统时间影响，
     *   这是安全属性（见 `AgentMonotonicClock` 的 KDoc）；
     * - 这里这个用于**写进数据库**的 `createdAt/updatedAt`——必须是与日历一致的墙钟，
     *   否则读出来是 1970 年。
     *
     * 2026-11-12 真机上确认过这个缺陷：`agent_runs.createdAt = 940773577`（开机后毫秒）
     * 而 `updatedAt = 1794436728605`（墙钟），同一行的两列相差 1900 倍。
     *
     * 默认值取 [clock]，即**保持既有行为**：既有测试夹具用的是单调钟，因此不需要改断言；
     * 生产接线显式传入 `System::currentTimeMillis` 后才得到正确时间戳。
     */
    internal val wallClockMillis: () -> Long = {
        val value = clock.nowMillis()
        AgentWallClockSanity.check(value)
        value
    },
    internal val ids: AgentIdGenerator,
    internal val scope: CoroutineScope,
    internal val attemptRegistry: AgentActiveAttemptRegistry = AgentActiveAttemptRegistry(),
    /**
     * App-scope owner of the real native/network resource fence. Null keeps the historical
     * compatibility contract for owners that own no native resource; production Agent composition
     * must inject the source that consumes the Agent model lease settlement.
     */
    internal val stopSettlementSource: AgentRunStopSettlementSource? = null,
    /**
     * Durable boundary for approval resolution (N03): the approval consume, invocation state and
     * run/ledger transition must commit together. Production injects the shared Room runner.
     */
    internal val transaction: AgentRunTransaction = AgentRunTransaction.Direct,
    /**
     * Outbox hand-off registry (N03 production wiring). When a sink is present, an approved resume is
     * offered to the background dispatch loop instead of being launched inline; the loop calls
     * [dispatchApproved] to consume the exact in-memory authorization. Null keeps the legacy inline
     * launch for tests and harnesses that own no outbox.
     */
    internal val dispatchHandoff: AgentApprovedDispatchHandoff? = null,
    internal val dispatchSink: AgentApprovedDispatchSink? = null,
    /**
     * Durable park/wake tokens (S4). Production injects the Room-backed store; the no-op default
     * keeps harnesses that own no database on the historical in-memory park contract.
     */
    internal val parkTokens: AgentParkTokenStore = NoAgentParkTokenStore,
    internal val stopJoinTimeoutMillis: Long = DEFAULT_STOP_JOIN_TIMEOUT_MILLIS,
    /**
     * 允许同时执行的 run 数。
     *
     * 默认 1：单槽是 ADR 0002 的既有契约，改成集合（见 [AgentAdmissionPlanner]）后仍然保持这个默认值，
     * 只有显式配置才放开并发。放开时需要同时确认 per-run 的设备资源声明，否则两条 run 会抢同一块屏幕。
     */
    internal val maxConcurrentRuns: Int = DEFAULT_MAX_CONCURRENT_RUNS,
    /**
     * Interjection registry shared with the loop coordinator. Defaults to the process-wide global
     * instance for backwards compatibility; tests and isolated owners inject their own instance.
     */
    internal val interjectionQueues: AgentInterjectionQueues = AgentInterjectionQueues.global,
    /** Optional durable interjection persistence store (separate from or shared with queues). */
    internal val interjectionPersistence: AgentInterjectionPersistence? = null,
    /**
     * Optional best-effort attempt-level model steering callback. Never cancels the whole run;
     * called only when a fresh (non-duplicate) steering interjection arrives mid-attempt.
     */
    internal val interruptActiveModelAttempt: ((String) -> Boolean)? = null,
    /** Optional listener invoked outside locks when a terminal close rejects unsettled entries. */
    internal val onUnsettledInterjections: ((runId: String, closure: InterjectionTerminalClosure) -> Unit)? = null,
    /**
     * Optional attempt-scoped steering callback carrying exact `(taskId, runId, epoch, attemptId)`.
     * When non-null, ONLY this callback is invoked and [interruptActiveModelAttempt] is skipped.
     */
    internal val interruptActiveModelAttemptTarget: ((SteeringInterruptTarget) -> Boolean)? = null,
    /**
     * Optional callback invoked strictly outside locks when claimed interjections are genuinely
     * included in a completed model request.
     */
    internal val onInterjectionsApplied: ((runId: String, commandIds: List<String>, detail: String) -> Unit)? = null
) {
    init {
        require(stopJoinTimeoutMillis > 0L) { "stopJoinTimeoutMillis must be positive" }
        require(maxConcurrentRuns >= 1) { "maxConcurrentRuns must be at least 1" }
    }
    internal val codec: StrictJsonCodec = StrictAgentJsonCodec()
    internal val waiting = ArrayDeque<String>()
    internal val suspended = HashMap<String, AgentLoopTranscript>()
    internal val pendingApprovals = HashMap<String, PendingApprovalExecution>()
    /**
     * Exact in-memory resume for a run that already committed `RUNNING` after a park (user answer or
     * approval decision) while the single admission slot is owned by another run (S2/WF-17).
     *
     * The resume is one-shot: [promote] consumes it, re-checks the durable epoch and `RUNNING` state,
     * and never executes when they no longer match. It is process memory only — durable park/wake
     * tokens are NOT implemented yet (S4).
     */
    internal val pendingResumes = HashMap<String, PendingOwnerResume>()
    /**
     * In-flight STOPPING settlement waiters. The serial command processor is the only caller that
     * inserts; the waiter coroutine removes itself. The lazy job is registered before it starts so
     * a repeated cancel cannot start a duplicate settlement.
     */
    internal val stopWaiters = HashMap<String, Job>()
    /** Last typed settlement received for a STOPPING run; diagnostics/tests, not a second writer. */
    internal val stopSettlements = java.util.concurrent.ConcurrentHashMap<String, AgentStopSettlementReceipt>()
    internal val interjectionArbitrationLock = Any()
    internal val unsettledClosures = LinkedHashMap<String, List<UnsettledInterjectionSnapshot>>()
    internal val effectiveInterjectionPersistence: AgentInterjectionPersistence?
        get() = interjectionPersistence ?: interjectionQueues.persistence

    /**
     * 正在执行的 run 集合，键是 runId。
     *
     * ## 为什么从单值改成集合
     *
     * 单槽是 ADR 0002 的刻意选择，但它直接造成「第二个任务不开始」——用户在一个会话里跑 Agent 时，
     * 另一个会话发起的任务只会排队，界面上表现为没反应。改成集合后由
     * [AgentAdmissionPlanner] 决定这一轮放行哪些；默认上限仍是 1，行为与旧实现一致，
     * 放开上限是独立的一步。
     */
    internal val activeExecutions = java.util.concurrent.ConcurrentHashMap<String, ActiveExecution>()

    /** 按冻结绑定推导「这次推理争用哪份本地模型」；云端返回 null（不争用本机模型）。 */
    internal val modelResources: AgentModelResourceKeyResolver = AgentModelResourceKeyResolver()

    /** 当前在跑的 run；单槽语义下就是唯一那个。保留这个读口，调用方不必都知道并发。 */
    internal val active: ActiveExecution? get() = activeExecutions.values.firstOrNull()

    /** 在跑的 run 数。并发放开后 [active] 只代表其中一个。 */
    internal val activeCount: Int get() = activeExecutions.size

    /** 按 runId 取执行槽；多 run 并发时用来回答「这个 run 是不是还在跑」。 */
    internal fun activeExecution(runId: String): ActiveExecution? = activeExecutions[runId]

    /** 占住一个执行槽。 */
    internal fun admitExecution(execution: ActiveExecution) {
        activeExecutions[execution.runId] = execution
        activeRunIdValue = execution.runId
    }

    /** 执行任务启动后把 job 挂上来，供取消路径 join。 */
    internal fun attachJob(runId: String, job: kotlinx.coroutines.Job) {
        activeExecutions[runId]?.let { activeExecutions[runId] = it.copy(job = job) }
    }

    /** 释放某个 run 的执行槽，返回被移除的记录；重复释放是无副作用的空操作。 */
    internal fun releaseExecution(runId: String): ActiveExecution? {
        val removed = activeExecutions.remove(runId)
        if (activeRunIdValue == runId) {
            activeRunIdValue = activeExecutions.keys.firstOrNull()
        }
        return removed
    }

    @Volatile
    internal var activeRunIdValue: String? = null

    suspend fun createTask(command: CreateAgentTask): AgentCommandResult =
        serial(AgentCommandPriority.NORMAL) { createTaskLocked(command) }

    suspend fun startRun(command: StartAgentRun): AgentCommandResult =
        serial(AgentCommandPriority.NORMAL) { startRunLocked(command) }

    suspend fun requestPause(command: PauseAgentRun): AgentCommandResult =
        serial(AgentCommandPriority.CONTROL) { pauseLocked(command) }

    suspend fun requestCancel(command: CancelAgentRun): AgentCommandResult =
        serial(AgentCommandPriority.CONTROL) { cancelLocked(command) }

    suspend fun continueTask(command: ContinueAgentTask): AgentCommandResult =
        serial(AgentCommandPriority.NORMAL) { continueLocked(command) }

    suspend fun answerQuestion(command: AnswerAgentQuestion): AgentCommandResult =
        serial(AgentCommandPriority.NORMAL) { answerLocked(command) }

    /** 撤回一条尚未被 drain 的插话（缓冲副作用，不推进 revision）。 */
    suspend fun retractInterjection(command: RetractUserInterjection): AgentCommandResult =
        serial(AgentCommandPriority.NORMAL) { retractInterjectionLocked(command) }

    /** 改写一条尚未被 drain 的插话（缓冲副作用，不推进 revision）。 */
    suspend fun editInterjection(command: EditUserInterjection): AgentCommandResult =
        serial(AgentCommandPriority.NORMAL) { editInterjectionLocked(command) }

    suspend fun resolveApproval(command: ResolveAgentApproval): AgentCommandResult =
        serial(AgentCommandPriority.NORMAL) { approvalLocked(command) }

    /**
     * Reports the final resource settlement for a STOPPING run. This is the late-proof entry point
     * for an app-scope executor that proves quiescence after the bounded first settlement query.
     *
     * The receipt is checked against the persisted run id + epoch and the STOPPING state, so a
     * late proof can neither settle another run nor revive a terminal one. Repeated receipts are
     * idempotent: the CANCELLED terminal is written at most once.
     */
    suspend fun reportStopSettlement(receipt: AgentStopSettlementReceipt): AgentCommandResult =
        serial(AgentCommandPriority.CONTROL) { applyStopSettlementReceipt(receipt) }

    /**
     * Consumes one outbox dispatch row by starting the run loop with the exact in-memory
     * authorization published by the approval command.
     *
     * The call is serialized with every other owner command and never consumes an approval, creates
     * an executor or reconstructs authority from storage. When no live authorization matches the row
     * it returns [AgentDispatchExecution.Refused] with zero side effects.
     */
    suspend fun dispatchApproved(entry: AgentDispatchOutboxEntry): AgentDispatchExecution {
        val outcome = processor.submit(AgentCommandPriority.CONTROL) { dispatchApprovedLocked(entry) }
        return when (outcome) {
            is AgentProcessorResult.Completed -> outcome.value
            is AgentProcessorResult.Rejected -> AgentDispatchExecution.Refused(
                outcome.error.code,
                outcome.error.safeMessage
            )
        }
    }

    /**
     * Validates one durable park wake without executing a resume.
     *
     * The token only keeps a WAITING_APPROVAL/WAITING_USER run resumable across process death; a
     * wake never reconstructs a one-shot authorization. Repeated wakes for the same parked run are
     * side-effect free, and a token whose epoch/revision no longer matches the run row is retired
     * with a typed stale result.
     */
    suspend fun wakeParked(runId: String, wakeId: String): AgentParkWakeResult {
        val outcome = processor.submit(AgentCommandPriority.CONTROL) {
            wakeParkedLocked(runId, wakeId)
        }
        return when (outcome) {
            is AgentProcessorResult.Completed -> outcome.value
            is AgentProcessorResult.Rejected -> AgentParkWakeResult.Stale(
                runId,
                outcome.error.code,
                outcome.error.safeMessage
            )
        }
    }

    /** Non-suspending stale-callback guard used by model adapters. */
    fun acceptAttemptCallback(callback: AgentAttemptResultCallback): AgentAttemptCallbackDecision {
        // 并发下不能只看「当前那个」：回调可能属于另一条在跑的 run，必须按 runId 对上。
        val current = activeExecution(callback.identity.runId)
            ?: return AgentAttemptCallbackDecision.Stale(
                AgentErrorCodes.RESOURCE_LEASE_LOST,
                "No run is active."
            )
        if (callback.identity.runId != current.runId) {
            return AgentAttemptCallbackDecision.Stale(
                AgentErrorCodes.RESOURCE_LEASE_LOST,
                "The callback belongs to a different run."
            )
        }
        if (callback.identity.epoch != current.epoch) {
            return AgentAttemptCallbackDecision.Stale(
                AgentErrorCodes.RESOURCE_LEASE_LOST,
                "The callback epoch is stale."
            )
        }
        return attemptRegistry.verify(callback.identity)
    }

    fun activeRunId(): String? = activeRunIdValue

    /**
     * Buffers text the user typed while [runId] is running; the loop reads it at the next step
     * boundary ("interject, read before the next step").
     *
     * Lives on the owner because it is the only object the UI/host holds for a live run; the queue
     * registry is injected through [interjectionQueues] and shared with the loop coordinator.
     *
     * Refused (returns false, nothing queued) when [runId] is not the run currently in the single
     * admission slot: text typed for a queued or already-finished run would be delivered to the wrong
     * turn. A false return value from an accepted-but-evicting enqueue is propagated as-is.
     */
    fun enqueueInterjection(runId: String, text: String): Boolean =
        enqueueInterjectionAtomic(runId, text)

    /** Command-id deduplicated interjection offer gated atomically on the active execution slot. */
    fun offerInterjection(runId: String, commandId: String, text: String): AgentInterjectionEnqueue? =
        offerInterjectionAtomic(
            runId = runId,
            commandId = commandId,
            text = text
        )

    /**
     * Metadata-carrying deduplicated interjection offer arbitrated atomically against run closure.
     *
     * Note: [expectedRunRevision] is recorded on the receipt and persisted record as audit metadata;
     * non-suspending live offers do not reject solely because intermediate journal events bumped the
     * revision during a step (strict journal revision checks apply to serial retract/edit commands).
     */
    fun offerInterjection(
        runId: String,
        commandId: String,
        text: String,
        chatSessionId: String? = null,
        taskId: String? = null,
        expectedRunRevision: Long? = null
    ): AgentInterjectionEnqueue? = offerInterjectionAtomic(
        runId = runId,
        commandId = commandId,
        text = text,
        chatSessionId = chatSessionId,
        taskId = taskId,
        expectedRunRevision = expectedRunRevision
    )

    /** Attempts to preempt the active model inference attempt for steering (epoch-isolated). */
    fun requestSteeringInterrupt(runId: String, expectedEpoch: Long? = null): Boolean =
        requestSteeringInterruptForActive(runId, expectedEpoch)

    /** Unapplied (`QUEUED` or `CLAIMED`) records for [runId] recovered from durable persistence. */
    fun recoverUnappliedInterjections(runId: String): List<PersistedInterjectionRecord> =
        effectiveInterjectionPersistence?.listUnappliedForRun(runId).orEmpty()

    /** Unapplied (`QUEUED` or `CLAIMED`) records for [taskId] recovered from durable persistence. */
    fun unappliedInterjectionsForTask(taskId: String): List<PersistedInterjectionRecord> =
        effectiveInterjectionPersistence?.listUnappliedForTask(taskId).orEmpty()

    /**
     * Marks unapplied records from a prior process as surfaced once so subsequent startup
     * recoveries never re-surface or double-execute them.
     *
     * Callers should only pass ids classified as `SURFACE_TO_CHAT_UNAPPLIED` or
     * `CANCELLED_DISPOSITION` by [AgentInterjectionRecoveryClassifier]; use
     * [restoreRecoveredToQueue] for runnable runs and leave paused/waiting/review items intact.
     */
    fun markRecoveredSurfaced(runId: String, interjectionIds: Collection<String>): Int =
        markRecoveredSurfacedInternal(runId, interjectionIds)

    /**
     * Idempotently restores recovered `QUEUED`/`CLAIMED` interjections for [runId] back into the
     * live queue without duplicating `commandId`s or resurrecting terminal/closed records.
     */
    fun restoreRecoveredToQueue(
        runId: String,
        records: List<PersistedInterjectionRecord>
    ): Int = restoreRecoveredToQueueInternal(runId, records)

    /**
     * Classifies [records] against [runState] via [AgentInterjectionRecoveryClassifier] and applies
     * the safe cold-start action:
     * - restores runnable/queued/interrupted records to the queue,
     * - keeps paused/approval/user-answer/review records untouched durably,
     * - marks only succeeded/cancelled records as surfaced so they are not re-surfaced.
     */
    fun applyRecoveryDisposition(
        runId: String,
        runState: AgentRunState?,
        records: List<PersistedInterjectionRecord>
    ): Int = applyRecoveryDispositionInternal(runId, runState, records)

    /** Unsettled entries captured when [runId] closed for a terminal/stopped state. */
    fun unsettledInterjectionsOnClose(runId: String): List<UnsettledInterjectionSnapshot> =
        unsettledEntriesSnapshot(runId)

    /** Read-only status query for one interjection inside [runId]. */
    fun interjectionStatus(runId: String, interjectionId: String): InterjectionStatus? =
        interjectionQueues.statusOf(runId, interjectionId)

    /** Read-only count of queued undelivered interjections for [runId]. */
    fun pendingInterjectionCount(runId: String): Int =
        interjectionQueues.pendingCount(runId)

    /** Read-only check for queued or claimed-but-unsettled interjections. */
    fun hasUnappliedInterjections(runId: String): Boolean =
        interjectionQueues.hasUnapplied(runId)

    /** Read-only view of the pending interjections for [runId]; never consumes them. */
    fun pendingInterjections(runId: String): List<String> =
        interjectionQueues.pending(runId)

    /** Read-only view of queued/claimed interjection entries (ids, versions, statuses) for [runId]. */
    fun pendingInterjectionEntries(runId: String): List<PendingInterjection> =
        interjectionQueues.pendingEntries(runId)

    fun close() {
        synchronized(stopWaiters) {
            stopWaiters.values.forEach { waiter -> waiter.cancel() }
            stopWaiters.clear()
        }
        stopSettlements.clear()
        processor.close()
    }

    private suspend fun serial(
        priority: AgentCommandPriority,
        block: suspend () -> AgentCommandResult
    ): AgentCommandResult {
        val outcome = processor.submit(priority) { block() }
        return when (outcome) {
            is AgentProcessorResult.Completed -> outcome.value
            is AgentProcessorResult.Rejected -> AgentCommandResult.Rejected(outcome.error)
        }
    }

    // ------------------------------------------------------------------------------------------
    // Commands (all invoked from the serial processor context).
    // ------------------------------------------------------------------------------------------

}

internal data class ActiveExecution(
        val runId: String,
        val epoch: Long,
        val job: Job?,
        /**
         * 这条 run 争用的**本地模型资源键**（云端为 null）。
         *
         * 按 run 记录而不是每次再查库：准入判断是每轮调度都要走的热路径，而绑定在 run 创建时
         * 就冻结了 —— 一个字段足够，也不引入第二次读取。
         */
        val modelKey: AgentDeviceResourceLock.ResourceKey? = null,
        val revision: Long = 0L,
        val taskId: String? = null
    )

internal data class PendingApprovalExecution(
        val approvalId: String,
        val invocationId: String,
        val callHash: String,
        val toolKey: String
    )

/** Which park the queued resume resumes; used only to pick the fail-closed pause reason. */
internal enum class PendingResumeKind { ANSWER, APPROVAL }

/**
 * One exact, in-memory-only resume that is queued behind the single owner admission slot.
 *
 * [epoch] is captured from the durable `RUNNING` row committed by the answer/approval command; the
 * promotion path replays it against the current row so a resume can never start for another epoch.
 * [invocationId] is set only for an approved tool resume, whose never-executed invocation must be
 * settled `NOT_EXECUTED` if the resume is dropped.
 */
internal data class PendingOwnerResume(
        val runId: String,
        val epoch: Long,
        val resume: AgentLoopResume,
        val kind: PendingResumeKind,
        val invocationId: String? = null
    ) {
        init {
            require(epoch > 0L) { "pending resume epoch must be positive" }
        }

        /** Recoverable pause reason written when this resume can never be executed. */
        val failClosedReason: AgentPauseReason
            get() = if (kind == PendingResumeKind.APPROVAL) {
                AgentPauseReason.APPROVAL_STALE
            } else {
                AgentPauseReason.INTERRUPTED
            }
    }

/**
 * 默认并发上限：2（ADR 0013 方案 B 的建议值）。
 *
 * ## 为什么现在可以放开
 *
 * 放开的前提是"两条 run 不会互相打断"，由两层保证：
 *
 * 1. **物理屏在工具层就是通配互斥**（`AgentDeviceResourceKeyResolver` 一律返回
 *    `(screen, "*")`）：任何两条会碰物理屏的调用必然串行，后来的那条拿到 `RESOURCE_BUSY`
 *    并结算为 `NOT_EXECUTED`，模型可以稍后重试 —— 不会出现"两条轮流切前台、谁也做不成"；
 * 2. **隐藏虚拟屏按会话分块**（`ShellAgentVirtualScreenPort` 每个 sessionKey 一块显示），
 *    两条 run 各看各的画面，本就不该互相阻塞。
 *
 * ## 为什么不是"按资源精确准入"
 *
 * run 创建时并不知道自己会操作哪个 App（目标由模型在运行时决定）。在那之前按"未知即独占"
 * 处理会让并发从未发生 —— 与单槽没有区别。所以当前形态是：**准入只看容量，
 * 资源冲突在执行时刻由工具层裁决**。这也是 `AgentDeviceResourceLock` 原本的设计
 * （拿不到就如实说忙，不阻塞排队）。
 */
internal const val DEFAULT_MAX_CONCURRENT_RUNS: Int = 2

internal const val AGENT_RUN_OWNER_CORRELATION_ID = "agent-run-owner"
