package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaFeedbackPopup
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaTonal
import com.muyuchat.core.designsystem.rememberMcaFeedbackState

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import com.muyuchat.core.designsystem.McaChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.core.designsystem.rememberMcaNotify
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.chat.R
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.McaIconSize

/**
 * T2B22-T1（b 工位）拆片：ImageAssetPreviewOverlay（@Composable internal）自
 * ImageAssetScreens.kt 逐字节平移；零改写。closure 读面 union 由 T1-A 登记执行
 * （ImageUpscaleProductClosureTest chat 拼接追加本文件）。
 */

@Composable
// P9/S23: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal fun ImageAssetPreviewOverlay(
    image: ImageAssetUiItem,
    upscalers: List<ImageUpscalerUiItem>,
    selectedUpscalerId: String?,
    upscalerImporting: Boolean,
    upscalerMessage: String,
    upscaleJob: ImageUpscaleUiJob?,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    canUseAsImg2Img: Boolean,
    canUseUltraFix: Boolean,
    onUseAsImg2Img: () -> Unit,
    onUseUltraFix: () -> Unit,
    onImportUpscaler: () -> Unit,
    onDownloadRecommendedUpscaler: (String) -> Unit = {},
    onDeleteUpscaler: (String) -> Unit,
    onSelectUpscaler: (String) -> Unit,
    onUpscale: (Int) -> Unit,
    onCancelUpscale: () -> Unit,
    onSetFavorite: (Boolean) -> Unit,
    reusablePresetFields: Set<ImageGenerationPresetField>,
    hiddenPresetFieldCount: Int,
    onUseParameters: (ImageGenerationUiPreset, Set<ImageGenerationPresetField>) -> Unit,
    onRecreate: () -> Unit,
    recreateEnabled: Boolean,
    onImageToVideo: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val notify = rememberMcaNotify()
    // The old nullable bitmap conflated "still decoding" with "decode failed": the failure copy
    // appeared during loading and there was no retry. Reuse the existing ChatImageLoadState so the
    // preview renders Loading / Ready / Failed honestly; bumping the revision restarts the same
    // producer (no new state type). The asset id is the display owner identity, so another asset
    // shown at the same position cannot keep the previous one's frame.
    var imageLoadRevision by remember(image.uriString) { mutableStateOf(0) }
    val imageLoadState = rememberChatImageLoadState(
        context = context,
        uriString = image.uriString,
        maxDimensionPx = 2048,
        revisionKey = imageLoadRevision,
        taskIdentity = image.id
    )
    var showGenerationDetails by rememberSaveable(image.id) { mutableStateOf(false) }
    var showParameterReuse by rememberSaveable(image.id) { mutableStateOf(false) }
    var showUpscaleDialog by rememberSaveable(image.id) { mutableStateOf(false) }
    var upscaleTargetScale by rememberSaveable(image.id) { mutableStateOf(2) }
    var pendingUpscalerDeleteId by rememberSaveable(image.id) { mutableStateOf<String?>(null) }
    var selectedPresetFields by remember(image.id) {
        mutableStateOf(emptySet<ImageGenerationPresetField>())
    }
    // Closing is a one-way latch shared by Back, the close button and every business action. The
    // overflow submenu and the in-flight gallery save live in the same owner, so the exit collapses
    // the submenu atomically and can never submit the save twice.
    val actionGate = remember(image.id) { ImagePreviewActionGate() }
    // Single decision point: while the exit plays, nothing new may start. The submenu is collapsed
    // even when its action is refused, so a late tap cannot leave a popup behind the fading overlay.
    val runPreviewAction: (ImagePreviewAction, () -> Unit) -> Unit = { action, block ->
        actionGate.closeMenu()
        if (actionGate.allows(action)) block()
    }
    val sourceUpscaleRunning = upscaleJob?.running == true && upscaleJob.sourceImageId == image.id
    // Full-screen preview entrance/exit: one progress value drives alpha and the 0.96 -> 1 scale
    // inside a graphicsLayer, so no animated value is read during composition. Closing plays to the
    // end before the host is told to remove the preview.
    val entryProgress = remember { Animatable(0f) }
    val closeInteraction = remember { MutableInteractionSource() }
    val favoriteInteraction = remember { MutableInteractionSource() }
    val moreInteraction = remember { MutableInteractionSource() }
    val recreateInteraction = remember { MutableInteractionSource() }
    LaunchedEffect(Unit) {
        entryProgress.animateTo(1f, McaMotion.contentEnter)
    }
    val dismissWithMotion: () -> Unit = {
        // Idempotent: the first Back/close tap owns the played-out exit, later ones are consumed
        // without restarting it.
        if (actionGate.requestClose()) {
            scope.launch {
                entryProgress.animateTo(0f, McaMotion.fade(millis = 150))
                onDismiss()
            }
        }
    }
    // Hold Back from composition until removal, not only until the exit starts. The workspace
    // registers its own Back handler; this later, preview-only callback wins while the overlay is
    // composed, so once Closing begins a second Back is consumed by requestClose instead of reaching
    // the workspace, which used to clear the preview id and truncate the ~150 ms exit.
    BackHandler(enabled = true) { dismissWithMotion() }
    // Keep the preview above sibling workspace content for the whole exit animation; otherwise a
    // later-ordered sibling could draw above the fading overlay.
    Box(
        modifier = modifier
            .testTag("image.preview.${image.id}")
            .zIndex(1f)
            .fillMaxSize()
            .graphicsLayer {
                val progress = entryProgress.value
                alpha = progress
                val scale = 0.96f + 0.04f * progress
                scaleX = scale
                scaleY = scale
            }
            .background(Color(0xFF0A0C10).copy(alpha = 0.98f))
    ) {
        // Disable the secondary top-bar actions while the exit animation runs; the close handler
        // already guards re-entry, so closing stays available as the escape hatch.
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(104.dp)
                .zIndex(0.4f)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.68f), Color.Transparent)
                    )
                )
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(260.dp)
                .zIndex(0.4f)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color(0xFF0A0C10).copy(alpha = 0.90f))
                    )
                )
        )
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(0.6f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = Color.White.copy(alpha = 0.13f),
                shape = CircleShape,
                modifier = Modifier.mcaPressScale(closeInteraction)
            ) {
                McaIconButton(
                    contentDescription = stringResource(R.string.image_asset_preview_overlay_close_preview),
                    onClick = dismissWithMotion,
                    interactionSource = closeInteraction,
                    pressScaleEnabled = false,
                    glyphSize = McaIconSize.L,
                    tint = Color.White,
                    disabledTint = Color.White.copy(alpha = 0.55f),
                ) {
                    Icon(McaIcons.Close, contentDescription = null)
                }
            }
            Text(
                image.name,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = Color.White,
                fontWeight = FontWeight.SemiBold
            )
            Surface(
                color = Color.White.copy(alpha = 0.13f),
                shape = CircleShape,
                modifier = Modifier.mcaPressScale(favoriteInteraction)
            ) {
                McaIconButton(
                    contentDescription = stringResource(
                        if (image.favorite) {
                            R.string.image_asset_preview_overlay_unfavorite
                        } else {
                            R.string.image_asset_preview_overlay_favorite
                        }
                    ),
                    onClick = {
                        runPreviewAction(ImagePreviewAction.FAVORITE) { onSetFavorite(!image.favorite) }
                    },
                    interactionSource = favoriteInteraction,
                    enabled = actionGate.allows(ImagePreviewAction.FAVORITE),
                    pressScaleEnabled = false,
                    glyphSize = McaIconSize.L,
                    tint = Color.White,
                    disabledTint = Color.White.copy(alpha = 0.55f),
                ) {
                    Icon(
                        if (image.favorite) McaIcons.Favorite else McaIcons.FavoriteBorder,
                        contentDescription = null,
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box {
                Surface(
                    color = Color.White.copy(alpha = 0.13f),
                    shape = CircleShape,
                    modifier = Modifier.mcaPressScale(moreInteraction)
                ) {
                    McaIconButton(
                        contentDescription = stringResource(R.string.image_asset_preview_overlay_more_actions),
                        onClick = { actionGate.openMenu() },
                        interactionSource = moreInteraction,
                        enabled = actionGate.allows(ImagePreviewAction.MORE_MENU),
                        pressScaleEnabled = false,
                        glyphSize = McaIconSize.L,
                        tint = Color.White,
                        disabledTint = Color.White.copy(alpha = 0.55f),
                    ) {
                        Icon(
                            McaIcons.MoreVert,
                            contentDescription = null,
                        )
                    }
                }
                DropdownMenu(
                    expanded = actionGate.isMenuOpen,
                    // Closing collapses the submenu; while closing, openMenu() refuses to reopen it.
                    onDismissRequest = { actionGate.closeMenu() }
                ) {
                    if (image.generationDetails.isNotBlank()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.image_asset_preview_overlay_show_generation_details)) },
                            leadingIcon = { Icon(McaIcons.Info, contentDescription = null) },
                            onClick = {
                                runPreviewAction(ImagePreviewAction.SHOW_GENERATION_DETAILS) {
                                    showGenerationDetails = true
                                }
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.image_asset_preview_overlay_use_as_img2img)) },
                        leadingIcon = { Icon(McaIcons.Edit, contentDescription = null) },
                        enabled = canUseAsImg2Img &&
                            actionGate.allows(ImagePreviewAction.USE_AS_IMAGE_INPUT),
                        onClick = {
                            runPreviewAction(ImagePreviewAction.USE_AS_IMAGE_INPUT) { onUseAsImg2Img() }
                        }
                    )
                    if (onImageToVideo != null && image.uriString.isNotBlank()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.image_asset_preview_overlay_image_to_video)) },
                            leadingIcon = { Icon(McaIcons.AutoAwesome, contentDescription = null) },
                            enabled = actionGate.allows(ImagePreviewAction.IMAGE_TO_VIDEO),
                            onClick = {
                                runPreviewAction(ImagePreviewAction.IMAGE_TO_VIDEO) { onImageToVideo() }
                            }
                        )
                    }
                    if (canUseUltraFix) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.image_asset_preview_overlay_use_ultrafix)) },
                            leadingIcon = { Icon(McaIcons.Replay, contentDescription = null) },
                            // UltraFix feeds the same generation-input path as img2img.
                            enabled = actionGate.allows(ImagePreviewAction.USE_AS_IMAGE_INPUT),
                            onClick = {
                                runPreviewAction(ImagePreviewAction.USE_AS_IMAGE_INPUT) { onUseUltraFix() }
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.image_asset_preview_overlay_upscale)) },
                        leadingIcon = { Icon(McaIcons.Image, contentDescription = null) },
                        enabled = actionGate.allows(ImagePreviewAction.UPSCALE),
                        onClick = {
                            runPreviewAction(ImagePreviewAction.UPSCALE) { showUpscaleDialog = true }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.image_asset_preview_overlay_share)) },
                        leadingIcon = { Icon(McaIcons.Share, contentDescription = null) },
                        enabled = actionGate.allows(ImagePreviewAction.SHARE),
                        onClick = {
                            runPreviewAction(ImagePreviewAction.SHARE) { onShare() }
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (actionGate.isSaving) {
                                        R.string.image_asset_preview_overlay_saving
                                    } else {
                                        R.string.image_asset_preview_overlay_save_to_gallery
                                    }
                                )
                            )
                        },
                        leadingIcon = { Icon(McaIcons.Download, contentDescription = null) },
                        enabled = actionGate.allows(ImagePreviewAction.SAVE),
                        onClick = {
                            actionGate.closeMenu()
                            if (actionGate.beginSave()) {
                                scope.launch {
                                    try {
                                        // A started gallery write settles here even if the visual exit
                                        // removes the overlay (a half-finished copy would leave a
                                        // pending MediaStore row with no feedback); beginSave() already
                                        // guarantees it is submitted once.
                                        withContext(NonCancellable + Dispatchers.IO) {
                                            val result = downloadImageAssetToGallery(context, image)
                                            withContext(Dispatchers.Main) {
                                                result.onSuccess { path ->
                                                    notify(
                                                        context.getString(
                                                            R.string.image_asset_preview_overlay_saved_to_path,
                                                            path
                                                        )
                                                    )
                                                }.onFailure { error ->
                                                    notify(
                                                        error.message ?: context.getString(
                                                            R.string.image_asset_preview_overlay_save_failed
                                                        )
                                                    )
                                                }
                                            }
                                        }
                                    } finally {
                                        actionGate.finishSave()
                                    }
                                }
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (sourceUpscaleRunning) {
                                        R.string.image_asset_preview_overlay_upscaling_cannot_delete
                                    } else {
                                        R.string.image_asset_preview_overlay_delete_image
                                    }
                                ),
                                color = MaterialTheme.colorScheme.error
                            )
                        },
                        leadingIcon = {
                            Icon(
                                McaIcons.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        enabled = !sourceUpscaleRunning &&
                            actionGate.allows(ImagePreviewAction.DELETE),
                        onClick = {
                            runPreviewAction(ImagePreviewAction.DELETE) { onDelete() }
                        }
                    )
                }
            }
        }
        when (imageLoadState) {
            is ChatImageLoadState.Ready -> ZoomablePreviewImage(
                imageId = image.id,
                bitmap = imageLoadState.bitmap,
                contentDescription = image.name,
                onDismissTap = dismissWithMotion,
                modifier = Modifier
                    .testTag("image.preview.zoom.${image.id}")
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .fillMaxHeight(0.84f)
                    .padding(start = 12.dp, end = 12.dp, top = 72.dp, bottom = 148.dp),
                bitmapTestTag = "image.preview.bitmap.${image.id}",
            )
            ChatImageLoadState.Loading -> Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(color = Color.White)
                Text(stringResource(R.string.image_asset_preview_overlay_loading_image), color = Color.White.copy(alpha = 0.82f))
            }
            ChatImageLoadState.Failed -> Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(McaIcons.Image, contentDescription = null, tint = Color.White.copy(alpha = 0.72f), modifier = Modifier.size(42.dp))
                Text(stringResource(R.string.image_asset_preview_overlay_image_unreadable), color = Color.White.copy(alpha = 0.82f))
                // Retry restarts the existing producer through its revision key; a failed decode
                // must not be a dead end. While the exit plays it is refused, and the explicit white
                // label is dimmed with the disabled state so it cannot look actionable mid-exit.
                val retryAllowed = actionGate.allows(ImagePreviewAction.RETRY_IMAGE)
                McaButton(style = McaButtonStyle.Text,
                    onClick = { runPreviewAction(ImagePreviewAction.RETRY_IMAGE) { imageLoadRevision++ } },
                    enabled = retryAllowed
                ) {
                    Text(stringResource(R.string.image_asset_preview_overlay_retry_image), color = if (retryAllowed) Color.White else Color.White.copy(alpha = 0.55f))
                }
            }
        }
        if (image.prompt.isNotBlank() || image.createdAtText.isNotBlank() || image.generationDetails.isNotBlank()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(0.6f)
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 22.dp),
                color = Color(0xFF14171D).copy(alpha = 0.88f),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.18f))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (image.generationDevice.isNotBlank()) {
                        Surface(
                            color = Color.White.copy(alpha = 0.14f),
                            shape = CircleShape,
                            border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.18f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    McaIcons.Bolt,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = image.generationDevice,
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    Text(
                        buildList {
                            add(image.source.imageSourceDisplay().displayLabel())
                            add(image.createdAtText)
                            add(image.sizeText)
                        }.joinToString(" · "),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = Color.White.copy(alpha = 0.76f),
                        fontSize = 12.sp
                    )
                    if (imageLoadState is ChatImageLoadState.Ready) {
                        // 手势发现性：缩放/平移只由手势触发，给一行安静的操作提示，
                        // 不新增按钮或另一套查看器样式。
                        Text(
                            stringResource(R.string.image_asset_preview_overlay_gesture_hint),
                            color = Color.White.copy(alpha = 0.58f),
                            fontSize = 11.sp
                        )
                    }
                    if (image.prompt.isNotBlank()) {
                        Text(
                            image.prompt,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = Color.White.copy(alpha = 0.94f),
                            fontSize = 13.5.sp,
                            lineHeight = 18.sp
                        )
                    }
                    if (image.generationDetails.isNotBlank()) {
                        if (image.prompt.isNotBlank()) {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 2.dp),
                                color = Color.White.copy(alpha = 0.12f)
                            )
                        }
                        Text(
                            image.generationDetails,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFeatureSettings = "tnum",
                                lineHeight = 16.sp
                            ),
                            color = Color.White.copy(alpha = 0.72f)
                        )
                    }
                    if (image.canRecreate || (onImageToVideo != null && image.uriString.isNotBlank())) {
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (image.canRecreate) {
                                val recreateAllowed = recreateEnabled &&
                                    actionGate.allows(ImagePreviewAction.RECREATE)
                                Surface(
                                    onClick = {
                                        runPreviewAction(ImagePreviewAction.RECREATE) { onRecreate() }
                                    },
                                    enabled = recreateAllowed,
                                    interactionSource = recreateInteraction,
                                    shape = CircleShape,
                                    color = Color.White.copy(alpha = if (recreateAllowed) 0.14f else 0.06f),
                                    border = BorderStroke(0.5.dp, Color.White.copy(alpha = if (recreateAllowed) 0.24f else 0.10f))
                                ) {
                                    Text(
                                        stringResource(R.string.image_asset_preview_overlay_recreate_with_original_parameters),
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                        color = if (recreateAllowed) Color.White else Color.White.copy(alpha = 0.45f),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            if (onImageToVideo != null && image.uriString.isNotBlank()) {
                                val i2vAllowed = actionGate.allows(ImagePreviewAction.IMAGE_TO_VIDEO)
                                Surface(
                                    onClick = {
                                        runPreviewAction(ImagePreviewAction.IMAGE_TO_VIDEO) { onImageToVideo() }
                                    },
                                    enabled = i2vAllowed,
                                    shape = CircleShape,
                                    color = Color.White.copy(alpha = if (i2vAllowed) 0.14f else 0.06f),
                                    border = BorderStroke(0.5.dp, Color.White.copy(alpha = if (i2vAllowed) 0.24f else 0.10f))
                                ) {
                                    Text(
                                        stringResource(R.string.image_asset_preview_overlay_image_to_video),
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                                        color = if (i2vAllowed) Color.White else Color.White.copy(alpha = 0.45f),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
                }
            }
        }
    if (showUpscaleDialog && pendingUpscalerDeleteId == null) {
        val selectedUpscaler = upscalers.firstOrNull { it.id == selectedUpscalerId }
        val currentImageJob = upscaleJob?.takeIf { it.sourceImageId == image.id }
        val anotherImageRunning = upscaleJob?.running == true && currentImageJob == null
        val outputDimensions = upscaleOutputDimensionsOrNull(
            image.width,
            image.height,
            upscaleTargetScale
        )
        AlertDialog(
            onDismissRequest = { showUpscaleDialog = false },
            title = { Text(stringResource(R.string.image_asset_preview_overlay_upscale)) },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        stringResource(R.string.image_asset_preview_overlay_upscale_intro),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(stringResource(R.string.image_asset_preview_overlay_upscale_model_label), style = MaterialTheme.typography.titleSmall)
                    if (upscalers.isEmpty()) {
                        Text(
                            stringResource(
                                if (upscalerImporting) {
                                    R.string.image_asset_preview_overlay_importing_model
                                } else {
                                    R.string.image_asset_preview_overlay_no_upscaler_imported
                                }
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        upscalers.forEach { upscaler ->
                            McaChip(
                                selected = upscaler.id == selectedUpscalerId,
                                onClick = { onSelectUpscaler(upscaler.id) },
                                enabled = upscaleJob?.running != true && !upscaler.deleting,
                                label = {
                                    Column {
                                        Text(upscaler.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${upscaler.sizeText} · ${upscaler.sha256.take(12)}…",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        McaButton(style = McaButtonStyle.Text,
                            onClick = onImportUpscaler,
                            enabled = !upscalerImporting && upscaleJob?.running != true
                        ) {
                            Text(
                                stringResource(
                                    if (upscalerImporting) {
                                        R.string.image_asset_preview_overlay_importing
                                    } else {
                                        R.string.image_asset_preview_overlay_import_model
                                    }
                                )
                            )
                        }
                        McaButton(style = McaButtonStyle.Text,
                            onClick = {
                                selectedUpscaler?.let { pendingUpscalerDeleteId = it.id }
                            },
                            enabled = selectedUpscaler != null &&
                                !selectedUpscaler.inUse &&
                                !selectedUpscaler.deleting &&
                                upscaleJob?.running != true,
                            contentColor = MaterialTheme.colorScheme.error
                        ) {
                            Text(stringResource(R.string.image_asset_preview_overlay_delete_selected))
                        }
                    }
                    Text(
                        stringResource(R.string.image_asset_preview_overlay_recommended_upscalers_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        McaChip(
                            selected = upscalers.any {
                                it.name.equals("RealESRGAN_x4plus", ignoreCase = true)
                            },
                            onClick = { onDownloadRecommendedUpscaler("realesrgan-x4plus") },
                            enabled = !upscalerImporting && upscaleJob?.running != true,
                            label = {
                                Text(stringResource(R.string.image_asset_preview_overlay_download_realesrgan_general))
                            }
                        )
                        McaChip(
                            selected = upscalers.any {
                                it.name.equals("RealESRGAN_x4plus_anime_6B", ignoreCase = true)
                            },
                            onClick = { onDownloadRecommendedUpscaler("realesrgan-x4plus-anime-6b") },
                            enabled = !upscalerImporting && upscaleJob?.running != true,
                            label = {
                                Text(stringResource(R.string.image_asset_preview_overlay_download_realesrgan_anime))
                            }
                        )
                    }
                    Text(stringResource(R.string.image_asset_preview_overlay_target_scale), style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IMAGE_UPSCALE_TARGET_SCALES.forEach { scale ->
                            McaChip(
                                selected = upscaleTargetScale == scale,
                                onClick = { upscaleTargetScale = scale },
                                enabled = upscaleJob?.running != true,
                                label = { Text("${scale}x") }
                            )
                        }
                    }
                    outputDimensions?.let { (width, height) ->
                        Text(
                            "${image.width}x${image.height} → ${width}x$height",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (image.width > 0 && image.height > 0 && outputDimensions == null) {
                        Text(
                            stringResource(R.string.image_asset_preview_overlay_upscale_limit_exceeded),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    val status = when {
                        currentImageJob != null -> currentImageJob.message.ifBlank {
                            currentImageJob.statusLabel
                        }
                        anotherImageRunning -> stringResource(R.string.image_asset_preview_overlay_another_image_upscaling)
                        else -> upscalerMessage
                    }
                    if (status.isNotBlank()) {
                        Text(
                            status,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (currentImageJob?.failed == true) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    if (currentImageJob?.running == true || upscalerImporting) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                if (currentImageJob?.running == true) {
                    McaButton(style = McaButtonStyle.Primary,onClick = onCancelUpscale) { Text(stringResource(R.string.image_asset_preview_overlay_stop)) }
                } else {
                    McaButton(style = McaButtonStyle.Primary,
                        onClick = { onUpscale(upscaleTargetScale) },
                        enabled = selectedUpscaler != null &&
                            !upscalerImporting &&
                            !anotherImageRunning &&
                            (image.width <= 0 || image.height <= 0 || outputDimensions != null)
                    ) {
                        Text(
                            stringResource(
                                if (currentImageJob?.failed == true) {
                                    R.string.image_asset_preview_overlay_retry_upscale
                                } else {
                                    R.string.image_asset_preview_overlay_start_upscale
                                }
                            )
                        )
                    }
                }
            },
            dismissButton = {
                McaButton(style = McaButtonStyle.Text,onClick = { showUpscaleDialog = false }) { Text(stringResource(R.string.image_asset_preview_overlay_close)) }
            }
        )
    }
    pendingUpscalerDeleteId?.let { upscalerId ->
        val upscaler = upscalers.firstOrNull { it.id == upscalerId }
        AlertDialog(
            onDismissRequest = { pendingUpscalerDeleteId = null },
            title = { Text(stringResource(R.string.image_asset_preview_overlay_delete_upscaler_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.image_asset_preview_overlay_delete_upscaler_confirm,
                        upscaler?.name ?: stringResource(R.string.image_asset_preview_overlay_selected_model)
                    )
                )
            },
            confirmButton = {
                McaButton(style = McaButtonStyle.Text,
                    onClick = {
                        pendingUpscalerDeleteId = null
                        onDeleteUpscaler(upscalerId)
                    }
                ) { Text(stringResource(R.string.image_asset_preview_overlay_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                McaButton(style = McaButtonStyle.Text,onClick = { pendingUpscalerDeleteId = null }) { Text(stringResource(R.string.image_asset_preview_overlay_cancel)) }
            }
        )
    }
    if (showGenerationDetails) {
        val detailsFeedback = rememberMcaFeedbackState()
        val detailsScope = rememberCoroutineScope()
        // 复制结果在协程回调里 post，那里不是 composition 作用域，先在 composable 顶层解析。
        val parametersCopiedMessage = stringResource(R.string.image_asset_preview_overlay_parameters_copied)
        val parametersEncodeFailedMessage = stringResource(R.string.image_asset_preview_overlay_encode_failed)
        val base64CopiedMessage = stringResource(R.string.image_asset_preview_overlay_base64_copied)
        AlertDialog(
            onDismissRequest = { showGenerationDetails = false },
            title = { Text(stringResource(R.string.image_asset_preview_overlay_generation_parameters_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (image.generationDevice.isNotBlank()) {
                        Surface(
                            color = McaTonal.fill(),
                            shape = RoundedCornerShape(10.dp),
                            border = McaHairline.stroke()
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.image_asset_preview_overlay_execution_device,
                                    image.generationDevice
                                ),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    Text(image.generationDetails, style = MaterialTheme.typography.bodyMedium)
                    val reproduciblePrompt = image.generationPrompt.ifBlank { image.prompt }
                    if (reproduciblePrompt.isNotBlank()) {
                        Text(stringResource(R.string.image_asset_preview_overlay_prompt_label), style = MaterialTheme.typography.titleSmall)
                        Text(reproduciblePrompt, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {
                Row {
                    if (image.parameterShareJson.isNotBlank()) {
                        McaButton(style = McaButtonStyle.Text,
                            onClick = {
                                detailsScope.launch {
                                    clipboard.setClipEntry(
                                        ClipEntry(
                                            ClipData.newPlainText(
                                                "MCA image parameters",
                                                image.parameterShareJson
                                            )
                                        )
                                    )
                                    detailsFeedback.post(parametersCopiedMessage)
                                }
                            }
                        ) {
                            Text(stringResource(R.string.image_asset_preview_overlay_copy_parameters))
                        }
                        McaButton(style = McaButtonStyle.Text,
                            onClick = {
                                detailsScope.launch {
                                    val encoded = runCatching {
                                        ImageGenerationParameterImportCodec.encodeMcaBase64(
                                            image.parameterShareJson
                                        )
                                    }.getOrElse { error ->
                                        detailsFeedback.post(error.message?.takeIf(String::isNotBlank) ?: parametersEncodeFailedMessage)
                                        return@launch
                                    }
                                    clipboard.setClipEntry(
                                        ClipEntry(
                                            ClipData.newPlainText(
                                                "MCA image parameters Base64",
                                                encoded
                                            )
                                        )
                                    )
                                    detailsFeedback.post(base64CopiedMessage)
                                }
                            }
                        ) {
                            Text(stringResource(R.string.image_asset_preview_overlay_copy_base64))
                        }
                    }
                    if (image.generationPreset != null) {
                        McaButton(style = McaButtonStyle.Text,
                            onClick = {
                                runPreviewAction(ImagePreviewAction.USE_PARAMETERS) {
                                    selectedPresetFields = reusablePresetFields
                                    showGenerationDetails = false
                                    showParameterReuse = true
                                }
                            },
                            enabled = actionGate.allows(ImagePreviewAction.USE_PARAMETERS)
                        ) {
                            Text(stringResource(R.string.image_asset_preview_overlay_reuse_parameters))
                        }
                    }
                    if (image.canRecreate) {
                        McaButton(style = McaButtonStyle.Text,
                            onClick = {
                                runPreviewAction(ImagePreviewAction.RECREATE) {
                                    showGenerationDetails = false
                                    onRecreate()
                                }
                            },
                            enabled = recreateEnabled &&
                                actionGate.allows(ImagePreviewAction.RECREATE)
                        ) {
                            Text(stringResource(R.string.image_asset_preview_overlay_recreate_with_original_parameters))
                        }
                    }
                    McaButton(style = McaButtonStyle.Text,onClick = { showGenerationDetails = false }) {
                        Text(stringResource(R.string.image_asset_preview_overlay_close))
                    }
                    McaFeedbackPopup(detailsFeedback)
                }
            }
        )
    }
    if (showParameterReuse) {
        val preset = image.generationPreset
        // Do not write Compose state during composition. If the preset disappeared, simply skip
        // rendering; the caller only opens this dialog while the preset exists.
        if (preset != null) {
            val availableFields = reusablePresetFields
            AlertDialog(
                onDismissRequest = { showParameterReuse = false },
                title = { Text(stringResource(R.string.image_asset_preview_overlay_choose_parameters_to_reuse)) },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // 隐藏项数原来是拼句子拼进去的，改成带位置的占位符；两段文案各成一条资源。
                        Text(
                            if (hiddenPresetFieldCount > 0) {
                                stringResource(
                                    R.string.image_asset_preview_overlay_reuse_hint_with_hidden,
                                    hiddenPresetFieldCount
                                )
                            } else {
                                stringResource(R.string.image_asset_preview_overlay_reuse_hint)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        availableFields.forEach { field ->
                            McaChip(
                                selected = field in selectedPresetFields,
                                onClick = {
                                    selectedPresetFields = if (field in selectedPresetFields) {
                                        selectedPresetFields - field
                                    } else {
                                        selectedPresetFields + field
                                    }
                                },
                                label = { Text(field.label) }
                            )
                        }
                    }
                },
                confirmButton = {
                    McaButton(style = McaButtonStyle.Text,
                        onClick = {
                            runPreviewAction(ImagePreviewAction.USE_PARAMETERS) {
                                onUseParameters(preset, selectedPresetFields)
                                showParameterReuse = false
                            }
                        },
                        enabled = selectedPresetFields.isNotEmpty() &&
                            actionGate.allows(ImagePreviewAction.USE_PARAMETERS)
                    ) { Text(stringResource(R.string.image_asset_preview_overlay_apply)) }
                },
                dismissButton = {
                    McaButton(style = McaButtonStyle.Text,onClick = { showParameterReuse = false }) { Text(stringResource(R.string.image_asset_preview_overlay_cancel)) }
                }
            )
        }
    }
}
