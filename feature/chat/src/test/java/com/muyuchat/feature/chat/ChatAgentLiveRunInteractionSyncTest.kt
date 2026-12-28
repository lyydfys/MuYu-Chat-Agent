package com.muyuchat.feature.chat

import com.muyuchat.core.chat.agent.surface.ChatAgentInteractionUi
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatAgentLiveRunInteractionSyncTest {

    @Test
    fun `idle run with no interaction settles immediately without spinning`() {
        val state = nextInteractionSyncState(
            awaitingUser = false,
            outcome = InteractionLoadOutcome(interaction = null, failed = false),
            attemptsUsed = 1
        )
        assertEquals(AgentInteractionSyncState.IDLE, state)
    }

    @Test
    fun `awaiting run with loaded interaction settles to idle`() {
        val interaction = ChatAgentInteractionUi(runId = "run-1", expectedRunRevision = 3L)
        val state = nextInteractionSyncState(
            awaitingUser = true,
            outcome = InteractionLoadOutcome(interaction = interaction, failed = false),
            attemptsUsed = 1
        )
        assertEquals(AgentInteractionSyncState.IDLE, state)
    }

    @Test
    fun `awaiting run polls while under attempt cap then transitions to failed`() {
        assertEquals(
            AgentInteractionSyncState.SYNCING,
            nextInteractionSyncState(
                awaitingUser = true,
                outcome = InteractionLoadOutcome(interaction = null, failed = false),
                attemptsUsed = OVERLAY_INTERACTION_WAIT_ATTEMPTS - 1
            )
        )
        assertEquals(
            AgentInteractionSyncState.FAILED,
            nextInteractionSyncState(
                awaitingUser = true,
                outcome = InteractionLoadOutcome(interaction = null, failed = false),
                attemptsUsed = OVERLAY_INTERACTION_WAIT_ATTEMPTS
            )
        )
    }

    @Test
    fun `loader failure transitions immediately to retryable failed state`() {
        assertEquals(
            AgentInteractionSyncState.FAILED,
            nextInteractionSyncState(
                awaitingUser = true,
                outcome = InteractionLoadOutcome(interaction = null, failed = true),
                attemptsUsed = 1
            )
        )
    }

    @Test
    fun `stop remains available during pause wait and hides only on terminal states`() {
        listOf("QUEUED", "RUNNING", "WAITING_APPROVAL", "WAITING_USER", "PAUSING", "PAUSED", "STOPPING")
            .forEach { token ->
                assertTrue("stop must remain visible for $token", agentLiveRunActions(token, running = token == "RUNNING").showStop)
            }
        listOf("SUCCEEDED", "FAILED", "CANCELLED").forEach { token ->
            assertFalse("stop must hide for terminal token $token", agentLiveRunActions(token, running = false).showStop)
        }
    }

    @Test
    fun `extended S08 status tokens are mapped distinctly`() {
        val source = File(
            projectRoot(),
            "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentRunStatusText.kt"
        ).readText(Charsets.UTF_8)
        listOf(
            "LOADING",
            "REASONING",
            "OBSERVING_SCREEN",
            "EXECUTING_ACTION",
            "VERIFYING",
            "WAITING_APPROVAL",
            "WAITING_TAKEOVER",
            "SUCCEEDED",
            "FAILED",
            "CANCELLED"
        ).forEach { token ->
            assertTrue("expected status token $token mapping", source.contains("\"$token\""))
        }
    }

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }
}
