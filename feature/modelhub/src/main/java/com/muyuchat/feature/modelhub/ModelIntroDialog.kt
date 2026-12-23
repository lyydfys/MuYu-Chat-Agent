@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.muyuchat.feature.modelhub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.download.ModelScopeRecommendedKind
import com.muyuchat.core.download.ModelScopeRecommendedModel
import com.muyuchat.core.modelstore.ModelManifest

/**
 * Shared stateful host that manages active variant selection inside the model detail sheet
 * so both detailed and compact recommendation cards stay DRY and support instant sibling switching.
 */
@Composable
internal fun RecommendedModelIntroSheetHost(
    model: ModelScopeRecommendedModel,
    siblingModels: List<ModelScopeRecommendedModel>,
    localModels: List<ModelManifest>,
    localImageModels: List<LocalImageModelUiItem>,
    qairtVerifiedLocalModelIds: Set<String>,
    deviceTotalRamBytes: Long,
    deviceAvailableRamBytes: Long,
    deviceChipsetCode: String,
    deviceSupportedAbis: List<String>,
    deviceIsSnapdragon: Boolean,
    enabled: Boolean,
    onOpenInAppUrl: (String) -> Unit,
    onShowFiles: (ModelScopeRecommendedModel) -> Unit,
    onDownload: (ModelScopeRecommendedModel) -> Unit,
    onOpenLocalModel: (String) -> Unit,
    onLoadLocalChatModel: (ModelManifest) -> Unit,
    onImportLocalImageModel: () -> Unit,
    onDismiss: () -> Unit
) {
    var activeModelId by rememberSaveable(model.id) { mutableStateOf(model.id) }
    val activeModel = remember(activeModelId, model, siblingModels) {
        siblingModels.firstOrNull { it.id == activeModelId } ?: model
    }
    val activeState = rememberRecommendedCardState(
        model = activeModel,
        localModels = localModels,
        localImageModels = localImageModels,
        qairtVerifiedLocalModelIds = qairtVerifiedLocalModelIds,
        deviceTotalRamBytes = deviceTotalRamBytes,
        deviceAvailableRamBytes = deviceAvailableRamBytes,
        deviceChipsetCode = deviceChipsetCode,
        deviceSupportedAbis = deviceSupportedAbis,
        deviceIsSnapdragon = deviceIsSnapdragon
    )
    ModelIntroDialog(
        model = activeModel,
        intro = modelIntroFor(activeModel.id),
        onOpenUrl = onOpenInAppUrl,
        onDismiss = onDismiss,
        cardState = activeState,
        siblingModels = siblingModels,
        onSelectSiblingModel = { sibling -> activeModelId = sibling.id },
        onShowFiles = { onShowFiles(activeModel) },
        onPrimaryAction = {
            when {
                activeState.localImageModel != null &&
                    activeState.primaryAction == RecommendedCardPrimaryAction.OPEN_LOCAL_IMAGE ->
                    onOpenLocalModel(activeState.localImageModel.id)
                activeState.localChatModel != null &&
                    activeState.primaryAction == RecommendedCardPrimaryAction.LOAD_LOCAL_CHAT ->
                    onLoadLocalChatModel(activeState.localChatModel)
                activeModel.manualImportRequired ->
                    onImportLocalImageModel()
                else ->
                    onDownload(activeModel)
            }
        },
        actionEnabled = enabled
    )
}

/**
 * Rich, read-only model detail sheet opened from a recommendation card:
 * branded hero header, sibling on-device package switcher, Bento spec grid,
 * package runtime fit and default image recipe, capability matrix, visual
 * third-party benchmark meters, and sticky in-app actions.
 *
 * External links (benchmark sources and upstream model homepage) dispatch via
 * [onOpenUrl], wired to the MCA in-app browser in `MainActivity`.
 */
@Composable
internal fun ModelIntroDialog(
    model: ModelScopeRecommendedModel,
    intro: ModelIntro?,
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit,
    cardState: RecommendedCardState? = null,
    siblingModels: List<ModelScopeRecommendedModel> = emptyList(),
    onSelectSiblingModel: ((ModelScopeRecommendedModel) -> Unit)? = null,
    onPrimaryAction: (() -> Unit)? = null,
    onShowFiles: (() -> Unit)? = null,
    actionEnabled: Boolean = true
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val brandFamily = remember(model.id, intro?.publisher) {
        resolveModelIntroBrandFamily(model, intro)
    }
    val accentColor = rememberBrandAccentColor(brandFamily)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = McaShape.Sheet,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = screenHeight * 0.90f)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                ModelIntroHeroHeader(
                    model = model,
                    intro = intro,
                    accentColor = accentColor,
                    onDismiss = onDismiss
                )

                val variantChips = remember(model.id, siblingModels) {
                    findSiblingVariantModels(model, siblingModels)
                }
                if (variantChips.size > 1 && onSelectSiblingModel != null) {
                    ModelIntroVariantSwitcher(
                        currentId = model.id,
                        chips = variantChips,
                        accentColor = accentColor,
                        onSelect = onSelectSiblingModel
                    )
                }

                if (intro == null) {
                    ModelIntroMissingNotice()
                } else {
                    ModelIntroBentoFactsGrid(
                        intro = intro,
                        isImage = model.kind == ModelScopeRecommendedKind.IMAGE,
                        accentColor = accentColor
                    )
                }

                ModelIntroLocalPackageSection(
                    model = model,
                    intro = intro,
                    cardState = cardState,
                    accentColor = accentColor
                )

                ModelIntroCapabilityAndOverviewSection(
                    model = model,
                    intro = intro,
                    accentColor = accentColor
                )

                ModelIntroBenchmarkDashboard(
                    benchmarks = intro?.benchmarks.orEmpty(),
                    accentColor = accentColor,
                    onOpenSourceInApp = onOpenUrl
                )

                Spacer(Modifier.height(6.dp))
            }

            HorizontalDivider(thickness = McaHairline.Width, color = McaHairline.subtle())
            ModelIntroStickyActionBar(
                model = model,
                cardState = cardState,
                actionEnabled = actionEnabled,
                onOpenHomepageInApp = { onOpenUrl(model.modelPageUrl) },
                onShowFiles = onShowFiles,
                onPrimaryAction = onPrimaryAction,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
private fun ModelIntroStickyActionBar(
    model: ModelScopeRecommendedModel,
    cardState: RecommendedCardState?,
    actionEnabled: Boolean,
    onOpenHomepageInApp: () -> Unit,
    onShowFiles: (() -> Unit)?,
    onPrimaryAction: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val openModelPageLabel = stringResource(R.string.model_intro_dialog_open_model_page)
    val closeLabel = stringResource(R.string.model_intro_dialog_close)
    val filesLabel = stringResource(R.string.recommended_model_card_files)
    val openLocalModelLabel = stringResource(R.string.recommended_model_card_open_local_model)
    val importLocalPackageLabel = stringResource(R.string.recommended_model_card_import_local_package)
    val hasHomepage = recommendationHasModelPage(model)
    val canDownload = cardState?.canDownload ?: recommendationDownloadAccess(model, "", false).canDownload

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        McaButton(
            style = McaButtonStyle.Outlined,
            onClick = onOpenHomepageInApp,
            enabled = hasHomepage,
            shape = RoundedCornerShape(999.dp),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Icon(McaIcons.OpenInBrowser, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
            Spacer(Modifier.width(5.dp))
            Text(openModelPageLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        if (onShowFiles != null && canDownload) {
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = {
                    onDismiss()
                    onShowFiles()
                },
                enabled = actionEnabled,
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(filesLabel, maxLines = 1)
            }
        }

        if (onPrimaryAction != null && cardState != null) {
            val isLocalReady = (cardState.localImageModel != null &&
                cardState.primaryAction == RecommendedCardPrimaryAction.OPEN_LOCAL_IMAGE) ||
                (cardState.localChatModel != null &&
                    cardState.primaryAction == RecommendedCardPrimaryAction.LOAD_LOCAL_CHAT)
            val primaryLabel = when {
                isLocalReady -> openLocalModelLabel
                model.manualImportRequired -> importLocalPackageLabel
                else -> recommendationDownloadCtaLabel(canDownload = cardState.canDownload)
            }
            val primaryIcon = when {
                isLocalReady && model.kind == ModelScopeRecommendedKind.IMAGE -> McaIcons.Image
                isLocalReady -> McaIcons.PlayArrow
                model.manualImportRequired -> McaIcons.UploadFile
                else -> McaIcons.Download
            }
            val primaryEnabled = actionEnabled && (isLocalReady || model.manualImportRequired || cardState.canDownload)
            McaButton(
                style = if (isLocalReady) McaButtonStyle.Tonal else McaButtonStyle.Primary,
                onClick = {
                    onDismiss()
                    onPrimaryAction()
                },
                enabled = primaryEnabled,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(999.dp)
            ) {
                Icon(primaryIcon, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                Spacer(Modifier.width(6.dp))
                Text(primaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            McaButton(
                style = McaButtonStyle.Primary,
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(999.dp)
            ) {
                Text(closeLabel, maxLines = 1)
            }
        }
    }
}
