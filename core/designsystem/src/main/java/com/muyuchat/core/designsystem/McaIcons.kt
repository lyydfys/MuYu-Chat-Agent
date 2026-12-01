package com.muyuchat.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Unified Gemini-clear uniform stroke width on the 24x24 optical grid.
 *
 * Every icon in [McaIcons] is built lazily on first read with 2dp optical padding,
 * [StrokeCap.Round] terminals, and [StrokeJoin.Round] corners — zero dependency on
 * `material-icons-extended` and zero `<clinit>` main-thread spike at cold start.
 */
private const val MCA_STROKE_DEFAULT = 1.68f
private const val MCA_STROKE_EMPHASIS = 1.74f

private inline fun mcaStrokeIcon(
    name: String,
    strokeWidth: Float = MCA_STROKE_DEFAULT,
    autoMirror: Boolean = false,
    crossinline block: PathBuilder.() -> Unit,
): Lazy<ImageVector> = lazy(LazyThreadSafetyMode.NONE) {
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = autoMirror,
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = { block() },
        )
    }.build()
}

private inline fun mcaMixedIcon(
    name: String,
    strokeWidth: Float = MCA_STROKE_DEFAULT,
    autoMirror: Boolean = false,
    crossinline strokes: PathBuilder.() -> Unit,
    crossinline fills: PathBuilder.() -> Unit,
): Lazy<ImageVector> = lazy(LazyThreadSafetyMode.NONE) {
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = autoMirror,
    ).apply {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = strokeWidth,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = { strokes() },
        )
        path(
            fill = SolidColor(Color.Black),
            pathBuilder = { fills() },
        )
    }.build()
}

private inline fun mcaFilledIcon(
    name: String,
    autoMirror: Boolean = false,
    fillType: PathFillType = PathFillType.NonZero,
    crossinline block: PathBuilder.() -> Unit,
): Lazy<ImageVector> = lazy(LazyThreadSafetyMode.NONE) {
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = autoMirror,
    ).apply {
        path(
            fill = SolidColor(Color.Black),
            pathFillType = fillType,
            pathBuilder = { block() },
        )
    }.build()
}

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx + r, cy)
    arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, cx - r, cy)
    arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, cx + r, cy)
    close()
}

private fun PathBuilder.roundRect(l: Float, t: Float, r: Float, b: Float, radius: Float) {
    val rad = radius.coerceAtMost(minOf((r - l) / 2f, (b - t) / 2f))
    moveTo(l + rad, t)
    horizontalLineTo(r - rad)
    quadTo(r, t, r, t + rad)
    verticalLineTo(b - rad)
    quadTo(r, b, r - rad, b)
    horizontalLineTo(l + rad)
    quadTo(l, b, l, b - rad)
    verticalLineTo(t + rad)
    quadTo(l, t, l + rad, t)
    close()
}

/**
 * Semantic entry point for product icons. Directional actions mirror automatically in RTL layouts.
 * Dual-state semantic pairs ([PinUnselected]/[PushPin], [FavoriteBorder]/[Favorite]) contrast
 * 1.68dp outlines against solid filled active silhouettes, matching flagship Material Symbols.
 */
public object McaIcons {
    // ---- Directional (autoMirror = true) ----------------------------------------------------

    public val Back: ImageVector by mcaStrokeIcon("McaBack", autoMirror = true) {
        moveTo(19f, 12f)
        horizontalLineTo(5.5f)
        moveTo(11.2f, 6.2f)
        lineTo(5.2f, 12f)
        lineTo(11.2f, 17.8f)
    }

    public val Forward: ImageVector by mcaStrokeIcon("McaForward", autoMirror = true) {
        moveTo(9.4f, 6.2f)
        lineTo(15.2f, 12f)
        lineTo(9.4f, 17.8f)
    }

    public val Previous: ImageVector by mcaStrokeIcon("McaPrevious", autoMirror = true) {
        moveTo(14.6f, 6.2f)
        lineTo(8.8f, 12f)
        lineTo(14.6f, 17.8f)
    }

    /** Optically centered on (12, 12) so circular send buttons need no manual x-offset. */
    public val Send: ImageVector by mcaStrokeIcon("McaSend", strokeWidth = MCA_STROKE_EMPHASIS, autoMirror = true) {
        moveTo(4.8f, 5.2f)
        lineTo(20.0f, 12f)
        lineTo(4.8f, 18.8f)
        lineTo(7.6f, 12f)
        close()
        moveTo(7.6f, 12f)
        horizontalLineTo(13.6f)
    }

    public val Undo: ImageVector by mcaStrokeIcon("McaUndo", autoMirror = true) {
        moveTo(9.2f, 6.5f)
        lineTo(5f, 10.5f)
        lineTo(9.2f, 14.5f)
        moveTo(5.4f, 10.5f)
        horizontalLineTo(14.2f)
        arcTo(4.6f, 4.6f, 0f, isMoreThanHalf = false, isPositiveArc = true, 18.8f, 15.1f)
        verticalLineTo(17.5f)
    }

    public val Redo: ImageVector by mcaStrokeIcon("McaRedo", autoMirror = true) {
        moveTo(14.8f, 6.5f)
        lineTo(19f, 10.5f)
        lineTo(14.8f, 14.5f)
        moveTo(18.6f, 10.5f)
        horizontalLineTo(9.8f)
        arcTo(4.6f, 4.6f, 0f, isMoreThanHalf = false, isPositiveArc = false, 5.2f, 15.1f)
        verticalLineTo(17.5f)
    }

    public val FormatListBulleted: ImageVector by mcaMixedIcon(
        name = "McaFormatListBulleted",
        autoMirror = true,
        strokes = {
            moveTo(9.2f, 7f); horizontalLineTo(19.5f)
            moveTo(9.2f, 12f); horizontalLineTo(19.5f)
            moveTo(9.2f, 17f); horizontalLineTo(19.5f)
        },
        fills = {
            circle(5.0f, 7f, 1.15f)
            circle(5.0f, 12f, 1.15f)
            circle(5.0f, 17f, 1.15f)
        },
    )

    public val HelpOutline: ImageVector by mcaMixedIcon(
        name = "McaHelpOutline",
        autoMirror = true,
        strokes = {
            circle(12f, 12f, 8.8f)
            moveTo(9.5f, 9.4f)
            arcTo(2.6f, 2.5f, 0f, isMoreThanHalf = true, isPositiveArc = true, 13.3f, 11.7f)
            quadTo(12f, 12.4f, 12f, 13.7f)
        },
        fills = {
            circle(12f, 16.7f, 1.05f)
        },
    )

    public val OpenInNew: ImageVector by mcaStrokeIcon("McaOpenInNew", autoMirror = true) {
        moveTo(10.5f, 5.2f)
        horizontalLineTo(6.8f)
        quadTo(5f, 5.2f, 5f, 7f)
        verticalLineTo(17.2f)
        quadTo(5f, 19f, 6.8f, 19f)
        horizontalLineTo(17f)
        quadTo(18.8f, 19f, 18.8f, 17.2f)
        verticalLineTo(13.5f)
        moveTo(14f, 5.2f)
        horizontalLineTo(18.8f)
        verticalLineTo(10f)
        moveTo(18.5f, 5.5f)
        lineTo(11.2f, 12.8f)
    }

    public val List: ImageVector by mcaStrokeIcon("McaList", autoMirror = true) {
        moveTo(4.5f, 7f); horizontalLineTo(6.3f)
        moveTo(9.2f, 7f); horizontalLineTo(19.5f)
        moveTo(4.5f, 12f); horizontalLineTo(6.3f)
        moveTo(9.2f, 12f); horizontalLineTo(19.5f)
        moveTo(4.5f, 17f); horizontalLineTo(6.3f)
        moveTo(9.2f, 17f); horizontalLineTo(19.5f)
    }

    public val ChevronRight: ImageVector by mcaStrokeIcon("McaChevronRight", autoMirror = true) {
        moveTo(9.4f, 6.2f)
        lineTo(15.2f, 12f)
        lineTo(9.4f, 17.8f)
    }

    // ---- Dual-state Outline <-> Filled pairs ------------------------------------------------

    public val PinUnselected: ImageVector by mcaStrokeIcon("McaPinUnselected") {
        moveTo(9.2f, 4.4f)
        horizontalLineTo(14.8f)
        moveTo(10f, 4.4f)
        lineTo(9.5f, 10.6f)
        lineTo(7.2f, 13.2f)
        horizontalLineTo(16.8f)
        lineTo(14.5f, 10.6f)
        lineTo(14f, 4.4f)
        moveTo(12f, 13.2f)
        verticalLineTo(19.8f)
    }

    public val PushPin: ImageVector by mcaMixedIcon(
        name = "McaPushPin",
        strokes = {
            moveTo(9.2f, 4.4f)
            horizontalLineTo(14.8f)
            moveTo(12f, 13.2f)
            verticalLineTo(19.8f)
        },
        fills = {
            moveTo(9.4f, 4.2f)
            horizontalLineTo(14.6f)
            lineTo(15.1f, 10.3f)
            lineTo(17.4f, 13.2f)
            quadTo(17.7f, 13.7f, 17.1f, 13.9f)
            horizontalLineTo(6.9f)
            quadTo(6.3f, 13.7f, 6.6f, 13.2f)
            lineTo(8.9f, 10.3f)
            close()
        },
    )

    public val FavoriteBorder: ImageVector by mcaStrokeIcon("McaFavoriteBorder") {
        moveTo(12f, 19.2f)
        curveTo(12f, 19.2f, 4.6f, 14.6f, 4.6f, 9.4f)
        curveTo(4.6f, 6.8f, 6.6f, 5.0f, 9.0f, 5.0f)
        curveTo(10.5f, 5.0f, 11.4f, 5.8f, 12f, 6.8f)
        curveTo(12.6f, 5.8f, 13.5f, 5.0f, 15.0f, 5.0f)
        curveTo(17.4f, 5.0f, 19.4f, 6.8f, 19.4f, 9.4f)
        curveTo(19.4f, 14.6f, 12f, 19.2f, 12f, 19.2f)
        close()
    }

    public val Favorite: ImageVector by mcaFilledIcon("McaFavorite") {
        moveTo(12f, 19.8f)
        curveTo(12f, 19.8f, 4.2f, 15.0f, 4.2f, 9.4f)
        curveTo(4.2f, 6.5f, 6.4f, 4.6f, 9.0f, 4.6f)
        curveTo(10.5f, 4.6f, 11.4f, 5.5f, 12f, 6.6f)
        curveTo(12.6f, 5.5f, 13.5f, 4.6f, 15.0f, 4.6f)
        curveTo(17.6f, 4.6f, 19.8f, 6.5f, 19.8f, 9.4f)
        curveTo(19.8f, 15.0f, 12f, 19.8f, 12f, 19.8f)
        close()
    }

    // ---- Preserved flagship 1.68dp micro-action set ----------------------------------------

    public val Tune: ImageVector by mcaStrokeIcon("McaTune") {
        moveTo(4f, 8f)
        horizontalLineTo(12.2f)
        moveTo(16.8f, 8f)
        horizontalLineTo(20f)
        circle(14.5f, 8f, 2.3f)
        moveTo(4f, 16f)
        horizontalLineTo(7.2f)
        moveTo(11.8f, 16f)
        horizontalLineTo(20f)
        circle(9.5f, 16f, 2.3f)
    }

    public val Check: ImageVector by mcaStrokeIcon("McaCheck", strokeWidth = MCA_STROKE_EMPHASIS) {
        moveTo(5.2f, 12.6f)
        lineTo(9.8f, 17.2f)
        lineTo(19.0f, 7.2f)
    }

    public val ContentCopy: ImageVector by mcaStrokeIcon("McaContentCopy") {
        roundRect(9f, 9f, 20f, 20f, 2.2f)
        moveTo(5f, 15f)
        verticalLineTo(6.2f)
        quadTo(5f, 4f, 7.2f, 4f)
        horizontalLineTo(15f)
    }

    public val Edit: ImageVector by mcaStrokeIcon("McaEdit") {
        moveTo(15.8f, 4.4f)
        quadTo(17.1f, 3.1f, 18.4f, 4.4f)
        lineTo(19.6f, 5.6f)
        quadTo(20.9f, 6.9f, 19.6f, 8.2f)
        lineTo(9.2f, 18.6f)
        lineTo(4.5f, 19.5f)
        lineTo(5.4f, 14.8f)
        close()
        moveTo(13.8f, 6.4f)
        lineTo(17.6f, 10.2f)
    }

    public val MoreVert: ImageVector by mcaFilledIcon("McaMoreVert") {
        val r = 1.45f
        circle(12f, 5.5f, r)
        circle(12f, 12f, r)
        circle(12f, 18.5f, r)
    }

    /** 横排三点：任务行尾的二级菜单入口（与 [MoreVert] 同一尺寸与间距，只换排布方向）。 */
    public val MoreHoriz: ImageVector by mcaFilledIcon("McaMoreHoriz") {
        val r = 1.45f
        circle(5.5f, 12f, r)
        circle(12f, 12f, r)
        circle(18.5f, 12f, r)
    }

    public val Replay: ImageVector by mcaStrokeIcon("McaReplay") {
        moveTo(11.8f, 3.3f)
        lineTo(9.0f, 5.7f)
        lineTo(11.8f, 8.1f)
        moveTo(9.3f, 5.7f)
        horizontalLineTo(12f)
        arcTo(6.8f, 6.8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 5.6f, 10.2f)
    }

    public val Search: ImageVector by mcaStrokeIcon("McaSearch") {
        circle(10.8f, 10.8f, 6.0f)
        moveTo(15.2f, 15.2f)
        lineTo(19.5f, 19.5f)
    }

    // ---- Navigation, Chrome & Controls -----------------------------------------------------

    public val ExpandLess: ImageVector by mcaStrokeIcon("McaExpandLess") {
        moveTo(6.2f, 14.8f)
        lineTo(12f, 9.0f)
        lineTo(17.8f, 14.8f)
    }

    public val ExpandMore: ImageVector by mcaStrokeIcon("McaExpandMore") {
        moveTo(6.2f, 9.2f)
        lineTo(12f, 15.0f)
        lineTo(17.8f, 9.2f)
    }

    public val KeyboardArrowDown: ImageVector by mcaStrokeIcon("McaKeyboardArrowDown") {
        moveTo(6.4f, 9.4f)
        lineTo(12f, 15.0f)
        lineTo(17.6f, 9.4f)
    }

    public val KeyboardArrowUp: ImageVector by mcaStrokeIcon("McaKeyboardArrowUp") {
        moveTo(6.4f, 14.6f)
        lineTo(12f, 9.0f)
        lineTo(17.6f, 14.6f)
    }

    public val Menu: ImageVector by mcaStrokeIcon("McaMenu") {
        moveTo(4.5f, 6.8f); horizontalLineTo(19.5f)
        moveTo(4.5f, 12f); horizontalLineTo(19.5f)
        moveTo(4.5f, 17.2f); horizontalLineTo(19.5f)
    }

    public val Add: ImageVector by mcaStrokeIcon("McaAdd", strokeWidth = MCA_STROKE_EMPHASIS) {
        moveTo(12f, 5.2f); verticalLineTo(18.8f)
        moveTo(5.2f, 12f); horizontalLineTo(18.8f)
    }

    public val Remove: ImageVector by mcaStrokeIcon("McaRemove", strokeWidth = MCA_STROKE_EMPHASIS) {
        moveTo(5.2f, 12f); horizontalLineTo(18.8f)
    }

    public val Close: ImageVector by mcaStrokeIcon("McaClose") {
        moveTo(6.4f, 6.4f); lineTo(17.6f, 17.6f)
        moveTo(17.6f, 6.4f); lineTo(6.4f, 17.6f)
    }

    public val Clear: ImageVector by mcaStrokeIcon("McaClear") {
        moveTo(6.4f, 6.4f); lineTo(17.6f, 17.6f)
        moveTo(17.6f, 6.4f); lineTo(6.4f, 17.6f)
    }

    public val Stop: ImageVector by mcaFilledIcon("McaStop") {
        roundRect(7.2f, 7.2f, 16.8f, 16.8f, 2.2f)
    }

    public val PlayArrow: ImageVector by mcaStrokeIcon("McaPlayArrow") {
        moveTo(7.8f, 5.8f)
        lineTo(18.2f, 12f)
        lineTo(7.8f, 18.2f)
        close()
    }

    public val Refresh: ImageVector by mcaStrokeIcon("McaRefresh") {
        moveTo(18.8f, 13.7f)
        arcTo(7.0f, 7.0f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17.4f, 7.5f)
        moveTo(17.4f, 3.9f)
        verticalLineTo(7.5f)
        horizontalLineTo(13.8f)
    }

    public val Cached: ImageVector by mcaStrokeIcon("McaCached") {
        moveTo(18.8f, 10.6f)
        arcTo(7.0f, 7.0f, 0f, isMoreThanHalf = false, isPositiveArc = false, 6.6f, 7.4f)
        moveTo(6.2f, 4.6f); verticalLineTo(7.8f); horizontalLineTo(9.4f)
        moveTo(5.2f, 13.4f)
        arcTo(7.0f, 7.0f, 0f, isMoreThanHalf = false, isPositiveArc = false, 17.4f, 16.6f)
        moveTo(17.8f, 19.4f); verticalLineTo(16.2f); horizontalLineTo(14.6f)
    }

    public val FilterList: ImageVector by mcaStrokeIcon("McaFilterList") {
        moveTo(4.2f, 7f); horizontalLineTo(19.8f)
        moveTo(7.2f, 12f); horizontalLineTo(16.8f)
        moveTo(10.2f, 17f); horizontalLineTo(13.8f)
    }

    // ---- AI, Creation & Media --------------------------------------------------------------

    public val AutoAwesome: ImageVector by mcaStrokeIcon("McaAutoAwesome") {
        // Gemini-inspired four-point sparkle
        moveTo(10.6f, 4.0f)
        quadTo(11.3f, 10.7f, 18.0f, 11.4f)
        quadTo(11.3f, 12.1f, 10.6f, 18.8f)
        quadTo(9.9f, 12.1f, 3.2f, 11.4f)
        quadTo(9.9f, 10.7f, 10.6f, 4.0f)
        close()
        // Satellite micro-sparkle
        moveTo(18.2f, 4.2f); verticalLineTo(7.4f)
        moveTo(16.6f, 5.8f); horizontalLineTo(19.8f)
    }

    public val AutoFixHigh: ImageVector by mcaStrokeIcon("McaAutoFixHigh") {
        // Magic wand diagonal
        moveTo(5.2f, 18.8f); lineTo(15.6f, 8.4f)
        moveTo(12.8f, 11.2f); lineTo(14.8f, 13.2f)
        // Sparkle accents around tip
        moveTo(17.6f, 4.2f); verticalLineTo(7.0f)
        moveTo(16.2f, 5.6f); horizontalLineTo(19.0f)
        moveTo(9.4f, 4.8f); verticalLineTo(7.0f)
        moveTo(8.3f, 5.9f); horizontalLineTo(10.5f)
        moveTo(18.2f, 12.6f); verticalLineTo(14.8f)
        moveTo(17.1f, 13.7f); horizontalLineTo(19.3f)
    }

    public val Bolt: ImageVector by mcaStrokeIcon("McaBolt") {
        moveTo(13.2f, 3.8f)
        lineTo(6.2f, 13.2f)
        horizontalLineTo(11.8f)
        lineTo(10.8f, 20.2f)
        lineTo(17.8f, 10.8f)
        horizontalLineTo(12.2f)
        close()
    }

    public val Science: ImageVector by mcaStrokeIcon("McaScience") {
        moveTo(9.0f, 4.2f); horizontalLineTo(15.0f)
        moveTo(10.2f, 4.2f); verticalLineTo(9.2f)
        lineTo(5.6f, 17.4f)
        quadTo(4.8f, 19.2f, 6.8f, 19.2f)
        horizontalLineTo(17.2f)
        quadTo(19.2f, 19.2f, 18.4f, 17.4f)
        lineTo(13.8f, 9.2f)
        verticalLineTo(4.2f)
        moveTo(7.4f, 14.6f); horizontalLineTo(16.6f)
    }

    public val Psychology: ImageVector by mcaStrokeIcon("McaPsychology") {
        // Clean mind profile + inner neural sparkle
        moveTo(12.2f, 4.2f)
        arcTo(6.4f, 6.4f, 0f, isMoreThanHalf = false, isPositiveArc = false, 6.2f, 12.6f)
        quadTo(6.6f, 14.4f, 7.6f, 15.8f)
        verticalLineTo(19.2f)
        horizontalLineTo(15.4f)
        verticalLineTo(16.6f)
        horizontalLineTo(17.0f)
        quadTo(18.4f, 16.6f, 18.4f, 15.0f)
        verticalLineTo(13.2f)
        lineTo(19.6f, 11.8f)
        lineTo(18.2f, 9.6f)
        arcTo(6.2f, 6.2f, 0f, isMoreThanHalf = false, isPositiveArc = false, 12.2f, 4.2f)
        close()
        circle(11.8f, 10.2f, 1.9f)
    }

    public val Image: ImageVector by mcaMixedIcon(
        name = "McaImage",
        strokes = {
            roundRect(4.2f, 4.8f, 19.8f, 19.2f, 2.8f)
            moveTo(4.8f, 16.8f)
            lineTo(9.2f, 12.4f)
            lineTo(12.6f, 15.6f)
            lineTo(15.4f, 12.8f)
            lineTo(19.2f, 16.8f)
        },
        fills = {
            circle(8.8f, 9.0f, 1.25f)
        },
    )

    public val BrokenImage: ImageVector by mcaStrokeIcon("McaBrokenImage") {
        roundRect(4.2f, 4.8f, 19.8f, 19.2f, 2.8f)
        moveTo(4.4f, 13.0f)
        lineTo(8.2f, 10.4f)
        lineTo(11.6f, 13.6f)
        lineTo(15.2f, 10.4f)
        lineTo(19.6f, 13.4f)
    }

    public val PhotoCamera: ImageVector by mcaStrokeIcon("McaPhotoCamera") {
        moveTo(4.2f, 9.4f)
        quadTo(4.2f, 7.6f, 6.0f, 7.6f)
        horizontalLineTo(8.0f)
        lineTo(9.4f, 5.4f)
        horizontalLineTo(14.6f)
        lineTo(16.0f, 7.6f)
        horizontalLineTo(18.0f)
        quadTo(19.8f, 7.6f, 19.8f, 9.4f)
        verticalLineTo(17.2f)
        quadTo(19.8f, 19.0f, 18.0f, 19.0f)
        horizontalLineTo(6.0f)
        quadTo(4.2f, 19.0f, 4.2f, 17.2f)
        close()
        circle(12f, 13.2f, 3.1f)
    }

    public val PhotoLibrary: ImageVector by mcaStrokeIcon("McaPhotoLibrary") {
        roundRect(7.4f, 4.2f, 19.8f, 16.4f, 2.4f)
        moveTo(8.0f, 13.8f)
        lineTo(11.6f, 10.4f)
        lineTo(14.4f, 13.0f)
        lineTo(16.4f, 11.2f)
        lineTo(19.2f, 13.8f)
        moveTo(4.2f, 8.2f)
        verticalLineTo(17.4f)
        quadTo(4.2f, 19.6f, 6.4f, 19.6f)
        horizontalLineTo(15.6f)
    }

    public val ZoomIn: ImageVector by mcaStrokeIcon("McaZoomIn") {
        circle(10.8f, 10.8f, 6.0f)
        moveTo(15.2f, 15.2f); lineTo(19.5f, 19.5f)
        moveTo(10.8f, 8.2f); verticalLineTo(13.4f)
        moveTo(8.2f, 10.8f); horizontalLineTo(13.4f)
    }

    public val ZoomOut: ImageVector by mcaStrokeIcon("McaZoomOut") {
        circle(10.8f, 10.8f, 6.0f)
        moveTo(15.2f, 15.2f); lineTo(19.5f, 19.5f)
        moveTo(8.2f, 10.8f); horizontalLineTo(13.4f)
    }

    // ---- Files, Documents, Storage & Actions -----------------------------------------------

    public val AttachFile: ImageVector by mcaStrokeIcon("McaAttachFile") {
        moveTo(15.6f, 7.6f)
        lineTo(9.2f, 14.0f)
        arcTo(2.2f, 2.2f, 0f, isMoreThanHalf = false, isPositiveArc = false, 12.3f, 17.1f)
        lineTo(18.6f, 10.8f)
        arcTo(4.0f, 4.0f, 0f, isMoreThanHalf = false, isPositiveArc = false, 12.9f, 5.1f)
        lineTo(6.2f, 11.8f)
        arcTo(5.6f, 5.6f, 0f, isMoreThanHalf = false, isPositiveArc = false, 14.1f, 19.7f)
        lineTo(19.4f, 14.4f)
    }

    public val Delete: ImageVector by mcaStrokeIcon("McaDelete") {
        moveTo(4.8f, 6.8f); horizontalLineTo(19.2f)
        moveTo(9.2f, 6.8f)
        verticalLineTo(5.2f)
        quadTo(9.2f, 4.0f, 10.4f, 4.0f)
        horizontalLineTo(13.6f)
        quadTo(14.8f, 4.0f, 14.8f, 5.2f)
        verticalLineTo(6.8f)
        moveTo(6.8f, 6.8f)
        lineTo(7.6f, 17.8f)
        quadTo(7.8f, 19.6f, 9.6f, 19.6f)
        horizontalLineTo(14.4f)
        quadTo(16.2f, 19.6f, 16.4f, 17.8f)
        lineTo(17.2f, 6.8f)
        moveTo(10.2f, 10.4f); verticalLineTo(16.0f)
        moveTo(13.8f, 10.4f); verticalLineTo(16.0f)
    }

    public val Description: ImageVector by mcaStrokeIcon("McaDescription") {
        moveTo(6.6f, 4.2f)
        horizontalLineTo(13.8f)
        lineTo(18.2f, 8.6f)
        verticalLineTo(18.0f)
        quadTo(18.2f, 19.8f, 16.4f, 19.8f)
        horizontalLineTo(7.6f)
        quadTo(5.8f, 19.8f, 5.8f, 18.0f)
        verticalLineTo(6.0f)
        quadTo(5.8f, 4.2f, 6.6f, 4.2f)
        close()
        moveTo(13.6f, 4.4f); verticalLineTo(8.8f); horizontalLineTo(18.0f)
        moveTo(8.8f, 12.6f); horizontalLineTo(15.2f)
        moveTo(8.8f, 15.8f); horizontalLineTo(13.2f)
    }

    public val Download: ImageVector by mcaStrokeIcon("McaDownload") {
        moveTo(12f, 4.5f); verticalLineTo(14.4f)
        moveTo(8.2f, 11.0f); lineTo(12f, 14.8f); lineTo(15.8f, 11.0f)
        moveTo(5.0f, 16.2f)
        verticalLineTo(17.4f)
        quadTo(5.0f, 19.2f, 6.8f, 19.2f)
        horizontalLineTo(17.2f)
        quadTo(19.0f, 19.2f, 19.0f, 17.4f)
        verticalLineTo(16.2f)
    }

    public val FileDownload: ImageVector by mcaStrokeIcon("McaFileDownload") {
        moveTo(12f, 4.5f); verticalLineTo(14.4f)
        moveTo(8.2f, 11.0f); lineTo(12f, 14.8f); lineTo(15.8f, 11.0f)
        moveTo(5.0f, 16.2f)
        verticalLineTo(17.4f)
        quadTo(5.0f, 19.2f, 6.8f, 19.2f)
        horizontalLineTo(17.2f)
        quadTo(19.0f, 19.2f, 19.0f, 17.4f)
        verticalLineTo(16.2f)
    }

    /** Folded folder/document import glyph, distinct from [Download] for local-file import actions. */
    public val FileOpen: ImageVector by mcaStrokeIcon("McaFileOpen") {
        moveTo(12.2f, 19.0f)
        horizontalLineTo(6.4f)
        quadTo(4.6f, 19.0f, 4.6f, 17.2f)
        verticalLineTo(6.8f)
        quadTo(4.6f, 5.0f, 6.4f, 5.0f)
        horizontalLineTo(9.8f)
        lineTo(11.6f, 7.2f)
        horizontalLineTo(17.2f)
        quadTo(19.0f, 7.2f, 19.0f, 9.0f)
        verticalLineTo(11.0f)
        moveTo(14.2f, 16.4f); horizontalLineTo(19.8f)
        moveTo(17.2f, 13.8f); lineTo(19.8f, 16.4f); lineTo(17.2f, 19.0f)
    }

    public val UploadFile: ImageVector by mcaStrokeIcon("McaUploadFile") {
        moveTo(6.6f, 4.2f)
        horizontalLineTo(13.8f)
        lineTo(18.2f, 8.6f)
        verticalLineTo(18.0f)
        quadTo(18.2f, 19.8f, 16.4f, 19.8f)
        horizontalLineTo(7.6f)
        quadTo(5.8f, 19.8f, 5.8f, 18.0f)
        verticalLineTo(6.0f)
        quadTo(5.8f, 4.2f, 6.6f, 4.2f)
        close()
        moveTo(13.6f, 4.4f); verticalLineTo(8.8f); horizontalLineTo(18.0f)
        moveTo(12f, 16.6f); verticalLineTo(11.2f)
        moveTo(9.4f, 13.6f); lineTo(12f, 11.0f); lineTo(14.6f, 13.6f)
    }

    public val Folder: ImageVector by mcaStrokeIcon("McaFolder") {
        moveTo(4.2f, 7.2f)
        quadTo(4.2f, 5.4f, 6.0f, 5.4f)
        horizontalLineTo(9.6f)
        lineTo(11.4f, 7.6f)
        horizontalLineTo(18.0f)
        quadTo(19.8f, 7.6f, 19.8f, 9.4f)
        verticalLineTo(17.0f)
        quadTo(19.8f, 18.8f, 18.0f, 18.8f)
        horizontalLineTo(6.0f)
        quadTo(4.2f, 18.8f, 4.2f, 17.0f)
        close()
    }

    public val Save: ImageVector by mcaStrokeIcon("McaSave") {
        moveTo(5.0f, 6.6f)
        quadTo(5.0f, 4.8f, 6.8f, 4.8f)
        horizontalLineTo(15.6f)
        lineTo(19.0f, 8.2f)
        verticalLineTo(17.4f)
        quadTo(19.0f, 19.2f, 17.2f, 19.2f)
        horizontalLineTo(6.8f)
        quadTo(5.0f, 19.2f, 5.0f, 17.4f)
        close()
        moveTo(8.4f, 4.8f); verticalLineTo(9.0f); horizontalLineTo(14.8f); verticalLineTo(4.8f)
        roundRect(8.4f, 13.4f, 15.6f, 19.2f, 1.4f)
    }

    public val Share: ImageVector by mcaStrokeIcon("McaShare") {
        circle(17.2f, 6.2f, 2.2f)
        circle(6.8f, 12.0f, 2.2f)
        circle(17.2f, 17.8f, 2.2f)
        moveTo(8.8f, 10.9f); lineTo(15.2f, 7.3f)
        moveTo(8.8f, 13.1f); lineTo(15.2f, 16.7f)
    }

    public val Storage: ImageVector by mcaMixedIcon(
        name = "McaStorage",
        strokes = {
            roundRect(4.4f, 5.0f, 19.6f, 10.6f, 2.2f)
            roundRect(4.4f, 13.4f, 19.6f, 19.0f, 2.2f)
        },
        fills = {
            circle(8.0f, 7.8f, 1.05f)
            circle(8.0f, 16.2f, 1.05f)
        },
    )

    /** Stacked model-hub layers icon, distinct from [Settings] and [Folder]. */
    public val Layers: ImageVector by mcaStrokeIcon("McaLayers") {
        moveTo(12f, 4.4f)
        lineTo(19.6f, 8.6f)
        lineTo(12f, 12.8f)
        lineTo(4.4f, 8.6f)
        close()
        moveTo(4.4f, 12.4f); lineTo(12f, 16.6f); lineTo(19.6f, 12.4f)
        moveTo(4.4f, 16.0f); lineTo(12f, 20.0f); lineTo(19.6f, 16.0f)
    }

    public val AccountTree: ImageVector by mcaStrokeIcon("McaAccountTree") {
        roundRect(4.2f, 5.0f, 9.6f, 9.6f, 1.6f)
        roundRect(14.4f, 5.0f, 19.8f, 9.6f, 1.6f)
        roundRect(14.4f, 14.4f, 19.8f, 19.0f, 1.6f)
        moveTo(9.6f, 7.3f); horizontalLineTo(14.4f)
        moveTo(11.6f, 7.3f); verticalLineTo(16.7f); horizontalLineTo(14.4f)
    }

    public val Code: ImageVector by mcaStrokeIcon("McaCode") {
        moveTo(8.4f, 7.4f); lineTo(4.2f, 12f); lineTo(8.4f, 16.6f)
        moveTo(15.6f, 7.4f); lineTo(19.8f, 12f); lineTo(15.6f, 16.6f)
        moveTo(13.2f, 5.6f); lineTo(10.8f, 18.4f)
    }

    // ---- System, Status, Audio, Theme & Security -------------------------------------------

    public val Build: ImageVector by mcaStrokeIcon("McaBuild") {
        // Precision open-end wrench
        moveTo(14.4f, 6.2f)
        arcTo(4.4f, 4.4f, 0f, isMoreThanHalf = false, isPositiveArc = false, 11.2f, 11.0f)
        lineTo(5.6f, 16.6f)
        arcTo(1.8f, 1.8f, 0f, isMoreThanHalf = false, isPositiveArc = false, 8.2f, 19.2f)
        lineTo(13.8f, 13.6f)
        arcTo(4.4f, 4.4f, 0f, isMoreThanHalf = false, isPositiveArc = false, 18.6f, 10.4f)
        lineTo(16.4f, 12.2f)
        lineTo(14.2f, 10.0f)
        lineTo(16.0f, 7.8f)
        close()
    }

    public val ChatBubbleOutline: ImageVector by mcaStrokeIcon("McaChatBubbleOutline") {
        moveTo(6.6f, 5.0f)
        horizontalLineTo(17.4f)
        quadTo(19.6f, 5.0f, 19.6f, 7.2f)
        verticalLineTo(14.6f)
        quadTo(19.6f, 16.8f, 17.4f, 16.8f)
        horizontalLineTo(9.4f)
        lineTo(5.2f, 19.8f)
        verticalLineTo(16.8f)
        quadTo(4.4f, 16.4f, 4.4f, 14.6f)
        verticalLineTo(7.2f)
        quadTo(4.4f, 5.0f, 6.6f, 5.0f)
        close()
    }

    public val CheckCircle: ImageVector by mcaStrokeIcon("McaCheckCircle") {
        circle(12f, 12f, 8.6f)
        moveTo(8.4f, 12.2f)
        lineTo(10.8f, 14.6f)
        lineTo(15.8f, 9.4f)
    }

    public val DonutLarge: ImageVector by mcaStrokeIcon("McaDonutLarge") {
        moveTo(12f, 3.8f)
        arcTo(8.2f, 8.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20.2f, 12f)
        moveTo(18.6f, 16.8f)
        arcTo(8.2f, 8.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 12f, 20.2f)
        moveTo(8.2f, 19.2f)
        arcTo(8.2f, 8.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 8.2f, 4.8f)
    }

    public val Error: ImageVector by mcaFilledIcon("McaError", fillType = PathFillType.EvenOdd) {
        circle(12f, 12f, 9.0f)
        // Knocked-out exclamation mark
        roundRect(11.1f, 7.0f, 12.9f, 13.0f, 0.9f)
        circle(12f, 16.2f, 1.05f)
    }

    public val ErrorOutline: ImageVector by mcaMixedIcon(
        name = "McaErrorOutline",
        strokes = {
            circle(12f, 12f, 8.8f)
            moveTo(12f, 7.6f); verticalLineTo(12.8f)
        },
        fills = {
            circle(12f, 16.0f, 1.05f)
        },
    )

    public val Warning: ImageVector by mcaMixedIcon(
        name = "McaWarning",
        strokes = {
            moveTo(10.6f, 5.0f)
            quadTo(12f, 3.0f, 13.4f, 5.0f)
            lineTo(19.8f, 16.8f)
            quadTo(20.8f, 18.8f, 18.5f, 18.8f)
            horizontalLineTo(5.5f)
            quadTo(3.2f, 18.8f, 4.2f, 16.8f)
            close()
            moveTo(12f, 9.4f); verticalLineTo(13.4f)
        },
        fills = {
            circle(12f, 16.2f, 1.0f)
        },
    )

    public val Info: ImageVector by mcaMixedIcon(
        name = "McaInfo",
        strokes = {
            circle(12f, 12f, 8.8f)
            moveTo(12f, 11.2f); verticalLineTo(16.0f)
        },
        fills = {
            circle(12f, 8.2f, 1.05f)
        },
    )

    public val Feedback: ImageVector by mcaMixedIcon(
        name = "McaFeedback",
        strokes = {
            moveTo(6.6f, 4.8f)
            horizontalLineTo(17.4f)
            quadTo(19.6f, 4.8f, 19.6f, 7.0f)
            verticalLineTo(14.4f)
            quadTo(19.6f, 16.6f, 17.4f, 16.6f)
            horizontalLineTo(9.4f)
            lineTo(5.2f, 19.6f)
            verticalLineTo(16.6f)
            quadTo(4.4f, 16.2f, 4.4f, 14.4f)
            verticalLineTo(7.0f)
            quadTo(4.4f, 4.8f, 6.6f, 4.8f)
            close()
            moveTo(12f, 8.0f); verticalLineTo(11.4f)
        },
        fills = {
            circle(12f, 14.0f, 0.95f)
        },
    )

    public val History: ImageVector by mcaStrokeIcon("McaHistory") {
        moveTo(4.6f, 8.4f)
        verticalLineTo(5.0f)
        moveTo(4.6f, 8.4f)
        horizontalLineTo(8.0f)
        moveTo(5.0f, 8.2f)
        arcTo(7.8f, 7.8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 4.5f, 14.2f)
        moveTo(12f, 8.0f)
        verticalLineTo(12.2f)
        lineTo(15.0f, 14.0f)
    }

    public val Schedule: ImageVector by mcaStrokeIcon("McaSchedule") {
        circle(12f, 12f, 8.6f)
        moveTo(12f, 7.4f)
        verticalLineTo(12.2f)
        lineTo(15.2f, 14.0f)
    }

    public val InstallMobile: ImageVector by mcaStrokeIcon("McaInstallMobile") {
        moveTo(16.8f, 14.2f)
        verticalLineTo(18.0f)
        quadTo(16.8f, 19.8f, 15.0f, 19.8f)
        horizontalLineTo(8.4f)
        quadTo(6.6f, 19.8f, 6.6f, 18.0f)
        verticalLineTo(6.0f)
        quadTo(6.6f, 4.2f, 8.4f, 4.2f)
        horizontalLineTo(12.4f)
        moveTo(16.4f, 4.6f); verticalLineTo(11.0f)
        moveTo(13.8f, 8.6f); lineTo(16.4f, 11.2f); lineTo(19.0f, 8.6f)
        moveTo(10.6f, 17.0f); horizontalLineTo(12.8f)
    }

    public val Lock: ImageVector by mcaMixedIcon(
        name = "McaLock",
        strokes = {
            roundRect(5.6f, 10.6f, 18.4f, 19.4f, 2.4f)
            moveTo(8.4f, 10.6f)
            verticalLineTo(7.8f)
            arcTo(3.6f, 3.6f, 0f, isMoreThanHalf = false, isPositiveArc = true, 15.6f, 7.8f)
            verticalLineTo(10.6f)
        },
        fills = {
            circle(12f, 15.0f, 1.2f)
        },
    )

    public val NetworkWifi: ImageVector by mcaMixedIcon(
        name = "McaNetworkWifi",
        strokes = {
            moveTo(3.8f, 9.6f)
            arcTo(11.6f, 11.6f, 0f, isMoreThanHalf = false, isPositiveArc = true, 20.2f, 9.6f)
            moveTo(6.8f, 13.0f)
            arcTo(7.4f, 7.4f, 0f, isMoreThanHalf = false, isPositiveArc = true, 17.2f, 13.0f)
            moveTo(9.6f, 16.0f)
            arcTo(3.6f, 3.6f, 0f, isMoreThanHalf = false, isPositiveArc = true, 14.4f, 16.0f)
        },
        fills = {
            circle(12f, 18.8f, 1.25f)
        },
    )

    public val OpenInBrowser: ImageVector by mcaStrokeIcon("McaOpenInBrowser") {
        roundRect(4.2f, 5.0f, 19.8f, 18.6f, 2.4f)
        moveTo(4.4f, 9.2f); horizontalLineTo(19.6f)
        moveTo(12f, 19.2f); verticalLineTo(12.2f)
        moveTo(9.2f, 14.8f); lineTo(12f, 12.0f); lineTo(14.8f, 14.8f)
    }

    public val Person: ImageVector by mcaStrokeIcon("McaPerson") {
        circle(12f, 8.2f, 3.4f)
        moveTo(5.4f, 19.2f)
        arcTo(6.8f, 6.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 18.6f, 19.2f)
    }

    public val Settings: ImageVector by mcaStrokeIcon("McaSettings") {
        circle(12f, 12f, 3.0f)
        // Clean 6-lobe precision gear contour
        moveTo(10.5f, 4.2f); horizontalLineTo(13.5f); lineTo(14.2f, 6.4f)
        lineTo(16.0f, 7.2f); lineTo(18.0f, 6.2f); lineTo(19.8f, 8.0f)
        lineTo(18.8f, 10.0f); lineTo(19.2f, 12.0f); lineTo(18.8f, 14.0f)
        lineTo(19.8f, 16.0f); lineTo(18.0f, 17.8f); lineTo(16.0f, 16.8f)
        lineTo(14.2f, 17.6f); lineTo(13.5f, 19.8f); horizontalLineTo(10.5f)
        lineTo(9.8f, 17.6f); lineTo(8.0f, 16.8f); lineTo(6.0f, 17.8f)
        lineTo(4.2f, 16.0f); lineTo(5.2f, 14.0f); lineTo(4.8f, 12.0f)
        lineTo(5.2f, 10.0f); lineTo(4.2f, 8.0f); lineTo(6.0f, 6.2f)
        lineTo(8.0f, 7.2f); lineTo(9.8f, 6.4f); close()
    }

    public val Shield: ImageVector by mcaStrokeIcon("McaShield") {
        moveTo(12f, 3.8f)
        lineTo(18.8f, 6.4f)
        verticalLineTo(11.6f)
        curveTo(18.8f, 15.8f, 15.8f, 18.6f, 12f, 20.0f)
        curveTo(8.2f, 18.6f, 5.2f, 15.8f, 5.2f, 11.6f)
        verticalLineTo(6.4f)
        close()
    }

    public val Speed: ImageVector by mcaMixedIcon(
        name = "McaSpeed",
        strokes = {
            moveTo(5.0f, 16.4f)
            arcTo(7.8f, 7.8f, 0f, isMoreThanHalf = true, isPositiveArc = true, 19.0f, 16.4f)
            moveTo(12f, 14.4f); lineTo(15.8f, 10.2f)
        },
        fills = {
            circle(12f, 14.6f, 1.3f)
        },
    )

    public val Star: ImageVector by mcaFilledIcon("McaStar") {
        moveTo(12f, 4.0f)
        lineTo(14.3f, 8.9f)
        lineTo(19.7f, 9.6f)
        lineTo(15.7f, 13.4f)
        lineTo(16.7f, 18.8f)
        lineTo(12f, 16.2f)
        lineTo(7.3f, 18.8f)
        lineTo(8.3f, 13.4f)
        lineTo(4.3f, 9.6f)
        lineTo(9.7f, 8.9f)
        close()
    }

    public val Translate: ImageVector by mcaStrokeIcon("McaTranslate") {
        // Left script mark (文)
        moveTo(4.2f, 6.6f); horizontalLineTo(11.4f)
        moveTo(7.8f, 4.6f); verticalLineTo(6.6f)
        moveTo(9.8f, 6.6f); quadTo(8.8f, 11.2f, 4.8f, 14.2f)
        moveTo(6.0f, 9.4f); quadTo(7.8f, 11.8f, 10.8f, 13.6f)
        // Right Latin mark (A)
        moveTo(12.6f, 19.2f); lineTo(16.0f, 10.4f); lineTo(19.4f, 19.2f)
        moveTo(13.8f, 16.2f); horizontalLineTo(18.2f)
    }

    public val Visibility: ImageVector by mcaStrokeIcon("McaVisibility") {
        moveTo(3.6f, 12f)
        curveTo(5.6f, 7.8f, 8.6f, 6.2f, 12f, 6.2f)
        curveTo(15.4f, 6.2f, 18.4f, 7.8f, 20.4f, 12f)
        curveTo(18.4f, 16.2f, 15.4f, 17.8f, 12f, 17.8f)
        curveTo(8.6f, 17.8f, 5.6f, 16.2f, 3.6f, 12f)
        close()
        circle(12f, 12f, 2.7f)
    }

    // ---- Semantic additions (voice, appearance modes, speech) -------------------------------

    /** Hold-to-talk composer microphone in the unified 1.68dp stroke language. */
    public val Mic: ImageVector by mcaStrokeIcon("McaMic") {
        roundRect(9.2f, 4.2f, 14.8f, 12.6f, 2.8f)
        moveTo(6.6f, 11.0f)
        arcTo(5.4f, 5.4f, 0f, isMoreThanHalf = false, isPositiveArc = false, 17.4f, 11.0f)
        moveTo(12f, 16.4f); verticalLineTo(19.6f)
        moveTo(9.0f, 19.6f); horizontalLineTo(15.0f)
    }

    /** Sun glyph for fixed-light appearance selection. */
    public val LightMode: ImageVector by mcaStrokeIcon("McaLightMode") {
        circle(12f, 12f, 3.8f)
        moveTo(12f, 3.6f); verticalLineTo(5.4f)
        moveTo(12f, 18.6f); verticalLineTo(20.4f)
        moveTo(3.6f, 12f); horizontalLineTo(5.4f)
        moveTo(18.6f, 12f); horizontalLineTo(20.4f)
        moveTo(6.1f, 6.1f); lineTo(7.4f, 7.4f)
        moveTo(16.6f, 16.6f); lineTo(17.9f, 17.9f)
        moveTo(17.9f, 6.1f); lineTo(16.6f, 7.4f)
        moveTo(7.4f, 16.6f); lineTo(6.1f, 17.9f)
    }

    /** Crescent moon glyph for fixed-dark appearance selection. */
    public val DarkMode: ImageVector by mcaStrokeIcon("McaDarkMode") {
        moveTo(18.8f, 14.4f)
        arcTo(7.2f, 7.2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 9.6f, 5.2f)
        arcTo(5.6f, 5.6f, 0f, isMoreThanHalf = false, isPositiveArc = false, 18.8f, 14.4f)
        close()
    }

    /** Half-filled circle glyph for follow-system appearance selection. */
    public val Contrast: ImageVector by mcaMixedIcon(
        name = "McaContrast",
        strokes = {
            circle(12f, 12f, 8.2f)
        },
        fills = {
            moveTo(12f, 3.8f)
            arcTo(8.2f, 8.2f, 0f, isMoreThanHalf = false, isPositiveArc = true, 12f, 20.2f)
            close()
        },
    )

    /** Speaker glyph for Read Aloud actions, distinct from [PlayArrow] (Continue). */
    public val VolumeUp: ImageVector by mcaStrokeIcon("McaVolumeUp", autoMirror = true) {
        moveTo(4.6f, 9.6f)
        horizontalLineTo(7.8f)
        lineTo(12.2f, 6.0f)
        verticalLineTo(18.0f)
        lineTo(7.8f, 14.4f)
        horizontalLineTo(4.6f)
        quadTo(3.8f, 14.4f, 3.8f, 13.6f)
        verticalLineTo(10.4f)
        quadTo(3.8f, 9.6f, 4.6f, 9.6f)
        close()
        moveTo(15.6f, 9.2f)
        arcTo(3.8f, 3.8f, 0f, isMoreThanHalf = false, isPositiveArc = true, 15.6f, 14.8f)
        moveTo(18.0f, 6.8f)
        arcTo(7.0f, 7.0f, 0f, isMoreThanHalf = false, isPositiveArc = true, 18.0f, 17.2f)
    }
}
