package com.muyuchat.mca.agent.composition

import com.muyuchat.mca.agent.reliability.AgentApprovalOutboxLedger
import com.muyuchat.mca.agent.reliability.AgentOutboxBackgroundLoop
import com.muyuchat.mca.agent.reliability.BackgroundLoopApprovedDispatchSink
import com.muyuchat.mca.agent.reliability.OwnerApprovedDispatchExecutor
import com.muyuchat.core.agent.runtime.journal.AgentDispatchOutboxDispatcher
import com.muyuchat.core.agent.runtime.journal.AgentDispatchStartupReconciler
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentCreationReceipt
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentModelPort
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentWorkspaceCommands
import com.muyuchat.core.agent.contract.AgentWorkspaceQueries
import com.muyuchat.core.agent.contract.AnswerAgentQuestion
import com.muyuchat.core.agent.contract.CancelAgentRun
import com.muyuchat.core.agent.contract.ContinueAgentTask
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.PauseAgentRun
import com.muyuchat.core.agent.contract.ResolveAgentApproval
import com.muyuchat.core.agent.contract.StartAgentRun
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.journal.AgentJournalRejectedException
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedSystemPromptBuilder
import com.muyuchat.core.agent.runtime.protocol.AgentNativeTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.PromptedV1Decoder
import com.muyuchat.core.agent.runtime.protocol.PromptedV1TurnDecoder
import com.muyuchat.core.agent.runtime.run.AgentActiveAttemptRegistry
import com.muyuchat.core.agent.runtime.run.executeSameRootFrame
import com.muyuchat.core.agent.runtime.run.AgentArtifactVerifier
import com.muyuchat.core.agent.runtime.run.AgentBudgetPolicy
import com.muyuchat.core.agent.runtime.run.AgentCommandProcessor
import com.muyuchat.core.agent.runtime.run.AgentFrozenCommandHook
import com.muyuchat.core.agent.runtime.run.AgentIdGenerator
import com.muyuchat.core.agent.runtime.run.AgentMonotonicClock
import com.muyuchat.core.agent.runtime.run.AgentDeviceResourceKeyResolver
import com.muyuchat.core.agent.runtime.run.AgentPromptedLoopCoordinator
import com.muyuchat.core.agent.runtime.run.AgentRunOwner
import com.muyuchat.core.agent.runtime.run.AgentRunExecutor
import com.muyuchat.core.agent.runtime.run.AgentRunEventWriter
import com.muyuchat.core.agent.runtime.run.AgentRunSpecProvider
import com.muyuchat.core.agent.runtime.run.AgentRunStopSettlementSource
import com.muyuchat.core.agent.runtime.run.AgentRunToolCatalogProvider
import com.muyuchat.core.agent.runtime.run.AgentLoopResult
import com.muyuchat.core.agent.runtime.run.AgentLoopTranscript
import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.mca.agent.tools.PipelineWorkflowToolGateway
import com.muyuchat.mca.agent.tools.WorkflowToolGatewayFactory
import com.muyuchat.mca.agent.workflow.AgentWorkflowDefinitionStore
import com.muyuchat.mca.agent.workflow.AgentWorkflowGraphRunExecutor
import com.muyuchat.mca.agent.workflow.WorkflowExecutionService
import com.muyuchat.mca.agent.workflow.WorkflowToolGateway
import com.muyuchat.mca.agent.workflow.WorkflowToolOutcome
import com.muyuchat.core.agent.runtime.run.AgentStopSettlementReceipt
import com.muyuchat.core.agent.runtime.run.AgentSystemMonotonicClock
import com.muyuchat.core.agent.runtime.run.UuidAgentIdGenerator
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import com.muyuchat.mca.agent.data.AgentTaskCreationOutcome
import com.muyuchat.mca.agent.data.ObservingAgentJournal
import com.muyuchat.mca.agent.data.reportingAgentTurnSummaries
import com.muyuchat.mca.agent.projection.AgentTurnSummarySink
import com.muyuchat.mca.agent.data.export.AgentPackageResult
import com.muyuchat.mca.agent.data.quota.AgentCancelOutcome
import com.muyuchat.mca.agent.data.quota.AgentTaskDeletionResult
import com.muyuchat.mca.agent.data.quota.AgentTaskDeletionRetryResult
import com.muyuchat.mca.agent.data.quota.AgentWorkspaceGcResult
import com.muyuchat.mca.agent.platform.AgentStartupRecovery
import kotlinx.coroutines.CoroutineScope

/**
 * The one production Agent run owner for this app process.
 *
 * Wiring rule: this class owns no model/engine/native handle. The model port is the K04 adapter
 * (same engine + same facade), the tool catalog is an immutable K08 snapshot, and [commandHook] is
 * the K07 freeze/decide seam. It is constructed once per composition scope; the page receives only
 * [queries] and this object as [AgentWorkspaceCommands].
 */
class AgentRuntimeAssembly(
    private val data: AgentDataAssembly,
    private val modelPort: AgentModelPort,
    private val toolCatalogProvider: AgentRunToolCatalogProvider,
    private val commandHook: AgentFrozenCommandHook,
    /** K07 broker: the single one-shot approval consume point used by the owner resume path. */
    permissionBroker: com.muyuchat.mca.agent.security.AgentPermissionBroker,
    private val scope: CoroutineScope,
    runObserver: ((AgentRun) -> Unit)? = null,
    private val clock: AgentMonotonicClock = AgentSystemMonotonicClock,
    /**
     * 持久化时间戳用的墙钟。
     *
     * 与 [clock]（单调钟，用于预算/超时差值）分开：写进数据库的 `createdAt/updatedAt`
     * 必须与日历一致。默认为真实墙钟；测试可注入固定值。
     */
    /**
     * 生产墙钟。**探针必须挂在这里，不能挂在 `AgentRunOwner.wallClockMillis` 的默认实现上。**
     *
     * ## 为什么（2026-11-13，Round 191-219 的教训）
     *
     * R191 把 `AgentWallClockSanity.check(value)` 加进了 owner 的**默认实现**：
     *
     * ```kotlin
     * internal val wallClockMillis: () -> Long = { clock.nowMillis().also { check(it) } }
     * ```
     *
     * 但生产装配**显式注入**了 `wallClockMillis = wallClock`，于是默认实现**从不执行**——
     * 守卫一次都没跑过，真机上 `MCA-CLOCK` 始终零输出。
     *
     * 这正是 R194 那条静态测试的盲区：它只断言"源码里有 `wallClockMillis = wallClock` 这一行"，
     * 却无法发现"检查挂在一条生产根本不走的路径上"。
     *
     * 所以探针改为包在**注入给 owner 的那个函数**上，生产路径必然经过它。
     */
    private val wallClock: () -> Long = {
        val value = System.currentTimeMillis()
        com.muyuchat.core.agent.runtime.run.AgentWallClockSanity.check(value)
        value
    },
    private val ids: AgentIdGenerator = UuidAgentIdGenerator(),
    /**
     * App-scope owner of the real native/network resource fence (the local Agent model lease
     * accounting). It must be injected by the production composition so a stopped run is only
     * CANCELLED after the exact execution is proven quiescent.
     */
    private val stopSettlementSource: AgentRunStopSettlementSource? = null,
    /**
     * The user's persisted ALLOW/ASK/FORBID policy. The hook denies/auto-allows before a prompt is
     * created, and the authorization adapter re-reads it so a FORBID written while a prompt was
     * visible also stops the click. Default: everything asks.
     */
    private val approvalPolicySource: com.muyuchat.mca.agent.security.AgentToolApprovalPolicySource =
        com.muyuchat.mca.agent.security.AgentToolApprovalPolicySource.DEFAULT,
    /**
     * Dispatches the exact engine stop for a run's live model attempt before the owner cancels the
     * execution job. The owner's own cancel only cancels the coroutine; a local runner that ignores
     * coroutine cancellation would keep its lease and the run could never leave STOPPING.
     */
    private val stopLiveModelAttempts: (suspend (String) -> Boolean)? = null,
    /**
     * N18/N19: the immutable definition store and checkpoint root the graph strategy reads when a
     * run policy pins a workflow version. Both null keeps every normal Agent run on the model loop
     * and makes a workflow-policy run fail closed with a typed reason.
     */
    private val workflowDefinitions: AgentWorkflowDefinitionStore? = null,
    private val workflowCheckpointRoot: java.io.File? = null,
    /**
     * S4 platform wake hint for parks that remain waiting after cold-start recovery. Null keeps
     * harnesses without WorkManager on the in-process sweep only.
     */
    private val parkWakeScheduler: com.muyuchat.mca.agent.workflow.AgentParkWakeScheduler? = null,
    /**
     * Chat-timeline hand-off for a finished Agent run. Defaults to the intentional no-op: no Agent
     * contract type carries a conversation id yet, so a real sink could not resolve one (see
     * [com.muyuchat.mca.agent.projection.AgentTurnSummarySink]).
     */
    private val agentTurnSummarySink: AgentTurnSummarySink =
        com.muyuchat.mca.agent.projection.NoAgentTurnSummarySink,
    /**
     * Bundled operation knowledge ("how to drive WeChat / settings / a browser page") appended to
     * the SYSTEM prompt. [com.muyuchat.core.agent.contract.AgentKnowledgePort.NONE] keeps every
     * prompt byte-identical for harnesses and tests that do not wire the asset index.
     */
    private val knowledgePort: com.muyuchat.core.agent.contract.AgentKnowledgePort =
        com.muyuchat.core.agent.contract.AgentKnowledgePort.NONE,
    /**
     * Explicit user preferences appended to the SYSTEM prompt.
     * [com.muyuchat.core.agent.contract.AgentPreferencePort.NONE] keeps every prompt byte-identical
     * for harnesses and tests that wire no preference memory.
     */
    private val preferencePort: com.muyuchat.core.agent.contract.AgentPreferencePort =
        com.muyuchat.core.agent.contract.AgentPreferencePort.NONE,
    /**
     * Where an explicit preference stated in a task goal is remembered.
     *
     * The goal text *is* the user's message on this path: `CreateAgentTask` is the single entry point
     * through which a user's instruction becomes an Agent run, so this is the only place the
     * extraction can see it exactly once. Null keeps harnesses without a memory extraction-free.
     * Extraction is deduplicated inside the store, so an idempotent command replay stores nothing new.
     */
    private val preferenceMemory: com.muyuchat.mca.agent.knowledge.AgentPreferenceMemory? = null,
    /**
     * Which chat session a created task belongs to.
     *
     * Null keeps every existing construction unchanged. When present, a created task is bound to the
     * caller's session so the run's terminal summary can be written back to that conversation; without
     * it the summary writer correctly stays silent rather than guessing a session.
     */
    private val taskChatBindingStore: com.muyuchat.mca.agent.projection.AgentTaskChatBindingStore? = null,
    /** Fallback session when the command carries none; tests and single-conversation hosts use it. */
    private val chatSessionIdForNewTask: String? = null,
    /** Optional steering preemption hook targeting only the active model attempt of a run. */
    private val interruptActiveModelAttempt: ((String) -> Boolean)? = null,
    /** Exact attempt-scoped steering preemption target (supersedes legacy runId hook when set). */
    private val interruptActiveModelAttemptTarget: ((com.muyuchat.core.agent.runtime.run.SteeringInterruptTarget) -> Boolean)? = null,
    /** Optional callback surfacing unsettled interjections drained at terminal closure. */
    private val onUnsettledInterjections: ((String, com.muyuchat.core.agent.runtime.run.InterjectionTerminalClosure) -> Unit)? = null,
    /** Optional callback emitted after claimed interjections are included in a completed attempt. */
    private val onInterjectionsApplied: ((String, List<String>, String) -> Unit)? = null,
    /**
     * Optional callback persisting a truly terminal run's unapplied interjections visibly into the
     * owning chat session so the user can see and resend/recover them after cold start.
     */
    private val onSurfaceUnappliedToChat: (suspend (
        runId: String,
        chatSessionId: String,
        records: List<com.muyuchat.core.agent.runtime.run.PersistedInterjectionRecord>,
        cancelled: Boolean
    ) -> Unit)? = null,
    /** Current valid composer template id, if any (prevents L0/L1 shortcutting templated runs). */
    private val selectedTemplateIdProvider: () -> String? = { null },
    /** Real full-body context planner hook (e.g. Rust `CONTEXT_PLAN` in `ON` mode). */
    private val contextPlanner: ((com.muyuchat.core.agent.runtime.context.AgentContextPlanInput) -> com.muyuchat.core.agent.runtime.context.AgentContextPlanAdvice?)? = null,
    /** Real protocol pre-scanner hook (e.g. Rust `PROTOCOL_SCAN` in `ON` mode). */
    private val protocolPreScanner: ((String, Boolean) -> com.muyuchat.core.agent.runtime.protocol.ProtocolPreScanDecision)? = null,
    /** Read-only snapshot accessor feeding the L2 fast GUI autonomous engine. */
    private val screenSnapshotProvider: ((String) -> com.muyuchat.mca.agent.gui.GuiObservationSnapshot?)? = null,
    /** Optional event-driven page-change waiter wired to `DshA11yController.awaitPageChange`. */
    private val pageChangeWaiter: (suspend (afterPackage: String, afterWindowId: Int, timeoutMillis: Long) -> Boolean)? = null,
    /** Optional real model tokenizer; null keeps honest `ESTIMATED_UTF8_HEURISTIC` reporting. */
    private val tokenizerForModel: ((String) -> Int)? = null
) : AgentWorkspaceCommands {

    /**
     * 从持久层反查某个会话当前该显示的 run（内存里没有时使用）。
     *
     * 需要 `journal` 与 binding store 两样都只有本类持有，所以这个查询留在这里而不是拆到 ViewModel：
     * 它是一次"跨两张持久表"的读取，放在持有它们的装配根最合适。
     *
     * 任一步失败返回 null：调用方在每秒轮询的路径上，读失败只应让卡片继续不显示。
     */
    internal suspend fun currentRunIdForSession(
        chatSessionId: String,
        scanLimit: Int = 20,
        preferredRunId: String? = null
    ): String? {
        if (chatSessionId.isBlank()) return null
        val store = taskChatBindingStore ?: return null
        val bindings = runCatching { store.all() }.getOrNull() ?: return null
        val nonTerminal = runCatching {
            journal.listNonTerminalRuns(scanLimit).map { snapshot ->
                val awaiting = snapshot.run.state ==
                    com.muyuchat.core.agent.contract.AgentRunState.WAITING_APPROVAL ||
                    snapshot.run.state ==
                    com.muyuchat.core.agent.contract.AgentRunState.WAITING_USER
                com.muyuchat.mca.agent.projection.AgentLiveRunFallback.NonTerminalRun(
                    runId = snapshot.run.runId,
                    taskId = snapshot.run.taskId,
                    updatedAtMillis = snapshot.run.updatedAtMillis,
                    awaitingUser = awaiting,
                    priorityBucket = com.muyuchat.mca.agent.projection.AgentLiveRunFallback.NonTerminalRun
                        .priorityFor(snapshot.run.state.name, awaiting)
                )
            }
        }.getOrNull() ?: return null
        return com.muyuchat.mca.agent.projection.AgentLiveRunFallback.latestForSession(
            nonTerminalRuns = nonTerminal,
            taskToSession = bindings,
            chatSessionId = chatSessionId,
            // 排除早已没有写入者的孤儿 run：否则回退会把 18 小时前死掉的那条当成"当前在跑"。
            //
            // **必须用墙钟**：这里的 `clock` 是 `AgentMonotonicClock`（约 9 亿毫秒 = 开机后经过的
            // 时间），而 `updatedAtMillis` 是墙钟（约 1.79 万亿毫秒 = 2026 年）。两者相比必然满足
            // "now < last"，从而撞进 `AgentRunStaleness` 的时钟倒退保护——陈旧判定永远不会生效。
            // 2026-11-12 真机验证时正是这样：换了墙钟才让那张 18 小时前的孤儿卡消失。
            nowMillis = System.currentTimeMillis(),
            preferredRunId = preferredRunId
        )
    }

    /**
     * 同一会话里**另外还有几条** run 停在等人（不含 [excludeRunId]）。
     *
     * 卡片一次只显示一条；没有这个数字，用户处理完手上这条会以为队列空了。
     * 读失败一律返回 0：这是纯展示信息，不该因为一次读库失败把运行卡拖进异常路径。
     */
    internal suspend fun parkedRunCountForSession(
        chatSessionId: String,
        excludeRunId: String,
        scanLimit: Int = 20
    ): Int {
        if (chatSessionId.isBlank()) return 0
        val store = taskChatBindingStore ?: return 0
        val bindings = runCatching { store.all() }.getOrNull() ?: return 0
        val nonTerminal = runCatching {
            journal.listNonTerminalRuns(scanLimit).map { snapshot ->
                com.muyuchat.mca.agent.projection.AgentLiveRunFallback.NonTerminalRun(
                    runId = snapshot.run.runId,
                    taskId = snapshot.run.taskId,
                    updatedAtMillis = snapshot.run.updatedAtMillis,
                    awaitingUser = snapshot.run.state ==
                        com.muyuchat.core.agent.contract.AgentRunState.WAITING_APPROVAL ||
                        snapshot.run.state ==
                        com.muyuchat.core.agent.contract.AgentRunState.WAITING_USER
                )
            }
        }.getOrNull() ?: return 0
        return com.muyuchat.mca.agent.projection.AgentLiveRunFallback.othersAwaitingUser(
            nonTerminalRuns = nonTerminal,
            taskToSession = bindings,
            chatSessionId = chatSessionId,
            excludeRunId = excludeRunId
        )
    }

    /**
     * Every committed run transition flows through this journal decorator, which is how the app
     * composition drives the foreground-service guard. No polling and no Android type enters runtime.
     *
     * The summary reporter sits *under* the observer so a finished run is reported from the
     * committed `RUN_TERMINAL` append: that append is the only place a run becomes terminal, and
     * decorating the journal keeps the whole feature outside `core`. Its default sink writes
     * nothing until a task→conversation binding exists (see [AgentTurnSummarySink]).
     */
    /** Lock-free per-run execution policy & route-decision index (zero `runBlocking`). */
    internal val taskPolicy = AgentRuntimeTaskPolicy(data.taskPolicyStore)

    private val journal = data.journal
        .reportingAgentTurnSummaries(
            sink = agentTurnSummarySink,
            // run -> task -> conversation. The binding store is the only place the conversation id
            // lives; an unbound run (scheduled, intent, workflow frame) answers null and writes
            // nothing, which keeps an agent summary out of whichever chat happens to be open.
            resolveChatSession = { runId ->
                val store = taskChatBindingStore ?: return@reportingAgentTurnSummaries null
                val taskId = data.journal.readRun(runId)?.run?.taskId ?: return@reportingAgentTurnSummaries null
                store.chatFor(taskId)
            }
        )
        .let { observed ->
            ObservingAgentJournal(observed) { run ->
                if (run.state.isTerminal) taskPolicy.clearRun(run.runId)
                else taskPolicy.bindRun(run.runId, run.taskId)
                runObserver?.invoke(run)
            }
        }

    val queries: AgentWorkspaceQueries = data.queries

    /** One durable park wake through the same owner; the worker never builds a runtime. */
    suspend fun wakeParked(
        runId: String,
        wakeId: String
    ): com.muyuchat.core.agent.runtime.run.AgentParkWakeResult =
        owner.wakeParked(runId, wakeId)

    /** Single durable interjection queue registry shared by owner and loop (never global singleton). */
    private val interjectionQueues = com.muyuchat.core.agent.runtime.run.AgentInterjectionQueues(
        ids = ids,
        persistence = data.interjectionStore,
        wallClockMillis = wallClock,
        onUnsettledClosure = onUnsettledInterjections
    )

    private val attemptRegistry = AgentActiveAttemptRegistry()
    private val dispatchCodec = com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec()
    private val dispatchGuard = com.muyuchat.core.agent.runtime.run.AgentUnifiedDispatchGuard(
        interjectionQueues = interjectionQueues,
        guiGuard = com.muyuchat.core.agent.runtime.run.AgentLoopGuiGuard(dispatchCodec),
        codec = dispatchCodec
    )
    private val budgetPolicy = AgentBudgetPolicy(clock)
    private val serializer = AgentPromptedTranscriptSerializer()
    private val schemaValidator = SupportedToolSchemaValidator()
    private val contextAssembler = AgentContextAssembler(
        serializer,
        nativeSerializer = AgentNativeTranscriptSerializer(),
        contextPlanner = contextPlanner
    )
    // N03 production: approved invocations are enqueued and dispatched by the background loop;
    // the ledger wrapper settles the outbox from the authoritative terminal invocation fact.
    private val toolLedger = AgentApprovalOutboxLedger(data.toolInvocationLedger, data.dispatchOutbox)
    private val toolAuthorization = BrokerAgentToolAuthorization(
        invocations = toolLedger,
        broker = permissionBroker,
        approvalPolicySource = approvalPolicySource
    )

    /** Late-bound so the loop (which needs the owner) can be constructed after the owner. */
    private var dispatchLoop: AgentOutboxBackgroundLoop? = null

    private val dispatchSink = BackgroundLoopApprovedDispatchSink(
        handoff = data.dispatchHandoff,
        wakeTargetProvider = { dispatchLoop },
        outbox = data.dispatchOutbox,
        clock = { clock.nowMillis() }
    )

    private val modelExecutor = AgentPromptedLoopCoordinator(
        localClockAnswer = { _, _ -> null },
        decoderFactory = { keys ->
            PromptedV1TurnDecoder(
                PromptedV1Decoder(
                    availableToolKeys = { keys },
                    protocolPreScanner = protocolPreScanner
                )
            )
        },
        serializer = serializer,
        systemPromptBuilder = com.muyuchat.mca.agent.testing.MinimalDebugPromptBuilder.decorate(
            // 装配器没有 Context；debug 探针只认一个标记文件，路径从进程级应用目录推导。
            java.io.File(
                com.muyuchat.mca.agent.testing.RawModelLogDecorator.appFilesDir(),
                com.muyuchat.mca.agent.testing.MinimalDebugPromptBuilder.MARKER_FILE
            ),
            com.muyuchat.core.agent.runtime.protocol.AgentProtocolSystemPromptBuilder()
        ),
        catalogProvider = toolCatalogProvider,
        schemaValidator = schemaValidator,
        journal = journal,
        toolLedger = toolLedger,
        modelPort = modelPort,
        budgetPolicy = budgetPolicy,
        contextAssembler = contextAssembler,
        commandHook = commandHook,
        artifactVerifier = AgentArtifactVerifier { taskId, artifactIds ->
            val registered = data.artifactReader.readArtifacts(taskId)
                .mapTo(HashSet()) { it.artifactId }
            artifactIds.filterNot(registered::contains)
        },
        ids = ids,
        clock = clock,
        // 事件行与工具调用行同样落库：和 owner 一样注入真实墙钟，
        // 否则同一行的两列来自两套时钟（DEFECT_AGENT_DUAL_CLOCK）。
        wallClockMillis = wallClock,
        attemptRegistry = attemptRegistry,
        knowledgePort = knowledgePort,
        preferencePort = preferencePort,
        // 启用"同一个 App 的屏幕操作串行"。工具名属于 app 层，运行时默认不写死任何键，
        // 所以启用只能在组合根做；默认（空集合）等于关闭。
        deviceResourceKeys = AgentDeviceResourceKeyResolver(
            setOf(com.muyuchat.mca.agent.tools.AgentScreenTool.TOOL_KEY)
        ),
        interjectionQueues = interjectionQueues,
        interruptActiveModelAttempt = interruptActiveModelAttempt,
        interruptActiveModelAttemptTarget = interruptActiveModelAttemptTarget,
        onInterjectionsApplied = onInterjectionsApplied,
        directExecutionOutcomeHook = { directCtx ->
            AgentDirectExecutionRunner.execute(
                ctx = directCtx,
                taskPolicy = taskPolicy,
                selectedTemplateIdProvider = selectedTemplateIdProvider,
                screenSnapshotProvider = screenSnapshotProvider,
                pageChangeWaiter = pageChangeWaiter,
                guiPlanGenerator = ::generateAdvisoryGuiPlan,
                chatIdProvider = { taskId -> taskChatBindingStore?.chatFor(taskId) }
            )
        },
        toolDiscloser = com.muyuchat.core.agent.runtime.run.AgentToolDiscloser { req ->
            if (req.binding.providerId != "local" || req.catalog.size <= 8) {
                com.muyuchat.core.agent.runtime.run.AgentToolDisclosure(
                    expandedDescriptors = req.catalog,
                    compactStubSection = "",
                    stubToolKeys = emptySet(),
                    forceExpandedAll = true,
                    metricsSummary = "full=${req.catalog.size} mode=passthrough",
                    tokenSourceLabel = if (tokenizerForModel != null) "REAL_TOKENIZER" else "ESTIMATED_UTF8_HEURISTIC"
                )
            } else {
                val cleanGoal = com.muyuchat.mca.agent.projection.stripChatHistorySeedHint(req.goal)
                val recent = req.entries
                    .filterIsInstance<com.muyuchat.core.agent.runtime.AgentTranscriptEntry.ToolResult>()
                    .takeLast(2)
                    .map { it.toolKey }
                val hint = (req.entries.lastOrNull() as?
                    com.muyuchat.core.agent.runtime.AgentTranscriptEntry.ProtocolError)?.schemaHintJson
                val selected = com.muyuchat.mca.agent.routing.AgentDynamicToolSelector.selectForStepWithTriggers(
                    goal = cleanGoal,
                    currentSubGoal = req.currentSubGoal,
                    surfacePreference = req.surfacePreference,
                    catalog = req.catalog,
                    recentlyUsedTools = recent,
                    protocolErrorOccurred = req.protocolErrorOccurred,
                    protocolErrorHint = hint,
                    toolErrorOccurred = req.toolErrorOccurred,
                    interjectionClaimed = req.interjectionClaimed,
                    repeatedFailureTools = req.repeatedFailureTools,
                    requestedExpandedTools = req.requestedExpandTools,
                    forceExpandAll = req.forceExpandAll,
                    tokenizer = tokenizerForModel
                )
                val stubSection = com.muyuchat.mca.agent.routing.AgentDynamicToolSelector
                    .renderCompactStubSection(selected)
                val m = selected.metrics
                val summary = "full=${m.fullCatalogTools} expanded=${m.expandedCount} stubs=${m.stubCount} " +
                    "expandedTok=${m.expandedTokens} stubTok=${m.stubTokens} fullTok=${m.fullCatalogTokens} " +
                    "savedTok=${m.savedTokens} source=${m.tokenSource}"
                android.util.Log.i(
                    "MCA-TOOL-DISCLOSE",
                    "$summary err=${req.toolErrorOccurred} protoErr=${req.protocolErrorOccurred} " +
                        "interject=${req.interjectionClaimed} expand=${req.requestedExpandTools.size} " +
                        "forceAll=${req.forceExpandAll}"
                )
                com.muyuchat.core.agent.runtime.run.AgentToolDisclosure(
                    expandedDescriptors = selected.expandedDescriptors.ifEmpty { req.catalog },
                    compactStubSection = stubSection,
                    stubToolKeys = selected.stubDescriptors.mapTo(LinkedHashSet()) { it.toolKey },
                    forceExpandedAll = req.forceExpandAll || selected.stubDescriptors.isEmpty(),
                    metricsSummary = summary,
                    expandedTokens = m.expandedTokens,
                    stubTokens = m.stubTokens,
                    fullCatalogTokens = m.fullCatalogTokens,
                    tokenSourceLabel = m.tokenSource.name
                )
            }
        },
        sharedDispatchGuard = dispatchGuard,
        finalGoalVerifier = AgentL3FinalGoalVerifier
    )

    /**
     * Executes one bounded, attempt-tracked, cancellation-safe model call for L2 autonomous GUI
     * planning or partial replanning under the single `AgentRunOwner`.
     */
    private suspend fun generateAdvisoryGuiPlan(
        directCtx: com.muyuchat.core.agent.runtime.run.AgentDirectExecutionContext,
        currentRun: AgentRun,
        currentSpent: com.muyuchat.core.agent.contract.AgentSpentBudget,
        prompt: String,
        stepIndex: Int
    ): GuiPlanGenerationResult {
        if (budgetPolicy.checkNextModelAttempt(currentSpent, currentRun.budget)
                is com.muyuchat.core.agent.runtime.run.AgentBudgetDecision.Exceeded
        ) {
            return GuiPlanGenerationResult(null, currentRun, currentSpent, "model_attempt_budget_exhausted")
        }
        val maxOutput = minOf(budgetPolicy.maxOutputTokens(currentSpent, currentRun.budget), 512)
        if (maxOutput <= 0) {
            return GuiPlanGenerationResult(null, currentRun, currentSpent, "token_budget_exhausted")
        }
        val attemptOrdinal = currentSpent.modelAttempts + 1
        val attemptId = ids.nextId("attempt")
        attemptRegistry.start(
            com.muyuchat.core.agent.runtime.run.AgentAttemptIdentity(
                runId = currentRun.runId,
                epoch = currentRun.epoch,
                stepIndex = stepIndex,
                attemptOrdinal = attemptOrdinal,
                attemptId = attemptId
            )
        )
        var runNow = directCtx.emitEvent(
            currentRun,
            com.muyuchat.core.agent.contract.AgentEventTypes.MODEL_ATTEMPT_STARTED,
            "attemptOrdinal=$attemptOrdinal step=$stepIndex kind=gui_plan",
            null
        )
        val systemText = com.muyuchat.mca.agent.gui.AgentL2GuiPlanner.COMPACT_PLAN_SYSTEM_PREFIX
        val request = com.muyuchat.core.agent.contract.AgentModelRequest(
            attempt = com.muyuchat.core.agent.contract.AgentModelAttemptRef(
                attemptId = attemptId,
                runId = runNow.runId,
                stepIndex = stepIndex,
                ordinal = attemptOrdinal
            ),
            binding = runNow.modelBinding,
            systemPrompt = systemText,
            messages = listOf(
                com.muyuchat.core.agent.contract.AgentModelMessage(
                    messageId = ids.nextId("msgsys"),
                    role = com.muyuchat.core.agent.contract.AgentTranscriptRole.SYSTEM,
                    content = systemText
                ),
                com.muyuchat.core.agent.contract.AgentModelMessage(
                    messageId = ids.nextId("msgusr"),
                    role = com.muyuchat.core.agent.contract.AgentTranscriptRole.USER,
                    content = prompt
                )
            ),
            maxOutputTokens = maxOutput,
            samplingJson = runNow.modelBinding.samplingJson,
            tools = emptyList()
        )
        val startedAt = clock.nowMillis()
        val timeoutMs = minOf(runNow.budget.modelWallTimeMillis, 60_000L)
        val result = try {
            kotlinx.coroutines.withTimeout(timeoutMs) { modelPort.infer(request, directCtx.progress) }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            attemptRegistry.clear(runNow.runId)
            val planningTotalMs = (clock.nowMillis() - startedAt).coerceAtLeast(0L)
            val charged = budgetPolicy.chargeModelAttempt(currentSpent, startedAt, 0)
            android.util.Log.i(
                "MCA-GUI-PLAN-TIMING",
                "run=${runNow.runId} attempt=$attemptOrdinal model_id=${runNow.modelBinding.modelId} " +
                    "backend=${runNow.modelBinding.runtime} planning_total_ms=$planningTotalMs " +
                    "max_out=$maxOutput out_tokens=0 est=true terminal=timeout"
            )
            runNow = directCtx.emitEvent(
                runNow.copy(spentBudget = charged),
                com.muyuchat.core.agent.contract.AgentEventTypes.MODEL_ATTEMPT_SETTLED,
                "terminal=timeout kind=gui_plan ms=$planningTotalMs",
                null
            ).copy(spentBudget = charged)
            return GuiPlanGenerationResult(null, runNow, charged, "plan_timeout")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            attemptRegistry.clear(runNow.runId)
            throw cancelled
        } finally {
            attemptRegistry.clear(runNow.runId)
        }
        val planningTotalMs = (clock.nowMillis() - startedAt).coerceAtLeast(0L)
        val usage = (result as? com.muyuchat.core.agent.contract.AgentModelResult.Success)?.usage
        val outTokens = usage?.outputTokens ?: 0
        val charged = budgetPolicy.chargeModelAttempt(currentSpent, startedAt, outTokens)
        android.util.Log.i(
            "MCA-GUI-PLAN-TIMING",
            "run=${runNow.runId} attempt=$attemptOrdinal model_id=${runNow.modelBinding.modelId} " +
                "backend=${runNow.modelBinding.runtime} planning_total_ms=$planningTotalMs " +
                "max_out=$maxOutput in_tokens=${usage?.inputTokens ?: 0} out_tokens=$outTokens " +
                "est=${usage?.estimated ?: true} terminal=${result::class.simpleName?.lowercase().orEmpty()}"
        )
        runNow = directCtx.emitEvent(
            runNow.copy(spentBudget = charged),
            com.muyuchat.core.agent.contract.AgentEventTypes.MODEL_ATTEMPT_SETTLED,
            "terminal=${result::class.simpleName?.lowercase().orEmpty()} kind=gui_plan ms=$planningTotalMs out=$outTokens",
            null
        ).copy(spentBudget = charged)
        return when (result) {
            is com.muyuchat.core.agent.contract.AgentModelResult.Success ->
                GuiPlanGenerationResult(result.visibleText, runNow, charged)
            is com.muyuchat.core.agent.contract.AgentModelResult.Cancelled ->
                GuiPlanGenerationResult(null, runNow, charged, "plan_cancelled")
            is com.muyuchat.core.agent.contract.AgentModelResult.Failure ->
                GuiPlanGenerationResult(null, runNow, charged, result.error.code)
        }
    }

    /**
     * Graph strategy for a run whose frozen policy pins a published workflow version. It is built
     * lazily so it can reference this assembly's own one-owner commands for AgentTask child nodes;
     * a workflow run never constructs a second owner, engine or tool catalog.
     */
    private val workflowFrameService: WorkflowExecutionService? by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val definitions = workflowDefinitions ?: return@lazy null
        val checkpointRoot = workflowCheckpointRoot ?: return@lazy null
        val receiptStore = com.muyuchat.mca.agent.workflow.WorkflowToolReceiptStore(checkpointRoot)
        WorkflowExecutionService(
            definitions = definitions,
            checkpointRoot = checkpointRoot,
            checkpointStoreFactory = data.workflowCheckpointStoreFactory(checkpointRoot),
            toolGateway = WorkflowToolGateway {
                WorkflowToolOutcome.Failed(
                    "WF_TOOL_PIPELINE_UNAVAILABLE",
                    "This execution path has no tool gateway."
                )
            },
            agentTaskRunner = com.muyuchat.core.agent.runtime.workflow.WorkspaceCommandWorkflowAgentTaskRunner(
                this,
                queries
            ),
            modelPort = modelPort,
            runScopedToolGatewayFactory = object : WorkflowToolGatewayFactory {
                override suspend fun create(
                    run: AgentRun,
                    task: com.muyuchat.core.agent.contract.AgentTask,
                    state: com.muyuchat.mca.agent.tools.WorkflowToolRunState,
                    resume: com.muyuchat.core.agent.runtime.run.AgentLoopResume?
                ): WorkflowToolGateway = PipelineWorkflowToolGateway(
                    run = run,
                    task = task,
                    state = state,
                    catalog = toolCatalogProvider.catalogFor(run, task),
                    toolLedger = toolLedger,
                    commandHook = commandHook,
                    budgetPolicy = budgetPolicy,
                    ids = ids,
                    clock = clock,
                    receipts = receiptStore,
                    events = AgentRunEventWriter(journal, clock, ids),
                    resume = resume,
                    dispatchGuard = dispatchGuard,
                    readRun = { runId -> journal.readRun(runId)?.run }
                )
            },
            agentFrameExecutor = com.muyuchat.mca.agent.workflow.WorkflowAgentFrameExecutor {
                    run, task, resume, progress ->
                modelExecutor.executeSameRootFrame(run, task, resume, progress)
            }
        )
    }

    private val workflowExecutor: AgentRunExecutor? by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        workflowFrameService?.let(::AgentWorkflowGraphRunExecutor)
    }

    private val executor = AgentRunExecutor { run, task, resume, progress ->
        if (run.policy.workflow == null) {
            modelExecutor.execute(run, task, resume, progress)
        } else {
            val graph = workflowExecutor
                ?: return@AgentRunExecutor AgentLoopResult.Failed(
                    run = run,
                    transcript = AgentLoopTranscript(
                        entries = emptyList(),
                        nextStepIndex = 0,
                        repairsUsed = 0
                    ),
                    error = AgentError(
                        code = "WF_RUNTIME_UNAVAILABLE",
                        category = AgentErrorCategory.POLICY,
                        retryability = AgentRetryability.AFTER_USER_ACTION,
                        safeMessage = "Workflow execution is not configured in this process.",
                        correlationId = run.runId
                    )
                )
            graph.execute(run, task, resume, progress)
        }
    }

    private val specProvider = AgentRunSpecProvider { task ->
        data.readRunSpec(task.taskId) ?: throw AgentJournalRejectedException(
            AgentErrorCodes.COMMAND_INVALID_STATE,
            "task ${task.taskId} has no frozen run context; create it through CreateAgentTask."
        )
    }

    private val owner = run {
        // 生产接线把"可疑墙钟"报告到 logcat：漏注入时能在真机日志里立刻看到，
        // 而不是等数据落库后从 `createdAt` 量级异常里倒推（2026-11-13 的事故就是这样发现的）。
        com.muyuchat.core.agent.runtime.run.AgentWallClockSanity.installSink { message ->
            android.util.Log.w("MCA-CLOCK", message)
        }
        // 工具执行阶段的探针：开始/结束各一行；只有 begin 没有 end 即为悬挂。
        // (2026-11-13 真机：有个 run 停在 `tool.started` 15 分钟，且 logcat 里没有任何工具错误。)
        com.muyuchat.core.agent.runtime.run.AgentToolTraceLog.installSink { message ->
            android.util.Log.w("MCA-TOOL", message)
        }
        com.muyuchat.core.agent.runtime.run.AgentPauseTimingLog.installSink { message ->
            android.util.Log.i("MCA-PAUSE-TIMING", message)
        }
        AgentRunOwner(
        journal = journal,
        ledger = data.commandLedger,
        taskReader = data.runtimeReaders,
        questionReader = data.runtimeReaders,
        approvalReader = data.runtimeReaders,
        toolLedger = toolLedger,
        toolAuthorization = toolAuthorization,
        specProvider = specProvider,
        executor = executor,
        processor = AgentCommandProcessor(scope),
        clock = clock,
                wallClockMillis = wallClock,
        ids = ids,
        scope = scope,
        attemptRegistry = attemptRegistry,
        stopSettlementSource = stopSettlementSource,
        // N03: approval consume + invocation state + run journal commit in one Room transaction.
        transaction = RoomAgentRunTransaction(data.transactions),
        dispatchHandoff = data.dispatchHandoff,
        dispatchSink = dispatchSink,
        parkTokens = data.parkTokens,
        interjectionQueues = interjectionQueues,
        interjectionPersistence = data.interjectionStore,
        interruptActiveModelAttempt = interruptActiveModelAttempt,
        onUnsettledInterjections = onUnsettledInterjections,
        interruptActiveModelAttemptTarget = interruptActiveModelAttemptTarget,
        onInterjectionsApplied = onInterjectionsApplied
        )
    }

    private val dispatchDispatcher = AgentDispatchOutboxDispatcher(
        store = data.dispatchOutbox,
        ledger = toolLedger,
        executor = OwnerApprovedDispatchExecutor(owner),
        dispatcherId = "agent-outbox-main",
        clock = { clock.nowMillis() },
        leaseMillis = 10 * 60_000L
    )

    private val outboxLoop = AgentOutboxBackgroundLoop(dispatchDispatcher, scope).also {
        dispatchLoop = it
    }

    /**
     * Creates a task from a conversation, handing the agent the history that preceded it.
     *
     * The runtime has no chat-history channel: `CreateAgentTask` has no context field and the goal is
     * capped at 8 KiB, so the history travels as a read-only workspace input instead. The order matters:
     * the goal hint must be part of the goal *at creation time*, because the goal is frozen into the task;
     * appending it afterwards would leave the model without a pointer on its first step.
     *
     * So the sequence is: build the seed -> append its hint to the goal -> create the task -> write the
     * seed into the task's `inputs/`. A failed write is not fatal: the task still exists and simply runs
     * without history, which is the pre-existing behaviour.
     */
    suspend fun createTaskFromConversation(
        command: CreateAgentTask,
        history: List<com.muyuchat.core.engine.ChatMessage>,
        seedFileName: String,
        localImages: List<java.io.File> = emptyList(),
        clockRouteMatched: Boolean? = null,
        routeDecision: com.muyuchat.mca.agent.routing.RouteDecision? = null,
        selectedTemplateId: String? = null
    ): AgentCommandResult {
        val seed = com.muyuchat.mca.agent.projection.buildSeed(
            history = history,
            inputFileName = seedFileName
        )
        val clockOnly = localImages.isEmpty() && (clockRouteMatched ?: com.muyuchat.mca.agent.projection.AgentClockQuery.matches(command.goal))
        val noHistoryDirect = localImages.isEmpty() && selectedTemplateId.isNullOrBlank() && (
            clockOnly ||
                routeDecision?.tier == com.muyuchat.mca.agent.routing.RouteTier.L0_DETERMINISTIC ||
                routeDecision?.tier == com.muyuchat.mca.agent.routing.RouteTier.L1_SINGLE_TOOL ||
                com.muyuchat.mca.agent.routing.AgentL0Calculator.matches(command.goal)
            )
        val goalWithHint = seed.goalHint?.takeUnless { noHistoryDirect }?.let { hint -> "${command.goal}\n\n$hint" } ?: command.goal
        val result = createTask(command.copy(goal = goalWithHint))
        if (result is AgentCommandResult.Accepted && routeDecision != null) {
            result.creationReceipt?.let { receipt ->
                taskPolicy.recordRoute(receipt.taskId, routeDecision, selectedTemplateId)
            }
        }
        if (result is AgentCommandResult.Accepted && localImages.isNotEmpty()) {
            val receipt = requireNotNull(result.creationReceipt)
            data.saveLocalImages(receipt.workspaceId, receipt.taskId, localImages)
        }
        if (result is AgentCommandResult.Accepted && !noHistoryDirect && !seed.isEmpty) {
            val receipt = result.creationReceipt
            if (receipt != null) {
                runCatching {
                    data.writeChatHistorySeed(
                        workspaceId = receipt.workspaceId,
                        taskId = receipt.taskId,
                        seed = seed
                    )
                }
            }
        }
        return result
    }

    /** Task creation is the repository path so the frozen binding/policy/budget are persisted. */
    override suspend fun createTask(command: CreateAgentTask): AgentCommandResult {
        // Extraction point: a task goal is the user's own instruction, so an explicit preference in it
        // ("以后都用中文回答") is remembered before the run starts and is therefore already in the SYSTEM
        // prompt of this task's first step. Idempotent replays re-extract the same text, and the store
        // de-duplicates it, so a replay changes nothing.
        preferenceMemory?.let { memory ->
            runCatching {
                com.muyuchat.mca.agent.knowledge.AgentPreferenceExtractor
                    .extract(command.goal)
                    .forEach { preference -> memory.add(preference) }
            }
        }
        return when (val outcome = data.taskRepository.createTask(command)) {
            is AgentTaskCreationOutcome.Created -> {
                // Bind before returning: the summary writer resolves the session from this store when
                // the run terminates, and a replay must not create a second binding.
                if (!outcome.idempotentReplay) {
                    val store = taskChatBindingStore
                    // Per-command value wins: the same host can start tasks from different
                    // conversations, and a fixed construction-time value would bind them all to one.
                    val session = command.chatSessionId ?: chatSessionIdForNewTask
                    if (store != null && !session.isNullOrBlank()) {
                        runCatching { store.bind(outcome.task.taskId, session, clock.nowMillis()) }
                    }
                }
                AgentCommandResult.Accepted(
                appliedRevision = outcome.task.revision,
                runId = null,
                idempotentReplay = outcome.idempotentReplay,
                // The durable command -> task anchor. Callers resolve the created task from this
                // receipt only; a fresh and a replayed command carry the same task identity.
                creationReceipt = AgentCreationReceipt(
                    creationCommandId = command.commandId,
                    taskId = outcome.task.taskId,
                    workspaceId = outcome.task.workspaceId,
                    appliedRevision = outcome.task.revision,
                    idempotentReplay = outcome.idempotentReplay
                )
                )
            }
            is AgentTaskCreationOutcome.Rejected -> AgentCommandResult.Rejected(outcome.error)
        }
    }

    override suspend fun startRun(command: StartAgentRun): AgentCommandResult = owner.startRun(command)

    override suspend fun requestPause(command: PauseAgentRun): AgentCommandResult {
        val state = runCatching { journal.readRun(command.runId)?.run?.state }.getOrNull()
        if (state == AgentRunState.RUNNING) {
            com.muyuchat.mca.agent.live.AgentLiveController.notifyPausePhase(
                runId = command.runId,
                statusText = "正在暂停…",
                detail = "origin=running"
            )
            if (stopLiveModelAttempts != null) {
                try {
                    stopLiveModelAttempts.invoke(command.runId)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // Bounded settlement still decides; never swallow CancellationException.
                }
            }
        }
        return owner.requestPause(command)
    }

    override suspend fun requestCancel(command: CancelAgentRun): AgentCommandResult {
        // Ask the model port for the exact engine stop first: the owner below only cancels the
        // execution job, which a native runner may ignore until the generation finishes.
        if (stopLiveModelAttempts != null) {
            try {
                stopLiveModelAttempts.invoke(command.runId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // A refused dispatch changes nothing: the owner's bounded settlement still decides.
            }
        }
        return owner.requestCancel(command)
    }

    override suspend fun continueTask(command: ContinueAgentTask): AgentCommandResult = owner.continueTask(command)

    override suspend fun answerQuestion(command: AnswerAgentQuestion): AgentCommandResult =
        owner.answerQuestion(command)

    /**
     * The run owner owns approval resolution. On ALLOW_ONCE it reconstructs the frozen candidate
     * from durable invocation material and asks the K07 broker for the single atomic
     * `PENDING -> CONSUMED` authorization; only an authorized command reaches the loop. A repeated
     * click sees a non-pending approval and is rejected, so the executor runs at most once.
     */
    override suspend fun resolveApproval(command: ResolveAgentApproval): AgentCommandResult =
        owner.resolveApproval(command)

    private val startupReconcileGate = StartupReconcileGate()

    /**
     * Explicit startup reconciliation. Never auto-resumes a run; it settles non-terminal records into
     * PAUSED/NEEDS_REVIEW. The caller passes whether a typed artifact reconciler is available.
     *
     * The UI, a worker-only cold start and later API entries share one runtime, so the scan is
     * gated to one attempt per process root. Without the gate a worker wake could run schedules
     * before recovery, or a second UI/worker entry could re-expire just-settled records.
     */
    suspend fun reconcileStartup(
        artifactReconciler: com.muyuchat.mca.agent.platform.AgentArtifactReconciler =
            com.muyuchat.mca.agent.platform.AgentArtifactReconciler.Never
    ) {
        startupReconcileGate.runOnce {
            AgentStartupRecovery(
                journal = journal,
                records = data.recoveryRecords,
                artifactReconciler = artifactReconciler,
                parkTokens = data.parkTokens,
                questionReader = data.runtimeReaders
            ).reconcile()
            data.legacyOutboxImporter.import()
            AgentDispatchStartupReconciler(
                store = data.dispatchOutbox,
                ledger = toolLedger,
                clock = { clock.nowMillis() }
            ).reconcile()
            // Start only after startup reconciliation; new approvals otherwise fall back to the inline
            // path with a typed BYPASSED row instead of being silently dropped.
            outboxLoop.start()
            // Cold-start recovery for durable unapplied interjections confirmed before process death.
            // Classify strictly by live run state so PAUSED / WAITING_APPROVAL / WAITING_USER /
            // runnable records are NEVER blindly marked REJECTED.
            val fileStore = data.interjectionStore as? com.muyuchat.mca.agent.projection.FileAgentInterjectionStore
            if (fileStore != null) {
                val recoveredByRun = runCatching { fileStore.listAllUnapplied() }
                    .getOrDefault(emptyList())
                    .groupBy { it.runId }
                recoveredByRun.forEach { (runId, records) ->
                    val runSnapshot = runCatching { journal.readRun(runId) }.getOrNull()
                    val runState = runSnapshot?.run?.state
                    val byDisposition = records.groupBy { rec ->
                        com.muyuchat.core.agent.runtime.run.AgentInterjectionRecoveryClassifier
                            .classify(runState, rec.status)
                    }
                    val terminalUnapplied = (
                        byDisposition[com.muyuchat.core.agent.runtime.run.InterjectionRecoveryDisposition.SURFACE_TO_CHAT_UNAPPLIED].orEmpty() +
                            byDisposition[com.muyuchat.core.agent.runtime.run.InterjectionRecoveryDisposition.CANCELLED_DISPOSITION].orEmpty()
                        )
                    val nonTerminalRecords = records.filterNot { it in terminalUnapplied }
                    if (nonTerminalRecords.isNotEmpty()) {
                        // Restores RESTORE_TO_QUEUE and keeps KEEP_*/HOLD_FOR_REVIEW intact durably.
                        runCatching { owner.applyRecoveryDisposition(runId, runState, nonTerminalRecords) }
                    }
                    if (terminalUnapplied.isNotEmpty()) {
                        onUnsettledInterjections?.invoke(
                            runId,
                            com.muyuchat.core.agent.runtime.run.InterjectionTerminalClosure(
                                rejectedEntries = terminalUnapplied.map { rec ->
                                    com.muyuchat.core.agent.runtime.run.UnsettledInterjectionSnapshot(
                                        id = rec.interjectionId,
                                        text = rec.text,
                                        atMillis = rec.createdAtMillis,
                                        version = rec.version,
                                        status = rec.status,
                                        commandId = rec.commandId,
                                        chatSessionId = rec.chatSessionId,
                                        taskId = rec.taskId,
                                        revision = rec.revision
                                    )
                                }
                            )
                        )
                        val sink = onSurfaceUnappliedToChat
                        val surfacedIds = mutableListOf<String>()
                        if (sink != null) {
                            val bySession = terminalUnapplied.groupBy { rec ->
                                rec.chatSessionId?.takeIf { it.isNotBlank() }
                                    ?: rec.taskId?.let { tId -> runCatching { taskChatBindingStore?.chatFor(tId) }.getOrNull() }
                                    ?: runSnapshot?.run?.taskId?.let { tId -> runCatching { taskChatBindingStore?.chatFor(tId) }.getOrNull() }
                            }
                            bySession.forEach { (sessionId, sessionRecords) ->
                                if (!sessionId.isNullOrBlank()) {
                                    val cancelled = runState == AgentRunState.CANCELLED
                                    val written = try {
                                        sink.invoke(runId, sessionId, sessionRecords, cancelled)
                                        true
                                    } catch (cancelledEx: kotlinx.coroutines.CancellationException) {
                                        throw cancelledEx
                                    } catch (_: Throwable) {
                                        false
                                    }
                                    if (written) surfacedIds += sessionRecords.map { it.interjectionId }
                                }
                            }
                        } else {
                            // No chat sink wired (headless test/worker): callback above already received them.
                            surfacedIds += terminalUnapplied.map { it.interjectionId }
                        }
                        if (surfacedIds.isNotEmpty()) {
                            runCatching { owner.markRecoveredSurfaced(runId, surfacedIds) }
                        }
                    }
                }
            }
            // S4 cold start: an answered user park is resumed through the single admission path;
            // waiting parks stay armed; a RUNNING token without usable resume material fails closed.
            data.parkTokens.list().forEach { token ->
                try {
                    val outcome = owner.wakeParked(token.runId, token.wakeId)
                    if (outcome is com.muyuchat.core.agent.runtime.run.AgentParkWakeResult.StillParked) {
                        parkWakeScheduler?.schedule(token.runId, token.wakeId)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // The token stays durable; arm the platform wake so a worker can retry it.
                    parkWakeScheduler?.schedule(token.runId, token.wakeId)
                }
            }
        }
    }

    // ---- K14 task package + delete operations (composition-only transports) ----


    private val packageMaintenance by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        data.createPackageMaintenance(::cancelForDeletion)
    }

    suspend fun exportTaskPackage(
        taskId: String,
        output: java.io.OutputStream
    ): com.muyuchat.mca.agent.data.export.AgentPackageResult<
        com.muyuchat.mca.agent.data.export.AgentTaskExportSummary
        > = data.packageExporter.export(taskId, output)

    suspend fun importTaskPackage(input: java.io.InputStream): AgentPackageResult<ImportedAgentTask> {
        val imported = when (val parsed = data.packageImporter.import(input)) {
            is AgentPackageResult.Success -> parsed.value
            is AgentPackageResult.Failure -> return parsed
        }
        return when (val saved = data.packageStore.persistImported(imported)) {
            is AgentPackageResult.Success -> AgentPackageResult.Success(
                ImportedAgentTask(
                    taskId = saved.value.taskId,
                    displayTitle = imported.displayTitle
                )
            )
            is AgentPackageResult.Failure -> saved
        }
    }

    suspend fun deleteTaskPackage(taskId: String): AgentTaskDeletionResult =
        packageMaintenance.deleteTask(taskId)

    suspend fun retryPackageCleanup(): List<AgentTaskDeletionRetryResult> =
        packageMaintenance.retryPendingCleanup()

    suspend fun collectPackageStaging(): AgentWorkspaceGcResult =
        packageMaintenance.collectOrphanStaging()

    /**
     * Notification stop action: validates the exact run/epoch, sends only the scoped cancel command
     * through the owner, and reports a typed callback result. Never calls a global stop.
     */
    suspend fun requestCancelFromNotification(
        runId: String,
        epoch: Long
    ): com.muyuchat.mca.agent.platform.AgentRunStopCallbackResult {
        val snapshot = journal.readRun(runId)
            ?: return stopRejected("run_not_found")
        if (snapshot.run.epoch != epoch) return stopRejected("stale_epoch")
        if (!snapshot.run.state.holdsActiveSlot) return stopRejected("not_active")
        if (snapshot.run.state == com.muyuchat.core.agent.contract.AgentRunState.STOPPING ||
            snapshot.run.state == com.muyuchat.core.agent.contract.AgentRunState.PAUSING
        ) {
            return com.muyuchat.mca.agent.platform.AgentRunStopCallbackResult(
                com.muyuchat.mca.agent.platform.AgentRunStopCallbackOutcome.ALREADY_STOPPING,
                "already_stopping"
            )
        }
        return when (
            val result = owner.requestCancel(
                CancelAgentRun(
                    commandId = ids.nextId("notifstop"),
                    runId = runId,
                    expectedRunRevision = snapshot.run.revision
                )
            )
        ) {
            is AgentCommandResult.Accepted -> com.muyuchat.mca.agent.platform.AgentRunStopCallbackResult(
                com.muyuchat.mca.agent.platform.AgentRunStopCallbackOutcome.ACCEPTED,
                "stop_dispatched"
            )
            is AgentCommandResult.Rejected -> stopRejected(result.error.code)
        }
    }

    private fun stopRejected(
        detail: String
    ): com.muyuchat.mca.agent.platform.AgentRunStopCallbackResult =
        com.muyuchat.mca.agent.platform.AgentRunStopCallbackResult(
            com.muyuchat.mca.agent.platform.AgentRunStopCallbackOutcome.REJECTED,
            detail
        )

    /**
     * Foreground-service admission failed for a RUNNING run. Pause with the typed platform reason
     * instead of silently continuing without process protection; the user can retry explicitly.
     * Coalesces safely with a user pause because PAUSING/PAUSED is already settled.
     */
    suspend fun pauseForForegroundUnavailable(runId: String): Boolean {
        val snapshot = journal.readRun(runId) ?: return false
        val run = snapshot.run
        if (run.state.isTerminal || run.state == AgentRunState.PAUSING || run.state == AgentRunState.PAUSED) {
            return true
        }
        return owner.requestPause(
            PauseAgentRun(
                commandId = ids.nextId("fgspause"),
                runId = runId,
                expectedRunRevision = run.revision,
                reason = AgentPauseReason.FOREGROUND_SERVICE_UNAVAILABLE
            )
        ) is AgentCommandResult.Accepted
    }

    private suspend fun cancelForDeletion(
        run: com.muyuchat.core.agent.contract.AgentRun
    ): AgentCancelOutcome {
        val snapshot = journal.readRun(run.runId) ?: return AgentCancelOutcome.Missing
        if (snapshot.run.state.isTerminal) return AgentCancelOutcome.Missing
        return when (
            val result = owner.requestCancel(
                CancelAgentRun(
                    commandId = ids.nextId("agentdel"),
                    runId = run.runId,
                    expectedRunRevision = snapshot.run.revision
                )
            )
        ) {
            is AgentCommandResult.Accepted -> AgentCancelOutcome.Accepted
            is AgentCommandResult.Rejected -> AgentCancelOutcome.Rejected(result.error.code)
        }
    }

    /** Unified owner entrypoint for chat/voice real-time interjections (atomic + durable). */
    fun offerInterjection(
        runId: String,
        commandId: String,
        text: String,
        chatSessionId: String? = null,
        taskId: String? = null,
        expectedRunRevision: Long? = null
    ): com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue? =
        owner.offerInterjection(
            runId = runId,
            commandId = commandId,
            text = text,
            chatSessionId = chatSessionId,
            taskId = taskId,
            expectedRunRevision = expectedRunRevision
        )

    /** Durable recovery lookup for interjections confirmed prior to process death. */
    fun recoverUnappliedInterjections(
        runId: String
    ): List<com.muyuchat.core.agent.runtime.run.PersistedInterjectionRecord> =
        owner.recoverUnappliedInterjections(runId)

    /**
     * Read-only merged view of unapplied interjections for [runId]: prefers live in-memory owner
     * queue entries (preserving `CLAIMED` status) and falls back to durable `PAUSED` store records
     * so takeover edits/retracts stay visible across process restarts.
     */
    fun queuedInterjectionsForRun(
        runId: String
    ): List<com.muyuchat.core.agent.runtime.run.PendingInterjection> {
        val byId = LinkedHashMap<String, com.muyuchat.core.agent.runtime.run.PendingInterjection>()
        val durable = runCatching { data.interjectionStore.listUnappliedForRun(runId) }
            .getOrDefault(emptyList())
        for (rec in durable) {
            if (rec.status != com.muyuchat.core.agent.runtime.run.InterjectionStatus.QUEUED &&
                rec.status != com.muyuchat.core.agent.runtime.run.InterjectionStatus.CLAIMED
            ) {
                continue
            }
            byId[rec.interjectionId] = com.muyuchat.core.agent.runtime.run.PendingInterjection(
                id = rec.interjectionId,
                text = rec.text,
                atMillis = rec.createdAtMillis,
                version = rec.version,
                status = rec.status,
                chatSessionId = rec.chatSessionId,
                taskId = rec.taskId,
                revision = rec.revision,
                commandId = rec.commandId
            )
        }
        for (live in owner.pendingInterjectionEntries(runId)) {
            byId[live.id] = live
        }
        return byId.values.sortedWith(compareBy({ it.atMillis }, { it.id }))
    }

    /**
     * Edits one queued interjection via [AgentRunOwner.editInterjection] for active runs, or via
     * the durable [data.interjectionStore] with strict revision & status validation for `PAUSED`
     * runs whose queue lives on disk until `continueTask`.
     */
    suspend fun editQueuedInterjection(
        runId: String,
        expectedRunRevision: Long,
        interjectionId: String,
        text: String
    ): com.muyuchat.core.agent.contract.AgentCommandResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return rejectQueuedInterjection(
                code = com.muyuchat.core.agent.contract.AgentErrorCodes.INTERJECTION_TEXT_INVALID,
                message = "An interjection must not be blank.",
                category = com.muyuchat.core.agent.contract.AgentErrorCategory.POLICY,
                retryability = com.muyuchat.core.agent.contract.AgentRetryability.NEVER,
                runId = runId
            )
        }
        if (trimmed.length > com.muyuchat.core.agent.runtime.run.AgentInterjectionQueue.MAX_CHARS) {
            return rejectQueuedInterjection(
                code = com.muyuchat.core.agent.contract.AgentErrorCodes.INTERJECTION_TEXT_TOO_LONG,
                message = "The interjection exceeds the ${com.muyuchat.core.agent.runtime.run.AgentInterjectionQueue.MAX_CHARS} character limit.",
                category = com.muyuchat.core.agent.contract.AgentErrorCategory.POLICY,
                retryability = com.muyuchat.core.agent.contract.AgentRetryability.NEVER,
                runId = runId
            )
        }
        val run = runCatching { journal.readRun(runId)?.run }.getOrNull()
        if (run != null && run.state == com.muyuchat.core.agent.contract.AgentRunState.PAUSED) {
            if (run.revision != expectedRunRevision) {
                return rejectQueuedInterjection(
                    code = com.muyuchat.core.agent.contract.AgentErrorCodes.COMMAND_REVISION_CONFLICT,
                    message = "Run revision changed; please retry.",
                    category = com.muyuchat.core.agent.contract.AgentErrorCategory.POLICY,
                    retryability = com.muyuchat.core.agent.contract.AgentRetryability.SAFE_RETRY,
                    runId = runId
                )
            }
            val existing = data.interjectionStore.findById(interjectionId)
                ?.takeIf { it.runId == runId }
                ?: return rejectQueuedInterjection(
                    code = com.muyuchat.core.agent.contract.AgentErrorCodes.COMMAND_NOT_FOUND,
                    message = "No queued interjection found.",
                    category = com.muyuchat.core.agent.contract.AgentErrorCategory.POLICY,
                    retryability = com.muyuchat.core.agent.contract.AgentRetryability.NEVER,
                    runId = runId
                )
            if (existing.status != com.muyuchat.core.agent.runtime.run.InterjectionStatus.QUEUED) {
                return rejectQueuedInterjection(
                    code = if (existing.status == com.muyuchat.core.agent.runtime.run.InterjectionStatus.WITHDRAWN) {
                        com.muyuchat.core.agent.contract.AgentErrorCodes.INTERJECTION_ALREADY_WITHDRAWN
                    } else {
                        com.muyuchat.core.agent.contract.AgentErrorCodes.INTERJECTION_ALREADY_DELIVERED
                    },
                    message = "The interjection can no longer be edited.",
                    category = com.muyuchat.core.agent.contract.AgentErrorCategory.POLICY,
                    retryability = com.muyuchat.core.agent.contract.AgentRetryability.NEVER,
                    runId = runId
                )
            }
            val saved = data.interjectionStore.saveChecked(
                existing.copy(
                    text = trimmed,
                    version = existing.version + 1L,
                    updatedAtMillis = wallClock()
                )
            )
            return if (saved) {
                com.muyuchat.core.agent.contract.AgentCommandResult.Accepted(run.revision, run.runId)
            } else {
                rejectQueuedInterjection(
                    code = com.muyuchat.core.agent.contract.AgentErrorCodes.INTERNAL_INVARIANT,
                    message = "The edited interjection could not be saved.",
                    category = com.muyuchat.core.agent.contract.AgentErrorCategory.STORAGE,
                    retryability = com.muyuchat.core.agent.contract.AgentRetryability.SAFE_RETRY,
                    runId = runId
                )
            }
        }
        return owner.editInterjection(
            com.muyuchat.core.agent.contract.EditUserInterjection(
                commandId = ids.nextId("ijedit"),
                runId = runId,
                expectedRunRevision = expectedRunRevision,
                interjectionId = interjectionId,
                text = trimmed
            )
        )
    }

    /**
     * Withdraws one queued interjection via [AgentRunOwner.retractInterjection] for active runs,
     * or marks the durable record `WITHDRAWN` with revision & status checks for `PAUSED` runs.
     */
    suspend fun retractQueuedInterjection(
        runId: String,
        expectedRunRevision: Long,
        interjectionId: String
    ): com.muyuchat.core.agent.contract.AgentCommandResult {
        val run = runCatching { journal.readRun(runId)?.run }.getOrNull()
        if (run != null && run.state == com.muyuchat.core.agent.contract.AgentRunState.PAUSED) {
            if (run.revision != expectedRunRevision) {
                return rejectQueuedInterjection(
                    code = com.muyuchat.core.agent.contract.AgentErrorCodes.COMMAND_REVISION_CONFLICT,
                    message = "Run revision changed; please retry.",
                    category = com.muyuchat.core.agent.contract.AgentErrorCategory.POLICY,
                    retryability = com.muyuchat.core.agent.contract.AgentRetryability.SAFE_RETRY,
                    runId = runId
                )
            }
            val existing = data.interjectionStore.findById(interjectionId)
                ?.takeIf { it.runId == runId }
                ?: return rejectQueuedInterjection(
                    code = com.muyuchat.core.agent.contract.AgentErrorCodes.COMMAND_NOT_FOUND,
                    message = "No queued interjection found.",
                    category = com.muyuchat.core.agent.contract.AgentErrorCategory.POLICY,
                    retryability = com.muyuchat.core.agent.contract.AgentRetryability.NEVER,
                    runId = runId
                )
            if (existing.status != com.muyuchat.core.agent.runtime.run.InterjectionStatus.QUEUED) {
                return rejectQueuedInterjection(
                    code = if (existing.status == com.muyuchat.core.agent.runtime.run.InterjectionStatus.WITHDRAWN) {
                        com.muyuchat.core.agent.contract.AgentErrorCodes.INTERJECTION_ALREADY_WITHDRAWN
                    } else {
                        com.muyuchat.core.agent.contract.AgentErrorCodes.INTERJECTION_ALREADY_DELIVERED
                    },
                    message = "The interjection can no longer be withdrawn.",
                    category = com.muyuchat.core.agent.contract.AgentErrorCategory.POLICY,
                    retryability = com.muyuchat.core.agent.contract.AgentRetryability.NEVER,
                    runId = runId
                )
            }
            val saved = data.interjectionStore.saveChecked(
                existing.copy(
                    status = com.muyuchat.core.agent.runtime.run.InterjectionStatus.WITHDRAWN,
                    version = existing.version + 1L,
                    updatedAtMillis = wallClock()
                )
            )
            return if (saved) {
                com.muyuchat.core.agent.contract.AgentCommandResult.Accepted(run.revision, run.runId)
            } else {
                rejectQueuedInterjection(
                    code = com.muyuchat.core.agent.contract.AgentErrorCodes.INTERNAL_INVARIANT,
                    message = "The withdrawal could not be saved.",
                    category = com.muyuchat.core.agent.contract.AgentErrorCategory.STORAGE,
                    retryability = com.muyuchat.core.agent.contract.AgentRetryability.SAFE_RETRY,
                    runId = runId
                )
            }
        }
        return owner.retractInterjection(
            com.muyuchat.core.agent.contract.RetractUserInterjection(
                commandId = ids.nextId("ijretract"),
                runId = runId,
                expectedRunRevision = expectedRunRevision,
                interjectionId = interjectionId
            )
        )
    }

    private fun rejectQueuedInterjection(
        code: String,
        message: String,
        category: com.muyuchat.core.agent.contract.AgentErrorCategory,
        retryability: com.muyuchat.core.agent.contract.AgentRetryability,
        runId: String
    ): com.muyuchat.core.agent.contract.AgentCommandResult.Rejected =
        com.muyuchat.core.agent.contract.AgentCommandResult.Rejected(
            com.muyuchat.core.agent.contract.AgentError(
                code = code,
                category = category,
                retryability = retryability,
                safeMessage = message,
                correlationId = ids.nextId("ijerr-$runId")
            )
        )

    /**
     * Re-offers an ineffective/unapplied interjection back into its active/paused run with a fresh
     * command id, returning `true` only when the owner durably accepted it.
     */
    suspend fun recoverUnappliedInterjection(runId: String, commandId: String): Boolean {
        val fileStore = data.interjectionStore as? com.muyuchat.mca.agent.projection.FileAgentInterjectionStore
            ?: return false
        val record = runCatching {
            fileStore.listForRun(runId).firstOrNull { it.commandId == commandId }
        }.getOrNull() ?: return false
        val runState = runCatching { journal.readRun(runId)?.run?.state }.getOrNull()
        if (runState == null || runState.isTerminal) return false
        val reoffered = offerInterjection(
            runId = runId,
            commandId = "recover-${record.commandId}-${wallClock()}",
            text = record.text,
            chatSessionId = record.chatSessionId,
            taskId = record.taskId
        )
        return reoffered is com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Accepted
    }

    /**
     * Durably queues a user instruction onto a `PAUSED` run (ISS-V26-18) so chat input during
     * takeover never spawns a competing `RUNNING` run that hides the Continue button. The queued
     * record is carried forward automatically when `continueTask` creates the successor run.
     */
    suspend fun offerPausedInterjection(
        runId: String,
        commandId: String,
        text: String,
        chatSessionId: String? = null
    ): com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Rejected(
                com.muyuchat.core.agent.runtime.run.AgentInterjectionRejectionReason.BLANK_TEXT
            )
        }
        if (cleanText.length > com.muyuchat.core.agent.runtime.run.AgentInterjectionQueue.MAX_CHARS) {
            return com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Rejected(
                com.muyuchat.core.agent.runtime.run.AgentInterjectionRejectionReason.TEXT_TOO_LONG
            )
        }
        val run = runCatching { journal.readRun(runId)?.run }.getOrNull()
            ?: return com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Rejected(
                com.muyuchat.core.agent.runtime.run.AgentInterjectionRejectionReason.RUN_TERMINAL
            )
        if (run.state != com.muyuchat.core.agent.contract.AgentRunState.PAUSED) {
            return com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Rejected(
                com.muyuchat.core.agent.runtime.run.AgentInterjectionRejectionReason.RUN_TERMINAL
            )
        }
        val store = data.interjectionStore
        val now = wallClock()
        val existing = runCatching { store.listUnappliedForRun(runId) }.getOrDefault(emptyList())
        existing.firstOrNull { it.commandId == commandId }?.let { dup ->
            return com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Accepted(
                id = dup.interjectionId,
                evictedOldest = false,
                commandId = dup.commandId,
                version = dup.version,
                chatSessionId = dup.chatSessionId,
                taskId = dup.taskId,
                runId = dup.runId,
                revision = dup.revision
            )
        }
        if (existing.size >= com.muyuchat.core.agent.runtime.run.AgentInterjectionQueue.MAX_ENTRIES) {
            return com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Rejected(
                com.muyuchat.core.agent.runtime.run.AgentInterjectionRejectionReason.QUEUE_FULL
            )
        }
        val interjectionId = "paused-${java.util.UUID.randomUUID()}"
        val saved = store.saveChecked(
            com.muyuchat.core.agent.runtime.run.PersistedInterjectionRecord(
                commandId = commandId,
                interjectionId = interjectionId,
                version = 1L,
                chatSessionId = chatSessionId,
                taskId = run.taskId,
                runId = run.runId,
                revision = run.revision,
                text = cleanText,
                status = com.muyuchat.core.agent.runtime.run.InterjectionStatus.QUEUED,
                createdAtMillis = now,
                updatedAtMillis = now
            )
        )
        return if (saved) {
            com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Accepted(
                id = interjectionId,
                evictedOldest = false,
                commandId = commandId,
                version = 1L,
                chatSessionId = chatSessionId,
                taskId = run.taskId,
                runId = run.runId,
                revision = run.revision
            )
        } else {
            com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Rejected(
                com.muyuchat.core.agent.runtime.run.AgentInterjectionRejectionReason.PERSISTENCE_FAILED
            )
        }
    }

    /** Freezes a task's execution policy once at submission time (immutable across global changes). */
    internal fun freezeTaskPolicy(
        taskId: String,
        policy: com.muyuchat.mca.agent.live.AgentTaskExecutionPolicy
    ): com.muyuchat.mca.agent.live.AgentTaskExecutionPolicy =
        taskPolicy.freeze(taskId, policy)

    /** Lock-free resolution of a run's frozen execution policy (zero `runBlocking`). */
    internal fun taskPolicyForRun(
        runId: String
    ): com.muyuchat.mca.agent.live.AgentTaskExecutionPolicy? =
        taskPolicy.forRun(runId)

    /** Explicit user-confirmed switch from virtual screen to main screen for one run/task. */
    internal suspend fun switchTaskSurfaceToMainScreen(runId: String): Boolean =
        taskPolicy.switchRunSurfaceToMainScreen(
            runId = runId,
            updatedAtMillis = wallClock()
        ) { id -> journal.readRun(id)?.run?.taskId } != null

    /**
     * Late real resource settlement from the app-scope lease source. The owner validates the run
     * id/epoch and the STOPPING state itself, so a stale or foreign receipt can never settle a
     * replacement run; repeated receipts stay idempotent.
     */
    suspend fun reportStopSettlement(receipt: AgentStopSettlementReceipt): AgentCommandResult =
        owner.reportStopSettlement(receipt)

    /**
     * Epoch of the exact run when it is still STOPPING, used to bind a lease release that happens
     * after the owner's bounded settlement query to that run identity. A run that already settled
     * (or never stopped) returns null, so a late proof can never touch it.
     */
    internal suspend fun stoppingRunEpoch(runId: String): Long? =
        journal.readRun(runId)
            ?.run
            ?.takeIf { run -> run.state == AgentRunState.STOPPING }
            ?.epoch

    fun close() {
        owner.close()
    }

    companion object {
        /** Stable correlation id for a command that has no run yet. */
        const val CREATE_TASK_CORRELATION = "agent-task-create"
    }
}

/** Result of a validated + durably persisted import. The task stays IMPORTED_ARCHIVED. */
data class ImportedAgentTask(
    val taskId: String,
    val displayTitle: String?
)

