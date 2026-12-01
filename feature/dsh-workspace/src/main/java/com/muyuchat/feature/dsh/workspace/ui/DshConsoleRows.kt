package com.muyuchat.feature.dsh.workspace.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.mcaSoftGlass

/**
 * Shared row furniture for the DSH console.
 *
 * These composables are the only place console geometry is applied: every size comes from
 * [DshConsoleMetrics] and every colour from `MaterialTheme.colorScheme`, so the console keeps the
 * app's single theme and cannot drift into a second palette. The information architecture they
 * serve is the one a settings hub uses: groups named after what the user came to do, one identity
 * hue per group, and every row that opens something stating where it stands.
 *
 * Rows are built as: leading icon slot, then title with an optional subtitle, then an optional
 * right-aligned value, then optional trailing content. The slot is always reserved, so text starts
 * at [DshConsoleMetrics.textStart] whether or not a row has an icon.
 *
 * Taps use a soft press highlight instead of a ripple: the interaction source is observed and the
 * row paints a low-alpha accent wash while pressed. The whole row is the target, and a row without
 * an `onClick` is neither clickable nor decorated with a chevron.
 */

/**
 * Identity of a console group, one per answer to "what did the user come here to do".
 *
 * The enum names the information architecture; the theme decides how much of it can be expressed.
 * `McaTheme` mirrors tertiary onto secondary by design (MCA has one blue accent), so
 * [ABILITIES] and [APPEARANCE] resolve to the same container pair today. That is intentional and
 * visible, not a bug: when the theme gains a third hue, only the mapping in [DshConsoleIconDisc]
 * changes, and no call site does.
 */
enum class DshConsoleGroupHue {
    AI,
    ABILITIES,
    APPEARANCE,
    GENERAL,
    HOSTS,
    HELP
}

/**
 * Group hue inherited by the rows of one [DshConsoleGroup].
 *
 * It exists so the "one hue per group" rule is structural rather than a convention each call site
 * has to remember: a group provides its hue once and every tile inside it picks it up, unless a
 * tile overrides it explicitly (for one destructive or otherwise distinct row). The default is
 * [DshConsoleGroupHue.GENERAL], so a tile used outside any group still resolves to a neutral hue.
 */
private val LocalDshConsoleGroupHue =
    staticCompositionLocalOf { DshConsoleGroupHue.GENERAL }

/**
 * Semantic tone of a row's status value.
 *
 * Deliberately not the console projection's own tone enum: this is presentation vocabulary owned
 * by the row layer, mapped onto standard colour-scheme roles so it can never invent a colour.
 */
enum class DshConsoleValueTone {
    NEUTRAL,
    GOOD,
    WARN,
    BAD,
    INFO
}

/** Content alpha for text that is not actionable or not enabled. */
/**
 * Share of the row a value may take before the title starts losing characters.
 * 0.5 keeps a two-word title intact while still leaving a long status readable.
 */
private const val VALUE_WIDTH_WEIGHT = 0.6f

private const val DISABLED_CONTENT_ALPHA = 0.38f

/** Content alpha for an icon container that is not enabled. */
private const val DISABLED_CONTAINER_ALPHA = 0.12f

/** Low-alpha accent wash painted while a row is pressed; a soft highlight, not a ripple. */
private const val PRESSED_HIGHLIGHT_ALPHA = 0.08f

/** Container and content pair for a leading icon disc. */
private data class IconDiscColors(val container: Color, val content: Color)

/** Colour pair of a group hue, or the error pair when [danger] is set. */
@Composable
private fun iconDiscColors(hue: DshConsoleGroupHue, danger: Boolean): IconDiscColors {
    val scheme = MaterialTheme.colorScheme
    if (danger) return IconDiscColors(scheme.errorContainer, scheme.onErrorContainer)
    return when (hue) {
        DshConsoleGroupHue.AI ->
            IconDiscColors(scheme.primaryContainer, scheme.onPrimaryContainer)

        DshConsoleGroupHue.ABILITIES ->
            IconDiscColors(scheme.secondaryContainer, scheme.onSecondaryContainer)

        DshConsoleGroupHue.APPEARANCE ->
            IconDiscColors(scheme.tertiaryContainer, scheme.onTertiaryContainer)

        DshConsoleGroupHue.GENERAL ->
            IconDiscColors(scheme.surfaceContainerHigh, scheme.onSurface)

        DshConsoleGroupHue.HOSTS ->
            IconDiscColors(scheme.surfaceVariant, scheme.onSurfaceVariant)

        DshConsoleGroupHue.HELP ->
            IconDiscColors(scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
    }
}

/** Colour of a status value or chip, derived from standard scheme roles only. */
@Composable
private fun valueToneColor(tone: DshConsoleValueTone): Color {
    val scheme = MaterialTheme.colorScheme
    return when (tone) {
        DshConsoleValueTone.NEUTRAL -> scheme.onSurfaceVariant
        DshConsoleValueTone.GOOD -> scheme.primary
        // WARN used to resolve to tertiary, and this palette mirrors tertiary to secondary - both the same blue as
        // primary - so "未授权" rendered in exactly the colour of "可用". Attention now uses the one role the scheme
        // reserves for it, so a warning is never mistaken for a healthy value.
        DshConsoleValueTone.WARN -> scheme.error
        DshConsoleValueTone.BAD -> scheme.error
        DshConsoleValueTone.INFO -> scheme.secondary
    }
}

/**
 * One settings-style group: an optional header, then one bordered card holding the rows.
 *
 * Spacing is owned here so a page cannot accumulate stray gaps: [DshConsoleMetrics.groupHorizontal]
 * is the side margin, [DshConsoleMetrics.groupSpacing] is added below the group, and the header to
 * first row distance is [DshConsoleMetrics.groupHeaderSpacing]. A page therefore stacks groups
 * directly, with no extra `Arrangement.spacedBy`, and applies [DshConsoleMetrics.sectionHeaderTop]
 * once above the first group. The header aligns with the card edge, not with the row text, which
 * is why it carries no start inset of its own.
 *
 * The card shape is `MaterialTheme.shapes.medium`; no radius literal appears here.
 *
 * @param title optional group header, drawn in `labelLarge` and the quiet on-surface-variant role.
 * @param hue identity hue provided to every tile in [content] that does not override it, so one
 *   group cannot accidentally render two different disc colours.
 * @param content rows; use [DshConsoleTile] and [DshConsoleRowSeparator] between them.
 */
@Composable
fun DshConsoleGroup(
    title: String?,
    modifier: Modifier = Modifier,
    hue: DshConsoleGroupHue = DshConsoleGroupHue.GENERAL,
    content: @Composable ColumnScope.() -> Unit
) {
    CompositionLocalProvider(LocalDshConsoleGroupHue provides hue) {
        DshConsoleGroupBody(title = title, modifier = modifier, content = content)
    }
}

/** Body of [DshConsoleGroup]; split out so the caller-facing lambda stays a plain content slot. */
@Composable
private fun DshConsoleGroupBody(
    title: String?,
    modifier: Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = DshConsoleMetrics.groupHorizontal)
            .padding(bottom = DshConsoleMetrics.groupSpacing)
    ) {
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                // onSurface rather than onSurfaceVariant: the group header is the only thing that separates one
                // section from the next, and the quiet role let it dissolve into the background behind the cards.
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = DshConsoleMetrics.groupHeaderSpacing)
            )
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .mcaSoftGlass(MaterialTheme.shapes.medium),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                DshConsoleMetrics.groupBorderWidth,
                MaterialTheme.colorScheme.outlineVariant
            )
        ) {
            Column(
                modifier = Modifier.padding(vertical = DshConsoleMetrics.groupVertical),
                content = content
            )
        }
    }
}

/**
 * One console block: a heading (and optional description) above a card, on the console's own inset and rhythm.
 *
 * The heading and the card both carry [DshConsoleMetrics.groupHorizontal], so a block cannot drift out of alignment with its
 * own card the way the hand-written frames did (each of them either missed the inset or applied it to the whole column and let
 * the card, which insets itself, end up one step further in).
 *
 * @param title block heading; use [DshConsoleGroup]'s own title for a group inside the block.
 * @param description optional sentence under the heading.
 * @param content the block's rows, controls and notes, laid out inside the card.
 */
@Composable
internal fun DshConsoleBlock(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupHeaderSpacing)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal)
        )
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal)
            )
        }
        DshConsoleGroup(title = null) {
            Column(
                modifier = Modifier.padding(
                    horizontal = DshConsoleMetrics.inset,
                    vertical = DshConsoleMetrics.rowVertical
                ),
                verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupHeaderSpacing),
                content = content
            )
        }
    }
}

/**
 * One console row: leading icon, title, optional subtitle, optional value, optional trailing slot.
 *
 * Height derives from content, never from a fixed box: a row without a subtitle is at least
 * [DshConsoleMetrics.rowHeight] tall, a row with one at least
 * [DshConsoleMetrics.rowHeightTwoLine], and both use `heightIn` so a large font scale grows the
 * row instead of clipping or ellipsising it. The text column starts at the row's own inset when [icon] is null and
 * at [DshConsoleMetrics.textStart] when it is not, so an informational row is never pushed in by a slot it does not use.
 *
 * Interaction: only a non-null [onClick] makes the row clickable, and only a clickable row falls
 * back to a trailing chevron when [trailing] is null. A non-clickable row is therefore plain
 * content with no affordance it does not have.
 *
 * Colour: [danger] paints the title, subtitle, value and icon disc in the error roles; [enabled]
 * false dims the whole row. A read-only row keeps full emphasis: informational content is not
 * unavailable content. A caller that genuinely wants the old dimming passes `dimWhenNotClickable = true`.
 *
 * @param hue group identity of the leading disc; null inherits [DshConsoleGroup]'s hue.
 * @param value right-aligned status string, e.g. the current state of the page the row opens.
 * @param valueTone optional tone for [value]; null falls back to the quiet or error role.
 * @param trailing caller-supplied slot (switch, chip, text, custom control).
 * @param dimWhenNotClickable informational rows can keep full-emphasis text by passing false.
 */
@Composable
fun DshConsoleTile(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    hue: DshConsoleGroupHue? = null,
    subtitle: String? = null,
    value: String? = null,
    valueTone: DshConsoleValueTone? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    danger: Boolean = false,
    enabled: Boolean = true,
    dimWhenNotClickable: Boolean = false
) {
    val scheme = MaterialTheme.colorScheme
    val effectiveHue = hue ?: LocalDshConsoleGroupHue.current
    val interactive = onClick != null
    // A read-only console row is informational, not unavailable: dimming it to the disabled alpha turned
    // every status value into grey-on-white and made the whole page read as switched off. Only a genuinely
    // disabled row dims now; a caller that wants the old behaviour passes dimWhenNotClickable = true.
    val dimmed = !enabled || (dimWhenNotClickable && !interactive)

    val pressedSource = remember { MutableInteractionSource() }
    val pressed by pressedSource.collectIsPressedAsState()
    val highlight = if (pressed && enabled && interactive) {
        scheme.primary.copy(alpha = PRESSED_HIGHLIGHT_ALPHA)
    } else {
        Color.Transparent
    }

    val titleBase = if (danger) scheme.error else scheme.onSurface
    val subtitleBase = if (danger) scheme.error else scheme.onSurfaceVariant
    // Both branches resolve at the top level of this composable: a composable call nested in a
    // lambda would not be reliably inlined by the compiler.
    val valueBase = if (valueTone == null) subtitleBase else valueToneColor(valueTone)

    val titleColor = if (dimmed) titleBase.copy(alpha = DISABLED_CONTENT_ALPHA) else titleBase
    val subtitleColor = if (dimmed) subtitleBase.copy(alpha = DISABLED_CONTENT_ALPHA) else subtitleBase
    val valueColor = if (dimmed) valueBase.copy(alpha = DISABLED_CONTENT_ALPHA) else valueBase
    val chevronColor = if (enabled) {
        scheme.onSurfaceVariant
    } else {
        scheme.onSurfaceVariant.copy(alpha = DISABLED_CONTENT_ALPHA)
    }

    val clickModifier = onClick?.let { action ->
        Modifier.clickable(
            interactionSource = pressedSource,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onClick = action
        )
    } ?: Modifier

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(clickModifier)
            .background(highlight)
            .heightIn(
                min = if (subtitle != null) {
                    DshConsoleMetrics.rowHeightTwoLine
                } else {
                    DshConsoleMetrics.rowHeight
                }
            )
            .padding(
                horizontal = DshConsoleMetrics.inset,
                vertical = DshConsoleMetrics.rowVertical
            ),
        verticalAlignment = Alignment.CenterVertically,
        // A row without a leading icon no longer reserves its slot. Reserving 32dp plus a 12dp gap pushed
        // every label 44dp away from the card edge, which read as an accidental indent across the page.
        horizontalArrangement = Arrangement.spacedBy(
            if (icon != null) DshConsoleMetrics.iconGap else DshConsoleMetrics.noGap
        )
    ) {
        if (icon != null) {
            DshConsoleIconDisc(
                icon = icon,
                hue = effectiveHue,
                danger = danger,
                enabled = enabled
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = titleColor
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor
                )
            }
        }
        if (value != null) {
            // The value must never win the whole row: an unbounded value text takes its intrinsic
            // width first and squeezes the title column down to one character, which is exactly
            // what happened on a device with a long capability detail (title rendered vertically
            // as "A n d r o"). Bounding it to a share of the row keeps the title readable, and
            // maxLines 1 keeps a long value from wrapping into a tall block.
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = valueColor,
                textAlign = TextAlign.End,
                // Two lines, not one. A loopback URL or a binding sentence does not fit on a single line at 60% of the row,
                // and maxLines = 1 turned every such value into "http://127.0.0.1:..." - the console exists to show that
                // value, so wrapping is the better failure. The weight still bounds it, which is what keeps the title from
                // being squeezed to one character per line.
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(VALUE_WIDTH_WEIGHT, fill = false)
            )
        }
        if (trailing != null) {
            trailing()
        } else if (interactive) {
            Icon(
                imageVector = McaIcons.ChevronRight,
                contentDescription = null,
                tint = chevronColor,
                modifier = Modifier.size(DshConsoleMetrics.lineGlyph)
            )
        }
    }
}

/**
 * Circular tinted disc that carries a row's identity icon.
 *
 * The container and content colours are derived from [DshConsoleGroupHue] over standard
 * `colorScheme` roles, so a group has one stable hue, sibling rows cannot drift apart, and
 * [danger] overrides everything with the error pair. No colour is written as a literal and no
 * caller can pass one in.
 *
 * @param hue group identity; defaults to the neutral treatment.
 * @param enabled false dims the disc without changing the hue.
 */
@Composable
fun DshConsoleIconDisc(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    hue: DshConsoleGroupHue = DshConsoleGroupHue.GENERAL,
    danger: Boolean = false,
    enabled: Boolean = true
) {
    val colors = iconDiscColors(hue = hue, danger = danger)
    val container = if (enabled) {
        colors.container
    } else {
        colors.container.copy(alpha = DISABLED_CONTAINER_ALPHA)
    }
    val content = if (enabled) {
        colors.content
    } else {
        colors.content.copy(alpha = DISABLED_CONTENT_ALPHA)
    }
    Box(
        modifier = modifier
            .size(DshConsoleMetrics.iconSlot)
            .clip(CircleShape)
            .background(container),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(DshConsoleMetrics.iconGlyph)
        )
    }
}

/**
 * Standalone line glyph, centred in the [DshConsoleMetrics.iconSlot] slot.
 *
 * For secondary pages that want an icon without the disc treatment. It uses
 * [DshConsoleMetrics.lineGlyph] and the quiet on-surface-variant role, or the error role for a
 * destructive row.
 */
@Composable
fun DshConsoleLineIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    danger: Boolean = false,
    enabled: Boolean = true
) {
    val scheme = MaterialTheme.colorScheme
    val base = if (danger) scheme.error else scheme.onSurfaceVariant
    val tint = if (enabled) base else base.copy(alpha = DISABLED_CONTENT_ALPHA)
    Box(
        modifier = modifier.size(DshConsoleMetrics.iconSlot),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(DshConsoleMetrics.lineGlyph)
        )
    }
}

/**
 * Small status chip for a row's trailing slot, e.g. "connected", "3 pending", "unavailable".
 *
 * It keeps [DshConsoleTile] free of tone logic for the common case: the tile renders the chip as
 * opaque trailing content and the chip owns its tone. The fill is the neutral surface-variant role
 * and only the text carries the tone, so the chip stays legible without adding a colour family.
 */
@Composable
fun DshConsoleValueChip(
    text: String,
    modifier: Modifier = Modifier,
    tone: DshConsoleValueTone = DshConsoleValueTone.NEUTRAL
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = valueToneColor(tone),
            modifier = Modifier.padding(
                horizontal = DshConsoleMetrics.chipHorizontal,
                vertical = DshConsoleMetrics.chipVertical
            )
        )
    }
}

/**
 * Divider between two rows of the same group.
 *
 * It starts at [DshConsoleMetrics.rowSeparatorInset] so it lines up under the text column instead
 * of under the icon, and it stops at the card edge. Place it only between rows, never after the
 * last one.
 */
@Composable
fun DshConsoleRowSeparator(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier.padding(start = DshConsoleMetrics.rowSeparatorInset),
        thickness = DshConsoleMetrics.separatorWidth,
        color = MaterialTheme.colorScheme.outlineVariant
    )
}
