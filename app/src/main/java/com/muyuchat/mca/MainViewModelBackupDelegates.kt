package com.muyuchat.mca

import android.app.Application

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.muyuchat.feature.settings.BackupStatusChannel
import com.muyuchat.mca.backup.AndroidMcaBackupRestoreTarget
import com.muyuchat.mca.backup.AndroidMcaBackupRowSource
import com.muyuchat.mca.backup.McaBackupCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Backup entry points of the settings page.
 *
 * They are thin on purpose: the envelope, its verification, the row codec and the restore transaction
 * all live in `com.muyuchat.mca.backup`, and the ViewModel keeps owning state writes. The database
 * adapters are built per call, so a restore never holds a stale `SupportSQLiteDatabase` handle and the
 * coordinator stays the single place that talks to Room.
 *
 * Every sentence the coordinator publishes is also recorded on the feature-local
 * [BackupStatusChannel]: the settings backup card classifies its status line by that provenance
 * record instead of matching the (translated) copy, and Rule 13 keeps the typed field out of
 * `MainUiState`. The record is published before the status write so the card never sees the
 * sentence without it.
 */

internal fun MainViewModel.exportBackup(uri: Uri) {
    backupCoordinator().exportBackup(uri, viewModelScope, ::failBackupStatus)
}

/** Verifies a picked backup without writing anything. */
internal fun MainViewModel.previewBackupRestore(uri: Uri) {
    backupCoordinator().previewRestore(uri, viewModelScope, ::failBackupStatus)
}

/**
 * Restores a picked backup into the live database: one transaction, all-or-nothing.
 *
 * The coordinator publishes success/failure on the status surface; the returned reason is only the
 * fallback log line here.
 */
internal fun MainViewModel.restoreBackup(uri: Uri) {
    viewModelScope.launch(Dispatchers.IO) {
        val failure = backupCoordinator().restoreBackup(uri)
        if (failure != null) failBackupStatus(failure)
    }
}

/** File name the SAF create-document dialog should suggest. */
internal fun MainViewModel.suggestedBackupFileName(): String = McaBackupCoordinator.suggestedFileName()

/**
 * Backup failure path: publish provenance first, then write the global status (which also clears
 * `busy`, exactly as `fail` did before). The card hides a record that no longer matches the status,
 * so this order never shows a stale line.
 */
private fun MainViewModel.failBackupStatus(message: String) {
    BackupStatusChannel.publish(message)
    fail(message)
}

private fun MainViewModel.backupCoordinator(): McaBackupCoordinator = McaBackupCoordinator(
    application = getApplication(),
    snapshot = { uiStateStore.current },
    appVersionName = mcaAppVersionName(),
    showStatus = { message ->
        // Provenance first: the settings card classifies the line by this record, never by the copy,
        // so a localized sentence keeps its line. Rule 13 keeps the typed field out of MainUiState,
        // which is why the record travels on the feature-local channel instead.
        BackupStatusChannel.publish(message)
        showStatus(message)
    },
    // Both adapters are resolved lazily and defensively: a device where the database cannot be opened
    // must fail the action with a message, not crash the settings page.
    rowSource = { runCatching { AndroidMcaBackupRowSource(getApplication<Application>()) }.getOrNull() },
    restoreTarget = { runCatching { AndroidMcaBackupRestoreTarget(getApplication<Application>()) }.getOrNull() }
)

/** Best-effort version label for the envelope; an unreadable package name is simply omitted. */
internal fun MainViewModel.mcaAppVersionName(): String = runCatching {
    val info = getApplication<android.app.Application>()
        .packageManager
        .getPackageInfo(getApplication<android.app.Application>().packageName, 0)
    info.versionName.orEmpty()
}.getOrDefault("")
