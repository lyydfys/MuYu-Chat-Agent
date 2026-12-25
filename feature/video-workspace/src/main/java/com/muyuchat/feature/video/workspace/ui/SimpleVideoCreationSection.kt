package com.muyuchat.feature.video.workspace.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.video.contract.VideoModelAssetPhase
import com.muyuchat.core.video.contract.VideoNodeTypeId
import com.muyuchat.core.video.contract.VideoNodeValue
import com.muyuchat.core.video.contract.VideoRifeAssetPhase
import com.muyuchat.feature.video.workspace.R
import com.muyuchat.feature.video.workspace.VideoAspectRatioPreset
import com.muyuchat.feature.video.workspace.VideoDurationPreset
import com.muyuchat.feature.video.workspace.VideoInterpolationPreset
import com.muyuchat.feature.video.workspace.VideoQualitySpeedPreset
import com.muyuchat.feature.video.workspace.VideoResolutionTier
import com.muyuchat.feature.video.workspace.VideoSamplerPreset
import com.muyuchat.feature.video.workspace.VideoWorkspaceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Consumer-friendly, one-sentence video creation surface (modeled after mainstream simple video
 * composers). Every control edits the exact same underlying [com.muyuchat.core.video.contract.VideoWorkflowDocument]
 * draft and preferences that Advanced mode renders as a node graph — zero duplicate state and zero
 * hidden business rules.
 */
@Composable
internal fun SimpleVideoCreationSection(
    viewModel: VideoWorkspaceViewModel,
    mode: VideoWorkspaceViewModel.TemplateMode,
    inputImageUri: String?,
    externalEngineEnabled: Boolean,
    fullVaeDecode: Boolean,
    interpolationFactor: Int,
    teBackend: String,
    onPickImage: () -> Unit,
    onClearImage: () -> Unit,
    onUseExamplePrompt: (String) -> Unit,
    onSwitchToAdvanced: () -> Unit,
    onPickEndFrame: () -> Unit = {},
    onImportLora: () -> Unit = {},
    onExpandPrompt: () -> Unit = {},
    promptExpanding: Boolean = false,
    recentImages: List<com.muyuchat.core.video.contract.VideoRecentImage> = emptyList(),
    recentImagesWired: Boolean = false,
    onSelectRecentImage: (com.muyuchat.core.video.contract.VideoRecentImage) -> Unit = {},
    onApplyRecentImagePrompt: (com.muyuchat.core.video.contract.VideoRecentImage) -> Unit = {},
    recentImageFeedback: String? = null,
    recentPromptCandidate: com.muyuchat.core.video.contract.VideoRecentImage? = null,
    modifier: Modifier = Modifier,
) {
    val modelAssets by viewModel.modelAssets.collectAsStateWithLifecycle()
    val modelPhase = modelAssets?.phase
    val showCompactModelBar = modelPhase == null ||
        modelPhase == VideoModelAssetPhase.UNKNOWN ||
        modelPhase == VideoModelAssetPhase.CHECKING ||
        modelPhase == VideoModelAssetPhase.VERIFYING ||
        modelPhase == VideoModelAssetPhase.READY
    var showModelDetails by rememberSaveable { mutableStateOf(false) }

    val document = viewModel.document()
    val textNode = document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId }
    val condNode = document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }
    val samplerNode = document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId }
    val encodeNode = document.nodes.firstOrNull { it.typeId == VideoNodeTypeId.ENCODE_MP4.typeId }

    val prompt = (textNode?.params?.get("prompt") as? VideoNodeValue.TextValue)?.text.orEmpty()
    val negativePrompt = (textNode?.params?.get("negative_prompt") as? VideoNodeValue.TextValue)?.text.orEmpty()
    val modelFamily by viewModel.videoModelFamily.collectAsStateWithLifecycle()
    val h3DitMode by viewModel.miniMaxH3DitMode.collectAsStateWithLifecycle()
    val h3UpscaleMode by viewModel.miniMaxH3UpscaleMode.collectAsStateWithLifecycle()
    val h3FaceRestore by viewModel.miniMaxH3FaceRestoreEnabled.collectAsStateWithLifecycle()
    val h3AudioEnabled by viewModel.miniMaxH3AudioEnabled.collectAsStateWithLifecycle()
    val h3EndImageUri by viewModel.miniMaxH3EndImageUri.collectAsStateWithLifecycle()
    val wan22DitQuant by viewModel.wan22DitQuant.collectAsStateWithLifecycle()
    val postEnhanceEnabled by viewModel.videoPostEnhanceEnabled.collectAsStateWithLifecycle()
    val preferHevc by viewModel.preferHevcEncoding.collectAsStateWithLifecycle()
    val loraCatalog by viewModel.loraCatalog.collectAsStateWithLifecycle()
    val loraSelections by viewModel.customLoraSelections.collectAsStateWithLifecycle()
    val executionEngineMode by viewModel.executionEngineMode.collectAsStateWithLifecycle()
    val cloudConfig by viewModel.cloudSettings.cloudConfig.collectAsStateWithLifecycle()
    val cloudCapabilities by viewModel.cloudSettings.cloudCapabilities.collectAsStateWithLifecycle()
    val cloudModels by viewModel.cloudSettings.cloudModels.collectAsStateWithLifecycle()
    val cloudModelsLoading by viewModel.cloudSettings.cloudModelsLoading.collectAsStateWithLifecycle()
    val cloudProbeResult by viewModel.cloudSettings.cloudProbeResult.collectAsStateWithLifecycle()
    val cloudProbing by viewModel.cloudSettings.cloudProbing.collectAsStateWithLifecycle()
    val cloudMode by viewModel.cloudMode.collectAsStateWithLifecycle()
    val cloudAspectRatio by viewModel.cloudSettings.cloudAspectRatio.collectAsStateWithLifecycle()
    val cloudResolution by viewModel.cloudSettings.cloudResolution.collectAsStateWithLifecycle()
    val cloudDurationSec by viewModel.cloudSettings.cloudDurationSec.collectAsStateWithLifecycle()
    val cloudGenerateAudio by viewModel.cloudSettings.cloudGenerateAudio.collectAsStateWithLifecycle()
    val cloudProgress by viewModel.cloudProgress.collectAsStateWithLifecycle()
    val cloudLastResult by viewModel.cloudLastResult.collectAsStateWithLifecycle()
    val isCloudEngine = executionEngineMode == VideoWorkspaceViewModel.ExecutionEngineMode.CLOUD
    var showLocalPostProcess by rememberSaveable { mutableStateOf(false) }
    val isH3Selected = modelFamily == "minimax_h3"
    val h3EtaSeconds = if (isH3Selected) viewModel.estimateCurrentEtaSeconds() else 0
    val localContext = LocalContext.current
    LaunchedEffect(inputImageUri, isH3Selected) {
        if (!inputImageUri.isNullOrBlank()) {
            val dims = withContext(Dispatchers.IO) { readImageAspectRatio(localContext, inputImageUri) }
            if (dims != null) {
                if (isH3Selected) {
                    val (hw, hh) = com.muyuchat.feature.video.workspace.MiniMaxH3EtaEstimator.closestH3Resolution(dims.first, dims.second)
                    viewModel.setMiniMaxH3Resolution(hw, hh)
                } else {
                    val matched = com.muyuchat.feature.video.workspace.MiniMaxH3EtaEstimator.closestWanAspect(dims.first, dims.second)
                    viewModel.applyAspectRatio(matched)
                }
            }
        }
    }
    val width = (condNode?.params?.get("width") as? VideoNodeValue.LongValue)?.value ?: 480L
    val height = (condNode?.params?.get("height") as? VideoNodeValue.LongValue)?.value ?: 832L
    val frames = (condNode?.params?.get("frames") as? VideoNodeValue.LongValue)?.value ?: 5L
    val fps = (encodeNode?.params?.get("fps") as? VideoNodeValue.LongValue)?.value ?: 24L
    val steps = (samplerNode?.params?.get("steps") as? VideoNodeValue.LongValue)?.value ?: 4L
    val sampler = (samplerNode?.params?.get("sampler") as? VideoNodeValue.TextValue)?.text ?: "euler"

    val activeTier = VideoResolutionTier.matching(width, height)
    val activeAspect = VideoAspectRatioPreset.matching(width, height)
    val activeDuration = VideoDurationPreset.matching(frames)
    val activeQuality = VideoQualitySpeedPreset.matching(externalEngineEnabled, fullVaeDecode, steps)
    val activeSampler = VideoSamplerPreset.matching(sampler)
    val activeInterp = VideoInterpolationPreset.matching(interpolationFactor)
    val turboReady = viewModel.isTurboLoraInstalled()
    val cachedPromptHashes by viewModel.cachedPromptHashes.collectAsStateWithLifecycle()
    val promptCached = externalEngineEnabled && cachedPromptHashes.isNotEmpty() && viewModel.isPromptLikelyCached(prompt)
    val rifeAssetState by viewModel.rifeAssets.collectAsStateWithLifecycle()
    val rifeReady = rifeAssetState?.ready ?: viewModel.isRifeModelInstalled()
    val durationText = if (fps > 0L) String.format(Locale.US, "%.1f", frames.toDouble() / fps.toDouble()) else "0.0"
    val etaSeconds = estimateVideoSeconds(
        width = width,
        height = height,
        frames = frames,
        steps = steps,
        fullVaeDecode = fullVaeDecode,
        interpFactor = if (rifeReady) activeInterp.factor else 1,
        promptCached = promptCached,
        openClTeEnabled = externalEngineEnabled && teBackend != "cpu",
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("video.simple_creation"),
    ) {
        // Doubao / Gemini-style top engine toggle: Local Offline vs Cloud Fast API
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PresetPill(
                label = stringResource(R.string.video_engine_switch_local),
                selected = !isCloudEngine,
                onClick = { viewModel.setExecutionEngineMode(VideoWorkspaceViewModel.ExecutionEngineMode.LOCAL) },
                modifier = Modifier.weight(1f).testTag("video.engine_switch_local"),
            )
            PresetPill(
                label = stringResource(R.string.video_engine_switch_cloud),
                selected = isCloudEngine,
                onClick = { viewModel.setExecutionEngineMode(VideoWorkspaceViewModel.ExecutionEngineMode.CLOUD) },
                modifier = Modifier.weight(1f).testTag("video.engine_switch_cloud"),
            )
        }

        if (isCloudEngine) {
            VideoCloudConfigCard(
                config = cloudConfig,
                models = cloudModels,
                modelsLoading = cloudModelsLoading,
                probeResult = cloudProbeResult,
                probing = cloudProbing,
                onSelectProtocol = viewModel.cloudSettings::selectCloudProtocol,
                onUpdateConfig = viewModel.cloudSettings::updateCloudConfig,
                onFetchModels = viewModel.cloudSettings::refreshCloudModels,
                onProbe = viewModel.cloudSettings::probeCloudConnection,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else if (showCompactModelBar) {
            // Keep a single fixed-height bar during CHECKING/VERIFYING/READY so the controls below never
            // shift vertically once verification completes; only auto-expand when user action is needed.
            CompactModelStatusBar(
                phase = modelPhase,
                expanded = showModelDetails,
                onToggle = { showModelDetails = !showModelDetails },
                modifier = Modifier.padding(top = 8.dp),
            )
            if (showModelDetails) {
                VideoModelAssetsSection(viewModel)
            }
        } else {
            VideoModelAssetsSection(viewModel)
        }

        // Main composer card: optional first-frame picker + one-sentence prompt + inspiration chips.
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = McaShape.Card,
            border = BorderStroke(McaHairline.Width, McaHairline.default()),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false)
                .testTag("video.simple_composer_card"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp)
                    .animateContentSize(McaMotion.sizeChangePx),
            ) {
                val showFirstFrame = if (isCloudEngine) {
                    cloudMode != com.muyuchat.core.video.contract.CloudVideoMode.TEXT_TO_VIDEO
                } else {
                    mode == VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO
                }
                if (showFirstFrame) {
                    SimpleFirstFramePicker(
                        uriString = inputImageUri,
                        onPick = onPickImage,
                        onClear = onClearImage,
                    )
                    if (isCloudEngine && cloudMode == com.muyuchat.core.video.contract.CloudVideoMode.FIRST_LAST_FRAME) {
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            McaButton(
                                onClick = onPickEndFrame,
                                style = McaButtonStyle.Outlined,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.video_cloud_end_frame_pick))
                            }
                            if (!h3EndImageUri.isNullOrBlank()) {
                                McaButton(
                                    onClick = { viewModel.setMiniMaxH3EndImageUri(null) },
                                    style = McaButtonStyle.Text,
                                ) {
                                    Text(stringResource(R.string.video_cloud_end_frame_clear))
                                }
                            }
                        }
                    }
                    if (recentImagesWired || recentImages.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        VideoRecentImagesStrip(
                            recentImages = recentImages,
                            selectedUriString = inputImageUri,
                            onSelectImage = onSelectRecentImage,
                            onApplyImagePrompt = onApplyRecentImagePrompt,
                            feedbackText = recentImageFeedback,
                            promptApplyCandidate = recentPromptCandidate,
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                }

                val expandPromptLabel = stringResource(
                    if (promptExpanding) R.string.video_simple_expand_prompt_loading
                    else R.string.video_simple_expand_prompt,
                )
                val expandPromptA11y = stringResource(R.string.video_simple_expand_prompt_a11y)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        McaIcons.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(McaIconSize.S),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.video_simple_prompt_label),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    if (textNode != null) {
                        A11yLabeledControl(
                            contentDescription = expandPromptA11y,
                            enabled = !promptExpanding,
                            onClick = onExpandPrompt,
                        ) {
                            McaButton(
                                onClick = onExpandPrompt,
                                style = McaButtonStyle.Text,
                                enabled = !promptExpanding,
                                loading = promptExpanding,
                                modifier = Modifier.testTag("video.simple_expand_prompt"),
                            ) {
                                Text(expandPromptLabel)
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        stringResource(R.string.video_simple_prompt_counter, prompt.length),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(8.dp))

                if (textNode != null) {
                    McaTextField(
                        value = prompt,
                        onValueChange = { viewModel.updatePrompt(it) },
                        placeholder = {
                            Text(
                                stringResource(R.string.video_simple_prompt_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        },
                        minLines = 2,
                        maxLines = 5,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("video.simple_prompt_input"),
                    )
                } else {
                    Text(
                        stringResource(R.string.video_simple_prompt_no_text_node),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Spacer(Modifier.height(6.dp))
                SimpleNegativePromptDrawer(
                    negativePrompt = negativePrompt,
                    onNegativePromptChange = { viewModel.updateNegativePrompt(it) },
                )

                Spacer(Modifier.height(8.dp))
                SimpleSceneTemplatesRow(
                    onApplyTemplate = { template ->
                        viewModel.applySceneTemplate(template)
                    },
                )

                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.video_simple_examples_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VideoUsageCopy.promptExamples.forEach { example ->
                        QuickExampleChip(
                            title = example.title,
                            onClick = { onUseExamplePrompt(example.prompt) },
                        )
                    }
                }
                if (mode == VideoWorkspaceViewModel.TemplateMode.TEXT_TO_VIDEO) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.video_simple_i2v_tip),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("video.simple_i2v_tip"),
                    )
                }
            }
        }

        if (isCloudEngine) {
            SimpleCloudOptionsCard(
                cloudMode = cloudMode,
                capabilities = cloudCapabilities,
                aspectRatio = cloudAspectRatio,
                resolution = cloudResolution,
                durationSec = cloudDurationSec,
                generateAudio = cloudGenerateAudio,
                progress = cloudProgress,
                lastResult = cloudLastResult,
                onSelectMode = viewModel::setCloudMode,
                onSelectAspectRatio = viewModel.cloudSettings::setCloudAspectRatio,
                onSelectResolution = viewModel.cloudSettings::setCloudResolution,
                onSelectDurationSec = viewModel.cloudSettings::setCloudDurationSec,
                onToggleAudio = viewModel.cloudSettings::setCloudGenerateAudio,
                onCancelCloud = viewModel::cancelCloudVideo,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
        // One-tap local parameters card: aspect ratio, duration (4k+1 frames), speed/quality profile.
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = McaShape.Card,
            border = BorderStroke(McaHairline.Width, McaHairline.default()),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false)
                .testTag("video.simple_options_card"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                OptionGroup(label = stringResource(R.string.video_simple_tier_label)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PresetPill(
                            label = stringResource(R.string.video_simple_tier_draft),
                            selected = activeTier == VideoResolutionTier.DRAFT_320P,
                            onClick = { viewModel.applyResolutionTier(VideoResolutionTier.DRAFT_320P) },
                            modifier = Modifier.weight(1f).testTag("video.simple_tier_320p"),
                        )
                        PresetPill(
                            label = stringResource(R.string.video_simple_tier_standard),
                            selected = activeTier == VideoResolutionTier.STANDARD_480P,
                            onClick = { viewModel.applyResolutionTier(VideoResolutionTier.STANDARD_480P) },
                            modifier = Modifier.weight(1f).testTag("video.simple_tier_480p"),
                        )
                    }
                }

                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )

                OptionGroup(label = stringResource(R.string.video_simple_aspect_label)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PresetPill(
                            label = stringResource(R.string.video_simple_aspect_portrait),
                            selected = activeAspect == VideoAspectRatioPreset.PORTRAIT_9_16,
                            onClick = { viewModel.applyAspectRatio(VideoAspectRatioPreset.PORTRAIT_9_16) },
                            modifier = Modifier.weight(1f).testTag("video.simple_aspect_portrait"),
                        )
                        PresetPill(
                            label = stringResource(R.string.video_simple_aspect_landscape),
                            selected = activeAspect == VideoAspectRatioPreset.LANDSCAPE_16_9,
                            onClick = { viewModel.applyAspectRatio(VideoAspectRatioPreset.LANDSCAPE_16_9) },
                            modifier = Modifier.weight(1f).testTag("video.simple_aspect_landscape"),
                        )
                        PresetPill(
                            label = stringResource(R.string.video_simple_aspect_square),
                            selected = activeAspect == VideoAspectRatioPreset.SQUARE_1_1,
                            onClick = { viewModel.applyAspectRatio(VideoAspectRatioPreset.SQUARE_1_1) },
                            modifier = Modifier.weight(1f).testTag("video.simple_aspect_square"),
                        )
                    }
                }

                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )

                OptionGroup(label = stringResource(R.string.video_simple_duration_label)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VideoDurationPreset.entries.forEach { preset ->
                            val seconds = preset.formattedSecondsAt(fps)
                            val label = stringResource(R.string.video_simple_duration_chip, seconds)
                            val a11y = stringResource(
                                R.string.video_simple_duration_chip_a11y,
                                preset.frames.toInt(),
                                seconds,
                                fps.toInt(),
                            )
                            PresetPill(
                                label = label,
                                selected = activeDuration == preset,
                                onClick = { viewModel.applyDuration(preset) },
                                contentDescriptionOverride = a11y,
                                modifier = Modifier.testTag("video.simple_duration_${preset.frames}"),
                            )
                        }
                    }
                }

                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )

                OptionGroup(label = stringResource(R.string.video_simple_quality_label)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            QualityOptionCard(
                                title = stringResource(R.string.video_simple_quality_fast),
                                subtitle = stringResource(R.string.video_simple_quality_fast_desc),
                                icon = McaIcons.Bolt,
                                selected = activeQuality == VideoQualitySpeedPreset.FAST_TURBO,
                                onClick = { viewModel.applyQualitySpeed(VideoQualitySpeedPreset.FAST_TURBO) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .testTag("video.simple_quality_fast"),
                            )
                            QualityOptionCard(
                                title = stringResource(R.string.video_simple_quality_balanced),
                                subtitle = stringResource(R.string.video_simple_quality_balanced_desc),
                                icon = McaIcons.Tune,
                                selected = activeQuality == VideoQualitySpeedPreset.BALANCED_TURBO_6,
                                onClick = { viewModel.applyQualitySpeed(VideoQualitySpeedPreset.BALANCED_TURBO_6) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .testTag("video.simple_quality_balanced"),
                            )
                        }
                        QualityOptionCard(
                            title = stringResource(R.string.video_simple_quality_hq),
                            subtitle = stringResource(R.string.video_simple_quality_hq_desc),
                            icon = McaIcons.AutoAwesome,
                            selected = !isH3Selected && activeQuality == VideoQualitySpeedPreset.QUALITY_FULL_VAE,
                            onClick = { viewModel.applyQualitySpeed(VideoQualitySpeedPreset.QUALITY_FULL_VAE) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("video.simple_quality_hq"),
                        )
                        QualityOptionCard(
                            title = stringResource(R.string.video_simple_quality_h3_title),
                            subtitle = stringResource(R.string.video_simple_quality_h3_desc),
                            icon = McaIcons.AutoAwesome,
                            selected = isH3Selected,
                            onClick = { viewModel.selectSimpleMiniMaxH3Preset() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("video.simple_quality_minimax_h3"),
                        )
                    }
                }

                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )

                OptionGroup(label = stringResource(R.string.video_simple_sampler_label)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PresetPill(
                            label = stringResource(R.string.video_simple_sampler_lcm),
                            selected = activeSampler == VideoSamplerPreset.LCM,
                            onClick = { viewModel.applySampler(VideoSamplerPreset.LCM) },
                            modifier = Modifier.weight(1f).testTag("video.simple_sampler_lcm"),
                        )
                        PresetPill(
                            label = stringResource(R.string.video_simple_sampler_dpm2m),
                            selected = activeSampler == VideoSamplerPreset.DPM_PP_2M,
                            onClick = { viewModel.applySampler(VideoSamplerPreset.DPM_PP_2M) },
                            modifier = Modifier.weight(1f).testTag("video.simple_sampler_dpm2m"),
                        )
                        PresetPill(
                            label = stringResource(R.string.video_simple_sampler_euler),
                            selected = activeSampler == VideoSamplerPreset.EULER,
                            onClick = { viewModel.applySampler(VideoSamplerPreset.EULER) },
                            modifier = Modifier.weight(1f).testTag("video.simple_sampler_euler"),
                        )
                    }
                }

                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )

                OptionGroup(label = stringResource(R.string.video_simple_interp_label)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PresetPill(
                            label = stringResource(R.string.video_simple_interp_off),
                            selected = activeInterp == VideoInterpolationPreset.OFF,
                            onClick = { viewModel.setInterpolationFactor(VideoInterpolationPreset.OFF.factor) },
                            modifier = Modifier.weight(1f).testTag("video.simple_interp_1"),
                        )
                        PresetPill(
                            label = stringResource(R.string.video_simple_interp_x2),
                            selected = activeInterp == VideoInterpolationPreset.X2,
                            onClick = { viewModel.setInterpolationFactor(VideoInterpolationPreset.X2.factor) },
                            modifier = Modifier.weight(1f).testTag("video.simple_interp_2"),
                        )
                        PresetPill(
                            label = stringResource(R.string.video_simple_interp_x3),
                            selected = activeInterp == VideoInterpolationPreset.X3,
                            onClick = { viewModel.setInterpolationFactor(VideoInterpolationPreset.X3.factor) },
                            modifier = Modifier.weight(1f).testTag("video.simple_interp_3"),
                        )
                    }
                }

                val baseSummary = if (turboReady) {
                    stringResource(
                        R.string.video_simple_summary_turbo_on,
                        width.toInt(),
                        height.toInt(),
                        frames.toInt(),
                        durationText,
                        steps.toInt(),
                    )
                } else {
                    stringResource(
                        R.string.video_simple_summary_turbo_off,
                        width.toInt(),
                        height.toInt(),
                        frames.toInt(),
                        durationText,
                        steps.toInt(),
                    )
                }
                val interpNote = if (activeInterp.factor > 1 && rifeReady) {
                    val outFrames = activeInterp.outputFrames(frames)
                    val outSec = if (fps > 0L) String.format(Locale.US, "%.1f", outFrames.toDouble() / fps.toDouble()) else "0.0"
                    stringResource(R.string.video_simple_interp_note, outFrames.toInt(), outSec)
                } else {
                    ""
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = baseSummary + interpNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("video.simple_summary"),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.video_simple_eta_line, formatEtaLabel(etaSeconds)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("video.simple_eta"),
                        )
                        if (promptCached) {
                            Text(
                                text = stringResource(R.string.video_simple_cache_hit_hint),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.testTag("video.simple_cache_hit_hint"),
                            )
                        }
                    }
                    if (activeInterp.factor > 1 && !rifeReady) {
                        val rifePhase = rifeAssetState?.phase
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val statusText = when (rifePhase) {
                                VideoRifeAssetPhase.DOWNLOADING -> stringResource(
                                    R.string.video_simple_interp_downloading,
                                    formatVideoBytes(rifeAssetState?.downloadedBytes ?: 0L),
                                    formatVideoBytes(rifeAssetState?.totalBytes ?: 0L),
                                )
                                VideoRifeAssetPhase.VERIFYING -> stringResource(R.string.video_simple_interp_verifying)
                                VideoRifeAssetPhase.FAILED -> stringResource(
                                    R.string.video_simple_interp_download_failed,
                                    rifeAssetState?.message.orEmpty(),
                                )
                                else -> stringResource(R.string.video_simple_interp_missing)
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (rifePhase == VideoRifeAssetPhase.DOWNLOADING || rifePhase == VideoRifeAssetPhase.VERIFYING) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                                modifier = Modifier.testTag("video.simple_interp_missing"),
                            )
                            if (viewModel.rifeDownloadWired && rifeAssetState?.active != true) {
                                McaButton(
                                    onClick = viewModel::downloadRifeModel,
                                    style = McaButtonStyle.Outlined,
                                    modifier = Modifier
                                        .heightIn(min = 40.dp)
                                        .testTag("video.simple_interp_download"),
                                ) {
                                    Text(stringResource(R.string.video_simple_interp_download_cta))
                                }
                            }
                        }
                    }
                    if (frames >= 33L) {
                        Text(
                            text = stringResource(R.string.video_simple_high_ram_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("video.simple_high_ram_note"),
                        )
                    }
                }
            }
        }

        // Keep Simple Mode clean like Doubao/Gemini: tuck engineering post-processing toggles in a drawer
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button) { showLocalPostProcess = !showLocalPostProcess }
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .testTag("video.simple_more_postprocess_toggle"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    if (showLocalPostProcess) R.string.video_simple_more_postprocess_hide
                    else R.string.video_simple_more_postprocess_show,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (showLocalPostProcess) "▲" else "▼",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (showLocalPostProcess) {
            SimpleLoraAndPostProcessCard(
                modelFamily = modelFamily,
                ditMode = h3DitMode,
                loraEntries = loraCatalog,
                loraSelections = loraSelections,
                rifeFactor = interpolationFactor,
                upscaleMode = h3UpscaleMode,
                faceRestoreEnabled = h3FaceRestore,
                audioEnabled = h3AudioEnabled,
                wan22DitQuant = wan22DitQuant,
                postEnhanceEnabled = postEnhanceEnabled,
                preferHevc = preferHevc,
                etaSeconds = h3EtaSeconds,
                endImageUri = h3EndImageUri,
                isImageToVideo = mode == VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO,
                onToggleLora = { entry -> viewModel.toggleCustomLora(entry.id, entry.defaultWeight) },
                onLoraWeightChange = { id, w -> viewModel.setCustomLoraWeight(id, w) },
                onImportLora = onImportLora,
                onSelectRifeFactor = viewModel::setInterpolationFactor,
                onToggleUpscale2x = {
                    viewModel.setMiniMaxH3UpscaleMode(if (h3UpscaleMode == "esrgan_2x") "off" else "esrgan_2x")
                },
                onToggleFaceRestore = { viewModel.setMiniMaxH3FaceRestoreEnabled(!h3FaceRestore) },
                onToggleAudio = { viewModel.setMiniMaxH3AudioEnabled(!h3AudioEnabled) },
                onToggleWan22DitQuant = {
                    viewModel.setWan22DitQuant(if (wan22DitQuant == "q4_k_m") "q4_0" else "q4_k_m")
                },
                onTogglePostEnhance = { viewModel.setVideoPostEnhanceEnabled(!postEnhanceEnabled) },
                onTogglePreferHevc = { viewModel.setPreferHevcEncoding(!preferHevc) },
                onPickEndFrame = onPickEndFrame,
                onClearEndFrame = { viewModel.setMiniMaxH3EndImageUri(null) },
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        }

        // Honest shortcut into the preserved ComfyUI-style advanced workspace.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button, onClick = onSwitchToAdvanced)
                .padding(horizontal = 8.dp, vertical = 10.dp)
                .testTag("video.simple_open_advanced"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                McaIcons.Tune,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(McaIconSize.S),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.video_simple_open_advanced_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                McaIcons.Forward,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(McaIconSize.S),
            )
        }
    }
}

@Composable
private fun CompactModelStatusBar(
    phase: VideoModelAssetPhase?,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ready = phase == VideoModelAssetPhase.READY
    val titleRes = when {
        ready -> R.string.video_simple_model_ready_title
        phase == VideoModelAssetPhase.VERIFYING -> R.string.video_simple_model_verifying_title
        else -> R.string.video_simple_model_checking_title
    }
    val detailRes = when {
        expanded -> R.string.video_simple_model_hide_detail
        ready -> R.string.video_simple_model_ready_detail
        else -> R.string.video_simple_model_checking_detail
    }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.CardAction,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.CardAction, McaSoftGlassTier.Regular, sampleBackdrop = false),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClick = onToggle)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("video.simple_model_bar"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (ready) {
                Icon(
                    McaIcons.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(McaIconSize.S),
                )
            } else {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(McaIconSize.S),
                )
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(titleRes),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(detailRes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                if (expanded) McaIcons.ExpandLess else McaIcons.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(McaIconSize.S),
            )
        }
    }
}

private fun estimateVideoSeconds(
    width: Long,
    height: Long,
    frames: Long,
    steps: Long,
    fullVaeDecode: Boolean,
    interpFactor: Int,
    promptCached: Boolean,
    openClTeEnabled: Boolean,
): Int {
    val basePixels = 480.0 * 832.0
    // Anchored to SM8550 measured diffusion=cpu runs:
    //   480x832 5f/4s ~104s sampling + 18s TAEHV, 5f/6s ~145s + 16s, 17f/6s ~317s + 45s.
    //   320x576 5f/4s ~64s sampling + 9s TAEHV. Cold UMT5: ~51s OpenCL GPU vs ~76s CPU.
    val pixelRatio = ((width.toDouble() * height.toDouble()) / basePixels).coerceIn(0.25, 2.5)
    val samplingPixelScale = 0.29 + 0.71 * pixelRatio
    val latentFrames = ((frames - 1L).coerceAtLeast(0L) / 4.0) + 1.0
    val frameScale = (latentFrames / 2.0).coerceAtLeast(0.5)
    val teSeconds = when {
        promptCached -> 0.0
        openClTeEnabled -> 51.0
        else -> 76.0
    }
    val samplingSeconds = (steps.coerceAtLeast(1L) * 25.0) * samplingPixelScale * (0.4 + 0.6 * frameScale)
    val decodeSeconds = if (fullVaeDecode) {
        1950.0 * pixelRatio * frameScale
    } else {
        17.0 * pixelRatio * frameScale
    }
    val interpSeconds = if (interpFactor > 1) {
        (frames * (interpFactor - 1) * 0.45 * pixelRatio).coerceAtLeast(1.5)
    } else {
        0.0
    }
    return (teSeconds + samplingSeconds + decodeSeconds + interpSeconds).toInt().coerceAtLeast(10)
}

@Composable
private fun formatEtaLabel(totalSeconds: Int): String = when {
    totalSeconds < 90 -> stringResource(R.string.video_simple_eta_seconds, totalSeconds)
    totalSeconds < 600 -> {
        val m = totalSeconds / 60
        val s = totalSeconds % 60
        if (s < 10) {
            stringResource(R.string.video_simple_eta_minutes, m)
        } else {
            stringResource(R.string.video_simple_eta_minutes_seconds, m, s)
        }
    }
    else -> stringResource(R.string.video_simple_eta_minutes, (totalSeconds + 30) / 60)
}

@Composable
private fun SimpleFirstFramePicker(
    uriString: String?,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    val context = LocalContext.current
    var preview by remember(uriString) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(uriString) {
        preview = if (uriString.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { decodeSampledPreview(context, uriString, maxEdgePx = 480) }
        }
    }

    val shape = RoundedCornerShape(14.dp)
    if (uriString.isNullOrBlank()) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            shape = shape,
            border = BorderStroke(McaHairline.Width, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 104.dp)
                .clip(shape)
                .clickable(role = Role.Button, onClick = onPick)
                .testTag("video.input_image_pick"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    McaIcons.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(McaIconSize.L),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.video_simple_image_upload_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    stringResource(R.string.video_simple_image_upload_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
            shape = shape,
            border = BorderStroke(McaHairline.Width, McaHairline.default()),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val bitmap = preview
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.video_simple_image_selected_title),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            McaIcons.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(McaIconSize.M),
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.video_simple_image_selected_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        McaButton(
                            onClick = onPick,
                            style = McaButtonStyle.Outlined,
                            modifier = Modifier.heightIn(min = 40.dp).testTag("video.input_image_pick"),
                        ) {
                            Text(stringResource(R.string.video_simple_image_change))
                        }
                        McaButton(
                            onClick = onClear,
                            style = McaButtonStyle.Text,
                            modifier = Modifier.heightIn(min = 40.dp).testTag("video.input_image_clear"),
                        ) {
                            Text(stringResource(R.string.video_simple_image_remove))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun OptionGroup(
    label: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content()
    }
}

@Composable
private fun QuickExampleChip(
    title: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(999.dp)
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = shape,
        border = BorderStroke(McaHairline.Width, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("video.simple_example_chip"),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun PresetPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentDescriptionOverride: String? = null,
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val interaction = remember { MutableInteractionSource() }
    val baseDescription = contentDescriptionOverride ?: label
    val selectedDescription = stringResource(R.string.video_simple_chip_selected, baseDescription)
    val shape = RoundedCornerShape(10.dp)
    Surface(
        color = when {
            selected -> MaterialTheme.colorScheme.primary.copy(alpha = if (softGlass) 0.16f else 0.12f)
            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        shape = shape,
        border = BorderStroke(
            McaHairline.Width,
            if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
            },
        ),
        modifier = modifier
            .heightIn(min = 42.dp)
            .mcaPressScale(interaction)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                role = Role.Button
                this.selected = selected
                contentDescription = if (selected) selectedDescription else baseDescription
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun QualityOptionCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val interaction = remember { MutableInteractionSource() }
    val selectedDescription = stringResource(R.string.video_simple_chip_selected, title)
    val shape = RoundedCornerShape(12.dp)
    Surface(
        color = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = if (softGlass) 0.14f else 0.10f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f)
        },
        shape = shape,
        border = BorderStroke(
            McaHairline.Width,
            if (selected) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
            },
        ),
        modifier = modifier
            .heightIn(min = 60.dp)
            .mcaPressScale(interaction)
            .clip(shape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                role = Role.Button,
                onClick = onClick,
            )
            .semantics {
                role = Role.Button
                this.selected = selected
                contentDescription = if (selected) selectedDescription else title
            },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val PREVIEW_MAX_BYTES = 16 * 1024 * 1024

private fun readBoundedPreviewBytes(context: Context, uriString: String): ByteArray? {
    val trimmed = uriString.trim()
    val stream = when {
        trimmed.startsWith("/") -> File(trimmed).takeIf { it.isFile }?.let(::FileInputStream)
        trimmed.startsWith("file://", ignoreCase = true) ->
            Uri.parse(trimmed).path?.let(::File)?.takeIf { it.isFile }?.let(::FileInputStream)
        else -> {
            val uri = Uri.parse(trimmed)
            runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
                ?: runCatching {
                    context.contentResolver.openFileDescriptor(uri, "r")?.let { pfd ->
                        ParcelFileDescriptor.AutoCloseInputStream(pfd)
                    }
                }.getOrNull()
        }
    } ?: return null

    return stream.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > PREVIEW_MAX_BYTES) return null
            out.write(buf, 0, read)
        }
        out.toByteArray().takeIf { it.isNotEmpty() }
    }
}

private fun decodeSampledPreview(context: Context, uriString: String, maxEdgePx: Int): Bitmap? =
    runCatching {
        // Read once into memory so single-use privacy-proxy content:// streams work reliably.
        val bytes = readBoundedPreviewBytes(context, uriString) ?: return@runCatching null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        if (largest > 0) {
            var sampleSize = 1
            while (largest / sampleSize > maxEdgePx * 2) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            if (decoded != null) return@runCatching decoded
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val srcMax = maxOf(info.size.width, info.size.height)
                if (srcMax > maxEdgePx * 2) {
                    var sample = 1
                    while (srcMax / sample > maxEdgePx * 2) sample *= 2
                    decoder.setTargetSampleSize(sample)
                }
            }
        } else {
            null
        }
    }.onFailure { error ->
        Log.w("McaVideoWorkspace", "first-frame preview decode failed for uri=${uriString.take(48)}: ${error.javaClass.simpleName}: ${error.message}")
    }.getOrNull()
