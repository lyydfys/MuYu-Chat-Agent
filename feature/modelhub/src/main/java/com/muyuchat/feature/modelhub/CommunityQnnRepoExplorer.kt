@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.modelhub

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonSize
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaTonal
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.core.deviceprofile.DeviceAccelerationAnalyzer
import com.muyuchat.core.download.RemoteModelFile

@Composable
internal fun CommunityQnnPresetShelf(
    repoInput: String,
    deviceChipsetCode: String,
    enabled: Boolean,
    onSelectPreset: (CommunityQnnPresetRepo) -> Unit,
    onOpenPage: (String) -> Unit
) {
    val haptics = rememberMcaHaptics()
    val scheme = MaterialTheme.colorScheme
    val chipsetLabel = remember(deviceChipsetCode) {
        if (deviceChipsetCode.isBlank()) "" else DeviceAccelerationAnalyzer.publicChipsetDisplayName(deviceChipsetCode)
    }

    CardBox {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = McaShape.Badge,
                color = McaTonal.accentFill(scheme.primary),
                border = BorderStroke(McaHairline.Width, McaHairline.selected(scheme.primary)),
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = McaIcons.AutoAwesome,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.community_qnn_shelf_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.community_qnn_shelf_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
        }

        if (chipsetLabel.isNotBlank()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CommunityQnnMetaPill(
                    text = chipsetLabel,
                    icon = McaIcons.Speed,
                    containerColor = McaTonal.fill(),
                    contentColor = scheme.onSurfaceVariant,
                    borderColor = McaHairline.subtle()
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            COMMUNITY_QNN_PRESET_REPOS.forEach { preset ->
                val active = matchesCommunityPresetRepo(repoInput, preset)
                val interaction = remember { MutableInteractionSource() }
                val openRepoLabel = stringResource(R.string.community_qnn_open_repo_page, preset.repoId)
                Surface(
                    shape = McaShape.CardAction,
                    color = if (active) McaTonal.accentFill(scheme.primary) else McaTonal.fill(enabled),
                    border = BorderStroke(
                        McaHairline.Width,
                        if (active) McaHairline.selected(scheme.primary) else McaHairline.subtle()
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .mcaPressScale(interaction, enabled = enabled)
                        .clip(McaShape.CardAction)
                        .clickable(
                            enabled = enabled,
                            interactionSource = interaction,
                            indication = null,
                            onClick = {
                                haptics.tick()
                                onSelectPreset(preset)
                            }
                        )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = preset.repoId,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (active) scheme.primary else scheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                CommunityQnnMetaPill(
                                    text = preset.archBadge,
                                    containerColor = if (active) {
                                        scheme.primary.copy(alpha = 0.16f)
                                    } else {
                                        scheme.surface.copy(alpha = 0.72f)
                                    },
                                    contentColor = if (active) scheme.primary else scheme.onSurfaceVariant,
                                    borderColor = if (active) {
                                        McaHairline.selected(scheme.primary)
                                    } else {
                                        McaHairline.subtle()
                                    },
                                    tabularNums = true
                                )
                            }
                            Text(
                                text = stringResource(preset.descriptionRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (active) {
                            Icon(
                                imageVector = McaIcons.CheckCircle,
                                contentDescription = null,
                                tint = scheme.primary,
                                modifier = Modifier.size(McaIconSize.S)
                            )
                        }
                        McaIconButton(
                            contentDescription = openRepoLabel,
                            onClick = { onOpenPage(preset.browseUrl) },
                            glyphSize = McaIconSize.S
                        ) {
                            Icon(
                                imageVector = McaIcons.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(McaIconSize.S)
                            )
                        }
                    }
                }
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = McaIcons.Info,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(McaIconSize.Xs)
            )
            Text(
                text = stringResource(R.string.community_qnn_advisory_footnote),
                style = MaterialTheme.typography.labelSmall,
                color = scheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun CommunityQnnModelGroupCard(
    group: CommunityQnnModelGroup,
    installedImageModels: List<LocalImageModelUiItem>,
    enabled: Boolean,
    onDownload: (RemoteModelFile) -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val universalMinLabel = stringResource(R.string.community_qnn_soc_universal_min)
    var selectedIndex by rememberSaveable(group.key, group.recommendedVariantIndex, group.variants.size) {
        mutableIntStateOf(group.recommendedVariantIndex.coerceIn(0, group.variants.lastIndex))
    }
    val safeIndex = selectedIndex.coerceIn(0, group.variants.lastIndex)
    val selectedVariant = group.variants[safeIndex]
    val selectedFile = selectedVariant.file
    val isInstalled = remember(selectedFile.name, installedImageModels) {
        isCommunityQnnVariantInstalled(selectedFile, installedImageModels)
    }
    val unknownSizeLabel = stringResource(R.string.market_and_downloads_unknown_size)
    val sizeText = remember(selectedFile.sizeBytes, unknownSizeLabel) {
        selectedFile.sizeBytes?.let(::formatBytes) ?: unknownSizeLabel
    }
    val hasKnownSize = selectedFile.sizeBytes != null
    val actionLabel = when {
        isInstalled && hasKnownSize -> stringResource(R.string.community_qnn_redownload_with_size, sizeText)
        isInstalled -> stringResource(R.string.community_qnn_redownload)
        hasKnownSize -> stringResource(R.string.community_qnn_download_and_import_with_size, sizeText)
        else -> stringResource(R.string.community_qnn_download_and_import)
    }

    CardBox {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = group.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CommunityQnnMetaPill(
                        text = group.architectureLabel,
                        icon = McaIcons.Layers,
                        containerColor = McaTonal.accentFill(scheme.primary),
                        contentColor = scheme.primary,
                        borderColor = McaHairline.selected(scheme.primary),
                        tabularNums = true
                    )
                    group.qnnSdkLabel?.let { sdk ->
                        CommunityQnnMetaPill(
                            text = sdk,
                            containerColor = McaTonal.fill(),
                            contentColor = scheme.onSurfaceVariant,
                            borderColor = McaHairline.subtle(),
                            tabularNums = true
                        )
                    }
                    group.speedTag?.let { fast ->
                        CommunityQnnMetaPill(
                            text = fast,
                            icon = McaIcons.Bolt,
                            containerColor = McaTonal.accentFill(scheme.tertiary),
                            contentColor = scheme.tertiary,
                            borderColor = McaHairline.selected(scheme.tertiary)
                        )
                    }
                    if (isInstalled) {
                        CommunityQnnMetaPill(
                            text = stringResource(R.string.community_qnn_installed_badge),
                            icon = McaIcons.CheckCircle,
                            containerColor = McaTonal.accentFill(scheme.secondary),
                            contentColor = scheme.secondary,
                            borderColor = McaHairline.selected(scheme.secondary)
                        )
                    }
                }
            }
            CommunityQnnMetaPill(
                text = stringResource(R.string.community_qnn_variant_count, group.variants.size),
                containerColor = McaTonal.fill(),
                contentColor = scheme.onSurfaceVariant,
                borderColor = McaHairline.subtle(),
                tabularNums = true
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = stringResource(R.string.community_qnn_variant_section_label),
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant
            )
            if (selectedVariant.recommendedForDevice) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = McaIcons.Star,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = stringResource(R.string.community_qnn_recommended_chip_tag),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = scheme.primary
                    )
                }
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            group.variants.forEachIndexed { index, variant ->
                val isSelected = index == safeIndex
                val chipLabel = canonicalQnnSocDisplayLabel(variant.socTag, universalMinLabel)
                McaChip(
                    selected = isSelected,
                    onClick = { selectedIndex = index },
                    shape = McaShape.CardAction,
                    leadingIcon = if (variant.recommendedForDevice) {
                        {
                            Icon(
                                imageVector = McaIcons.Star,
                                contentDescription = null,
                                tint = if (isSelected) scheme.primary else scheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    } else {
                        null
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = McaTonal.accentFill(scheme.primary),
                        selectedLabelColor = scheme.primary,
                        containerColor = McaTonal.fill(true),
                        labelColor = scheme.onSurface
                    ),
                    label = {
                        Text(
                            text = chipLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = McaShape.CardAction,
            color = McaTonal.fill(),
            border = McaHairline.stroke(alpha = 0.36f)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = selectedFile.name.substringAfterLast('/'),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = sizeText,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold,
                        color = scheme.primary
                    )
                }
                Text(
                    text = stringResource(R.string.community_qnn_auto_import_hint, selectedFile.provider.label),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
            }
        }

        McaButton(
            style = if (isInstalled) McaButtonStyle.Tonal else McaButtonStyle.Primary,
            onClick = { onDownload(selectedFile) },
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp),
            shape = McaShape.Capsule
        ) {
            Icon(
                imageVector = McaIcons.Download,
                contentDescription = null,
                modifier = Modifier.size(McaIconSize.S)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun CommunityQnnEntryBanner(
    deviceChipsetCode: String,
    enabled: Boolean,
    onBrowseSdxl: () -> Unit,
    onBrowseSd15: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val chipsetLabel = remember(deviceChipsetCode) {
        if (deviceChipsetCode.isBlank()) "" else DeviceAccelerationAnalyzer.publicChipsetDisplayName(deviceChipsetCode)
    }

    CardBox {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = McaShape.Badge,
                color = McaTonal.accentFill(scheme.primary),
                border = BorderStroke(McaHairline.Width, McaHairline.selected(scheme.primary)),
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = McaIcons.AutoAwesome,
                        contentDescription = null,
                        tint = scheme.primary,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.recommended_models_section_community_qnn_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = stringResource(R.string.recommended_models_section_community_qnn_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant
                )
            }
        }

        if (chipsetLabel.isNotBlank()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CommunityQnnMetaPill(
                    text = chipsetLabel,
                    icon = McaIcons.Speed,
                    containerColor = McaTonal.fill(),
                    contentColor = scheme.onSurfaceVariant,
                    borderColor = McaHairline.subtle()
                )
                CommunityQnnMetaPill(
                    text = "Hugging Face / HF-Mirror",
                    containerColor = McaTonal.fill(),
                    contentColor = scheme.onSurfaceVariant,
                    borderColor = McaHairline.subtle()
                )
            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            McaButton(
                style = McaButtonStyle.Primary,
                size = McaButtonSize.CardAction,
                onClick = onBrowseSdxl,
                enabled = enabled,
                shape = McaShape.Capsule,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier.heightIn(min = 44.dp)
            ) {
                Text(
                    text = stringResource(R.string.recommended_models_section_community_qnn_browse_sdxl),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = McaIcons.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(McaIconSize.Xs)
                )
            }
            McaButton(
                style = McaButtonStyle.Outlined,
                size = McaButtonSize.CardAction,
                onClick = onBrowseSd15,
                enabled = enabled,
                shape = McaShape.Capsule,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier.heightIn(min = 44.dp)
            ) {
                Text(
                    text = stringResource(R.string.recommended_models_section_community_qnn_browse_sd15),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = McaIcons.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(McaIconSize.Xs)
                )
            }
        }
    }
}

@Composable
private fun CommunityQnnMetaPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color,
    icon: ImageVector? = null,
    tabularNums: Boolean = false
) {
    Surface(
        shape = McaShape.Capsule,
        color = containerColor,
        border = BorderStroke(McaHairline.Width, borderColor)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(13.dp)
                )
            }
            Text(
                text = text,
                style = if (tabularNums) {
                    MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                } else {
                    MaterialTheme.typography.labelSmall
                },
                fontWeight = FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
