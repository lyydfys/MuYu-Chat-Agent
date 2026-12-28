package com.muyuchat.mca.composition

import android.app.Application
import android.util.Log
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.runtime.run.AgentRunCatalogSnapshotRecorder
import com.muyuchat.core.agent.runtime.workflow.WorkspaceCommandWorkflowAgentTaskRunner
import com.muyuchat.core.engine.McaInferenceService
import com.muyuchat.mca.CloudApiStore
import com.muyuchat.mca.McaGenerationForegroundService
import com.muyuchat.mca.McaRoomDatabase
import com.muyuchat.mca.ModelRuntimeProfileStore
import com.muyuchat.mca.agent.composition.AgentDataAssembly
import com.muyuchat.mca.agent.composition.AgentHttpToolCatalogProvider
import com.muyuchat.mca.agent.composition.AgentMemoryToolCatalogProvider
import com.muyuchat.mca.agent.composition.AgentRuntimeAssembly
import com.muyuchat.mca.agent.composition.AgentToolPermissionHook
import com.muyuchat.mca.agent.composition.RunScopedAgentToolCatalogProvider
import com.muyuchat.mca.agent.composition.AgentSkillDistillOutcome
import com.muyuchat.mca.agent.composition.RunScopedSkillCatalogProvider
import com.muyuchat.mca.agent.extensions.mcp.AgentMcpRunGrantBinder
import com.muyuchat.mca.agent.extensions.mcp.AgentMcpServerStore
import com.muyuchat.mca.agent.extensions.skills.AgentSkillManager
import com.muyuchat.mca.agent.extensions.skills.AgentSkillRevocationPort
import com.muyuchat.mca.agent.extensions.skills.FileAgentSkillSnapshotRepository
import com.muyuchat.mca.agent.extensions.skills.FileAgentSkillStore
import com.muyuchat.mca.agent.inference.AgentCloudModelAdapter
import com.muyuchat.mca.agent.inference.AgentModelLeaseRetention
import com.muyuchat.mca.agent.inference.AgentRoutingModelPort
import com.muyuchat.mca.agent.inference.CloudApiStoreConfigSource
import com.muyuchat.mca.agent.inference.CloudStoreModelConfigResolver
import com.muyuchat.mca.agent.inference.EngineAgentStopProofSource
import com.muyuchat.mca.agent.inference.McaAgentLocalModelAdapter
import com.muyuchat.mca.agent.inference.McaInferenceServiceEngineSurface
import com.muyuchat.mca.agent.inference.McaInferenceServiceStopSettlementSurface
import com.muyuchat.mca.agent.inference.OpenAiChatCompletionsBoundedTransport
import com.muyuchat.mca.agent.inference.OpenAiResponsesBoundedTransport
import com.muyuchat.mca.agent.inference.RuntimeProfileStorePendingProfileGuard
import com.muyuchat.mca.agent.memory.AgentMemorySelectionService
import com.muyuchat.mca.agent.memory.AgentMemoryStore
import com.muyuchat.mca.agent.memory.AgentMemoryToolArgumentNormalizer
import com.muyuchat.mca.agent.memory.data.RoomAgentMemoryPersistence
import com.muyuchat.mca.agent.platform.AgentForegroundLeaseController
import com.muyuchat.mca.agent.platform.AgentRunNotificationProtocol
import com.muyuchat.mca.agent.platform.AgentRunProcessGuard
import com.muyuchat.mca.agent.platform.AgentRunStopActionCallback
import com.muyuchat.mca.agent.platform.AgentRunStopActionRouter
import com.muyuchat.mca.agent.platform.AgentRunStopCallbackOutcome
import com.muyuchat.mca.agent.platform.AgentRunStopCallbackResult
import com.muyuchat.mca.agent.security.AgentFrozenCommandFactory
import com.muyuchat.mca.agent.security.AgentPermissionBroker
import com.muyuchat.mca.agent.toolpack.RhinoToolPackageScriptEngine
import com.muyuchat.mca.agent.toolpack.ToolPackageInstallStore
import com.muyuchat.mca.agent.toolpack.ToolPackageLifecycleService
import com.muyuchat.mca.agent.toolpack.ToolPackageScriptRuntime
import com.muyuchat.mca.agent.toolpack.WorkspaceToolPackageHostHandler
import com.muyuchat.mca.agent.toolpack.augmentedWithPackageTools
import com.muyuchat.mca.agent.toolpack.defaultToolPackageRuntime
import com.muyuchat.mca.agent.toolpack.enabledToolPackageExecutors
import com.muyuchat.mca.agent.tools.OkHttpAgentHttpTextClient
import com.muyuchat.mca.agent.tools.AgentToolNormalizerRoutes
import com.muyuchat.mca.agent.tools.CatalogWorkflowToolRegistry
import com.muyuchat.mca.agent.tools.extendedAgentToolCatalog
import com.muyuchat.mca.agent.workflow.AgentOwnedWorkflowLauncher
import com.muyuchat.mca.agent.workflow.AgentWorkflowLauncher
import com.muyuchat.mca.agent.workflow.AgentWorkspaceCommandTaskGateway
import com.muyuchat.mca.agent.workflow.CompositeWorkflowDefinitionStore
import com.muyuchat.mca.agent.workflow.FileAgentWorkflowDefinitionStore
import com.muyuchat.mca.agent.workflow.FileAgentWorkflowRecipeStore
import com.muyuchat.mca.agent.workflow.RecipeWorkflowDefinitionStore
import com.muyuchat.mca.agent.workflow.FileWorkflowEntryReceiptStore
import com.muyuchat.mca.agent.workflow.FileWorkflowRunHistoryStore
import com.muyuchat.mca.agent.workflow.FileWorkflowScheduleStore
import com.muyuchat.mca.agent.workflow.RegisteredWorkflowToolGateway
import com.muyuchat.mca.agent.workflow.WorkflowEntryService
import com.muyuchat.mca.agent.workflow.WorkflowExecutionService
import com.muyuchat.mca.agent.workflow.WorkflowScheduleService
import com.muyuchat.mca.agent.workflow.WorkflowTriggerFacade
import com.muyuchat.mca.WorkManagerWorkflowWakeScheduler
import com.muyuchat.mca.facade.ChatExecutionFacade
import com.muyuchat.mca.presentation.AgentMcpAdminService
import com.muyuchat.mca.presentation.AgentPackageService
import com.muyuchat.mca.presentation.AgentSkillAdminService
import com.muyuchat.mca.presentation.AgentWorkflowAdminService
import com.muyuchat.mca.presentation.AgentWorkflowScheduleService
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

private const val STARTUP_TAG = "AgentStartup"

/**
 * Composition boundary of the native Kotlin Agent (Agent V1).
 *
 * It owns the Agent data assembly, the one model route (local engine + cloud records), the run
 * approval/tool-catalog chain, the tool-package registry, Skills/MCP stores and the runtime itself,
 * plus the management services over those instances. MainRuntimeAssembly only creates it; DSH and
 * the native Agent stay independent runtimes and neither creates the other.
 *
 * Lifetime: [agentOwnerScope] survives page/tab changes and rotation (viewModelScope does not) and
 * is cancelled by [close] when the startup session ends. [close] is the single settlement point:
 * it refuses new work, closes the runtime, releases network resources this assembly created, then
 * cancels the scope. Order is preserved from the previous inline wiring.
 *
 * The chat facade and cloud store are passed as typed providers/singletons owned by the app
 * container; this assembly never creates a second facade, store or engine.
 */
internal class AgentHostAssembly(
    private val application: Application,
    parentScope: CoroutineScope,
    private val engine: McaInferenceService,
    private val chatExecutionFacade: () -> ChatExecutionFacade,
    private val runtimeProfileStore: ModelRuntimeProfileStore,
    private val cloudApiStore: CloudApiStore
) {
    /**
     * Dedicated owner scope for the Agent runtime. It survives page/tab changes and rotation
     * (viewModelScope does not), but is cancelled with the startup session when the ViewModel is
     * finally cleared. The Agent runtime is a process-level invariant enforced by the composition;
     * see ADR-0002 D3 for the engine-scope exception and its exit condition.
     */
    private val agentOwnerJob: Job by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        SupervisorJob(parentScope.coroutineContext[Job])
    }


    private val agentOwnerScope: CoroutineScope by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CoroutineScope(parentScope.coroutineContext + agentOwnerJob)
    }

    /**
     * 当前正在看的会话 id，用于抑制"你正看着它"的通知。
     *
     * ## 为什么是可变绑定而不是构造参数
     *
     * 这份状态的唯一来源是 `UiStateStore`，而它属于 `MainRuntimeAssembly.createPorts(...)` 的
     * 作用域 —— `agentHost` 是更早构造的属性，构造时拿不到它。与其为了一个抑制判断去
     * 造第二份全局会话变量（`AgentAttentionNotifier` 的注释明确警告过这件事），
     * 不如让持有方在拿到 store 后绑定一次。默认 null 表示"未知"，**未知一律不抑制**，
     * 宁可多弹一次也不漏弹。
     */
    @Volatile
    private var activeChatSessionIdProvider: () -> String? = { null }

    @Volatile
    private var activeRunningBinding: Pair<String, com.muyuchat.core.agent.contract.AgentModelBinding>? = null

    internal fun isLocalEngineVisionReady(
        expectedBinding: com.muyuchat.core.agent.contract.AgentModelBinding? = null
    ): Boolean {
        if (!engine.stats.value.loaded) return false
        val profile = engine.activeExecutionProfile() ?: return false
        if (expectedBinding != null &&
            (profile.modelId != expectedBinding.modelId ||
                profile.runtimeIdentity.identityHash != expectedBinding.assetFingerprint)
        ) {
            return false
        }
        val nativeStats = runCatching { engine.nativeStatsJson() }.getOrDefault("")
        return com.muyuchat.mca.agent.inference.AgentRunVisionSupport.isLocalEngineStatsVisionReady(
            runtime = profile.runtimeIdentity.runtime,
            loaded = true,
            nativeStatsJson = nativeStats
        )
    }

    internal fun bindActiveChatSession(provider: () -> String?) {
        activeChatSessionIdProvider = provider
    }

    /**
     * "这个会话多了一条 Agent 消息"的通知通道。
     *
     * ## 解决什么
     *
     * run 结束时 `RoomAgentTurnSummarySink` 把交接/总结消息写进 `chat_messages`，但**写库不会
     * 让聊天页重新读**。2026-11-13 真机：运行卡正确消失，交接消息却要重进会话或重启才出现
     * （`DELIVERY_AGENT_IN_CHAT_2026-11-13.md` §7.14）。
     *
     * ## 为什么是一条独立通道而不是"改刷新触发"
     *
     * 这条通道只广播**事实**（哪个会话新增了消息），谁来重读由订阅方决定。这样它可以独立
     * 测试，也不与 `ChatMessageListSection` 的 `LaunchedEffect` 取消语义纠缠。
     *
     * 用 `extraBufferCapacity = 1` + `DROP_OLDEST`：一次 run 只关心"有新消息"这件事，
     * 连续两次通知合并成一次重读是正确行为，阻塞写入方则是错误行为。
     */
    private val agentMessageInserted = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )

    /**
     * 订阅"某个会话多了 Agent 消息"。订阅方负责把 `sessionId` 与当前会话比对后重读。
     *
     * ## 状态：**暂无订阅方**（2026-11-13）
     *
     * 广播端已经接好（`RoomAgentTurnSummarySink.onMessageInserted` → `tryEmit`），
     * 读取端也已经备好（`ChatSessionStore.messagesOf(sessionId)`，按会话 `suspend` 读、
     * 失败返回 `null` 而非空列表）。**缺的是 `MainViewModel` 里的消费与写回**。
     *
     * 没有在本轮接上的理由：
     *
     * 1. 写回需要一个新的状态域（`UiStateStore` 的 `project`/`merge` 是**域限定**的，
     *    现有 12 个 writer 里没有 messages 域），新增一个域类型属于数据结构扩张；
     * 2. `MainViewModel.kt` 已 999 行，贴着 1000 行硬上限（同文件内其他协作者也在改它）；
     * 3. `messages` 的合并必须与 `isGenerating` 一致地更新，否则会打断流式输出——
     *    这需要先确认写回时序，不能顺手塞进去。
     *
     * 与之同类的既有实例：`AgentRunNotificationController` 也是"写了没接"
     * （ADR 0002 §7.6 自认）。**保留并标注，而不是删掉**，因为广播端与读取端都是
     * 独立可测的正确设计，缺的只是最后一跳。
     */
    internal val agentMessagesInserted: SharedFlow<String> = agentMessageInserted.asSharedFlow()

    private val agentDataAssembly: AgentDataAssembly by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AgentDataAssembly(
            database = McaRoomDatabase.get(application),
            filesDir = application.filesDir
        )
    }

    /**
     * One memory persistence/store/selection-service set per startup session, owned by
     * [AgentDataAssembly] over the shared `mca.db`. These accessors exist so the runtime wiring
     * below (and a future memory admin surface) uses the same instances instead of constructing a
     * second store or database handle.
     */
    internal val agentMemoryPersistence: RoomAgentMemoryPersistence
        get() = agentDataAssembly.memoryPersistence

    internal val agentMemoryStore: AgentMemoryStore
        get() = agentDataAssembly.memoryStore

    internal val agentMemorySelectionService: AgentMemorySelectionService
        get() = agentDataAssembly.memorySelectionService

    /**
     * Durable Skill manifests live under the same no-backup Agent root as task packages. Snapshots
     * are immutable file trees; the manager is the only owner that mutates the manifest store.
     */
    private val agentSkillManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val skillsRoot = File(
            application.filesDir,
            AgentDataAssembly.AGENT_ROOT_DIRECTORY + File.separator + "skills"
        )
        AgentSkillManager(
            store = FileAgentSkillStore(skillsRoot),
            snapshots = FileAgentSkillSnapshotRepository(File(skillsRoot, "snapshots")),
            revocations = AgentSkillRevocationPort { revocation ->
                // A disabled/uninstalled Skill invalidates every pending approval of every
                // non-terminal run: no already-approved command may execute against a newer
                // catalog snapshot. Runs themselves are not cancelled; the next step re-freezes.
                agentOwnerScope.launch(Dispatchers.IO) {
                    runCatching {
                        agentDataAssembly.journal.listNonTerminalRuns(50).forEach { snapshot ->
                            agentDataAssembly.approvalStore.invalidatePendingForRun(snapshot.run.runId)
                        }
                    }
                }
            }
        )
    }

    /** Durable MCP server configs; shared by the management page and the per-run catalog provider. */
    private val mcpServerStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        // The store appends its own agent/mcp segment; passing a pre-joined path would read and
        // write a second, invisible config file (the management page and runs would disagree).
        AgentMcpConfigMigration.migrateIfNeeded(application.filesDir)
        AgentMcpServerStore(application.filesDir)
    }

    private var agentRuntimeRef: AgentRuntimeAssembly? = null
    private var agentScreenPortRef: com.muyuchat.mca.agent.tools.AndroidAgentScreenPort? = null
    @Volatile
    internal var lastSelectedTemplateId: String? = null
    @Volatile
    private var lastObservedRunStates = java.util.concurrent.ConcurrentHashMap<String, com.muyuchat.core.agent.contract.AgentRunState>()

    /**
     * One preference store for the whole process: the extraction side (`createTask`) and the prompt
     * side ([com.muyuchat.mca.agent.knowledge.MemoryAgentPreferencePort]) must observe the same
     * instance, otherwise a preference would be stored but never reach a prompt.
     */
    private val agentPreferenceMemory by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.muyuchat.mca.agent.knowledge.AgentPreferenceMemory()
    }

    /** Prompt-side adapter over [agentPreferenceMemory]; cached render per store revision. */
    private val agentPreferencePort: com.muyuchat.core.agent.contract.AgentPreferencePort by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        val base = com.muyuchat.mca.agent.knowledge.MemoryAgentPreferencePort(agentPreferenceMemory)
        object : com.muyuchat.core.agent.contract.AgentPreferencePort {
            override fun preferenceText(): String {
                val parts = mutableListOf<String>()
                val userPrefs = base.preferenceText()
                if (userPrefs.isNotBlank()) parts += userPrefs
                if (com.muyuchat.mca.agent.live.AgentFastGuiPolicy.isEnabled()) {
                    parts += com.muyuchat.mca.agent.live.AgentFastGuiPolicy.FAST_GUI_PROMPT_DIRECTIVE.trim()
                }
                parts += com.muyuchat.mca.agent.live.AgentFastGuiPolicy.executionSurfaceDirective()
                return parts.joinToString("\n")
            }
        }
    }

    /**
     * Process-protection guard driven by committed run transitions (via ObservingAgentJournal). It
     * acquires only while RUNNING and releases on waiting/paused/terminal states.
     */
    private val agentRunProcessGuard by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AgentRunProcessGuard(AgentForegroundLeaseController(application))
    }

    /** Notification stop action -> exact scoped owner cancel; stale/different runs never reach it. */
    private val agentRunStopActionRouter by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AgentRunStopActionRouter(
            activeRunProvider = agentRunProcessGuard::activeStopAction,
            callback = AgentRunStopActionCallback { action ->
                agentOwnerScope.launch {
                    agentRuntimeRef?.requestCancelFromNotification(action.runId, action.epoch)
                }
                AgentRunStopCallbackResult(
                    AgentRunStopCallbackOutcome.ACCEPTED,
                    "agent_stop_dispatched"
                )
            }
        )
    }

    /** N09/N10/R4: executable tool packages (real Rhino engine + workspace read-only host family). */
    private val toolPackageStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ToolPackageInstallStore(
            File(
                application.filesDir,
                AgentDataAssembly.AGENT_ROOT_DIRECTORY + File.separator + "toolpackages-v2"
            )
        )
    }

    private val toolPackageRuntime by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        // Memory/artifact writes remain denied until their real stores are wired; the catalog also
        // refuses write-capable packages, so a package can never assume a half-wired capability.
        ToolPackageScriptRuntime(
            RhinoToolPackageScriptEngine(),
            WorkspaceToolPackageHostHandler(agentDataAssembly.workspaceFilePort)
        )
    }

    private val packageExecutorSnapshot = com.muyuchat.mca.agent.toolpack.ToolPackageExecutorSnapshot()

    private val toolPackageLifecycle by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ToolPackageLifecycleService(
            store = toolPackageStore,
            runtime = toolPackageRuntime,
            onStateChanged = { refreshEnabledPackageTools() }
        )
    }

    private fun refreshEnabledPackageTools() {
        agentOwnerScope.launch(Dispatchers.IO) {
            packageExecutorSnapshot.refresh {
                enabledToolPackageExecutors(toolPackageStore, toolPackageRuntime)
            }
        }
    }

    /** One load shared by the background refresh and the first-run resolution barrier. */
    private suspend fun loadEnabledPackageExecutors(): List<AgentToolExecutor> =
        runCatching {
            enabledToolPackageExecutors(toolPackageStore, toolPackageRuntime)
        }.getOrElse { emptyList() }

    private var agentCloudHttpClientRef: OkHttpClient? = null
    private var agentToolHttpClientRef: OkHttpClient? = null

    /** Dedicated transport for the explicitly opted-in `http.get` tool; closed with the assembly. */
    private fun agentToolHttpClient(): OkHttpClient = synchronized(this) {
        agentToolHttpClientRef ?: OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
            .also { agentToolHttpClientRef = it }
    }

    private fun agentCloudHttpClient(): OkHttpClient = synchronized(this) {
        agentCloudHttpClientRef ?: OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
            .also { agentCloudHttpClientRef = it }
    }

    /**
     * True only because [runtime] routes every cloud binding through [AgentRoutingModelPort] into
     * [AgentCloudModelAdapter]. Production catalog visibility must be derived from this flag:
     * offering a cloud model while the runtime still had a local-only port would select a model
     * that can never execute through the adapter it was listed for.
     */
    internal val cloudModelRoutingWired: Boolean = true

    /**
     * The single Agent runtime for this startup session. Local bindings keep the existing
     * engine/facade path through [McaAgentLocalModelAdapter]; cloud bindings in the same runtime go
     * through [AgentCloudModelAdapter] with the exact record config, both behind
     * [AgentRoutingModelPort]. It never creates an engine, supervisor or second execution body.
     */
    /**
     * The one definition read surface used by the run executor, the launcher and the admin service.
     *
     * Graph drafts/published versions are immutable once published; legacy recipes keep their own
     * `recipe-` namespace. Both callers therefore resolve the exact definition version a run pinned
     * without a second editable source.
     */
    private val workflowDefinitionStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CompositeWorkflowDefinitionStore(
            recipes = RecipeWorkflowDefinitionStore(workflowRecipeStore),
            graphStore = FileAgentWorkflowDefinitionStore(File(workflowRoot, "definitions"))
        )
    }

    fun runtime(): AgentRuntimeAssembly = synchronized(this) {
        agentRuntimeRef?.let { return it }
        val facade = chatExecutionFacade()
        val data = agentDataAssembly
        // One retention instance is shared by the adapter (which releases) and the run-settlement
        // source (which reports whether the fence is really gone). It is never re-created per run.
        val agentLeaseRetention = AgentModelLeaseRetention()
        val stopSettlementSource = AgentLeaseRunStopSettlementSource(
            retention = agentLeaseRetention,
            scope = agentOwnerScope,
            // A stop-driven release can land after the owner's bounded settlement query; the
            // STOPPING run epoch binds the late receipt to the exact run.
            lookupStoppingRunEpoch = { runId -> agentRuntimeRef?.stoppingRunEpoch(runId) },
            reportLateSettlement = { receipt -> agentRuntimeRef?.reportStopSettlement(receipt) }
        )
        val localModelPort = McaAgentLocalModelAdapter(
            loadImages = data::loadLocalImages,
            engine = McaInferenceServiceEngineSurface(engine),
            facade = facade,
            pendingProfiles = RuntimeProfileStorePendingProfileGuard(runtimeProfileStore),
            retention = agentLeaseRetention,
            stopProof = EngineAgentStopProofSource(
                McaInferenceServiceStopSettlementSurface(engine)
            ),
            scope = agentOwnerScope,
            leaseSettlements = stopSettlementSource
        )
        // Cloud bindings resolve the exact record config from `providerId == cloud:<recordId>`;
        // the legacy store config is only used when the binding carries no record id. A cloud
        // model with protocol NONE stays listed in the picker but is rejected by the adapter
        // before any credential is read or any HTTP call is created.
        val cloudModelPort = AgentCloudModelAdapter(
            configSource = CloudApiStoreConfigSource(cloudApiStore),
            transport = OpenAiResponsesBoundedTransport(agentCloudHttpClient()),
            requestConfig = CloudStoreModelConfigResolver(cloudApiStore),
            // Prompted wire for OPENAI_COMPATIBLE records: same strict terminal rules, no native
            // tool declarations. ANTHROPIC stays an explicit typed rejection.
            chatCompletionsTransport = OpenAiChatCompletionsBoundedTransport(agentCloudHttpClient())
        )
        // One model port for the runtime: the route is decided from the frozen binding only, and
        // exact stops are routed back to the adapter that owns the attempt.
        val routedModelPort = AgentRoutingModelPort(
            local = localModelPort,
            cloud = cloudModelPort
        )
        // debug + `files/scripted-model` 时换成脚本化端口：没有真实模型也能在真机跑完整轮 run。
        // 不启用时原样返回 `routedModelPort`，装配处照旧只传同一个 `modelPort`。
        com.muyuchat.mca.agent.testing.RawModelLogDecorator.rememberFilesDir(application.filesDir)
        val modelPort = com.muyuchat.mca.agent.testing.RawModelLogDecorator.decorate(
            application,
            com.muyuchat.mca.agent.testing.ScriptedAgentModel.decorate(
            application,
            routedModelPort
        )
        )
        val broker = AgentPermissionBroker(data.approvalStore)
        // One persisted document: global ALLOW/ASK/FORBID default + per-tool exceptions. Absent or
        // corrupt values decode to "everything asks", which is the pre-policy behaviour.
        val approvalPolicyStore =
            com.muyuchat.mca.agent.security.AgentToolApprovalPolicyStore(application)
        val hook = AgentToolPermissionHook(
            // The default factory stays built-in-only for tests/other callers; production injects
            // the composite that also validates memory.search before an approval is created.
            factory = AgentFrozenCommandFactory(
                normalizer = AgentToolNormalizerRoutes.production()
            ),
            broker = broker,
            invocations = data.toolInvocationLedger,
            approvalPolicySource = approvalPolicyStore
        ).hook()
        // Base catalog (N04): built-ins + the Skills enabled when THIS run starts. The snapshot is
        // resolved per run, so enabling/disabling/updating a Skill affects the next run and never
        // mutates a run that already resolved its catalog.
        // N08: the write family only needs the existing file port; http/terminal stay unregistered
        // until a production egress gate / executable sandbox exists.
        refreshEnabledPackageTools()
        val screenPort = com.muyuchat.mca.agent.tools.AndroidAgentScreenPort(
                // OCR 兜底：无障碍树读不到文字时，对截图跑一次**离线**中文文本识别。
                // 触发策略是严格的（`AgentOcrFallbackPolicy`），所以常态读屏不会多付一次推理。
                ocrEngine = com.muyuchat.mca.agent.screen.MlKitAgentOcrEngine(),
                launchApp = { target ->
                    com.muyuchat.mca.agent.tools.launchAppOnDevice(application, target)
                },
                // 只有云端视觉模型能消费截图。本地模型收的是纯文本 `AgentModelRequest`，
                // 给它一段 8000 字符的 base64 只会白占一半工具结果预算（16 KiB）而不提供任何信息。
                // 在**调用时**读取配置：用户可以在会话中途切换模型。
                modelAcceptsImages = {
                    val runningBinding = activeRunningBinding?.second
                    com.muyuchat.mca.agent.inference.AgentRunVisionSupport.modelAcceptsImages(
                        binding = runningBinding,
                        cloudRecordSupportsVision = { recordId ->
                            runCatching {
                                com.muyuchat.mca.agent.inference.AgentRunVisionSupport.recordSupportsVision(
                                    records = cloudApiStore.loadModels(),
                                    fallbackStoreSupportsVision = cloudApiStore.load().supportsVision,
                                    recordId = recordId
                                )
                            }.getOrDefault(false)
                        },
                        localEngineVisionReady = { isLocalEngineVisionReady(runningBinding) }
                    )
                },
                // 用户正在自己操作屏幕时，拒绝改屏动作（不暂停 run）。
                // 判据在无障碍控制器里采集：内容变化 + 不在我们自己的冷却期内 + 连续多次。
                // 未附加服务或从未判定过时该属性为 false，因此不会误拦。
                userTakeoverActive = {
                    com.muyuchat.core.dsh.a11y.android.DshA11yController.instance
                        .userTakeoverActive
                },
                guiCandidatesResolver = AgentKernelHostWiring::guiCandidates,
                pageDiffVerifier = AgentKernelHostWiring::verifyAction,
                pageDiffer = AgentKernelHostWiring::diffPages,
                postActionWaitPolicy = com.muyuchat.mca.agent.tools.PostActionWaitPolicy.BOUNDED_DEFAULT,
                pageChangeWaiter = { afterPackage, afterWindowId, timeoutMs ->
                    val waitResult = com.muyuchat.core.dsh.a11y.android.DshA11yController.instance
                        .awaitPageChange(
                            afterPackage = afterPackage,
                            afterWindowId = afterWindowId,
                            timeoutMillis = timeoutMs
                        )
                    waitResult.state == com.muyuchat.core.dsh.a11y.android.GuiObservationState.PAGE_STABLE ||
                        waitResult.state == com.muyuchat.core.dsh.a11y.android.GuiObservationState.EXPECTED_STATE_REACHED
                }
            )
        agentScreenPortRef = screenPort
        val builtIns = extendedAgentToolCatalog(
            filePort = data.workspaceFilePort,
            deviceStatusSource = com.muyuchat.mca.agent.tools.DeviceStatusSource.android(application),
            deviceNotificationSink = com.muyuchat.mca.agent.tools.DeviceNotificationSink.android(application),
            deviceUrlLauncher = com.muyuchat.mca.agent.tools.DeviceUrlLauncher.android(application),
            deviceClipboardSink = com.muyuchat.mca.agent.tools.DeviceClipboardSink.android(application),
            deviceSettingsLauncher =
                com.muyuchat.mca.agent.tools.DeviceAppSettingsLauncher.android(application),
            // `device.screen` rides the app's existing accessibility engine: the same
            // DshA11yController the DSH capability lane uses, so there is exactly one tapper and one
            // typer in the app. Registered unconditionally — with the service disabled every call
            // answers SCREEN_SERVICE_DISABLED instead of silently succeeding.
            // The port has no Context of its own; launch is pure PackageManager work, so the host
            // supplies it here instead of threading an Application through the tool layer.
            // 虚拟屏：DSH 侧登记、这里取用；特权通道不可用时工具仍注册，按次回答原因。
            // 虚拟屏走 shell 建屏：MediaProjection 建出来的显示 canHostTasks=false，应用跑不上去
            // （真机证据见 docs/verification 的 AC/AE 两节）。shell 用 OWN_CONTENT_ONLY 建的屏
            // 才能真正承载应用，画面回到本进程的 ImageReader。
            // 虚拟屏路由：内置特权通道优先，外部特权服务后备。两条路径是同一能力的两个实现，
            // 会话一旦落在某条路径上，后续 see/tap/close 必须回到同一条（见 PrivVirtualScreenRouter）。
            deviceVirtualScreenPort = com.muyuchat.mca.priv.PrivVirtualScreenRouter(
                embedded = com.muyuchat.mca.priv.EmbeddedVirtualScreenPort(
                    // 通道是 socket 调用：必须在 IO 上跑。放在主线程会触发
                    // NetworkOnMainThreadException，被 runCatching 吞掉后表现为
                    // 「channel-not-running」——2026-11-18 真机就是这么误导了一整轮。
                    channel = { line ->
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.muyuchat.mca.priv.McaPrivilegedChannelAccess.command(application, line)
                        }
                    }
                ),
                externalPrivilege = com.muyuchat.mca.agent.tools.ShellAgentVirtualScreenPort(
                gatewayProvider = {
                    com.muyuchat.mca.VscreenShellClient.connect(application)
                        ?.let { service ->
                            // 命令通道优先走 App 内置特权通道（不依赖外部特权服务），建屏仍走外部特权服务：
                            // `input -d N ...` 只有 shell 身份能带 `-d`，而建屏依赖常驻在 shell 进程里的
                            // AIDL 服务（M2 才搬到内置服务端）。内置通道不可用时这里会自动退回外部特权服务。
                            com.muyuchat.mca.priv.EmbeddedFirstShellGateway(
                                externalPrivilege = com.muyuchat.mca.agent.tools.AidlShellDisplayGateway(service),
                                embeddedAvailable = { true },
                                embeddedRun = { command ->
                                    // 同样不能留在主线程：这里由虚拟屏端口的 runShellCommand 调用。
                                    val argv = com.muyuchat.mca.priv.SimpleShellCommandParser.split(command)
                                    if (argv == null) {
                                        -1
                                    } else {
                                        val outcome = kotlinx.coroutines.runBlocking(
                                            kotlinx.coroutines.Dispatchers.IO
                                        ) {
                                            com.muyuchat.mca.priv.McaPrivilegedChannelAccess
                                                .exec(application, argv)
                                        }
                                        when (outcome) {
                                            is com.muyuchat.mca.priv.PrivExecOutcome.Ok -> outcome.code
                                            else -> -1
                                        }
                                    }
                                }
                            )
                        }
                }
                )
            ),
            deviceScreenPort = screenPort,
            taskPolicyForRun = { runId -> agentRuntimeRef?.taskPolicyForRun(runId) },
            mainScreenReady = {
                com.muyuchat.core.dsh.a11y.android.DshA11yController.instance.isRunning
            },
            onSurfaceMismatch = AgentLiveSurfaceWiring::publishSurfaceMismatch,
            // `terminal.exec` rides the app-private workspace as its cwd. The sandbox reports
            // isAvailable only after a real probe (workspace writable + a known binary actually runs),
            // so on a device/ABI where that fails the tool stays unregistered instead of advertising
            // a capability it cannot honour. The whitelist stays DEFAULT; EXTENDED is opt-in.
            terminalSandbox = com.muyuchat.mca.agent.tools.AndroidAgentTerminalSandbox(
                workspace = runCatching {
                    java.io.File(application.filesDir, "agent/terminal").also { it.mkdirs() }
                }.getOrElse { java.io.File(application.filesDir, "agent") }
            )
        )
            .augmentedWithPackageTools { packageExecutorSnapshot.current() }
        val skillCatalogProvider = RunScopedSkillCatalogProvider(
            builtInCatalog = builtIns,
            skillSnapshotSource = { availableKeys: Set<String> ->
                agentSkillManager.buildRunSnapshot(availableKeys)
            }
        )
        // Run-scoped HTTP catalog: http.get is opt-in via enabledToolKeys on a NETWORK_ENABLED,
        // non-offline policy. The installed executor is bound to the exact run id; absent opt-in
        // the catalog is returned unchanged and the tool never reaches a prompt.
        val httpCatalogProvider = AgentHttpToolCatalogProvider(
            baseCatalogFor = skillCatalogProvider::catalogFor,
            client = OkHttpAgentHttpTextClient(agentToolHttpClient())
        )
        // Run-scoped memory catalog: the per-run built-in + Skill catalog is the base, and
        // memory.search is installed only when that exact task has a live frozen selection and the
        // run policy is LOCAL_ONLY.
        val memoryCatalogProvider = AgentMemoryToolCatalogProvider(
            baseCatalogFor = httpCatalogProvider::catalogFor,
            store = data.memoryStore,
            selections = data.memorySelectionService
        )
        // MCP is the OUTERMOST per-run decorator: the Skill/Memory decorators have a no-op release(),
        // so only this position makes release() revoke the run grants and close the MCP session.
        // catalogFor delegates down to memory + Skills (their surface is kept) and only appends
        // granted MCP adapters; a server with no durable authorization never reaches the catalog.
        val mcpCredentialStore = com.muyuchat.mca.agent.extensions.mcp.KeystoreMcpCredentialStore(application)
        val mcpCatalogProvider = RunScopedAgentToolCatalogProvider(
            delegate = memoryCatalogProvider,
            serverStore = mcpServerStore,
            grantStore = data.egressGrantStore,
            grantBinder = AgentMcpRunGrantBinder(
                serverStore = mcpServerStore,
                grantStore = data.egressGrantStore
            ),
            credentialProvider = com.muyuchat.mca.agent.extensions.mcp.McpCredentialProvider { ref ->
                mcpCredentialStore.get(ref)
            }
        )
        // Cold-start barrier: a run that resolves its catalog before the async package refresh has
        // committed must wait for the first load instead of freezing an empty package surface.
        val packageReadyProvider = com.muyuchat.mca.agent.composition.PackageReadyToolCatalogProvider(
            delegate = mcpCatalogProvider,
            awaitReady = { packageExecutorSnapshot.awaitInitial(::loadEnabledPackageExecutors) }
        )
        // Outermost decorator: records the immutable catalogHash/tool surface this run executed
        // with, and drops it when the coordinator releases the run-scoped catalog.
        val catalogProvider = AgentRunCatalogSnapshotRecorder(packageReadyProvider)
        // Durable task -> conversation map plus the sink that writes a finished run's summary back.
        // Both are app-owned: the runtime only ever sees the ids.
        val chatSessionDao = McaRoomDatabase.get(application).chatSessionDao()
        val chatBindingStore = com.muyuchat.mca.agent.projection.FileAgentTaskChatBindingStore(
            java.io.File(application.filesDir, "agent/chat-bindings")
        )
        val agentRunStatusNotifier = com.muyuchat.mca.agent.platform.AgentRunStatusNotifier(application)
        // 「任务需要你」通知：与前台运行状态卡分离（状态卡随前台服务释放而消失，等待事件必须留存），
        // 点按只负责把人送回会话，见 AgentAttentionTapRouter 的陈旧防护。
        val agentAttentionNotifier = com.muyuchat.mca.agent.notify.AgentAttentionNotifier(
            context = application,
            isAppForeground = {
                com.muyuchat.mca.ProcessUiLifecycleEvents.current() ==
                    com.muyuchat.mca.ProcessUiLifecycleEvent.FOREGROUNDED
            },
            // 用户正看着这个会话时不再弹一条通知：他当场就能看到审批卡。
            currentSessionId = { activeChatSessionIdProvider() }
        )
        // run 停在前台期间时，planner 正确地"不打扰"；用户随后切到后台，
        // 不会再有新的 run 状态变化，这条"需要你"通知就永远发不出来。
        // 所以在进程退到后台的那一刻补一次重算。
        agentOwnerScope.launch {
            com.muyuchat.mca.ProcessUiLifecycleEvents.events.collect { event ->
                if (event != com.muyuchat.mca.ProcessUiLifecycleEvent.BACKGROUNDED) return@collect
                // 先按**持久化状态**找一条在等人的 run：重启后本进程可能一条 run 都没评估过，
                // 此时只靠内存里的 lastRun 会什么都发不出来 —— 而库里明明还排着任务。
                val fromJournal = runCatching {
                    data.journal.listNonTerminalRuns(20)
                        .firstOrNull { snapshot ->
                            snapshot.run.state ==
                                com.muyuchat.core.agent.contract.AgentRunState.WAITING_APPROVAL ||
                                snapshot.run.state ==
                                com.muyuchat.core.agent.contract.AgentRunState.WAITING_USER
                        }
                }.getOrNull()
                if (fromJournal != null) {
                    agentAttentionNotifier.update(
                        fromJournal.run,
                        chatBindingStore.chatFor(fromJournal.run.taskId)
                    )
                } else {
                    // 持久化状态里没有在等人的 run 时才回退到内存里最近评估过的那条。
                    agentAttentionNotifier.refresh()
                }
            }
        }
        AgentKernelHostWiring.initializeDiagnostics(application)
        com.muyuchat.mca.agent.live.AgentLiveController.attachContext(
            application, com.muyuchat.mca.overlay.live.AgentLiveOverlayService,
        )
        AgentLiveSurfaceWiring.installSteeringGateway { agentRuntimeRef }
        AgentRuntimeAssembly(
            data = data,
            modelPort = modelPort,
            toolCatalogProvider = catalogProvider,
            commandHook = hook,
            permissionBroker = broker,
            approvalPolicySource = approvalPolicyStore,
            scope = agentOwnerScope,
            stopSettlementSource = stopSettlementSource,
            // A cancel must reach the exact engine request before the owner cancels the job: a
            // native runner may ignore coroutine cancellation and keep its lease while STOPPING.
            stopLiveModelAttempts = { runId -> localModelPort.stopRun(runId) },
            interruptActiveModelAttemptTarget = { target ->
                if (!routedModelPort.hasActiveAttempt(target.runId, target.attemptId)) {
                    false
                } else {
                    agentOwnerScope.launch {
                        runCatching { routedModelPort.stopAttempt(target.runId, target.attemptId) }
                    }
                    true
                }
            },
            onInterjectionsApplied = { runId, commandIds, detail ->
                com.muyuchat.mca.agent.live.AgentLiveController.reportSteeringOutcome(
                    runId = runId,
                    commandId = commandIds.firstOrNull().orEmpty(),
                    status = com.muyuchat.mca.agent.live.SteeringReceiptStatus.APPLIED,
                    detail = detail
                )
            },
            onSurfaceUnappliedToChat = { runId, chatSessionId, records, cancelled ->
                val existingMarkers = runCatching {
                    chatSessionDao.messages(chatSessionId)
                        .mapNotNull { it.reasoningContent }
                        .toHashSet()
                }.getOrDefault(emptySet())
                var insertedAny = false
                var nextPos = (runCatching { chatSessionDao.messages(chatSessionId).lastOrNull()?.position }.getOrNull() ?: -1) + 1
                val prefix = if (cancelled) "任务已取消，以下补充要求尚未应用（可复制或重新发送）：\n" else "任务已结束，以下补充要求尚未应用（可复制或重新发送）：\n"
                val newEntities = ArrayList<com.muyuchat.mca.ChatMessageEntity>()
                for (rec in records) {
                    val marker = "agent-interjection-unapplied:${rec.interjectionId}"
                    if (marker in existingMarkers) continue
                    newEntities += com.muyuchat.mca.ChatMessageEntity(
                        sessionId = chatSessionId,
                        position = nextPos++,
                        role = "ASSISTANT",
                        content = prefix + rec.text,
                        createdAt = System.currentTimeMillis(),
                        tokenCount = 0,
                        reasoningContent = marker,
                        agentTraceJson = null
                    )
                    insertedAny = true
                }
                if (newEntities.isNotEmpty()) {
                    chatSessionDao.insertMessages(newEntities)
                    if (insertedAny) agentMessageInserted.tryEmit(chatSessionId)
                }
            },
            selectedTemplateIdProvider = { lastSelectedTemplateId },
            contextPlanner = AgentKernelHostWiring::planContextAdvice,
            protocolPreScanner = AgentKernelHostWiring::preScanProtocol,
            pageChangeWaiter = { afterPackage, afterWindowId, timeoutMs ->
                val waitResult = com.muyuchat.core.dsh.a11y.android.DshA11yController.instance
                    .awaitPageChange(
                        afterPackage = afterPackage,
                        afterWindowId = afterWindowId,
                        timeoutMillis = timeoutMs
                    )
                waitResult.state == com.muyuchat.core.dsh.a11y.android.GuiObservationState.PAGE_STABLE ||
                    waitResult.state == com.muyuchat.core.dsh.a11y.android.GuiObservationState.EXPECTED_STATE_REACHED
            },
            screenSnapshotProvider = { runId ->
                agentScreenPortRef?.latestGuiSnapshot(runId)?.let { snap ->
                    com.muyuchat.mca.agent.gui.GuiObservationSnapshot(
                        displayId = snap.displayId,
                        sessionKey = snap.sessionKey,
                        packageName = snap.packageName,
                        generation = snap.generation,
                        windowId = snap.windowId,
                        nodes = snap.nodes
                    )
                }
            },
            onUnsettledInterjections = { runId, closure ->
                val count = closure.rejectedEntries.size
                if (count > 0) {
                    com.muyuchat.mca.agent.live.AgentLiveController.reportSteeringOutcome(
                        runId = runId,
                        commandId = closure.rejectedEntries.first().commandId.orEmpty(),
                        status = com.muyuchat.mca.agent.live.SteeringReceiptStatus.INEFFECTIVE,
                        detail = "unapplied_on_close:$count"
                    )
                }
            },
            runObserver = { run ->
                val prevState = lastObservedRunStates.put(run.runId, run.state)
                AgentKernelHostWiring.replayTransitionIfChanged(prevState, run.state)
                if (run.state.isTerminal) {
                    lastObservedRunStates.remove(run.runId)
                    agentScreenPortRef?.closeSession(run.runId)
                }
                if (run.state == com.muyuchat.core.agent.contract.AgentRunState.RUNNING) {
                    activeRunningBinding = run.runId to run.modelBinding
                } else if (activeRunningBinding?.first == run.runId) {
                    activeRunningBinding = null
                }
                val outcome = agentRunProcessGuard.update(run)
                // After the guard, not before: when a run stops being self-propelling the guard
                // releases the foreground service, and that release removes the notification this
                // writes into. Writing first would be erased on the same state change.
                agentRunStatusNotifier.update(run)
                // 「需要你」卡片与状态卡分开维护：状态卡描述"在跑什么"，本卡片只在等人时存在。
                val liveChatId = chatBindingStore.chatFor(run.taskId)
                if (!liveChatId.isNullOrBlank()) {
                    if (run.state.isTerminal) {
                        com.muyuchat.mca.LiveAgentRunSessionCache.forget(liveChatId, run.runId)
                    } else {
                        val awaiting = run.state == com.muyuchat.core.agent.contract.AgentRunState.WAITING_APPROVAL ||
                            run.state == com.muyuchat.core.agent.contract.AgentRunState.WAITING_USER
                        val priority = com.muyuchat.mca.agent.projection.AgentLiveRunFallback.NonTerminalRun
                            .priorityFor(run.state.name, awaiting)
                        com.muyuchat.mca.LiveAgentRunSessionCache.record(
                            chatSessionId = liveChatId,
                            runId = run.runId,
                            priorityBucket = priority,
                            isQueued = run.state == com.muyuchat.core.agent.contract.AgentRunState.QUEUED
                        )
                    }
                }
                agentAttentionNotifier.update(run, liveChatId)
                updateAgentOverlay(run)
                val surfaceLabel = AgentLiveSurfaceWiring.surfaceLabelFor(
                    data.taskPolicyStore.get(run.taskId)?.surfacePreference
                )
                AgentLiveSurfaceWiring.syncRunCancelRegistration(
                    run = run,
                    liveChatId = liveChatId,
                    surfaceLabel = surfaceLabel,
                    hasActiveProcessGuardRun = agentRunProcessGuard.activeStopAction() != null,
                    scope = agentOwnerScope,
                    runtimeProvider = { agentRuntimeRef },
                    stopById = ::requestOverlayStopById
                )
                outcome.foregroundUnavailable?.let {
                    // Never abort the run; pause with the typed platform reason so the user can
                    // retry once foreground admission is available again.
                    agentOwnerScope.launch {
                        agentRuntimeRef?.pauseForForegroundUnavailable(run.runId)
                    }
                }
            },
            // N18/N19: a run policy that pins a workflow version executes its graph under the same
            // owner. Definitions and checkpoints are the exact files the workflow admin surface uses.
            workflowDefinitions = workflowDefinitionStore,
            workflowCheckpointRoot = File(workflowRoot, "checkpoints"),
            // S4: a park that remains waiting after cold-start recovery gets a platform wake hint.
            parkWakeScheduler = com.muyuchat.mca.WorkManagerAgentParkWakeScheduler(application),
            // Explicit user preferences: extracted from a task goal on the same store this port reads.
            preferencePort = agentPreferencePort,
            preferenceMemory = agentPreferenceMemory,
            // A finished run's summary lands back in the conversation it was started from. The
            // binding store is written when the task is created; an unbound run (scheduled, intent,
            // workflow) resolves to null and writes nothing at all.
            taskChatBindingStore = chatBindingStore,
            agentTurnSummarySink = com.muyuchat.mca.agent.projection.RoomAgentTurnSummarySink(
                journal = data.journal,
                dao = chatSessionDao,
                lastPositionOf = { sessionId ->
                    chatSessionDao.messages(sessionId).lastOrNull()?.position ?: -1
                },
                // 写库后广播事实；订阅方（聊天页）据此重读当前会话。
                // `tryEmit` 不挂起：sink 在读事务之后，不能被一次可选的通知拖住。
                onMessageInserted = { sessionId -> agentMessageInserted.tryEmit(sessionId) }
            )
        ).also { runtime ->
            agentRuntimeRef = runtime
            agentOwnerScope.launch {
                val live = com.muyuchat.mca.agent.live.AgentLiveController
                live.state.map { it.activeRunId to it.overlayVisible }.distinctUntilChanged()
                    .collect { (id, visible) ->
                        if (id == null) return@collect
                        val run = runtime.queries.observeRun(id).first().run
                        if (live.state.value.activeRunId == id && live.state.value.overlayVisible == visible) {
                            updateAgentOverlay(run)
                        }
                    }
            }
            McaGenerationForegroundService.agentStopActionHandler = { intent ->
                agentRunStopActionRouter.route(AgentRunNotificationProtocol.decodeStopIntent(intent))
            }
        }
    }

    /** Executable-package lifecycle for the settings surface (N09/N10). */
    fun toolPackageLifecycle(): ToolPackageLifecycleService = toolPackageLifecycle

    /**
     * Production seam for graph workflows (N20/N22).
     *
     * The facade is the only caller entry: it de-duplicates manual/schedule receipts and delegates
     * to [WorkflowExecutionService], which runs pinned definitions through the existing catalog
     * (tool nodes) or the existing run owner (AGENT_TASK nodes). No second executor is created here.
     */
    /** One recipe source shared by the legacy admin surface and the graph facade view. */
    private val workflowRecipeStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        FileAgentWorkflowRecipeStore(File(application.filesDir, "agent/workflows"))
    }

    private val workflowRoot: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        File(application.filesDir, "agent/workflow")
    }

    private val workflowRunHistoryStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        FileWorkflowRunHistoryStore(workflowRoot)
    }

    fun workflowTriggerFacade(): WorkflowTriggerFacade = synchronized(this) {
        agentWorkflowFacadeRef?.let { return it }
        val root = workflowRoot
        val runtime = runtime()
        // The graph runs as one real Agent run: task/run creation, tool approvals, ledger, cancel
        // and recovery all belong to the one owner. The launcher never executes a node itself.
        val launcher = AgentOwnedWorkflowLauncher(
            gateway = AgentWorkspaceCommandTaskGateway(runtime),
            queries = runtime.queries,
            definitions = workflowDefinitionStore,
            checkpointRoot = File(root, "checkpoints")
        )
        val entry = WorkflowEntryService(
            executor = launcher::run,
            history = workflowRunHistoryStore
        )
        WorkflowTriggerFacade(
            entry = entry,
            receipts = FileWorkflowEntryReceiptStore(File(root, "receipts"))
        ).also { agentWorkflowFacadeRef = it }
    }

    /**
     * Durable schedule administration and the worker-facing runner.
     *
     * The schedule row is the only persistent trigger source; WorkManager only wakes a process.
     * A saved row therefore keeps its frozen model plan and last delivered slot across restarts.
     */
    fun workflowScheduleService(): WorkflowScheduleService = synchronized(this) {
        agentWorkflowScheduleRef?.let { return it }
        WorkflowScheduleService(
            store = FileWorkflowScheduleStore(workflowRoot),
            definitions = workflowDefinitionStore,
            facade = workflowTriggerFacade(),
            wakes = WorkManagerWorkflowWakeScheduler(application)
        ).also { agentWorkflowScheduleRef = it }
    }

    /**
     * Page-facing schedule management over the process-wide store writer.
     *
     * The adapter maps one recipe to its frozen `recipe-<id>` version and delegates every write to
     * [workflowScheduleService]; the page never owns a row, a wake or a second executor.
     */
    fun workflowScheduleAdminService(): AgentWorkflowScheduleService = synchronized(this) {
        agentWorkflowScheduleAdminRef?.let { return it }
        AgentWorkflowScheduleService(
            recipes = workflowRecipeStore,
            schedules = workflowScheduleService(),
            activeBinding = { activeLocalModelBinding() }
        ).also { agentWorkflowScheduleAdminRef = it }
    }

    /**
     * Foreground cold start: reconcile the one owner, then re-install durable schedule wakes.
     *
     * A force-stop clears WorkManager while the schedule rows remain; without this pass an
     * enabled row would stay asleep until the user re-saved it. The re-arm only installs wakes
     * for persisted rows and never delivers a slot itself.
     *
     * The two duties are independent: a record that cannot be settled must not leave every
     * persisted schedule without its wake. Both outcomes are logged because this runs inside a
     * swallowed launch at the call site, and a silent skip is indistinguishable from a healthy
     * start (seen on device as a cold start that installed no one-time wake at all).
     */
    suspend fun reconcileProcessStartup() {
        try {
            runtime().reconcileStartup()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Log.w(STARTUP_TAG, "agent startup reconciliation failed; schedules still re-arm", failure)
        }
        val rearmed = try {
            workflowScheduleService().rearm()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Log.w(STARTUP_TAG, "workflow schedule re-arm failed", failure)
            false
        }
        if (!rearmed) {
            Log.w(STARTUP_TAG, "schedules are durable but their wakes are not armed")
        }
    }

    /**
     * Keeps the floating capsule in step with the run.
     *
     * This is the only surface that stays visible while the agent drives *another* app, which is
     * most of a real task: the chat card and even the notification shade sit behind whatever the
     * agent opened. The capsule mirrors the same status and reason the card shows, so a user
     * watching the phone sees the run working over QQ instead of an app that looks hijacked.
     *
     * Hidden the moment the run stops being self-propelling: a stopped run already explains
     * itself in the transcript and the notification, and a floating bar left behind is litter.
     */
    @Synchronized
    private fun updateAgentOverlay(run: com.muyuchat.core.agent.contract.AgentRun) {
        val controller = runCatching {
            com.muyuchat.core.dsh.a11y.android.DshA11yController.instance
        }.getOrNull() ?: return
        // Keep accessibility controls until the new control bar is actually attached.
        val live = com.muyuchat.mca.agent.live.AgentLiveController.state.value
        val liveOverlayTakesOver = live.overlayVisible && live.activeRunId != null &&
            (live.activeRunId == run.runId || live.activeRunId == agentRunProcessGuard.activeStopAction()?.runId)
        if (liveOverlayTakesOver) {
            if (overlayRunId != null) {
                overlayRunId = null
                controller.hideAgentOverlay()
            }
            return
        }
        // No accessibility binding means no overlay window; the in-app card still covers it.
        if (!controller.isRunning) return
        // Only a run that is actually executing gets a capsule.
        //
        // `QUEUED` used to count as self-propelling too, which produced a capsule that flashed for
        // ~200 ms and vanished: a run created at 05:18 sat in QUEUED with zero events, so it showed
        // and was hidden again on the next observer tick. Queue time is not progress, and a capsule
        // that appears before any work happens teaches the user to distrust it.
        // A capsule means "the phone is being driven right now", which needs two facts: the run is
        // executing, and it has actually recorded work.
        //
        // `lastSequence == 0` is a zombie: on device a run created at 05:48 was still `RUNNING` with
        // zero events an hour later, and it flashed a capsule that vanished in 230 ms. A run with no
        // events has done nothing yet, so there is nothing to watch and nothing to take down — it
        // must not create the capsule at all.
        val selfPropelling =
            run.state == com.muyuchat.core.agent.contract.AgentRunState.RUNNING &&
                run.lastSequence > 0L
        // Only the run that owns the capsule may take it down.
        //
        // `runObserver` fires for *every* committed run, so a superseded or earlier run reaching a
        // terminal state hid the capsule while the current run was still working — confirmed by a
        // stack trace showing this exact branch during a live RUNNING run.
        //
        // The guard asks the process guard which run actually holds the active slot, rather than
        // comparing remembered ids: a settling foreign run must never take down a capsule that a
        // different run owns, and `null` (nothing active) means there is nothing to take down either.
        if (!selfPropelling) {
            val activeRunId = agentRunProcessGuard.activeStopAction()?.runId
            // One run finishing must not leave the capsule down while another still holds the
            // active slot. `runObserver` only fires on commits, so nothing would bring it back:
            // verified on device as `settling run=X state=SUCCEEDED overlayRunId=X` followed by
            // `overlay hidden`, while the newest run was still RUNNING at seq=16.
            if (activeRunId != null && activeRunId != run.runId) {
                overlayRunId = activeRunId
                controller.showAgentOverlay(
                    headline = AGENT_OVERLAY_HEADLINE,
                    detail = AGENT_OVERLAY_RUNNING,
                    stop = { agentOwnerScope.launch { requestOverlayStopById(activeRunId) } }
                )
                return
            }
            if (activeRunId == null && overlayRunId == run.runId) {
                overlayRunId = null
                controller.hideAgentOverlay()
            }
            return
        }
        overlayRunId = run.runId
        controller.showAgentOverlay(
            headline = AGENT_OVERLAY_HEADLINE,
            detail = com.muyuchat.mca.agent.projection.AgentStopReasonText
                .of(run.reason.name)
                .ifBlank { AGENT_OVERLAY_RUNNING },
            stop = { agentOwnerScope.launch { requestOverlayStop(run) } }
        )
    }

    /** The run the capsule currently belongs to; null when nothing is showing. */
    private var overlayRunId: String? = null

    /**
     * Stops [runId] from the capsule when only its id is known.
     *
     * The revision is read at click time, not captured when the capsule was drawn: a run's revision
     * advances on every committed step, so a captured one would be stale within seconds and the
     * owner would reject the cancel. For the viewer this is the difference between a stop button
     * that works and one that silently does nothing.
     */
    private suspend fun requestOverlayStopById(runId: String) {
        val runtime = agentRuntimeRef ?: return
        val revision = runCatching { runtime.queries.observeRun(runId).first().run.revision }
            .getOrNull() ?: return
        runCatching {
            runtime.requestCancel(
                com.muyuchat.core.agent.contract.CancelAgentRun(
                    commandId = "overlay-stop-$runId-$revision",
                    runId = runId,
                    expectedRunRevision = revision
                )
            )
        }
    }

    /**
     * The capsule's stop button.
     *
     * Goes through the same cancel command the notification action uses, so stopping from over
     * another app behaves exactly like stopping from the shade.
     */
    private suspend fun requestOverlayStop(run: com.muyuchat.core.agent.contract.AgentRun) {
        // Read the revision at click time, never the one captured when the capsule was drawn.
        //
        // The run's revision advances on every committed step, and a user takes seconds to reach
        // for the button. Reusing the observed revision therefore makes the owner reject the cancel
        // as stale, which on device looks exactly like "the stop button does nothing".
        requestOverlayStopById(run.runId)
    }
    /** Explicit user-confirmed switch of one run/task from virtual screen to main screen. */
    suspend fun switchRunToMainScreen(runId: String): Boolean =
        AgentLiveSurfaceWiring.switchRunToMainScreen(
            runId = runId,
            runtime = agentRuntimeRef,
            closeScreenSession = { id -> agentScreenPortRef?.closeSession(id) }
        )

    /** Retries the virtual screen action/notice without silently falling back to the main screen. */
    suspend fun retryVirtualScreen(runId: String) =
        AgentLiveSurfaceWiring.retryVirtualScreen(runId = runId, runtime = agentRuntimeRef)

    /** Explicitly ends a run from the surface-mismatch confirmation prompt. */
    suspend fun endRunFromMismatch(runId: String) =
        AgentLiveSurfaceWiring.endRunFromMismatch(runId = runId, stopById = ::requestOverlayStopById)

    /** Attempts owner-backed recovery/continue for a paused or failed recoverable run. */
    suspend fun recoverRun(runId: String): Boolean =
        AgentLiveSurfaceWiring.recoverRun(runId = runId, runtime = agentRuntimeRef)

    /** Attempts owner-backed recovery of an ineffective steering instruction; reports honest status. */
    suspend fun recoverUnappliedInterjection(runId: String, commandId: String): Boolean {
        val ok = agentRuntimeRef?.recoverUnappliedInterjection(runId, commandId) == true
        com.muyuchat.mca.agent.live.AgentLiveController.notifyAgentAction(
            runId,
            if (ok) "未应用指令已重新排队" else "任务已结束或不可恢复，请复制原文重新发送"
        )
        return ok
    }

    /** Edits one queued interjection through the runtime owner; returns null on success or error text. */
    suspend fun editQueuedInterjection(
        runId: String,
        expectedRunRevision: Long,
        interjectionId: String,
        text: String
    ): String? {
        val runtime = agentRuntimeRef ?: return "运行时未就绪"
        return when (val res = runtime.editQueuedInterjection(runId, expectedRunRevision, interjectionId, text)) {
            is com.muyuchat.core.agent.contract.AgentCommandResult.Accepted -> {
                com.muyuchat.mca.agent.live.AgentLiveController.notifyAgentAction(runId, "已更新待送达补充指令")
                null
            }
            is com.muyuchat.core.agent.contract.AgentCommandResult.Rejected -> {
                com.muyuchat.mca.agent.live.AgentLiveController.notifyAgentAction(runId, res.error.safeMessage)
                res.error.safeMessage
            }
        }
    }

    /** Withdraws one queued interjection through the runtime owner; returns null on success or error text. */
    suspend fun retractQueuedInterjection(
        runId: String,
        expectedRunRevision: Long,
        interjectionId: String
    ): String? {
        val runtime = agentRuntimeRef ?: return "运行时未就绪"
        return when (val res = runtime.retractQueuedInterjection(runId, expectedRunRevision, interjectionId)) {
            is com.muyuchat.core.agent.contract.AgentCommandResult.Accepted -> {
                com.muyuchat.mca.agent.live.AgentLiveController.reportSteeringOutcome(
                    runId = runId,
                    commandId = interjectionId,
                    status = com.muyuchat.mca.agent.live.SteeringReceiptStatus.WITHDRAWN,
                    detail = "user_retracted"
                )
                null
            }
            is com.muyuchat.core.agent.contract.AgentCommandResult.Rejected -> {
                com.muyuchat.mca.agent.live.AgentLiveController.notifyAgentAction(runId, res.error.safeMessage)
                res.error.safeMessage
            }
        }
    }

    /** Rejects new Agent work, settles in-flight records and cancels the owner scope. */
    fun close() {
        synchronized(this) {
            agentPackageServiceRef = null
            agentSkillAdminRef = null
            agentMcpAdminRef = null
            agentWorkflowAdminRef = null
            agentWorkflowFacadeRef = null
            agentWorkflowScheduleRef = null
            agentWorkflowScheduleAdminRef = null
            McaGenerationForegroundService.agentStopActionHandler = null
            agentRuntimeRef?.close()
            agentRuntimeRef = null
            agentCloudHttpClientRef?.let { client ->
                agentCloudHttpClientRef = null
                // The runtime close above already cancelled Agent work; release only the transport
                // resources this assembly created itself. No Agent cloud Call survives this point.
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            }
            agentToolHttpClientRef?.let { client ->
                agentToolHttpClientRef = null
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
            }
        }
        agentRunProcessGuard.releaseNow()
        agentOwnerJob.cancel()
    }

    private var agentPackageServiceRef: AgentPackageService? = null
    private var agentSkillAdminRef: AgentSkillAdminService? = null
    private var agentMcpAdminRef: AgentMcpAdminService? = null
    private var agentWorkflowAdminRef: AgentWorkflowAdminService? = null

    /** Graph workflow entry facade (N20/N22): manual/schedule receipts over the fixed-version service. */
    private var agentWorkflowFacadeRef: WorkflowTriggerFacade? = null

    /** The single schedule-store writer and WorkManager wake installer for this process root. */
    private var agentWorkflowScheduleRef: WorkflowScheduleService? = null

    /** Page-facing schedule adapter over [agentWorkflowScheduleRef]; never a second writer. */
    private var agentWorkflowScheduleAdminRef: AgentWorkflowScheduleService? = null

    /** K14 host adapter over the same runtime/data assembly; one instance per startup session. */
    fun packageService(): AgentPackageService = synchronized(this) {
        agentPackageServiceRef?.let { return it }
        AgentPackageService(application, runtime()).also { agentPackageServiceRef = it }
    }

    /** K12 Skills management adapter over the same manager/store used for the per-run catalog. */
    fun skillAdminService(): AgentSkillAdminService = synchronized(this) {
        agentSkillAdminRef?.let { return it }
        AgentSkillAdminService(application, agentSkillManager).also { agentSkillAdminRef = it }
    }

    /**
     * 从一次**已完成**的运行提炼候选技能并装进技能库。
     *
     * 这是把两件本来互不相干的东西接起来：`AgentSkillDistiller`（从工具序列产出合法 SKILL.md）
     * 与 `AgentSkillManager.installTree`（既有的技能安装通道）。
     *
     * ## 为什么放在这里
     *
     * 提炼需要**读该 run 的事件**（`agentDataAssembly.journal`），安装需要 **skillManager** ——
     * 两者都是本类的私有成员。放到别处就得把这两个内部件暴露出去，得不偿失。
     *
     * ## 为什么走 installTree 而不是直接写 manifest
     *
     * 这样路径安全、包体积上限、节点类型、快照与 revocation 全部沿用既有校验；
     * 用 [FileSkillTreeDocument] 只是换了个"树从哪来"的来源，不是绕过 importer。
     *
     * ## 启用失败不算安装失败
     *
     * `setEnabled` 受启用槽位上限（[com.muyuchat.mca.agent.extensions.skills.AgentSkillLimits.MAX_ENABLED_SKILLS]）
     * 约束。达到上限时技能**已安装但未启用**，如实通过 [AgentSkillDistillOutcome.Installed.enabled] 回报，
     * 不把"装好了但没开"伪装成失败。
     */
    suspend fun distillSkillFromRun(runId: String): AgentSkillDistillOutcome =
        withContext(Dispatchers.IO) {
            // 目标取自运行记录里的 AgentTask.goal —— 那才是用户真正要求的事。
            // 调用方（气泡）手里只有 assistant 的总结正文，用它当目标会写出一份
            // "技能名 = 一段总结" 的畸形技能（真机已复现）。
            val goal = runCatching {
                agentDataAssembly.journal.readRun(runId)?.task?.goal
            }.getOrNull().orEmpty().trim()
            if (goal.isEmpty()) {
                return@withContext AgentSkillDistillOutcome.Failed("找不到这次运行的目标")
            }
            // 1) 按 sequence 顺序读出该 run 真正被执行过的工具键。
            val toolKeys = mutableListOf<String>()
            var after = 0L
            var pages = 0
            while (pages < DISTILL_EVENT_PAGE_LIMIT) {
                val page = runCatching {
                    agentDataAssembly.journal.readEvents(runId, after, DISTILL_EVENT_PAGE_SIZE)
                }.getOrNull() ?: break
                if (page.events.isEmpty()) break
                for (event in page.events) {
                    if (event.type == com.muyuchat.core.agent.contract.AgentEventTypes.TOOL_RESULT) {
                        val tool = runCatching {
                            org.json.JSONObject(event.summary.orEmpty()).optString("tool")
                        }.getOrNull()
                        if (!tool.isNullOrBlank()) toolKeys += tool
                    }
                    after = event.sequence
                }
                if (page.nextSequence == null) break
                pages += 1
            }

            // 2) 提炼（没有工具调用时返回 null，即"这条运行不足以成为技能"）。
            val draft = com.muyuchat.mca.agent.extensions.skills.AgentSkillDistiller.distill(
                com.muyuchat.mca.agent.extensions.skills.AgentSkillTrace(
                    goal = goal,
                    toolKeys = toolKeys,
                    runId = runId
                )
            ) ?: return@withContext AgentSkillDistillOutcome.NotApplicable

            // 3) 落成一个最小技能树，4) 走既有安装通道，5) 尽力启用。
            val dir = File(
                application.cacheDir,
                "skill-distill-" + draft.id + "-" + System.currentTimeMillis()
            )
            try {
                if (!dir.mkdirs()) {
                    return@withContext AgentSkillDistillOutcome.Failed("无法创建临时目录")
                }
                File(dir, "SKILL.md").writeText(draft.skillMarkdown, Charsets.UTF_8)
                val manifest = agentSkillManager.installTree(
                    sourceUri = "mca-distill://run/" + runId.take(80),
                    root = com.muyuchat.mca.agent.extensions.skills.FileSkillTreeDocument(dir),
                    enable = false
                )
                // **刻意不自动启用**。
                //
                // `AgentToolCatalogAssembler` 会把「所有已启用技能的 allowed-tools」与内置目录
                // 取**交集**（`available.filter { it.descriptor.toolKey in effective }`）。
                // 蒸馏出来的技能只声明那一次运行用过的两三个工具，一旦启用，整个 Agent
                // 的工具目录就会被收窄成那几个 —— 真机实测：启用后目录从 14 个掉到 2 个，
                // `device.screen`、`workspace.write_text` 全部消失，模型回答"我没有这些工具"。
                //
                // 收窄本身是有意的安全语义（用技能把 Agent 限死在某个能力面上），所以不改装配器，
                // 只改这里：沉淀 = 存进技能库待用，启不启用由用户在技能页决定。
                AgentSkillDistillOutcome.Installed(
                    skillId = manifest.id,
                    name = manifest.name,
                    enabled = false
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (rejected: Throwable) {
                // 只回类型与有界消息，不回异常堆栈：这一层不面向开发者。
                AgentSkillDistillOutcome.Failed(
                    rejected.javaClass.simpleName + " " + (rejected.message ?: "").take(120)
                )
            } finally {
                runCatching { dir.deleteRecursively() }
            }
        }

    /** MCP registry management adapter (config only; connections still require run-scoped egress). */
    fun mcpAdminService(): AgentMcpAdminService = synchronized(this) {
        agentMcpAdminRef?.let { return it }
        AgentMcpAdminService(application, mcpServerStore).also { agentMcpAdminRef = it }
    }

    /**
     * Manual task-recipe store + launcher over the one Agent owner.
     *
     * The recipe store is a private file (`files/agent/workflows`), so no Room migration is
     * involved. The gateway delegates only to the existing [AgentRuntimeAssembly] create/start
     * commands; it is not a second loop, executor or scheduler.
     */
    fun workflowAdminService(): AgentWorkflowAdminService = synchronized(this) {
        agentWorkflowAdminRef?.let { return it }
        val runtime = runtime()
        val store = workflowRecipeStore
        val gateway = AgentWorkspaceCommandTaskGateway(runtime)
        val launcher = AgentWorkflowLauncher(store, gateway)
        AgentWorkflowAdminService(
            store = store,
            launcher = launcher,
            graphFacade = workflowTriggerFacade(),
            historyStore = workflowRunHistoryStore,
            definitions = workflowDefinitionStore,
            activeBinding = { activeLocalModelBinding() }
        ).also { agentWorkflowAdminRef = it }
    }
    /** Binding of the model the user already loaded, or null. Never guesses a protocol. */
    private fun activeLocalModelBinding(): com.muyuchat.core.agent.contract.AgentModelBinding? {
        val profile = runCatching { engine.activeExecutionProfile() }.getOrNull()
            ?: return null
        return com.muyuchat.core.agent.contract.AgentModelBinding(
            providerId = "agent.local",
            modelId = profile.modelId,
            runtime = profile.runtimeIdentity.runtime.name,
            assetFingerprint = profile.runtimeIdentity.identityHash,
            protocolMode = com.muyuchat.core.agent.contract.AgentProtocolMode.PROMPTED_V1,
            modelDisplayName = profile.modelId
        )
    }


    private companion object {
        /** 提炼时单页读取的事件条数（与 DAO 的有界分页一致）。 */
        const val DISTILL_EVENT_PAGE_SIZE = 200

        /** 提炼时最多读多少页事件；防止极端长跑拖住一次点击。 */
        const val DISTILL_EVENT_PAGE_LIMIT = 20

        /** Deliberately generic: the capsule floats over other apps and cannot leak the goal. */
        const val AGENT_OVERLAY_HEADLINE = "MCA Agent"
        const val AGENT_OVERLAY_RUNNING = "正在执行"
    }

}
