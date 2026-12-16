package com.muyuchat.feature.dsh.workspace.ui

import com.muyuchat.core.dsh.contract.startup.DshStartupStage
import com.muyuchat.feature.dsh.workspace.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure presentation rules of the DSH Starting shell.
 *
 * The bar and the stage label are a fixed mapping of the runtime owner's recorded startup
 * boundaries, never of elapsed time; waiting seconds only drive an informational counter and a
 * slow-start hint, never a timeout or a stage advance.
 */
class DshStartingProgressTest {

    @Test
    fun `no observed stage starts at the smallest honest fraction`() {
        assertEquals(0.08f, DshStartingProgress.fraction(null), 0f)
        assertEquals(DshStartingProgress.PREPARING_FRACTION, DshStartingProgress.fraction(null), 0f)
    }

    @Test
    fun `each recorded startup boundary maps to its documented fraction`() {
        assertEquals(0.25f, DshStartingProgress.fraction(DshStartupStage.NODE_PROCESS_ALIVE), 0f)
        assertEquals(0.45f, DshStartingProgress.fraction(DshStartupStage.PORT_LISTENING), 0f)
        assertEquals(0.60f, DshStartingProgress.fraction(DshStartupStage.HTTP_AUTHENTICATED), 0f)
        assertEquals(0.78f, DshStartingProgress.fraction(DshStartupStage.PLUGINS_LOADED), 0f)
        assertEquals(0.92f, DshStartingProgress.fraction(DshStartupStage.FIRST_FRAME_RENDERED), 0f)
    }

    @Test
    fun `fractions rise with the recorded stage order and never claim completion`() {
        val ordered = listOf(
            null,
            DshStartupStage.NODE_PROCESS_ALIVE,
            DshStartupStage.PORT_LISTENING,
            DshStartupStage.HTTP_AUTHENTICATED,
            DshStartupStage.PLUGINS_LOADED,
            DshStartupStage.FIRST_FRAME_RENDERED
        )
        val fractions = ordered.map(DshStartingProgress::fraction)
        assertEquals("fractions must be non-decreasing in stage order", fractions.sorted(), fractions)
        assertEquals("every boundary must be distinguishable", fractions.size, fractions.distinct().size)
        assertTrue(
            "the shell never claims 0% (stalled) or 100% (the official page owns that)",
            fractions.all { it > 0f && it < 1f }
        )
    }

    @Test
    fun `every stage maps to its own localized label resource`() {
        assertEquals(
            R.string.dsh_workspace_screen_starting_stage_preparing,
            DshStartingProgress.stageLabelRes(null)
        )
        assertEquals(
            R.string.dsh_workspace_screen_starting_stage_node_alive,
            DshStartingProgress.stageLabelRes(DshStartupStage.NODE_PROCESS_ALIVE)
        )
        assertEquals(
            R.string.dsh_workspace_screen_starting_stage_port_listening,
            DshStartingProgress.stageLabelRes(DshStartupStage.PORT_LISTENING)
        )
        assertEquals(
            R.string.dsh_workspace_screen_starting_stage_http_authenticated,
            DshStartingProgress.stageLabelRes(DshStartupStage.HTTP_AUTHENTICATED)
        )
        assertEquals(
            R.string.dsh_workspace_screen_starting_stage_plugins_loaded,
            DshStartingProgress.stageLabelRes(DshStartupStage.PLUGINS_LOADED)
        )
        assertEquals(
            R.string.dsh_workspace_screen_starting_stage_first_frame,
            DshStartingProgress.stageLabelRes(DshStartupStage.FIRST_FRAME_RENDERED)
        )
        val labels = listOf(null, *DshStartupStage.entries.toTypedArray())
            .map(DshStartingProgress::stageLabelRes)
        assertEquals("each stage needs distinct copy", labels.size, labels.distinct().size)
    }

    @Test
    fun `slow start hint appears only after twelve seconds and stays a hint`() {
        assertFalse(DshStartingProgress.slowStartHintVisible(-1))
        assertFalse(DshStartingProgress.slowStartHintVisible(0))
        assertFalse("12 seconds is still the normal first-start budget", DshStartingProgress.slowStartHintVisible(12))
        assertTrue(DshStartingProgress.slowStartHintVisible(13))
        assertTrue(DshStartingProgress.slowStartHintVisible(60))
    }

    @Test
    fun `elapsed counter stays hidden until a full second has passed`() {
        assertFalse(DshStartingProgress.elapsedVisible(-1))
        assertFalse(DshStartingProgress.elapsedVisible(0))
        assertTrue(DshStartingProgress.elapsedVisible(1))
        assertTrue(DshStartingProgress.elapsedVisible(13))
    }
}
