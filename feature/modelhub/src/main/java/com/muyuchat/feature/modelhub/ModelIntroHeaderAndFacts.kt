@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.modelhub

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.download.ModelScopeRecommendedKind
import com.muyuchat.core.download.ModelScopeRecommendedModel

@Composable
internal fun ModelIntroHeroHeader(
    model: ModelScopeRecommendedModel,
    intro: ModelIntro?,
    accentColor: Color,
    onDismiss: () -> Unit
) {
    val isImage = model.kind == ModelScopeRecommendedKind.IMAGE
    val kindLabel = stringResource(
        if (isImage) R.string.model_intro_hero_kind_image else R.string.model_intro_hero_kind_chat
    )
    val closeLabel = stringResource(R.string.model_intro_dialog_close)
    val shortTagline = remember(model.id) { model.recommendationShortDescription() }
    val publisherBadge = intro?.publisher
        ?: model.repoId.substringBefore('/').takeIf { it.isNotBlank() && !it.equals("pending", ignoreCase = true) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(McaHairline.Width, accentColor.copy(alpha = 0.28f))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.14f),
                            accentColor.copy(alpha = 0.04f),
                            Color.Transparent
                        )
                    )
                )
                .padding(start = 16.dp, top = 14.dp, end = 8.dp, bottom = 14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        IntroHeaderPill(
                            text = kindLabel,
                            icon = if (isImage) McaIcons.Image else McaIcons.AutoAwesome,
                            containerColor = accentColor.copy(alpha = 0.16f),
                            contentColor = accentColor
                        )
                        if (publisherBadge != null) {
                            IntroHeaderPill(
                                text = publisherBadge,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        if (model.quant.isNotBlank()) {
                            IntroHeaderPill(
                                text = model.quant,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    McaIconButton(
                        contentDescription = closeLabel,
                        onClick = onDismiss,
                        modifier = Modifier.size(40.dp),
                        glyphSize = McaIconSize.M
                    ) {
                        Icon(McaIcons.Close, contentDescription = null)
                    }
                }

                Text(
                    text = model.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 8.dp)
                )

                Text(
                    text = shortTagline,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun IntroHeaderPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    icon: ImageVector? = null
) {
    Surface(shape = RoundedCornerShape(999.dp), color = containerColor) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(13.dp), tint = contentColor)
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = contentColor,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun ModelIntroVariantSwitcher(
    currentId: String,
    chips: List<ModelIntroVariantChip>,
    accentColor: Color,
    onSelect: (ModelScopeRecommendedModel) -> Unit
) {
    val switcherTitle = stringResource(R.string.model_intro_variant_switcher_title)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = switcherTitle,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            chips.forEach { chip ->
                val selected = chip.model.id == currentId
                val sizeText = recommendationDownloadSizeBytes(chip.model)
                    ?.let { " · ${formatBytes(it)}" }
                    .orEmpty()
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (selected) accentColor.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(
                        width = if (selected) 1.dp else McaHairline.Width,
                        color = if (selected) accentColor.copy(alpha = 0.55f) else McaHairline.subtle()
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable { onSelect(chip.model) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (selected) {
                            Icon(McaIcons.Check, contentDescription = null, modifier = Modifier.size(14.dp), tint = accentColor)
                        }
                        Text(
                            text = "${chip.shortLabel}$sizeText",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) accentColor else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ModelIntroMissingNotice() {
    val missingNote = stringResource(R.string.model_intro_dialog_missing)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(McaHairline.Width, McaHairline.subtle())
    ) {
        Text(
            text = missingNote,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(12.dp)
        )
    }
}

@Composable
internal fun ModelIntroBentoFactsGrid(
    intro: ModelIntro,
    isImage: Boolean,
    accentColor: Color
) {
    val releaseDateLabel = stringResource(R.string.model_intro_dialog_release_date)
    val licenseLabel = stringResource(R.string.model_intro_dialog_license)
    val parametersLabel = stringResource(R.string.model_intro_dialog_parameters)
    val contextLengthLabel = stringResource(
        if (isImage) R.string.model_intro_dialog_image_context else R.string.model_intro_dialog_context_length
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BentoFactTile(McaIcons.Layers, parametersLabel, intro.parameters, accentColor, Modifier.weight(1f))
            BentoFactTile(
                if (isImage) McaIcons.Image else McaIcons.Description,
                contextLengthLabel,
                intro.contextLength,
                accentColor,
                Modifier.weight(1f)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BentoFactTile(McaIcons.Schedule, releaseDateLabel, intro.releaseDate, accentColor, Modifier.weight(1f))
            BentoFactTile(McaIcons.Shield, licenseLabel, intro.license, accentColor, Modifier.weight(1f))
        }
    }
}

@Composable
private fun BentoFactTile(
    icon: ImageVector,
    label: String,
    value: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(McaHairline.Width, McaHairline.subtle())
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = accentColor)
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun ModelIntroLocalPackageSection(
    model: ModelScopeRecommendedModel,
    intro: ModelIntro?,
    cardState: RecommendedCardState?,
    accentColor: Color
) {
    val sectionTitle = stringResource(R.string.model_intro_dialog_section_card_capability)
    val sizeLabel = stringResource(R.string.model_intro_local_metric_size)
    val ramLabel = stringResource(R.string.model_intro_local_metric_ram)
    val runtimeLabel = stringResource(R.string.model_intro_local_metric_runtime)
    val sizeUnknown = stringResource(R.string.model_intro_local_metric_size_unknown)
    val recipeLabel = stringResource(R.string.model_intro_image_recipe_label)
    val diffTitle = stringResource(R.string.model_intro_section_variant_diff)

    val downloadSize = cardState?.downloadSizeBytes ?: recommendationDownloadSizeBytes(model)
    val sizeValue = downloadSize?.let(::formatBytes) ?: sizeUnknown
    val routeValue = cardState?.routeLabel ?: recommendedRouteLabel(model)
    val fitLabel = cardState?.fitLabel ?: "${model.minRamGb} GB"
    val ramValue = if (cardState != null) {
        stringResource(R.string.model_intro_local_metric_ram_value, model.minRamGb, fitLabel)
    } else {
        "${model.minRamGb} GB+"
    }
    val fitTint = if (cardState?.fitLevel == DeviceFitLevel.BELOW_RECOMMENDATION) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val recipe = remember(model.id) { extractModelIntroImageRecipe(model) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(sectionTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(McaHairline.Width, McaHairline.subtle())
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LocalPackageMetricCell(sizeLabel, sizeValue, MaterialTheme.colorScheme.onSurface, Modifier.weight(0.85f))
                    LocalPackageMetricCell(ramLabel, ramValue, fitTint, Modifier.weight(1.1f))
                    LocalPackageMetricCell(runtimeLabel, routeValue, accentColor, Modifier.weight(1.25f))
                }

                Text(
                    text = recommendationCapabilityLine(model),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )

                if (recipe != null) {
                    val cfgText = if (recipe.cfgScale % 1.0 == 0.0) recipe.cfgScale.toInt().toString() else recipe.cfgScale.toString()
                    val recipeText = if (recipe.useCfg) {
                        stringResource(R.string.model_intro_image_recipe_summary, recipe.width, recipe.height, recipe.steps, cfgText, recipe.schedulerName)
                    } else {
                        stringResource(R.string.model_intro_image_recipe_no_cfg, recipe.width, recipe.height, recipe.steps, recipe.schedulerName)
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = accentColor.copy(alpha = 0.09f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(McaIcons.Tune, contentDescription = null, modifier = Modifier.size(15.dp), tint = accentColor)
                            Text(
                                text = "$recipeLabel：$recipeText",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                cardState?.localStatusLine?.let { status ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(
                            if (cardState.localStatusVerified) McaIcons.CheckCircle else McaIcons.Info,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = if (cardState.localStatusVerified) accentColor else MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = status,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (cardState.localStatusVerified) accentColor else MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }
        }

        intro?.variantNote?.let { note ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.42f),
                border = BorderStroke(McaHairline.Width, McaHairline.subtle())
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(McaIcons.Warning, contentDescription = null, modifier = Modifier.size(15.dp).padding(top = 1.dp), tint = MaterialTheme.colorScheme.secondary)
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(diffTitle, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalPackageMetricCell(label: String, value: String, valueColor: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = valueColor)
    }
}

@Composable
internal fun ModelIntroCapabilityAndOverviewSection(
    model: ModelScopeRecommendedModel,
    intro: ModelIntro?,
    accentColor: Color
) {
    val overviewLabel = stringResource(R.string.model_intro_dialog_section_overview)
    val capabilitiesLabel = stringResource(R.string.model_intro_dialog_section_capabilities)
    val distributionTitle = stringResource(R.string.model_intro_section_distribution_note)
    val badges = remember(model.id, intro) { extractModelIntroCapabilityBadges(model, intro) }
    var showDistributionNote by rememberSaveable(model.id) { mutableStateOf(intro == null) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(overviewLabel, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

        if (badges.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                badges.forEach { badge -> CapabilityMatrixChip(badge = badge, accentColor = accentColor) }
            }
        }

        if (intro != null) {
            Text(intro.summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(capabilitiesLabel, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(McaHairline.Width, McaHairline.subtle())
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    intro.capabilities.forEach { capability ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                            Icon(McaIcons.Check, contentDescription = null, modifier = Modifier.size(15.dp).padding(top = 2.dp), tint = accentColor)
                            Text(capability, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            if (model.description.isNotBlank() && model.description != intro.summary) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { showDistributionNote = !showDistributionNote },
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(McaHairline.Width, McaHairline.subtle())
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(distributionTitle, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Icon(if (showDistributionNote) McaIcons.ExpandLess else McaIcons.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        AnimatedVisibility(
                            visible = showDistributionNote,
                            enter = fadeIn(McaMotion.fade()) + expandVertically(McaMotion.sizeChangePx),
                            exit = fadeOut(McaMotion.fade()) + shrinkVertically(McaMotion.sizeChangePx)
                        ) {
                            Text(model.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        } else {
            Text(model.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun CapabilityMatrixChip(badge: ModelIntroCapabilityBadge, accentColor: Color) {
    val label = when (badge.kind) {
        ModelIntroCapabilityKind.VISION -> stringResource(R.string.model_intro_badge_vision)
        ModelIntroCapabilityKind.REASONING -> stringResource(R.string.model_intro_badge_reasoning)
        ModelIntroCapabilityKind.TOOLS -> stringResource(R.string.model_intro_badge_tools)
        ModelIntroCapabilityKind.TEXT_ONLY -> stringResource(R.string.model_intro_badge_text_only)
        ModelIntroCapabilityKind.IMAGE_T2I -> stringResource(R.string.model_intro_badge_t2i)
        ModelIntroCapabilityKind.IMAGE_EDIT -> stringResource(R.string.model_intro_badge_edit)
        ModelIntroCapabilityKind.CONTROLNET -> stringResource(R.string.model_intro_badge_control)
        ModelIntroCapabilityKind.LORA -> stringResource(R.string.model_intro_badge_lora)
        ModelIntroCapabilityKind.TEXTUAL_INVERSION -> stringResource(R.string.model_intro_badge_ti)
        ModelIntroCapabilityKind.NEGATIVE_PROMPT -> stringResource(R.string.model_intro_badge_neg_prompt)
        ModelIntroCapabilityKind.ULTRAFIX -> stringResource(R.string.model_intro_badge_ultrafix)
        ModelIntroCapabilityKind.LIVE_PREVIEW -> stringResource(R.string.model_intro_badge_live_preview)
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (badge.supported) accentColor.copy(alpha = 0.11f) else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(McaHairline.Width, if (badge.supported) accentColor.copy(alpha = 0.25f) else McaHairline.subtle())
    ) {
        Row(modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(
                if (badge.supported) McaIcons.CheckCircle else McaIcons.Close,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = if (badge.supported) accentColor else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (badge.supported) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                fontWeight = if (badge.supported) FontWeight.Medium else FontWeight.Normal
            )
        }
    }
}

@Composable
internal fun rememberBrandAccentColor(brand: ModelIntroBrandFamily): Color {
    val dark = LocalMcaDarkTheme.current
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary
    return when (brand) {
        ModelIntroBrandFamily.QWEN -> if (dark) Color(0xFF8FB4FF) else Color(0xFF395FD1)
        ModelIntroBrandFamily.GEMMA -> if (dark) Color(0xFF6CE0B8) else Color(0xFF147D5D)
        ModelIntroBrandFamily.MINICPM -> if (dark) Color(0xFF9EA7FF) else Color(0xFF4B53BC)
        ModelIntroBrandFamily.ERNIE -> if (dark) Color(0xFF79C6FF) else Color(0xFF1967B2)
        ModelIntroBrandFamily.FLUX -> if (dark) Color(0xFFF0C26B) else Color(0xFFA86600)
        ModelIntroBrandFamily.STABILITY -> if (dark) Color(0xFFC1A6FF) else Color(0xFF6C46C1)
        ModelIntroBrandFamily.ANIME_COMMUNITY -> if (dark) Color(0xFFF69CC0) else Color(0xFFB73D6E)
        ModelIntroBrandFamily.NVIDIA -> if (dark) Color(0xFF8FD96E) else Color(0xFF3F7D20)
        ModelIntroBrandFamily.LIQUID -> if (dark) Color(0xFF7CD3E6) else Color(0xFF0E768C)
        ModelIntroBrandFamily.ZHIPU -> if (dark) Color(0xFF89B8FF) else Color(0xFF2858B8)
        ModelIntroBrandFamily.LONGCAT -> if (dark) Color(0xFFFFB27E) else Color(0xFFB95414)
        ModelIntroBrandFamily.OVIS -> tertiary
        ModelIntroBrandFamily.QUALCOMM -> if (dark) Color(0xFFFF9096) else Color(0xFFB4232E)
        ModelIntroBrandFamily.MEDIATEK -> secondary
        ModelIntroBrandFamily.DEFAULT -> primary
    }
}
