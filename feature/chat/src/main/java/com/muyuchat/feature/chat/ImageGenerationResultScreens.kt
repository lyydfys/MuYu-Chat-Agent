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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
internal fun ImageGalleryTitleBar(onBack: () -> Unit) {
    val darkTheme = LocalMcaDarkTheme.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            modifier = Modifier.size(48.dp),
            color = if (darkTheme) MaterialTheme.colorScheme.surface else Color.White,
            shape = CircleShape,
            shadowElevation = 7.dp
        ) {
            McaIconButton(
                contentDescription = stringResource(R.string.image_generation_result_screens_back),
                onClick = onBack,
                size = 48.dp,
                glyphSize = McaIconSize.Optical.Navigation
            ) {
                Icon(McaIcons.Back, contentDescription = null, modifier = Modifier.size(McaIconSize.Optical.Navigation))
            }
        }
        Text(
            stringResource(R.string.image_generation_result_screens_gallery_title),
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
            fontWeight = FontWeight.Bold,
            color = if (darkTheme) MaterialTheme.colorScheme.onBackground else Color(0xFF202124)
        )
        Spacer(modifier = Modifier.size(48.dp))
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
    onImageToVideo: ((String, String) -> Unit)? = null
) {
    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val listState = rememberLazyListState()
    val canScrollBackward = remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier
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
                onImageToVideo = onImageToVideo
            )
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
    onImageToVideo: ((String, String) -> Unit)? = null
) {
    val fallbackStartedAtElapsedMs = remember(job?.id) { SystemClock.elapsedRealtime() }
    Column(horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (imageAssistantCardKind(job, image)) {
            ImageAssistantCardKind.FAILURE -> ImageGenerationFailureCard(
                job = requireNotNull(job),
                onRetry = onRetry
            )
            ImageAssistantCardKind.RESULT -> ImageGenerationResultImage(
                image = requireNotNull(image),
                images = images,
                onUseImageAsset = onUseImageAsset,
                onImageToVideo = onImageToVideo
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
        shape = RoundedCornerShape(26.dp)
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
                    .padding(24.dp),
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
                McaButton(style = McaButtonStyle.Text,onClick = onCancel, modifier = Modifier.testTag("image.cancel")) {
                    Text(stringResource(R.string.image_generation_result_screens_cancel_generation))
                }
            }
            val canvasAccent = mcaChatAccent()
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (!showingPreview) {
                    val dot = 1.7.dp.toPx()
                    val gap = 12.dp.toPx()
                    val groups = listOf(
                        Offset(size.width * 0.25f, size.height * 0.45f),
                        Offset(size.width * 0.62f, size.height * 0.72f)
                    )
                    groups.forEachIndexed { groupIndex, origin ->
                        repeat(6) { x ->
                            repeat(5) { y ->
                                val wave = ((x + y + groupIndex * 2) / 12f + phase) % 1f
                                val alpha = (0.18f + (1f - kotlin.math.abs(wave - 0.5f) * 2f) * 0.50f) * pulse
                                drawCircle(
                                    color = canvasAccent.copy(alpha = alpha.coerceIn(0.12f, 0.62f)),
                                    radius = dot,
                                    center = Offset(origin.x + x * gap, origin.y + y * gap)
                                )
                            }
                        }
                    }
                }
                val trackWidth = size.width * 0.64f
                val trackHeight = 7.dp.toPx()
                val trackLeft = size.width * 0.18f
                val trackTop = size.height - 48.dp.toPx()
                drawRoundRect(
                    color = progressTrackColor,
                    topLeft = Offset(trackLeft, trackTop),
                    size = Size(trackWidth, trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f)
                )
                val highlightWidth = trackWidth * 0.34f
                val highlightLeft = trackLeft + (trackWidth + highlightWidth) * phase - highlightWidth
                drawRoundRect(
                    color = canvasAccent.copy(alpha = 0.55f),
                    topLeft = Offset(highlightLeft.coerceIn(trackLeft - highlightWidth, trackLeft + trackWidth), trackTop),
                    size = Size(highlightWidth, trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2f, trackHeight / 2f)
                )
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
    onImageToVideo: ((String, String) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notify = rememberMcaNotify()
    val darkTheme = LocalMcaDarkTheme.current
    // i18n: 分享失败的提示在 onClick 的协程里发出，那里不是 composable 作用域；
    // 读取失败的文案虽在 composable 里，也一并在这里取好，避免散落在深层闭包中。
    val shareFailedText = stringResource(R.string.image_generation_result_screens_share_failed)
    val imageUnreadableText = stringResource(R.string.image_generation_result_screens_image_unreadable)
    val retryLabel = stringResource(R.string.image_generation_result_screens_retry)
    // Chat bubbles can contain user-selected photos straight from the gallery.
    // Never decode their full source dimensions synchronously during Compose:
    // large camera images can exhaust the UI process while the message is sent.
    var imageRetry by remember(image.id) { mutableStateOf(0) }
    val imageDisplay = rememberChatImageBitmap(
        context = context,
        uriString = image.uriString,
        maxDimensionPx = 512,
        revisionKey = imageRetry,
        taskIdentity = image.id
    )
    val bitmap = imageDisplay.readyValue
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
                                // empty editor; a ready tile keeps its original select action.
                                .clickable {
                                    if (thumbnailFailed) thumbnailRetry += 1 else onUseImageAsset(item.id)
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
        Box(
            modifier = Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth(0.92f)
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(22.dp))
                .background(if (darkTheme) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFEDEFF1))
        ) {
        bitmap?.let { loadedBitmap ->
            Image(
                bitmap = loadedBitmap.asImageBitmap(),
                contentDescription = image.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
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
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.clickable { onUseImageAsset(image.id) },
                color = Color.Black.copy(alpha = 0.54f),
                shape = CircleShape
            ) {
                Text(
                    stringResource(R.string.image_generation_result_screens_edit),
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp
                )
            }
            if (onImageToVideo != null && image.uriString.isNotBlank()) {
                Surface(
                    modifier = Modifier.clickable {
                        onImageToVideo(image.uriString, image.generationPrompt.ifBlank { image.prompt })
                    },
                    color = Color.Black.copy(alpha = 0.54f),
                    shape = CircleShape
                ) {
                    Text(
                        stringResource(R.string.image_generation_result_screens_image_to_video),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(13.dp)
                .size(48.dp)
        ) {
            Surface(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(42.dp),
                color = Color.Black.copy(alpha = 0.54f),
                shape = CircleShape
            ) {}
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
                modifier = Modifier.fillMaxSize(),
                glyphSize = McaIconSize.M
            ) {
                Icon(
                    McaIcons.Share,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(McaIconSize.M)
                )
            }
        }
    }
}

}
