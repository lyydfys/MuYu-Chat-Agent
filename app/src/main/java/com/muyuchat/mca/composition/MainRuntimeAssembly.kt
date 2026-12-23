package com.muyuchat.mca.composition

import android.app.Application
import com.muyuchat.core.advisor.AgentDecisionLogger
import com.muyuchat.core.advisor.AgentRecommendation
import com.muyuchat.core.benchmark.BenchmarkRunner
import com.muyuchat.core.engine.LocalChatRuntime
import com.muyuchat.core.engine.McaInferenceService
import com.muyuchat.core.engine.RuntimeStats
import com.muyuchat.core.tuning.UserPreference
import com.muyuchat.mca.AppLifecycleCoordinator
import com.muyuchat.mca.AssistantImageToolContinuationCoordinator
import com.muyuchat.mca.CacheManagementCoordinator
import com.muyuchat.mca.ChatContextComposer
import com.muyuchat.mca.ChatImageCommitJournal
import com.muyuchat.mca.ChatImageRequestPort
import com.muyuchat.mca.ChatImageRetryPort
import com.muyuchat.mca.ChatRunOwnership
import com.muyuchat.mca.ConversationMutationRollbackState
import com.muyuchat.mca.DiagnosticsOperations
import com.muyuchat.mca.ImageGenerationOwner
import com.muyuchat.mca.ImageLibraryCommitPort
import com.muyuchat.mca.ImageLibraryStartupReconciliation
import com.muyuchat.mca.ImagePromptTranslationPort
import com.muyuchat.mca.LocalApiPayloadPort
import com.muyuchat.mca.LocalApiServerCoordinator
import com.muyuchat.mca.LocalImageGenerationOptions
import com.muyuchat.mca.MainUiState
import com.muyuchat.mca.OfflinePromptTranslationAndChatImageCoordinator
import com.muyuchat.mca.OfflinePromptTranslationService
import com.muyuchat.mca.ReplyGenerationMetrics
import com.muyuchat.mca.TuningOwner
import com.muyuchat.mca.UiGenerationCancellation
import com.muyuchat.mca.UiStateStore
import com.muyuchat.mca.VisionAttachmentPort
import com.muyuchat.mca.markLocalConversationContextInvalidInto
import com.muyuchat.mca.VerifiedOfflinePromptTranslationBundle
import com.muyuchat.mca.dsh.DshInstalledContextWindow
import com.muyuchat.mca.dsh.DshInstalledModelsCache
import com.muyuchat.mca.dsh.DshLocalModel
import com.muyuchat.mca.dsh.createMcaDshGatewayBackend
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Composition-level owner of the concrete inference service.
 *
 * MainViewModel delegates production service creation to this assembly and may supply an explicitly
 * typed existing service. The production factory is evaluated only when that service is absent.
 * The assembly constructs the engine-dependent coordinators, ports and facade adapters.
 */
internal class MainRuntimeAssembly(
    private val application: Application,
    private val container: McaAppContainer,
    private val scope: CoroutineScope,
    installationScopeId: String,
    injectedEngine: McaInferenceService? = null
) {
    internal val engine: McaInferenceService =
        injectedEngine ?: container.createInferenceService(
            runners = container.isolatedLocalChatRunners.runners,
            installationScopeId = installationScopeId
        )

    /**
     * Native video workflow: one process-level owner behind the contract port (V1-02a). The
     * workspace UI, future API routes and the V1-02b worker all share this single instance;
     * execution stays honestly unavailable until the worker adapter is injected here.
     */
    internal val videoHost: VideoHostAssembly = VideoHostAssembly(
        application = application,
        scope = scope,
        promptExpander = com.muyuchat.mca.video.prompt.VideoPromptExpanderAdapter(
            engine = engine,
            chatExecutionFacade = { container.chatExecutionFacadeFor(engine) },
            cloudApiStore = container.cloudApiStore,
            cloudChatProvider = container.cloudChatProvider,
        ),
    )

    /**
     * Installed-but-not-loaded local models exposed through the DSH model catalog.
     *
     * `ModelStoreRepository.listModels()` walks the whole models directory (unregistered-file
     * recovery + GGUF metadata backfill), and one DSH start asks the catalog several times (the
     * assembly snapshot, the attach/revision check and the seeder's `/v1/models`). This
     * single-flight TTL cache collapses that start burst into one scan; the loaded local model and
     * cloud models stay live in [com.muyuchat.mca.dsh.McaDshGatewayBackend]. See
     * [DshInstalledModelsCache] for capacity, invalidation and lifecycle.
     */
    private val installedDshModels: DshInstalledModelsCache = DshInstalledModelsCache(
        load = {
            container.modelStore.listModels().map { model ->
                val window = DshInstalledContextWindow.of(model)
                DshLocalModel(
                    modelId = model.id,
                    displayName = model.displayName.ifBlank { model.fileName },
                    contextWindow = window,
                    maxOutputTokens = window?.let { (it / 4).coerceIn(256, 4096) } ?: 4096,
                    runtimeValuesJson = "{}"
                )
            }
        }
    )

    /**
     * Independent official-DSH mode: one app-process host assembly for the official runtime,
     * gateway, capability bridge, maintenance, console and account lane (D00-D27).
     */
    internal val dshHost: DshHostAssembly = DshHostAssembly(
        application = application,
        scope = scope,
        gatewayBackend = {
            createMcaDshGatewayBackend(
                engine = engine,
                facade = container.chatExecutionFacadeFor(engine),
                cloudStore = container.cloudApiStore,
                cloudProvider = container.cloudChatProvider,
                // Every downloaded local model becomes selectable in DSH, not only the one loaded
                // when the host started. The cache bounds the start-time scan burst; failures still
                // reach McaDshGatewayBackend's own runCatching fallback (empty installed list).
                installedLocalModels = installedDshModels::get
            )
        }
    )

    val benchmarkRunner: BenchmarkRunner by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BenchmarkRunner(engine, container.deviceProfileReader)
    }

    fun isRuntimeAvailable(runtime: LocalChatRuntime): Boolean = engine.isRuntimeAvailable(runtime)

    fun nativeStatsJson(): String = engine.nativeStatsJson()

    fun activeExecutionProfile(): com.muyuchat.core.engine.ModelExecutionProfile? = engine.activeExecutionProfile()

    fun createDiagnosticsOperations(
        store: UiStateStore,
        agentLogger: AgentDecisionLogger,
        currentDeviceProfile: () -> com.muyuchat.core.deviceprofile.DeviceProfile
    ): DiagnosticsOperations = DiagnosticsOperations(
        engine = engine,
        currentState = { store.current },
        updateUiState = { transform -> store.diagnosticsWriter().update(transform) },
        recentAgentLogs = { agentLogger.recent() },
        recentBenchmarkHistory = { container.benchmarkHistoryLogger.recent() },
        currentDeviceProfile = currentDeviceProfile,
        application = application
    )

    fun createCacheManagementCoordinator(
        store: UiStateStore,
        chatRuns: ChatRunOwnership,
        refreshPersistentPrefixCacheSummary: () -> Unit,
        markLocalConversationContextInvalid: () -> Unit
    ): CacheManagementCoordinator = CacheManagementCoordinator(
        application = application,
        store = store.cacheSettingsWriter(),
        scope = scope,
        engine = engine,
        chatRuns = chatRuns,
        refreshPersistentPrefixCacheSummary = refreshPersistentPrefixCacheSummary,
        markLocalConversationContextInvalid = markLocalConversationContextInvalid
    )

    fun createVisionAttachmentPort(store: UiStateStore): VisionAttachmentPort =
        container.createVisionAttachmentPort(store, engine)

    fun createTuningOwner(store: UiStateStore): TuningOwner =
        container.createTuningOwner(store = store, scope = scope, engine = engine)

    private var imageGenerationOwnerRef: ImageGenerationOwner? = null

    val imageGenerationOwner: ImageGenerationOwner
        get() = checkNotNull(imageGenerationOwnerRef) { "Image generation owner is not initialized" }

    fun initializeImageGenerationOwner(
        store: UiStateStore,
        imageLibraryStartupReconciliationProvider: () -> ImageLibraryStartupReconciliation,
        imageLibraryCommitPortProvider: () -> ImageLibraryCommitPort,
        chatImageRequestPortProvider: () -> ChatImageRequestPort,
        imagePromptTranslationPortProvider: () -> ImagePromptTranslationPort,
        completeAssistantImageToolTurnForJob: (String) -> Unit
    ) {
        imageGenerationOwnerRef = container.createImageGenerationOwner(
        store = store,
        scope = scope,
        engine = engine,
        imageLibraryStartupReconciliationProvider = imageLibraryStartupReconciliationProvider,
        imageLibraryCommitPortProvider = imageLibraryCommitPortProvider,
        chatImageRequestPortProvider = chatImageRequestPortProvider,
        imagePromptTranslationPortProvider = imagePromptTranslationPortProvider,
        completeAssistantImageToolTurnForJob = completeAssistantImageToolTurnForJob
        )
    }

    fun createAppLifecycleCoordinator(
        store: UiStateStore,
        chatRuns: ChatRunOwnership,
        localApiServerCoordinator: LocalApiServerCoordinator,
        offlinePromptTranslationAndChatImageCoordinator: OfflinePromptTranslationAndChatImageCoordinator,
        assistantImageContinuationCoordinator: AssistantImageToolContinuationCoordinator,
        maybeCheckForAppUpdate: () -> Unit,
        foregroundRecoverySequence: AtomicLong,
        getForegroundRecoveryJob: () -> kotlinx.coroutines.Job?,
        setForegroundRecoveryJob: (kotlinx.coroutines.Job?) -> Unit
    ): AppLifecycleCoordinator = AppLifecycleCoordinator(
        application = application,
        uiStateStore = store.localApiSettingsWriter(),
        scope = scope,
        engine = engine,
        chatRuns = chatRuns,
        localApiServerCoordinator = localApiServerCoordinator,
        offlinePromptTranslationAndChatImageCoordinator = offlinePromptTranslationAndChatImageCoordinator,
        assistantImageContinuationCoordinator = assistantImageContinuationCoordinator,
        maybeCheckForAppUpdate = maybeCheckForAppUpdate,
        foregroundRecoverySequence = foregroundRecoverySequence,
        getForegroundRecoveryJob = getForegroundRecoveryJob,
        setForegroundRecoveryJob = setForegroundRecoveryJob
    )

    suspend fun stopGenerationAndReadStats(): RuntimeStats {
        engine.stopGeneration()
        return engine.stats.value
    }

    // --- Agent V1 composition ---------------------------------------------------------------

    /**
     * Native Kotlin Agent: one runtime owner with its data, model route, approval/tool chain and
     * management services. DSH and the Agent stay independent; neither creates the other.
     */
    internal val agentHost: AgentHostAssembly = AgentHostAssembly(
        application = application,
        parentScope = scope,
        engine = engine,
        chatExecutionFacade = { container.chatExecutionFacadeFor(engine) },
        runtimeProfileStore = container.runtimeProfileStore,
        cloudApiStore = container.cloudApiStore
    )

    private var closed = false

    /**
     * Settles the process-owned DSH and Agent hosts exactly once. DSH stops before the engine so an
     * in-flight apply cannot use a closed runtime; video runs share the process scope and are
     * cancelled by [McaProcessRuntimeRoot] after this returns.
     */
    @Synchronized
    fun close() {
        android.util.Log.i("McaGatewayRace", "MainRuntimeAssembly.close called", Throwable("caller"))
        if (closed) return
        closed = true
        ProcessCloseSequence(
            "dsh" to { dshHost.closeAndStopBlocking() },
            "agent" to { agentHost.close() }
        ).close().forEach { failure ->
            android.util.Log.e(
                "MainRuntimeAssembly",
                "close step '${failure.step}' failed",
                failure.error
            )
        }
    }

    suspend fun invalidateConversationContext(): Result<Unit> = runCatching {
        engine.invalidateConversationContext()
    }

    fun markLocalConversationContextInvalid(
        admission: com.muyuchat.mca.RuntimeAdmissionState,
        store: UiStateStore
    ) = markLocalConversationContextInvalidInto(admission, store, scope, engine)

    fun createChatImageWorkflowCoordinator(
        store: UiStateStore,
        imageAssetWriteMutex: kotlinx.coroutines.sync.Mutex,
        imageLibraryMutationMutex: kotlinx.coroutines.sync.Mutex,
        imageLibraryBackup: com.muyuchat.mca.ImageLibraryBackup,
        chatSessionStore: com.muyuchat.mca.ChatSessionStore,
        imageGenerationOwner: ImageGenerationOwner,
        imageLibraryStartupReconciliation: ImageLibraryStartupReconciliation,
        chatImageRetryPort: ChatImageRetryPort,
        showStatus: (String?) -> Unit,
        offlinePromptTranslationService: () -> OfflinePromptTranslationService,
        runtimeProfileStore: com.muyuchat.mca.ModelRuntimeProfileStore,
        selectCloudImageModel: (String) -> Unit,
    ): com.muyuchat.mca.ChatImageWorkflowCoordinator = container.createChatImageWorkflowCoordinator(
        scope = scope,
        store = store,
        imageAssetWriteMutex = imageAssetWriteMutex,
        imageLibraryMutationMutex = imageLibraryMutationMutex,
        imageLibraryBackup = imageLibraryBackup,
        chatSessionStore = chatSessionStore,
        imageGenerationOwner = imageGenerationOwner,
        imageLibraryStartupReconciliation = imageLibraryStartupReconciliation,
        chatImageRetryPort = chatImageRetryPort,
        showStatus = showStatus,
        offlinePromptTranslationService = offlinePromptTranslationService,
        runtimeProfileStore = runtimeProfileStore,
        engine = engine,
        selectCloudImageModel = selectCloudImageModel,
    )

    fun createPorts(
        store: UiStateStore,
        imageGenerationOwner: ImageGenerationOwner,
        chatImageCommitJournalProvider: () -> ChatImageCommitJournal,
        localApiPayloadPortProvider: () -> LocalApiPayloadPort,
        benchmarkRunner: BenchmarkRunner,
        buildRecommendationAction: (UserPreference) -> AgentRecommendation,
        generateLocalApiImageAction: suspend (String, String) -> String,
        generateLocalApiVideoAction: suspend (String, String) -> String,
        stopLocalApiVideoAction: suspend (String) -> Boolean,
        upscaleLocalApiImageAction: suspend (String, String) -> String,
        cancelActiveLocalApiImageGenerationAction: (String) -> Boolean,
        chatContextComposer: ChatContextComposer,
        showStatus: (String?) -> Unit,
        chatImageOptionsForCurrentSelection: (MainUiState) -> LocalImageGenerationOptions,
        offlinePromptTranslationServiceProvider: () -> OfflinePromptTranslationService,
        verifiedOfflineTranslationBundleRef: suspend () -> VerifiedOfflinePromptTranslationBundle?,
        chatImageNegativePromptSupported: (MainUiState) -> Boolean,
        rejectWhileConversationMutationInProgress: () -> Boolean,
        stopGenerationInProgress: AtomicBoolean,
        currentReplyMetricsRef: () -> ReplyGenerationMetrics?,
        cancelGenerationJobRef: () -> UiGenerationCancellation,
        flushPendingAssistantOutputRef: () -> Unit,
        persistConversationMutationRef: (List<com.muyuchat.mca.ChatSessionRecord>, ConversationMutationRollbackState) -> Unit
    ): MainViewModelPorts = run {
        wireAgentRecapRefresh(store)
        // 通知抑制需要一个"现在正在看哪个会话"的读口；store 是这个进程里唯一的事实来源。
        agentHost.bindActiveChatSession { store.current.activeChatSessionId }
        MainViewModelPortFactory.createPorts(
        container = container,
        uiStateStore = store,
        scope = scope,
        engine = engine,
        imageGenerationOwner = imageGenerationOwner,
        chatImageCommitJournalProvider = chatImageCommitJournalProvider,
        localApiPayloadPortProvider = localApiPayloadPortProvider,
        benchmarkRunner = benchmarkRunner,
        buildRecommendationAction = buildRecommendationAction,
        generateLocalApiImageAction = generateLocalApiImageAction,
        generateLocalApiVideoAction = generateLocalApiVideoAction,
        stopLocalApiVideoAction = stopLocalApiVideoAction,
        upscaleLocalApiImageAction = upscaleLocalApiImageAction,
        cancelActiveLocalApiImageGenerationAction = cancelActiveLocalApiImageGenerationAction,
        chatContextComposer = chatContextComposer,
        showStatus = showStatus,
        chatImageOptionsForCurrentSelection = chatImageOptionsForCurrentSelection,
        offlinePromptTranslationServiceProvider = offlinePromptTranslationServiceProvider,
        verifiedOfflineTranslationBundleRef = verifiedOfflineTranslationBundleRef,
        chatImageNegativePromptSupported = chatImageNegativePromptSupported,
        rejectWhileConversationMutationInProgress = rejectWhileConversationMutationInProgress,
        stopGenerationInProgress = stopGenerationInProgress,
        currentReplyMetricsRef = currentReplyMetricsRef,
        cancelGenerationJobRef = cancelGenerationJobRef,
        flushPendingAssistantOutputRef = flushPendingAssistantOutputRef,
        persistConversationMutationRef = persistConversationMutationRef
    )
    }

    /**
     * Agent 交接消息「写库即入列」。
     *
     * ## 修的是什么
     *
     * Agent run 结束时，`RoomAgentTurnSummarySink` 会把结论作为一条消息写进 `chat_messages`
     * 并 `tryEmit` 到 [AgentHostAssembly.agentMessagesInserted]。但**这条广播此前没有任何订阅方**
     * ——`AgentHostAssembly` 的注释自己写着"暂无订阅方"。结果真机上：run 结束的瞬间运行卡消失
     * （正确），而那条结论**要退出会话或重启应用才出现**，用户当场看不到结果。
     *
     * ## 为什么写回只碰 messages
     *
     * `chatStreamWriter()` 的域正好是 `messages` / `activeChatSessionId` / `chatSessions`，
     * 不需要新增状态域。写回前检查两件事：
     *
     * 1. **必须是当前会话**——别的会话多了消息不该动当前界面；
     * 2. **当前不能在流式输出**——否则会用库里已落盘的旧列表盖掉正在增长的回答。
     *    刚结束的那一轮确实可能还处于 `isGenerating`，所以这里做有限次重试而不是直接丢弃。
     *
     * 广播端用 `extraBufferCapacity=1` + `DROP_OLDEST`，连着两条通知合并成一次重读是预期行为。
     */
    private fun wireAgentRecapRefresh(store: UiStateStore) {
        if (agentRecapRefreshWired) return
        agentRecapRefreshWired = true
        scope.launch {
            agentHost.agentMessagesInserted.collect { sessionId ->
                // 流式输出期间不写回；用有限重试等它结束（最多约 5 秒）。
                var attempt = 0
                while (store.current.isGenerating && attempt < 10) {
                    kotlinx.coroutines.delay(500)
                    attempt += 1
                }
                val loaded = runCatching {
                    container.chatSessionStore.messagesOf(sessionId)
                }.getOrNull() ?: return@collect
                store.chatStreamWriter().update { snapshot, fields ->
                    if (snapshot.activeChatSessionId != sessionId || snapshot.isGenerating) {
                        fields
                    } else {
                        fields.copy(messages = loaded)
                    }
                }
            }
        }
    }

    private var agentRecapRefreshWired = false
}
