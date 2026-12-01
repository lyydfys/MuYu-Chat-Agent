package com.muyuchat.feature.settings

import com.muyuchat.core.designsystem.*

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.telemetry.RuntimeMetrics
import com.muyuchat.feature.settings.R
import kotlinx.coroutines.launch

private const val MAX_VISIBLE_RUNTIME_LOGS = 10
private const val MAX_VISIBLE_AGENT_LOGS = 10

@Composable
internal fun LogsApiScreen(
    state: SettingsUiState,
    onRefreshLogs: () -> Unit,
    onRefreshDiagnostics: () -> Unit,
    onExportDiagnostics: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Backup manifest export through the existing SAF create-document channel. Defaulted so the
     * page (and its previews) still compile where no launcher is wired.
     */
    onExportBackup: () -> Unit = {},
    /** Verify a picked backup file. Read-only: it never replaces the live library. */
    onPreviewBackupRestore: () -> Unit = {},
    /**
     * Row-level reveal channel. Defaulted so previews and any caller that does not arrive from a
     * search hit keep compiling and behave exactly as before.
     */
    reveal: SettingsRevealState? = null,
    /** False when hosted inside [SettingsDetailScreen], which already renders the section header. */
    showStandaloneTitle: Boolean = true
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val pageTitle = stringResource(R.string.settings_logs_privacy_screens_logs_api_title)
    // The backup card echoes only sentences the backup owner published. This record is the
    // machine-readable provenance, so localizing the producer cannot silently drop the line.
    val backupStatus by BackupStatusChannel.status.collectAsStateWithLifecycle()
    // i18n: the clipboard clip label is only consumed inside the copy click callback below, which is
    // an event lambda and therefore cannot call `stringResource`, so it is resolved here.
    val diagnosticClipLabel = stringResource(
        R.string.settings_logs_privacy_screens_logs_api_copy_clip_label
    )
    // i18n: `runtimeLogRowPresentation` is a plain function, so the row templates are resolved in
    // this composable scope and handed to it; the visible wording lives in resources.
    val runtimeRowFallbackTitle = stringResource(
        R.string.settings_logs_privacy_screens_logs_api_runtime_row_fallback_title
    )
    val runtimeRowSpeedFormat = stringResource(
        R.string.settings_logs_privacy_screens_logs_api_runtime_row_speed
    )
    val runtimeRowOutputFormat = stringResource(
        R.string.settings_logs_privacy_screens_logs_api_runtime_row_output
    )
    // W9-1: derive the bounded visible windows once per list value. `asReversed()` allocates and
    // `takeLast` walks the list; doing it in composition rebuilt both on every unrelated update.
    val visibleLogs = remember(state.logs) {
        state.logs.takeLast(MAX_VISIBLE_RUNTIME_LOGS).asReversed()
    }
    val visibleAgentLogs = remember(state.agentLogs) {
        state.agentLogs.take(MAX_VISIBLE_AGENT_LOGS)
    }
    // The item set of this page is runtime-dependent (records and the report appear as they exist),
    // so the reveal layout is derived from the same conditions that decide emission below.
    val listState = rememberLazyListState()
    RevealScrollEffect(
        state = listState,
        reveal = reveal,
        layout = SettingsRevealLayouts.logs(
            runtimeLogCount = visibleLogs.size,
            agentLogCount = visibleAgentLogs.size,
            hasDiagnosticReport = state.diagnosticReport.isNotBlank(),
            showsEmptyState = state.logs.isEmpty() &&
                state.agentLogs.isEmpty() &&
                state.diagnosticReport.isBlank(),
            hasStandaloneTitle = showStandaloneTitle
        )
    )
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .mcaTopScrollEdgeFade(scrolled = listState.canScrollBackward, fadeHeight = 16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showStandaloneTitle) {
            item {
                Text(
                    pageTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                McaButton(style = McaButtonStyle.Primary, onClick = onRefreshLogs, modifier = Modifier.weight(1f)) {
                    Icon(McaIcons.Refresh, contentDescription = null)
                    Text(
                        stringResource(R.string.settings_logs_privacy_screens_logs_api_refresh),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                McaButton(style = McaButtonStyle.Primary, onClick = onRefreshDiagnostics, modifier = Modifier.weight(1f)) {
                    Icon(McaIcons.Description, contentDescription = null)
                    Text(
                        stringResource(R.string.settings_logs_privacy_screens_logs_api_generate_diagnostics),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
        item {
            // The index row "诊断报告" is the report's action row: it exists on every visit, while the
            // status card below appears only once a report was generated. Marking the always-present
            // row keeps the jump working before the first report exists.
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .settingsRevealSpot("logs.diagnostic_report", reveal)
            ) {
                McaButton(
                    style = McaButtonStyle.Outlined,
                    onClick = {
                        scope.launch {
                            clipboard.setClipEntry(
                                ClipEntry(ClipData.newPlainText(diagnosticClipLabel, state.diagnosticReport))
                            )
                        }
                    },
                    enabled = state.diagnosticReport.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(McaIcons.ContentCopy, contentDescription = null)
                    Text(
                        stringResource(R.string.settings_logs_privacy_screens_logs_api_copy),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                McaButton(
                    style = McaButtonStyle.Outlined,
                    onClick = onExportDiagnostics,
                    enabled = state.diagnosticReport.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(McaIcons.FileDownload, contentDescription = null)
                    Text(
                        stringResource(R.string.settings_logs_privacy_screens_logs_api_export),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
        if (state.logs.isEmpty() && state.agentLogs.isEmpty() && state.diagnosticReport.isBlank()) {
            item { LogsEmptyState() }
        }
        if (state.diagnosticReport.isNotBlank()) {
            item {
                InfoCard(
                    title = stringResource(R.string.settings_logs_privacy_screens_logs_api_diagnostic_report_title),
                    primary = stringResource(R.string.settings_logs_privacy_screens_logs_api_diagnostic_report_primary),
                    secondary = stringResource(R.string.settings_logs_privacy_screens_logs_api_diagnostic_report_secondary),
                    icon = McaIcons.CheckCircle,
                    tone = RuntimeTone.ONLINE
                )
            }
        }
        item {
            BackupRestoreCard(
                statusMessage = state.statusMessage,
                backupStatus = backupStatus,
                onExportBackup = onExportBackup,
                onPreviewBackupRestore = onPreviewBackupRestore,
                modifier = Modifier.settingsRevealSpot("logs.backup", reveal)
            )
        }
        if (state.logs.isNotEmpty()) {
            item {
                Text(
                    stringResource(
                        R.string.settings_logs_privacy_screens_logs_api_runtime_records_heading,
                        visibleLogs.size,
                        state.logs.size
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.settingsRevealSpot("logs.runtime_records", reveal)
                )
            }
            items(
                count = visibleLogs.size,
                key = { index -> "runtime-log-$index-${visibleLogs[index].hashCode()}" },
                contentType = { "runtime_log_card" }
            ) { index ->
                val log = visibleLogs[index]
                // W9-1: number formatting and KB conversion run once per metrics row, not on every
                // recomposition of this page (the page also observes live runtime state).
                val row = remember(log, runtimeRowFallbackTitle, runtimeRowSpeedFormat, runtimeRowOutputFormat) {
                    runtimeLogRowPresentation(
                        log = log,
                        fallbackTitle = runtimeRowFallbackTitle,
                        speedFormat = runtimeRowSpeedFormat,
                        outputFormat = runtimeRowOutputFormat
                    )
                }
                Box(
                    modifier = Modifier.animateItem(McaMotion.fade(), McaMotion.pageSlide, McaMotion.fade())
                ) {
                    InfoCard(
                        title = row.title,
                        primary = row.primary,
                        secondary = row.secondary
                    )
                }
            }
        }
        if (state.agentLogs.isNotEmpty()) {
            item {
                Text(
                    stringResource(
                        R.string.settings_logs_privacy_screens_logs_api_agent_records_heading,
                        visibleAgentLogs.size,
                        state.agentLogs.size
                    ),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.settingsRevealSpot("logs.agent_records", reveal)
                )
            }
            items(
                count = visibleAgentLogs.size,
                key = { index -> "agent-log-$index-${visibleAgentLogs[index].hashCode()}" },
                contentType = { "agent_log_card" }
            ) { index ->
                val log = visibleAgentLogs[index]
                val primary = remember(log) { log.take(120) }
                Box(
                    modifier = Modifier.animateItem(McaMotion.fade(), McaMotion.pageSlide, McaMotion.fade())
                ) {
                    InfoCard(
                        title = stringResource(R.string.settings_logs_privacy_screens_logs_api_agent_record_title),
                        primary = primary,
                        secondary = stringResource(R.string.settings_logs_privacy_screens_logs_api_agent_record_secondary)
                    )
                }
            }
        }
    }
}

/**
 * Backup entry points of the logs/privacy page.
 *
 * The copy states exactly what the file contains and, equally important, what this build does not
 * do yet: a picked backup is verified against the format but never written into the live library.
 */
@Composable
private fun BackupRestoreCard(
    statusMessage: String?,
    /** Provenance of the sentence the backup owner published, or null when it published none. */
    backupStatus: BackupStatus?,
    onExportBackup: () -> Unit,
    onPreviewBackupRestore: () -> Unit,
    modifier: Modifier = Modifier
) {
    var confirmingRestore by remember { mutableStateOf(false) }
    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        RuntimeCardHeader(
            icon = McaIcons.Storage,
            title = stringResource(R.string.settings_logs_privacy_screens_backup_title)
        )
        Text(
            stringResource(R.string.settings_logs_privacy_screens_backup_export_scope),
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            stringResource(R.string.settings_logs_privacy_screens_backup_exclusions),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            McaButton(
                style = McaButtonStyle.Primary,
                onClick = onExportBackup,
                modifier = Modifier.weight(1f)
            ) {
                Icon(McaIcons.FileDownload, contentDescription = null)
                Text(
                    stringResource(R.string.settings_logs_privacy_screens_backup_export_button),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = { confirmingRestore = true },
                modifier = Modifier.weight(1f)
            ) {
                Icon(McaIcons.UploadFile, contentDescription = null)
                Text(
                    stringResource(R.string.settings_logs_privacy_screens_backup_restore_button),
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
        Text(
            stringResource(R.string.settings_logs_privacy_screens_backup_restore_scope),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        backupStatusLine(statusMessage, backupStatus)?.let { line ->
            Text(
                line,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
    if (confirmingRestore) {
        // Destructive action: the confirmation names the tables it replaces and the rollback rule, so
        // a one-tap overwrite is impossible.
        McaDialog(
            onDismissRequest = { confirmingRestore = false },
            title = {
                Text(stringResource(R.string.settings_logs_privacy_screens_backup_restore_dialog_title))
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.settings_logs_privacy_screens_backup_restore_dialog_replace),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        stringResource(R.string.settings_logs_privacy_screens_backup_restore_dialog_rollback),
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        stringResource(R.string.settings_logs_privacy_screens_backup_restore_dialog_exclusions),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                McaButton(
                    style = McaButtonStyle.Destructive,
                    onClick = {
                        confirmingRestore = false
                        onPreviewBackupRestore()
                    }
                ) {
                    Text(stringResource(R.string.settings_logs_privacy_screens_backup_restore_confirm))
                }
            },
            dismissButton = {
                McaButton(style = McaButtonStyle.Text, onClick = { confirmingRestore = false }) {
                    Text(stringResource(R.string.settings_logs_privacy_screens_backup_restore_cancel))
                }
            }
        )
    }
}

/**
 * The status line belongs to this card only when the backup owner published it; the app's global
 * status surface stays the authority for everything else.
 *
 * Ownership is decided by [backupStatus], the machine-readable record only the backup coordinator
 * produces. The sentence itself is never parsed: it is translated and reworded, so a prefix or
 * keyword test would silently drop the whole line as soon as the producer is localized.
 * [statusMessage] is the sentence the global surface is showing right now; a mismatch means a later
 * status replaced the backup one, so a stale record must not be echoed here.
 */
internal fun backupStatusLine(statusMessage: String?, backupStatus: BackupStatus?): String? {
    val current = statusMessage?.trim().orEmpty()
    if (current.isEmpty()) return null
    val record = backupStatus ?: return null
    return current.takeIf { record.message.trim() == it }
}

@Composable
internal fun PrivacyDataScreen(
    state: SettingsUiState,
    onClearChatHistory: () -> Unit,
    onClearImageLibrary: () -> Unit,
    onClearFileLibrary: () -> Unit,
    onPersistentPrefixCacheEnabledChanged: (Boolean) -> Unit,
    onClearPersistentPrefixCache: () -> Unit,
    /** D5: opens the assistant editor, where memory is actually switched on and managed. */
    onOpenAssistantEditor: () -> Unit = {},
    modifier: Modifier = Modifier,
    /** Row-level reveal channel; defaulted so previews and non-search callers are unaffected. */
    reveal: SettingsRevealState? = null,
    /** False when hosted inside [SettingsDetailScreen], which already renders the section header. */
    showStandaloneTitle: Boolean = true
) {
    val pageTitle = stringResource(R.string.settings_logs_privacy_screens_privacy_title)
    var confirmClearChats by rememberSaveable { mutableStateOf(false) }
    var confirmClearImages by rememberSaveable { mutableStateOf(false) }
    var confirmClearFiles by rememberSaveable { mutableStateOf(false) }
    var confirmClearPersistentPrefixCache by rememberSaveable { mutableStateOf(false) }
    // A two-step confirmation is armed against the counts the user just read. The owner runs one
    // cleanup at a time and drops any concurrent request, so once any cleanup takes the slot every
    // destructive control here is disabled. An armed label that survived that window would turn the
    // next single tap into an immediate wipe.
    LaunchedEffect(state.cleanupBusy.any) {
        if (state.cleanupBusy.any) {
            confirmClearChats = false
            confirmClearImages = false
            confirmClearFiles = false
            confirmClearPersistentPrefixCache = false
        }
    }
    val listState = rememberLazyListState()
    RevealScrollEffect(
        state = listState,
        reveal = reveal,
        layout = SettingsRevealLayouts.privacy(hasStandaloneTitle = showStandaloneTitle)
    )
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .mcaTopScrollEdgeFade(scrolled = listState.canScrollBackward, fadeHeight = 16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showStandaloneTitle) {
            item {
                Text(
                    pageTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        item {
            RuntimeSurfaceCard(
                modifier = Modifier.settingsRevealSpot("privacy.memory", reveal),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalSpacing = 8.dp
            ) {
                RuntimeCardHeader(
                    icon = McaIcons.Psychology,
                    title = stringResource(R.string.settings_logs_privacy_screens_privacy_memory_title)
                )
                Text(
                    text = stringResource(R.string.settings_logs_privacy_screens_privacy_memory_primary),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.settings_logs_privacy_screens_privacy_memory_secondary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // D5: 记忆开关的真实位置在助手编辑器；这张卡不再是一张「点不动的占位卡」，
                // 而是通往规范入口的指针，能力没有减少、也没有出现第二套记忆开关。
                McaButton(style = McaButtonStyle.Outlined, onClick = onOpenAssistantEditor) {
                    Icon(McaIcons.Psychology, contentDescription = null)
                    Text(
                        stringResource(R.string.settings_logs_privacy_screens_privacy_memory_open_editor),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
        item {
            // i18n: byte formatting stays cached per value; the sentence itself comes from resources,
            // so it can be resolved in this composable item scope instead of inside `remember`.
            val imageBytesText = remember(state.imageAssetBytes) { formatBytes(state.imageAssetBytes) }
            val fileBytesText = remember(state.fileAssetBytes) { formatBytes(state.fileAssetBytes) }
            val localDataText = stringResource(
                R.string.settings_logs_privacy_screens_privacy_local_data_usage,
                imageBytesText,
                fileBytesText
            )
            InfoCard(
                title = stringResource(R.string.settings_logs_privacy_screens_privacy_local_data_title),
                primary = stringResource(
                    R.string.settings_logs_privacy_screens_privacy_local_data_counts,
                    state.chatSessionCount,
                    state.imageAssetCount,
                    state.fileAssetCount
                ),
                secondary = localDataText,
                icon = McaIcons.Storage,
                modifier = Modifier.settingsRevealSpot("privacy.local_data", reveal)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.settings_logs_privacy_screens_privacy_file_index_title),
                primary = if (state.fileAssetCount > 0) {
                    stringResource(
                        R.string.settings_logs_privacy_screens_privacy_file_index_indexed,
                        state.fileAssetCount
                    )
                } else {
                    stringResource(R.string.settings_logs_privacy_screens_privacy_file_index_empty)
                },
                secondary = stringResource(R.string.settings_logs_privacy_screens_privacy_file_index_secondary),
                icon = McaIcons.Description,
                modifier = Modifier.settingsRevealSpot("privacy.file_index", reveal)
            )
        }
        item {
            PersistentPrefixCacheCard(
                enabled = state.persistentPrefixCacheEnabled,
                entryCount = state.persistentPrefixCacheEntryCount,
                bytes = state.persistentPrefixCacheBytes,
                hitRatePercent = state.prefixCacheHitRatePercent,
                attempts = state.prefixCacheAttempts,
                hits = state.prefixCacheHits,
                reusedTokens = state.prefixCacheReusedTokens,
                topMissReasons = state.prefixCacheTopMissReasons,
                busy = state.cleanupBusy.persistentPrefixCache,
                // Clearing the prefix cache is itself a cleanup: it holds the shared single-flight
                // slot, so the switch must not offer an opt-out it cannot honor right now.
                blockedByCleanup = state.cleanupBusy.any && !state.cleanupBusy.persistentPrefixCache,
                confirmClear = confirmClearPersistentPrefixCache,
                onEnabledChanged = onPersistentPrefixCacheEnabledChanged,
                onRequestClear = {
                    if (confirmClearPersistentPrefixCache) {
                        confirmClearPersistentPrefixCache = false
                        onClearPersistentPrefixCache()
                    } else {
                        confirmClearPersistentPrefixCache = true
                    }
                },
                modifier = Modifier.settingsRevealSpot("privacy.prefix_cache", reveal)
            )
        }

        item {
            PrivacyCleanupCard(
                chatSessionCount = state.chatSessionCount,
                imageAssetCount = state.imageAssetCount,
                fileAssetCount = state.fileAssetCount,
                chatHistoryBusy = state.cleanupBusy.chatHistory,
                imageLibraryBusy = state.cleanupBusy.imageLibrary,
                fileLibraryBusy = state.cleanupBusy.fileLibrary,
                anyCleanupBusy = state.cleanupBusy.any,
                confirmClearChats = confirmClearChats,
                confirmClearImages = confirmClearImages,
                confirmClearFiles = confirmClearFiles,
                onRequestClearChats = {
                    if (confirmClearChats) {
                        confirmClearChats = false
                        onClearChatHistory()
                    } else {
                        confirmClearChats = true
                        confirmClearImages = false
                        confirmClearFiles = false
                    }
                },
                onRequestClearImages = {
                    if (confirmClearImages) {
                        confirmClearImages = false
                        onClearImageLibrary()
                    } else {
                        confirmClearImages = true
                        confirmClearChats = false
                        confirmClearFiles = false
                    }
                },
                onRequestClearFiles = {
                    if (confirmClearFiles) {
                        confirmClearFiles = false
                        onClearFileLibrary()
                    } else {
                        confirmClearFiles = true
                        confirmClearChats = false
                        confirmClearImages = false
                    }
                },
                modifier = Modifier.settingsRevealSpot("privacy.cleanup", reveal)
            )
        }
    }
}

@Composable
private fun PersistentPrefixCacheCard(
    enabled: Boolean,
    entryCount: Int,
    bytes: Long,
    hitRatePercent: Int?,
    attempts: Long,
    hits: Long,
    reusedTokens: Long,
    topMissReasons: List<String>,
    busy: Boolean,
    blockedByCleanup: Boolean,
    confirmClear: Boolean,
    onEnabledChanged: (Boolean) -> Unit,
    onRequestClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    // A switch that flips and snaps straight back reads as a broken control; disable it instead.
    val interactive = !busy && !blockedByCleanup
    // i18n: the two `remember` blocks below used to build the sentences themselves. Formatting still
    // runs once per value, but the wording is now resolved in this composable scope and passed in.
    val bytesText = remember(bytes) { formatBytes(bytes) }
    val usageText = stringResource(
        R.string.settings_logs_privacy_screens_privacy_prefix_cache_usage,
        entryCount,
        bytesText
    )
    val reusedTokensText = remember(reusedTokens) { formatTokenCount(reusedTokens) }
    val reuseNoneText = stringResource(
        R.string.settings_logs_privacy_screens_privacy_prefix_cache_reuse_none
    )
    val reuseAttemptsText = stringResource(
        R.string.settings_logs_privacy_screens_privacy_prefix_cache_reuse_attempts,
        attempts
    )
    val reuseStatsText = stringResource(
        R.string.settings_logs_privacy_screens_privacy_prefix_cache_reuse_stats,
        hitRatePercent ?: 0,
        hits,
        attempts,
        reusedTokensText
    )
    // The engine already reported these numbers per turn; showing the aggregate is what makes the
    // "is this cache worth its disk space" question answerable at all.
    val reuseText = when {
        attempts <= 0L -> reuseNoneText
        hitRatePercent == null -> reuseAttemptsText
        else -> reuseStatsText
    }
    // Locale-specific list separator for the miss-reason list below.
    val missReasonSeparator = stringResource(
        R.string.settings_logs_privacy_screens_privacy_prefix_cache_miss_reasons_separator
    )
    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        // Switch stays on the title row; the description below keeps the full card width.
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                RuntimeIconPlate(
                    icon = McaIcons.Bolt,
                    tone = if (enabled) RuntimeTone.ONLINE else RuntimeTone.ACCENT
                )
                Text(
                    stringResource(R.string.settings_logs_privacy_screens_privacy_prefix_cache_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                McaSwitch(
                    checked = enabled,
                    onCheckedChange = if (interactive) onEnabledChanged else null,
                    enabled = interactive,
                    contentDescription = stringResource(
                        R.string.settings_logs_privacy_screens_privacy_prefix_cache_switch_content_description
                    )
                )
            }
            Text(
                stringResource(R.string.settings_logs_privacy_screens_privacy_prefix_cache_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            usageText,
            style = MaterialTheme.typography.bodyMedium.mcaTabularNumbers(),
            fontWeight = FontWeight.Medium
        )
        Text(
            reuseText,
            style = MaterialTheme.typography.bodySmall.mcaTabularNumbers(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (topMissReasons.isNotEmpty()) {
            Text(
                stringResource(
                    R.string.settings_logs_privacy_screens_privacy_prefix_cache_miss_reasons,
                    topMissReasons.joinToString(missReasonSeparator)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            stringResource(R.string.settings_logs_privacy_screens_privacy_prefix_cache_policy),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        McaButton(
            style = McaButtonStyle.Outlined,
            onClick = onRequestClear,
            loading = busy,
            loadingIndicatorColor = MaterialTheme.colorScheme.primary,
            enabled = entryCount > 0 && interactive,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (confirmClear) {
                    stringResource(R.string.settings_logs_privacy_screens_privacy_prefix_cache_clear_confirm)
                } else {
                    stringResource(R.string.settings_logs_privacy_screens_privacy_prefix_cache_clear)
                }
            )
        }
    }
}

@Composable
private fun PrivacyCleanupCard(
    chatSessionCount: Int,
    imageAssetCount: Int,
    fileAssetCount: Int,
    chatHistoryBusy: Boolean,
    imageLibraryBusy: Boolean,
    fileLibraryBusy: Boolean,
    anyCleanupBusy: Boolean,
    confirmClearChats: Boolean,
    confirmClearImages: Boolean,
    confirmClearFiles: Boolean,
    onRequestClearChats: () -> Unit,
    onRequestClearImages: () -> Unit,
    onRequestClearFiles: () -> Unit,
    modifier: Modifier = Modifier
) {
    // The owner serializes cleanups and drops any concurrent request, so all three buttons follow
    // the aggregate: a running prefix-cache clear blocks them too.
    val anyBusy = anyCleanupBusy || chatHistoryBusy || imageLibraryBusy || fileLibraryBusy
    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        RuntimeCardHeader(
            icon = McaIcons.Delete,
            title = stringResource(R.string.settings_logs_privacy_screens_privacy_cleanup_title)
        )
        Text(
            stringResource(R.string.settings_logs_privacy_screens_privacy_cleanup_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = onRequestClearChats,
                loading = chatHistoryBusy,
                loadingIndicatorColor = MaterialTheme.colorScheme.primary,
                enabled = chatSessionCount > 0 && !anyBusy,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    if (confirmClearChats) {
                        stringResource(R.string.settings_logs_privacy_screens_privacy_cleanup_chats_confirm)
                    } else {
                        stringResource(R.string.settings_logs_privacy_screens_privacy_cleanup_chats)
                    }
                )
            }
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = onRequestClearImages,
                loading = imageLibraryBusy,
                loadingIndicatorColor = MaterialTheme.colorScheme.primary,
                enabled = imageAssetCount > 0 && !anyBusy,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    if (confirmClearImages) {
                        stringResource(R.string.settings_logs_privacy_screens_privacy_cleanup_images_confirm)
                    } else {
                        stringResource(R.string.settings_logs_privacy_screens_privacy_cleanup_images)
                    }
                )
            }
        }
        McaButton(
            style = McaButtonStyle.Outlined,
            onClick = onRequestClearFiles,
            loading = fileLibraryBusy,
            loadingIndicatorColor = MaterialTheme.colorScheme.primary,
            enabled = fileAssetCount > 0 && !anyBusy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (confirmClearFiles) {
                    stringResource(R.string.settings_logs_privacy_screens_privacy_cleanup_files_confirm)
                } else {
                    stringResource(R.string.settings_logs_privacy_screens_privacy_cleanup_files)
                }
            )
        }
        Text(
            stringResource(R.string.settings_logs_privacy_screens_privacy_cleanup_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun ExperimentsScreen(
    state: SettingsUiState,
    onChatLocalToolsEnabledChanged: (Boolean) -> Unit = {},
    onRichBlocksEnabledChanged: (Boolean) -> Unit = {},
    /**
     * Currently stored Agent approval tier. The `:app` composition root reads the persisted
     * document and maps it onto [AgentApprovalPresetUi]; this module owns no policy storage
     * because it must not depend on `:app` (architecture Rule 14).
     */
    agentApprovalPreset: AgentApprovalPresetUi = AgentApprovalPresetUi.DEFAULT,
    onAgentApprovalPresetChanged: (AgentApprovalPresetUi) -> Unit = {},
    /** D6: opens the canonical SEARCH section instead of duplicating its state here. */
    onOpenWebSearch: () -> Unit = {},
    modifier: Modifier = Modifier,
    /** Row-level reveal channel; defaulted so previews and non-search callers are unaffected. */
    reveal: SettingsRevealState? = null,
    /** False when hosted inside [SettingsDetailScreen], which already renders the section header. */
    showStandaloneTitle: Boolean = true
) {
    val pageTitle = stringResource(R.string.settings_logs_privacy_screens_experiments_title)
    // W9-1: the vision-readiness flag is a scan over the whole native stats JSON. Cache it by the
    // full JSON value so recompositions that only change unrelated settings do not rescan it.
    val visionReady = remember(state.nativeStatsJson) {
        state.nativeStatsJson.contains("\"visionReady\":true")
    }
    val listState = rememberLazyListState()
    RevealScrollEffect(
        state = listState,
        reveal = reveal,
        layout = SettingsRevealLayouts.experiments(hasStandaloneTitle = showStandaloneTitle)
    )
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .mcaTopScrollEdgeFade(scrolled = listState.canScrollBackward, fadeHeight = 16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showStandaloneTitle) {
            item {
                Text(
                    pageTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        item {
            InfoCard(
                title = stringResource(R.string.settings_logs_privacy_screens_experiments_image_gen_title),
                primary = stringResource(R.string.settings_logs_privacy_screens_experiments_image_gen_badge),
                secondary = stringResource(R.string.settings_logs_privacy_screens_experiments_image_gen_secondary),
                icon = McaIcons.Image,
                modifier = Modifier.settingsRevealSpot("experiments.image_gen", reveal)
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.settings_logs_privacy_screens_experiments_multimodal_title),
                primary = if (visionReady) {
                    stringResource(R.string.settings_logs_privacy_screens_experiments_multimodal_ready)
                } else {
                    stringResource(R.string.settings_logs_privacy_screens_experiments_multimodal_missing)
                },
                secondary = stringResource(R.string.settings_logs_privacy_screens_experiments_multimodal_secondary),
                icon = McaIcons.Visibility,
                tone = if (visionReady) RuntimeTone.ONLINE else RuntimeTone.ACCENT,
                modifier = Modifier.settingsRevealSpot("experiments.multimodal", reveal)
            )
        }
        item {
            RuntimeSurfaceCard(
                modifier = Modifier.settingsRevealSpot("experiments.web_search", reveal),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalSpacing = 8.dp
            ) {
                RuntimeCardHeader(
                    icon = McaIcons.Search,
                    title = stringResource(R.string.settings_logs_privacy_screens_experiments_web_search_title),
                    tone = if (state.webSearch.configured) RuntimeTone.ONLINE else RuntimeTone.ACCENT
                )
                Text(
                    text = if (state.webSearch.configured) {
                        stringResource(
                            R.string.settings_logs_privacy_screens_experiments_web_search_configured,
                            state.webSearch.providerLabel
                        )
                    } else {
                        stringResource(
                            R.string.settings_logs_privacy_screens_experiments_web_search_not_configured
                        )
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = stringResource(
                        R.string.settings_logs_privacy_screens_experiments_web_search_secondary
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // D6: 状态只在这张卡里展示一次，其余入口改为跳转到规范位置「联网检索」分区。
                McaButton(style = McaButtonStyle.Outlined, onClick = onOpenWebSearch) {
                    Icon(McaIcons.Search, contentDescription = null)
                    Text(
                        stringResource(R.string.settings_logs_privacy_screens_experiments_web_search_open),
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
        item {
            ChatLocalToolsCard(
                enabled = state.chatLocalToolsEnabled,
                onEnabledChanged = onChatLocalToolsEnabledChanged,
                modifier = Modifier.settingsRevealSpot("experiments.local_tools", reveal)
            )
        }
        item {
            RichBlocksCard(
                enabled = state.richBlocksEnabled,
                onEnabledChanged = onRichBlocksEnabledChanged,
                modifier = Modifier.settingsRevealSpot("experiments.rich_blocks", reveal)
            )
        }
        item {
            AgentApprovalSettingsCard(
                selected = agentApprovalPreset,
                onSelect = onAgentApprovalPresetChanged
            )
        }
        item {
            InfoCard(
                title = stringResource(R.string.settings_logs_privacy_screens_experiments_tools_mcp_title),
                primary = stringResource(R.string.settings_logs_privacy_screens_experiments_tools_mcp_primary),
                secondary = stringResource(R.string.settings_logs_privacy_screens_experiments_tools_mcp_secondary),
                icon = McaIcons.AccountTree,
                modifier = Modifier.settingsRevealSpot("experiments.tools_mcp", reveal)
            )
        }
    }
}

/**
 * The chat local tool switch. All three tools are local, read-only and side-effect free, so the
 * only real tradeoff is a small amount of extra system text per turn plus the chance that a small
 * model prints a protocol marker it cannot use.
 */
@Composable
private fun ChatLocalToolsCard(
    enabled: Boolean,
    onEnabledChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                RuntimeIconPlate(
                    icon = McaIcons.Build,
                    tone = if (enabled) RuntimeTone.ONLINE else RuntimeTone.ACCENT
                )
                Text(
                    stringResource(R.string.settings_logs_privacy_screens_experiments_local_tools_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                McaSwitch(
                    checked = enabled,
                    onCheckedChange = onEnabledChanged,
                    enabled = true,
                    contentDescription = stringResource(
                        R.string.settings_logs_privacy_screens_experiments_local_tools_switch_content_description
                    )
                )
            }
            Text(
                stringResource(R.string.settings_logs_privacy_screens_experiments_local_tools_primary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            stringResource(R.string.settings_logs_privacy_screens_experiments_local_tools_secondary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            stringResource(R.string.settings_logs_privacy_screens_experiments_local_tools_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Rich-block display switch. Same card/switch/typography as the local-tools card.
 *
 * Display-only: scripts and styles never execute, and every assistant message keeps a
 * `查看原文` escape hatch back to the raw Markdown.
 */
@Composable
private fun RichBlocksCard(
    enabled: Boolean,
    onEnabledChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    RuntimeSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                RuntimeIconPlate(
                    icon = McaIcons.Layers,
                    tone = if (enabled) RuntimeTone.ONLINE else RuntimeTone.ACCENT
                )
                Text(
                    stringResource(R.string.settings_logs_privacy_screens_experiments_rich_blocks_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                McaSwitch(
                    checked = enabled,
                    onCheckedChange = onEnabledChanged,
                    enabled = true,
                    contentDescription = stringResource(
                        R.string.settings_logs_privacy_screens_experiments_rich_blocks_switch_content_description
                    )
                )
            }
            Text(
                stringResource(R.string.settings_logs_privacy_screens_experiments_rich_blocks_primary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            stringResource(R.string.settings_logs_privacy_screens_experiments_rich_blocks_secondary),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            stringResource(R.string.settings_logs_privacy_screens_experiments_rich_blocks_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * W9-1: presentation for one runtime metrics row. Formatting and KB/MB conversion are evaluated
 * once per row value inside `remember`, not on every recomposition of the logs page.
 *
 * i18n: this is a plain function with no composition scope, so the caller resolves the templates
 * (`fallbackTitle`, `speedFormat`, `outputFormat`) with `stringResource` and passes them in. The
 * templates use positional placeholders, which `String.format` honours unchanged.
 */
private class RuntimeLogRowPresentation(
    val title: String,
    val primary: String,
    val secondary: String
)

private fun runtimeLogRowPresentation(
    log: RuntimeMetrics,
    fallbackTitle: String,
    speedFormat: String,
    outputFormat: String
): RuntimeLogRowPresentation {
    val rssKb = log.processRssKb.takeIf { it > 0L }
    return RuntimeLogRowPresentation(
        title = shortName(log.model).ifBlank { fallbackTitle },
        primary = speedFormat.format("%.2f".format(log.decodeTps), log.ttftMs),
        secondary = outputFormat.format(log.genTokens, formatKb(rssKb ?: log.nativePssKb), formatKb(log.nativePssKb))
    )
}

/**
 * Empty state for the logs/diagnostics tab. Without it the tab was a wall of blank background under
 * four buttons, which reads as a broken screen rather than "nothing captured yet".
 */
@Composable
private fun LogsEmptyState() {
    RuntimeSurfaceCard(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 24.dp),
        verticalSpacing = 8.dp
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RuntimeIconPlate(icon = McaIcons.Description, tone = RuntimeTone.NEUTRAL)
            Text(
                stringResource(R.string.settings_logs_privacy_screens_logs_empty_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                stringResource(R.string.settings_logs_privacy_screens_logs_empty_secondary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

