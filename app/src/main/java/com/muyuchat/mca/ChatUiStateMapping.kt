package com.muyuchat.mca

import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.muyuchat.core.benchmark.BenchmarkResult
import com.muyuchat.core.designsystem.McaTheme
import com.muyuchat.core.designsystem.SystemBackMotionHandler
import com.muyuchat.core.deviceprofile.AccelerationCapabilityStatus
import com.muyuchat.core.deviceprofile.DeviceProfile
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.LlamaAdvancedParams
import com.muyuchat.core.engine.liteRtVisionInputAvailable
import com.muyuchat.core.modelstore.ChatModelRuntime
import com.muyuchat.core.telemetry.SocFamily
import com.muyuchat.feature.agent.AgentDecisionItem
import com.muyuchat.feature.agent.AgentScreen
import com.muyuchat.feature.agent.AgentUiState
import com.muyuchat.feature.agent.BenchmarkHistoryItem
import com.muyuchat.feature.agent.TuningTrialItem
import com.muyuchat.feature.chat.AssistantEditorDraft
import com.muyuchat.feature.chat.AssistantMemoryUiItem
import com.muyuchat.feature.chat.AssistantUiItem
import com.muyuchat.feature.chat.ChatBackendFamily
import com.muyuchat.feature.chat.ChatHistoryItem
import com.muyuchat.feature.chat.ChatModelChoice
import com.muyuchat.feature.chat.ChatScreen
import com.muyuchat.feature.chat.ChatUiState
import com.muyuchat.feature.chat.ChatWebSearchTriggerMode
import com.muyuchat.feature.chat.ConsumeImeBackHandler
import com.muyuchat.feature.chat.ContextSummaryModelOption
import com.muyuchat.feature.chat.ContextSummaryUiItem
import com.muyuchat.feature.chat.FileAssetUiItem
import com.muyuchat.feature.chat.ImageAssetUiItem
import com.muyuchat.feature.chat.ImageGenerationUiJob
import com.muyuchat.feature.chat.ImageGenerationUiLoraSelection
import com.muyuchat.feature.chat.ImageGenerationUiOptions
import com.muyuchat.feature.chat.ImageGenerationUiPreset
import com.muyuchat.feature.chat.ImageGenerationUiTaskMode
import com.muyuchat.feature.chat.ImageLibraryBackupUiState
import com.muyuchat.feature.chat.ImageLoraUiItem
import com.muyuchat.feature.chat.ImageTextualInversionUiItem
import com.muyuchat.feature.chat.ImageUpscaleUiJob
import com.muyuchat.feature.chat.ImageUpscalerUiItem
import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import com.muyuchat.feature.chat.InternalBrowserDialog
import com.muyuchat.feature.chat.KnowledgeBaseUiItem
import com.muyuchat.feature.chat.WorldBookImportScope
import com.muyuchat.feature.chat.WorldBookUiItem
import com.muyuchat.feature.chat.chatBackendFamilyForRuntime
import com.muyuchat.feature.chat.chatBackendOptionsFor
import com.muyuchat.feature.chat.npuAvailabilityForChatBackend
import com.muyuchat.feature.chat.selectedChatBackendId
import com.muyuchat.feature.chat.withChatBackend
import com.muyuchat.feature.modelhub.CloudApiUiState
import com.muyuchat.feature.modelhub.CloudModelUiItem
import com.muyuchat.feature.modelhub.CloudProviderPresetUi
import com.muyuchat.feature.modelhub.LocalImageModelUiItem
import com.muyuchat.feature.modelhub.ModelHubScreen
import com.muyuchat.feature.modelhub.ModelHubUiState
import com.muyuchat.feature.settings.AppUpdateSettingsUiState
import com.muyuchat.feature.settings.LocalApiToolScreen
import com.muyuchat.feature.settings.SettingsHubScreen
import com.muyuchat.feature.settings.SettingsUiState
import com.muyuchat.feature.settings.WebSearchBackupProviderDraft
import com.muyuchat.feature.settings.WebSearchBackupProviderUiState
import com.muyuchat.feature.settings.WebSearchDiagnosticSourceUiItem
import com.muyuchat.feature.settings.WebSearchDiagnosticUiItem
import com.muyuchat.feature.settings.WebSearchSettingsDraft
import com.muyuchat.feature.settings.WebSearchSettingsUiState
import com.muyuchat.mca.presentation.VisionCapabilityUi
import com.muyuchat.mca.presentation.chatVisionCapability
import com.muyuchat.mca.presentation.cloudApiFormats
import com.muyuchat.mca.presentation.cloudImageApiFormats
import com.muyuchat.mca.presentation.cloudProviderPresets
import com.muyuchat.mca.presentation.deviceAccelerationSummary
import com.muyuchat.mca.presentation.deviceImagePolicy
import com.muyuchat.mca.presentation.deviceImageTierKey
import com.muyuchat.mca.presentation.existingImageModelChoiceIds
import com.muyuchat.mca.presentation.formatAppUpdateBytes
import com.muyuchat.mca.presentation.formatAssetBytes
import com.muyuchat.mca.presentation.imageModelPresetsFor
import com.muyuchat.mca.presentation.imageSizePresetsFor
import com.muyuchat.mca.presentation.liteRtVisionInputReadyForUi
import com.muyuchat.mca.presentation.liteRtVisionVerifiedReadyForUi
import com.muyuchat.mca.presentation.settingsUiState
import com.muyuchat.mca.presentation.toAppearance
import com.muyuchat.mca.presentation.toAppearanceScope
import com.muyuchat.mca.presentation.toLocalImagePreviewOptions
import com.muyuchat.mca.presentation.toTuningTrialItems
import com.muyuchat.mca.presentation.toUiState
import com.muyuchat.mca.presentation.toWebSearchBackupConfigs
import com.muyuchat.mca.presentation.toWebSearchTurnModeLabel
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 把应用级 [MainUiState] 映射为聊天页的 [ChatUiState]。
 *
 * **P3-a：依赖边界划分**（不只是把文件搬走）。原块位于 `MainActivity.kt:504-1104`（601 行），
 * 是 composition root 里最大的一块业务状态映射。搬出后依赖收窄为 **6 个显式参数**，
 * 本函数**不再持有 MainViewModel**：
 *
 * - `sessionPresentations` / `imageGenerationHistoryById`：调用方 `remember` 记忆化后传入
 *   ⇒ 保持既有性能特征，同时不再捕获 Composable 作用域。
 * - `timestampLocale`：`LocalLocale` 环境输入。
 * - `assistantImageToolPermission`：原 `remember { viewModel.chatImageToolPermissionUiState() }`
 *   ⇒ 收窄为一个值。
 * - preparedImageUi：原 produceState<Map<String, PreparedLocalImageUi>>（异步 IO 派生）⇒ 传值。
 * - `generationParamsForChatModel`：原 `viewModel.generationParamsForChatModel(...)` 直调
 *   （块内 2 处）⇒ 收窄为一个 `(String) -> GenerationParams`。
 *
 * 三个**纯派生**改为在函数内计算（原本也是每次组合重算，语义不变）：
 * `activeChatSession`、`chatVisionCapability`、`generationHistoryInputUris`。
 *
 * **P02：低频目录投影复用**。assistants / localModels / images / files / imageJobs /
 * worldBooks / knowledgeBases / imageLoras / textualInversions / upscalers / contextSummary
 * 经 [ChatUiProjectionCache] 按真实依赖做进程内单条复用：未变输入返回同一实例，依赖变化时
 * 仍调用原来的映射函数。各域的依赖清单见 `ChatUiProjectionCache.kt` 的 Key 注释。
 *
 * 非 @Composable：已核对原块内**无任何 Composable 专属调用**。
 *
 * 行为等值：逐字段来源未改；仅去掉 `viewModel.` 前缀（改为参数调用）并把上述派生内联。
 */
/**
 * [buildChatUiState] 需要的本地化文案。
 *
 * 这个映射函数是非 @Composable 的纯函数（见文件头说明），取不到 `stringResource`，
 * 所以文案由调用方在 composable 层解析好再传进来。这样英文界面下显示的是英文，
 * 而不是把中文硬编码留在映射层。
 */
internal data class ChatUiStateCopy(
    val localImageBadge: String,
    val cloudImageBadge: String,
    val searchProtocolCheckSource: String,
    val searchDirectReadPrefix: String,
)

internal fun resolveOnboardingGuideModelStep(
    startupModel: MainViewModel?,
    onDownloadRecommended: (com.muyuchat.core.download.ModelScopeRecommendedModel) -> Unit
): @Composable () -> Pair<com.muyuchat.mca.onboarding.OnboardingModelStep, () -> Unit> = {
    val guideState = if (startupModel != null) {
        startupModel.uiState.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val guideRecommended = guideState?.recommendedRemoteModels?.firstOrNull()
    val step = com.muyuchat.mca.onboarding.onboardingModelStep(
        modelLabel = guideRecommended?.title,
        downloadedBytes = guideState?.downloadedBytes ?: 0L,
        totalBytes = guideState?.downloadTotalBytes ?: 0L,
        running = guideState?.downloadStatus == com.muyuchat.core.download.DownloadStatus.RUNNING ||
            guideState?.downloadStatus == com.muyuchat.core.download.DownloadStatus.QUEUED,
        failed = guideState?.downloadStatus == com.muyuchat.core.download.DownloadStatus.FAILED,
        failureReason = guideState?.downloadIntegrityMessage ?: guideState?.downloadExecutionMessage,
        blockReason = guideRecommended?.let(::recommendedDownloadBlockReason)
    )
    step to { guideRecommended?.let(onDownloadRecommended) }
}

internal fun buildChatUiState(
    state: MainUiState,
    sessionPresentations: Map<String, AssistantSessionPresentation>,
    timestampLocale: java.util.Locale,
    imageGenerationHistoryById: Map<String, ImageGenerationHistoryMetadata?>,
    assistantImageToolPermission: ChatImageToolPermissionUiState,
    preparedImageUi: Map<String, PreparedLocalImageUi>,
    generationParamsForChatModel: (String) -> GenerationParams,
    modelGenerationPreset: () -> GenerationParams = { GenerationParams() },
    /**
     * P02d/e/f/g：低频目录投影的单条复用缓存。默认使用进程级实例；测试注入独立实例，
     * 以便断言"未变输入复用同一实例、每个依赖字段变化都失效"。缓存只复用纯映射结果，
     * 不改变任何字段来源。
     */
    projectionCache: ChatUiProjectionCache = sharedChatUiProjectionCache,
    /**
     * 已解析好的本地化文案。默认值保持「无文案」的空串，只有测试/预览会用到；
     * 生产调用点必须传入 `stringResource` 解析后的值。
     */
    copy: ChatUiStateCopy = ChatUiStateCopy("", "", "", "")
): ChatUiState {
    val chatVisionCapability = state.chatVisionCapability()
    val generationHistoryInputUris = projectionCache.generationHistoryInputUris(
        imageGenerationHistoryById = imageGenerationHistoryById,
        imageJobs = state.imageJobs
    ) {
        retainedGenerationImageContentReferences(
            historyReferences = imageGenerationHistoryById.values
                .filterNotNull()
                .flatMapTo(mutableSetOf()) { history -> history.requiredContentInputReferences() },
            jobInputDrafts = state.imageJobs.mapNotNull { job -> job.spec?.inputDraft }
        )
    }
    val activeChatSession = state.chatSessions.firstOrNull { it.id == state.activeChatSessionId }
    val contextSummaryProjection = projectionCache.contextSummary(state, activeChatSession) {
        ChatContextSummaryProjection(
            models = buildContextSummaryModelOptions(state),
            history = buildContextSummaryHistoryItems(state),
            canUndo = canUndoContextSummaryFor(state)
        )
    }
    return ChatUiState(
                    quotedMessage = state.quotedMessage,
                    pendingImageTranslationDraft = state.pendingChatImageTranslationDraft,
                    pendingImageActionDraft = state.pendingChatImageActionDraft,
                    browserTask = state.browserTask,
                    modelLoadMessage = state.modelLoadStage.takeIf { state.busy && state.engineLifecycle == com.muyuchat.feature.agent.AgentEngineLifecycle.LOADING },
                    modelReadinessLabel = if (state.selectedChatBackend == ChatBackend.CLOUD) {
                        null
                    } else {
                        state.localChatReadinessLabel()
                    },
                    messages = state.messages,
                    history = projectionCache.history(state, sessionPresentations, timestampLocale) {
                        buildChatHistoryItems(state, sessionPresentations, timestampLocale)
                    },
                    localModels = projectionCache.localModels(state, generationParamsForChatModel) { modelParams ->
                        buildLocalChatModelChoices(state) { modelId ->
                            modelParams[modelId] ?: generationParamsForChatModel(modelId)
                        }
                    },
                    imageModels = projectionCache.imageModels(state, preparedImageUi, copy) {
                        buildList {
                            addAll(
                                state.localImageModels
                                    .sortedByDescending { if (it.id == state.selectedLocalImageModelId) 1 else 0 }
                                    .mapNotNull { model ->
                                        val prepared = preparedImageUi[model.path] ?: return@mapNotNull null
                                        val imageCapabilities = prepared.capabilities ?: return@mapNotNull null
                                        val readiness = prepared.readiness
                                        val readinessLabel = prepared.label
                                        val imageDefaults = imageCapabilities.executionDefaults
                                        val mappedQwenWeightVariants = if (imageCapabilities.qwenWeightVariants.isEmpty()) {
                                            emptyList()
                                        } else {
                                            val modelBundleDir = model.bundleRoot
                                                ?.takeIf(String::isNotBlank)
                                                ?.let { java.io.File(it) }
                                                ?: java.io.File(model.path).parentFile
                                            val reuseRoots = ManagedImageComponentReuse.collectCandidateBundleRoots(
                                                models = state.localImageModels,
                                                excludeRoots = setOfNotNull(modelBundleDir)
                                            )
                                            imageCapabilities.qwenWeightVariants.map { option ->
                                                val spec = option.spec
                                                val canReuse = !option.installed &&
                                                    ManagedImageComponentReuse.hasReusableCandidate(
                                                        bundleRoots = reuseRoots,
                                                        expectedSizeBytes = spec.expectedSizeBytes,
                                                        expectedSha256 = spec.sha256
                                                    )
                                                com.muyuchat.feature.chat.ChatQwenWeightVariantChoice(
                                                    id = spec.id,
                                                    label = spec.label,
                                                    shortLabel = spec.shortLabel,
                                                    sizeBytes = spec.expectedSizeBytes,
                                                    installed = option.installed,
                                                    canReuseLocally = canReuse,
                                                    defaultSteps = spec.defaultSteps,
                                                    defaultCfgScale = spec.defaultCfgScale,
                                                    supportsNegativePrompt = spec.supportsNegativePrompt,
                                                    note = spec.note
                                                )
                                            }
                                        }
                                        ChatModelChoice(
                                            id = MainViewModel.LOCAL_IMAGE_MODEL_CHOICE_PREFIX + model.id,
                                            displayName = model.displayName,
                                            quant = if (readiness == null) copy.localImageBadge else readinessLabel,
                                            sizeBytes = model.sizeBytes,
                                            loaded = state.selectedImageBackend == ImageBackend.LOCAL && model.id == state.selectedLocalImageModelId,
                                            subtitle = if (readiness == null) {
                                                "${model.family.label} · ${model.runtime.label}"
                                            } else {
                                                "${model.family.label} · $readinessLabel"
                                            },
                                            cloud = false,
                                            supportedImageTaskModes = imageCapabilities.supportedTaskModes,
                                            supportsImageNegativePrompt = imageCapabilities.supportsNegativePrompt,
                                            supportsImageClipSkip = imageCapabilities.supportsClipSkip,
                                            supportsImageVaeTiling = imageCapabilities.supportsVaeTiling,
                                            supportsImageTextualInversion = imageCapabilities.supportsTextualInversion,
                                            supportedImageTextualInversionFormats =
                                                imageCapabilities.supportedTextualInversionFormats,
                                            supportsImageUltraFix = imageCapabilities.supportsUltraFix,
                                            supportsImageLora = imageCapabilities.supportsLora,
                                            isQwenImage21Gguf = imageCapabilities.isQwenImage21Gguf,
                                            isQwenImage21Dmd2 = imageCapabilities.isQwenImage21Dmd2,
                                            hasQwenDmd2EditComponents = imageCapabilities.hasQwenDmd2EditComponents,
                                            supportsImageConvRotWeight = imageCapabilities.supportsConvRotWeight,
                                            qwenWeightVariants = mappedQwenWeightVariants,
                                            supportsImageMultiReferenceEdit = imageCapabilities.supportsMultiReferenceEdit,
                                            supportsImageLivePreview = imageCapabilities.supportsLivePreview,
                                            imagePreviewMode = imageCapabilities.previewMode,
                                            imageDefaultPreviewInterval = imageCapabilities.defaultPreviewInterval,
                                            maxImageBatchCount = imageCapabilities.maxBatchCount,
                                            imageDefaultWidth = imageDefaults.width,
                                            imageDefaultHeight = imageDefaults.height,
                                            imageDefaultSteps = imageDefaults.steps,
                                            imageMinSteps = imageDefaults.minSteps,
                                            imageMaxSteps = imageDefaults.maxSteps,
                                            imageDefaultCfgScale = imageDefaults.cfgScale,
                                            imageMinCfgScale = imageDefaults.minCfgScale,
                                            imageMaxCfgScale = imageDefaults.maxCfgScale,
                                            imageDefaultSeed = imageDefaults.seed,
                                            imageDefaultSampler = imageDefaults.sampler,
                                            imageMinWidth = imageDefaults.minWidth,
                                            imageMaxWidth = imageDefaults.maxWidth,
                                            imageMinHeight = imageDefaults.minHeight,
                                            imageMaxHeight = imageDefaults.maxHeight,
                                            imageWidthMultiple = imageDefaults.widthMultiple,
                                            imageHeightMultiple = imageDefaults.heightMultiple,
                                            imageUltraFixMinWidth = imageDefaults.ultraFixMinWidth,
                                            imageUltraFixMaxWidth = imageDefaults.ultraFixMaxWidth,
                                            imageUltraFixMinHeight = imageDefaults.ultraFixMinHeight,
                                            imageUltraFixMaxHeight = imageDefaults.ultraFixMaxHeight,
                                            imageUltraFixWidthMultiple = imageDefaults.ultraFixWidthMultiple,
                                            imageUltraFixHeightMultiple = imageDefaults.ultraFixHeightMultiple,
                                            // A fixed graph tile only means something when this same
                                            // model advertises UltraFix support.  `ChatModelChoice`
                                            // enforces that as a hard contract and it is built during
                                            // Compose recomposition, so never hand it a self-contradictory
                                            // pair -- that aborted the whole UI instead of one row.
                                            imageUltraFixRequiredTileSize =
                                                if (imageCapabilities.supportsUltraFix) {
                                                    imageDefaults.ultraFixRequiredTileSize
                                                } else {
                                                    0
                                                },
                                            imageSupportedSamplers = imageDefaults.supportedSamplers,
                                            imageImg2ImgSupportedSamplers =
                                                imageDefaults.img2ImgSupportedSamplers
                                        )
                                    }
                            )
                            addAll(
                                state.cloudModels
                                    .filter { it.kind == CloudModelKind.IMAGE && it.configured }
                                    .sortedByDescending { it.updatedAt }
                                    .map { model ->
                                        val isSdWebUi = model.imageApiFormat == CloudImageApiFormat.SD_WEBUI
                                        if (isSdWebUi) {
                                            val (defaultWidth, defaultHeight) = parseSdWebUiChoiceDimensions(model.imageSize)
                                            ChatModelChoice(
                                                id = MainViewModel.CLOUD_IMAGE_MODEL_CHOICE_PREFIX + model.id,
                                                displayName = model.displayName.ifBlank {
                                                    model.modelName.ifBlank { model.protocolLabel }
                                                },
                                                quant = copy.cloudImageBadge,
                                                loaded = state.selectedImageBackend == ImageBackend.CLOUD && model.id == state.selectedCloudImageModelId,
                                                subtitle = model.protocolLabel,
                                                cloud = true,
                                                supportsCloudImageGenerationParameters = true,
                                                supportedImageTaskModes = setOf(
                                                    ImageGenerationUiTaskMode.TEXT_TO_IMAGE,
                                                    ImageGenerationUiTaskMode.IMG2IMG,
                                                    ImageGenerationUiTaskMode.INPAINT
                                                ),
                                                supportsImageNegativePrompt = true,
                                                supportsImageClipSkip = true,
                                                maxImageBatchCount = 8,
                                                imageDefaultWidth = defaultWidth,
                                                imageDefaultHeight = defaultHeight,
                                                imageMinWidth = 256,
                                                imageMaxWidth = 2_048,
                                                imageMinHeight = 256,
                                                imageMaxHeight = 2_048,
                                                imageWidthMultiple = 8,
                                                imageHeightMultiple = 8,
                                                imageDefaultSteps = 24,
                                                imageMinSteps = 1,
                                                imageMaxSteps = 150,
                                                imageDefaultCfgScale = 7.0,
                                                imageMinCfgScale = 1.0,
                                                imageMaxCfgScale = 30.0,
                                                imageDefaultSampler = "dpm++2m_karras",
                                                imageSupportedSamplers = SD_WEBUI_SUPPORTED_SAMPLERS,
                                                imageImg2ImgSupportedSamplers = SD_WEBUI_SUPPORTED_SAMPLERS
                                            )
                                        } else {
                                            ChatModelChoice(
                                                id = MainViewModel.CLOUD_IMAGE_MODEL_CHOICE_PREFIX + model.id,
                                                displayName = model.displayName.ifBlank {
                                                    model.modelName.ifBlank { model.protocolLabel }
                                                },
                                                quant = copy.cloudImageBadge,
                                                loaded = state.selectedImageBackend == ImageBackend.CLOUD && model.id == state.selectedCloudImageModelId,
                                                subtitle = model.protocolLabel,
                                                cloud = true
                                            )
                                        }
                                    }
                            )
                        }
                    },
                    existingImageModelIds = projectionCache.existingImageModelIds(state) {
                        existingImageModelIdsFor(state)
                    },
                    // B45/S2: selector rows are gated on preparedImageUi; until every local row is
                    // prepared, an empty dropdown must read as loading, never as "暂无本地生图模型".
                    imageModelsLoading = state.localImageModels.any { model -> preparedImageUi[model.path] == null },
                    assistants = projectionCache.assistants(state) { buildAssistantUiItems(state) },
                    worldBooks = projectionCache.worldBooks(state) { buildWorldBookUiItems(state) },
                    knowledgeBases = projectionCache.knowledgeBases(state) { buildKnowledgeBaseUiItems(state) },
                    statusMessage = state.statusMessage,
                    // 稳定信号：角色卡导入页按 outcome 分支，不解析 statusMessage 里的本地化文案。
                    assistantImportStatus = state.assistantImportStatus,
                    // 稳定信号：上下文库状态行的显示/配色只看 outcome，不匹配文案关键词。
                    contextLibraryStatus = state.contextLibraryStatus,
                    selectedAssistantId = state.selectedAssistantId,
                    generationHistoryInputUris = generationHistoryInputUris,
                    images = projectionCache.images(state, imageGenerationHistoryById, timestampLocale) {
                        projectImageAssetItems(state, imageGenerationHistoryById, timestampLocale)
                    },
                    imageLibraryBackup = imageLibraryBackupUiState(state),
                    imageLoras = projectionCache.imageLoras(state) { buildImageLoraUiItems(state) },
                    imageLoraImporting = state.localImageLoraImporting,
                    imageLoraMessage = state.localImageLoraMessage,
                    // 稳定信号：面板只按 kind 决定错误色，不再对句子做 contains「失败/无效」。
                    imageLoraMessageKind = state.localImageLoraMessageKind,
                    imageTextualInversions = projectionCache.textualInversions(state) {
                        buildImageTextualInversionUiItems(state)
                    },
                    imageTextualInversionImporting = state.localImageTextualInversionLoading ||
                        state.localImageTextualInversionImporting,
                    imageTextualInversionMessage = state.localImageTextualInversionMessage,
                    // 稳定信号：同上，错误色由生产端写入的 kind 决定。
                    imageTextualInversionMessageKind = state.localImageTextualInversionMessageKind,
                    imageUpscalers = projectionCache.upscalers(state) { buildImageUpscalerUiItems(state) },
                    selectedImageUpscalerId = state.selectedLocalImageUpscalerId,
                    imageUpscalerImporting = state.localImageUpscalerImporting,
                    imageUpscalerMessage = state.localImageUpscalerMessage,
                    imageUpscaleJob = state.imageUpscaleJob?.let { job ->
                        ImageUpscaleUiJob(
                            id = job.id,
                            sourceImageId = job.spec.sourceImageSnapshot.id,
                            upscalerId = job.spec.upscalerSnapshot.id,
                            upscalerName = job.spec.upscalerSnapshot.name,
                            targetScale = job.spec.targetScale,
                            statusLabel = job.status.label,
                            running = !job.status.terminal,
                            failed = job.status.failed,
                            terminal = job.status.terminal,
                            resultImageAssetId = job.resultImageAssetId,
                            message = job.message,
                            step = job.step,
                            totalSteps = job.totalSteps
                        )
                    },
                    deferGenerationImageGrantRelease = state.deferGenerationImageGrantRelease,
                    files = projectionCache.files(state, timestampLocale) {
                        buildFileAssetUiItems(state, timestampLocale)
                    },
                    imageJobs = projectionCache.imageJobs(state) { buildImageGenerationUiJobs(state) },
                    activeConversationId = state.activeChatSessionId,
                    conversationReadOnly = activeChatSession?.let { session ->
                        session.mixedAssistantHistory || session.assistantId == null ||
                            session.assistantSnapshot?.assistantId != session.assistantId ||
                            state.assistants.none { it.id == session.assistantId }
                    } ?: false,
                    input = state.input,
                    isGenerating = state.isGenerating,
                    generationPhase = state.generationPhase,
                    generationTokenProgress = state.generationTokenProgress,
                    generationPersistProgress = state.generationPersistProgress,
                    generationStats = state.generationStats,
                    promptContextUsage = state.promptContextUsage,
                    contextCompressionThresholdPercent = state.contextCompressionThresholdPercent,
                    contextCompressionPending = state.contextCompressionPending,
                    contextSummaryModelSelection = state.contextSummaryModelSelection,
                    contextSummaryModels = contextSummaryProjection.models,
                    contextSummaryHistory = contextSummaryProjection.history,
                    canUndoContextSummary = contextSummaryProjection.canUndo,
                    selectedModelId = if (state.selectedChatBackend == ChatBackend.CLOUD) {
                        state.selectedCloudChatModelId?.let { MainViewModel.CLOUD_MODEL_CHOICE_PREFIX + it }
                    } else {
                        state.loadedModelId
                    },
                    selectedModelName = if (state.selectedChatBackend == ChatBackend.CLOUD) {
                        state.cloudModels.firstOrNull { it.id == state.selectedCloudChatModelId }?.modelName
                    } else {
                        state.loadedModelName
                    },
                    selectedModelIsCloud = state.selectedChatBackend == ChatBackend.CLOUD,
                    selectedModelRuntimeLabel = if (state.selectedChatBackend == ChatBackend.CLOUD) {
                        state.cloudModels.firstOrNull { it.id == state.selectedCloudChatModelId }?.apiFormat?.label
                    } else {
                        state.localChatRuntimeLabel()
                    },
                    selectedImageModelId = if (state.selectedImageBackend == ImageBackend.CLOUD) {
                        state.selectedCloudImageModelId?.let { MainViewModel.CLOUD_IMAGE_MODEL_CHOICE_PREFIX + it }
                    } else {
                        state.selectedLocalImageModelId?.let { MainViewModel.LOCAL_IMAGE_MODEL_CHOICE_PREFIX + it }
                    },
                    selectedImageModelName = if (state.selectedImageBackend == ImageBackend.CLOUD) {
                        state.cloudModels.firstOrNull { it.id == state.selectedCloudImageModelId && it.kind == CloudModelKind.IMAGE }?.modelName
                    } else {
                        state.localImageModels.firstOrNull { it.id == state.selectedLocalImageModelId }?.displayName
                    },
                    selectedImageModelIsCloud = state.selectedImageBackend == ImageBackend.CLOUD,
                    assistantImageToolAvailable = assistantImageToolPermission.available,
                    assistantImageToolUnavailableReason = assistantImageToolPermission.unavailableReason,
                    assistantImageToolAutoApproval = assistantImageToolPermission.autoApproval,
                    assistantImageToolCanChange = assistantImageToolPermission.canChange,
                    stats = state.stats,
                    apiEnabled = state.apiEnabled,
                    restEnabled = state.restEnabled,
                    generationParams = state.params,
                    modelGenerationPreset = modelGenerationPreset(),
                    reasoningMode = state.params.reasoningMode,
                    webSearchEnabled = state.webSearchConfig.enabled,
                    webSearchConfigured = state.webSearchConfig.realSearchConfigured,
                    webSearchEnabledForTurn = state.webSearchConfig.enabled &&
                        (state.webSearchTurnMode == WebSearchTurnMode.ON ||
                            (state.webSearchTurnMode == WebSearchTurnMode.FOLLOW &&
                                state.selectedAssistant()?.webSearchEnabled == true)),
                    webSearchStatusMessage = state.webSearchStatusMessage,
                    webSearchTurnModeLabel = state.toWebSearchTurnModeLabel(),
                    webSearchResearchMode = (state.webSearchResearchModeOverride ?: state.webSearchConfig.researchMode).name,
                    agentModeEnabled = state.agentModeEnabled,
                    webSearchResearchModeLabel = (state.webSearchResearchModeOverride ?: state.webSearchConfig.researchMode).label,
                    webSearchResearchOverridden = state.webSearchResearchModeOverride != null,
                    // 稳定信号：分支判据不再读 provider 显示名（本地化文案），
                    // 见 ChatComposerActionMenuViews 的「协议自检 / 智能 / 始终」分支。
                    webSearchIsPublicCheckSource = state.webSearchConfig.isPublicCheckSource,
                    webSearchTriggerMode = when (state.webSearchConfig.triggerMode) {
                        WebSearchTriggerMode.MANUAL -> ChatWebSearchTriggerMode.MANUAL
                        WebSearchTriggerMode.SMART -> ChatWebSearchTriggerMode.SMART
                        WebSearchTriggerMode.ALWAYS -> ChatWebSearchTriggerMode.ALWAYS
                    },
                    webSearchProviderLabel = buildString {
                        if (state.webSearchConfig.realSearchConfigured) {
                            append(state.webSearchConfig.realSearchProviderLabel.ifBlank { state.webSearchConfig.providerLabel })
                            append(" · ")
                            append(state.webSearchConfig.triggerMode.label)
                        } else if (state.webSearchConfig.isPublicCheckSource) {
                            append(copy.searchProtocolCheckSource)
                        } else if (state.webSearchConfig.enabled) {
                            append(copy.searchDirectReadPrefix)
                            append(state.webSearchConfig.triggerMode.label)
                        } else {
                            append(state.webSearchConfig.providerLabel)
                        }
                    },
                    visionCapabilityLabel = chatVisionCapability.label,
                    visionCapabilityDetail = chatVisionCapability.detail,
                    visionCapabilityReady = chatVisionCapability.ready,
                    richBlocksEnabled = state.richBlocksEnabled
    )
}


/**
 * P02f：图片库行映射（逐字段与拆分前一致）。缓存键由 `ChatUiProjectionCache.images` 按
 * `images + generationHistoryById + locale/timezone` 管理；本函数只在 miss 时执行。
 */
private fun projectImageAssetItems(
    state: MainUiState,
    imageGenerationHistoryById: Map<String, ImageGenerationHistoryMetadata?>,
    timestampLocale: java.util.Locale
): List<ImageAssetUiItem> {
    val imageCreatedAtFormatter = java.text.SimpleDateFormat("MM-dd HH:mm", timestampLocale)
    return state.images.map { image ->
        val generation = imageGenerationHistoryById[image.id]
        val sourceGeneration = generation?.takeIf { it.sourceGenerationAvailable }
        val executionFacets = sourceGeneration?.executionFacets()
        ImageAssetUiItem(
            id = image.id,
            name = image.name,
            uriString = image.uriString,
            source = image.source,
            prompt = image.prompt,
            createdAtText = imageCreatedAtFormatter.format(java.util.Date(image.createdAt)),
            createdAtMillis = image.createdAt,
            sizeText = formatAssetBytes(image.sizeBytes),
            width = image.width,
            height = image.height,
            sizeBytes = image.sizeBytes,
            upscaleTargetScale = generation?.upscaleHistory?.lastOrNull()?.targetScale,
            generationDetails = generation?.displayDetails().orEmpty(),
            generationPrompt = sourceGeneration?.requestPrompt.orEmpty(),
            generationModelId = sourceGeneration?.modelId.orEmpty(),
            generationModelName = sourceGeneration?.modelName.orEmpty(),
            generationTaskMode = sourceGeneration?.inputDraft?.taskMode?.wireName.orEmpty(),
            generationOperation = sourceGeneration?.operationFacet()?.wireName.orEmpty(),
            generationSampler = sourceGeneration?.options?.sampleMethod.orEmpty(),
            generationRuntime = executionFacets?.runtimeLabel.orEmpty(),
            generationDevice = executionFacets?.deviceLabel.orEmpty(),
            parameterShareJson = sourceGeneration?.toShareJson().orEmpty(),
            generationPreset = sourceGeneration?.let { metadata ->
                ImageGenerationUiPreset(
                    prompt = metadata.requestPrompt,
                    taskMode = ImageGenerationUiTaskMode.entries.firstOrNull { mode ->
                        mode.wireName == metadata.inputDraft.taskMode.wireName
                    },
                    negativePrompt = metadata.options.negativePrompt,
                    width = metadata.options.width,
                    height = metadata.options.height,
                    steps = metadata.options.steps,
                    cfgScale = metadata.options.cfgScale,
                    seed = metadata.options.seed,
                    sampleMethod = metadata.options.sampleMethod,
                    clipSkip = metadata.options.clipSkip,
                    batchCount = metadata.options.batchCount,
                    vaeTileSize = metadata.options.vaeTiling?.tileSize,
                    vaeTileOverlap = metadata.options.vaeTiling?.overlap,
                    loras = metadata.loras.map { selection ->
                        ImageGenerationUiLoraSelection(
                            id = selection.id,
                            multiplier = selection.multiplier
                        )
                    },
                    textualInversionIds = metadata.options.textualInversionIds,
                    strength = metadata.inputDraft.strength,
                    controlStrength = metadata.inputDraft.controlStrength,
                    ultraFix = metadata.options.ultraFix?.let { ultraFix ->
                        com.muyuchat.feature.chat.ImageGenerationUiUltraFixOptions(
                            targetWidth = ultraFix.targetWidth,
                            targetHeight = ultraFix.targetHeight,
                            strength = ultraFix.strength,
                            inversionSteps = ultraFix.inversionSteps,
                            refinementSteps = ultraFix.refinementSteps,
                            tileSize = ultraFix.tileSize,
                            overlap = ultraFix.overlap
                        )
                    }
                )
            },
            favorite = image.favorite,
            canRecreate = sourceGeneration?.canRecreate() == true
        )
    }
}

private val SD_WEBUI_SUPPORTED_SAMPLERS = listOf(
    "euler_a",
    "euler",
    "dpm++2m_karras",
    "dpm++2m",
    "dpm++2mv2",
    "dpm++2s_a",
    "ddim",
    "uni_pc",
    "lcm",
    "heun"
)

private val SD_WEBUI_CHOICE_SIZE_PATTERN = Regex("""(\d{2,4})\s*[x*]\s*(\d{2,4})""", RegexOption.IGNORE_CASE)

internal fun parseSdWebUiChoiceDimensions(rawSize: String): Pair<Int, Int> {
    val cleaned = rawSize.trim()
    val raw = when (cleaned.lowercase()) {
        "16:9" -> 1_024 to 576
        "9:16" -> 576 to 1_024
        "1:1" -> 512 to 512
        else -> {
            val match = SD_WEBUI_CHOICE_SIZE_PATTERN.matchEntire(cleaned)
            if (match != null) {
                match.groupValues[1].toInt() to match.groupValues[2].toInt()
            } else {
                512 to 512
            }
        }
    }
    val width = (raw.first.coerceIn(256, 2_048) / 8) * 8
    val height = (raw.second.coerceIn(256, 2_048) / 8) * 8
    return width to height
}
