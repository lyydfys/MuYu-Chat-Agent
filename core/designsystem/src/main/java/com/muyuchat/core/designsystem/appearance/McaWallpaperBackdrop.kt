package com.muyuchat.core.designsystem.appearance

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import com.muyuchat.core.designsystem.McaShape

/**
 * Default scrim strength over a user wallpaper.
 *
 * A photo behind text is the fastest way to lose contrast, and the failure mode is "the user cannot
 * read the app". 0.72 of the theme background keeps the photograph clearly visible as a texture while
 * leaving `onSurface` / `onSurfaceVariant` at their normal contrast ratios; it is the value used by the
 * settings preview and by the app surface, so the preview and the real thing agree.
 */
public val McaWallpaperScrimAlpha: Float = 0.72f

/**
 * Paints [wallpaper] as the background with the theme's scrim over it, and puts [content] on top.
 *
 * Colours come from [MaterialTheme] only, so light and dark both stay correct from one call site: the
 * scrim is the *scheme's* background, never a hardcoded black or white.
 *
 * Rendering contract:
 *  - a null wallpaper draws nothing extra, so a caller can wrap the whole app once and pay nothing when
 *    the feature is unused;
 *  - the image is [ContentScale.Crop] and fills the box, because a wallpaper is decorative and must not
 *    change layout geometry;
 *  - the scrim is drawn whenever the image is, so text contrast never depends on the photograph.
 *
 * @param wallpaper decoded image already bounded by the app's wallpaper store, or null.
 * @param scrimAlpha 0 = raw photo, 1 = fully the theme background. Defaults to [McaWallpaperScrimAlpha].
 */
@Composable
public fun McaWallpaperBackdrop(
    wallpaper: ImageBitmap?,
    modifier: Modifier = Modifier,
    scrimAlpha: Float = McaWallpaperScrimAlpha,
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier = modifier) {
        if (wallpaper != null) {
            Image(
                painter = BitmapPainter(wallpaper),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        MaterialTheme.colorScheme.background.copy(alpha = scrimAlpha.coerceIn(0f, 1f))
                    )
            )
        }
        Box(modifier = Modifier.fillMaxSize(), content = content)
    }
}

/**
 * Fixed-slot thumbnail of [wallpaper] for the settings row and the preview card.
 *
 * Kept in the design system so every appearance surface renders the same crop; the caller supplies an
 * already-bounded bitmap, so this composable never decodes or downscales a full-size image.
 *
 * @param emptyLabel Chinese text drawn when no wallpaper is set.
 */
@Composable
public fun McaWallpaperThumbnail(
    wallpaper: ImageBitmap?,
    modifier: Modifier = Modifier,
    emptyLabel: String = "未设置"
) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceVariant, McaShape.CardAction),
        contentAlignment = Alignment.Center
    ) {
        if (wallpaper != null) {
            Image(
                painter = BitmapPainter(wallpaper),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = emptyLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
