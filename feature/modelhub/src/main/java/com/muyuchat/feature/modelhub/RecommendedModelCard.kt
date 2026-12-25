@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.modelhub

import com.muyuchat.core.designsystem.*

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.download.ModelScopeRecommendedModel
import com.muyuchat.core.modelstore.ChatModelRuntime
import com.muyuchat.core.modelstore.ModelManifest
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.feature.modelhub.R

/**
 * 已安装模型的**次级**诊断按钮。
 *
 * 只在模型尚未通过本机验证时出现，且**永不取代**主操作：加载/打开始终可用，诊断失败后
 * 仍可走通用兼容路径，由真实 native 加载与执行决定结果（通用设备准入要求）。
 */
@Composable
private fun RowScope.VerifyLocalModelButton(
    failed: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    // 文案在 composable 顶层解析，下面只引用已解析的字符串。
    val label = stringResource(
        if (failed) R.string.recommended_model_card_verify_again
        else R.string.recommended_model_card_verify_local
    )
    McaButton(style = McaButtonStyle.Outlined,
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.weight(1f),
        shape = RoundedCornerShape(999.dp)
    ) {
        Icon(
            McaIcons.CheckCircle,
            contentDescription = null,
            modifier = Modifier.size(McaIconSize.S)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 推荐卡的呈现状态。
 *
 * 详细与紧凑两种视图共用这一份计算结果：安装/校验状态、可下载性、兼容提示和主操作决策都只有
 * 一个来源，紧凑视图不得另算一套。
 */
internal data class RecommendedCardState(
    val shortDescription: String,
    val specificationLine: String,
    val routeLabel: String,
    val capabilityLine: String,
    val imageSizeLine: String?,
    val hardwareLine: String,
    /** 档位对应的展示文案（整句拼接与紧凑卡片展示用）；它**不是**判据。 */
    val fitLabel: String,
    /** 设备内存匹配档位：稳定的判据来源，配色等分支只比较这个枚举。 */
    val fitLevel: DeviceFitLevel,
    val downloadSizeBytes: Long?,
    val runtimeCompatibilityLine: String?,
    val qnnCompatibilityLine: String?,
    val localStatusLine: String?,
    val localStatusVerified: Boolean,
    val localImageModel: LocalImageModelUiItem?,
    val localChatModel: ModelManifest?,
    val primaryAction: RecommendedCardPrimaryAction,
    val showVerifyDiagnostic: Boolean,
    val canDownload: Boolean,
    val downloadBlockReason: String?,
    val hasModelPage: Boolean
)

@Composable
internal fun rememberRecommendedCardState(
    model: ModelScopeRecommendedModel,
    localModels: List<ModelManifest>,
    localImageModels: List<LocalImageModelUiItem>,
    qairtVerifiedLocalModelIds: Set<String>,
    deviceTotalRamBytes: Long,
    deviceAvailableRamBytes: Long,
    deviceChipsetCode: String,
    deviceSupportedAbis: List<String>,
    deviceIsSnapdragon: Boolean
): RecommendedCardState {
    val hasModelPage = recommendationHasModelPage(model)
    // W9: eligibility and installed-model lookups scan device/list data. Cache them per real input
    // so a download-progress recomposition does not redo the scan for every visible card.
    val downloadAccess = remember(model, deviceChipsetCode, deviceIsSnapdragon, deviceSupportedAbis) {
        recommendationDownloadAccess(
            model,
            deviceChipsetCode,
            deviceIsSnapdragon,
            deviceSupportedAbis
        )
    }
    val fitLevel = deviceFitLevel(model, deviceTotalRamBytes, deviceAvailableRamBytes)
    val fitLabel = deviceFitLabel(fitLevel)
    val localImageModel = remember(model, localImageModels) {
        if (model.status == com.muyuchat.core.download.RecommendedModelStatus.IN_DEVELOPMENT) {
            null
        } else {
            localImageModels.firstOrNull { local ->
                local.recommendationId == model.id || local.id == model.imageEngineBundle?.id
            }
        }
    }
    val localChatModel = if (model.ggufShards.isEmpty()) remember(model, localModels) {
        recommendedLocalChatModel(model, localModels)
    } else androidx.compose.runtime.key(model, localModels) {
        androidx.compose.runtime.produceState<ModelManifest?>(null) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                recommendedLocalChatModel(model, localModels)
            }
        }.value
    }
    val installedChatBytes = if (model.ggufShards.isNotEmpty()) {
        model.ggufShards.sumOf { it.expectedSizeBytes ?: 0L } +
            (model.dflash2Draft?.expectedSizeBytes ?: 0L) +
            (model.ggufShardProjector?.expectedSizeBytes ?: 0L)
    } else 0L
    val localImageVerificationPassed = localImageModel != null && localImageModel.verificationStatus in setOf(
        "PASSED", "MNN_SMOKE_PASSED", "QNN_IMAGE_SMOKE_PASSED", "QNN_SMOKE_PASSED", "QNN_PIPELINE_PROBE_PASSED"
    )
    val localChatVerificationPassed = localChatModel != null && (
        localChatModel.runtime != ChatModelRuntime.GENIEX_QAIRT ||
            localChatModel.id in qairtVerifiedLocalModelIds
        )
    // 状态行文案在本 composable 顶层解析成完整句子；下面的 when 只做选择，不直接调 stringResource，
    // 也不在任何 remember/纯函数里拼接中文。
    val reverifyHint = stringResource(R.string.recommended_model_card_local_status_reverify_hint)
    val imageInstalledLine = if (localImageModel != null) {
        stringResource(
            R.string.recommended_model_card_local_status_installed,
            formatBytes(localImageModel.sizeBytes)
        )
    } else {
        null
    }
    val imageVerifyFailedLine = if (localImageModel != null &&
        localImageModel.verificationStatus == "FAILED"
    ) {
        stringResource(
            R.string.recommended_model_card_local_status_verify_failed,
            localImageModel.verificationMessage.ifBlank { reverifyHint }
        )
    } else {
        null
    }
    val chatInstalledLine = if (localChatModel != null) {
        stringResource(
            R.string.recommended_model_card_local_status_installed,
            formatBytes(installedChatBytes.takeIf { it > 0L } ?: localChatModel.sizeBytes)
        )
    } else {
        null
    }
    val chatQnnPendingLine = if (localChatModel != null &&
        localChatModel.runtime == ChatModelRuntime.GENIEX_QAIRT &&
        localChatModel.id !in qairtVerifiedLocalModelIds
    ) {
        stringResource(
            R.string.recommended_model_card_local_status_qnn_pending,
            formatBytes(installedChatBytes.takeIf { it > 0L } ?: localChatModel.sizeBytes)
        )
    } else {
        null
    }
    val localStatusLine: String? = when {
        localImageModel != null -> when {
            localImageVerificationPassed -> imageInstalledLine
            localImageModel.verificationStatus == "FAILED" -> imageVerifyFailedLine
            else -> imageInstalledLine
        }
        localChatModel != null -> chatQnnPendingLine ?: chatInstalledLine
        else -> null
    }
    // 主操作只由"是否已安装"决定（决策函数刻意不含验证参数）；验证状态只决定次级诊断按钮。
    return RecommendedCardState(
        shortDescription = model.recommendationShortDescription(),
        specificationLine = recommendationSpecificationLine(model),
        routeLabel = recommendedRouteLabelText(model),
        capabilityLine = recommendationCapabilityLine(model),
        imageSizeLine = recommendationImageSizeLine(model),
        hardwareLine = recommendationHardwareLine(model, fitLabel),
        fitLabel = fitLabel,
        fitLevel = fitLevel,
        downloadSizeBytes = recommendationDownloadSizeBytes(model),
        runtimeCompatibilityLine = recommendationRuntimeCompatibilityLine(model, deviceSupportedAbis),
        qnnCompatibilityLine = recommendationQnnCompatibilityLine(model, deviceChipsetCode),
        localStatusLine = localStatusLine,
        localStatusVerified = localImageVerificationPassed || localChatVerificationPassed,
        localImageModel = localImageModel,
        localChatModel = localChatModel,
        primaryAction = recommendedCardPrimaryAction(
            hasLocalImageModel = localImageModel != null,
            hasLocalChatModel = localChatModel != null
        ),
        showVerifyDiagnostic = recommendedCardShowsVerifyDiagnostic(
            hasLocalImageModel = localImageModel != null,
            hasLocalChatModel = localChatModel != null,
            imageVerificationPassed = localImageVerificationPassed,
            chatVerificationPassed = localChatVerificationPassed
        ),
        canDownload = downloadAccess.canDownload,
        downloadBlockReason = model.downloadBlockReason,
        hasModelPage = hasModelPage
    )
}

@Composable
internal fun RecommendedModelCard(
    model: ModelScopeRecommendedModel,
    localModels: List<ModelManifest> = emptyList(),
    localImageModels: List<LocalImageModelUiItem> = emptyList(),
    qairtVerifiedLocalModelIds: Set<String> = emptySet(),
    deviceTotalRamBytes: Long,
    deviceAvailableRamBytes: Long,
    deviceChipsetCode: String,
    deviceSupportedAbis: List<String> = emptyList(),
    deviceIsSnapdragon: Boolean = false,
    enabled: Boolean,
    onShowFiles: () -> Unit,
    onDownload: () -> Unit,
    onOpenPage: () -> Unit,
    onOpenExternalPage: (String) -> Unit = {},
    onOpenInAppUrl: (String) -> Unit = onOpenExternalPage,
    siblingModels: List<ModelScopeRecommendedModel> = emptyList(),
    onShowFilesForModel: (ModelScopeRecommendedModel) -> Unit = { onShowFiles() },
    onDownloadModel: (ModelScopeRecommendedModel) -> Unit = { onDownload() },
    onOpenLocalModel: (String) -> Unit = {},
    onVerifyLocalModel: (String) -> Unit = {},
    onImportLocalImageModel: () -> Unit = {},
    onLoadLocalChatModel: (ModelManifest) -> Unit = {},
    onVerifyLocalChatModel: (ModelManifest) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val state = rememberRecommendedCardState(
        model = model,
        localModels = localModels,
        localImageModels = localImageModels,
        qairtVerifiedLocalModelIds = qairtVerifiedLocalModelIds,
        deviceTotalRamBytes = deviceTotalRamBytes,
        deviceAvailableRamBytes = deviceAvailableRamBytes,
        deviceChipsetCode = deviceChipsetCode,
        deviceSupportedAbis = deviceSupportedAbis,
        deviceIsSnapdragon = deviceIsSnapdragon
    )
    var detailsExpanded by rememberSaveable(model.id) { mutableStateOf(false) }
    var introVisible by rememberSaveable(model.id) { mutableStateOf(false) }
    val detailsToggleLabel = stringResource(
        if (detailsExpanded) R.string.recommended_model_card_collapse_details
        else R.string.recommended_model_card_expand_details
    )
    // 配色只看稳定的档位枚举；fitLabel 只是展示文案，不参与任何判定。
    val fitColor = if (state.fitLevel == DeviceFitLevel.BELOW_RECOMMENDATION) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    CardBox(modifier = modifier) {
        Text(model.title, fontWeight = FontWeight.Bold, modifier = Modifier.fillMaxWidth())
        if (model.status == com.muyuchat.core.download.RecommendedModelStatus.IN_DEVELOPMENT) {
            Text(
                stringResource(R.string.recommended_model_card_status_in_development),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }
        Text(
            state.shortDescription,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            state.specificationLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            stringResource(R.string.recommended_model_card_backend_line, state.routeLabel),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        state.runtimeCompatibilityLine?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        state.qnnCompatibilityLine?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            stringResource(R.string.recommended_model_card_capability_line, state.capabilityLine),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        state.imageSizeLine?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                // 展开态必须能读全 21 组尺寸长文，折叠态仍保持 3 行
                maxLines = if (detailsExpanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            state.hardwareLine,
            style = MaterialTheme.typography.bodySmall,
            color = fitColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            recommendationDownloadSizeLine(model, state.downloadSizeBytes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        RecommendedCardInstallStatus(state)
        RecommendedCardBlockLine(state)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            McaButton(style = McaButtonStyle.Text, onClick = { detailsExpanded = !detailsExpanded }) {
                Text(detailsToggleLabel)
            }
            RecommendedModelIntroButton(onClick = { introVisible = true })
        }
        AnimatedVisibility(
            visible = detailsExpanded,
            enter = fadeIn(animationSpec = McaMotion.fade()) +
                expandVertically(animationSpec = McaMotion.sizeChangePx),
            exit = fadeOut(animationSpec = McaMotion.fade()) +
                shrinkVertically(animationSpec = McaMotion.sizeChangePx)
        ) {
            Text(model.description, style = MaterialTheme.typography.bodySmall)
        }
        RecommendedCardActionRow(
            state = state,
            enabled = enabled,
            onShowFiles = onShowFiles,
            onDownload = onDownload,
            onOpenPage = onOpenPage,
            onOpenLocalModel = onOpenLocalModel,
            onVerifyLocalModel = onVerifyLocalModel,
            onLoadLocalChatModel = onLoadLocalChatModel,
            onVerifyLocalChatModel = onVerifyLocalChatModel,
            onImportLocalImageModel = onImportLocalImageModel,
            manualImportRequired = model.manualImportRequired
        )
    }
    if (introVisible) {
        RecommendedModelIntroSheetHost(
            model = model,
            siblingModels = siblingModels,
            localModels = localModels,
            localImageModels = localImageModels,
            qairtVerifiedLocalModelIds = qairtVerifiedLocalModelIds,
            deviceTotalRamBytes = deviceTotalRamBytes,
            deviceAvailableRamBytes = deviceAvailableRamBytes,
            deviceChipsetCode = deviceChipsetCode,
            deviceSupportedAbis = deviceSupportedAbis,
            deviceIsSnapdragon = deviceIsSnapdragon,
            enabled = enabled,
            onOpenInAppUrl = onOpenInAppUrl,
            onShowFiles = onShowFilesForModel,
            onDownload = onDownloadModel,
            onOpenLocalModel = onOpenLocalModel,
            onLoadLocalChatModel = onLoadLocalChatModel,
            onImportLocalImageModel = onImportLocalImageModel,
            onDismiss = { introVisible = false }
        )
    }
}

/** 打开只读的模型介绍；它只切换本地弹窗状态，不触发下载、加载或准入判断。 */
@Composable
internal fun RecommendedModelIntroButton(onClick: () -> Unit) {
    val introLabel = stringResource(R.string.model_intro_open)
    McaButton(style = McaButtonStyle.Text, onClick = onClick) {
        Icon(
            McaIcons.Info,
            contentDescription = null,
            modifier = Modifier.size(McaIconSize.S)
        )
        Spacer(Modifier.width(4.dp))
        Text(introLabel)
    }
}

/** 已安装/校验状态行。详细与紧凑共用，状态语义只有一处。 */
@Composable
internal fun RecommendedCardInstallStatus(state: RecommendedCardState) {
    state.localStatusLine?.let {
        Text(
            it,
            style = MaterialTheme.typography.bodySmall,
            color = if (state.localStatusVerified) {
                MaterialTheme.colorScheme.primary
            } else MaterialTheme.colorScheme.secondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 明确写出“当前没有可下载文件”，不隐藏该行，也不改变任何入口。 */
@Composable
internal fun RecommendedCardBlockLine(state: RecommendedCardState) {
    if (!state.canDownload) {
        Text(
            recommendationDownloadBlockLine(state.downloadBlockReason),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * 主操作 + 文件 + 打开页面 + 次级诊断。
 *
 * 详细与紧凑视图共用同一组事件和同一主操作决策：紧凑视图不得隐藏重要入口或把主操作降级。
 */
@Composable
internal fun RecommendedCardActionRow(
    state: RecommendedCardState,
    enabled: Boolean,
    onShowFiles: () -> Unit,
    onDownload: () -> Unit,
    onOpenPage: () -> Unit,
    onOpenLocalModel: (String) -> Unit,
    onVerifyLocalModel: (String) -> Unit,
    onLoadLocalChatModel: (ModelManifest) -> Unit,
    onVerifyLocalChatModel: (ModelManifest) -> Unit,
    onImportLocalImageModel: () -> Unit = {},
    manualImportRequired: Boolean = false
) {
    // 操作行文案全部在 composable 顶层解析；onClick 等事件 lambda 里不再出现中文字面量。
    val openLocalModelLabel = stringResource(R.string.recommended_model_card_open_local_model)
    val importLocalPackageLabel = stringResource(R.string.recommended_model_card_import_local_package)
    val filesLabel = stringResource(R.string.recommended_model_card_files)
    val openPageLabel = stringResource(R.string.recommended_model_card_open_page)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.localImageModel != null &&
            state.primaryAction == RecommendedCardPrimaryAction.OPEN_LOCAL_IMAGE
        ) {
            // 主操作**始终**是打开/加载：验证记录只作提示与诊断，不得把主按钮替换成"校验"，
            // 否则未知设备/未验证状态就阻断了加载路径（违反通用设备准入）。
            McaButton(style = McaButtonStyle.Outlined,
                onClick = { onOpenLocalModel(state.localImageModel.id) },
                enabled = enabled,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(999.dp)
            ) {
                Icon(
                    McaIcons.Image,
                    contentDescription = null,
                    modifier = Modifier.size(McaIconSize.S)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    openLocalModelLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (state.showVerifyDiagnostic) {
                VerifyLocalModelButton(
                    failed = state.localImageModel.verificationStatus == "FAILED",
                    enabled = enabled,
                    onClick = { onVerifyLocalModel(state.localImageModel.id) }
                )
            }
        } else if (state.localChatModel != null &&
            state.primaryAction == RecommendedCardPrimaryAction.LOAD_LOCAL_CHAT
        ) {
            // 同上：加载不被验证状态阻断；诊断失败后仍可走通用兼容路径，由真实 native 加载决定结果。
            McaButton(style = McaButtonStyle.Outlined,
                onClick = { onLoadLocalChatModel(state.localChatModel) },
                enabled = enabled,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(999.dp)
            ) {
                Icon(
                    McaIcons.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(McaIconSize.S)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    openLocalModelLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (state.showVerifyDiagnostic) {
                VerifyLocalModelButton(
                    failed = false,
                    enabled = enabled,
                    onClick = { onVerifyLocalChatModel(state.localChatModel) }
                )
            }
        } else if (manualImportRequired) {
            McaButton(style = McaButtonStyle.Primary,
                onClick = onImportLocalImageModel,
                enabled = enabled,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(999.dp)
            ) {
                Icon(McaIcons.UploadFile, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                Spacer(Modifier.width(6.dp))
                Text(importLocalPackageLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else {
            McaButton(style = McaButtonStyle.Primary,
                onClick = onDownload,
                enabled = enabled && state.canDownload,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(999.dp)
            ) {
                Icon(McaIcons.Download, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                Spacer(Modifier.width(6.dp))
                Text(
                    recommendationDownloadCtaLabel(canDownload = state.canDownload)
                )
            }
        }
        McaButton(style = McaButtonStyle.Outlined, onClick = onShowFiles, enabled = enabled && state.canDownload, modifier = Modifier.weight(1f), shape = RoundedCornerShape(999.dp)) {
            Text(filesLabel)
        }
        McaIconButton(
            contentDescription = openPageLabel,
            onClick = onOpenPage,
            enabled = state.hasModelPage,
            glyphSize = McaIconSize.L,
        ) {
            Icon(McaIcons.OpenInBrowser, contentDescription = null)
        }
    }
}

/**
 * 推荐卡片的运行路线身份。
 *
 * 只由目录里的类型化字段推导（加速器枚举、bundle 是否存在、runtime 枚举），不解析也不比较任何
 * 展示文案，因此在任何语言下都成立。UI 只按它在 Compose 层取文案；任何分支都必须比较这个枚举，
 * 不得比较本地化标签。
 */
internal enum class RecommendedRouteKind {
    DIMENSITY_NPU,
    IMAGE_ENGINE_BUNDLE,
    MNN_BUNDLE,
    VISION_BUNDLE,
    LITERT_LM,
    GENIEX_LLAMA_CPP,
    GGUF,
    CHAT_RUNTIME
}

/** 由类型化元数据推导路线身份；判定顺序与既有路线标签完全一致。 */
internal fun recommendedRouteKind(model: ModelScopeRecommendedModel): RecommendedRouteKind = when {
    model.plannedImageAccelerator ==
        com.muyuchat.core.download.ImageEngineAccelerator.MEDIATEK_NPU ->
        RecommendedRouteKind.DIMENSITY_NPU
    model.imageEngineBundle != null -> RecommendedRouteKind.IMAGE_ENGINE_BUNDLE
    model.mnnModelBundle != null -> RecommendedRouteKind.MNN_BUNDLE
    model.visionModelBundle != null -> RecommendedRouteKind.VISION_BUNDLE
    model.chatRuntime == com.muyuchat.core.download.RecommendedChatRuntime.LITERT_LM ->
        RecommendedRouteKind.LITERT_LM
    model.chatRuntime == com.muyuchat.core.download.RecommendedChatRuntime.GENIEX_LLAMA_CPP ->
        RecommendedRouteKind.GENIEX_LLAMA_CPP
    model.chatRuntime == com.muyuchat.core.download.RecommendedChatRuntime.GGUF ->
        RecommendedRouteKind.GGUF
    else -> RecommendedRouteKind.CHAT_RUNTIME
}

/**
 * 默认语言下的路线标签文本。
 *
 * 这是**展示文本**，只服务没有 Compose 作用域的既有调用方与单元测试契约；卡片一律改用
 * [recommendedRouteLabelText] 按 [RecommendedRouteKind] 取资源。它不是判据，也不是跨文件共享的
 * 判定令牌：任何分支都必须比较 [RecommendedRouteKind]。
 */
internal fun recommendedRouteLabel(model: ModelScopeRecommendedModel): String =
    defaultLocaleRouteLabel(model, recommendedRouteKind(model))

/** 各路线身份的默认语言标签；技术名/运行时名原样保留，唯一需要资源文案的是「天玑 NPU」。 */
private fun defaultLocaleRouteLabel(
    model: ModelScopeRecommendedModel,
    kind: RecommendedRouteKind
): String = when (kind) {
    RecommendedRouteKind.DIMENSITY_NPU -> "天玑 NPU"
    RecommendedRouteKind.IMAGE_ENGINE_BUNDLE -> model.imageEngineBundle?.runtimeSummary.orEmpty()
    RecommendedRouteKind.MNN_BUNDLE -> "MNN · CPU / OpenCL GPU"
    RecommendedRouteKind.VISION_BUNDLE -> model.visionModelBundle?.runtimeSummary.orEmpty()
    RecommendedRouteKind.LITERT_LM -> "LiteRT-LM · ${model.computeBackend.label}"
    RecommendedRouteKind.GENIEX_LLAMA_CPP -> "GenieX QNN · HTP0 / HYBRID"
    RecommendedRouteKind.GGUF -> when (model.id) {
        "minicpm5_lco_hybrid" -> "llama.cpp · OpenCL + Hexagon / CPU"
        "minicpm5_lco_npu_dspark" -> "llama.cpp · Hexagon + DSpark / CPU"
        else -> if (model.dflash2Draft != null) "llama.cpp · Hexagon / CPU" else "llama.cpp · CPU"
    }
    RecommendedRouteKind.CHAT_RUNTIME -> model.chatRuntime.label
}

/**
 * 推荐卡片里的后端路线标签。
 *
 * 卡片只按 [RecommendedRouteKind] 决定要不要换成资源文案：唯一含中文品牌名的「天玑 NPU」走
 * `R.string.recommended_model_card_route_dimensity_npu`，其余路线是技术名，原样展示。分支由枚举
 * 承担，不再依赖任何本地化文案的比较。
 */
@Composable
private fun recommendedRouteLabelText(model: ModelScopeRecommendedModel): String =
    when (val kind = recommendedRouteKind(model)) {
        RecommendedRouteKind.DIMENSITY_NPU ->
            stringResource(R.string.recommended_model_card_route_dimensity_npu)
        else -> defaultLocaleRouteLabel(model, kind)
    }

internal fun recommendationHasModelPage(model: ModelScopeRecommendedModel): Boolean =
    !model.repoId.startsWith("pending/", ignoreCase = true)

/**
 * 设备内存匹配档位。
 *
 * 稳定的机器可读信号：告警配色之类分支只比较它，绝不比较本地化文案。展示文案由
 * [deviceFitLabel] 从档位渲染，档位本身与任何语言无关。
 */
internal enum class DeviceFitLevel {
    /** 设备总内存未识别。 */
    RAM_UNKNOWN,
    /** 达到模型建议内存，且当前空闲内存充足。 */
    MEETS_RECOMMENDATION,
    /** 总内存达到建议值，但当前空闲内存偏少。 */
    LOW_AVAILABLE_RAM,
    /** 低于模型建议内存。 */
    BELOW_RECOMMENDATION
}

/** 由设备内存与目录建议内存推导 [DeviceFitLevel]；纯函数，不产生也不比较任何文案。 */
internal fun deviceFitLevel(
    model: ModelScopeRecommendedModel,
    totalRamBytes: Long,
    availableRamBytes: Long
): DeviceFitLevel {
    val ramGb = totalRamGb(totalRamBytes)
    val availableGb = totalRamGb(availableRamBytes)
    return when {
        ramGb <= 0.0 -> DeviceFitLevel.RAM_UNKNOWN
        model.minRamGb <= ramGb && availableGb >= 1.5 -> DeviceFitLevel.MEETS_RECOMMENDATION
        model.minRamGb <= ramGb -> DeviceFitLevel.LOW_AVAILABLE_RAM
        else -> DeviceFitLevel.BELOW_RECOMMENDATION
    }
}

/**
 * 档位对应的默认语言展示文案。
 *
 * 只作为 [recommendationHardwareLine] 的整句片段和紧凑卡片的展示输入；这两个消费者都在本分片
 * 写集之外，文案资源化要随它们一起做。它**不是**判据：判档位一律比较 [DeviceFitLevel]。
 */
private fun deviceFitLabel(level: DeviceFitLevel): String = when (level) {
    DeviceFitLevel.RAM_UNKNOWN -> "按设备内存选择"
    DeviceFitLevel.MEETS_RECOMMENDATION -> "达到建议内存"
    DeviceFitLevel.LOW_AVAILABLE_RAM -> "当前空闲内存较少"
    DeviceFitLevel.BELOW_RECOMMENDATION -> "低于建议内存"
}
