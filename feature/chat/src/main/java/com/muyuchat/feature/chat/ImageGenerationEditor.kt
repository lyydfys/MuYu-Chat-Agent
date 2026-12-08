@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaIconButton

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.chat.R
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.muyuchat.core.designsystem.McaIconSize

internal sealed interface GenerationImageEditorRequest {
    val sourceUri: String

    data class Crop(
        override val sourceUri: String,
        val role: String,
        val targetWidth: Int,
        val targetHeight: Int
    ) : GenerationImageEditorRequest

    data class Mask(override val sourceUri: String) : GenerationImageEditorRequest

    data class Sketch(
        override val sourceUri: String,
        val blankWidth: Int = 1_024,
        val blankHeight: Int = 1_024
    ) : GenerationImageEditorRequest
}

@Composable
internal fun GenerationImageEditorScreen(
    request: GenerationImageEditorRequest,
    onBack: () -> Unit,
    onCropConfirmed: (role: String, ownedUri: String) -> Unit,
    onMaskConfirmed: (GenerationInpaintOwnedUris) -> Unit,
    onSketchConfirmed: (ownedUri: String) -> Unit = { ownedUri -> onCropConfirmed("input", ownedUri) },
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    // 载入失败的回退文案在 LaunchedEffect 的协程里用，载入中的描述在 Modifier.semantics { } 里用，
    // 两处都不是 composable 作用域，所以在 composable 顶层先取好。
    val openImageFailureFallback = stringResource(R.string.image_generation_editor_open_image_failed)
    val loadingEditorDescription = stringResource(R.string.image_generation_editor_loading_description)
    var decoded by remember(request) { mutableStateOf<DecodedGenerationImage?>(null) }
    var loadError by remember(request) { mutableStateOf<String?>(null) }
    LaunchedEffect(request) {
        decoded = null
        loadError = null
        var candidate: DecodedGenerationImage? = null
        try {
            withContext(Dispatchers.IO) {
                val decodingContext = currentCoroutineContext()
                if (request is GenerationImageEditorRequest.Sketch && request.sourceUri.isBlank()) {
                    val w = request.blankWidth.coerceIn(256, 2_048)
                    val h = request.blankHeight.coerceIn(256, 2_048)
                    val blank = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    blank.eraseColor(android.graphics.Color.WHITE)
                    candidate = DecodedGenerationImage(
                        bitmap = blank,
                        sourceWidth = w,
                        sourceHeight = h,
                        sampleSize = 1
                    )
                } else {
                    ImageGenerationBitmapEditing.decodeBounded(
                        context = context,
                        rawUri = request.sourceUri,
                        checkCancelled = { decodingContext.ensureActive() }
                    )
                        .also { candidate = it }
                }
            }
            currentCoroutineContext().ensureActive()
            decoded = candidate
            candidate = null
        } catch (cancelled: CancellationException) {
            candidate?.bitmap?.takeUnless(Bitmap::isRecycled)?.recycle()
            throw cancelled
        } catch (error: Exception) {
            candidate?.bitmap?.takeUnless(Bitmap::isRecycled)?.recycle()
            loadError = error.userFacingEditingMessage(context, openImageFailureFallback)
        }
    }
    DisposableEffect(decoded) {
        val bitmap = decoded?.bitmap
        onDispose { if (bitmap?.isRecycled == false) bitmap.recycle() }
    }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when {
            loadError != null -> ImageEditorLoadFailure(
                message = requireNotNull(loadError),
                onBack = onBack
            )
            decoded == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.semantics {
                    contentDescription = loadingEditorDescription
                })
            }
            request is GenerationImageEditorRequest.Crop -> CropEditor(
                bitmap = requireNotNull(decoded).bitmap,
                sourceWidth = requireNotNull(decoded).sourceWidth,
                sourceHeight = requireNotNull(decoded).sourceHeight,
                sampleSize = requireNotNull(decoded).sampleSize,
                role = request.role,
                targetWidth = request.targetWidth,
                targetHeight = request.targetHeight,
                onBack = onBack,
                onConfirmed = onCropConfirmed
            )
            request is GenerationImageEditorRequest.Mask -> MaskEditor(
                bitmap = requireNotNull(decoded).bitmap,
                sourceWidth = requireNotNull(decoded).sourceWidth,
                sourceHeight = requireNotNull(decoded).sourceHeight,
                sampleSize = requireNotNull(decoded).sampleSize,
                onBack = onBack,
                onConfirmed = onMaskConfirmed
            )
            request is GenerationImageEditorRequest.Sketch -> SketchEditor(
                baseBitmap = requireNotNull(decoded).bitmap,
                onBack = onBack,
                onConfirmed = onSketchConfirmed
            )
        }
    }
}

@Composable
private fun CropEditor(
    bitmap: Bitmap,
    sourceWidth: Int,
    sourceHeight: Int,
    sampleSize: Int,
    role: String,
    targetWidth: Int,
    targetHeight: Int,
    onBack: () -> Unit,
    onConfirmed: (String, String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { GenerationImageOwnedInputStore(context) }
    val defaultCrop = remember(bitmap, targetWidth, targetHeight) {
        centeredNormalizedCropForTargetAspect(
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            targetWidth = targetWidth,
            targetHeight = targetHeight
        )
    }
    var crop by remember(bitmap, targetWidth, targetHeight) { mutableStateOf(defaultCrop) }
    var dragStart by remember { mutableStateOf<NormalizedImagePoint?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val dirty = crop != defaultCrop
    val validCrop = crop.toExactTargetAspectPixelRectOrNull(
        imageWidth = bitmap.width,
        imageHeight = bitmap.height,
        targetWidth = targetWidth,
        targetHeight = targetHeight
    ) != null
    val smallerCrop = scaledFixedAspectNormalizedCrop(
        crop, bitmap.width, bitmap.height, targetWidth, targetHeight, scaleFactor = 0.9
    )
    val largerCrop = scaledFixedAspectNormalizedCrop(
        crop, bitmap.width, bitmap.height, targetWidth, targetHeight, scaleFactor = 1.1
    )

    // 下面这批文案分别落在 ImageEditorScaffold 的参数、按钮回调、Modifier.semantics { } 与保存
    // 协程的 catch 里，都不是 composable 作用域，所以在 composable 顶层用 stringResource 取好，
    // 后面只引用变量。
    val cropTitle = stringResource(R.string.image_generation_editor_crop_title)
    val cropSubtitle = stringResource(
        R.string.image_generation_editor_crop_subtitle,
        targetWidth,
        targetHeight,
        boundedImageSummaryText(boundedImageSummary(sourceWidth, sourceHeight, bitmap, sampleSize))
    )
    val cropConfirmLabel = stringResource(R.string.image_generation_editor_crop_confirm)
    val cropSaveFailedFallback = stringResource(R.string.image_generation_editor_crop_save_failed)
    val cropSizeLabel = stringResource(R.string.image_generation_editor_crop_size_label)
    val resetLabel = stringResource(R.string.image_generation_editor_reset)
    val cropShrinkDescription = stringResource(R.string.image_generation_editor_crop_shrink_description)
    val cropGrowDescription = stringResource(R.string.image_generation_editor_crop_grow_description)
    val cropMoveLabel = stringResource(R.string.image_generation_editor_move_label)
    val cropMoveLeftDescription = stringResource(R.string.image_generation_editor_move_left_description)
    val cropMoveUpDescription = stringResource(R.string.image_generation_editor_move_up_description)
    val cropMoveDownDescription = stringResource(R.string.image_generation_editor_move_down_description)
    val cropMoveRightDescription = stringResource(R.string.image_generation_editor_move_right_description)
    val cropTooSmallMessage = stringResource(R.string.image_generation_editor_crop_too_small)
    val cropCanvasDescription = stringResource(R.string.image_generation_editor_crop_canvas_description)
    val cropCanvasStateDescription = stringResource(
        if (dirty) {
            R.string.image_generation_editor_crop_canvas_state_adjusted
        } else {
            R.string.image_generation_editor_crop_canvas_state_default
        }
    )

    fun moveCrop(horizontalDirection: Int, verticalDirection: Int) {
        crop = translatedFixedAspectNormalizedCrop(
            crop = crop,
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            horizontalDirection = horizontalDirection,
            verticalDirection = verticalDirection
        )
    }

    fun requestBack() {
        if (saving) return
        if (dirty) confirmDiscard = true else onBack()
    }
    BackHandler(enabled = !WindowInsets.isImeVisible, onBack = ::requestBack)

    ImageEditorScaffold(
        title = cropTitle,
        subtitle = cropSubtitle,
        saving = saving,
        confirmEnabled = validCrop && !saving,
        confirmLabel = cropConfirmLabel,
        onBack = ::requestBack,
        onConfirm = {
            saving = true
            error = null
            scope.launch {
                try {
                    val ownedUri = withContext(Dispatchers.IO) {
                        val cropped = ImageGenerationBitmapEditing.crop(
                            bitmap = bitmap,
                            crop = crop,
                            targetWidth = targetWidth,
                            targetHeight = targetHeight
                        )
                        try {
                            store.writeBitmap(cropped)
                        } finally {
                            if (cropped !== bitmap) cropped.recycle()
                        }
                    }
                    onConfirmed(role, ownedUri)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (saveError: Exception) {
                    error = saveError.userFacingEditingMessage(context, cropSaveFailedFallback)
                    saving = false
                }
            }
        },
        controls = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    cropSizeLabel,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                McaButton(style = McaButtonStyle.Text,
                    onClick = { crop = defaultCrop },
                    enabled = dirty && !saving,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(resetLabel) }
                McaIconButton(
                    contentDescription = cropShrinkDescription,
                    onClick = { crop = smallerCrop },
                    enabled = smallerCrop != crop && !saving,
                    modifier = Modifier.size(48.dp),
                    glyphSize = McaIconSize.L
                ) {
                    Icon(McaIcons.ZoomIn, contentDescription = null)
                }
                McaIconButton(
                    contentDescription = cropGrowDescription,
                    onClick = { crop = largerCrop },
                    enabled = largerCrop != crop && !saving,
                    modifier = Modifier.size(48.dp),
                    glyphSize = McaIconSize.L
                ) {
                    Icon(McaIcons.ZoomOut, contentDescription = null)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    cropMoveLabel,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                McaIconButton(
                    contentDescription = cropMoveLeftDescription,
                    onClick = { moveCrop(-1, 0) },
                    enabled = !saving,
                    modifier = Modifier.size(48.dp),
                    glyphSize = McaIconSize.L
                ) {
                    Icon(McaIcons.Previous, contentDescription = null)
                }
                McaIconButton(
                    contentDescription = cropMoveUpDescription,
                    onClick = { moveCrop(0, -1) },
                    enabled = !saving,
                    modifier = Modifier.size(48.dp),
                    glyphSize = McaIconSize.L
                ) { Icon(McaIcons.KeyboardArrowUp, contentDescription = null) }
                McaIconButton(
                    contentDescription = cropMoveDownDescription,
                    onClick = { moveCrop(0, 1) },
                    enabled = !saving,
                    modifier = Modifier.size(48.dp),
                    glyphSize = McaIconSize.L
                ) { Icon(McaIcons.KeyboardArrowDown, contentDescription = null) }
                McaIconButton(
                    contentDescription = cropMoveRightDescription,
                    onClick = { moveCrop(1, 0) },
                    enabled = !saving,
                    modifier = Modifier.size(48.dp),
                    glyphSize = McaIconSize.L
                ) {
                    Icon(McaIcons.Forward, contentDescription = null)
                }
            }
        },
        error = error ?: if (!validCrop) cropTooSmallMessage else null
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .onSizeChanged { canvasSize = it }
                .semantics {
                    contentDescription = cropCanvasDescription
                    stateDescription = cropCanvasStateDescription
                }
                .pointerInput(bitmap, canvasSize, saving) {
                    if (saving || canvasSize == IntSize.Zero) return@pointerInput
                    val transform = ImageFitTransform.create(
                        ImageEditingSize(canvasSize.width.toDouble(), canvasSize.height.toDouble()),
                        bitmap.width,
                        bitmap.height
                    )
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragStart = transform.viewToNormalized(
                                ImageEditingViewPoint(offset.x.toDouble(), offset.y.toDouble()),
                                clampToImage = false
                            )
                        },
                        onDragCancel = { dragStart = null },
                        onDragEnd = { dragStart = null }
                    ) { change, _ ->
                        change.consume()
                        val start = dragStart ?: return@detectDragGestures
                        val current = transform.viewToNormalized(
                            ImageEditingViewPoint(change.position.x.toDouble(), change.position.y.toDouble())
                        ) ?: return@detectDragGestures
                        fixedAspectNormalizedCropFromDragOrNull(
                            anchor = start,
                            current = current,
                            imageWidth = bitmap.width,
                            imageHeight = bitmap.height,
                            targetWidth = targetWidth,
                            targetHeight = targetHeight
                        )?.let { crop = it }
                    }
                }
        ) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
            CropOverlay(bitmap = bitmap, canvasSize = canvasSize, crop = crop)
        }
    }

    if (confirmDiscard) {
        DiscardImageEditsDialog(
            onDiscard = onBack,
            onKeepEditing = { confirmDiscard = false }
        )
    }
}

/**
 * 编辑画布尺寸摘要的稳定信号：只回答「解码时有没有被安全缩放」和四个尺寸数字。
 *
 * 旧实现（boundedImageSubtitle）在一个非 @Composable 纯函数里拼中文句子，取不到
 * stringResource，于是英文界面也照旧显示中文。现在纯函数只产出这个分类，文案由
 * [boundedImageSummaryText] 在 Compose 层按 [BoundedImageSummaryKind] 渲染。
 */
internal enum class BoundedImageSummaryKind {
    /** 解码按 inSampleSize 缩小过：界面要说明用户看到的是缩略尺寸。 */
    SCALED,

    /** 解码尺寸就是编辑尺寸：只显示宽×高。 */
    EXACT,
}

/** [BoundedImageSummaryKind] 的载荷：分类 + 源尺寸 + 编辑尺寸。 */
internal data class BoundedImageSummary(
    val kind: BoundedImageSummaryKind,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val editWidth: Int,
    val editHeight: Int,
)

/** 纯函数：只按 sampleSize 分类并搬运数字，不产生任何本地化文案。 */
internal fun boundedImageSummary(
    sourceWidth: Int,
    sourceHeight: Int,
    bitmap: Bitmap,
    sampleSize: Int
): BoundedImageSummary = BoundedImageSummary(
    kind = if (sampleSize > 1) {
        BoundedImageSummaryKind.SCALED
    } else {
        BoundedImageSummaryKind.EXACT
    },
    sourceWidth = sourceWidth,
    sourceHeight = sourceHeight,
    editWidth = bitmap.width,
    editHeight = bitmap.height
)

/**
 * 把尺寸摘要渲染成文案：带词的句子走资源，宽×高这种纯数字拼接保持语言无关
 * （与本模块其它地方 `"$zoomPercent%"` 的写法一致）。
 */
@Composable
internal fun boundedImageSummaryText(summary: BoundedImageSummary): String =
    when (summary.kind) {
        BoundedImageSummaryKind.SCALED -> stringResource(
            R.string.image_generation_editor_bounded_dimensions,
            summary.sourceWidth,
            summary.sourceHeight,
            summary.editWidth,
            summary.editHeight
        )
        BoundedImageSummaryKind.EXACT -> "${summary.editWidth}×${summary.editHeight}"
    }

/**
 * [ImageEditingFailure] 到界面文案资源的唯一映射。
 *
 * 枚举是生产端（ImageGenerationBitmapEditing.kt）发出的机器可读信号；这里只做枚举 → 文案，
 * 不读异常消息的措辞。新增分类时本 `when` 是穷尽的，漏一条编译不过。
 */
@StringRes
internal fun ImageEditingFailure.messageRes(): Int = when (this) {
    ImageEditingFailure.SOURCE_UNREADABLE ->
        R.string.image_generation_editor_failure_source_unreadable
    ImageEditingFailure.SOURCE_TOO_LARGE ->
        R.string.image_generation_editor_failure_source_too_large
    ImageEditingFailure.SOURCE_DIMENSIONS_UNSUPPORTED ->
        R.string.image_generation_editor_failure_dimensions_unsupported
    ImageEditingFailure.CROP_TOO_SMALL -> R.string.image_generation_editor_crop_too_small
    ImageEditingFailure.MASK_INVALID -> R.string.image_generation_editor_failure_mask_invalid
    ImageEditingFailure.OUTPUT_SAVE_FAILED ->
        R.string.image_generation_editor_failure_output_save_failed
}

/**
 * 把编辑失败渲染成文案。
 *
 * 判据是异常类型 + [ImageEditingFailure] 枚举，不再看消息用哪种语言写。旧实现用「异常消息里
 * 有没有汉字」判断能否直接上屏：那是语言判据，英文界面下恒为 false，任何具体原因都会一律退化成
 * fallback，而且英文技术细节（可能带路径）反而有机会被当成文案贴出去。
 *
 * 只有本模块自己抛出的 [ImageEditingException] 带得出具体原因；其它异常（系统 IO、编解码库、
 * 存储权限）一律用调用方已本地化的 [fallback]，原始消息只进日志。
 */
internal fun Throwable.userFacingEditingMessage(context: Context, fallback: String): String {
    val failure = (this as? ImageEditingException)?.failure ?: return fallback
    return context.getString(failure.messageRes())
}
