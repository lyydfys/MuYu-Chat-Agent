package com.muyuchat.feature.video.workspace

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.muyuchat.core.video.contract.CloudVideoExecutionResult
import com.muyuchat.core.video.contract.CloudVideoMode
import com.muyuchat.core.video.contract.CloudVideoPort
import com.muyuchat.core.video.contract.CloudVideoRequest
import com.muyuchat.core.video.contract.MiniMaxH3AssetPort
import com.muyuchat.core.video.contract.MiniMaxH3AssetState
import com.muyuchat.core.video.contract.VideoDagPlanResult
import com.muyuchat.core.video.contract.VideoDagPlanner
import com.muyuchat.core.video.contract.VideoDeleteResult
import com.muyuchat.core.video.contract.VideoExecutionTarget
import com.muyuchat.core.video.contract.VideoErrorCode
import com.muyuchat.core.video.contract.VideoImportPort
import com.muyuchat.core.video.contract.VideoImportPreview
import com.muyuchat.core.video.contract.VideoImportSaveResult
import com.muyuchat.core.video.contract.VideoInputBinding
import com.muyuchat.core.video.contract.VideoLocalBackend
import com.muyuchat.core.video.contract.VideoLocalEngine
import com.muyuchat.core.video.contract.VideoLoraBinding
import com.muyuchat.core.video.contract.VideoLoraEntry
import com.muyuchat.core.video.contract.VideoLoraFamily
import com.muyuchat.core.video.contract.VideoLoraSelection
import com.muyuchat.core.video.contract.VideoLoraSelectionCodec
import com.muyuchat.core.video.contract.VideoMediaAssetId
import com.muyuchat.core.video.contract.VideoMediaProjection
import com.muyuchat.core.video.contract.VideoModelAssetPort
import com.muyuchat.core.video.contract.VideoModelAssetState
import com.muyuchat.core.video.contract.VideoI2vHandoff
import com.muyuchat.core.video.contract.VideoI2vHandoffPort
import com.muyuchat.core.video.contract.VideoNodeTypeId
import com.muyuchat.core.video.contract.VideoNodeValue
import com.muyuchat.core.video.contract.VideoPortKind
import com.muyuchat.core.video.contract.VideoPromptExpandResult
import com.muyuchat.core.video.contract.VideoPromptExpanderPort
import com.muyuchat.core.video.contract.VideoRecentImage
import com.muyuchat.core.video.contract.VideoRecentImagesPort
import com.muyuchat.core.video.contract.VideoRemoteCapabilities
import com.muyuchat.core.video.contract.VideoRemoteEndpointBinding
import com.muyuchat.core.video.contract.VideoRemoteProbePort
import com.muyuchat.core.video.contract.VideoRemoteProbeResult
import com.muyuchat.core.video.contract.VideoRevisionId
import com.muyuchat.core.video.contract.VideoRevisionResult
import com.muyuchat.core.video.contract.VideoRifeAssetPort
import com.muyuchat.core.video.contract.VideoRifeAssetState
import com.muyuchat.core.video.contract.VideoWorkflowCanon
import com.muyuchat.core.video.contract.VideoRunId
import com.muyuchat.core.video.contract.VideoRunProjection
import com.muyuchat.core.video.contract.VideoRunState
import com.muyuchat.core.video.contract.VideoSubmitCommand
import com.muyuchat.core.video.contract.VideoSubmitResult
import com.muyuchat.core.video.contract.VideoWorkflowDocument
import com.muyuchat.core.video.contract.VideoWorkflowPort
import com.muyuchat.feature.video.workspace.editor.VideoDraftCodec
import com.muyuchat.feature.video.workspace.editor.VideoGraphEditorState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Page-state holder of the video workspace (proposal §9). It owns editing and view state plus the
 * read-only projections the page renders: the draft graph (via [VideoGraphEditorState]), the
 * selected node, the run list/active run, the published media library and the workflow import
 * session. Execution is never started here — [port] and [importPort] are the single typed
 * entries (null = not wired yet, reported honestly) and every intent is forwarded verbatim.
 *
 * The port is the process-level owner: this VM only collects its flows. Leaving the page cancels
 * nothing owned by the port; re-entering reuses the same owner and gets the same projections.
 * The draft survives rotation/process death through [SavedStateHandle] (compact codec).
 */
class VideoWorkspaceViewModel(
    private val savedState: SavedStateHandle,
    private val port: VideoWorkflowPort?,
    private val importPort: VideoImportPort?,
    private val remotePort: VideoRemoteProbePort?,
    private val modelAssetPort: VideoModelAssetPort? = null,
    /**
     * Persisted experimental-backend switch. `null` means the composition root did not wire a
     * preference store: the page still works and the switch starts enabled, it just cannot
     * remember a user choice.
     */
    private val enginePreference: VideoExperimentalEnginePreference? = null,
    /**
     * Resolves the installed Turbo distillation LoRA for the external engine. `null` (or an empty
     * result) means the asset is not installed: the run then executes without it rather than
     * inventing a recipe the device cannot back.
     */
    private val turboLoraPathProvider: (() -> String?)? = null,
    /**
     * Reports whether the optional RIFE ONNX frame-interpolation weights are installed on disk.
     * `null` means the composition root did not wire a probe (treated as unavailable honestly).
     */
    private val rifeModelInstalledProvider: (() -> Boolean)? = null,
    private val rifeAssetPort: VideoRifeAssetPort? = null,
    private val miniMaxH3AssetPort: MiniMaxH3AssetPort? = null,
    private val miniMaxH3LoraPathProvider: ((String) -> String?)? = null,
    /**
     * Durable draft backing store. `null` keeps the old behaviour (saved-state only), so callers
     * that do not wire it still compile and work.
     */
    private val draftStore: VideoDraftStore? = null,
    /**
     * Optional prompt expansion port reusing MCA's existing chat LLM runtime.
     * `null` means unwired; the UI reports unavailability honestly without fabricating output.
     */
    private val promptExpander: VideoPromptExpanderPort? = null,
    /** Read-only port exposing recent local generated images for I2V quick-pick. */
    private val recentImagesPort: VideoRecentImagesPort? = null,
    /** One-shot handoff port for T2I → I2V direct jump. */
    private val i2vHandoffPort: VideoI2vHandoffPort? = null,
    /** Multi-provider async Cloud Video API port (explicit user selection only). */
    private val cloudVideoPort: CloudVideoPort? = null,
) : ViewModel() {

    enum class TemplateMode { TEXT_TO_VIDEO, IMAGE_TO_VIDEO }

    enum class ViewMode { SIMPLIFIED, ADVANCED }

    enum class AdvancedSubTab { PARAMS, WORKFLOW }

    enum class ExecutionEngineMode { LOCAL, CLOUD }

    enum class RecentImageSelectionOutcome {
        IMAGE_ONLY,
        IMAGE_AND_PROMPT,
        IMAGE_PRESERVED_EXISTING_PROMPT,
    }

    data class EditorSnapshot(
        val documentJson: String,
        val canUndo: Boolean,
        val canRedo: Boolean,
    )

    /**
     * Initialize before the editor: a missing or unreadable draft needs the engine default
     * to select the first sampler. Restored documents retain their saved sampler.
     */
    private val _externalEngineEnabled =
        MutableStateFlow(enginePreference?.isExternalEngineEnabled() ?: true)
    val externalEngineEnabled: StateFlow<Boolean> = _externalEngineEnabled.asStateFlow()

    private val editor = VideoGraphEditorState(
        initialDocument = restoreDraft() ?: defaultWorkspaceTemplate(),
    )

    private fun defaultWorkspaceTemplate(): VideoWorkflowDocument {
        val base = VideoWorkflowTemplates.textToVideoTemplate()
        val defaultSampler = if (_externalEngineEnabled.value) {
            VideoSamplerPreset.LCM.samplerId
        } else {
            VideoSamplerPreset.EULER.samplerId
        }
        return base.copy(
            nodes = base.nodes.map { node ->
                if (node.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId) {
                    node.copy(params = node.params + ("sampler" to VideoNodeValue.TextValue(defaultSampler)))
                } else {
                    node
                }
            },
        )
    }

    private val _nodeTargetOverrides = MutableStateFlow<Map<String, VideoExecutionTarget>>(emptyMap())
    val nodeTargetOverrides: StateFlow<Map<String, VideoExecutionTarget>> = _nodeTargetOverrides.asStateFlow()

    private val _mode = MutableStateFlow(TemplateMode.TEXT_TO_VIDEO)
    val mode: StateFlow<TemplateMode> = _mode.asStateFlow()

    private val _viewMode = MutableStateFlow(ViewMode.SIMPLIFIED)
    val viewMode: StateFlow<ViewMode> = _viewMode.asStateFlow()

    private val _advancedSubTab = MutableStateFlow(AdvancedSubTab.PARAMS)
    val advancedSubTab: StateFlow<AdvancedSubTab> = _advancedSubTab.asStateFlow()

    fun setAdvancedSubTab(tab: AdvancedSubTab) {
        _advancedSubTab.value = tab
    }

    private val _selectedNodeId = MutableStateFlow<String?>(null)
    val selectedNodeId: StateFlow<String?> = _selectedNodeId.asStateFlow()

    private val _lastConnectRejection = MutableStateFlow<String?>(null)
    val lastConnectRejection: StateFlow<String?> = _lastConnectRejection.asStateFlow()

    /** User-selected local image for image-to-video; a content URI or readable local path. */
    private val _inputImageUri = MutableStateFlow(savedState.get<String>(KEY_INPUT_IMAGE))
    val inputImageUri: StateFlow<String?> = _inputImageUri.asStateFlow()

    private val _recentImages = MutableStateFlow<List<VideoRecentImage>>(emptyList())
    val recentImages: StateFlow<List<VideoRecentImage>> = _recentImages.asStateFlow()

    val recentImagesWired: Boolean get() = recentImagesPort != null

    /** Read-only run projections, newest first, exactly as the owner publishes them. */
    private val _runs = MutableStateFlow<List<VideoRunProjection>>(emptyList())
    val runs: StateFlow<List<VideoRunProjection>> = _runs.asStateFlow()

    private val _runsError = MutableStateFlow<String?>(null)
    val runsError: StateFlow<String?> = _runsError.asStateFlow()

    /** Verbatim rejection of an explicit retry intent; null while no retry is pending. */
    private val _retryNotice = MutableStateFlow<String?>(null)
    val retryNotice: StateFlow<String?> = _retryNotice.asStateFlow()

    private val _lastSubmittedRunId = MutableStateFlow<VideoRunId?>(null)

    /**
     * The run the page highlights: the most recent submit while it is still visible, otherwise
     * the newest projection. Null until the owner publishes a run.
     */
    private val _activeRun = MutableStateFlow<VideoRunProjection?>(null)
    val activeRun: StateFlow<VideoRunProjection?> = _activeRun.asStateFlow()

    /** Published media library, owned by the port; deletion never edits this list locally. */
    private val _media = MutableStateFlow<List<VideoMediaProjection>>(emptyList())
    val media: StateFlow<List<VideoMediaProjection>> = _media.asStateFlow()

    private val _mediaLoaded = MutableStateFlow(false)
    val mediaLoaded: StateFlow<Boolean> = _mediaLoaded.asStateFlow()

    private val _mediaError = MutableStateFlow<String?>(null)
    val mediaError: StateFlow<String?> = _mediaError.asStateFlow()

    private val _importState = MutableStateFlow<ImportUiState>(ImportUiState.Idle)
    val importState: StateFlow<ImportUiState> = _importState.asStateFlow()

    private val _remoteState = MutableStateFlow<RemoteUiState>(RemoteUiState.Idle)
    val remoteState: StateFlow<RemoteUiState> = _remoteState.asStateFlow()

    /** Process-owned model asset state; null until the port publishes or when unwired. */
    private val _modelAssets = MutableStateFlow<VideoModelAssetState?>(null)
    val modelAssets: StateFlow<VideoModelAssetState?> = _modelAssets.asStateFlow()

    /** Process-owned optional RIFE model download state; null when no port is wired. */
    private val _rifeAssets = MutableStateFlow<VideoRifeAssetState?>(null)
    val rifeAssets: StateFlow<VideoRifeAssetState?> = _rifeAssets.asStateFlow()

    /** Process-owned optional MiniMax-H3 asset pack state; null when unwired. */
    private val _miniMaxH3Assets = MutableStateFlow<MiniMaxH3AssetState?>(null)
    val miniMaxH3Assets: StateFlow<MiniMaxH3AssetState?> = _miniMaxH3Assets.asStateFlow()

    private val _videoModelFamily =
        MutableStateFlow(enginePreference?.videoModelFamily() ?: "wan22")
    val videoModelFamily: StateFlow<String> = _videoModelFamily.asStateFlow()

    private val _miniMaxH3Recipe =
        MutableStateFlow(enginePreference?.miniMaxH3Recipe() ?: "turbo_4step_r64")
    val miniMaxH3Recipe: StateFlow<String> = _miniMaxH3Recipe.asStateFlow()

    private val _miniMaxH3VaeMode =
        MutableStateFlow(enginePreference?.miniMaxH3VaeMode() ?: "stock_36l")
    val miniMaxH3VaeMode: StateFlow<String> = _miniMaxH3VaeMode.asStateFlow()

    private val _miniMaxH3VaeBackend =
        MutableStateFlow(enginePreference?.miniMaxH3VaeBackend() ?: "htp")
    val miniMaxH3VaeBackend: StateFlow<String> = _miniMaxH3VaeBackend.asStateFlow()

    private val _miniMaxH3AudioEnabled =
        MutableStateFlow(enginePreference?.miniMaxH3AudioEnabled() ?: true)
    val miniMaxH3AudioEnabled: StateFlow<Boolean> = _miniMaxH3AudioEnabled.asStateFlow()

    private val _miniMaxH3Width =
        MutableStateFlow(enginePreference?.miniMaxH3Width() ?: 480)
    val miniMaxH3Width: StateFlow<Int> = _miniMaxH3Width.asStateFlow()

    private val _miniMaxH3Height =
        MutableStateFlow(enginePreference?.miniMaxH3Height() ?: 288)
    val miniMaxH3Height: StateFlow<Int> = _miniMaxH3Height.asStateFlow()

    private val _miniMaxH3Frames =
        MutableStateFlow(enginePreference?.miniMaxH3Frames() ?: 22)
    val miniMaxH3Frames: StateFlow<Int> = _miniMaxH3Frames.asStateFlow()

    private val _wan22DitQuant =
        MutableStateFlow(enginePreference?.wan22DitQuant() ?: "q4_0")
    val wan22DitQuant: StateFlow<String> = _wan22DitQuant.asStateFlow()

    private val _videoPostEnhanceEnabled =
        MutableStateFlow(enginePreference?.videoPostEnhanceEnabled() ?: true)
    val videoPostEnhanceEnabled: StateFlow<Boolean> = _videoPostEnhanceEnabled.asStateFlow()

    private val _preferHevcEncoding =
        MutableStateFlow(enginePreference?.preferHevcEncoding() ?: false)
    val preferHevcEncoding: StateFlow<Boolean> = _preferHevcEncoding.asStateFlow()

    private val _miniMaxH3DitMode =
        MutableStateFlow(enginePreference?.miniMaxH3DitMode() ?: "q2_k_xl")
    val miniMaxH3DitMode: StateFlow<String> = _miniMaxH3DitMode.asStateFlow()

    private val _miniMaxH3UpscaleMode =
        MutableStateFlow(enginePreference?.miniMaxH3UpscaleMode() ?: "off")
    val miniMaxH3UpscaleMode: StateFlow<String> = _miniMaxH3UpscaleMode.asStateFlow()

    private val _miniMaxH3StyleLoras =
        MutableStateFlow(enginePreference?.miniMaxH3StyleLoras().orEmpty())
    val miniMaxH3StyleLoras: StateFlow<Set<String>> = _miniMaxH3StyleLoras.asStateFlow()

    private val _miniMaxH3FaceRestoreEnabled =
        MutableStateFlow(enginePreference?.miniMaxH3FaceRestoreEnabled() ?: false)
    val miniMaxH3FaceRestoreEnabled: StateFlow<Boolean> = _miniMaxH3FaceRestoreEnabled.asStateFlow()

    private val _miniMaxH3EndImageUri =
        MutableStateFlow(enginePreference?.miniMaxH3EndImageUri())
    val miniMaxH3EndImageUri: StateFlow<String?> = _miniMaxH3EndImageUri.asStateFlow()

    private val _miniMaxH3LongRunConfirmDismissed =
        MutableStateFlow(enginePreference?.miniMaxH3LongRunConfirmDismissed() ?: false)
    val miniMaxH3LongRunConfirmDismissed: StateFlow<Boolean> = _miniMaxH3LongRunConfirmDismissed.asStateFlow()

    private val _customLoraSelections = MutableStateFlow(
        com.muyuchat.core.video.contract.VideoLoraSelectionCodec.decode(enginePreference?.customLoraSelections()),
    )
    val customLoraSelections: StateFlow<List<com.muyuchat.core.video.contract.VideoLoraSelection>> =
        _customLoraSelections.asStateFlow()

    private val _loraCatalog = MutableStateFlow<List<com.muyuchat.core.video.contract.VideoLoraEntry>>(emptyList())
    val loraCatalog: StateFlow<List<com.muyuchat.core.video.contract.VideoLoraEntry>> = _loraCatalog.asStateFlow()

    fun updateLoraCatalog(entries: List<com.muyuchat.core.video.contract.VideoLoraEntry>) {
        _loraCatalog.value = entries
    }

    fun toggleCustomLora(id: String, defaultWeight: Double = 0.75) {
        val current = _customLoraSelections.value
        val existing = current.firstOrNull { it.id == id }
        val next = if (existing == null) {
            current + com.muyuchat.core.video.contract.VideoLoraSelection(
                id = id,
                weight = defaultWeight.coerceIn(0.0, 1.5),
                enabled = true,
            )
        } else {
            current.map { if (it.id == id) it.copy(enabled = !it.enabled) else it }
        }
        _customLoraSelections.value = next
        enginePreference?.setCustomLoraSelections(com.muyuchat.core.video.contract.VideoLoraSelectionCodec.encode(next))
    }

    fun setCustomLoraWeight(id: String, weight: Double) {
        val clamped = if (weight.isFinite()) weight.coerceIn(0.0, 1.5) else 0.75
        val current = _customLoraSelections.value
        val next = if (current.any { it.id == id }) {
            current.map { if (it.id == id) it.copy(weight = clamped, enabled = clamped > 0.0) else it }
        } else {
            current + com.muyuchat.core.video.contract.VideoLoraSelection(
                id = id,
                weight = clamped,
                enabled = clamped > 0.0,
            )
        }
        _customLoraSelections.value = next
        enginePreference?.setCustomLoraSelections(com.muyuchat.core.video.contract.VideoLoraSelectionCodec.encode(next))
    }

    fun removeCustomLoraSelection(id: String) {
        val next = _customLoraSelections.value.filterNot { it.id == id }
        _customLoraSelections.value = next
        enginePreference?.setCustomLoraSelections(com.muyuchat.core.video.contract.VideoLoraSelectionCodec.encode(next))
    }

    fun setMiniMaxH3FaceRestoreEnabled(enabled: Boolean) {
        _miniMaxH3FaceRestoreEnabled.value = enabled
        enginePreference?.setMiniMaxH3FaceRestoreEnabled(enabled)
    }

    fun setMiniMaxH3EndImageUri(uri: String?) {
        val cleaned = uri?.takeIf { it.isNotBlank() }
        _miniMaxH3EndImageUri.value = cleaned
        enginePreference?.setMiniMaxH3EndImageUri(cleaned)
    }

    fun setMiniMaxH3LongRunConfirmDismissed(dismissed: Boolean) {
        _miniMaxH3LongRunConfirmDismissed.value = dismissed
        enginePreference?.setMiniMaxH3LongRunConfirmDismissed(dismissed)
    }

    fun deleteOptionalMiniMaxH3Component(componentId: String): Boolean =
        miniMaxH3AssetPort?.deleteOptionalComponent(componentId) ?: false

    fun toggleMiniMaxH3StyleLora(styleId: String) {
        if (styleId !in com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds.DEFAULT_WEIGHTS) return
        val next = _miniMaxH3StyleLoras.value.let { current ->
            if (styleId in current) current - styleId else current + styleId
        }
        _miniMaxH3StyleLoras.value = next
        enginePreference?.setMiniMaxH3StyleLoras(next)
    }

    /** Full Wan VAE decode (~30-40 min per 480p clip) instead of the TAE head (~6 min). Default off for speed. */
    private val _fullVaeDecode =
        MutableStateFlow(enginePreference?.isFullVaeEnabled() ?: false)
    val fullVaeDecode: StateFlow<Boolean> = _fullVaeDecode.asStateFlow()

    /** Post-decode RIFE frame interpolation multiplier (`1` = off, `2` = 2x, `3` = 3x). */
    private val _interpolationFactor =
        MutableStateFlow(enginePreference?.frameInterpolationFactor()?.let { if (it == 2 || it == 3) it else 1 } ?: 1)
    val interpolationFactor: StateFlow<Int> = _interpolationFactor.asStateFlow()

    /** Text-encoder backend (`auto` = OpenCL preferred with CPU fallback, or explicit `cpu`). */
    private val _teBackend =
        MutableStateFlow(enginePreference?.teBackend() ?: "auto")
    val teBackend: StateFlow<String> = _teBackend.asStateFlow()

    /** SHA-256 hashes of prompts confirmed completed on external engine (likely warm in 0018 cache). */
    private val _cachedPromptHashes =
        MutableStateFlow(enginePreference?.cachedPromptSha256s().orEmpty())
    val cachedPromptHashes: StateFlow<Set<String>> = _cachedPromptHashes.asStateFlow()

    /** Tracks external-engine prompts submitted per run until UMT5 finishes (avoids false cache hits). */
    private val pendingCachePromptByRun = mutableMapOf<VideoRunId, String>()

    /** Records a prompt SHA-256 as likely warm in the device-local UMT5 embedding cache. */
    private fun markPromptCached(prompt: String) {
        if (prompt.isBlank()) return
        val sha = sha256Hex(prompt)
        enginePreference?.markPromptCached(sha)
        _cachedPromptHashes.value = _cachedPromptHashes.value + sha
    }

    fun isPromptLikelyCached(prompt: String): Boolean =
        prompt.isNotBlank() && sha256Hex(prompt) in _cachedPromptHashes.value

    private fun sha256Hex(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    val remoteWired: Boolean get() = remotePort != null

    val modelAssetsWired: Boolean get() = modelAssetPort != null

    val promptExpanderWired: Boolean get() = promptExpander != null

    private val _promptExpanding = MutableStateFlow(false)
    val promptExpanding: StateFlow<Boolean> = _promptExpanding.asStateFlow()

    private var runsJob: Job? = null
    private var mediaJob: Job? = null
    private var importJob: Job? = null

    val executionWired: Boolean get() = port != null

    val importWired: Boolean get() = importPort != null

    init {
        persistDraft()
        if (port == null) {
            _mediaLoaded.value = true
            _mediaError.value = "视频媒体库尚未接入：当前没有可读取的媒体端口"
        } else {
            startRunsObservation()
            startMediaObservation()
        }
        if (modelAssetPort != null) {
            viewModelScope.launch {
                modelAssetPort.observe().collect { _modelAssets.value = it }
            }
            modelAssetPort.refresh()
        }
        if (rifeAssetPort != null) {
            viewModelScope.launch {
                rifeAssetPort.observe().collect { _rifeAssets.value = it }
            }
            rifeAssetPort.refresh()
        }
        if (miniMaxH3AssetPort != null) {
            viewModelScope.launch {
                miniMaxH3AssetPort.observe().collect { _miniMaxH3Assets.value = it }
            }
            miniMaxH3AssetPort.refresh()
        }
        if (i2vHandoffPort != null) {
            consumePendingI2vHandoff()
        }
    }

    /** Exposes the upstream handoff flow so the screen can trigger consumption on re-entry. */
    val pendingI2vHandoff: StateFlow<VideoI2vHandoff?>? get() = i2vHandoffPort?.pending

    /** Reloads readable recent local generated images via the read-only contract port. */
    fun refreshRecentImages() {
        if (recentImagesPort == null) return
        viewModelScope.launch {
            refreshRecentImagesNow()
        }
    }

    internal suspend fun refreshRecentImagesNow(): List<VideoRecentImage> {
        val reader = recentImagesPort ?: return emptyList()
        val list = runCatching { reader.listRecent() }.getOrElse { emptyList() }
        _recentImages.value = list
        return list
    }

    /** Atomically claims and applies any staged T2I → I2V handoff once. */
    fun consumePendingI2vHandoff(): Boolean {
        val handoff = i2vHandoffPort?.consume() ?: return false
        return applyImageToVideoHandoff(handoff)
    }

    /**
     * Applies a one-shot T2I → I2V handoff: switches to [TemplateMode.IMAGE_TO_VIDEO], sets the
     * first frame, and carries over the source prompt when non-blank without disturbing the
     * selected model family or MiniMax-H3 configuration.
     */
    fun applyImageToVideoHandoff(handoff: VideoI2vHandoff): Boolean {
        val imageRef = handoff.imageReference.trim()
        if (imageRef.isEmpty()) return false
        setInputImage(imageRef)
        if (_mode.value != TemplateMode.IMAGE_TO_VIDEO || editor.document.node("n_image") == null) {
            switchTemplate(TemplateMode.IMAGE_TO_VIDEO)
        }
        setInputImage(imageRef)
        val incomingPrompt = handoff.prompt.trim()
        if (incomingPrompt.isNotEmpty()) {
            updatePrompt(incomingPrompt)
        }
        return true
    }

    /**
     * Selects a recent generated image as the I2V first frame. Conservatively preserves any
     * non-blank user-written prompt unless [overwritePrompt] is explicitly true.
     */
    fun selectRecentImage(
        image: VideoRecentImage,
        overwritePrompt: Boolean = false,
    ): RecentImageSelectionOutcome {
        val imageRef = image.imageReference.trim()
        if (imageRef.isEmpty()) return RecentImageSelectionOutcome.IMAGE_ONLY
        setInputImage(imageRef)
        if (_mode.value != TemplateMode.IMAGE_TO_VIDEO || editor.document.node("n_image") == null) {
            switchTemplate(TemplateMode.IMAGE_TO_VIDEO)
        }
        setInputImage(imageRef)
        val incomingPrompt = image.prompt.trim()
        if (incomingPrompt.isEmpty()) {
            return RecentImageSelectionOutcome.IMAGE_ONLY
        }
        val currentPrompt = currentPromptText().trim()
        return when {
            overwritePrompt || currentPrompt.isEmpty() -> {
                updatePrompt(incomingPrompt)
                RecentImageSelectionOutcome.IMAGE_AND_PROMPT
            }
            currentPrompt == incomingPrompt -> RecentImageSelectionOutcome.IMAGE_AND_PROMPT
            else -> RecentImageSelectionOutcome.IMAGE_PRESERVED_EXISTING_PROMPT
        }
    }

    private fun currentPromptText(): String {
        val textNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId
        }
        return (textNode?.params?.get("prompt") as? VideoNodeValue.TextValue)?.text.orEmpty()
    }

    val miniMaxH3AssetsWired: Boolean get() = miniMaxH3AssetPort != null

    fun refreshMiniMaxH3Assets() {
        miniMaxH3AssetPort?.refresh()
    }

    fun downloadMiniMaxH3Assets() {
        miniMaxH3AssetPort?.download()
    }

    fun cancelMiniMaxH3Assets() {
        miniMaxH3AssetPort?.cancel()
    }

    fun setVideoModelFamily(family: String) {
        val normalized = if (family.equals("minimax_h3", ignoreCase = true)) "minimax_h3" else "wan22"
        _videoModelFamily.value = normalized
        enginePreference?.setVideoModelFamily(normalized)
    }

    fun setMiniMaxH3Recipe(recipe: String) {
        val normalized = when (recipe.trim().lowercase()) {
            "turbo_4step_v13" -> "turbo_4step_v13"
            "turbo_8step_v12" -> "turbo_8step_v12"
            "hyperflow_8step" -> "hyperflow_8step"
            else -> "turbo_4step_r64"
        }
        _miniMaxH3Recipe.value = normalized
        enginePreference?.setMiniMaxH3Recipe(normalized)
    }

    fun setMiniMaxH3VaeMode(mode: String) {
        val normalized = when (mode.trim().lowercase()) {
            "lightvae_12l" -> "lightvae_12l"
            else -> "stock_36l"
        }
        _miniMaxH3VaeMode.value = normalized
        enginePreference?.setMiniMaxH3VaeMode(normalized)
    }

    fun setMiniMaxH3VaeBackend(backend: String) {
        val normalized = if (backend.equals("cpu", ignoreCase = true)) "cpu" else "htp"
        _miniMaxH3VaeBackend.value = normalized
        enginePreference?.setMiniMaxH3VaeBackend(normalized)
    }

    fun setMiniMaxH3AudioEnabled(enabled: Boolean) {
        _miniMaxH3AudioEnabled.value = enabled
        enginePreference?.setMiniMaxH3AudioEnabled(enabled)
    }

    fun setMiniMaxH3Resolution(width: Int, height: Int) {
        val w = width.takeIf { it > 0 && it % 32 == 0 } ?: 480
        val h = height.takeIf { it > 0 && it % 32 == 0 } ?: 288
        _miniMaxH3Width.value = w
        _miniMaxH3Height.value = h
        enginePreference?.setMiniMaxH3Resolution(w, h)
    }

    fun setMiniMaxH3Frames(frames: Int) {
        val normalized = if (frames >= 5 && (frames - 5) % 17 == 0) frames else 22
        _miniMaxH3Frames.value = normalized
        enginePreference?.setMiniMaxH3Frames(normalized)
    }

    fun setMiniMaxH3DitMode(mode: String) {
        val normalized = when (mode.trim().lowercase()) {
            "flash_14b_q6k" -> "flash_14b_q6k"
            "flash_14b" -> "flash_14b"
            "q4_k" -> "q4_k"
            else -> "q2_k_xl"
        }
        _miniMaxH3DitMode.value = normalized
        enginePreference?.setMiniMaxH3DitMode(normalized)
    }

    fun setMiniMaxH3UpscaleMode(mode: String) {
        val normalized = when (mode.trim().lowercase()) {
            "esrgan_2x" -> "esrgan_2x"
            "esrgan_4x" -> "esrgan_4x"
            else -> "off"
        }
        _miniMaxH3UpscaleMode.value = normalized
        enginePreference?.setMiniMaxH3UpscaleMode(normalized)
    }

    fun downloadRifeModel() {
        rifeAssetPort?.download()
    }

    val rifeDownloadWired: Boolean get() = rifeAssetPort != null

    fun refreshModelAssets() {
        modelAssetPort?.refresh()
    }

    fun downloadModelAssets() {
        modelAssetPort?.download()
    }

    fun cancelModelAssetDownload() {
        modelAssetPort?.cancel()
    }

    fun document() = editor.document

    fun issues() = editor.issues

    fun hasIssues(): Boolean = editor.issues.isNotEmpty()

    fun editorSnapshot(): EditorSnapshot = EditorSnapshot(
        documentJson = VideoDraftCodec.encode(editor.document),
        canUndo = editor.canUndo,
        canRedo = editor.canRedo,
    )

    fun switchTemplate(mode: TemplateMode) {
        _nodeTargetOverrides.value = emptyMap()
        val current = editor.document
        val preservedPrompt = (current.node("n_input")?.params?.get("prompt") as? VideoNodeValue.TextValue)?.text.orEmpty()
        val preservedNegative =
            (current.node("n_input")?.params?.get("negative_prompt") as? VideoNodeValue.TextValue)?.text.orEmpty()
        val preservedSeed = (current.node("n_cond")?.params?.get("seed") as? VideoNodeValue.LongValue)?.value
        val preservedSampler = (current.node("n_sampler")?.params?.get("sampler") as? VideoNodeValue.TextValue)?.text
        val template = when (mode) {
            TemplateMode.TEXT_TO_VIDEO -> VideoWorkflowTemplates.textToVideoTemplate(
                prompt = preservedPrompt,
                negativePrompt = preservedNegative,
                seed = preservedSeed ?: 0L,
            )

            TemplateMode.IMAGE_TO_VIDEO -> VideoWorkflowTemplates.imageToVideoTemplate(
                prompt = preservedPrompt,
                negativePrompt = preservedNegative,
                seed = preservedSeed ?: 0L,
                imageAssetId = _inputImageUri.value,
            )
        }.let { doc ->
            if (preservedSampler.isNullOrBlank()) {
                doc
            } else {
                doc.copy(
                    nodes = doc.nodes.map { node ->
                        if (node.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId) {
                            node.copy(params = node.params + ("sampler" to VideoNodeValue.TextValue(preservedSampler)))
                        } else {
                            node
                        }
                    },
                )
            }
        }
        editor.resetTo(template)
        _mode.value = mode
        _selectedNodeId.value = null
        _lastConnectRejection.value = null
        persistDraft()
    }

    fun setViewMode(mode: ViewMode) {
        _viewMode.value = mode
    }

    fun selectNode(nodeId: String?) {
        _selectedNodeId.value = nodeId
    }

    /** Persist the picked content URI and materialize it into the image-to-video draft node. */
    fun setInputImage(uri: String?) {
        _inputImageUri.value = uri
        savedState[KEY_INPUT_IMAGE] = uri
        if (editor.document.node("n_image") != null) {
            if (uri != null) {
                editor.setParam("n_image", "image", VideoNodeValue.ImageAssetRefValue(uri))
            }
            persistDraft()
        }
    }

    /** Persists and applies the backend switch; submissions freeze the current value. */
    fun setExternalEngineEnabled(enabled: Boolean) {
        _externalEngineEnabled.value = enabled
        enginePreference?.setExternalEngineEnabled(enabled)
    }

    /** Persists the decode-quality switch; the worker reads it when it builds the payload. */
    fun setFullVaeDecode(enabled: Boolean) {
        _fullVaeDecode.value = enabled
        enginePreference?.setFullVaeEnabled(enabled)
    }

    /** Persists post-decode RIFE frame interpolation multiplier (`1`, `2`, or `3`). */
    fun setInterpolationFactor(factor: Int) {
        val normalized = if (factor == 2 || factor == 3) factor else 1
        _interpolationFactor.value = normalized
        enginePreference?.setFrameInterpolationFactor(normalized)
    }

    /** Persists text-encoder backend choice (`auto` = OpenCL with CPU fallback, or `cpu`). */
    fun setTeBackend(backend: String) {
        val normalized = if (backend.trim().equals("cpu", ignoreCase = true)) "cpu" else "auto"
        _teBackend.value = normalized
        enginePreference?.setTeBackend(normalized)
    }

    /** The engine a submit started now would freeze; [VideoLocalEngine.DEFAULT] when the switch is off. */
    fun selectedEngine(): String =
        if (_externalEngineEnabled.value) {
            VideoLocalEngine.SDCPP_EXTERNAL
        } else {
            VideoLocalEngine.DEFAULT
        }

    /** Returns true when the composition root reports an installed Turbo distillation LoRA file. */
    fun isTurboLoraInstalled(): Boolean =
        !turboLoraPathProvider?.invoke().isNullOrBlank()

    fun isRifeModelInstalled(): Boolean =
        _rifeAssets.value?.ready ?: (rifeModelInstalledProvider?.invoke() == true)

    /**
     * Product recipe is 4-step Turbo, so a local run on the external engine applies the installed
     * distillation LoRA. The binding is frozen into the snapshot: a retry replays the same weights
     * even if the asset was removed afterwards. No asset means no binding — a missing LoRA never
     * silently turns into a different recipe claim.
     */
    private fun turboLoraSpecs(engine: String): List<VideoLoraBinding> {
        if (engine != VideoLocalEngine.SDCPP_EXTERNAL) return emptyList()
        val path = turboLoraPathProvider?.invoke()?.takeIf { it.isNotBlank() } ?: return emptyList()
        return listOf(VideoLoraBinding(path = path))
    }

    /** Writes prompt text into the draft's text input node; returns false when the draft has none. */
    fun updatePrompt(text: String): Boolean {
        val textNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId
        } ?: return false
        setParam(textNode.nodeId, "prompt", VideoNodeValue.TextValue(text))
        return true
    }

    /** Writes negative prompt text into the draft's text input node. */
    fun updateNegativePrompt(text: String): Boolean {
        val textNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId
        } ?: return false
        setParam(textNode.nodeId, "negative_prompt", VideoNodeValue.TextValue(text))
        return true
    }

    /**
     * Expands the current short prompt into a cinematic video prompt via the injected MCA chat LLM
     * port. Never fabricates output when no chat model is wired/loaded.
     */
    fun expandCurrentPrompt(onResult: (VideoPromptExpandResult) -> Unit) {
        if (_promptExpanding.value) return
        viewModelScope.launch {
            onResult(expandCurrentPromptNow())
        }
    }

    internal suspend fun expandCurrentPromptNow(): VideoPromptExpandResult {
        if (_promptExpanding.value) {
            return VideoPromptExpandResult.Failed("Prompt expansion already in progress")
        }
        val textNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId
        }
        val currentPrompt = (textNode?.params?.get("prompt") as? VideoNodeValue.TextValue)?.text.orEmpty().trim()
        if (currentPrompt.isEmpty()) {
            return VideoPromptExpandResult.Failed("请先输入简短的画面描述再进行扩写")
        }
        val expander = promptExpander ?: return VideoPromptExpandResult.Unavailable(
            "未接入对话模型扩写端口，请先在对话页加载本地模型或配置云端 API",
        )
        _promptExpanding.value = true
        return try {
            val result = expander.expand(currentPrompt)
            if (result is VideoPromptExpandResult.Expanded && result.prompt.isNotBlank()) {
                updatePrompt(result.prompt.trim())
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            VideoPromptExpandResult.Failed(
                failure.message ?: failure.javaClass.simpleName,
            )
        } finally {
            _promptExpanding.value = false
        }
    }

    /** Applies a curated scene template (prompt, negative prompt, matching aspect / H3 resolution). */
    fun applySceneTemplate(template: SimpleVideoSceneTemplate) {
        updatePrompt(template.prompt)
        updateNegativePrompt(template.negativePrompt)
        if (_videoModelFamily.value == "minimax_h3") {
            setMiniMaxH3Resolution(template.h3Resolution.first, template.h3Resolution.second)
        } else {
            applyAspectRatio(template.aspect)
        }
    }

    /** Activates the opt-in MiniMax-H3 Flash 14B Q6_K preset from Simplified mode. */
    fun selectSimpleMiniMaxH3Preset() {
        setVideoModelFamily("minimax_h3")
        setMiniMaxH3DitMode("flash_14b_q6k")
        if (_miniMaxH3Width.value == 480 && _miniMaxH3Height.value == 288) {
            setMiniMaxH3Resolution(384, 576)
        }
        if (_miniMaxH3Frames.value < 22) {
            setMiniMaxH3Frames(22)
        }
    }

    /** Estimates current run ETA in seconds (advisory only; never blocks execution). */
    fun estimateCurrentEtaSeconds(): Int {
        val isH3 = _videoModelFamily.value == "minimax_h3"
        return if (isH3) {
            MiniMaxH3EtaEstimator.estimateSeconds(
                width = _miniMaxH3Width.value,
                height = _miniMaxH3Height.value,
                frames = _miniMaxH3Frames.value,
                ditMode = _miniMaxH3DitMode.value,
                recipe = _miniMaxH3Recipe.value,
                vaeMode = _miniMaxH3VaeMode.value,
                vaeBackend = _miniMaxH3VaeBackend.value,
                upscaleMode = _miniMaxH3UpscaleMode.value,
                faceRestoreEnabled = _miniMaxH3FaceRestoreEnabled.value,
                rifeFactor = _interpolationFactor.value,
                isImageToVideo = _mode.value == TemplateMode.IMAGE_TO_VIDEO && !_inputImageUri.value.isNullOrBlank(),
            )
        } else {
            60
        }
    }

    /** Restores a completed clip's real persisted snapshot parameters into the current draft. */
    fun restoreFromMedia(media: VideoMediaProjection): Boolean {
        val details = port?.runDetailsFor(media.runId) ?: return false
        val isH3 = details.engine == VideoLocalEngine.MINIMAX_H3
        val hasImage = !details.imageReference.isNullOrBlank()
        if (hasImage) {
            setInputImage(details.imageReference)
            switchTemplate(TemplateMode.IMAGE_TO_VIDEO)
        } else {
            switchTemplate(TemplateMode.TEXT_TO_VIDEO)
        }
        if (details.prompt.isNotBlank()) updatePrompt(details.prompt)
        if (details.negativePrompt.isNotBlank()) updateNegativePrompt(details.negativePrompt)
        editor.document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }?.let { cond ->
            setParam(cond.nodeId, "seed", VideoNodeValue.LongValue(details.seed))
            if (!isH3) {
                setParam(cond.nodeId, "width", VideoNodeValue.LongValue(details.width))
                setParam(cond.nodeId, "height", VideoNodeValue.LongValue(details.height))
                setParam(cond.nodeId, "frames", VideoNodeValue.LongValue(details.frames))
            }
        }
        editor.document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId }?.let { sampler ->
            setParam(sampler.nodeId, "steps", VideoNodeValue.LongValue(details.steps))
            setParam(sampler.nodeId, "sampler", VideoNodeValue.TextValue(details.sampler))
        }
        if (isH3) {
            setVideoModelFamily("minimax_h3")
            details.ditMode?.takeIf { it.isNotBlank() }?.let { setMiniMaxH3DitMode(it) }
            setMiniMaxH3Resolution(details.width.toInt(), details.height.toInt())
            setMiniMaxH3Frames(details.frames.toInt())
        } else {
            setVideoModelFamily("wan22")
        }
        restoreLoraStackFromDetails(details.loraSpecs, isH3)
        return true
    }

    private fun restoreLoraStackFromDetails(specs: List<VideoLoraBinding>, isH3: Boolean) {
        val targetFamily = if (isH3) VideoLoraFamily.MINIMAX_H3 else VideoLoraFamily.WAN22
        val catalog = _loraCatalog.value
        val catalogById = catalog.associateBy { it.id }
        val matchedCustom = linkedMapOf<String, VideoLoraSelection>()
        val matchedStyleIds = linkedSetOf<String>()

        for (spec in specs) {
            val specPath = spec.path.trim()
            if (specPath.isEmpty()) continue
            val specName = java.io.File(specPath).name
            if (isH3) {
                com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds.ORDERED.forEach { styleId ->
                    val installed = miniMaxH3AssetPort?.installedStyleLoraPath(styleId)
                    if (!installed.isNullOrBlank() && (installed == specPath || java.io.File(installed).name == specName)) {
                        matchedStyleIds += styleId
                    }
                }
            }
            val entry = catalog.firstOrNull { item ->
                item.filePath == specPath ||
                    (specName.isNotEmpty() && java.io.File(item.filePath).name.equals(specName, ignoreCase = true))
            }
            if (entry != null && !(entry.isBuiltIn && entry.family == VideoLoraFamily.WAN22)) {
                matchedCustom[entry.id] = VideoLoraSelection(
                    id = entry.id,
                    weight = spec.weight.coerceIn(0.0, 1.5),
                    enabled = spec.weight > 0.0,
                )
            }
        }

        if (isH3) {
            _miniMaxH3StyleLoras.value = matchedStyleIds
            enginePreference?.setMiniMaxH3StyleLoras(matchedStyleIds)
        }
        val updated = _customLoraSelections.value.map { sel ->
            val entry = catalogById[sel.id]
            val sameFamily = entry == null || entry.family == targetFamily || entry.family == VideoLoraFamily.UNKNOWN
            when {
                sel.id in matchedCustom -> matchedCustom.getValue(sel.id)
                sameFamily -> sel.copy(enabled = false)
                else -> sel
            }
        }.toMutableList()
        val existingIds = updated.map { it.id }.toSet()
        matchedCustom.values.forEach { sel ->
            if (sel.id !in existingIds) updated += sel
        }
        _customLoraSelections.value = updated
        enginePreference?.setCustomLoraSelections(VideoLoraSelectionCodec.encode(updated))
    }

    /** Switches to I2V using an extracted final frame path from a library clip. */
    fun continueFromLastFrame(media: VideoMediaProjection, frameFilePath: String) {
        val details = port?.runDetailsFor(media.runId)
        setInputImage(frameFilePath)
        setMiniMaxH3EndImageUri(null)
        switchTemplate(TemplateMode.IMAGE_TO_VIDEO)
        setInputImage(frameFilePath)
        if (details != null && details.seed > 0L) {
            editor.document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }?.let { cond ->
                setParam(cond.nodeId, "seed", VideoNodeValue.LongValue(details.seed))
            }
        }
        val existingPrompt = (editor.document.node("n_input")?.params?.get("prompt") as? VideoNodeValue.TextValue)?.text.orEmpty()
        if (existingPrompt.isBlank() && details != null && details.prompt.isNotBlank()) {
            updatePrompt(details.prompt)
        }
    }

    /** Exports the current draft + preferences as a portable VideoRecipe. */
    fun exportCurrentRecipe(): com.muyuchat.core.video.contract.VideoRecipe {
        val textNode = editor.document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId }
        val condNode = editor.document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }
        val samplerNode = editor.document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId }
        val encodeNode = editor.document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.ENCODE_MP4.typeId }
        val isH3 = _videoModelFamily.value == "minimax_h3"
        val guidance = (samplerNode?.params?.get("guidance") as? VideoNodeValue.DecimalValue)
            ?.let { scaleToMilli(it.unscaled, it.scale) } ?: 1000L
        val shift = (samplerNode?.params?.get("flow_shift") as? VideoNodeValue.DecimalValue)
            ?.let { scaleToMilli(it.unscaled, it.scale) } ?: 5000L
        val catalogById = _loraCatalog.value.associateBy { it.id }
        val recipeLoras = _customLoraSelections.value.filter { it.enabled && it.clampedWeight > 0.0 }.map { sel ->
            com.muyuchat.core.video.contract.VideoRecipeLora(
                nameOrId = catalogById[sel.id]?.displayName ?: sel.id,
                weight = sel.clampedWeight,
            )
        }
        return com.muyuchat.core.video.contract.VideoRecipe(
            prompt = (textNode?.params?.get("prompt") as? VideoNodeValue.TextValue)?.text.orEmpty(),
            negativePrompt = (textNode?.params?.get("negative_prompt") as? VideoNodeValue.TextValue)?.text.orEmpty(),
            modelFamily = _videoModelFamily.value,
            ditMode = _miniMaxH3DitMode.value,
            recipeId = _miniMaxH3Recipe.value,
            width = if (isH3) _miniMaxH3Width.value.toLong() else (condNode?.params?.get("width") as? VideoNodeValue.LongValue)?.value ?: 480L,
            height = if (isH3) _miniMaxH3Height.value.toLong() else (condNode?.params?.get("height") as? VideoNodeValue.LongValue)?.value ?: 832L,
            frames = if (isH3) _miniMaxH3Frames.value.toLong() else (condNode?.params?.get("frames") as? VideoNodeValue.LongValue)?.value ?: 5L,
            fps = (encodeNode?.params?.get("fps") as? VideoNodeValue.LongValue)?.value ?: 24L,
            steps = (samplerNode?.params?.get("steps") as? VideoNodeValue.LongValue)?.value ?: 4L,
            sampler = (samplerNode?.params?.get("sampler") as? VideoNodeValue.TextValue)?.text ?: "lcm",
            guidanceMilli = guidance,
            flowShiftMilli = shift,
            seed = (condNode?.params?.get("seed") as? VideoNodeValue.LongValue)?.value ?: 0L,
            audioEnabled = _miniMaxH3AudioEnabled.value,
            faceRestoreEnabled = _miniMaxH3FaceRestoreEnabled.value,
            upscaleMode = _miniMaxH3UpscaleMode.value,
            rifeFactor = _interpolationFactor.value,
            loras = recipeLoras,
        )
    }

    /** Applies an imported portable VideoRecipe onto the current draft & preferences. */
    fun importRecipe(recipe: com.muyuchat.core.video.contract.VideoRecipe) {
        updatePrompt(recipe.prompt)
        updateNegativePrompt(recipe.negativePrompt)
        setVideoModelFamily(recipe.modelFamily)
        setMiniMaxH3DitMode(recipe.ditMode)
        setMiniMaxH3Recipe(recipe.recipeId)
        setMiniMaxH3AudioEnabled(recipe.audioEnabled)
        setMiniMaxH3FaceRestoreEnabled(recipe.faceRestoreEnabled)
        setMiniMaxH3UpscaleMode(recipe.upscaleMode)
        setInterpolationFactor(recipe.rifeFactor)
        if (recipe.modelFamily.equals("minimax_h3", ignoreCase = true)) {
            setMiniMaxH3Resolution(recipe.width.toInt(), recipe.height.toInt())
            setMiniMaxH3Frames(recipe.frames.toInt())
        } else {
            editor.document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }?.let { cond ->
                setParam(cond.nodeId, "width", VideoNodeValue.LongValue(recipe.width))
                setParam(cond.nodeId, "height", VideoNodeValue.LongValue(recipe.height))
                setParam(cond.nodeId, "frames", VideoNodeValue.LongValue(recipe.frames))
                setParam(cond.nodeId, "seed", VideoNodeValue.LongValue(recipe.seed))
            }
        }
        editor.document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId }?.let { sampler ->
            setParam(sampler.nodeId, "steps", VideoNodeValue.LongValue(recipe.steps))
            setParam(sampler.nodeId, "sampler", VideoNodeValue.TextValue(recipe.sampler))
            setParam(sampler.nodeId, "guidance", VideoNodeValue.DecimalValue(recipe.guidanceMilli, 3))
            setParam(sampler.nodeId, "flow_shift", VideoNodeValue.DecimalValue(recipe.flowShiftMilli, 3))
        }
        editor.document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.ENCODE_MP4.typeId }?.let { enc ->
            setParam(enc.nodeId, "fps", VideoNodeValue.LongValue(recipe.fps))
        }
    }

    private fun scaleToMilli(unscaled: Long, scale: Int): Long = when {
        scale == 3 -> unscaled
        scale < 3 -> unscaled * Math.pow(10.0, (3 - scale).toDouble()).toLong()
        else -> unscaled / Math.pow(10.0, (scale - 3).toDouble()).toLong()
    }

    /** Applies a validated Wan-aligned aspect ratio preset while keeping the active resolution tier. */
    fun applyAspectRatio(preset: VideoAspectRatioPreset): Boolean {
        val condNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId
        } ?: return false
        val currentW = (condNode.params["width"] as? VideoNodeValue.LongValue)?.value
        val currentH = (condNode.params["height"] as? VideoNodeValue.LongValue)?.value
        val tier = VideoResolutionTier.matching(currentW, currentH) ?: VideoResolutionTier.STANDARD_480P
        val (w, h) = tier.dimensionsFor(preset)
        val wChanged = editor.setParam(condNode.nodeId, "width", VideoNodeValue.LongValue(w))
        val hChanged = editor.setParam(condNode.nodeId, "height", VideoNodeValue.LongValue(h))
        if (wChanged || hChanged) persistDraft()
        return true
    }

    /** Switches resolution tier (`DRAFT_320P` vs `STANDARD_480P`) while keeping the active aspect ratio. */
    fun applyResolutionTier(tier: VideoResolutionTier): Boolean {
        val condNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId
        } ?: return false
        val currentW = (condNode.params["width"] as? VideoNodeValue.LongValue)?.value
        val currentH = (condNode.params["height"] as? VideoNodeValue.LongValue)?.value
        val aspect = VideoAspectRatioPreset.matching(currentW, currentH) ?: VideoAspectRatioPreset.PORTRAIT_9_16
        val (w, h) = tier.dimensionsFor(aspect)
        val wChanged = editor.setParam(condNode.nodeId, "width", VideoNodeValue.LongValue(w))
        val hChanged = editor.setParam(condNode.nodeId, "height", VideoNodeValue.LongValue(h))
        if (wChanged || hChanged) persistDraft()
        return true
    }

    /** Mints a fresh non-zero seed while keeping prompt & settings unchanged (hits 0018 UMT5 cache). */
    fun rerollSeedAndSubmit(onResult: (VideoSubmitResult) -> Unit) {
        val condNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId
        }
        if (condNode != null) {
            val currentSeed = (condNode.params["seed"] as? VideoNodeValue.LongValue)?.value ?: 0L
            var nextSeed = kotlin.random.Random.nextLong(1L, Int.MAX_VALUE.toLong())
            if (nextSeed == currentSeed) nextSeed = (nextSeed % (Int.MAX_VALUE.toLong() - 1L)) + 1L
            setParam(condNode.nodeId, "seed", VideoNodeValue.LongValue(nextSeed))
        }
        submit(onResult)
    }

    /** Applies a validated 4k+1 duration preset to the draft's conditioning node. */
    fun applyDuration(preset: VideoDurationPreset): Boolean {
        val condNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId
        } ?: return false
        setParam(condNode.nodeId, "frames", VideoNodeValue.LongValue(preset.frames))
        return true
    }

    /** Applies one of the simplified speed/quality profiles onto real engine/decode/step settings. */
    fun applyQualitySpeed(preset: VideoQualitySpeedPreset) {
        setVideoModelFamily("wan22")
        setExternalEngineEnabled(preset.externalEngineEnabled)
        setFullVaeDecode(preset.fullVaeDecode)
        val samplerNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId
        } ?: return
        setParam(samplerNode.nodeId, "steps", VideoNodeValue.LongValue(preset.steps))
    }

    /** Applies a curated sampler preset onto the draft's sampler node. */
    fun applySampler(preset: VideoSamplerPreset): Boolean {
        val samplerNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId
        } ?: return false
        setParam(samplerNode.nodeId, "sampler", VideoNodeValue.TextValue(preset.samplerId))
        return true
    }

    fun setWan22DitQuant(quant: String) {
        val normalized = if (quant.trim().equals("q4_k_m", ignoreCase = true)) "q4_k_m" else "q4_0"
        _wan22DitQuant.value = normalized
        enginePreference?.setWan22DitQuant(normalized)
    }

    fun setVideoPostEnhanceEnabled(enabled: Boolean) {
        _videoPostEnhanceEnabled.value = enabled
        enginePreference?.setVideoPostEnhanceEnabled(enabled)
    }

    fun setPreferHevcEncoding(enabled: Boolean) {
        _preferHevcEncoding.value = enabled
        enginePreference?.setPreferHevcEncoding(enabled)
    }

    /**
     * Applies a two-stage remote ComfyUI HD refine preset while preserving the user's current
     * prompt, negative prompt, aspect orientation, and I2V input image.
     */
    fun applyRemoteRefinePreset(preset: RemoteVideoRefinePreset): Boolean {
        val condNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId
        } ?: return false
        val samplerNode = editor.document.nodes.firstOrNull {
            it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId
        } ?: return false
        val curW = (condNode.params["width"] as? VideoNodeValue.LongValue)?.value
        val curH = (condNode.params["height"] as? VideoNodeValue.LongValue)?.value
        val (targetW, targetH) = preset.dimensionsForCurrent(curW, curH)
        setParam(condNode.nodeId, "width", VideoNodeValue.LongValue(targetW))
        setParam(condNode.nodeId, "height", VideoNodeValue.LongValue(targetH))
        setParam(condNode.nodeId, "frames", VideoNodeValue.LongValue(preset.frames))
        setParam(samplerNode.nodeId, "steps", VideoNodeValue.LongValue(preset.steps))
        setParam(samplerNode.nodeId, "sampler", VideoNodeValue.TextValue(preset.sampler))
        setParam(samplerNode.nodeId, "guidance", VideoNodeValue.DecimalValue(preset.guidanceUnscaled, 1))
        setParam(samplerNode.nodeId, "flow_shift", VideoNodeValue.DecimalValue(preset.flowShiftUnscaled, 1))
        return true
    }

    /**
     * Distilled (Turbo/Lightning) LoRAs run without classifier-free guidance: on device the same
     * seed/prompt produced a featureless blob at CFG 6.0 and a coherent image at guidance 1.0
     * (2026-11-02 A/B). Only the submitted revision carries the override; the editor draft keeps
     * whatever the user set. When submitting to the built-in MCA engine, pin `sampler` to `euler`
     * because the built-in path rejects non-euler samplers.
     */
    private fun distilledLoraDocument(
        document: VideoWorkflowDocument,
        loraSpecs: List<VideoLoraBinding>,
        engine: String = VideoLocalEngine.SDCPP_EXTERNAL,
    ): VideoWorkflowDocument {
        if (loraSpecs.isEmpty() && engine == VideoLocalEngine.SDCPP_EXTERNAL) return document
        return document.copy(
            nodes = document.nodes.map { node ->
                if (node.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId) {
                    var updated = node.params
                    if (loraSpecs.isNotEmpty()) {
                        updated = updated +
                            ("guidance" to VideoNodeValue.DecimalValue(10L, 1)) +
                            ("flow_shift" to VideoNodeValue.DecimalValue(50L, 1))
                    }
                    if (engine != VideoLocalEngine.SDCPP_EXTERNAL) {
                        updated = updated + ("sampler" to VideoNodeValue.TextValue("euler"))
                    }
                    node.copy(params = updated)
                } else {
                    node
                }
            },
        )
    }

    fun setParam(nodeId: String, name: String, value: VideoNodeValue) {
        if (editor.setParam(nodeId, name, value)) persistDraft()
    }

    fun moveNode(nodeId: String, x: Float, y: Float) {
        val node = editor.document.node(nodeId) ?: return
        editor.setNodeUi(nodeId, node.ui.copy(positionX = x, positionY = y))
        persistDraft()
    }

    fun addNode(type: VideoNodeTypeId): String? {
        val id = editor.addNode(type)
        if (id != null) persistDraft()
        return id
    }

    fun deleteImpact(nodeId: String) = editor.deleteImpact(nodeId)

    fun deleteNode(nodeId: String) {
        if (editor.deleteNode(nodeId)) {
            if (_selectedNodeId.value == nodeId) _selectedNodeId.value = null
            persistDraft()
        }
    }

    fun connect(fromNodeId: String, fromPort: String, toNodeId: String, toPort: String) {
        _lastConnectRejection.value = when (val decision = editor.connect(fromNodeId, fromPort, toNodeId, toPort)) {
            is VideoGraphEditorState.ConnectDecision.Connected -> {
                persistDraft()
                null
            }

            is VideoGraphEditorState.ConnectDecision.Rejected -> decision.reason
        }
    }

    fun disconnect(fromNodeId: String, fromPort: String, toNodeId: String, toPort: String) {
        val edge = editor.document.edges.firstOrNull {
            it.fromNodeId == fromNodeId && it.fromPort == fromPort && it.toNodeId == toNodeId && it.toPort == toPort
        } ?: return
        if (editor.disconnect(edge)) persistDraft()
    }

    fun undo() {
        if (editor.undo()) persistDraft()
    }

    fun redo() {
        if (editor.redo()) persistDraft()
    }

    /** Submit intent: freeze the draft as an immutable revision, then forward to the owner. */
    fun submit(onResult: (VideoSubmitResult) -> Unit) {
        val target = port ?: run {
            onResult(VideoSubmitResult.Rejected(VideoErrorCode.BACKEND_UNAVAILABLE, "视频执行链尚未接入"))
            return
        }
        if (_videoModelFamily.value == "minimax_h3") {
            submitMiniMaxH3(target, onResult)
            return
        }
        viewModelScope.launch {
            val engine = selectedEngine()
            val customWanLoras: Pair<List<VideoLoraBinding>, List<String>> = if (engine == VideoLocalEngine.SDCPP_EXTERNAL) {
                activeCustomLoraBindings(com.muyuchat.core.video.contract.VideoLoraFamily.WAN22)
            } else {
                emptyList<VideoLoraBinding>() to emptyList<String>()
            }
            val loraSpecs = turboLoraSpecs(engine)
                .let { base -> (base + customWanLoras.first).distinctBy { it.path }.take(VideoLoraBinding.MAX_ENTRIES) }
            val baseDoc = appendTriggerWordsToPrompt(editor.document, customWanLoras.second)
            val draft = revisionBoundDraft(distilledLoraDocument(baseDoc, loraSpecs, engine))
            val draftFrames = draft.nodes
                .firstOrNull { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }
                ?.params?.get("frames")
            android.util.Log.i("McaVideoWorkspace", "submit draft frames=$draftFrames")
            when (val frozen = target.saveRevision(draft)) {
                is VideoRevisionResult.Saved -> {
                    val bindings = if (_mode.value == TemplateMode.IMAGE_TO_VIDEO) {
                        _inputImageUri.value?.let { reference ->
                            mapOf(
                                "n_image" to VideoInputBinding(
                                    nodeId = "n_image",
                                    kind = VideoPortKind.IMAGE_REF,
                                    reference = reference,
                                ),
                            )
                        }.orEmpty()
                    } else {
                        emptyMap()
                    }
                    android.util.Log.i(
                        "McaVideoWorkspace",
                        "submit engine=$engine loras=${loraSpecs.size} " +
                            "provider=${turboLoraPathProvider != null}",
                    )
                    val result = target.submit(
                        VideoSubmitCommand(
                            revisionId = frozen.revisionId,
                            inputBindings = bindings,
                            // Frozen per run: the experimental switch only affects runs submitted
                            // after it was turned on, never history and never a retry.
                            engine = engine,
                            loraSpecs = loraSpecs,
                        ),
                    )
                    when (result) {
                        is VideoSubmitResult.Admitted ->
                            android.util.Log.i("McaVideoWorkspace", "submit admitted run=${result.runId.value}")

                        is VideoSubmitResult.Rejected ->
                            android.util.Log.w(
                                "McaVideoWorkspace",
                                "submit rejected code=${result.code.name} detail=${result.detail}",
                            )
                    }
                    if (result is VideoSubmitResult.Admitted) {
                        if (engine == VideoLocalEngine.SDCPP_EXTERNAL) {
                            val submittedPrompt = (draft.nodes
                                .firstOrNull { it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId }
                                ?.params?.get("prompt") as? VideoNodeValue.TextValue)?.text.orEmpty()
                            if (submittedPrompt.isNotBlank()) {
                                pendingCachePromptByRun[result.runId] = submittedPrompt
                            }
                        }
                        _lastSubmittedRunId.value = result.runId
                        refreshActiveRun()
                    }
                    onResult(result)
                }

                is VideoRevisionResult.Conflict -> {
                    onResult(
                        VideoSubmitResult.Rejected(
                            VideoErrorCode.WORKFLOW_INVALID,
                            "草稿与既有修订 ${frozen.revisionId.value} 内容不一致，请先保存为新修订",
                        ),
                    )
                }
            }
        }
    }

    fun requestCancel(runId: VideoRunId) {
        val target = port ?: return
        viewModelScope.launch { target.requestCancel(runId) }
    }

    /**
     * Explicit retry intent (V1 requirement: re-run/cancel/retry from the production page).
     *
     * The owner mints a NEW attempt bound to this terminal run's frozen snapshot and recorded
     * seed; the terminal run itself is never mutated. Rejections are surfaced verbatim instead
     * of being swallowed or replaced by a fabricated new run.
     */
    fun retry(runId: VideoRunId) {
        val target = port ?: run {
            _retryNotice.value = "视频执行链尚未接入，无法重试"
            return
        }
        viewModelScope.launch {
            _retryNotice.value = null
            val result = runCatching { target.retry(runId) }.getOrElse {
                VideoSubmitResult.Rejected(
                    VideoErrorCode.NATIVE_EXECUTION_FAILED,
                    "重试请求失败：${it.message ?: it.javaClass.simpleName}",
                )
            }
            when (result) {
                is VideoSubmitResult.Admitted -> {
                    _lastSubmittedRunId.value = result.runId
                    refreshActiveRun()
                }

                is VideoSubmitResult.Rejected ->
                    _retryNotice.value = "重试被拒绝：${result.code.name} — ${result.detail}"
            }
        }
    }

    /** Probe an explicitly configured remote workflow endpoint; never submits a task. */
    fun probeRemote(baseUrl: String, apiKey: String?, allowTargetedCancel: Boolean) {
        val remote = remotePort ?: run {
            _remoteState.value = RemoteUiState.Failed("BACKEND_UNAVAILABLE", "远程探测端口未装配")
            return
        }
        if (baseUrl.isBlank()) {
            _remoteState.value = RemoteUiState.Failed("INPUT_INVALID", "请填写远端工作流 Endpoint")
            return
        }
        viewModelScope.launch {
            _remoteState.value = RemoteUiState.Probing
            val binding = VideoRemoteEndpointBinding(
                endpointId = remoteEndpointId(baseUrl),
                baseUrl = baseUrl.trim(),
                apiKey = apiKey?.takeIf { it.isNotBlank() },
                allowTargetedCancel = allowTargetedCancel,
            )
            _remoteState.value = when (val result = remote.probe(binding)) {
                is VideoRemoteProbeResult.Ready -> RemoteUiState.Ready(result.capabilities)
                VideoRemoteProbeResult.AuthFailed -> RemoteUiState.AuthFailed
                is VideoRemoteProbeResult.Failed -> RemoteUiState.Failed(result.code.name, result.detail)
            }
        }
    }

    /**
     * Explicit remote submit. Local failure never reaches this path automatically; the caller must
     * press the remote action with a configured endpoint. Only an imported API-format workflow revision has
     * the raw API graph the remote executor needs, so the owner rejects native-only revisions.
     */
    fun submitRemote(
        baseUrl: String,
        apiKey: String?,
        allowTargetedCancel: Boolean,
        onResult: (VideoSubmitResult) -> Unit,
    ) {
        val target = port ?: run {
            onResult(VideoSubmitResult.Rejected(VideoErrorCode.BACKEND_UNAVAILABLE, "视频执行链尚未接入"))
            return
        }
        if (baseUrl.isBlank()) {
            onResult(VideoSubmitResult.Rejected(VideoErrorCode.INPUT_INVALID, "请填写远端工作流 Endpoint"))
            return
        }
        viewModelScope.launch {
            val draft = revisionBoundDraft(editor.document)
            when (val frozen = target.saveRevision(draft)) {
                is VideoRevisionResult.Saved -> {
                    val binding = VideoRemoteEndpointBinding(
                        endpointId = remoteEndpointId(baseUrl),
                        baseUrl = baseUrl.trim(),
                        apiKey = apiKey?.takeIf { it.isNotBlank() },
                        allowTargetedCancel = allowTargetedCancel,
                    )
                    val result = target.submit(
                        VideoSubmitCommand(
                            revisionId = frozen.revisionId,
                            backend = com.muyuchat.core.video.contract.VideoBackendKind.REMOTE_COMFY,
                            remoteBinding = binding,
                        ),
                    )
                    if (result is VideoSubmitResult.Admitted) {
                        _lastSubmittedRunId.value = result.runId
                        refreshActiveRun()
                    }
                    onResult(result)
                }

                is VideoRevisionResult.Conflict -> onResult(
                    VideoSubmitResult.Rejected(
                        VideoErrorCode.WORKFLOW_INVALID,
                        "草稿与既有修订 ${frozen.revisionId.value} 内容不一致，请先保存为新修订",
                    ),
                )
            }
        }
    }

    /**
     * Mint a content-addressed revision id for the current draft. Editing a saved draft must not
     * reuse its revision id: revisions are immutable, so the store would reject the changed graph.
     * The id is stable for identical executable content and excludes UI positions/raw source.
     */
    private fun activeCustomLoraBindings(
        targetFamily: com.muyuchat.core.video.contract.VideoLoraFamily,
    ): Pair<List<VideoLoraBinding>, List<String>> {
        val byId = _loraCatalog.value.associateBy { it.id }
        val bindings = mutableListOf<VideoLoraBinding>()
        val triggers = mutableListOf<String>()
        for (sel in _customLoraSelections.value) {
            if (!sel.enabled || sel.clampedWeight <= 0.0) continue
            val entry = byId[sel.id] ?: continue
            if (entry.isBuiltIn && entry.family == com.muyuchat.core.video.contract.VideoLoraFamily.WAN22) continue
            if (entry.family != targetFamily && entry.family != com.muyuchat.core.video.contract.VideoLoraFamily.UNKNOWN) continue
            bindings += VideoLoraBinding(path = entry.filePath, weight = sel.clampedWeight)
            if (entry.triggerWords.isNotBlank()) triggers += entry.triggerWords
        }
        return bindings to triggers
    }

    private fun appendTriggerWordsToPrompt(
        document: VideoWorkflowDocument,
        triggerGroups: List<String>,
    ): VideoWorkflowDocument {
        val tokens = triggerGroups
            .flatMap { it.split(',') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (tokens.isEmpty()) return document
        return document.copy(
            nodes = document.nodes.map { node ->
                if (node.typeId != VideoNodeTypeId.INPUT_TEXT.typeId) {
                    node
                } else {
                    val prompt = (node.params["prompt"] as? VideoNodeValue.TextValue)?.text.orEmpty()
                    val lower = prompt.lowercase()
                    val missing = tokens.filterNot { lower.contains(it.lowercase()) }
                    if (missing.isEmpty()) node
                    else node.copy(
                        params = node.params + (
                            "prompt" to VideoNodeValue.TextValue(
                                listOf(prompt.trim(), missing.joinToString(", "))
                                    .filter { it.isNotEmpty() }
                                    .joinToString(", "),
                            )
                            ),
                    )
                }
            },
        )
    }

    private fun submitMiniMaxH3(
        target: VideoWorkflowPort,
        onResult: (VideoSubmitResult) -> Unit,
    ) {
        viewModelScope.launch {
            val isFlash14b = _miniMaxH3DitMode.value == "flash_14b" || _miniMaxH3DitMode.value == "flash_14b_q6k"
            val customH3 = if (isFlash14b) {
                emptyList<VideoLoraBinding>() to emptyList()
            } else {
                activeCustomLoraBindings(com.muyuchat.core.video.contract.VideoLoraFamily.MINIMAX_H3)
            }
            val loraSpecs = if (isFlash14b) {
                emptyList()
            } else {
                val baseLora = miniMaxH3LoraPathProvider?.invoke(_miniMaxH3Recipe.value)
                    ?.takeIf { it.isNotBlank() }
                    ?.let { listOf(VideoLoraBinding(path = it)) }
                    .orEmpty()
                val selectedStyles = _miniMaxH3StyleLoras.value
                val styleLoras = com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds.ORDERED
                    .filter { it in selectedStyles }
                    .mapNotNull { id ->
                        val path = miniMaxH3AssetPort?.installedStyleLoraPath(id)?.takeIf { it.isNotBlank() }
                            ?: return@mapNotNull null
                        val weight = com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds.DEFAULT_WEIGHTS[id]
                            ?: 0.7
                        VideoLoraBinding(path = path, weight = weight)
                    }
                (baseLora + styleLoras + customH3.first)
                    .distinctBy { it.path }
                    .take(VideoLoraBinding.MAX_ENTRIES)
            }
            val baseDoc = appendTriggerWordsToPrompt(editor.document, customH3.second)
            val draft = revisionBoundDraft(miniMaxH3SubmitDocument(baseDoc))
            val bindings = if (_mode.value == TemplateMode.IMAGE_TO_VIDEO) {
                buildMap {
                    _inputImageUri.value?.takeIf { it.isNotBlank() }?.let { ref ->
                        put(
                            "n_image",
                            VideoInputBinding(
                                nodeId = "n_image",
                                kind = VideoPortKind.IMAGE_REF,
                                reference = ref,
                            ),
                        )
                    }
                }
            } else {
                emptyMap()
            }
            when (val frozen = target.saveRevision(draft)) {
                is VideoRevisionResult.Saved -> {
                    android.util.Log.i(
                        "McaVideoWorkspace",
                        "submit engine=${VideoLocalEngine.MINIMAX_H3} dit=${_miniMaxH3DitMode.value} " +
                            "recipe=${_miniMaxH3Recipe.value} mode=${_mode.value} " +
                            "res=${_miniMaxH3Width.value}x${_miniMaxH3Height.value}x${_miniMaxH3Frames.value} " +
                            "loras=${loraSpecs.size}",
                    )
                    val result = target.submit(
                        VideoSubmitCommand(
                            revisionId = frozen.revisionId,
                            inputBindings = bindings,
                            engine = VideoLocalEngine.MINIMAX_H3,
                            externalBackend = VideoLocalBackend.CPU,
                            loraSpecs = loraSpecs,
                        ),
                    )
                    if (result is VideoSubmitResult.Admitted) {
                        _lastSubmittedRunId.value = result.runId
                        refreshActiveRun()
                    }
                    onResult(result)
                }

                is VideoRevisionResult.Conflict -> {
                    onResult(
                        VideoSubmitResult.Rejected(
                            VideoErrorCode.WORKFLOW_INVALID,
                            "草稿与既有修订 ${frozen.revisionId.value} 内容不一致，请先保存为新修订",
                        ),
                    )
                }
            }
        }
    }

    private fun miniMaxH3SubmitDocument(document: VideoWorkflowDocument): VideoWorkflowDocument {
        val isFlash14b = _miniMaxH3DitMode.value == "flash_14b" || _miniMaxH3DitMode.value == "flash_14b_q6k"
        val recipeId = _miniMaxH3Recipe.value
        val steps = when {
            isFlash14b && (recipeId == "hyperflow_8step" || recipeId == "turbo_8step_v12") -> 8L
            isFlash14b -> 6L
            recipeId == "hyperflow_8step" || recipeId == "turbo_8step_v12" -> 8L
            else -> 4L
        }
        // Empirically, mobile <=544p resolutions require video shift=12/3 (matching sd.cpp default);
        // LightX2V 768p spec uses shift=6/3 at >=960px long edge.
        val flowShift = when {
            isFlash14b -> if (maxOf(_miniMaxH3Width.value, _miniMaxH3Height.value) >= 960) 60L else 120L
            recipeId == "hyperflow_8step" -> 0L
            maxOf(_miniMaxH3Width.value, _miniMaxH3Height.value) >= 960 -> 60L
            else -> 120L
        }
        val w = _miniMaxH3Width.value.toLong()
        val h = _miniMaxH3Height.value.toLong()
        val f = _miniMaxH3Frames.value.toLong()
        return document.copy(
            nodes = document.nodes.map { node ->
                when (node.typeId) {
                    VideoNodeTypeId.WAN_CONDITIONING.typeId -> node.copy(
                        params = node.params +
                            ("width" to VideoNodeValue.LongValue(w)) +
                            ("height" to VideoNodeValue.LongValue(h)) +
                            ("frames" to VideoNodeValue.LongValue(f)),
                    )
                    VideoNodeTypeId.WAN_SAMPLER.typeId -> node.copy(
                        params = node.params +
                            ("steps" to VideoNodeValue.LongValue(steps)) +
                            ("guidance" to VideoNodeValue.DecimalValue(10L, 1)) +
                            ("flow_shift" to VideoNodeValue.DecimalValue(flowShift, 1)) +
                            ("sampler" to VideoNodeValue.TextValue("euler")),
                    )
                    VideoNodeTypeId.ENCODE_MP4.typeId -> node.copy(
                        params = node.params + ("fps" to VideoNodeValue.LongValue(24L)),
                    )
                    else -> node
                }
            },
            metadata = document.metadata + ("minimax_h3.dit_mode" to _miniMaxH3DitMode.value),
        )
    }

    private fun revisionBoundDraft(document: VideoWorkflowDocument): VideoWorkflowDocument {
        val digest = VideoWorkflowCanon.canonicalExecutableSha256(document)
        return document.copy(revisionId = VideoRevisionId("rev-" + digest.take(16)))
    }

    private fun remoteEndpointId(baseUrl: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(baseUrl.trim().toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        return "remote-$digest"
    }

    /** Re-subscribes the run projection after a transport failure (owner stays untouched). */
    fun refreshRuns() {
        startRunsObservation()
    }

    /** Re-subscribes the media projection after a transport failure (owner stays untouched). */
    fun refreshMedia() {
        startMediaObservation()
    }

    /**
     * Deletes the MCA-owned copy through the port. The callback receives the port's real result;
     * the list itself is only changed by the next media projection emission, so a local "deleted"
     * state can never hide a failed deletion.
     */
    fun deleteMedia(mediaId: VideoMediaAssetId, onResult: (VideoDeleteResult) -> Unit) {
        val target = port ?: run {
            onResult(
                VideoDeleteResult.Failed(
                    mediaId = mediaId,
                    code = VideoErrorCode.BACKEND_UNAVAILABLE,
                    detail = "视频媒体库尚未接入",
                ),
            )
            return
        }
        viewModelScope.launch {
            val result = try {
                target.deleteMedia(mediaId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                VideoDeleteResult.Failed(
                    mediaId = mediaId,
                    code = VideoErrorCode.PUBLISH_FAILED,
                    detail = "删除时发生异常：${failure.message ?: failure.javaClass.simpleName}",
                )
            }
            onResult(result)
        }
    }

    /** Loads a previewed/saved import into the editor and persists the new draft. */
    fun loadImportedDocument(document: VideoWorkflowDocument) {
        _nodeTargetOverrides.value = emptyMap()
        editor.resetTo(document)
        _selectedNodeId.value = null
        _lastConnectRejection.value = null
        persistDraft()
    }

    /** Reads/previews an API-format workflow document through the import port. */
    fun previewWorkflowApi(json: String, fileName: String?) {
        importJob?.cancel()
        importJob = viewModelScope.launch {
            previewWorkflowApiNow(json, fileName)
        }
    }

    internal suspend fun previewWorkflowApiNow(json: String, fileName: String?) {
        val target = importPort
        if (target == null) {
            _importState.value = ImportUiState.Rejected(
                fileName = fileName,
                code = VideoErrorCode.BACKEND_UNAVAILABLE,
                diagnostics = emptyList(),
                detail = "工作流导入端口尚未接入",
            )
            return
        }
        if (json.isBlank()) {
            _importState.value = ImportUiState.Rejected(
                fileName = fileName,
                code = null,
                diagnostics = emptyList(),
                detail = "所选文件内容为空",
            )
            return
        }
        _importState.value = ImportUiState.Previewing(fileName)
        val preview = try {
            target.previewWorkflowApi(json, fileName)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            _importState.value = ImportUiState.Rejected(
                fileName = fileName,
                code = null,
                diagnostics = emptyList(),
                detail = "导入预览失败：${failure.message ?: failure.javaClass.simpleName}",
            )
            return
        }
        _importState.value = when (preview) {
            is VideoImportPreview.Ready -> ImportUiState.Preview(
                fileName = fileName,
                json = json,
                document = preview.document,
                runnable = preview.runnable,
                diagnostics = preview.diagnostics,
            )

            is VideoImportPreview.Rejected -> ImportUiState.Rejected(
                fileName = fileName,
                code = preview.code,
                diagnostics = preview.diagnostics,
            )
        }
    }

    /** Records a user binding of an imported ComfyUI LoRA reference to any local catalog entry. */
    fun bindImportedLora(loraName: String, entry: VideoLoraEntry, weight: Double) {
        val preview = _importState.value as? ImportUiState.Preview ?: return
        val clamped = if (weight.isFinite()) weight.coerceIn(0.0, 1.5) else entry.defaultWeight
        val decision = ImportLoraDecision.Bound(
            entryId = entry.id,
            displayName = entry.displayName,
            filePath = entry.filePath,
            weight = clamped,
        )
        _importState.value = preview.copy(loraDecisions = preview.loraDecisions + (loraName to decision))
        setCustomLoraWeight(entry.id, clamped)
    }

    /** Records an explicit user decision to skip a missing ComfyUI LoRA reference on import. */
    fun skipImportedLora(loraName: String) {
        val preview = _importState.value as? ImportUiState.Preview ?: return
        _importState.value = preview.copy(loraDecisions = preview.loraDecisions + (loraName to ImportLoraDecision.Skipped))
    }

    internal fun applyImportLoraDecisions(
        document: VideoWorkflowDocument,
        decisions: Map<String, ImportLoraDecision>,
    ): VideoWorkflowDocument {
        if (decisions.isEmpty()) return document
        val boundSummary = decisions.entries.mapNotNull { (name, decision) ->
            val bound = decision as? ImportLoraDecision.Bound ?: return@mapNotNull null
            "$name=${bound.entryId}@${String.format(java.util.Locale.US, "%.2f", bound.weight)}"
        }.joinToString(";")
        val boundPaths = decisions.entries.mapNotNull { (name, decision) ->
            val bound = decision as? ImportLoraDecision.Bound ?: return@mapNotNull null
            "$name=${bound.filePath}"
        }.joinToString(";")
        val skippedSummary = decisions.entries.mapNotNull { (name, decision) ->
            if (decision is ImportLoraDecision.Skipped) name else null
        }.joinToString(",")
        val updatedMetadata = document.metadata.toMutableMap().apply {
            if (boundSummary.isNotEmpty()) {
                put("comfy.lora_bindings", boundSummary)
                put("comfy.lora_binding_paths", boundPaths)
            } else {
                remove("comfy.lora_bindings")
                remove("comfy.lora_binding_paths")
            }
            if (skippedSummary.isNotEmpty()) {
                put("comfy.lora_skipped", skippedSummary)
            } else {
                remove("comfy.lora_skipped")
            }
        }
        return document.copy(metadata = updatedMetadata)
    }

    /** Saves the currently previewed import as an immutable revision through the port. */
    fun saveImportedRevision(onSaved: ((ImportUiState.Saved) -> Unit)? = null) {
        importJob?.cancel()
        importJob = viewModelScope.launch {
            saveImportedRevisionNow(onSaved)
        }
    }

    internal suspend fun saveImportedRevisionNow(onSaved: ((ImportUiState.Saved) -> Unit)? = null) {
        val preview = _importState.value as? ImportUiState.Preview ?: return
        val target = importPort
        if (target == null) {
            _importState.value = ImportUiState.Rejected(
                fileName = preview.fileName,
                code = VideoErrorCode.BACKEND_UNAVAILABLE,
                diagnostics = emptyList(),
                detail = "工作流导入端口尚未接入",
            )
            return
        }
        _importState.value = ImportUiState.Saving(
            fileName = preview.fileName,
            json = preview.json,
            document = preview.document,
            runnable = preview.runnable,
            diagnostics = preview.diagnostics,
            loraDecisions = preview.loraDecisions,
        )
        val saved = try {
            target.saveWorkflowApiRevision(preview.json, preview.fileName)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            _importState.value = ImportUiState.Rejected(
                fileName = preview.fileName,
                code = null,
                diagnostics = emptyList(),
                detail = "保存修订失败：${failure.message ?: failure.javaClass.simpleName}",
            )
            return
        }
        when (saved) {
            is VideoImportSaveResult.Saved -> {
                preview.loraDecisions.values.filterIsInstance<ImportLoraDecision.Bound>().forEach { bound ->
                    setCustomLoraWeight(bound.entryId, bound.weight)
                }
                val resolvedDoc = applyImportLoraDecisions(saved.document, preview.loraDecisions)
                loadImportedDocument(resolvedDoc)
                val savedState = ImportUiState.Saved(
                    fileName = preview.fileName,
                    revisionId = saved.revisionId,
                    runnable = saved.runnable,
                    diagnostics = saved.diagnostics,
                )
                _importState.value = savedState
                onSaved?.invoke(savedState)
            }

            is VideoImportSaveResult.Rejected -> {
                _importState.value = ImportUiState.Rejected(
                    fileName = preview.fileName,
                    code = saved.code,
                    diagnostics = saved.diagnostics,
                )
            }
        }
    }

    /** Local read/encoding failure before the port is called; never reported as a success. */
    fun failImportedFile(fileName: String?, detail: String) {
        importJob?.cancel()
        _importState.value = ImportUiState.Rejected(
            fileName = fileName,
            code = null,
            diagnostics = emptyList(),
            detail = detail,
        )
    }

    fun dismissImport() {
        if (_importState.value is ImportUiState.Saving) return
        importJob?.cancel()
        _importState.value = ImportUiState.Idle
    }

    private fun startRunsObservation() {
        val target = port ?: return
        runsJob?.cancel()
        runsJob = viewModelScope.launch {
            try {
                target.observeRuns().collect { projections ->
                    if (pendingCachePromptByRun.isNotEmpty()) {
                        projections.forEach { projection ->
                            val prompt = pendingCachePromptByRun[projection.runId] ?: return@forEach
                            when (projection.state) {
                                VideoRunState.SAMPLING,
                                VideoRunState.DECODING,
                                VideoRunState.ENCODING,
                                VideoRunState.PUBLISHING,
                                VideoRunState.COMPLETED,
                                -> {
                                    pendingCachePromptByRun.remove(projection.runId)
                                    markPromptCached(prompt)
                                }
                                VideoRunState.FAILED,
                                VideoRunState.CANCELLED,
                                VideoRunState.INTERRUPTED,
                                -> pendingCachePromptByRun.remove(projection.runId)
                                else -> Unit
                            }
                        }
                    }
                    _runs.value = projections
                    _runsError.value = null
                    refreshActiveRun()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                _runsError.value = failure.message ?: "运行记录读取失败"
            }
        }
    }

    private fun startMediaObservation() {
        val target = port ?: return
        mediaJob?.cancel()
        _mediaLoaded.value = false
        _mediaError.value = null
        mediaJob = viewModelScope.launch {
            try {
                target.observeMedia().collect { projections ->
                    _media.value = projections
                    _mediaLoaded.value = true
                    _mediaError.value = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                _mediaLoaded.value = true
                _mediaError.value = failure.message ?: "作品读取失败"
            }
        }
    }

    private fun refreshActiveRun() {
        val projections = _runs.value
        val submittedRunId = _lastSubmittedRunId.value
        _activeRun.value = projections.firstOrNull { it.runId == submittedRunId }
            ?: projections.firstOrNull()
    }

    private fun restoreDraft(): VideoWorkflowDocument? {
        val saved = savedState.get<String>(KEY_DRAFT)
        if (saved != null) return VideoDraftCodec.decode(saved)
        val durable = runCatching { draftStore?.load() }.getOrNull() ?: return null
        return VideoDraftCodec.decode(durable)
    }

    private fun persistDraft() {
        val encoded = VideoDraftCodec.encode(editor.document)
        savedState[KEY_DRAFT] = encoded
        runCatching { draftStore?.save(encoded) }
    }

    // -------------------------------------------------------------------------
    // Multi-provider Cloud Video API & Hybrid Cloud-Edge DAG state
    // -------------------------------------------------------------------------

    val cloudVideoWired: Boolean get() = cloudVideoPort != null

    private val _executionEngineMode = MutableStateFlow(ExecutionEngineMode.LOCAL)
    val executionEngineMode: StateFlow<ExecutionEngineMode> = _executionEngineMode.asStateFlow()

    private val _cloudMode = MutableStateFlow(CloudVideoMode.TEXT_TO_VIDEO)
    val cloudMode: StateFlow<CloudVideoMode> = _cloudMode.asStateFlow()

    private val cloudRuns = CloudVideoRunOwner(viewModelScope, savedState, cloudVideoPort)
    val cloudProgress = cloudRuns.progress
    val cloudLastResult = cloudRuns.result
    internal val cloudHistory = cloudRuns.history
    internal val cloudHistoryFailed = cloudRuns.historyFailed
    internal fun refreshCloudHistory() = cloudRuns.refresh(cloudSettings.cloudConfig.value)
    internal fun resumeCloudVideo(id: String) = cloudRuns.resume(cloudSettings.cloudConfig.value, id)
    internal fun forgetCloudVideo(id: String) = cloudRuns.forget(cloudSettings.cloudConfig.value, id)
    internal val cloudSettings = CloudVideoSettings(viewModelScope, cloudVideoPort) { config ->
        if (_executionEngineMode.value == ExecutionEngineMode.CLOUD) cloudRuns.restore(config)
    }

    fun setExecutionEngineMode(mode: ExecutionEngineMode) {
        _executionEngineMode.value = mode
        if (mode == ExecutionEngineMode.CLOUD) cloudRuns.restore(cloudSettings.cloudConfig.value)
    }

    fun setCloudMode(mode: CloudVideoMode) {
        _cloudMode.value = mode
        if (mode == CloudVideoMode.TEXT_TO_VIDEO) {
            switchTemplate(TemplateMode.TEXT_TO_VIDEO)
        } else {
            switchTemplate(TemplateMode.IMAGE_TO_VIDEO)
        }
    }

    internal fun advancedRoute(overrides: Map<String, VideoExecutionTarget>) =
        resolveVideoRoute(editor.document, overrides)

    fun submitCloudVideo(advanced: Boolean = false, onFinished: (CloudVideoExecutionResult) -> Unit = {}) {
        val graph = editor.document
        val topology = if (advanced) {
            cloudTopology(graph, _nodeTargetOverrides.value)
                ?: return cloudRuns.reject("UNSUPPORTED_GRAPH", "Unsupported cloud workflow", onFinished)
        } else emptyList()
        val textNode = graph.nodes.firstOrNull { it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId }
        val prompt = (textNode?.params?.get("prompt") as? VideoNodeValue.TextValue)?.text.orEmpty().trim()
        val negPrompt = (textNode?.params?.get("negative_prompt") as? VideoNodeValue.TextValue)?.text.orEmpty().trim()
        val mode = when {
            !advanced -> _cloudMode.value
            topology.any { it.typeId == VideoNodeTypeId.INPUT_IMAGE.typeId } -> CloudVideoMode.IMAGE_TO_VIDEO
            else -> CloudVideoMode.TEXT_TO_VIDEO
        }
        if (prompt.isEmpty() && mode == CloudVideoMode.TEXT_TO_VIDEO) {
            return cloudRuns.reject("EMPTY_PROMPT", "Prompt is required", onFinished)
        }
        val firstFrame = if (mode != CloudVideoMode.TEXT_TO_VIDEO) _inputImageUri.value else null
        val lastFrame = if (mode == CloudVideoMode.FIRST_LAST_FRAME) _miniMaxH3EndImageUri.value else null
        if (mode != CloudVideoMode.TEXT_TO_VIDEO && firstFrame.isNullOrBlank() ||
            mode == CloudVideoMode.FIRST_LAST_FRAME && lastFrame.isNullOrBlank()) {
            return cloudRuns.reject("MISSING_FRAME", "Missing input frame", onFinished)
        }
        val condition = graph.nodes.firstOrNull { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }
        val req = CloudVideoRequest(
            workflow = topology,
            seed = if (advanced) (condition?.params?.get("seed") as? VideoNodeValue.LongValue)?.value else null,
            prompt = prompt,
            negativePrompt = negPrompt,
            mode = mode,
            aspectRatio = cloudSettings.cloudAspectRatio.value,
            resolution = cloudSettings.cloudResolution.value,
            durationSec = cloudSettings.cloudDurationSec.value,
            generateAudio = cloudSettings.cloudGenerateAudio.value && cloudSettings.cloudCapabilities.value.supportsAudio,
            firstFrameUri = firstFrame,
            lastFrameUri = lastFrame,
        )
        cloudRuns.start(cloudSettings.cloudConfig.value, req, done = onFinished)
    }

    fun cancelCloudVideo() = cloudRuns.cancel()

    fun setNodeExecutionTarget(nodeId: String, target: VideoExecutionTarget) {
        _nodeTargetOverrides.value = _nodeTargetOverrides.value + (nodeId to target)
    }

    fun currentDagPlan(): VideoDagPlanResult {
        val specs = VideoDagPlanner.fromWorkflowDocument(editor.document, _nodeTargetOverrides.value)
        return VideoDagPlanner.planWaves(specs)
    }

    fun downstreamNodesForRerun(nodeId: String): Set<String> {
        val specs = VideoDagPlanner.fromWorkflowDocument(editor.document, _nodeTargetOverrides.value)
        return VideoDagPlanner.downstreamNodeIds(specs, nodeId)
    }

    companion object {
        private const val KEY_DRAFT = "video.workspace.draft"
        private const val KEY_INPUT_IMAGE = "video.workspace.input_image"
    }
}
