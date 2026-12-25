package com.muyuchat.feature.video.workspace

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.muyuchat.core.video.contract.CloudVideoPort
import com.muyuchat.core.video.contract.MiniMaxH3AssetPort
import com.muyuchat.core.video.contract.VideoI2vHandoffPort
import com.muyuchat.core.video.contract.VideoImportPort
import com.muyuchat.core.video.contract.VideoModelAssetPort
import com.muyuchat.core.video.contract.VideoPromptExpanderPort
import com.muyuchat.core.video.contract.VideoRecentImagesPort
import com.muyuchat.core.video.contract.VideoRemoteProbePort
import com.muyuchat.core.video.contract.VideoRifeAssetPort
import com.muyuchat.core.video.contract.VideoWorkflowPort
import com.muyuchat.feature.video.workspace.ui.VideoWorkspaceScreen

/**
 * Public entry point of the native video workspace tab (proposal
 * mca-native-video-workflow-v1 §9).
 *
 * The app composition root supplies the process owner's [VideoWorkflowPort] and the workflow
 * [VideoImportPort]; the page itself only sends intents and observes read-only projections.
 * `port == null` / `importPort == null` are explicit unwired states: editing works, execution
 * and import are honestly refused, and nothing fabricates progress, placeholders or a fake
 * runtime.
 *
 * Leaving this page never cancels a run; re-entering must reuse the same owner. The V1-05 slice
 * adds the published-video library (playback/share/save-as/delete) and the API-format workflow import
 * preview on top of the V0-03 editor shell.
 */
@Composable
fun VideoWorkspaceRoute(
    port: VideoWorkflowPort?,
    importPort: VideoImportPort?,
    remoteProbePort: VideoRemoteProbePort?,
    modelAssetPort: VideoModelAssetPort?,
    enginePreference: VideoExperimentalEnginePreference? = null,
    /** Installed Turbo LoRA for the external engine; null when the composition root has none. */
    turboLoraPathProvider: (() -> String?)? = null,
    /** Whether optional RIFE frame-interpolation weights are installed; null reports unavailable. */
    rifeModelInstalledProvider: (() -> Boolean)? = null,
    /** Process-scoped optional RIFE ONNX downloader; null disables in-app download cleanly. */
    rifeAssetPort: VideoRifeAssetPort? = null,
    /** Process-scoped optional MiniMax-H3 audiovisual pack downloader. */
    miniMaxH3AssetPort: MiniMaxH3AssetPort? = null,
    /** Resolves an installed MiniMax-H3 LoRA file path for a recipe id. */
    miniMaxH3LoraPathProvider: ((String) -> String?)? = null,
    /** Durable draft store; null keeps saved-state-only persistence. */
    draftStore: VideoDraftStore? = null,
    /** Optional chat-LLM-backed prompt expander; null reports unavailable honestly. */
    promptExpander: VideoPromptExpanderPort? = null,
    /** Read-only port exposing recent local generated images for I2V quick-pick. */
    recentImagesPort: VideoRecentImagesPort? = null,
    /** One-shot handoff port for T2I → I2V direct jump. */
    i2vHandoffPort: VideoI2vHandoffPort? = null,
    /** Multi-provider async Cloud Video API port (explicit user selection only). */
    cloudVideoPort: CloudVideoPort? = null,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel: VideoWorkspaceViewModel = viewModel(
        factory = videoWorkspaceViewModelFactory(
            port,
            importPort,
            remoteProbePort,
            modelAssetPort,
            enginePreference,
            turboLoraPathProvider,
            rifeModelInstalledProvider,
            rifeAssetPort,
            miniMaxH3AssetPort,
            miniMaxH3LoraPathProvider,
            draftStore,
            promptExpander,
            recentImagesPort,
            i2vHandoffPort,
            cloudVideoPort,
        ),
    )
    VideoWorkspaceScreen(
        viewModel = viewModel,
        onExit = onExit,
        modifier = modifier,
    )
}

private fun videoWorkspaceViewModelFactory(
    port: VideoWorkflowPort?,
    importPort: VideoImportPort?,
    remoteProbePort: VideoRemoteProbePort?,
    modelAssetPort: VideoModelAssetPort?,
    enginePreference: VideoExperimentalEnginePreference?,
    turboLoraPathProvider: (() -> String?)?,
    rifeModelInstalledProvider: (() -> Boolean)?,
    rifeAssetPort: VideoRifeAssetPort?,
    miniMaxH3AssetPort: MiniMaxH3AssetPort?,
    miniMaxH3LoraPathProvider: ((String) -> String?)?,
    draftStore: VideoDraftStore?,
    promptExpander: VideoPromptExpanderPort?,
    recentImagesPort: VideoRecentImagesPort?,
    i2vHandoffPort: VideoI2vHandoffPort?,
    cloudVideoPort: CloudVideoPort?,
): ViewModelProvider.Factory = viewModelFactory {
    initializer {
        VideoWorkspaceViewModel(
            savedState = createSavedStateHandle(),
            port = port,
            importPort = importPort,
            remotePort = remoteProbePort,
            modelAssetPort = modelAssetPort,
            enginePreference = enginePreference,
            turboLoraPathProvider = turboLoraPathProvider,
            rifeModelInstalledProvider = rifeModelInstalledProvider,
            rifeAssetPort = rifeAssetPort,
            miniMaxH3AssetPort = miniMaxH3AssetPort,
            miniMaxH3LoraPathProvider = miniMaxH3LoraPathProvider,
            draftStore = draftStore,
            promptExpander = promptExpander,
            recentImagesPort = recentImagesPort,
            i2vHandoffPort = i2vHandoffPort,
            cloudVideoPort = cloudVideoPort,
        )
    }
}
