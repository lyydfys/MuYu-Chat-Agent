package com.muyuchat.feature.dsh.workspace.ui

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Geometry contract for the DSH console rows.
 *
 * This is the smallest set of values a settings-style information architecture needs in order to
 * stay internally consistent, and it is compatible with the 16dp gutter the existing console
 * already draws with: [pageGutter] and [groupHorizontal] are the same 16dp, so a page that stacks
 * [DshConsoleGroup] must not add a second horizontal inset around it.
 *
 * The file is geometry only. Colour, typography, shape and icon identity stay outside it: the row
 * composables read every colour from `MaterialTheme.colorScheme` and every shape from
 * `MaterialTheme.shapes`, so this contract cannot introduce a parallel palette or a second theme,
 * and it must not start carrying colour tokens later.
 *
 * Changes are asserted, not documented. Editing any value below requires updating the geometry
 * assertions in `DshConsoleRowsTest` in the same commit. That test does not exist yet; when the
 * rows are wired into the console it has to be added, and at minimum it must assert
 * [textStart] == [inset] + [iconSlot] + [iconGap], [rowSeparatorInset] == [inset] (rows in the console carry no
 * leading icon, so a separator aligned to [textStart] stepped 44dp in for no reason), the 52/64
 * row heights and the group rhythm ([groupHeaderSpacing], [groupSpacing]). Until that test exists
 * this contract is stated but unenforced.
 *
 * Callers must not hardcode console geometry anywhere else. A value that is missing here is added
 * here first, so the whole surface keeps moving together.
 */
object DshConsoleMetrics {
    /** Card edge to leading icon slot, and the trailing inset of the same row. */
    val inset: Dp = 16.dp

    /** Width of the leading slot. A row without an icon keeps this slot, so text never shifts. */
    val iconSlot: Dp = 32.dp

    /** Glyph inside a filled disc. */
    val iconGlyph: Dp = 18.dp

    /** Standalone line glyph: secondary-page icons and the row chevron. */
    val lineGlyph: Dp = 20.dp

    /** Slot-to-text gap, and the gap between text, value and trailing content. */
    val iconGap: Dp = 12.dp

    /**
     * No gap at all. A row without a leading icon uses this instead of [iconGap], so the label starts at
     * the card's content edge rather than 12dp further in.
     */
    val noGap: Dp = 0.dp

    /** Diameter of the status dot in the console's summary strip. */
    val summaryDot: Dp = 10.dp

    /** Gap between that dot and the phase label beside it. */
    val summaryDotGap: Dp = 12.dp

    /** Diameter of the disc behind the failure state's icon. */
    val failureDisc: Dp = 48.dp

    /** Size of the glyph inside that disc. */
    val failureGlyph: Dp = 24.dp

    /** Guaranteed start of every text column: [inset] + [iconSlot] + [iconGap]. */
    val textStart: Dp = inset + iconSlot + iconGap

    /** Minimum height of a row without a subtitle. The row grows past it at large font scale. */
    val rowHeight: Dp = 52.dp

    /** Minimum height of a row with a subtitle. Also a floor, not a cap. */
    val rowHeightTwoLine: Dp = 64.dp

    /** Vertical padding inside a row; it is subtracted from the minimum, never added on top. */
    val rowVertical: Dp = 8.dp

    /** Page gutter for content that must line up with the group edge (screen title, hints). */
    val pageGutter: Dp = 16.dp

    /** Left and right margin of a group, and therefore of the whole group card. */
    val groupHorizontal: Dp = 16.dp

    /** Space below each group; a page stacking groups adds no further gap. */
    val groupSpacing: Dp = 24.dp

    /** Padding above the first row and below the last row inside a group card. */
    val groupVertical: Dp = 8.dp

    /** Hairline border of the group card, matching the existing card edge language. */
    val groupBorderWidth: Dp = 0.5.dp

    /** Space above the first group header on a page; owned by the page, not by the group. */
    val sectionHeaderTop: Dp = 24.dp

    /** Header to first row inside a group. */
    val groupHeaderSpacing: Dp = 8.dp

    /** Start of a row divider, aligned under the text column rather than under the icon. */
    val rowSeparatorInset: Dp = inset

    /** Thickness of that divider. */
    val separatorWidth: Dp = 1.dp

    /** Horizontal padding of a status chip. */
    val chipHorizontal: Dp = 8.dp

    /** Vertical padding of a status chip. */
    val chipVertical: Dp = 2.dp
}
