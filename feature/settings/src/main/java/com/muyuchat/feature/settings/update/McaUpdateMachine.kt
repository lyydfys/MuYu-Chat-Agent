package com.muyuchat.feature.settings.update

/**
 * The states an update check moves through, and the only transitions allowed between them.
 *
 * ## Why a state machine rather than a boolean per screen
 *
 * The chain ends with the system installer running an APK, so the dangerous mistakes are ordering ones: handing an archive to the installer while it is
 * still downloading, restarting a download that is already running, or letting a second tap start a parallel install. Encoding the states makes those
 * mistakes unrepresentable: a transition that does not exist simply does nothing.
 *
 * No Android types here on purpose - the rules are testable on the JVM.
 */
sealed interface McaUpdateState {

    /** Nothing checked yet, or the last check found nothing newer. */
    data object Idle : McaUpdateState

    /** A manifest was fetched and accepted; the archive may be downloaded. */
    data class Available(val manifest: McaUpdateManifest) : McaUpdateState

    data class Downloading(val manifest: McaUpdateManifest, val bytesSoFar: Long) : McaUpdateState

    /** Downloaded and digest-verified. This is the only state the installer may be handed a file from. */
    data class Ready(val manifest: McaUpdateManifest, val path: String) : McaUpdateState

    data class Failed(val reason: String, val retryable: Boolean) : McaUpdateState
}

/** Events the UI can send into the machine. */
sealed interface McaUpdateEvent {
    data class Checked(val decision: McaUpdateDecision) : McaUpdateEvent
    data object DownloadStarted : McaUpdateEvent
    data class Progress(val bytesSoFar: Long) : McaUpdateEvent
    data class Downloaded(val path: String) : McaUpdateEvent
    data class Failed(val reason: String, val retryable: Boolean) : McaUpdateEvent
    data object Reset : McaUpdateEvent
}

object McaUpdateMachine {

    /**
     * Applies [event] to [state].
     *
     * Every branch that would otherwise be a silent no-op is a deliberate refusal: progress for a download that never started, a second download
     * while one is running, or a "downloaded" signal that no manifest describes. The caller can compare identity to detect that nothing happened.
     */
    fun reduce(state: McaUpdateState, event: McaUpdateEvent): McaUpdateState = when (event) {

        is McaUpdateEvent.Checked -> when (val decision = event.decision) {
            is McaUpdateDecision.Available -> McaUpdateState.Available(decision.manifest)
            is McaUpdateDecision.UpToDate -> McaUpdateState.Idle
            is McaUpdateDecision.Refused -> McaUpdateState.Failed(decision.reason, retryable = false)
        }

        McaUpdateEvent.DownloadStarted -> when (state) {
            is McaUpdateState.Available -> McaUpdateState.Downloading(state.manifest, 0L)
            // Already downloading, ready, or nothing available: ignore, so a double tap cannot start two downloads.
            else -> state
        }

        is McaUpdateEvent.Progress -> when (state) {
            is McaUpdateState.Downloading -> state.copy(bytesSoFar = event.bytesSoFar.coerceAtLeast(state.bytesSoFar))
            else -> state
        }

        is McaUpdateEvent.Downloaded -> when (state) {
            is McaUpdateState.Downloading -> McaUpdateState.Ready(state.manifest, event.path)
            else -> state
        }

        is McaUpdateEvent.Failed -> when (state) {
            is McaUpdateState.Ready -> state
            else -> McaUpdateState.Failed(event.reason, event.retryable)
        }

        McaUpdateEvent.Reset -> McaUpdateState.Idle
    }

    /** The only states from which the installer may be launched. */
    fun canInstall(state: McaUpdateState): Boolean = state is McaUpdateState.Ready
}
