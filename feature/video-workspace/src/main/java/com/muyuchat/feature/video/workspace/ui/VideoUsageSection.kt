package com.muyuchat.feature.video.workspace.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.feature.video.workspace.R

/**
 * Onboarding surfaces of the video page: a collapsed usage guide and a compact list of example
 * prompts that write into the draft's text node.
 *
 * Both reuse the page's existing card language (surface fill, hairline border, 12dp in-card radius
 * from [McaShape.CardAction]) and the shared type scale, so nothing here introduces a second visual
 * system. Both start collapsed and keep their expanded state through [rememberSaveable]: two 56dp
 * headers keep the first screen on the engine state and the model card, and one tap opens either
 * list. The collapsed example header still states how many prompts are inside.
 */

@Composable
internal fun VideoUsageGuideCard(modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    // The click action label and the merged semantics run outside composition, so every spoken
    // string is resolved once here and the lambdas below only capture the finished values.
    val guideTitle = stringResource(R.string.video_usage_section_guide_title)
    val guideSummary = stringResource(
        R.string.video_usage_section_guide_a11y_summary,
        VideoUsageCopy.guideSteps.size,
    )
    val expandLabel = stringResource(R.string.video_usage_section_guide_expand_action)
    val collapseLabel = stringResource(R.string.video_usage_section_guide_collapse_action)
    val stateExpanded = stringResource(R.string.video_usage_section_state_expanded)
    val stateCollapsed = stringResource(R.string.video_usage_section_state_collapsed)
    val expandedHint = stringResource(R.string.video_usage_section_guide_expanded_hint)
    val collapsedHint = stringResource(
        R.string.video_usage_section_guide_collapsed_hint,
        VideoUsageCopy.guideSteps.size,
    )
    UsageCard(modifier = modifier.testTag("video.usage_guide")) {
        Column(Modifier.animateContentSize(McaMotion.sizeChangePx)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) collapseLabel else expandLabel,
                        onClick = { expanded = !expanded },
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("video.usage_guide_toggle")
                    .semantics {
                        contentDescription = guideSummary
                        stateDescription = if (expanded) stateExpanded else stateCollapsed
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        guideTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        if (expanded) expandedHint else collapsedHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Icon(
                    if (expanded) McaIcons.ExpandLess else McaIcons.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(McaIconSize.S),
                )
            }
            if (expanded) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    VideoUsageCopy.guideSteps.forEachIndexed { index, step ->
                        GuideStepRow(index = index + 1, step = step)
                    }
                }
            }
        }
    }
}

@Composable
internal fun VideoPromptExamplesCard(
    onUsePrompt: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Collapsed by default for the same reason as the guide: the page stays on the engine state
    // and the model card until the user asks for examples. The header names the count, so the
    // content is discoverable without opening it first.
    var expanded by rememberSaveable { mutableStateOf(false) }
    // Same reason as the guide card: the click action label and the merged semantics run outside
    // composition, so each spoken string is resolved once here.
    val examplesTitle = stringResource(R.string.video_usage_section_examples_title)
    val examplesSummary = stringResource(
        R.string.video_usage_section_examples_a11y_summary,
        VideoUsageCopy.promptExamples.size,
    )
    val expandLabel = stringResource(R.string.video_usage_section_examples_expand_action)
    val collapseLabel = stringResource(R.string.video_usage_section_examples_collapse_action)
    val stateExpanded = stringResource(R.string.video_usage_section_state_expanded)
    val stateCollapsed = stringResource(R.string.video_usage_section_state_collapsed)
    val expandedHint = stringResource(R.string.video_usage_section_examples_expanded_hint)
    val collapsedHint = stringResource(
        R.string.video_usage_section_examples_collapsed_hint,
        VideoUsageCopy.promptExamples.size,
    )
    UsageCard(modifier = modifier.testTag("video.prompt_examples")) {
        Column(Modifier.animateContentSize(McaMotion.sizeChangePx)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) collapseLabel else expandLabel,
                        onClick = { expanded = !expanded },
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp)
                    .testTag("video.prompt_examples_toggle")
                    .semantics {
                        contentDescription = examplesSummary
                        stateDescription = if (expanded) stateExpanded else stateCollapsed
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        examplesTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        if (expanded) expandedHint else collapsedHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Icon(
                    if (expanded) McaIcons.ExpandLess else McaIcons.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(McaIconSize.S),
                )
            }
            if (expanded) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )
                Text(
                    VideoUsageCopy.PROMPT_HINT,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
                )
                Spacer(Modifier.height(4.dp))
                VideoUsageCopy.promptExamples.forEachIndexed { index, example ->
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            thickness = McaHairline.Width,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        )
                    }
                    PromptExampleRow(example = example, onUsePrompt = onUsePrompt)
                }
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}

/** One surface for every onboarding card so fill, edge and radius cannot drift apart. */
@Composable
private fun UsageCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.CardAction,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.CardAction, McaSoftGlassTier.Regular, sampleBackdrop = false),
        content = content,
    )
}

@Composable
private fun GuideStepRow(index: Int, step: VideoUsageCopy.GuideStep) {
    Row(Modifier.fillMaxWidth()) {
        Text(
            index.toString(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.width(20.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                step.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                step.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * One tappable example. The whole row is the target (>=48dp for the two text lines plus padding);
 * the merged semantics read the title, the prompt and the trailing "填入" action label.
 */
@Composable
private fun PromptExampleRow(
    example: VideoUsageCopy.PromptExample,
    onUsePrompt: (String) -> Unit,
) {
    // The click action label runs outside composition; the trailing label is plain text.
    val fillLabel = stringResource(R.string.video_usage_section_fill)
    val fillActionLabel = stringResource(
        R.string.video_usage_section_fill_a11y,
        example.title,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                role = Role.Button,
                onClickLabel = fillActionLabel,
                onClick = { onUsePrompt(example.prompt) },
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("video.prompt_example"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                example.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Text(
                example.prompt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            fillLabel,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}
