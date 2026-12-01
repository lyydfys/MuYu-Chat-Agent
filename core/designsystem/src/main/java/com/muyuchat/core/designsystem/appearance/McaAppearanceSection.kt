package com.muyuchat.core.designsystem.appearance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconPlate
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaPlateSize
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.rememberMcaHaptics

/** Vertical gap between the rows of one section. */
private val SectionRowGap = 10.dp

/** Horizontal inset inside a row, matching the settings cards it sits beside. */
private val SectionRowHorizontalPadding = 14.dp

/** Gap between the leading plate and the label. */
private val SectionRowGlyphGap = 12.dp

/**
 * The appearance section of the settings surface: one title, one explanation and a four-way choice
 * between following the system colour mode, pinning light or dark, and optional Soft-Light Glass.
 *
 * Stateless on purpose. The caller owns the selection and the write; this composable only renders it, so
 * a future golden screenshot can drive every state without an Activity or a preference store.
 *
 * The selected row carries two signals, not one: the container fill and a trailing check glyph. A
 * colour-only selection cue fails for colour-blind users and washes out at low contrast in dark mode,
 * and this is the one control whose accidental state is "the user cannot read the app".
 */
@Composable
public fun McaAppearanceSection(
    selected: McaAppearanceThemeChoice,
    onSelect: (McaAppearanceThemeChoice) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Optional per-row modifier, keyed by the choice the row renders. The default returns
     * [Modifier], which draws every row exactly as before; the settings surface uses it to attach a
     * row-level reveal marker so a search hit can scroll to and highlight one colour mode.
     *
     * `@Composable` because the caller's marker is itself composable (it reads the reveal state and
     * animates the highlight). The section itself stays stateless and unaware of search: it only
     * supplies the seam.
     */
    rowModifier: @Composable (McaAppearanceThemeChoice) -> Modifier = { Modifier }
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(SectionRowGap)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "外观",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "跟随系统与柔光玻璃会随手机深浅色自动切换；固定浅色或深色后不再跟随，也可随时切回原有外观。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(SectionRowGap)
        ) {
            McaAppearanceThemeChoice.entries.forEach { choice ->
                McaAppearanceThemeRow(
                    choice = choice,
                    selected = choice == selected,
                    onClick = { onSelect(choice) },
                    modifier = rowModifier(choice)
                )
            }
        }
    }
}

@Composable
private fun McaAppearanceThemeRow(
    choice: McaAppearanceThemeChoice,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    val softGlass = LocalMcaSoftGlassTheme.current
    val container = if (selected) scheme.secondaryContainer else scheme.surface
    val content = if (selected) scheme.onSecondaryContainer else scheme.onSurface
    val border = if (selected) {
        BorderStroke(1.dp, scheme.primary)
    } else {
        BorderStroke(
            McaHairline.Width,
            if (softGlass) McaHairline.subtle().copy(alpha = 0.16f) else McaHairline.subtle()
        )
    }
    val glassTier = if (selected) McaSoftGlassTier.SelectedRow else McaSoftGlassTier.Regular
    val interactionSource = remember { MutableInteractionSource() }
    val haptics = rememberMcaHaptics()

    Row(
        // The caller's row modifier comes first so a reveal marker wraps the whole row (including its
        // padding) instead of the label alone. With the default `{ Modifier }` the chain is unchanged.
        modifier = modifier
            .fillMaxWidth()
            .mcaPressScale(interactionSource)
            .mcaSoftGlass(shape = McaShape.CardAction, tier = glassTier)
            .clip(McaShape.CardAction)
            .background(container, McaShape.CardAction)
            .border(border, McaShape.CardAction)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                role = Role.RadioButton,
                onClick = {
                    haptics.tick()
                    onClick()
                }
            )
            .padding(horizontal = SectionRowHorizontalPadding)
            // 48dp is the accessibility floor for a touch target; the plate inside stays smaller than
            // the row so the hit area is generous without the visual weight growing with it.
            .heightIn(min = 48.dp)
            .padding(vertical = 8.dp)
            // The whole row is one radio option: the label alone must not be announced as a separate
            // node, or TalkBack reads the mode twice.
            .semantics(mergeDescendants = true) { },
        verticalAlignment = Alignment.CenterVertically
    ) {
        McaIconPlate(
            size = McaPlateSize.Medium,
            accent = content,
            animateColors = false
        ) {
            Icon(
                imageVector = choice.glyph(),
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(McaIconSize.S)
            )
        }
        Spacer(Modifier.width(SectionRowGlyphGap))
        Text(
            text = choice.label,
            style = MaterialTheme.typography.bodyLarge,
            color = content,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                imageVector = McaIcons.Check,
                // The row already announces its selected state; a described glyph would repeat it.
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(McaIconSize.M)
            )
        } else {
            Spacer(Modifier.size(McaIconSize.M))
        }
    }
}

private fun McaAppearanceThemeChoice.glyph() = when (this) {
    McaAppearanceThemeChoice.SYSTEM -> McaIcons.Contrast
    McaAppearanceThemeChoice.LIGHT -> McaIcons.LightMode
    McaAppearanceThemeChoice.DARK -> McaIcons.DarkMode
    McaAppearanceThemeChoice.SOFT_GLASS -> McaIcons.AutoAwesome
}
