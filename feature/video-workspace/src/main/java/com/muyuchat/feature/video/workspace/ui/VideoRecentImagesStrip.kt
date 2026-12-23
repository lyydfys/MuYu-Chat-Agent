package com.muyuchat.feature.video.workspace.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.video.contract.VideoRecentImage
import com.muyuchat.feature.video.workspace.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Compact horizontal thumbnail strip showing recently generated local images inside the I2V
 * first-frame selection area.
 *
 * When empty, renders a single compact muted line so it never occupies a large empty card.
 */
@Composable
internal fun VideoRecentImagesStrip(
    recentImages: List<VideoRecentImage>,
    selectedUriString: String?,
    onSelectImage: (VideoRecentImage) -> Unit,
    onApplyImagePrompt: ((VideoRecentImage) -> Unit)? = null,
    feedbackText: String? = null,
    promptApplyCandidate: VideoRecentImage? = null,
    modifier: Modifier = Modifier,
) {
    val sectionTitle = stringResource(R.string.video_recent_images_title)
    val emptyHint = stringResource(R.string.video_recent_images_empty_hint)
    val usePromptLabel = stringResource(R.string.video_recent_images_use_prompt_cta)
    val selectedThumbA11y = stringResource(R.string.video_recent_images_thumb_selected_a11y)
    val pickThumbA11y = stringResource(R.string.video_recent_images_thumb_pick_a11y)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("video.recent_images_strip"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (recentImages.isEmpty()) {
            Text(
                text = emptyHint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("video.recent_images_empty"),
            )
            return@Column
        }

        Text(
            text = sectionTitle,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            recentImages.forEach { item ->
                key(item.id) {
                    val isSelected = !selectedUriString.isNullOrBlank() &&
                        selectedUriString == item.imageReference
                    RecentImageThumbnailTile(
                        item = item,
                        isSelected = isSelected,
                        a11yLabel = if (isSelected) selectedThumbA11y else pickThumbA11y,
                        onClick = { onSelectImage(item) },
                    )
                }
            }
        }

        if (!feedbackText.isNullOrBlank() || (promptApplyCandidate != null && onApplyImagePrompt != null)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!feedbackText.isNullOrBlank()) {
                    Text(
                        text = feedbackText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("video.recent_images_feedback"),
                    )
                }
                if (promptApplyCandidate != null && onApplyImagePrompt != null) {
                    McaButton(
                        onClick = { onApplyImagePrompt(promptApplyCandidate) },
                        style = McaButtonStyle.Text,
                        modifier = Modifier.testTag("video.recent_images_apply_prompt"),
                    ) {
                        Text(usePromptLabel)
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentImageThumbnailTile(
    item: VideoRecentImage,
    isSelected: Boolean,
    a11yLabel: String,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    var thumb by remember(item.imageReference) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.imageReference) {
        thumb = withContext(Dispatchers.IO) {
            decodeVideoThumbnailBitmap(context, item.imageReference, maxEdgePx = 192)
        }
    }
    val shape = RoundedCornerShape(10.dp)
    val borderColor = if (isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }
    val borderWidth = if (isSelected) 2.dp else 1.dp

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(borderWidth, borderColor),
        modifier = Modifier
            .size(58.dp)
            .clip(shape)
            .then(
                if (isSelected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape)
                else Modifier,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = a11yLabel
                selected = isSelected
            }
            .testTag("video.recent_image.${item.id}"),
    ) {
        val bitmap = thumb
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = McaIcons.Image,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(McaIconSize.S),
                )
            }
        }
    }
}

private const val THUMB_MAX_BYTES = 16 * 1024 * 1024

internal fun decodeVideoThumbnailBitmap(
    context: Context,
    uriString: String,
    maxEdgePx: Int,
): Bitmap? = runCatching {
    val bytes = readBoundedImageBytes(context, uriString) ?: return@runCatching null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val largest = maxOf(bounds.outWidth, bounds.outHeight)
    if (largest > 0) {
        var sampleSize = 1
        while (largest / sampleSize > maxEdgePx * 2) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.let { return@runCatching it }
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
}.getOrNull()

private fun readBoundedImageBytes(context: Context, uriString: String): ByteArray? {
    val trimmed = uriString.trim()
    val stream = when {
        trimmed.startsWith("/") -> File(trimmed).takeIf { it.isFile }?.let(::FileInputStream)
        trimmed.startsWith("file://", ignoreCase = true) -> {
            Uri.parse(trimmed).path?.let(::File)?.takeIf { it.isFile }?.let(::FileInputStream)
        }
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
            if (total > THUMB_MAX_BYTES) return null
            out.write(buf, 0, read)
        }
        out.toByteArray().takeIf { it.isNotEmpty() }
    }
}
