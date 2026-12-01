package com.muyuchat.feature.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Provenance record of one status sentence published by the backup owner.
 *
 * [message] is user-facing copy: it is translated and may be reworded at any time, so it must never
 * be parsed to decide which card owns a status line. The backup coordinator is the only producer of
 * this type, therefore the record itself is the machine-readable signal; [message] is used only to
 * confirm the record still describes the sentence the global status surface is showing.
 */
data class BackupStatus(val message: String)

/**
 * In-module observation channel for the backup status line.
 *
 * `MainUiState` and `MainCoordinatorHost` are frozen by the project hard lock (Rule 13), so the
 * backup owner cannot publish a typed field through the global state without widening that freeze.
 * It publishes here instead: `:app` calls [publish] in the same turn it writes the sentence to the
 * global status surface, and the logs/privacy backup card is the only reader.
 *
 * This is a one-slot, process-scoped hand-off, not a second copy of application state: it owns no
 * lifecycle, never collects anything and is never persisted.
 */
object BackupStatusChannel {

    private val _status = MutableStateFlow<BackupStatus?>(null)

    /** Last sentence published by the backup owner; null until it publishes one. */
    val status: StateFlow<BackupStatus?> = _status.asStateFlow()

    /**
     * Publishes the sentence the backup owner just wrote to the global status surface.
     *
     * Publish before the status write (not after) so the card's record is never older than the text
     * it describes; the card compares both and hides a record that no longer matches.
     */
    fun publish(message: String) {
        _status.value = BackupStatus(message)
    }
}
