package com.muyuchat.feature.dsh.workspace.ui

import androidx.annotation.StringRes
import com.muyuchat.core.dsh.contract.startup.DshStartupStage
import com.muyuchat.feature.dsh.workspace.R

/**
 * Pure presentation rules of the DSH Starting shell's determinate progress.
 *
 * The fraction is a fixed mapping of the runtime owner's recorded startup boundary, never a
 * time-based estimate: an unproven next boundary keeps the previous fraction, and the bar stops at
 * [FIRST_FRAME_RENDERED_FRACTION] because the READY official page replaces this shell. `null` means
 * "no boundary recorded yet" (payload verification, home seeding and Node launch preparation) and
 * shows the smallest honest fraction instead of 0%, which would read as stalled.
 *
 * No percentage is rendered next to the stage label: these are fixed weights between real
 * boundaries, not a measurement of how much work remains.
 *
 * The slow-start rule is a hint only. The workspace deliberately has no client-side startup
 * timeout, so it never fails, retries or advances a stage by itself.
 */
internal object DshStartingProgress {

    const val PREPARING_FRACTION: Float = 0.08f
    const val NODE_PROCESS_ALIVE_FRACTION: Float = 0.25f
    const val PORT_LISTENING_FRACTION: Float = 0.45f
    const val HTTP_AUTHENTICATED_FRACTION: Float = 0.60f
    const val PLUGINS_LOADED_FRACTION: Float = 0.78f
    const val FIRST_FRAME_RENDERED_FRACTION: Float = 0.92f

    /** Strictly after 12 seconds the "may be slow" hint is shown; exactly 12 is still normal. */
    const val SLOW_START_HINT_AFTER_SECONDS: Int = 12

    fun fraction(stage: DshStartupStage?): Float = when (stage) {
        null -> PREPARING_FRACTION
        DshStartupStage.NODE_PROCESS_ALIVE -> NODE_PROCESS_ALIVE_FRACTION
        DshStartupStage.PORT_LISTENING -> PORT_LISTENING_FRACTION
        DshStartupStage.HTTP_AUTHENTICATED -> HTTP_AUTHENTICATED_FRACTION
        DshStartupStage.PLUGINS_LOADED -> PLUGINS_LOADED_FRACTION
        DshStartupStage.FIRST_FRAME_RENDERED -> FIRST_FRAME_RENDERED_FRACTION
    }

    @StringRes
    fun stageLabelRes(stage: DshStartupStage?): Int = when (stage) {
        null -> R.string.dsh_workspace_screen_starting_stage_preparing
        DshStartupStage.NODE_PROCESS_ALIVE -> R.string.dsh_workspace_screen_starting_stage_node_alive
        DshStartupStage.PORT_LISTENING -> R.string.dsh_workspace_screen_starting_stage_port_listening
        DshStartupStage.HTTP_AUTHENTICATED ->
            R.string.dsh_workspace_screen_starting_stage_http_authenticated
        DshStartupStage.PLUGINS_LOADED -> R.string.dsh_workspace_screen_starting_stage_plugins_loaded
        DshStartupStage.FIRST_FRAME_RENDERED ->
            R.string.dsh_workspace_screen_starting_stage_first_frame
    }

    /** The elapsed counter stays hidden at 0 so no "0 seconds" flashes before the first tick. */
    fun elapsedVisible(elapsedSeconds: Int): Boolean = elapsedSeconds > 0

    fun slowStartHintVisible(elapsedSeconds: Int): Boolean =
        elapsedSeconds > SLOW_START_HINT_AFTER_SECONDS
}
