package com.muyuchat.core.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Gemini-caliber soft-glass top bar with vertical gradient fade (no hard bottom divider)
 * and circular 0.75dp specular capsule buttons.
 */
@Composable
public fun McaGlassTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onNavigateBack: (() -> Unit)? = null,
    backContentDescription: String = McaActionLabels.BACK,
    navigationIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val bg = MaterialTheme.colorScheme.background
    val fadeBrush = remember(bg) {
        Brush.verticalGradient(
            0f to bg.copy(alpha = 0.96f),
            0.70f to bg.copy(alpha = 0.74f),
            1f to bg.copy(alpha = 0f),
        )
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(fadeBrush)
            .statusBarsPadding()
            .padding(horizontal = McaSpacing.PageHorizontal, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when {
            navigationIcon != null -> navigationIcon()
            onNavigateBack != null -> McaGlassCircleButton(
                icon = McaIcons.Back,
                contentDescription = backContentDescription,
                onClick = onNavigateBack,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = actions,
        )
    }
}

/**
 * Circular soft-glass action plate (`40.dp` visual circle inside a `48.dp` accessible touch target)
 * with `0.75.dp` specular border, `mcaPressScale`, and tactile tick feedback.
 */
@Composable
public fun McaGlassCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val dark = LocalMcaDarkTheme.current
    val haptics = rememberMcaHaptics()
    val interaction = remember { MutableInteractionSource() }
    val fill = when {
        dark -> MaterialTheme.colorScheme.surface.copy(alpha = if (softGlass) 0.78f else 0.94f)
        softGlass -> Color.White.copy(alpha = 0.80f)
        else -> MaterialTheme.colorScheme.surface
    }
    val borderColor = when {
        dark -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.36f)
        softGlass -> Color.White.copy(alpha = 0.90f)
        else -> McaHairline.default(enabled)
    }
    Box(
        modifier = modifier
            .size(48.dp)
            .semantics { this.contentDescription = contentDescription }
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    haptics.tick()
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .size(McaPlateSize.Large)
                .mcaPressScale(interaction, enabled = enabled)
                .mcaSoftGlass(CircleShape, McaSoftGlassTier.Pill, sampleBackdrop = false, enabled = enabled),
            shape = CircleShape,
            color = fill,
            border = BorderStroke(0.75.dp, borderColor),
            shadowElevation = if (softGlass) 0.dp else 1.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(McaIconSize.M),
                    tint = if (enabled) tint else tint.copy(alpha = 0.38f),
                )
            }
        }
    }
}

/**
 * Unified 20dp grouped soft-glass container replacing heavy-bordered cards across secondary screens.
 * Uses `0.75.dp` specular border in Soft-Light Glass and clean tonal hairline in classic themes.
 */
@Composable
public fun McaGroupedSection(
    modifier: Modifier = Modifier,
    title: String? = null,
    shape: Shape = McaShape.Card,
    contentPadding: Dp = 0.dp,
    containerColor: Color? = null,
    border: BorderStroke? = null,
    shadowElevation: Dp? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val dark = LocalMcaDarkTheme.current
    val resolvedColor = containerColor ?: when {
        dark -> MaterialTheme.colorScheme.surface.copy(alpha = if (softGlass) 0.78f else 0.96f)
        softGlass -> Color.White.copy(alpha = 0.80f)
        else -> MaterialTheme.colorScheme.surface
    }
    val borderColor = when {
        dark -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (softGlass) 0.32f else 0.45f)
        softGlass -> Color.White.copy(alpha = 0.90f)
        else -> McaHairline.subtle()
    }
    Column(modifier = modifier.fillMaxWidth()) {
        if (!title.isNullOrBlank()) {
            Text(
                text = title,
                modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.2.sp,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .mcaSoftGlass(shape, McaSoftGlassTier.Regular, sampleBackdrop = false),
            shape = shape,
            color = resolvedColor,
            border = border ?: BorderStroke(0.75.dp, borderColor),
            shadowElevation = shadowElevation ?: if (softGlass) 0.dp else 1.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
                content = content,
            )
        }
    }
}

/** Inset hairline divider between rows inside [McaGroupedSection]. */
@Composable
public fun McaGroupedDivider(
    modifier: Modifier = Modifier,
    horizontalInset: Dp = McaSpacing.CardPadding,
) {
    HorizontalDivider(
        modifier = modifier.padding(horizontal = horizontalInset),
        thickness = McaHairline.Width,
        color = McaHairline.subtle(),
    )
}

/** Unified Gemini-caliber empty state with soft emblem, crisp title, and optional pill action. */
@Composable
public fun McaEmptyState(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val accent = MaterialTheme.colorScheme.primary
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(McaShape.Field)
                    .background(accent.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(McaIconSize.L),
                    tint = accent,
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(modifier = Modifier.height(4.dp))
            McaButton(
                onClick = onAction,
                style = McaButtonStyle.Primary,
            ) {
                Text(actionLabel)
            }
        }
    }
}

/** Shared edge treatment for soft-glass cards. The workspace uses a slightly stronger dark edge. */
@Composable
public fun mcaGlassCardBorder(darkAlpha: Float = 0.34f): BorderStroke =
    BorderStroke(
        0.75.dp,
        if (LocalMcaDarkTheme.current) MaterialTheme.colorScheme.outlineVariant.copy(alpha = darkAlpha)
        else Color.White.copy(alpha = 0.88f),
    )
