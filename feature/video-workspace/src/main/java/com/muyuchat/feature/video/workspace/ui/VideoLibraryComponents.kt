package com.muyuchat.feature.video.workspace.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.video.contract.VideoMediaProjection
import com.muyuchat.feature.video.workspace.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Thumbnail surface and destructive confirmation of the media library (V1-05).
 *
 * Every user-visible string of this file lives in
 * values/strings_videow_video_library_components.xml and is read through `stringResource` at
 * composable scope. The retry callback, the `Modifier.semantics` block and the busy-state
 * selections run outside composition, so they only read values hoisted above them.
 */

@Composable
internal fun VideoThumbnail(
    media: VideoMediaProjection,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val thumbnailDescription = stringResource(R.string.video_library_components_thumbnail_a11y)
    val reloadThumbnailDescription = stringResource(
        R.string.video_library_components_thumbnail_retry_a11y,
    )
    var attempt by remember(media.mediaId.value) { mutableIntStateOf(0) }
    var loading by remember(media.mediaId.value, attempt) { mutableStateOf(true) }
    var failed by remember(media.mediaId.value, attempt) { mutableStateOf(false) }
    var bitmap by remember(media.mediaId.value, attempt) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(media.mediaId.value, attempt) {
        loading = true
        failed = false
        bitmap = null
        val frame = withContext(Dispatchers.IO) {
            loadVideoThumbnail(context, media.reference)
        }
        bitmap = frame
        failed = frame == null
        loading = false
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = modifier,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val frame = bitmap
            when {
                frame != null -> Image(
                    bitmap = frame.asImageBitmap(),
                    contentDescription = thumbnailDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )

                failed -> {
                    Icon(
                        McaIcons.BrokenImage,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(McaIconSize.S),
                    )
                    McaIconButton(
                        contentDescription = reloadThumbnailDescription,
                        onClick = { attempt += 1 },
                        size = 48.dp,
                        glyphSize = McaIconSize.S,
                        modifier = Modifier.align(Alignment.BottomEnd).testTag("video.thumbnail_retry"),
                    ) {
                        Icon(McaIcons.Refresh, contentDescription = null)
                    }
                }

                loading -> CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            }
        }
    }
}

@Composable
internal fun VideoDeleteConfirmDialog(
    busy: Boolean,
    error: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    // The dialog slots, the `Modifier.semantics` block and the busy selections run outside
    // composition, so every string is resolved here and only selected below.
    val dialogTitle = stringResource(R.string.video_library_components_delete_title)
    val dialogBody = stringResource(R.string.video_library_components_delete_body)
    val deleteLabel = stringResource(R.string.video_library_components_delete)
    val deletingLabel = stringResource(R.string.video_library_components_deleting)
    val deleteDescription = stringResource(R.string.video_library_components_delete_confirm_a11y)
    val deletingDescription = stringResource(R.string.video_library_components_deleting_a11y)
    val deletingState = stringResource(R.string.video_library_components_deleting_state)
    val cancelLabel = stringResource(R.string.video_library_components_cancel)
    val cancelDescription = stringResource(R.string.video_library_components_cancel_delete_a11y)
    McaDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(dialogTitle) },
        text = {
            Column {
                Text(dialogBody)
                if (error != null) {
                    // The spoken name of this line carries the runtime failure detail.
                    val deleteFailedDescription = stringResource(
                        R.string.video_library_components_delete_error_a11y,
                        error,
                    )
                    Text(
                        error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .testTag("video.delete_error")
                            .semantics { contentDescription = deleteFailedDescription },
                    )
                }
            }
        },
        confirmButton = {
            A11yLabeledControl(
                contentDescription = if (busy) deletingDescription else deleteDescription,
                stateDescription = if (busy) deletingState else null,
                enabled = !busy,
                onClick = onConfirm,
            ) {
                McaButton(
                    onClick = onConfirm,
                    style = McaButtonStyle.Text,
                    enabled = !busy,
                    loading = busy,
                    contentColor = MaterialTheme.colorScheme.error,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("video.delete_confirm"),
                ) {
                    Text(if (busy) deletingLabel else deleteLabel)
                }
            }
        },
        dismissButton = {
            A11yLabeledControl(
                contentDescription = cancelDescription,
                enabled = !busy,
                onClick = onDismiss,
            ) {
                McaButton(
                    onClick = onDismiss,
                    style = McaButtonStyle.Text,
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(cancelLabel)
                }
            }
        },
    )
}

/**
 * First meaningful frame of the owner's content URI, scaled to card size. Any decode failure is
 * reported as null so the caller can show the retryable placeholder instead of a broken image.
 */
private fun loadVideoThumbnail(context: Context, reference: String): Bitmap? {
    val uri = runCatching { Uri.parse(reference) }.getOrNull() ?: return null
    if (!uri.scheme.equals("content", ignoreCase = true)) return null
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?.let { scaleDown(it, 320) }
        frame ?: retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?.let { lateFrame -> scaleDown(lateFrame, 320) }
    } catch (failure: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

private fun scaleDown(bitmap: Bitmap, maxWidth: Int): Bitmap {
    if (bitmap.width <= maxWidth || bitmap.width <= 0) return bitmap
    val targetHeight = (bitmap.height * (maxWidth.toFloat() / bitmap.width))
        .toInt()
        .coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(bitmap, maxWidth, targetHeight, true)
    if (scaled !== bitmap) bitmap.recycle()
    return scaled
}

/**
 * Extracts the last frame of a published clip to `files/video/cache/last_frame_<mediaId>.png`
 * so the user can seamlessly continue generation in I2V / I2VA mode.
 */
internal fun extractLastFrameToCache(
    context: Context,
    media: VideoMediaProjection,
): java.io.File? {
    val uri = runCatching { Uri.parse(media.reference) }.getOrNull() ?: return null
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: (media.durationUs / 1_000L)
        val targetUs = ((durationMs - 40L).coerceAtLeast(0L)) * 1_000L
        val bitmap = retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST)
            ?: retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: return null
        val cacheDir = java.io.File(context.filesDir, "video/cache").apply { mkdirs() }
        val safeId = media.mediaId.value.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val outFile = java.io.File(cacheDir, "last_frame_$safeId.png")
        outFile.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        outFile.takeIf { it.isFile && it.length() > 0L }
    } catch (_: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}
