package com.muyuchat.feature.settings

import com.muyuchat.core.designsystem.*

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.muyuchat.core.telemetry.SystemLoadReader
import com.muyuchat.core.telemetry.SystemLoadSnapshot
import com.muyuchat.feature.settings.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun RuntimeScreen(
    state: SettingsUiState,
    modifier: Modifier = Modifier,
    speechModels: SettingsSpeechModelsUiState? = null,
    onSpeechDownload: (String) -> Unit = {},
    onSpeechDelete: (String) -> Unit = {},
    /** 档位切换（FAST/ACCURATE）的意图；id 是宿主持有的稳定标识，本模块不解析。 */
    onSpeechTierSelect: (String) -> Unit = {},
    /** 识别语言切换意图；id 是宿主持有的稳定标识（`auto`/`zh`/`en`），本模块不解析、不持久化。 */
    onSpeechLanguageSelect: (String) -> Unit = {},
    /** 音色切换意图；id 是宿主持有的稳定标识（Kokoro sid），本模块不解析、不持久化。 */
    onSpeechVoiceSelect: (String) -> Unit = {},
    /** 用生产朗读端口试听当前音色；按钮只在宿主的投影开启时出现。 */
    onSpeechVoicePreview: () -> Unit = {},
    /**
     * The independent cloud-speech settings entry (`null` = host not wired): the row only appears
     * when the host supplies it, so an unwired host / preview / golden capture renders this page
     * exactly as before.
     */
    cloudSpeechEntry: SettingsCloudSpeechEntryUiState? = null,
    /** Opens the dedicated cloud-speech page owned by [SettingsHubScreen]. */
    onOpenCloudSpeech: () -> Unit = {},
    offlineTranslationStatus: String = "",
    /**
     * The publisher's classification of [offlineTranslationStatus].
     *
     * W9-1/i18n: the card used to derive its error colour and its "retry" affordance by scanning the
     * status sentence for Chinese failure keywords. That bound behaviour to the display language, so
     * the classification is now part of the published state and this parameter carries it.
     */
    offlineTranslationStatusKind: OfflineTranslationStatusKind = OfflineTranslationStatusKind.NEUTRAL,
    offlineTranslationInstalled: Boolean = false,
    offlineTranslationInstalling: Boolean = false,
    offlineTranslationDownloading: Boolean = false,
    offlineTranslationDownloadProgress: Float? = null,
    onImportOfflineTranslation: () -> Unit = {},
    onCancelOfflineTranslationImport: () -> Unit = {},
    onDownloadOfflineTranslation: () -> Unit = {},
    onCancelOfflineTranslationDownload: () -> Unit = {},

    modelStorage: SettingsModelStorageUiState? = null,
    onRelocateModelStorageToExternal: () -> Unit = {},
    onRelocateModelStorageToInternal: () -> Unit = {},
    onRequestAllFilesAccess: () -> Unit = {},

    imageSafetyFilter: SettingsImageSafetyUiState? = null,
    onImageSafetyEnabledChange: (Boolean) -> Unit = {},
    onImageSafetyThresholdChange: (Float) -> Unit = {},
    onImageSafetyActionModeChange: (Boolean) -> Unit = {},
    onImportImageSafetyModel: () -> Unit = {},
    onDownloadImageSafetyModel: () -> Unit = {},

    /** Row-level reveal channel owned by the settings host; null keeps the page unchanged. */
    reveal: SettingsRevealState? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // i18n: a default parameter value is evaluated outside this composable's scope, so the parameter
    // defaults to an empty string and its placeholder copy is resolved here, in composition.
    val resolvedOfflineTranslationStatus =
        if (offlineTranslationStatus.isBlank()) {
            stringResource(R.string.settings_runtime_screen_not_installed)
        } else {
            offlineTranslationStatus
        }
    // i18n: the stats projection and the three `remember`-built card texts below are plain,
    // non-composable code, so every visible literal they render is resolved here, in composition,
    // and handed down. Only the wording lives in `strings_sett_settings_runtime_screen.xml`; the
    // layout, formatting order and number formatting stay exactly as they were.
    val nativeStatsLabels = RuntimeNativeStatsLabels(
        vision = stringResource(R.string.settings_runtime_screen_component_vision),
        audio = stringResource(R.string.settings_runtime_screen_component_audio),
        componentLine = stringResource(R.string.settings_runtime_screen_component_line),
        sdkModelDefault = stringResource(R.string.settings_runtime_screen_component_sdk_model_default),
        notSubmitted = stringResource(R.string.settings_runtime_screen_component_not_submitted),
        unknown = stringResource(R.string.settings_runtime_screen_unknown)
    )
    val modelNotLoaded = stringResource(R.string.settings_runtime_screen_model_not_loaded)
    val modelLoadedPrefix = stringResource(R.string.settings_runtime_screen_model_loaded_prefix)
    val modelLoadHint = stringResource(R.string.settings_runtime_screen_model_load_hint)
    val performancePrimaryFormat = stringResource(R.string.settings_runtime_screen_performance_primary)
    val performanceSecondaryFormat = stringResource(R.string.settings_runtime_screen_performance_secondary)
    val memorySecondaryFormat = stringResource(R.string.settings_runtime_screen_memory_secondary)
    val diagnosticTitle = stringResource(R.string.settings_runtime_screen_diagnostic_title)
    val diagnosticTitleRecentIssue = stringResource(R.string.settings_runtime_screen_diagnostic_title_recent_issue)
    val diagnosticPrimaryOk = stringResource(R.string.settings_runtime_screen_diagnostic_primary_ok)
    val diagnosticSecondaryOk = stringResource(R.string.settings_runtime_screen_diagnostic_secondary_ok)
    val diagnosticSecondaryError = stringResource(R.string.settings_runtime_screen_diagnostic_secondary_error)
    // i18n: the friendly error sentences live in `strings_sett_settings_support.xml`; the stats
    // projection below is a plain `remember { }` block, not a composable scope, so the resolved copy
    // is handed down and the card only switches on the structured RuntimeFailureKind.
    val failureCopy = RuntimeFailureCopy(
        noBackendLoaded = stringResource(R.string.settings_support_error_no_backend_loaded),
        connectionAborted = stringResource(R.string.settings_support_error_connection_aborted),
        outOfMemory = stringResource(R.string.settings_support_error_out_of_memory),
        notGguf = stringResource(R.string.settings_support_error_not_gguf)
    )
    val unavailable = stringResource(R.string.settings_runtime_screen_unavailable)
    val npuExecutedNoPublicUtilization = stringResource(
        R.string.settings_runtime_screen_npu_executed_no_public_utilization
    )
    // P08/W9-1: the native stats JSON is parsed once per distinct full value. The previous
    // composition-time JSONObject(...) ran on every system-load tick (1 Hz) and on every
    // download-progress recomposition, which is exactly the parse-on-recompose cost this slice
    // removes. The key is the complete JSON value, never the loaded model id.
    //
    // i18n: `nativeStatsLabels` is a data class, so it compares by value and does not defeat this
    // memoisation; the JSON is still parsed once per distinct stats value, not per recomposition.
    val nativeStats = remember(state.nativeStatsJson, nativeStatsLabels) {
        runtimeNativeStatsPresentation(state.nativeStatsJson, nativeStatsLabels)
    }
    // W9-1/i18n: this used to be a keyword scan over the status sentence, which meant the card's
    // error colour and retry label depended on the language the sentence was written in. The
    // publisher now classifies each status it publishes, so the two decisions read that value.
    val offlineTranslationNeedsAttention =
        offlineTranslationStatusKind != OfflineTranslationStatusKind.NEUTRAL
    val offlineTranslationDownloadFailed =
        offlineTranslationStatusKind == OfflineTranslationStatusKind.DOWNLOAD_FAILED
    var systemLoad by remember { mutableStateOf(SystemLoadSnapshot()) }
    LaunchedEffect(lifecycleOwner) {
        val reader = SystemLoadReader(context.applicationContext)
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                systemLoad = withContext(Dispatchers.IO) { reader.read() }
                delay(1000L)
            }
        }
    }
    val revealListState = rememberLazyListState()
    RevealScrollEffect(state = revealListState, reveal = reveal, order = SettingsRevealOrder.runtime)
    LazyColumn(
        state = revealListState,
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .mcaTopScrollEdgeFade(scrolled = revealListState.canScrollBackward, fadeHeight = 16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val compactCardPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
        val compactCardSpacing = 8.dp
        item {
            RuntimeSectionEyebrow(
                title = stringResource(R.string.settings_runtime_screen_title),
                online = state.stats.loaded
            )
        }
        item {
            val modelLoaded = state.stats.loaded
            val modelText = remember(
                state.stats.modelPath,
                modelLoaded,
                nativeStats,
                modelNotLoaded,
                modelLoadedPrefix,
                modelLoadHint
            ) {
                RuntimeModelText(
                    name = state.stats.modelPath
                        ?.substringAfterLast('/')
                        ?.substringAfterLast('\\')
                        ?.takeIf { it.isNotBlank() }
                        ?: modelNotLoaded,
                    details = if (modelLoaded) {
                        modelLoadedPrefix + nativeStats.componentSummary
                    } else {
                        modelLoadHint
                    }
                )
            }
            val modelBadgeText = if (modelLoaded) {
                modelLoadedPrefix.trimEnd('。', '.', ' ')
            } else {
                modelNotLoaded
            }
            RuntimeSurfaceCard(
                modifier = Modifier.settingsRevealSpot("runtime.model", reveal),
                contentPadding = compactCardPadding,
                verticalSpacing = compactCardSpacing
            ) {
                RuntimeCardHeader(
                    icon = McaIcons.Psychology,
                    title = stringResource(R.string.settings_runtime_screen_model_title),
                    tone = if (modelLoaded) RuntimeTone.ONLINE else RuntimeTone.ACCENT,
                    badgeText = modelBadgeText,
                    badgeTone = if (modelLoaded) RuntimeTone.ONLINE else RuntimeTone.NEUTRAL
                )
                Text(
                    text = modelText.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = if (modelLoaded) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                Text(
                    text = modelText.details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item {
            val performanceText = remember(
                state.stats,
                performancePrimaryFormat,
                performanceSecondaryFormat
            ) {
                RuntimePerformanceText(
                    primary = performancePrimaryFormat.format(
                        state.stats.ttftMs,
                        "%.2f".format(state.stats.decodeTps)
                    ),
                    secondary = performanceSecondaryFormat.format(
                        state.stats.completionTokens,
                        state.stats.promptTokens
                    )
                )
            }
            RuntimeSurfaceCard(
                modifier = Modifier.settingsRevealSpot("runtime.performance", reveal),
                contentPadding = compactCardPadding,
                verticalSpacing = compactCardSpacing
            ) {
                RuntimeCardHeader(
                    icon = McaIcons.Bolt,
                    title = stringResource(R.string.settings_runtime_screen_performance_title)
                )
                Text(
                    text = performanceText.primary,
                    style = MaterialTheme.typography.titleSmall.mcaTabularNumbers(),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = performanceText.secondary,
                    style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item {
            val memoryText = remember(state.stats, memorySecondaryFormat) {
                val rssKb = state.stats.processRssKb.takeIf { it > 0L }
                val usedKb = rssKb ?: state.stats.nativePssKb
                val denominatorKb = state.stats.modelMemoryBudgetKb.takeIf { it > 0L }
                    ?: (usedKb + state.stats.availMemKb).takeIf { it > 0L }
                val ratio = if (denominatorKb != null && usedKb > 0L) {
                    (usedKb.toFloat() / denominatorKb.toFloat()).coerceIn(0f, 1f)
                } else {
                    null
                }
                RuntimeMemoryText(
                    // i18n: no translatable wording here — only the RSS/PSS metric names and the
                    // values `formatKb` already formats; product abbreviations stay untranslated
                    // by the values-en convention, so this template is intentionally not a resource.
                    primary = "RSS ${formatKb(usedKb)} · PSS ${formatKb(state.stats.nativePssKb)}",
                    secondary = memorySecondaryFormat.format(
                        formatKb(state.stats.nativeHeapKb),
                        formatKb(state.stats.javaHeapKb),
                        formatKb(state.stats.availMemKb),
                        formatKb(state.stats.modelMemoryBudgetKb)
                    ),
                    budgetRatio = ratio
                )
            }
            RuntimeSurfaceCard(
                modifier = Modifier.settingsRevealSpot("runtime.memory", reveal),
                contentPadding = compactCardPadding,
                verticalSpacing = compactCardSpacing
            ) {
                RuntimeCardHeader(
                    icon = McaIcons.DonutLarge,
                    title = stringResource(R.string.settings_runtime_screen_memory_title)
                )
                Text(
                    text = memoryText.primary,
                    style = MaterialTheme.typography.titleSmall.mcaTabularNumbers(),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                memoryText.budgetRatio?.let { ratio ->
                    RuntimeMeterBar(
                        fraction = ratio,
                        alert = ratio >= 0.85f
                    )
                }
                Text(
                    text = memoryText.secondary,
                    style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item {
            val cpu = systemLoad.systemCpuPercent?.let { "$it%" } ?: unavailable
            val processCpu = systemLoad.processCpuPercent?.let { "$it%" } ?: unavailable
            val memory = if (systemLoad.memoryTotalBytes > 0L) {
                "${formatBytes(systemLoad.memoryUsedBytes)} / ${formatBytes(systemLoad.memoryTotalBytes)}"
            } else {
                unavailable
            }
            val gpu = systemLoad.gpuPercent?.let { "$it%" } ?: unavailable
            val npu = systemLoad.npuPercent?.let { "$it%" } ?:
                if (nativeStats.npuExecutionProven) npuExecutedNoPublicUtilization else unavailable
            val cpuFraction = systemLoad.systemCpuPercent?.let { (it / 100f).coerceIn(0f, 1f) }
            RuntimeSurfaceCard(
                modifier = Modifier.settingsRevealSpot("runtime.load", reveal),
                contentPadding = compactCardPadding,
                verticalSpacing = compactCardSpacing
            ) {
                RuntimeCardHeader(
                    icon = McaIcons.Speed,
                    title = stringResource(R.string.settings_runtime_screen_load_title)
                )
                Text(
                    text = stringResource(R.string.settings_runtime_screen_load_cpu_line, cpu, processCpu, memory),
                    style = MaterialTheme.typography.bodyMedium.mcaTabularNumbers(),
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (cpuFraction != null) {
                    RuntimeMeterBar(
                        fraction = cpuFraction,
                        alert = cpuFraction >= 0.85f
                    )
                }
                Text(
                    text = "GPU $gpu · NPU $npu",
                    style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item {
            val error = state.stats.lastError
            val hasIssue = !error.isNullOrBlank()
            val diagnosticText = remember(
                error,
                diagnosticTitle,
                diagnosticTitleRecentIssue,
                diagnosticPrimaryOk,
                diagnosticSecondaryOk,
                diagnosticSecondaryError,
                failureCopy
            ) {
                RuntimeDiagnosticText(
                    title = if (error.isNullOrBlank()) diagnosticTitle else diagnosticTitleRecentIssue,
                    primary = if (error.isNullOrBlank()) diagnosticPrimaryOk else friendlyError(error, failureCopy),
                    secondary = if (error.isNullOrBlank()) {
                        diagnosticSecondaryOk
                    } else {
                        diagnosticSecondaryError
                    }
                )
            }
            RuntimeSurfaceCard(
                modifier = Modifier.settingsRevealSpot("runtime.diagnostic", reveal),
                contentPadding = compactCardPadding,
                verticalSpacing = compactCardSpacing
            ) {
                RuntimeCardHeader(
                    icon = if (hasIssue) McaIcons.Warning else McaIcons.Shield,
                    title = diagnosticText.title,
                    tone = if (hasIssue) RuntimeTone.ERROR else RuntimeTone.ONLINE
                )
                Text(
                    text = diagnosticText.primary,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (hasIssue) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                )
                Text(
                    text = diagnosticText.secondary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item {
            val installedLabel = stringResource(R.string.settings_runtime_screen_installed)
            RuntimeSurfaceCard(
                modifier = Modifier.settingsRevealSpot("runtime.offline_translation", reveal),
                contentPadding = compactCardPadding,
                verticalSpacing = compactCardSpacing
            ) {
                RuntimeCardHeader(
                    icon = McaIcons.Translate,
                    title = stringResource(R.string.settings_runtime_screen_offline_translation_title),
                    tone = if (offlineTranslationNeedsAttention) {
                        RuntimeTone.ERROR
                    } else if (offlineTranslationInstalled) {
                        RuntimeTone.ONLINE
                    } else {
                        RuntimeTone.ACCENT
                    },
                    badgeText = if (offlineTranslationInstalled && !offlineTranslationDownloading) {
                        installedLabel
                    } else {
                        null
                    },
                    badgeTone = RuntimeTone.ONLINE
                )
                Text(
                    resolvedOfflineTranslationStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (offlineTranslationNeedsAttention) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                if (offlineTranslationDownloading) {
                    val progress = offlineTranslationDownloadProgress?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                    if (progress == null) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            strokeCap = StrokeCap.Round
                        )
                    } else {
                        RuntimeMeterBar(fraction = progress)
                        Text(
                            stringResource(
                                R.string.settings_runtime_screen_download_progress,
                                (progress * 100).toInt()
                            ),
                            style = MaterialTheme.typography.bodySmall.mcaTabularNumbers()
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (offlineTranslationDownloading || !offlineTranslationInstalled) {
                        McaButton(
                            style = McaButtonStyle.Primary,
                            onClick = if (offlineTranslationDownloading) onCancelOfflineTranslationDownload else onDownloadOfflineTranslation,
                            enabled = offlineTranslationDownloading || !offlineTranslationInstalling,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(if (offlineTranslationDownloading) McaIcons.Close else McaIcons.Download, contentDescription = null)
                            Text(
                                if (offlineTranslationDownloading) {
                                    stringResource(R.string.settings_runtime_screen_download_cancel)
                                } else if (offlineTranslationDownloadFailed) {
                                    stringResource(R.string.settings_runtime_screen_download_retry)
                                } else {
                                    stringResource(R.string.settings_runtime_screen_download)
                                },
                                modifier = Modifier.padding(start = 6.dp)
                            )
                        }
                    }
                    McaButton(
                        style = McaButtonStyle.Outlined,
                        onClick = if (offlineTranslationInstalling) onCancelOfflineTranslationImport else onImportOfflineTranslation,
                        enabled = !offlineTranslationDownloading,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(if (offlineTranslationInstalling) McaIcons.Close else McaIcons.FileOpen, contentDescription = null)
                        Text(
                            if (offlineTranslationInstalling) {
                                stringResource(R.string.settings_runtime_screen_import_cancel)
                            } else {
                                stringResource(R.string.settings_runtime_screen_import_local)
                            },
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            }
        }
        // 离线语音模型（ASR/TTS）与云端语音独立通道排在核心运行仪表之后，只在宿主接线后出现。
        if (speechModels != null) {
            item {
                SettingsSpeechModelsCard(
                    state = speechModels,
                    title = stringResource(R.string.settings_runtime_screen_speech_models_title),
                    emptyHint = stringResource(R.string.settings_runtime_screen_speech_models_empty),
                    downloadLabel = stringResource(R.string.settings_runtime_screen_download),
                    deleteLabel = stringResource(R.string.settings_runtime_screen_speech_models_delete),
                    busyLabel = stringResource(R.string.settings_runtime_screen_speech_models_busy),
                    onDownload = onSpeechDownload,
                    onDelete = onSpeechDelete,
                    onSelectTier = onSpeechTierSelect,
                    onSelectLanguage = onSpeechLanguageSelect,
                    onSelectVoice = onSpeechVoiceSelect,
                    onPreviewVoice = onSpeechVoicePreview
                )
            }
        }
        cloudSpeechEntry?.let { entry ->
            item {
                SettingsCloudSpeechEntryRow(
                    state = entry,
                    onClick = onOpenCloudSpeech
                )
            }
        }
        modelStorage?.let { storage ->
            item {
                SettingsRuntimeStorageCard(
                    state = storage,
                    onRelocateToExternal = onRelocateModelStorageToExternal,
                    onRelocateToInternal = onRelocateModelStorageToInternal,
                    onRequestAllFilesAccess = onRequestAllFilesAccess
                )
            }
        }
        imageSafetyFilter?.let { safety ->
            item {
                SettingsImageSafetyCard(
                    state = safety,
                    onEnabledChange = onImageSafetyEnabledChange,
                    onThresholdChange = onImageSafetyThresholdChange,
                    onActionModeChange = onImageSafetyActionModeChange,
                    onImportModel = onImportImageSafetyModel,
                    onDownloadModel = onDownloadImageSafetyModel
                )
            }
        }
    }
}

internal enum class RuntimeTone {
    ACCENT,
    ONLINE,
    ERROR,
    NEUTRAL
}

@Composable
internal fun runtimeToneColor(tone: RuntimeTone): Color {
    val dark = LocalMcaDarkTheme.current
    return when (tone) {
        RuntimeTone.ACCENT -> MaterialTheme.colorScheme.primary
        RuntimeTone.ONLINE -> if (dark) Color(0xFF81C995) else Color(0xFF188038)
        RuntimeTone.ERROR -> MaterialTheme.colorScheme.error
        RuntimeTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
internal fun RuntimeSurfaceCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    verticalSpacing: Dp = 10.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val dark = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val surfaceColor = if (softGlass) {
        if (dark) MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.78f)
        else MaterialTheme.colorScheme.surface.copy(alpha = 0.84f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val border = if (softGlass) {
        mcaGlassCardBorder()
    } else {
        McaHairline.stroke(alpha = if (dark) 0.76f else 0.58f)
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false),
        color = surfaceColor,
        shape = McaShape.Card,
        border = border,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(verticalSpacing),
            content = content
        )
    }
}

@Composable
internal fun RuntimeIconPlate(
    icon: ImageVector,
    tone: RuntimeTone = RuntimeTone.ACCENT,
    modifier: Modifier = Modifier
) {
    val dark = LocalMcaDarkTheme.current
    val tint = runtimeToneColor(tone)
    val plateShape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .size(34.dp)
            .clip(plateShape)
            .background(tint.copy(alpha = if (dark) 0.16f else 0.09f))
            .border(0.5.dp, tint.copy(alpha = 0.22f), plateShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
internal fun RuntimeStatusPill(
    label: String,
    tone: RuntimeTone,
    modifier: Modifier = Modifier
) {
    val color = runtimeToneColor(tone)
    val pillShape = RoundedCornerShape(percent = 50)
    Row(
        modifier = modifier
            .clip(pillShape)
            .background(color.copy(alpha = 0.10f))
            .border(0.5.dp, color.copy(alpha = 0.24f), pillShape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun RuntimeCardHeader(
    icon: ImageVector,
    title: String,
    tone: RuntimeTone = RuntimeTone.ACCENT,
    badgeText: String? = null,
    badgeTone: RuntimeTone = RuntimeTone.NEUTRAL,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RuntimeIconPlate(icon = icon, tone = tone)
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (!badgeText.isNullOrBlank()) {
            RuntimeStatusPill(label = badgeText, tone = badgeTone)
        }
    }
}

@Composable
private fun RuntimeSectionEyebrow(
    title: String,
    online: Boolean
) {
    val dotColor = runtimeToneColor(if (online) RuntimeTone.ONLINE else RuntimeTone.ACCENT)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun RuntimeMeterBar(
    fraction: Float,
    alert: Boolean = false
) {
    val dark = LocalMcaDarkTheme.current
    val clamped = fraction.coerceIn(0f, 1f)
    val trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (dark) 0.45f else 0.72f)
    val fillColor = if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(CircleShape)
            .background(trackColor)
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(fillColor)
            )
        }
    }
}

/** Presentation-only projection of the runtime stats cards; computed once per stats value. */
private class RuntimeModelText(val name: String, val details: String)

private class RuntimePerformanceText(val primary: String, val secondary: String)

private class RuntimeMemoryText(val primary: String, val secondary: String, val budgetRatio: Float?)

private class RuntimeDiagnosticText(val title: String, val primary: String, val secondary: String)

/**
 * W9-1/P08: parse the native runtime stats JSON once per distinct full value.
 *
 * This deliberately keys off the whole JSON string (not the loaded model id): the renderer can
 * publish new component backend selections without the model id changing. Runs outside composition
 * in a `remember`, so the 1 Hz system-load sampler and download-progress updates no longer trigger
 * a JSON parse.
 */
private class RuntimeNativeStatsPresentation(
    val componentSummary: String,
    val npuExecutionProven: Boolean
)

/**
 * i18n: copy for [runtimeNativeStatsPresentation].
 *
 * The projection helpers in this file are plain functions with no composition scope, so the caller
 * resolves each label with `stringResource` and passes this value down. It is a `data class` on
 * purpose: value equality keeps the JSON-parse memoisation above intact, so a freshly built
 * instance on each recomposition does not re-parse the stats JSON.
 */
private data class RuntimeNativeStatsLabels(
    val vision: String,
    val audio: String,
    val componentLine: String,
    val sdkModelDefault: String,
    val notSubmitted: String,
    val unknown: String
)

private fun runtimeNativeStatsPresentation(
    json: String,
    labels: RuntimeNativeStatsLabels
): RuntimeNativeStatsPresentation {
    val root = runCatching { JSONObject(json) }.getOrNull()
    val components = root?.optJSONObject("componentBackends")
    val componentSummary = buildString {
        // "LLM" is a product abbreviation and stays untranslated in both resource sets.
        for ((componentId, label) in listOf("llm" to "LLM", "vision" to labels.vision, "audio" to labels.audio)) {
            val component = components?.optJSONObject(componentId) ?: continue
            val selected = (component.opt("selected") as? String)
                ?.takeIf { it.isNotBlank() } ?: when (component.optString("selectionSource")) {
                "sdk_model_default" -> labels.sdkModelDefault
                "not_submitted" -> labels.notSubmitted
                else -> labels.unknown
            }
            val actual = (component.opt("actual") as? String)
                ?.takeIf { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) } ?: labels.unknown
            append('\n').append(labels.componentLine.format(label, selected, actual))
        }
    }
    return RuntimeNativeStatsPresentation(
        componentSummary = componentSummary,
        npuExecutionProven = root?.optBoolean("npuExecutionProven", false) ?: false
    )
}

private class AppUpdateStatusPresentation(
    val checking: Boolean,
    val downloading: Boolean,
    val verifying: Boolean,
    val readyToInstall: Boolean,
    val hasUpdate: Boolean,
    val statusLabel: String,
    val statusIsError: Boolean
)

/**
 * The update lifecycle as a closed set.
 *
 * `AppUpdateSettingsUiState.status` carries the update owner's ASCII status code (the wire name of
 * its own status enum, e.g. `READY_TO_INSTALL`), which is machine-readable and therefore locale
 * independent. This enum is the single place that code is parsed; every branch of the update card
 * switches on it, so the card never reads the human-readable message to decide what it may do.
 * [UNKNOWN] keeps an unseen code visible instead of silently degrading it to a known state.
 */
private enum class AppUpdatePhase {
    IDLE,
    CHECKING,
    UP_TO_DATE,
    AVAILABLE,
    DOWNLOADING,
    VERIFYING,
    READY_TO_INSTALL,
    ERROR,
    UNKNOWN
}

private fun appUpdatePhaseOf(status: String): AppUpdatePhase = when (status.trim().uppercase()) {
    "IDLE" -> AppUpdatePhase.IDLE
    "CHECKING" -> AppUpdatePhase.CHECKING
    "UP_TO_DATE" -> AppUpdatePhase.UP_TO_DATE
    "AVAILABLE" -> AppUpdatePhase.AVAILABLE
    "DOWNLOADING" -> AppUpdatePhase.DOWNLOADING
    "VERIFYING" -> AppUpdatePhase.VERIFYING
    "READY_TO_INSTALL", "READY" -> AppUpdatePhase.READY_TO_INSTALL
    "ERROR" -> AppUpdatePhase.ERROR
    else -> AppUpdatePhase.UNKNOWN
}

/**
 * W9-1: the update card used to re-scan the status/notes strings on every recomposition
 * (download progress can update several times per second). Map it once per status value instead.
 *
 * i18n: the visible status labels are resolved by the caller and passed in as [labels]; this
 * function itself is a plain function with no composition scope.
 */
private data class AppUpdateStatusLabels(
    val notChecked: String,
    val checking: String,
    val upToDate: String,
    val available: String,
    val downloading: String,
    val verifying: String,
    val readyToInstall: String,
    val failed: String
)

private fun appUpdateStatusPresentation(
    status: String,
    canDownload: Boolean,
    labels: AppUpdateStatusLabels
): AppUpdateStatusPresentation {
    // The decision input is the owner's status code, parsed once into [AppUpdatePhase]. Nothing
    // below inspects the message sentence, so the card behaves identically in every locale.
    val phase = appUpdatePhaseOf(status)
    val checking = phase == AppUpdatePhase.CHECKING
    val downloading = phase == AppUpdatePhase.DOWNLOADING
    val verifying = phase == AppUpdatePhase.VERIFYING
    val readyToInstall = phase == AppUpdatePhase.READY_TO_INSTALL
    val updateAvailable = phase == AppUpdatePhase.AVAILABLE
    val retryableDownload = canDownload && phase == AppUpdatePhase.ERROR
    return AppUpdateStatusPresentation(
        checking = checking,
        downloading = downloading,
        verifying = verifying,
        readyToInstall = readyToInstall,
        hasUpdate = (updateAvailable && canDownload) || retryableDownload || downloading || verifying || readyToInstall,
        statusLabel = when (phase) {
            AppUpdatePhase.IDLE -> labels.notChecked
            AppUpdatePhase.CHECKING -> labels.checking
            AppUpdatePhase.UP_TO_DATE -> labels.upToDate
            AppUpdatePhase.AVAILABLE -> labels.available
            AppUpdatePhase.DOWNLOADING -> labels.downloading
            AppUpdatePhase.VERIFYING -> labels.verifying
            AppUpdatePhase.READY_TO_INSTALL -> labels.readyToInstall
            AppUpdatePhase.ERROR -> labels.failed
            // An unrecognised code is shown verbatim rather than hidden or mislabelled.
            AppUpdatePhase.UNKNOWN -> status.ifBlank { labels.notChecked }
        },
        statusIsError = phase == AppUpdatePhase.ERROR
    )
}

@Composable
// G8: the update card is composed by the About page now; it stays in this file only because it shares
// the runtime status/formatting helpers, and it is `internal` so the sibling page can call it.
internal fun AppUpdateCard(
    state: AppUpdateSettingsUiState,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: () -> Unit,
    onInstallUpdate: () -> Unit,
    onOpenRelease: () -> Unit,
    onAutoCheckChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    // i18n: `appUpdateStatusPresentation` is a plain function, and the version placeholders are read
    // inside `ifBlank { }` lambdas, which are not composable either. Resolve both here, at the top of
    // the composable, and reuse them below. `AppUpdateStatusLabels` is a data class so its value
    // equality keeps the status mapping memoised per status value.
    val updateStatusLabels = AppUpdateStatusLabels(
        notChecked = stringResource(R.string.settings_runtime_screen_update_status_not_checked),
        checking = stringResource(R.string.settings_runtime_screen_update_status_checking),
        upToDate = stringResource(R.string.settings_runtime_screen_update_status_up_to_date),
        available = stringResource(R.string.settings_runtime_screen_update_status_available),
        downloading = stringResource(R.string.settings_runtime_screen_update_status_downloading),
        verifying = stringResource(R.string.settings_runtime_screen_update_status_verifying),
        readyToInstall = stringResource(R.string.settings_runtime_screen_update_status_ready),
        failed = stringResource(R.string.settings_runtime_screen_update_status_error)
    )
    val unknownVersion = stringResource(R.string.settings_runtime_screen_unknown)
    val latestNotChecked = stringResource(R.string.settings_runtime_screen_app_update_not_checked)
    val appUpdateTitle = stringResource(R.string.settings_runtime_screen_app_update_title)
    val presentation = remember(state.status, state.canDownload, updateStatusLabels) {
        appUpdateStatusPresentation(state.status, state.canDownload, updateStatusLabels)
    }
    val statusLabel = presentation.statusLabel
    val checking = presentation.checking
    val downloading = presentation.downloading
    val verifying = presentation.verifying
    val readyToInstall = presentation.readyToInstall
    val hasUpdate = presentation.hasUpdate
    val notes = remember(state.releaseNotes) {
        state.releaseNotes.trim().let { value ->
            if (value.length > 1200) value.take(1197).trimEnd() + "..." else value
        }
    }

    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        // Switch on the title row; at 2.0x font scale a vertically centred switch used to sit
        // on top of the two-line description.
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                RuntimeIconPlate(
                    icon = McaIcons.InstallMobile,
                    tone = if (presentation.statusIsError) {
                        RuntimeTone.ERROR
                    } else if (hasUpdate) {
                        RuntimeTone.ONLINE
                    } else {
                        RuntimeTone.ACCENT
                    }
                )
                Text(
                    appUpdateTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                McaSwitch(
                    checked = state.autoCheckEnabled,
                    onCheckedChange = onAutoCheckChanged,
                    contentDescription = appUpdateTitle
                )
            }
            Text(
                stringResource(R.string.settings_runtime_screen_app_update_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            InfoLine(
                label = stringResource(R.string.settings_runtime_screen_app_update_current_version),
                value = state.currentVersionName.ifBlank { unknownVersion },
            )
            InfoLine(
                label = stringResource(R.string.settings_runtime_screen_app_update_latest_version),
                value = state.latestVersionName ?: latestNotChecked,
            )
        }
        if (!state.latestTitle.isNullOrBlank()) {
            Text(state.latestTitle.orEmpty(), fontWeight = FontWeight.SemiBold)
        }
        Text(
            stringResource(R.string.settings_runtime_screen_app_update_status, statusLabel),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (state.lastCheckedText.isNotBlank()) {
            Text(
                stringResource(
                    R.string.settings_runtime_screen_app_update_last_checked,
                    state.lastCheckedText
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (state.apkSizeText.isNotBlank()) {
            Text(
                if (state.downloadTotalBytes > 0L && state.downloadedBytes > 0L) {
                    stringResource(
                        R.string.settings_runtime_screen_app_update_apk_downloading,
                        state.apkSizeText,
                        formatBytes(state.downloadedBytes),
                        formatBytes(state.downloadTotalBytes)
                    )
                } else {
                    stringResource(
                        R.string.settings_runtime_screen_app_update_apk_size,
                        state.apkSizeText
                    )
                },
                style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        state.message?.takeIf { it.isNotBlank() }?.let { message ->
            Text(
                message,
                style = MaterialTheme.typography.bodySmall,
                color = if (presentation.statusIsError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        if (notes.isNotBlank()) {
            ReleaseNotes(notes)
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            McaButton(
                style = McaButtonStyle.Primary,
                onClick = onCheckUpdate,
                enabled = !checking && !downloading && !verifying && !readyToInstall,
                modifier = Modifier.weight(1f)
            ) {
                // Same-size spinner while checking keeps button geometry and adds busy feedback.
                if (checking) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                } else {
                    Icon(McaIcons.Refresh, contentDescription = null)
                }
                Text(
                    stringResource(R.string.settings_runtime_screen_app_update_check),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            McaButton(
                style = if (hasUpdate) McaButtonStyle.Primary else McaButtonStyle.Outlined,
                onClick = onDownloadUpdate,
                enabled = hasUpdate && !checking && !downloading && !verifying && !readyToInstall,
                modifier = Modifier.weight(1f)
            ) {
                // Same-size spinner while downloading; the label and button size are unchanged.
                if (downloading) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                } else {
                    Icon(McaIcons.Download, contentDescription = null)
                }
                Text(
                    stringResource(R.string.settings_runtime_screen_app_update_download),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = onInstallUpdate,
                enabled = readyToInstall && !verifying,
                modifier = Modifier.weight(1f)
            ) {
                // Same-size spinner while verifying the downloaded update.
                if (verifying) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                } else {
                    Icon(McaIcons.InstallMobile, contentDescription = null)
                }
                Text(
                    stringResource(R.string.settings_runtime_screen_app_update_install),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = onOpenRelease,
                enabled = state.releaseUrl.isNotBlank(),
                modifier = Modifier.weight(1f)
            ) {
                Icon(McaIcons.OpenInNew, contentDescription = null)
                Text(
                    stringResource(R.string.settings_runtime_screen_app_update_open_release),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
    }
}

private enum class ReleaseNoteKind { HEADING, SECTION, BULLET, BODY }

private data class ReleaseNoteLine(val kind: ReleaseNoteKind, val text: String)

private val releaseNoteTableRule = Regex("^[|\\s:-]*-[|\\s:-]*$")

/**
 * GitHub release bodies arrive as Markdown. Rendering the raw text (`#`, `##`, `-`, `| a | b |`)
 * in the update card reads as broken copy, so flatten the subset the project actually writes:
 * headings become section labels, bullets stay bullets, hard-wrapped body lines merge into one
 * paragraph and pipe tables become label/value lines. The version heading is dropped because the
 * card already shows the version above.
 */
private fun releaseNoteLines(raw: String, cellSeparator: String): List<ReleaseNoteLine> {
    val lines = mutableListOf<ReleaseNoteLine>()
    val rawLines = raw.lineSequence().toList()
    for ((index, rawLine) in rawLines.withIndex()) {
        val line = rawLine.trimEnd()
        val indent = line.length - line.trimStart().length
        val trimmed = line.trim()
        if (trimmed.isEmpty()) continue
        if (releaseNoteTableRule.matches(trimmed)) continue
        if (trimmed.startsWith("|") && trimmed.endsWith("|")) {
            // A row followed by a separator is the table header; the card does not need it.
            val nextIsRule = rawLines.getOrNull(index + 1)?.trim()?.let(releaseNoteTableRule::matches) == true
            if (nextIsRule) continue
            val cells = trimmed.trim('|').split('|').map { releaseNoteText(it) }.filter { it.isNotBlank() }
            if (cells.isNotEmpty()) lines += ReleaseNoteLine(ReleaseNoteKind.BODY, cells.joinToString(cellSeparator))
            continue
        }
        val section = when {
            trimmed.startsWith("#### ") -> trimmed.removePrefix("#### ")
            trimmed.startsWith("### ") -> trimmed.removePrefix("### ")
            trimmed.startsWith("## ") -> trimmed.removePrefix("## ")
            else -> null
        }
        if (section != null) {
            lines += ReleaseNoteLine(ReleaseNoteKind.SECTION, releaseNoteText(section))
            continue
        }
        if (trimmed.startsWith("# ")) continue
        val bullet = when {
            trimmed.startsWith("- ") -> trimmed.drop(2)
            trimmed.startsWith("* ") -> trimmed.drop(2)
            trimmed.startsWith("• ") -> trimmed.drop(2)
            else -> null
        }
        if (bullet != null) {
            lines += ReleaseNoteLine(ReleaseNoteKind.BULLET, releaseNoteText(bullet))
            continue
        }
        val continuation = indent >= 2 && lines.isNotEmpty() &&
            (lines.last().kind == ReleaseNoteKind.BULLET || lines.last().kind == ReleaseNoteKind.BODY)
        if (continuation) {
            val previous = lines.last()
            lines[lines.size - 1] = previous.copy(text = previous.text + " " + releaseNoteText(trimmed))
            continue
        }
        if (lines.isNotEmpty() && lines.last().kind == ReleaseNoteKind.BODY) {
            val previous = lines.last()
            lines[lines.size - 1] = previous.copy(text = previous.text + " " + releaseNoteText(trimmed))
        } else {
            lines += ReleaseNoteLine(ReleaseNoteKind.BODY, releaseNoteText(trimmed))
        }
    }
    return lines.take(60)
}

private fun releaseNoteText(value: String): String = value
    .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
    .replace(Regex("__(.+?)__"), "$1")
    .replace(Regex("`(.+?)`"), "$1")
    .replace(Regex("\\[(.+?)]\\((.+?)\\)"), "$1")
    .trim()

private const val RELEASE_NOTES_COLLAPSED_LINES = 6

@Composable
internal fun ReleaseNotes(notes: String) {
    // i18n: `releaseNoteLines` is a plain function, so the separator it inserts between the label and
    // value cells of a Markdown table is resolved here and passed in.
    val cellSeparator = stringResource(R.string.settings_runtime_screen_release_note_cell_separator)
    val lines = remember(notes, cellSeparator) { releaseNoteLines(notes, cellSeparator) }
    if (lines.isEmpty()) return
    // A full changelog is long; rendering every line on the first frame is both a scan problem and
    // the main composition cost when settings opens. Show a digest and expand on demand.
    var expanded by rememberSaveable(notes) { mutableStateOf(false) }
    val visibleLines = if (expanded) lines else lines.take(RELEASE_NOTES_COLLAPSED_LINES)
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            stringResource(R.string.settings_runtime_screen_release_notes_title),
            fontWeight = FontWeight.SemiBold
        )
        visibleLines.forEach { line ->
            when (line.kind) {
                ReleaseNoteKind.SECTION -> Text(
                    line.text,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 6.dp)
                )
                ReleaseNoteKind.BULLET -> Row(verticalAlignment = Alignment.Top) {
                    Text("•", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    Text(line.text, style = MaterialTheme.typography.bodySmall)
                }
                else -> Text(
                    line.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (lines.size > RELEASE_NOTES_COLLAPSED_LINES) {
            McaButton(style = McaButtonStyle.Text, onClick = { expanded = !expanded }) {
                Text(
                    if (expanded) {
                        stringResource(R.string.settings_runtime_screen_release_notes_collapse)
                    } else {
                        stringResource(R.string.settings_runtime_screen_release_notes_expand)
                    }
                )
            }
        }
    }
}
