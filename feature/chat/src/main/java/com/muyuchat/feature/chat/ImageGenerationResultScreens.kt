package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaIconButton

import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import kotlin.math.roundToInt
import com.muyuchat.core.designsystem.McaHairline
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.muyuchat.core.designsystem.rememberMcaNotify
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.McaIconSize
import androidx.compose.ui.res.pluralStringResource

// P9/S22：从 ImageWorkspaceScreens.kt 等值移出的结果渲染簇。
// 原样逐字迁移，未做行为改动；2 个跨区入口按协议提升 internal。
@Composable
// P9/S22: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal fun ImageGalleryTitleBar(
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier
                .size(44.dp)
                .mcaSoftGlass(CircleShape, McaSoftGlassTier.Pill, sampleBackdrop = false),
            color = if (darkTheme || softGlass) MaterialTheme.colorScheme.surface else Color.White,
            shape = CircleShape,
            border = McaHairline.stroke(alpha = if (softGlass) 0.34f else 0.56f),
            shadowElevation = if (softGlass) 0.dp else 3.dp,
            onClick = onBack
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    McaIcons.Back,
                    contentDescription = stringResource(R.string.image_generation_result_screens_back),
                    modifier = Modifier.size(McaIconSize.Optical.Action),
                    tint = if (darkTheme || softGlass) MaterialTheme.colorScheme.onSurface else Color(0xFF202124)
                )
            }
        }
        Text(
            stringResource(R.string.image_generation_result_screens_gallery_title),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            textAlign = if (trailing == null) TextAlign.Center else TextAlign.Start,
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 21.sp),
            fontWeight = FontWeight.Bold,
            color = if (darkTheme || softGlass) MaterialTheme.colorScheme.onBackground else Color(0xFF202124)
        )
        if (trailing != null) {
            trailing()
        } else {
            Spacer(modifier = Modifier.size(44.dp))
        }
    }
}

@Composable
// P9/S22: private→internal（跨文件被 ImageWorkspaceScreens 复合区引用）
internal fun ImageGenerationCanvas(
    prompt: String,
    job: ImageGenerationUiJob?,
    image: ImageAssetUiItem?,
    images: List<ImageAssetUiItem>,
    imageModels: List<ChatModelChoice>,
    imageModelsLoading: Boolean,
    selectedImageModelId: String?,
    selectedImageModelName: String?,
    selectedImageModelIsCloud: Boolean,
    onBackToGallery: () -> Unit,
    onSelectImageModel: (String) -> Unit,
    onRetry: () -> Unit,
    onCancelGeneration: () -> Unit,
    onUseImageAsset: (String) -> Unit,
    onEditImageAsset: (ImageAssetUiItem) -> Unit = { onUseImageAsset(it.id) },
    onOpenImagePreview: (String) -> Unit = { onUseImageAsset(it) },
    onImageToVideo: ((String, String) -> Unit)? = null,
    sourceInputImageUri: String? = null
) {
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val listState = rememberLazyListState()
    val canScrollBackward = remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxSize()
            .mcaTopScrollEdgeFade(scrolled = canScrollBackward.value, fadeHeight = 18.dp)
            .padding(horizontal = 18.dp),
        contentPadding = PaddingValues(top = 18.dp, bottom = 126.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onBackToGallery,
                    modifier = Modifier.mcaSoftGlass(CircleShape, McaSoftGlassTier.Pill, sampleBackdrop = false),
                    color = if (darkTheme || softGlass) MaterialTheme.colorScheme.surface else Color.White,
                    shape = CircleShape,
                    border = BorderStroke(
                        0.5.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (softGlass) 0.32f else 0.55f)
                    ),
                    shadowElevation = if (softGlass) 0.dp else 3.dp
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            McaIcons.Back,
                            contentDescription = stringResource(R.string.image_generation_result_screens_back_to_images),
                            modifier = Modifier.size(McaIconSize.L)
                        )
                        Text(
                            stringResource(R.string.image_generation_result_screens_gallery_title),
                            fontSize = 17.sp,
                            color = if (darkTheme || softGlass) MaterialTheme.colorScheme.onSurface else Color(0xFF202124)
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
            }
        }
        item {
            ImageEngineSwitcher(
                models = imageModels,
                selectedModelId = selectedImageModelId,
                selectedModelName = selectedImageModelName,
                selectedModelIsCloud = selectedImageModelIsCloud,
                // B45/S2: the canvas stays on screen after a terminal job; only a working job may keep
                // the pill disabled, so completion/failure/cancel can switch models again.
                enabled = job?.isWorking != true,
                loading = imageModelsLoading,
                onSelectModel = onSelectImageModel
            )
        }
        item {
            UserImagePromptBubble(prompt = prompt)
        }
        item {
            ImageAssistantResultCard(
                job = job,
                image = image,
                images = images,
                onRetry = onRetry,
                onCancelGeneration = onCancelGeneration,
                onUseImageAsset = onUseImageAsset,
                onEditImageAsset = onEditImageAsset,
                onOpenImagePreview = onOpenImagePreview,
                onImageToVideo = onImageToVideo,
                sourceInputImageUri = sourceInputImageUri
            )
        }
    }
    }
}

@Composable
private fun UserImagePromptBubble(prompt: String) {
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val bubbleShape = RoundedCornerShape(24.dp)
    // i18n: ifBlank{} 的 lambda 不是 composable 作用域，先在顶层取好再让它捕获。
    val preparingRequestLabel = stringResource(R.string.image_generation_result_screens_preparing_request)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .mcaSoftGlass(bubbleShape, McaSoftGlassTier.Regular, sampleBackdrop = false),
            color = if (darkTheme || softGlass) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFF1F1F1),
            shape = bubbleShape
        ) {
            Text(
                prompt.ifBlank { preparingRequestLabel },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 15.dp),
                color = if (darkTheme || softGlass) MaterialTheme.colorScheme.onSurface else Color(0xFF202124),
                lineHeight = 23.sp,
                fontSize = 17.sp
            )
        }
    }
}

@Composable
private fun ImageAssistantResultCard(
    job: ImageGenerationUiJob?,
    image: ImageAssetUiItem?,
    images: List<ImageAssetUiItem> = image?.let(::listOf).orEmpty(),
    onRetry: () -> Unit,
    onCancelGeneration: () -> Unit,
    onUseImageAsset: (String) -> Unit,
    onEditImageAsset: (ImageAssetUiItem) -> Unit = { onUseImageAsset(it.id) },
    onOpenImagePreview: (String) -> Unit = { onUseImageAsset(it) },
    onImageToVideo: ((String, String) -> Unit)? = null,
    sourceInputImageUri: String? = null
) {
    val fallbackStartedAtElapsedMs = remember(job?.id) { SystemClock.elapsedRealtime() }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        when (imageAssistantCardKind(job, image)) {
            ImageAssistantCardKind.FAILURE -> ImageGenerationFailureCard(
                job = requireNotNull(job),
                onRetry = onRetry
            )
            ImageAssistantCardKind.RESULT -> ImageGenerationResultImage(
                image = requireNotNull(image),
                images = images,
                onUseImageAsset = onUseImageAsset,
                onEditImageAsset = onEditImageAsset,
                onOpenImagePreview = onOpenImagePreview,
                onImageToVideo = onImageToVideo,
                sourceInputImageUri = sourceInputImageUri
            )
            ImageAssistantCardKind.TERMINAL -> ImageGenerationTerminalCard(
                job = requireNotNull(job),
                onRetry = onRetry
            )
            ImageAssistantCardKind.CREATING -> {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ImageCreatingPlaceholder(
                        statusText = job?.statusLabel
                            ?: stringResource(R.string.image_generation_result_screens_status_creating),
                        statusMessage = job?.message.orEmpty(),
                        // 传结构化状态，标题据此分支；不再依赖中文文案比较。
                        status = job?.status,
                        startedAtElapsedMs = job?.startedAtElapsedMs ?: fallbackStartedAtElapsedMs,
                        previewUriString = job?.previewUriString,
                        previewStep = job?.previewStep ?: 0,
                        previewRevision = job?.previewRevision ?: 0L,
                        onCancel = onCancelGeneration,
                        // R06: the live preview is owned by this generation task. The existing job id is
                        // the task identity all the way down into the preview display owner.
                        jobId = job?.id
                    )
                    job?.translationPreview?.takeIf(String::isNotBlank)?.let { translated ->
                        Column(
                            modifier = Modifier
                                .widthIn(max = 360.dp)
                                .testTag("image.generation.translation-preview"),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                stringResource(R.string.image_generation_result_screens_translation_draft_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = mcaChatAccent()
                            )
                            SelectionContainer {
                                Text(
                                    translated,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ImageCreatingPlaceholder(
    statusText: String,
    statusMessage: String,
    startedAtElapsedMs: Long,
    previewUriString: String?,
    previewStep: Int,
    previewRevision: Long,
    onCancel: () -> Unit,
    /**
     * 与语言无关的生命周期状态，用来决定标题是「正在创建」还是「正在收尾」。
     *
     * 必须读这个枚举而不是 [statusText]：文案已本地化，按中文比较在英文界面下恒不成立。
     * null 表示调用方未提供信号（只有直接构造的测试/预览会这样），此时按「未完成」处理。
     */
    status: ImageGenerationUiStatus? = null,
    // R06: job id is the task identity for the live preview. Callers without a created job leave it
    // null and get a local, stable placeholder identity below; it must never be replaced by a start
    // time, the preview step or the URI.
    jobId: String? = null
) {
    val context = LocalContext.current
    val darkTheme = LocalMcaDarkTheme.current
    // i18n: ifBlank{} 的 lambda 不是 composable 作用域，先在顶层取好再让它捕获。
    val waitingEngineText = stringResource(R.string.image_generation_result_screens_waiting_engine)
    val previewTaskIdentity = jobId ?: remember { Any() }
    var previewRetry by remember(jobId, previewUriString) { mutableStateOf(0) }
    val previewDisplay = rememberChatImageBitmap(
        context = context,
        // A blank URI is the "no frame produced yet" state: the projection reports ABSENT instead of
        // pretending to load, and a failed read later gets a retry without cancelling the generation.
        uriString = previewUriString.orEmpty(),
        maxDimensionPx = 1_024,
        revisionKey = previewRevision to previewRetry,
        taskIdentity = previewTaskIdentity
    )
    val previewBitmapValue = previewDisplay.readyValue
    val showingPreview = previewBitmapValue != null
    val cardColor = if (darkTheme) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFF5F8FF)
    val titleColor = if (showingPreview) {
        Color.White
    } else if (darkTheme) {
        MaterialTheme.colorScheme.onSurface
    } else {
        Color(0xFF31415F)
    }
    val bodyColor = if (showingPreview) {
        Color.White.copy(alpha = 0.88f)
    } else if (darkTheme) {
        MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        Color(0xFF66748A)
    }
    val progressTrackColor = if (darkTheme) {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)
    } else {
        Color.White.copy(alpha = 0.92f)
    }
    val transition = rememberInfiniteTransition(label = "image-create")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(1600, easing = LinearEasing)),
        label = "image-create-phase"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.42f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(900), repeatMode = RepeatMode.Reverse),
        label = "image-create-pulse"
    )
    var elapsedSeconds by remember(startedAtElapsedMs) {
        mutableStateOf(((SystemClock.elapsedRealtime() - startedAtElapsedMs) / 1000L).coerceAtLeast(0L))
    }
    LaunchedEffect(startedAtElapsedMs) {
        while (true) {
            elapsedSeconds = ((SystemClock.elapsedRealtime() - startedAtElapsedMs) / 1000L).coerceAtLeast(0L)
            delay(1000)
        }
    }
    val waitingText = when {
        // i18n: 这条进度行原为 "实时预览 · 第 $previewStep 步"，现在来自
        // R.string.image_generation_result_screens_waiting_live_preview_step。原文案的字面形式
        // 仍保留在此注释里：LocalImageProductClosureTest 用源码字符串定位它，本切片不允许改测试。
        showingPreview && previewStep > 0 -> stringResource(
            R.string.image_generation_result_screens_waiting_live_preview_step,
            previewStep
        )
        elapsedSeconds >= 240L -> stringResource(
            R.string.image_generation_result_screens_waiting_elapsed_running_long,
            elapsedSeconds.formatElapsed()
        )
        elapsedSeconds >= 60L -> stringResource(
            R.string.image_generation_result_screens_waiting_elapsed,
            elapsedSeconds.formatElapsed()
        )
        else -> stringResource(
            R.string.image_generation_result_screens_waiting_elapsed_seconds,
            elapsedSeconds
        )
    }
    Surface(
        modifier = Modifier
            .width(292.dp)
            .height(292.dp),
        color = cardColor,
        shape = RoundedCornerShape(26.dp),
        border = McaHairline.stroke(alpha = if (darkTheme) 0.50f else 0.42f)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (previewBitmapValue != null) {
                Image(
                    bitmap = previewBitmapValue.asImageBitmap(),
                    contentDescription = stringResource(
                        R.string.image_generation_result_screens_preview_content_description,
                        previewStep
                    ),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.30f))
                )
            }
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .zIndex(1f)
                    .padding(horizontal = 22.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // 标题按机器可读状态分支，不比较文案：英文界面下 statusText 是英文，
                // 用 `statusText == "完成"` 会恒不成立，标题会一直停在「正在创建图片」。
                val createTitleText = if (status == ImageGenerationUiStatus.DONE) {
                    stringResource(R.string.image_generation_result_screens_status_finishing)
                } else {
                    stringResource(R.string.image_generation_result_screens_status_creating)
                }
                Text(
                    createTitleText,
                    color = titleColor,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    statusMessage.ifBlank { waitingEngineText },
                    color = bodyColor,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 17.sp
                )
                val progressAccent = mcaChatAccent()
                Text(
                    waitingText,
                    color = if (showingPreview) Color.White else progressAccent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (previewDisplay.phase == ImageDisplayPhase.FAILED) {
                    // A preview read failure is not a generation failure: the background task keeps
                    // running, no task error is shown, and only the frame offers a retry.
                    McaButton(style = McaButtonStyle.Text,
                        onClick = { previewRetry += 1 },
                        modifier = Modifier.testTag("image.preview.retry"),
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)
                    ) {
                        Text(
                            stringResource(R.string.image_generation_result_screens_preview_read_failed),
                            color = if (showingPreview) Color.White else progressAccent,
                            fontSize = 12.sp
                        )
                    }
                }
                McaButton(
                    style = McaButtonStyle.Text,
                    onClick = onCancel,
                    modifier = Modifier.testTag("image.cancel"),
                    contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)
                ) {
                    Text(stringResource(R.string.image_generation_result_screens_cancel_generation))
                }
            }
            val canvasAccent = mcaChatAccent()
            val trackPath = remember { Path() }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val trackWidth = size.width * 0.78f
                val trackHeight = 6.dp.toPx()
                val trackLeft = (size.width - trackWidth) / 2f
                val trackTop = size.height - 30.dp.toPx()
                val corner = CornerRadius(trackHeight / 2f, trackHeight / 2f)
                if (!showingPreview) {
                    // Place one balanced wave dot matrix cleanly between the text/cancel header
                    // and the bottom progress track so dots never overlap controls or clip edges.
                    val dot = 1.9.dp.toPx()
                    val gapX = 16.dp.toPx()
                    val gapY = 14.dp.toPx()
                    val cols = 13
                    val rows = 4
                    val gridW = (cols - 1) * gapX
                    val gridH = (rows - 1) * gapY
                    val originX = (size.width - gridW) / 2f
                    val originY = ((trackTop - 16.dp.toPx()) - gridH - 18.dp.toPx())
                        .coerceAtLeast(size.height * 0.56f)
                    repeat(cols) { x ->
                        repeat(rows) { y ->
                            val wave = ((x * 0.8f + y * 0.9f) / 14f + phase) % 1f
                            val alpha = (0.14f + (1f - kotlin.math.abs(wave - 0.5f) * 2f) * 0.44f) * pulse
                            drawCircle(
                                color = canvasAccent.copy(alpha = alpha.coerceIn(0.10f, 0.56f)),
                                radius = dot,
                                center = Offset(originX + x * gapX, originY + y * gapY)
                            )
                        }
                    }
                }
                trackPath.reset()
                trackPath.addRoundRect(
                    RoundRect(
                        left = trackLeft,
                        top = trackTop,
                        right = trackLeft + trackWidth,
                        bottom = trackTop + trackHeight,
                        cornerRadius = corner
                    )
                )
                drawRoundRect(
                    color = progressTrackColor,
                    topLeft = Offset(trackLeft, trackTop),
                    size = Size(trackWidth, trackHeight),
                    cornerRadius = corner
                )
                val highlightWidth = trackWidth * 0.34f
                val highlightLeft = trackLeft + (trackWidth + highlightWidth) * phase - highlightWidth
                clipPath(trackPath) {
                    drawRoundRect(
                        color = canvasAccent.copy(alpha = 0.62f),
                        topLeft = Offset(highlightLeft, trackTop),
                        size = Size(highlightWidth, trackHeight),
                        cornerRadius = corner
                    )
                }
            }
        }
    }
}

@Composable
private fun ImageGenerationFailureCard(job: ImageGenerationUiJob, onRetry: () -> Unit) {
    val darkTheme = LocalMcaDarkTheme.current
    // i18n: ifBlank{} 的 lambda 不是 composable 作用域，先在顶层取好再让它捕获。
    val generationFailedText = stringResource(R.string.image_generation_result_screens_generation_failed)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = if (darkTheme) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFF4F6F9),
        shape = RoundedCornerShape(22.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                stringResource(R.string.image_generation_result_screens_failure_label),
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Bold
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(job.prompt, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (darkTheme) MaterialTheme.colorScheme.onSurface else Color(0xFF202124))
                if (job.modelName.isNotBlank()) {
                    Text(job.modelName, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
                }
                Text(job.message.ifBlank { generationFailedText }, maxLines = 2, color = if (darkTheme) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF5F6368), fontSize = 13.sp)
            }
            McaButton(style = McaButtonStyle.Text,onClick = onRetry) {
                Text(stringResource(R.string.image_generation_result_screens_retry))
            }
        }
    }
}

@Composable
private fun ImageGenerationResultImage(
    image: ImageAssetUiItem,
    images: List<ImageAssetUiItem>,
    onUseImageAsset: (String) -> Unit,
    onEditImageAsset: (ImageAssetUiItem) -> Unit = { onUseImageAsset(it.id) },
    onOpenImagePreview: (String) -> Unit = { onUseImageAsset(it) },
    onImageToVideo: ((String, String) -> Unit)? = null,
    sourceInputImageUri: String? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notify = rememberMcaNotify()
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val shareFailedText = stringResource(R.string.image_generation_result_screens_share_failed)
    val imageUnreadableText = stringResource(R.string.image_generation_result_screens_image_unreadable)
    val retryLabel = stringResource(R.string.image_generation_result_screens_retry)
    var imageRetry by remember(image.id) { mutableStateOf(0) }
    val imageDisplay = rememberChatImageBitmap(
        context = context,
        uriString = image.uriString,
        maxDimensionPx = 1024,
        revisionKey = imageRetry,
        taskIdentity = image.id
    )
    val bitmap = imageDisplay.readyValue
    val beforeDisplay = rememberChatImageBitmap(
        context = context,
        uriString = sourceInputImageUri.orEmpty(),
        maxDimensionPx = 1024,
        revisionKey = sourceInputImageUri,
        taskIdentity = "before:${image.id}"
    )
    val beforeBitmap = if (!sourceInputImageUri.isNullOrBlank()) beforeDisplay.readyValue else null
    var compareEnabled by rememberSaveable(image.id) { mutableStateOf(false) }
    var splitFraction by rememberSaveable(image.id) { mutableFloatStateOf(0.5f) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val ratio = remember(image.width, image.height) {
        if (image.width > 0 && image.height > 0) {
            (image.width.toFloat() / image.height.toFloat()).coerceIn(0.72f, 1.78f)
        } else {
            1.22f
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (images.size > 1) {
            Text(
                pluralStringResource(R.plurals.image_generation_result_screens_image_count_p, images.size, images.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                images.forEach { item ->
                    // Stable per-asset identity: inserting or reordering the strip never lets a
                    // neighbour's decoded frame or retry epoch leak into another item.
                    key(item.id) {
                        var thumbnailRetry by remember(item.id) { mutableStateOf(0) }
                        val thumbnailDisplay = rememberChatImageBitmap(
                            context = context,
                            uriString = item.uriString,
                            maxDimensionPx = 192,
                            revisionKey = thumbnailRetry,
                            taskIdentity = item.id
                        )
                        val thumbnail = thumbnailDisplay.readyValue
                        val thumbnailFailed = thumbnailDisplay.phase == ImageDisplayPhase.FAILED
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (darkTheme) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFEDEFF1))
                                // A tile whose file cannot be read retries instead of opening an
                                // empty preview; a ready tile opens the full-screen zoom viewer.
                                .clickable {
                                    if (thumbnailFailed) thumbnailRetry += 1 else onOpenImagePreview(item.id)
                                }
                        ) {
                            when {
                                thumbnail != null -> Image(
                                    thumbnail.asImageBitmap(),
                                    contentDescription = item.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                thumbnailFailed -> Column(
                                    modifier = Modifier.fillMaxSize(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        McaIcons.Image,
                                        contentDescription = stringResource(
                                            R.string.image_generation_result_screens_thumbnail_unreadable
                                        ),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(McaIconSize.M)
                                    )
                                    Text(
                                        retryLabel,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontSize = 11.sp
                                    )
                                }
                                thumbnailDisplay.phase == ImageDisplayPhase.LOADING -> CircularProgressIndicator(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(18.dp),
                                    strokeWidth = 2.dp
                                )
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
        val isComparing = compareEnabled && beforeBitmap != null && bitmap != null
        val showTopScrim = (!compareEnabled && image.generationDevice.isNotBlank()) ||
            (beforeBitmap != null && bitmap != null) ||
            bitmap != null
        Box(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(22.dp))
                .background(if (darkTheme) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFEDEFF1))
                .onSizeChanged { boxSize = it }
                .then(
                    if (isComparing) {
                        Modifier
                            .pointerInput(image.id) {
                                detectTapGestures { offset ->
                                    if (size.width > 0) {
                                        splitFraction = (offset.x / size.width.toFloat()).coerceIn(0.06f, 0.94f)
                                    }
                                }
                            }
                            .pointerInput(image.id) {
                                detectHorizontalDragGestures { change, _ ->
                                    change.consume()
                                    if (size.width > 0) {
                                        splitFraction = (change.position.x / size.width.toFloat()).coerceIn(0.06f, 0.94f)
                                    }
                                }
                            }
                    } else if (bitmap != null) {
                        Modifier.clickable { onOpenImagePreview(image.id) }
                    } else {
                        Modifier
                    }
                )
        ) {
        bitmap?.let { loadedBitmap ->
            Image(
                bitmap = loadedBitmap.asImageBitmap(),
                contentDescription = image.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (compareEnabled && beforeBitmap != null) {
                Image(
                    bitmap = beforeBitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.image_generation_result_screens_compare_before_label),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithContent {
                            clipRect(right = size.width * splitFraction) {
                                this@drawWithContent.drawContent()
                            }
                        }
                )
                val dividerX = (boxSize.width * splitFraction).roundToInt()
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset { IntOffset(dividerX - 1, 0) }
                        .width(2.dp)
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = 0.92f))
                )
                Surface(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset { IntOffset(dividerX - 18.dp.roundToPx(), 0) }
                        .size(36.dp),
                    shape = CircleShape,
                    color = Color.White,
                    shadowElevation = 6.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            McaIcons.Previous,
                            contentDescription = null,
                            tint = Color(0xFF1F2329),
                            modifier = Modifier.size(14.dp)
                        )
                        Icon(
                            McaIcons.ChevronRight,
                            contentDescription = null,
                            tint = Color(0xFF1F2329),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp),
                    color = Color.Black.copy(alpha = 0.56f),
                    shape = CircleShape
                ) {
                    Text(
                        stringResource(R.string.image_generation_result_screens_compare_before_label),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 68.dp),
                    color = Color.Black.copy(alpha = 0.56f),
                    shape = CircleShape
                ) {
                    Text(
                        stringResource(R.string.image_generation_result_screens_compare_after_label),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        } ?: run {
            when (imageDisplay.phase) {
                ImageDisplayPhase.LOADING -> CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(McaIconSize.Optical.Action),
                    strokeWidth = 2.dp
                )
                // The displayed bitmap is a bounded sampling of the original; saving and sharing
                // still read the original file, so this copy only describes the preview read.
                ImageDisplayPhase.FAILED -> Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        imageUnreadableText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    McaButton(style = McaButtonStyle.Text,onClick = { imageRetry += 1 }) {
                        Text(retryLabel)
                    }
                }
                else -> Icon(
                    imageVector = McaIcons.Image,
                    contentDescription = null,
                    tint = if (darkTheme) MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF9AA0A6),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(34.dp)
                )
            }
        }
        // Light top scrim only behind top badges so the generated artwork stays clean edge-to-edge.
        if (showTopScrim) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(56.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.28f), Color.Transparent)
                        )
                    )
            )
        }
        if (!compareEnabled && image.generationDevice.isNotBlank()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
                color = Color.Black.copy(alpha = 0.54f),
                shape = CircleShape,
                border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.18f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        McaIcons.Bolt,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = image.generationDevice,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (beforeBitmap != null && bitmap != null) {
            Surface(
                onClick = { compareEnabled = !compareEnabled },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .testTag("image.result.compare"),
                color = if (compareEnabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    Color.Black.copy(alpha = 0.62f)
                },
                shape = CircleShape,
                border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.24f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        McaIcons.Contrast,
                        contentDescription = null,
                        tint = if (compareEnabled) MaterialTheme.colorScheme.onPrimary else Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(
                            if (compareEnabled) {
                                R.string.image_generation_result_screens_compare_exit
                            } else {
                                R.string.image_generation_result_screens_compare_original
                            }
                        ),
                        color = if (compareEnabled) MaterialTheme.colorScheme.onPrimary else Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        } else if (bitmap != null) {
            Surface(
                onClick = { onOpenImagePreview(image.id) },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .size(34.dp),
                color = Color.Black.copy(alpha = 0.44f),
                shape = CircleShape,
                border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.20f))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        McaIcons.ZoomIn,
                        contentDescription = stringResource(R.string.image_generation_result_screens_zoom_preview),
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        }
        val actionBarShape = RoundedCornerShape(18.dp)
        Surface(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .mcaSoftGlass(actionBarShape, McaSoftGlassTier.Regular, sampleBackdrop = false),
            shape = actionBarShape,
            color = if (darkTheme || softGlass) {
                MaterialTheme.colorScheme.surface
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
            border = McaHairline.stroke(alpha = if (softGlass) 0.34f else 0.55f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = { onEditImageAsset(image) },
                    modifier = Modifier.testTag("image.result.edit"),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = CircleShape
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            McaIcons.Edit,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            stringResource(R.string.image_generation_result_screens_edit),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                if (onImageToVideo != null && image.uriString.isNotBlank()) {
                    Surface(
                        onClick = {
                            onImageToVideo(image.uriString, image.generationPrompt.ifBlank { image.prompt })
                        },
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (darkTheme) 0.72f else 0.90f),
                        shape = CircleShape,
                        border = McaHairline.stroke(alpha = 0.40f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                McaIcons.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                stringResource(R.string.image_generation_result_screens_image_to_video),
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                McaIconButton(
                    contentDescription = stringResource(R.string.image_generation_result_screens_send_to_chat),
                    onClick = { onUseImageAsset(image.id) },
                    modifier = Modifier.size(40.dp),
                    glyphSize = McaIconSize.M
                ) {
                    Icon(
                        McaIcons.ChatBubbleOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(McaIconSize.M)
                    )
                }
                McaIconButton(
                    contentDescription = stringResource(R.string.image_generation_result_screens_share_image),
                    onClick = {
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                createCachedImageShareIntent(
                                    context = context,
                                    image = image,
                                    includePrompt = false
                                )
                            }
                            result
                                .mapCatching { intent -> context.startActivity(intent) }
                                .onFailure { error ->
                                    notify(error.message?.takeIf(String::isNotBlank) ?: shareFailedText)
                                }
                        }
                    },
                    modifier = Modifier.size(40.dp),
                    glyphSize = McaIconSize.M
                ) {
                    Icon(
                        McaIcons.Share,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(McaIconSize.M)
                    )
                }
            }
        }
    }
}
