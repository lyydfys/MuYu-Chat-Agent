package com.muyuchat.core.designsystem.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.muyuchat.core.designsystem.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonSize
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIconPlate
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaPlateSize
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassPageScope
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaCrispHairline
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaSoftGlassPageCanvas
import com.muyuchat.core.designsystem.rememberMcaHaptics

/** Horizontal page inset. One value, so every onboarding page aligns to the same text column. */
private val PageInset = 24.dp

/** Gap between the progress row, the copy block and the content slot. */
private val SectionGap = 20.dp

/** Height of the content area's minimum, so a short page does not jump when the action bar settles. */
private val MinContentHeight = 120.dp

/**
 * The one frame every first-run page sits in: progress row, title, subtitle, a content slot and the
 * action bar.
 *
 * Stateless. The caller owns the step, the answers and every callback, which is what lets a golden
 * screenshot drive each page without an Activity, a preference store or a running engine.
 *
 * The body scrolls and the action bar does not: at the largest accessibility font scale the copy can
 * exceed a small phone's viewport, and a primary action that scrolls off the bottom would strand the
 * user on the very first screen of a fresh install.
 */
@Composable
public fun McaOnboardingScaffold(
    step: McaOnboardingStep,
    primaryLabel: String,
    onPrimary: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    primaryEnabled: Boolean = true,
    content: @Composable () -> Unit = {}
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    McaSoftGlassPageScope(resetBackdrop = true, canvasOwned = true) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .then(
                    if (softGlass) {
                        Modifier.mcaSoftGlassPageCanvas()
                    } else {
                        Modifier.background(MaterialTheme.colorScheme.background)
                    }
                )
                .padding(horizontal = PageInset)
        ) {
            Spacer(Modifier.height(PageInset))
            McaOnboardingProgressRow(step)
            Spacer(Modifier.height(SectionGap))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(SectionGap)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(step.title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = stringResource(step.subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Box(modifier = Modifier.heightIn(min = MinContentHeight)) {
                    content()
                }
            }
            Spacer(Modifier.height(SectionGap))
            McaButton(
                onClick = onPrimary,
                enabled = primaryEnabled,
                size = McaButtonSize.Regular,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(primaryLabel)
            }
            if (secondaryLabel != null && onSecondary != null) {
                Spacer(Modifier.height(8.dp))
                McaButton(
                    onClick = onSecondary,
                    style = McaButtonStyle.Text,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(secondaryLabel)
                }
            }
            Spacer(Modifier.height(PageInset))
        }
    }
}

/**
 * One dot per step, the current one filled and wider.
 *
 * The row carries a content description naming the step out of the total, because a row of unlabelled
 * dots tells a screen-reader user nothing about how much of the flow is left.
 */
@Composable
private fun McaOnboardingProgressRow(step: McaOnboardingStep) {
    val total = McaOnboardingStep.entries.size
    val index = step.ordinal
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semanticsStepProgress(step, index, total),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(total) { position ->
            val active = position <= index
            val current = position == index
            Box(
                modifier = Modifier
                    .height(4.dp)
                    .width(if (current) 24.dp else 12.dp)
                    .clip(CircleShape)
                    .background(
                        if (active) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f)
                        }
                    )
            )
        }
    }
}

/**
 * Announces "step N of M" for the progress row.
 *
 * Kept as an extension so the row itself stays a plain layout and the accessibility contract is testable
 * by name in a future screenshot/inspection pass.
 */
@Composable
private fun Modifier.semanticsStepProgress(
    step: McaOnboardingStep,
    index: Int,
    total: Int
): Modifier {
    // Resolved above the `semantics` lambda: `stringResource` is composable-only, and the description
    // is read once per recomposition rather than inside a semantics closure that must stay side-effect
    // free.
    val context = LocalContext.current
    val description = context.getString(
        R.string.onboarding_step_progress,
        index + 1,
        total,
        context.getString(step.title)
    )
    return this.then(
        Modifier.semantics { contentDescription = description }
    )
}

/**
 * Page one: what the app is and what the next three screens will ask.
 *
 * One primary action and nothing else. A welcome page with two equally weighted buttons makes a brand
 * new user choose before they know what the choice means.
 */
@Composable
public fun McaOnboardingWelcomePage(
    onStart: () -> Unit,
    modifier: Modifier = Modifier
) {
    McaOnboardingScaffold(
        step = McaOnboardingStep.WELCOME,
        primaryLabel = stringResource(R.string.onboarding_start),
        onPrimary = onStart,
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OnboardingBullet(
                stringResource(R.string.onboarding_welcome_bullet_local),
                McaIcons.Check
            )
            OnboardingBullet(
                stringResource(R.string.onboarding_welcome_bullet_no_account),
                McaIcons.Check
            )
            OnboardingBullet(
                stringResource(R.string.onboarding_welcome_bullet_settings_later),
                McaIcons.Check
            )
        }
    }
}

/** One "what you get" line on the welcome page. */
@Composable
private fun OnboardingBullet(text: String, glyph: ImageVector) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        McaIconPlate(
            size = McaPlateSize.Small,
            selected = true,
            animateColors = false
        ) {
            Icon(
                imageVector = glyph,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(McaIconSize.Xs)
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/**
 * Page two: the one decision that changes what the app installs.
 *
 * Both rows are rendered from [McaOnboardingPathChoice], so a future search index and this page read one
 * list. The recommended row is marked in text rather than by colour alone.
 */
@Composable
public fun McaOnboardingPathPage(
    selected: McaOnboardingPathChoice?,
    onSelect: (McaOnboardingPathChoice) -> Unit,
    onContinue: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    McaOnboardingScaffold(
        step = McaOnboardingStep.PATH,
        primaryLabel = stringResource(R.string.onboarding_continue),
        onPrimary = onContinue,
        primaryEnabled = selected != null,
        secondaryLabel = stringResource(R.string.onboarding_back),
        onSecondary = onBack,
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            McaOnboardingPathChoice.entries.forEach { choice ->
                OnboardingPathRow(
                    choice = choice,
                    selected = choice == selected,
                    onClick = { onSelect(choice) }
                )
            }
        }
    }
}

@Composable
private fun OnboardingPathRow(
    choice: McaOnboardingPathChoice,
    selected: Boolean,
    onClick: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val container = if (selected) scheme.secondaryContainer else scheme.surface
    val content = if (selected) scheme.onSecondaryContainer else scheme.onSurface
    val borderColor = if (selected) scheme.primary.copy(alpha = 0.55f) else scheme.outlineVariant.copy(alpha = 0.50f)
    val interactionSource = remember { MutableInteractionSource() }
    val haptics = rememberMcaHaptics()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .mcaPressScale(interactionSource)
            .mcaSoftGlass(
                McaShape.Card,
                if (selected) McaSoftGlassTier.SelectedRow else McaSoftGlassTier.Regular,
                sampleBackdrop = false
            )
            .clip(McaShape.Card)
            .background(container)
            .mcaCrispHairline(borderColor, McaShape.Card)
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
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(choice.label),
                style = MaterialTheme.typography.titleSmall,
                color = content,
                modifier = Modifier.weight(1f)
            )
            if (choice == McaOnboardingPathChoice.Recommended) {
                Text(
                    text = stringResource(R.string.onboarding_path_recommended),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.primary
                )
                Spacer(Modifier.width(8.dp))
            }
            // Second, non-colour signal for the current choice.
            if (selected) {
                Icon(
                    imageVector = McaIcons.Check,
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier.size(McaIconSize.S)
                )
            }
        }
        Text(
            text = stringResource(choice.summary),
            style = MaterialTheme.typography.bodySmall,
            color = if (selected) content else scheme.onSurfaceVariant
        )
    }
}

/**
 * Page three: prepare a model, or move on.
 *
 * The skip action is a real, equally visible exit rather than a hidden link: a user with a slow
 * connection must not be trapped behind a multi-hundred-megabyte download on their first launch.
 *
 * [downloadAvailable] answers one question: **is a model download actually wired into this flow?** It
 * defaults to `true`, so every existing caller keeps the exact copy and behaviour it has today — that
 * default is what keeps already-recorded goldens of this page valid.
 *
 * A caller with no download port must pass `false`. While it is `false` this page must never promise a
 * download, because the primary action will only move on with "no model chosen"; promising an action
 * that cannot start makes the first minute of a fresh install look broken. In that state the page:
 *  - labels the primary action "稍后下载模型" instead of "下载推荐模型";
 *  - drops the "下载完成后会自动加载" line, which is a promise about a background job that does not exist;
 *  - shows a single forward action, because a second button that also records "no model chosen" would
 *    only duplicate the first one.
 *
 * The primary action always calls [onDownloadRecommended] in both states: what that callback means is
 * the caller's decision, and keeping one callback keeps the semantics single.
 *
 * Each state is a separate `when` branch over one pre-resolved label rather than string concatenation,
 * so no copy is assembled at runtime. The unavailable label is deliberately the same six characters as
 * the downloadable one, and the body stays a single `bodyMedium` paragraph in the existing column
 * spacing — so neither state adds a line to the button or a new visual element to the page.
 */
@Composable
public fun McaOnboardingModelPage(
    onDownloadRecommended: () -> Unit,
    onSkip: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    downloading: Boolean = false,
    progressPercent: Int? = null,
    downloadAvailable: Boolean = true,
    modelLabel: String? = null,
    failure: String? = null
) {
    val failed = downloadAvailable && failure != null
    val primaryLabel = when {
        !downloadAvailable -> stringResource(R.string.onboarding_model_skip_later)
        failed -> stringResource(R.string.onboarding_model_retry)
        downloading && progressPercent != null ->
            stringResource(R.string.onboarding_model_downloading_percent, progressPercent)

        downloading -> stringResource(R.string.onboarding_model_downloading)
        else -> stringResource(R.string.onboarding_model_download)
    }
    // Without a download port there is nothing to skip past: the forward action already records
    // "no model chosen", so a second button would do exactly the same thing. A failed download keeps
    // the skip exit too, so a user whose network cannot finish is never trapped on this page.
    val secondaryLabel: String? = when {
        !downloadAvailable -> null
        downloading -> stringResource(R.string.onboarding_back)
        else -> stringResource(R.string.onboarding_model_skip)
    }
    val secondaryAction: (() -> Unit)? = when {
        !downloadAvailable -> null
        downloading -> onBack
        else -> onSkip
    }
    McaOnboardingScaffold(
        step = McaOnboardingStep.MODEL,
        primaryLabel = primaryLabel,
        onPrimary = onDownloadRecommended,
        // When no download can start, the forward action is the flow's only exit and must stay enabled;
        // otherwise the first run dead-ends on a page whose only button never lights up.
        primaryEnabled = !downloadAvailable || !downloading,
        secondaryLabel = secondaryLabel,
        onSecondary = secondaryAction,
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // The concrete reason the owner reported, with the next step already in it. Shown before
            // the generic paragraph so a failure is the first thing the user reads.
            if (failed) {
                Text(
                    text = failure,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Text(
                text = when {
                    !downloadAvailable -> stringResource(R.string.onboarding_model_hint_unavailable)
                    failed -> stringResource(R.string.onboarding_model_hint_failed)
                    downloading -> stringResource(R.string.onboarding_model_hint_downloading)
                    else -> stringResource(R.string.onboarding_model_hint_skippable)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // "Loads automatically when finished" would be a promise this flow does not keep: the
            // download is started with `useAfterDownload = false`, so the model is installed but not
            // loaded. The line states the real next step instead of a convenient half-truth.
            if (downloadAvailable && !failed) {
                Text(
                    text = modelLabel?.let {
                        stringResource(R.string.onboarding_model_recommended_named, it)
                    } ?: stringResource(R.string.onboarding_model_recommended_unnamed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Page four: the flow is over.
 *
 * The primary action is the app itself; there is no second step hiding behind "完成", because a
 * completion screen that asks another question is a fifth page wearing a different title.
 */
@Composable
public fun McaOnboardingDonePage(
    onEnter: () -> Unit,
    modifier: Modifier = Modifier,
    skippedModel: Boolean = false
) {
    McaOnboardingScaffold(
        step = McaOnboardingStep.DONE,
        primaryLabel = stringResource(R.string.onboarding_done_enter),
        onPrimary = onEnter,
        modifier = modifier
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (skippedModel) {
                Text(
                    text = stringResource(R.string.onboarding_done_no_model),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = stringResource(R.string.onboarding_done_model_ready),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = stringResource(R.string.onboarding_done_settings_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Start
            )
        }
    }
}
