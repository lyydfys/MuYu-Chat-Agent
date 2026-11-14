@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.mca

import com.muyuchat.feature.dsh.workspace.web.DshShareInbox

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaTheme
import com.muyuchat.core.download.DownloadStatus
import com.muyuchat.core.telemetry.SocFamily
import com.muyuchat.mca.dsh.overlay.DshOverlayHost
import com.muyuchat.mca.dsh.overlay.DshOverlayIntents
import com.muyuchat.mca.onboarding.onboardingModelStep
import com.muyuchat.feature.agent.*
import com.muyuchat.feature.agent.workspace.AgentWorkspaceRoute
import com.muyuchat.feature.chat.*
import com.muyuchat.feature.dsh.workspace.DshWorkspaceRoute
import com.muyuchat.feature.dsh.workspace.ui.DshPipHost
import com.muyuchat.feature.dsh.workspace.ui.DshPipPort
import com.muyuchat.feature.video.workspace.VideoWorkspaceRoute
import com.muyuchat.feature.modelhub.*
import com.muyuchat.feature.settings.*
import com.muyuchat.mca.presentation.*
import com.muyuchat.mca.video.model.Wan22Ti2v5bProfiles
import com.muyuchat.mca.video.settings.VideoDraftFileStore
import com.muyuchat.mca.video.settings.VideoEnginePreferenceStore
import com.muyuchat.mca.presentation.startup.TtfdProbe
import com.muyuchat.core.designsystem.appearance.McaAppearanceThemeChoice
import com.muyuchat.mca.appearance.rememberAppearanceSettingsWiring
import com.muyuchat.mca.presentation.startup.TtfdProbeHost
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


/** Tab-overlay crossfade length. Inside the V9 motion window (180-220 ms), shared by every tab. */
private const val TAB_SWITCH_FADE_MILLIS = 200

/** Splash -> app handoff crossfade. Same window; the app takes over while the splash fades out. */
private const val STARTUP_HANDOFF_FADE_MILLIS = 220

class MainActivity : ComponentActivity() {
    private val startup: AppStartupViewModel by viewModels()
    private val viewModel: MainViewModel get() = requireNotNull(startup.state.value.model)
    /**
     * Every system file picker and consent dialog, in one owner.
     *
     * The thirteen launchers must be registered on this Activity's registry before it reaches
     * `STARTED`, so they cannot move into a composable; they live in [McaActivityIntents] instead,
     * which also owns the "what is the user picking for" state those callbacks consume. See EX-001.
     */
    private lateinit var intents: McaActivityIntents

    /**
     * Shrinks the DSH page into a system picture-in-picture window.
     *
     * Published through [DshPipHost] instead of a route parameter: the workspace module has no
     * Activity, and threading a new argument through the whole route tree would collide with slices
     * in flight. The console row only renders inside the DSH workspace, so the page that gets
     * shrunk is always the DSH one.
     */
    private val pictureInPicturePort = object : DshPipPort {
        override fun isAvailable(): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

        override fun enterShrunken(): String? {
            if (!isAvailable()) return getString(R.string.main_activity_pip_unsupported)
            if (isInPictureInPictureMode) return null
            return runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(3, 4))
                    .build()
                if (enterPictureInPictureMode(params)) null else getString(R.string.main_activity_pip_refused)
            }.getOrElse { error ->
                getString(R.string.main_activity_pip_launch_failed, error.javaClass.simpleName)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DshPipHost.port = pictureInPicturePort
        TtfdProbe.install(window.decorView)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    moveTaskToBack(true)
                }
            }
        )
        intents = McaActivityIntents(this, activityResultRegistry, startup)
        intents.restorePendingState(savedInstanceState)


        setContent {
            // One TTFD observation point; renders nothing and never changes the startup flow.
            TtfdProbeHost()
            val startupState by startup.state.collectAsStateWithLifecycle()
            // Model-download facts for the first-run page, reduced to plain values so the guide never
            // sees MainUiState; no ready model or no recommendation degrades it to 「稍后下载模型」.
            val guideModel = startupState.model
            val guideState = if (guideModel != null) {
                guideModel.uiState.collectAsStateWithLifecycle().value
            } else {
                null
            }
            val guideRecommended = guideState?.recommendedRemoteModels?.firstOrNull()
            val guideModelStep = onboardingModelStep(
                modelLabel = guideRecommended?.title,
                downloadedBytes = guideState?.downloadedBytes ?: 0L,
                totalBytes = guideState?.downloadTotalBytes ?: 0L,
                running = guideState?.downloadStatus == DownloadStatus.RUNNING ||
                    guideState?.downloadStatus == DownloadStatus.QUEUED,
                failed = guideState?.downloadStatus == DownloadStatus.FAILED,
                failureReason = guideState?.downloadIntegrityMessage ?: guideState?.downloadExecutionMessage,
                blockReason = guideRecommended?.let(::recommendedDownloadBlockReason)
            )
            // The colour mode, the first-run gate and the app-wide consent dialog all live in
            // FirstRunContent; the shell only supplies the app body, which is composed once the guide is
            // done and is skipped entirely while it runs.
            FirstRunContent(
                modelStep = guideModelStep,
                onDownloadModel = { guideRecommended?.let { viewModel.downloadRecommended(it) } }
            ) { appearanceChoice, onAppearanceChange, onReplay ->
                // V03: splash -> app handoff inside the one McaTheme node FirstRunContent provides, so the
                // startup surface crossfades out and the app crossfades in without a second theme owner.
                Crossfade(
                    targetState = startupState.model,
                    animationSpec = McaMotion.fade(STARTUP_HANDOFF_FADE_MILLIS),
                    modifier = Modifier.fillMaxSize(),
                    label = "startup-to-app",
                ) { readyModel ->
                    if (readyModel == null) {
                        AppStartupScreen(startupState, onRetry = { startup.start() }, onSkipScan = { startup.skipModelDiscovery() })
                    } else {
                        val state by readyModel.uiState.collectAsStateWithLifecycle()
                        // Observes the app-owned consent request and asks this Activity to launch
                        // the system dialog. It renders nothing and owns no capture state.
                        DshScreenCaptureConsentHost(
                            consent = readyModel.dshScreenCaptureConsent,
                            onLaunchConsent = intents::launchDshScreenCapture
                        )
                        // 朗读能力在这里注入：聊天页的操作行通过 LocalChatSpeech 取用，
                        // 中间的消息列表/气泡不必为同一个回调透传参数。
                        ChatSpeechHost {
                            // 沉淀为技能：实现在 app 层（要读运行事件 + 装技能），
                            // 通过 CompositionLocal 注入，气泡侧自行取用。
                            ChatSkillDistillationHost(
                                distillation = viewModel.agentWorkspacePorts.skillDistillation
                            ) {
                            McaApp(
                                state = state,
                            onTab = viewModel::selectTab,
                            onImport = intents::launchImport,
                            onImportModelDirectory = intents::launchModelDirectory,
                            onImportLocalImageModel = {
                                intents.launchLocalImageModel(IMAGE_MODEL_MIME_TYPES)
                            },
                            onImportOfflineTranslation = intents::launchOfflineTranslation,
                            onImportAssistantCardFile = intents::launchAssistantCard,
                            onImportWorldBookFile = { scope -> intents.launchWorldBook(scope.toMcaWorldBookScope()) },
                            onImportKnowledgeDocument = intents::launchKnowledgeDocument,
                            onAttachVisionProjector = { id ->
                                intents.launchVisionProjector(id, VISION_PROJECTOR_MIME_TYPES)
                            },
                            onExportDiagnostics = {
                                intents.launchDiagnosticExport(
                                    "mca-diagnostic-${System.currentTimeMillis()}.json"
                                )
                            },
                            onExportBackup = { intents.launchBackupExport(viewModel.suggestedBackupFileName()) },
                            onPreviewBackupRestore = { intents.launchBackupPreview(BACKUP_MIME_TYPES) },
                            onExportChatSession = { id ->
                                intents.launchChatExport(id, viewModel.chatSessionExportFileName(id))
                            },
                            viewModel = viewModel,
                            appearanceRememberedChoice = appearanceChoice,
                            onAppearanceRememberedChange = onAppearanceChange,
                                onReplayOnboarding = onReplay
                            )
                            }
                        }
                    }
                }
            }
        }
        // App 外显示: a mark/bubble tap starts this Activity on the DSH tab. The extra is consumed
        // once, so a later recreation does not force the tab again.
        openDshWorkspaceIfRequested(intent)
        openAgentAttentionIfRequested(intent)
        openSharedTextIfRequested(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The overlay's Intent carries FLAG_ACTIVITY_SINGLE_TOP|CLEAR_TOP, so an already running app
        // receives it here instead of starting a second Activity.
        setIntent(intent)
        openDshWorkspaceIfRequested(intent)
        openAgentAttentionIfRequested(intent)
        openSharedTextIfRequested(intent)
    }

    /**
     * 其他应用「分享到 MCA」的落点：把文字存进一次性的收件箱，并切到 DSH 工作区。
     *
     * 只接受 [Intent.ACTION_SEND] 的纯文本。这里刻意不直接操作 WebView——Activity 拿不到页面就绪的时机，
     * 真正的注入由 WebView host 在页面加载完成后从 [DshShareInbox] 取走一次。
     */
    private fun openSharedTextIfRequested(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_SEND) return
        val shared = intent.getStringExtra(Intent.EXTRA_TEXT)
        android.util.Log.i("McaShare", "intent SEND action=" + intent.action + " hasText=" + (shared != null) + " len=" + (shared?.length ?: -1))
        // Consume the action so a configuration change cannot deliver the same share twice.
        intent.action = null
        DshShareInbox.offer(shared)
        // 同时放进剪贴板：DSH 的编辑器只接受真实输入管线，自动写入在真机上不可达，
        // 所以让用户长按粘贴成为一条始终可用的兜底路径（页面会提示）。
        if (!shared.isNullOrBlank()) {
            runCatching {
                val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("分享内容", shared))
            }
        }
        startup.whenReady { model -> model.selectTab(AppTab.DSH_WORKSPACE) }
    }

    /**
     * 「任务需要你」通知的点按落点：切到聊天页并选中该 run 绑定的会话。
     *
     * 这里只做导航，刻意不提供停止/批准入口：通知是异步到达的，runId/epoch 可能已经过期；
     * 陈旧通知只允许把用户送回去，绝不允许改变一条它并不认识的任务（见 AgentAttentionTapRouter）。
     * extra 由 consume 清空，因此同一次点按只会导航一次。
     */
    private fun openAgentAttentionIfRequested(intent: Intent?) {
        val target = com.muyuchat.mca.agent.notify.AgentAttentionIntents.consume(intent) ?: return
        startup.whenReady { model ->
            model.selectTab(AppTab.CHAT)
            target.sessionId?.let(model::selectChatSession)
        }
    }

    /**
     * Switches to the DSH workspace when the overlay asked for it; the WebView itself restores the
     * session path it persisted, so this is "back to the conversation", not a new navigation stack.
     */
    private fun openDshWorkspaceIfRequested(intent: Intent?) {
        if (intent == null) return
        if (!intent.getBooleanExtra(DshOverlayIntents.EXTRA_OPEN_WORKSPACE, false)) return
        intent.removeExtra(DshOverlayIntents.EXTRA_OPEN_WORKSPACE)
        startup.whenReady { model -> model.selectTab(AppTab.DSH_WORKSPACE) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        intents.savePendingState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        // Drop the port only while this instance still owns it: a configuration change can create
        // the replacement Activity before the old one is destroyed.
        if (DshPipHost.port === pictureInPicturePort) DshPipHost.port = null
        super.onDestroy()
    }

}

@Composable
private fun McaApp(
    state: MainUiState, onTab: (AppTab) -> Unit, onImport: (Boolean) -> Unit,
    onImportModelDirectory: (Boolean) -> Unit, onImportLocalImageModel: () -> Unit,
    onImportOfflineTranslation: () -> Unit, onImportAssistantCardFile: () -> Unit,
    onImportWorldBookFile: (WorldBookImportScope) -> Unit, onImportKnowledgeDocument: (String) -> Unit,
    onAttachVisionProjector: (String) -> Unit, onExportDiagnostics: () -> Unit,
    onExportBackup: () -> Unit, onPreviewBackupRestore: () -> Unit,
    onExportChatSession: (String) -> Unit, viewModel: MainViewModel,
    /**
     * Appearance and first-run callbacks the settings surface forwards. Passed in rather than read
     * inside the settings page because both owners live at the composition root: the colour mode has
     * to reach [McaTheme] above this node, and replaying onboarding replaces this whole subtree.
     */
    appearanceRememberedChoice: McaAppearanceThemeChoice,
    onAppearanceRememberedChange: (McaAppearanceThemeChoice) -> Unit,
    onReplayOnboarding: () -> Unit
) {
    // Built here rather than inside the settings page: it needs a ContentResolver, a package manager
    // and a SAF launcher, none of which belong to the settings module. The background owner it uses is
    // the process-wide one, so the shell's backdrop and this page write and read the same flow.
    val appearanceWiring = rememberAppearanceSettingsWiring()
    val timestampLocale = androidx.compose.ui.platform.LocalLocale.current.platformLocale
    state.contentImportPreview?.let { preview ->
        ContentImportPreviewDialog(
            preview = preview,
            committing = state.contentImportCommitting,
            onConfirm = { viewModel.confirmContentImportPreview(preview.id) },
            onCancel = { viewModel.cancelContentImportPreview(preview.id) }
        )
    }

    var modelImportDialogOpen by rememberSaveable { mutableStateOf(false) }
    ModelImportDialog(
        visible = modelImportDialogOpen,
        onDismissRequest = { modelImportDialogOpen = false },
        onImportDirectory = onImportModelDirectory,
        onImportFiles = onImport
    )

    var appMenuOpen by rememberSaveable { mutableStateOf(false) }
    // Experimental video-engine switch: persisted app-wide, default OFF. The page only forwards
    // the value into the submit command; execution ownership stays with the process video owner.
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val videoEnginePreference = remember(appContext) { VideoEnginePreferenceStore(appContext) }
    val videoDraftStore = remember(appContext) {
        VideoDraftFileStore(File(appContext.filesDir, "video/draft.txt"))
    }
    var internalBrowserUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var startModelsInRecommended by rememberSaveable { mutableStateOf(false) }
    var startSettingsInWebSearch by rememberSaveable { mutableStateOf(false) }
    var dismissedUpdateVersion by rememberSaveable { mutableStateOf<String?>(null) }
    val availableAppUpdate = state.appUpdate.takeIf { it.status == AppUpdateStatus.AVAILABLE && it.canDownload }

    AppUpdatePromptDialog(
        versionName = availableAppUpdate?.latestVersionName?.takeIf { state.tab != AppTab.SETTINGS && dismissedUpdateVersion != it },
        onConfirm = {
            dismissedUpdateVersion = availableAppUpdate?.latestVersionName
            onTab(AppTab.SETTINGS)
        },
        onDismiss = {
            dismissedUpdateVersion = availableAppUpdate?.latestVersionName
        }
    )

    val preparedImageUi by produceState<Map<String, PreparedLocalImageUi>>(
        initialValue = emptyMap(), state.localImageModels, state.qnnImageVerificationCurrentByModelId
    ) {
        value = withContext(Dispatchers.IO) {
            state.localImageModels.associate { model ->
                model.path to prepareLocalImageUi(model, state.qnnImageVerificationCurrentByModelId[model.id])
            }
        }
    }
    val imageGenerationHistoryById = remember(state.images) {
        state.images.associate { it.id to ImageGenerationHistoryMetadata.fromJsonOrNull(it.generationMetadataJson) }
    }
    val activeChatSession = state.chatSessions.firstOrNull { it.id == state.activeChatSessionId }
    val selectedAssistant = state.assistants.firstOrNull { it.id == state.selectedAssistantId }
    val assistantAppearance = selectedAssistant?.appearance?.takeUnless { it.isDefault }
    val sessionAppearance = activeChatSession?.appearanceOverride
    val effectiveChatAppearance = resolveChatAppearance(sessionAppearance, assistantAppearance, state.globalChatAppearance)
    val agentTuningTrials = remember(state.benchmark) {
        state.benchmark?.toTuningTrialItems().orEmpty()
    }
    val agentBenchmarkHistory = remember(state.benchmarkHistory, timestampLocale) {
        state.benchmarkHistory.map { record ->
            val params = runCatching { org.json.JSONObject(record.paramsJson) }.getOrNull()
            BenchmarkHistoryItem(
                timeText = java.text.SimpleDateFormat("HH:mm:ss", timestampLocale)
                    .format(java.util.Date(record.time)),
                modelName = record.modelName ?: "unknown",
                decodeTps = record.result.decodeTps,
                ttftMs = record.result.ttftMs,
                nCtx = params?.optInt("n_ctx") ?: 0,
                nThreads = params?.optInt("n_threads") ?: 0,
                stable = record.result.stable
            )
        }
    }

    // stringResource is composable-only: read the labels here, then format the template in the remember.
    val decisionAppliedTitle = stringResource(R.string.main_activity_agent_decision_applied)
    val decisionAutoTitle = stringResource(R.string.main_activity_agent_decision_auto)
    val decisionNoModelLabel = stringResource(R.string.main_activity_agent_decision_no_model)
    val decisionDetailTemplate = stringResource(R.string.main_activity_agent_decision_detail)
    val agentDecisionHistory = remember(state.agentLogs, timestampLocale, decisionAppliedTitle, decisionAutoTitle, decisionNoModelLabel, decisionDetailTemplate) {
        state.agentLogs.take(10).map { log ->
            val rec = runCatching { org.json.JSONObject(log.recommendationJson) }.getOrNull()
            val name = rec?.optJSONObject("recommended")?.optJSONObject("model")
                ?.optString("displayName").orEmpty()
            val risk = rec?.optString("risk").orEmpty()
            AgentDecisionItem(
                timeText = java.text.SimpleDateFormat("HH:mm:ss", timestampLocale)
                    .format(java.util.Date(log.time)),
                title = if (log.userConfirmed) decisionAppliedTitle else decisionAutoTitle,
                detail = decisionDetailTemplate.format(name.ifBlank { decisionNoModelLabel }, risk.ifBlank { "unknown" })
            )
        }
    }

    // V03: one saveable holder for the four overlay tabs. The chat page is the always-composed base
    // layer below them and is deliberately not disposed, so it needs no holder; each overlay tab
    // keeps its rememberSaveable state across the crossfade disposal.
    val tabStateHolder = rememberSaveableStateHolder()

    Scaffold { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            val assistantImageToolPermission = remember(
                state.activeChatSessionId, state.selectedChatBackend, state.selectedCloudChatModelId,
                state.selectedImageBackend, state.selectedLocalImageModelId, state.selectedCloudImageModelId,
                state.cloudModels, state.localImageModels, state.statusMessage
            ) { viewModel.chatImageToolPermissionUiState() }
            val sessionPresentations = remember(state.chatSessions, state.assistants) {
                state.chatSessions.assistantSessionPresentations(state.assistants)
            }
            ChatRoute(
                state = buildChatUiState(
                    state = state, sessionPresentations = sessionPresentations, timestampLocale = timestampLocale,
                    imageGenerationHistoryById = imageGenerationHistoryById, assistantImageToolPermission = assistantImageToolPermission,
                    preparedImageUi = preparedImageUi, generationParamsForChatModel = viewModel::generationParamsForChatModel,
                    modelGenerationPreset = viewModel::currentModelGenerationPreset,
                    // 映射函数是纯函数，取不到 stringResource；文案在这里解析好再传进去，
                    // 否则英文界面下会显示硬编码中文。
                    copy = ChatUiStateCopy(
                        localImageBadge = stringResource(R.string.chat_ui_state_mapping_local_image_badge),
                        cloudImageBadge = stringResource(R.string.chat_ui_state_mapping_cloud_image_badge),
                        searchProtocolCheckSource = stringResource(
                            R.string.chat_ui_state_mapping_search_protocol_check_source
                        ),
                        // 资源是「网页直读 · %1$s」，这里只要前缀，故传空串再裁掉尾部。
                        searchDirectReadPrefix = stringResource(
                            R.string.chat_ui_state_mapping_search_direct_read,
                            ""
                        ).trimEnd()
                    )
                ),
                inputs = ChatRouteInputs(
                    chatBackground = effectiveChatAppearance.toUiState(), globalChatBackground = state.globalChatAppearance.toUiState(),
                    assistantChatBackground = assistantAppearance?.toUiState(), sessionChatBackground = sessionAppearance?.toUiState(),
                    hasActiveChatSession = activeChatSession != null, chatBackgroundImporting = state.chatBackgroundImporting,
                    assistantMemories = state.assistantMemories.map { m -> AssistantMemoryUiItem(m.id, m.assistantId, m.scope, m.content, m.source, m.createdAt) },
                    offlineTranslationStatus = state.offlineTranslationStatus, offlineTranslationInstalled = state.offlineTranslationInstalled,
                    offlineTranslationInstalling = state.offlineTranslationInstalling, offlineTranslationDownloading = state.offlineTranslationDownloading,
                    offlineTranslationDownloadProgress = state.offlineTranslationDownloadProgress, appMenuOpen = appMenuOpen,
                ),
                modifier = Modifier.fillMaxSize(),
                actions = rememberMainChatScreenActions(
                    viewModel = viewModel,
                    // One picker instance for the whole chat: the agent task list's import uses the
                    // same SAF source surface the workspace does, so behaviour cannot drift between
                    // the two entry points.
                    documentLauncher = rememberAgentDocumentLauncher(),
                    onExportChatSession = onExportChatSession,
                    onImportAssistantCardFile = onImportAssistantCardFile,
                    onImportKnowledgeDocument = onImportKnowledgeDocument,
                    onImportLocalImageModel = onImportLocalImageModel,
                    onImportWorldBookFile = onImportWorldBookFile,
                    requestModelImport = { modelImportDialogOpen = true },
                    onTab = onTab,
                    setAppMenuOpen = { appMenuOpen = it },
                    setStartModelsInRecommended = { startModelsInRecommended = it },
                    setStartSettingsInWebSearch = { startSettingsInWebSearch = it },
                ),
            )

            CrossfadeTabPage(
                visible = state.tab == AppTab.AGENT,
                stateHolder = tabStateHolder,
                tabKey = AppTab.AGENT.name,
                label = "tab-agent",
                onDismissStart = { if (appMenuOpen) appMenuOpen = true },
                onDismiss = { onTab(AppTab.CHAT) }
            ) { pageModifier, closePage ->
                AgentScreen(
                    state = AgentUiState(
                        deviceProfile = state.deviceProfile,
                        recommendation = state.agentRecommendation,
                        benchmark = state.benchmark,
                        tuningTrials = agentTuningTrials,
                        benchmarkHistory = agentBenchmarkHistory,
                        preference = state.preference, isBusy = state.busy, statusMessage = state.statusMessage,
                        loadedModelName = state.loadedModelName, lastAutoTuningSummary = state.lastAutoTuningSummary,
                        localStabilitySmokeSummary = state.localStabilitySmokeSummary, params = state.params,
                        profileId = state.profileId, revision = state.revision, profileRecordState = state.profileRecordState,
                        verification = state.verification, engineLifecycle = state.engineLifecycle, tuningJobState = state.tuningJobState,
                        reloadRequired = state.reloadRequired, pending = state.pendingProfile, rollback = state.rollbackProfile,
                        etaSeconds = state.tuningEtaSeconds, phase = state.tuningPhase, candidateProgress = state.tuningCandidateProgress,
                        agentDecisionHistory = agentDecisionHistory
                    ),
                    onScan = viewModel::scanAgent, onPreferenceChange = viewModel::updateAgentPreference,
                    onApplyRecommendation = viewModel::applyAgentRecommendation, onBenchmark = viewModel::runAgentBenchmark,
                    onQuickDebug = viewModel::runAgentQuickDebug, onStandardDebug = viewModel::runAgentStandardDebug,
                    onDeepDebug = viewModel::runAgentDeepDebug, onPowerDebug = viewModel::runAgentPowerDebug,
                    onStabilitySmoke = viewModel::runAgentStabilitySmoke, onStartTuning = viewModel::startAgentTuning,
                    onPauseTuning = viewModel::pauseAgentTuning, onResumeTuning = viewModel::resumeAgentTuning,
                    onCancelTuning = viewModel::cancelAgentTuning, onQueryTuningJob = viewModel::queryAgentTuningJob,
                    onApplyPendingProfile = viewModel::applyPendingAgentProfile, onDiscardPendingProfile = viewModel::discardPendingAgentProfile,
                    onRollbackProfile = viewModel::rollbackAgentProfile, onAgentInfo = viewModel::showAgentDebugExplanation,
                    onParamsChange = viewModel::updateParams, onBack = closePage, modifier = pageModifier
                )
            }


            // Independent official DSH mode. The page hosts the official DSH Web UI in its own
            // WebView container; MCA owns only host start/stop/failure and Android interactions.
            // It never renders Kotlin Agent state and never starts a second runtime per entry.
            CrossfadeTabPage(
                visible = state.tab == AppTab.DSH_WORKSPACE,
                stateHolder = tabStateHolder,
                tabKey = AppTab.DSH_WORKSPACE.name,
                label = "tab-dsh-workspace",
                onDismissStart = { if (appMenuOpen) appMenuOpen = true },
                onDismiss = { onTab(AppTab.CHAT) }
            ) { pageModifier, closePage ->
                // The overlay host is a process singleton keyed by application context.
                val overlayContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
                DshWorkspaceRoute(
                    client = viewModel.dshRuntimeClient,
                    firstFrameReporter = viewModel.dshFirstFrameReporter,
                    consolePort = viewModel.dshConsolePort,
                    pluginAdminPort = viewModel.dshPluginAdminPort,
                    terminalPort = viewModel.dshTerminalUiPort,
                    emergencyRecovery = viewModel.dshEmergencyRecovery,
                    maintenanceConsolePort = viewModel.dshMaintenanceConsolePort,
                    externalBrowserPort = viewModel.dshExternalBrowserPort,
                    accountAuthUrlMatcher = viewModel.dshAccountAuthUrlMatcher,
                    accountLogin = viewModel.dshAccountLoginPort,
                    modelSwitch = viewModel.dshModelSwitch,
                    overlayPort = viewModel.dshOverlayPort,
                    // Account-direct conversations never pass through the MCA gateway, so the page
                    // text observer is the only signal that a reply finished. The gateway path keeps
                    // priority: a DOM hit within one second of a gateway reply is dropped by the
                    // de-duplicator inside the route.
                    onAccountReply = { text ->
                        DshOverlayHost.of(overlayContext).publishAccountReply(text)
                    },
                    accountReplyProbeEnabled = true,
                    lastGatewayReplyAtMillis = { DshOverlayHost.of(overlayContext).lastGatewayReplyAtMillis },
                    modifier = pageModifier,
                    onExit = closePage
                )
            }

            // Native video workflow workspace (proposal mca-native-video-workflow-v1). The page
            // is pure Compose UI; execution belongs to the process-level video owner injected here
            // through the contract port (V1-02a). The :local_video worker adapter is wired;
            // real device/native execution remains pending validation — no fake runtime or progress.
            // Leaving never cancels a video run; re-entering reuses the same owner.
            CrossfadeTabPage(
                visible = state.tab == AppTab.VIDEO_WORKSPACE,
                stateHolder = tabStateHolder,
                tabKey = AppTab.VIDEO_WORKSPACE.name,
                label = "tab-video-workspace",
                onDismissStart = { if (appMenuOpen) appMenuOpen = true },
                onDismiss = { onTab(AppTab.CHAT) }
            ) { pageModifier, closePage ->
                VideoWorkspaceRoute(
                    port = viewModel.videoWorkflowPort,
                    importPort = viewModel.videoImportPort,
                    remoteProbePort = viewModel.videoRemoteProbePort,
                    modelAssetPort = viewModel.videoModelAssetPort,
                    enginePreference = videoEnginePreference,
                    turboLoraPathProvider = {
                        File(
                            appContext.filesDir,
                            "video_models/${Wan22Ti2v5bProfiles.MODEL_ID}/loras/turbo.safetensors",
                        ).takeIf { it.isFile }?.absolutePath
                    },
                    draftStore = videoDraftStore,
                    onExit = closePage,
                    modifier = pageModifier,
                )
            }

            CrossfadeTabPage(
                visible = state.tab == AppTab.MODELS,
                stateHolder = tabStateHolder,
                tabKey = AppTab.MODELS.name,
                label = "tab-models",
                onDismissStart = { if (appMenuOpen) appMenuOpen = true },
                onDismiss = { onTab(AppTab.CHAT) }
            ) { pageModifier, closePage ->
                val readinessReadingLabel = stringResource(R.string.main_activity_local_image_readiness_reading)
                val readinessCheckingLabel = stringResource(R.string.main_activity_local_image_readiness_checking)
                ModelHubScreen(
                    startInRecommended = startModelsInRecommended,
                    state = ModelHubUiState(
                        localModels = state.models,
                        mnnRuntimeAvailable = state.mnnRuntimeAvailable,
                        localImageModels = state.localImageModels.map { model ->
                            val prepared = preparedImageUi[model.path]
                            val readinessMessage = prepared?.readiness ?: readinessReadingLabel
                            val readyForGeneration = prepared != null && prepared.readiness == null
                            val recommendationId = model.recommendationId ?: model.bundleRoot
                                ?.let { root -> runCatching { localImageBundleManifestFromRoot(File(root)) }.getOrNull()?.recommendationId }
                            LocalImageModelUiItem(
                                id = model.id, displayName = model.displayName, runtimeLabel = model.runtime.label,
                                familyLabel = model.family.label, fileName = model.fileName,
                                storagePath = model.bundleRoot ?: model.path, sizeBytes = model.sizeBytes,
                                imageSize = model.imageSize, componentCount = model.componentCount,
                                readyForGeneration = readyForGeneration, readinessMessage = readinessMessage,
                                readinessLabel = prepared?.label ?: readinessCheckingLabel,
                                selected = state.selectedImageBackend == ImageBackend.LOCAL && model.id == state.selectedLocalImageModelId,
                                recommendationId = recommendationId, verificationStatus = model.verificationStatus.name,
                                verificationMessage = model.verificationMessage
                            )
                        },
                        remoteFiles = state.remoteFiles,
                        recommendedRemoteModels = state.recommendedRemoteModels,
                        hubModels = state.hubModels, hubQuery = state.hubQuery, hubPage = state.hubPage, hubTotalCount = state.hubTotalCount,
                        repoInput = state.repoInput, downloadFileName = state.downloadFileName, downloadTaskId = state.downloadTaskId,
                        downloadedBytes = state.downloadedBytes, downloadTotalBytes = state.downloadTotalBytes,
                        downloadSpeedBytesPerSecond = state.downloadSpeedBytesPerSecond, downloadRemainingSeconds = state.downloadRemainingSeconds,
                        downloadStatus = state.downloadStatus, downloadPhase = state.downloadPhase, downloadFailureSource = state.downloadFailureSource,
                        downloadIntegrityStatus = state.downloadIntegrityStatus, downloadIntegrityMessage = state.downloadIntegrityMessage,
                        downloadExecutionStatus = state.downloadExecutionStatus, downloadExecutionMessage = state.downloadExecutionMessage,
                        importTasks = state.importTasks, deviceTotalRamBytes = state.deviceProfile?.displayTotalRamBytes ?: 0L,
                        deviceAvailableRamBytes = state.deviceProfile?.availableRamBytes ?: 0L,
                        deviceAccelerationSummary = state.deviceProfile?.deviceAccelerationSummary().orEmpty(),
                        deviceImagePolicy = state.deviceProfile?.deviceImagePolicy().orEmpty(),
                        deviceImageTier = state.deviceProfile?.deviceImageTierKey().orEmpty(),
                        deviceChipsetCode = state.deviceProfile?.accelerationProfile?.chipsetCode.orEmpty(),
                        deviceSupportedAbis = state.deviceProfile?.supportedAbis.orEmpty(),
                        deviceIsSnapdragon = state.deviceProfile?.socFamily == SocFamily.Snapdragon,
                        qairtVerifiedLocalModelIds = state.qairtVerifiedLocalModelIds,
                        qairtVerifiedRecommendationIds = state.qairtVerifiedRecommendationIds,
                        cloudApi = CloudApiUiState(
                            enabled = state.cloudApiConfig.enabled, apiFormat = state.cloudApiConfig.apiFormat.name,
                            availableFormats = cloudApiFormats().map { it.name to it.label }, providerName = state.cloudApiConfig.providerName,
                            displayName = state.cloudApiConfig.displayName, baseUrl = state.cloudApiConfig.baseUrl, apiKey = state.cloudApiConfig.apiKey,
                            chatModel = state.cloudApiConfig.chatModel, supportsVision = state.cloudApiConfig.supportsVision,
                            supportsTools = state.cloudApiConfig.supportsTools, responsesReasoningEnabled = state.cloudApiConfig.responsesReasoningEnabled,
                            streaming = state.cloudApiConfig.streaming,
                            imageApiFormat = state.cloudApiConfig.imageApiFormat.name, availableImageFormats = cloudImageApiFormats().map { it.name to it.label },
                            imageModel = state.cloudApiConfig.imageModel, imageSize = state.cloudApiConfig.imageSize,
                            imageEndpointPath = state.cloudApiConfig.imageEndpointPath, imageModelPresets = imageModelPresetsFor(state.cloudApiConfig.imageApiFormat),
                            imageSizePresets = imageSizePresetsFor(state.cloudApiConfig.imageApiFormat), providerPresets = cloudProviderPresets(),
                            connectedModels = state.cloudModelUiItems(),
                            selected = state.selectedChatBackend == ChatBackend.CLOUD,
                            configured = state.cloudApiConfig.configured,
                            imageConfigured = state.cloudApiConfig.imageConfigured,
                            imageSupported = true,
                            // Structured cloud-editor status: the editor switches on the kind
                            // instead of parsing the localized status sentence.
                            editorStatus = state.cloudEditorStatus
                        ),
                        isBusy = state.busy,
                        loadedModelId = state.loadedModelId,
                        localChatEngineReady = state.isLocalChatEngineReady(),
                        statusMessage = if (state.busy && state.engineLifecycle == com.muyuchat.feature.agent.AgentEngineLifecycle.LOADING) {
                            state.modelLoadStage ?: state.statusMessage
                        } else state.statusMessage
                    ),
                    onImportClick = { modelImportDialogOpen = true }, onRepoInputChange = viewModel::onRepoInputChange,
                    onFetchRemoteFiles = viewModel::fetchRemoteFiles, onHubQueryChange = viewModel::onHubQueryChange,
                    onSearchHubModels = viewModel::searchHubModels, onFetchHubModelFiles = viewModel::fetchHubModelFiles,
                    onShowRecommendedFiles = viewModel::fetchRecommendedFiles,
                    onDownloadRecommended = { model -> viewModel.downloadRecommended(model, useAfterDownload = startModelsInRecommended) },
                    onDownloadRecommendedVariant = { model, variantId ->
                        viewModel.downloadRecommended(
                            model,
                            useAfterDownload = startModelsInRecommended,
                            imageBundleVariantId = variantId
                        )
                    },
                    onOpenModelPage = viewModel::openModelScopePage, onOpenLocalModel = viewModel::selectLocalImageModel,
                    onVerifyLocalModel = viewModel::verifyLocalImageModel, onDownload = viewModel::download,
                    onLoad = viewModel::loadModel, onUnload = viewModel::unloadModel, onVerify = viewModel::verifyModel,
                    onDelete = viewModel::deleteModel, onAttachVisionProjector = { model -> onAttachVisionProjector(model.id) },
                    onImportLocalImageModel = onImportLocalImageModel, onSelectLocalImageModel = viewModel::selectLocalImageModel,
                    onVerifyLocalImageModel = viewModel::verifyLocalImageModel, onDeleteLocalImageModel = viewModel::deleteLocalImageModel,
                    onRemoveLocalImageModelRecord = viewModel::removeLocalImageModelRecord, onCloudEnabledChange = viewModel::updateCloudApiEnabled,
                    onBeginAddCloudModel = viewModel::beginAddCloudModel, onEditCloudModel = viewModel::editCloudModel,
                    onCloudProviderPreset = viewModel::applyCloudProviderPreset, onCloudFormatChange = viewModel::updateCloudApiFormat,
                    onCloudBaseUrlChange = viewModel::updateCloudBaseUrl, onCloudApiKeyChange = viewModel::updateCloudApiKey,
                    onCloudChatModelChange = viewModel::updateCloudChatModel, onCloudSupportsVisionChange = viewModel::updateCloudSupportsVision,
                    onCloudSupportsToolsChange = viewModel::updateCloudSupportsTools, onCloudResponsesReasoningChange = viewModel::updateCloudResponsesReasoning,
                    onCloudStreamingChange = viewModel::updateCloudStreaming,
                    onCloudImageFormatChange = viewModel::updateCloudImageApiFormat, onCloudImageModelChange = viewModel::updateCloudImageModel,
                    onCloudImageSizeChange = viewModel::updateCloudImageSize, onCloudImageEndpointPathChange = viewModel::updateCloudImageEndpointPath,
                    onCloudDisplayNameChange = viewModel::updateCloudDisplayName, onSaveCloudChatModel = viewModel::saveCloudChatModel,
                    onSaveCloudImageModel = viewModel::saveCloudImageModel, onTestCloudApi = viewModel::testCloudApiConfig,
                    onFetchCloudModels = { viewModel.fetchCloudModelOptions() },
                    onFetchCloudImageModels = { viewModel.fetchCloudImageModelOptions() },
                    onSelectCloudChat = { modelId -> viewModel.selectChatModel(MainViewModel.CLOUD_MODEL_CHOICE_PREFIX + modelId) },
                    onSelectCloudImage = viewModel::selectCloudImageModel, onDeleteCloudModel = viewModel::deleteCloudModel,
                    onRefreshLocal = viewModel::refreshLocalModels, onPauseDownloads = viewModel::pauseManagedDownloads,
                    onResumeDownloads = viewModel::resumeManagedDownloads, onPauseImport = viewModel::pauseManagedImport,
                    onResumeImport = viewModel::resumeManagedImport, onBack = closePage, modifier = pageModifier
                )
            }

            CrossfadeTabPage(
                visible = state.tab == AppTab.PRESETS,
                stateHolder = tabStateHolder,
                tabKey = AppTab.PRESETS.name,
                label = "tab-presets",
                onDismissStart = { if (appMenuOpen) appMenuOpen = true },
                onDismiss = { onTab(AppTab.CHAT) }
            ) { pageModifier, closePage ->
                PresetManagerScreen(
                    presets = generationPresetUiItems(state.generationPresets),
                    localModels = state.models,
                    cloudChatModels = state.cloudChatModelUiItems(),
                    onImportPreset = viewModel::importGenerationPreset,
                    onImportPresets = viewModel::importGenerationPresets,
                    onDeletePreset = viewModel::deleteGenerationPreset,
                    onSaveBindings = viewModel::saveGenerationPresetBindings,
                    onBack = closePage,
                    modifier = pageModifier
                )
            }

            // The five Agent configuration surfaces (MCP / skills / tool packages / memory /
            // workflows), reached from the app menu row under 预设管理. This reuses the exact
            // AgentWorkspaceRoute the independent workspace uses, with settingsOnly = true, so
            // configuration has one implementation and two entry points.
            McaAgentSettingsTab(
                visible = state.tab == AppTab.AGENT_SETTINGS,
                stateHolder = tabStateHolder,
                viewModel = viewModel,
                onDismissStart = { if (appMenuOpen) appMenuOpen = true },
                onDismiss = { onTab(AppTab.CHAT) }
            )

            CrossfadeTabPage(
                visible = state.tab == AppTab.API,
                stateHolder = tabStateHolder,
                tabKey = AppTab.API.name,
                label = "tab-api",
                onDismissStart = { if (appMenuOpen) appMenuOpen = true },
                onDismiss = { onTab(AppTab.CHAT) }
            ) { pageModifier, closePage ->
                LocalApiToolScreen(
                    state = state.settingsUiState(),
                    onApiToggle = viewModel::toggleApi,
                    onRestToggle = viewModel::toggleRest,
                    onBack = closePage,
                    modifier = pageModifier
                )
            }

            McaSettingsTab(
                visible = state.tab == AppTab.SETTINGS,
                stateHolder = tabStateHolder,
                state = state,
                viewModel = viewModel,
                actions = McaSettingsActions(
                    onExportDiagnostics = onExportDiagnostics,
                    onExportBackup = onExportBackup,
                    onPreviewBackupRestore = onPreviewBackupRestore,
                    onImportOfflineTranslation = onImportOfflineTranslation
                ),
                appearance = McaAppearanceCallbacks(
                    choice = appearanceRememberedChoice,
                    onChange = onAppearanceRememberedChange,
                    onReplayOnboarding = onReplayOnboarding,
                    wiring = appearanceWiring
                ),
                startInWebSearch = startSettingsInWebSearch,
                onDismissStart = { if (appMenuOpen) appMenuOpen = true },
                onDismiss = { onTab(AppTab.CHAT) },
                onOpenWebPage = { url -> internalBrowserUrl = url }
            )

            ChatBrowserDialogs(
                internalBrowserUrl = internalBrowserUrl,
                onDismissInternalBrowser = { internalBrowserUrl = null },
                browserTask = state.browserTask,
                onBrowserTaskEvent = viewModel::onBrowserTaskEvent
            )
        }
    }

    ConsumeImeBackHandler()
}

/**
 * One top-level tab overlay with the shared tab crossfade.
 *
 * Layout/visibility contract: the overlay still fills the same Box slot it always did and still
 * hosts the same [SwipeBackPage] + screen call; only the appearance transition changed from "outgoing
 * page disappears, incoming page slides in" to a [Crossfade] driven by [McaMotion.fade]. The chat page
 * is intentionally **not** wrapped: it is the always-composed base layer below these overlays, so its
 * `ChatViewModel`, draft, scroll and focus state never leave composition on a tab switch.
 *
 * `SaveableStateHolder` keeps each overlay tab's `rememberSaveable` state across the disposal that
 * ends the fade. Keeping hidden tabs permanently composed would preserve plain `remember` too, but
 * would run their background effects and polling on every other tab -- not acceptable here.
 */
@Composable
internal fun CrossfadeTabPage(
    visible: Boolean,
    stateHolder: SaveableStateHolder,
    tabKey: String,
    label: String,
    onDismissStart: () -> Unit,
    onDismiss: () -> Unit,
    content: @Composable (Modifier, () -> Unit) -> Unit,
) {
    Crossfade(
        targetState = visible,
        animationSpec = McaMotion.fade(TAB_SWITCH_FADE_MILLIS),
        modifier = Modifier.fillMaxSize(),
        label = label,
    ) { shown ->
        if (shown) {
            stateHolder.SaveableStateProvider(tabKey) {
                SwipeBackPage(
                    visible = true,
                    onDismissStart = onDismissStart,
                    onDismiss = onDismiss,
                    content = content,
                )
            }
        }
    }
}
