package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.core.agent.runtime.testing.AgentTestFixtures
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * V2.6 dispatch safety regression tests covering:
 * - strict semantic classification of `device.screen` / `device.virtual_screen` actions and keys,
 * - empty page signature duplicate side-effect blocking,
 * - navigation tap behavior across page transitions vs same-page duplicates vs unsatisfied retries,
 * - approval-resume identity/epoch/revision/interjection/page checks through `AgentUnifiedDispatchGuard`,
 * - unknown side-effect non-replay.
 */
class AgentV26DispatchSafetyTest {

    private val codec = StrictAgentJsonCodec()

    private fun newGuard(): Pair<AgentUnifiedDispatchGuard, AgentInterjectionQueues> {
        val queues = AgentInterjectionQueues(wallClockMillis = { 100L })
        val guard = AgentUnifiedDispatchGuard(
            interjectionQueues = queues,
            guiGuard = AgentLoopGuiGuard(codec),
            codec = codec
        )
        return guard to queues
    }

    private fun envelope(dataInnerJson: String): String =
        """{"schemaVersion":1,"ok":true,"data":$dataInnerJson}"""

    @Test
    fun readOnlyOrNavScreenActionClassifiesActionsAndNavigationKeysStrictly() {
        val (guard, _) = newGuard()

        // Read-only and navigation actions allowed to repeat.
        assertTrue(guard.isReadOnlyOrNavScreenAction("device.screen", """{"action":"read"}"""))
        assertTrue(guard.isReadOnlyOrNavScreenAction("device.screen", """{"action":"screenshot"}"""))
        assertTrue(guard.isReadOnlyOrNavScreenAction("device.screen", """{"action":"scroll","forward":true}"""))
        assertTrue(guard.isReadOnlyOrNavScreenAction("device.screen", """{"action":"back"}"""))
        assertTrue(guard.isReadOnlyOrNavScreenAction("device.screen", """{"action":"home"}"""))
        assertTrue(guard.isReadOnlyOrNavScreenAction("device.virtual_screen", """{"action":"see"}"""))
        assertTrue(guard.isReadOnlyOrNavScreenAction("device.virtual_screen", """{"action":"status"}"""))
        assertTrue(guard.isReadOnlyOrNavScreenAction("device.virtual_screen", """{"action":"swipe","x":1,"y":1,"x2":2,"y2":2}"""))

        // Only explicit navigation keys qualify.
        for (navKey in listOf("BACK", "HOME", "RECENTS", "APP_SWITCH", "VOLUME_UP", "VOLUME_DOWN", "back")) {
            assertTrue(
                "Expected nav key $navKey to be read-only/nav",
                guard.isReadOnlyOrNavScreenAction(
                    "device.virtual_screen",
                    """{"action":"key","key":"$navKey"}"""
                )
            )
        }

        // Commit/unknown/missing keys are conservatively non-read-only (side-effecting).
        for (commitKeyArgs in listOf(
            """{"action":"key","key":"ENTER"}""",
            """{"action":"key","key":"DPAD_CENTER"}""",
            """{"action":"key","key":"POWER"}""",
            """{"action":"key","key":""}""",
            """{"action":"key"}""",
            """{"action":"key","key":123}"""
        )) {
            assertFalse(
                "Expected $commitKeyArgs to NOT be read-only/nav",
                guard.isReadOnlyOrNavScreenAction("device.virtual_screen", commitKeyArgs)
            )
            assertTrue(
                "Expected $commitKeyArgs to be mutating",
                guard.isMutatingScreenAction("device.virtual_screen", commitKeyArgs)
            )
        }

        // `status` is valid read-only only on `device.virtual_screen`.
        assertFalse(guard.isReadOnlyOrNavScreenAction("device.screen", """{"action":"status"}"""))

        // Mutating actions and all taps are never classified as read-only/nav.
        assertFalse(guard.isReadOnlyOrNavScreenAction("device.screen", """{"action":"input","text":"hi"}"""))
        assertFalse(guard.isReadOnlyOrNavScreenAction("device.screen", """{"action":"tap","text":"省电与电池"}"""))
        assertFalse(guard.isReadOnlyOrNavScreenAction("device.screen", """{"action":"tap","x":100,"y":200}"""))
        assertFalse(guard.isReadOnlyOrNavScreenAction("device.screen", """{"action":"launch","text":"com.android.settings"}"""))
        assertFalse(guard.isReadOnlyOrNavScreenAction("device.virtual_screen", """{"action":"open","pkg":"com.android.settings"}"""))
        assertFalse(guard.isReadOnlyOrNavScreenAction("device.virtual_screen", """{"action":"close"}"""))
        assertFalse(guard.isReadOnlyOrNavScreenAction("device.screen", """not-json"""))
        assertFalse(guard.isReadOnlyOrNavScreenAction("workspace.write_text", """{"action":"read"}"""))
    }

    @Test
    fun mutatingScreenActionDetectsInputCommitKeysAndKeywordsWithoutSubstringFalsePositives() {
        val (guard, _) = newGuard()

        assertTrue(guard.isMutatingScreenAction("device.screen", """{"action":"input","text":"hello"}"""))
        assertTrue(guard.isMutatingScreenAction("device.screen", """{"action":"launch","text":"Settings"}"""))
        assertTrue(guard.isMutatingScreenAction("device.virtual_screen", """{"action":"open","pkg":"com.android.settings"}"""))
        assertTrue(guard.isMutatingScreenAction("device.virtual_screen", """{"action":"close"}"""))

        for (label in listOf(
            "发送", "提交", "删除", "确认", "购买", "支付", "付款", "转账", "卸载", "清除",
            "Send", "Submit order", "Delete", "Confirm", "Pay now", "Buy", "Uninstall", "Clear", "Remove", "OK"
        )) {
            assertTrue(
                "Expected tap label '$label' to be flagged mutating",
                guard.isMutatingScreenAction("device.screen", """{"action":"tap","text":"$label"}""")
            )
        }

        // Benign words containing "ok" and navigation labels must not false-positive as commit keywords.
        for (label in listOf("省电与电池", "显示与亮度", "book", "lookup", "token")) {
            assertFalse(
                "Expected tap label '$label' to NOT match commit keywords",
                guard.isMutatingScreenAction("device.screen", """{"action":"tap","text":"$label"}""")
            )
        }
    }

    @Test
    fun repeatedReadAndNavKeysAllowedWhileEmptyPageSignatureBlocksDuplicateSideEffects() = runTest {
        val (guard, _) = newGuard()
        val live = AgentTestFixtures.run(taskId = "task-v26", state = AgentRunState.RUNNING)
            .copy(revision = 3L, epoch = 2L)

        // Read/nav actions stay repeatable even when caller marks sideEffecting = true.
        val navCalls = listOf(
            "device.screen" to """{"action":"read"}""",
            "device.screen" to """{"action":"screenshot"}""",
            "device.screen" to """{"action":"scroll","forward":true}""",
            "device.screen" to """{"action":"back"}""",
            "device.screen" to """{"action":"home"}""",
            "device.virtual_screen" to """{"action":"see"}""",
            "device.virtual_screen" to """{"action":"status"}""",
            "device.virtual_screen" to """{"action":"key","key":"BACK"}"""
        )
        for ((tool, args) in navCalls) {
            guard.recordPostDispatch(
                runId = live.runId,
                toolKey = tool,
                normalizedArgumentsJson = args,
                result = AgentToolResult(
                    status = AgentToolResultStatus.SUCCEEDED,
                    summary = "ok",
                    dataJson = envelope("""{"guiOutcome":"SATISFIED","pageSignature":""}""")
                ),
                sideEffecting = true,
                preDispatchPageSignature = ""
            )
            val replay = guard.checkPreDispatch(
                UnifiedPreDispatchRequest(
                    runId = live.runId,
                    taskId = live.taskId,
                    expectedRevision = live.revision,
                    toolKey = tool,
                    normalizedArgumentsJson = args,
                    sideEffecting = true,
                    expectedEpoch = live.epoch
                )
            ) { live }
            assertEquals("Expected $tool $args to remain repeatable", UnifiedPreDispatchDecision.Allow, replay)
        }

        // Empty page signature duplicate side-effect must be blocked for key=ENTER, input, and tap.
        for ((tool, args1, args2) in listOf(
            Triple("device.virtual_screen", """{"action":"key","key":"ENTER"}""", """{"key":"ENTER","action":"key"}"""),
            Triple("device.screen", """{"action":"input","text":"42"}""", """{"text":"42","action":"input"}"""),
            Triple("device.screen", """{"action":"tap","text":"确认提交"}""", """{"text":"确认提交","action":"tap"}""")
        )) {
            guard.recordPostDispatch(
                runId = live.runId,
                toolKey = tool,
                normalizedArgumentsJson = args1,
                result = AgentToolResult(
                    status = AgentToolResultStatus.SUCCEEDED,
                    summary = "done",
                    dataJson = envelope("""{"guiOutcome":"SATISFIED","pageSignature":""}""")
                ),
                sideEffecting = true,
                preDispatchPageSignature = ""
            )
            val blocked = guard.checkPreDispatch(
                UnifiedPreDispatchRequest(
                    runId = live.runId,
                    taskId = live.taskId,
                    expectedRevision = live.revision,
                    toolKey = tool,
                    normalizedArgumentsJson = args2,
                    sideEffecting = true,
                    expectedEpoch = live.epoch
                )
            ) { live }
            assertTrue("Expected duplicate $tool $args2 to be blocked", blocked is UnifiedPreDispatchDecision.Block)
            assertEquals(
                UnifiedDispatchBlockReason.DUPLICATE_SIDE_EFFECT,
                (blocked as UnifiedPreDispatchDecision.Block).reason
            )
        }
    }

    @Test
    fun approvalResumeChecksIdentityEpochRevisionInterjectionAndPageChange() = runTest {
        val (guard, queues) = newGuard()
        val live = AgentTestFixtures.run(taskId = "task-appr", state = AgentRunState.RUNNING)
            .copy(revision = 7L, epoch = 4L)
        val args = """{"action":"tap","text":"Submit"}"""

        fun req(
            runId: String = live.runId,
            taskId: String = live.taskId,
            expectedRevision: Long = live.revision,
            expectedEpoch: Long = live.epoch,
            chatSessionId: String? = null,
            expectedChatSessionId: String? = null
        ) = UnifiedPreDispatchRequest(
            runId = runId,
            taskId = taskId,
            expectedRevision = expectedRevision,
            toolKey = "device.screen",
            normalizedArgumentsJson = args,
            sideEffecting = true,
            chatSessionId = chatSessionId,
            expectedRunChatSessionId = expectedChatSessionId,
            expectedEpoch = expectedEpoch
        )

        // Identity mismatch (task/run/session).
        val wrongTask = guard.checkPreDispatch(req(taskId = "other-task")) { live }
        assertEquals(UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH, (wrongTask as UnifiedPreDispatchDecision.Block).reason)

        val wrongSession = guard.checkPreDispatch(
            req(chatSessionId = "chat-b", expectedChatSessionId = "chat-a")
        ) { live }
        assertEquals(UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH, (wrongSession as UnifiedPreDispatchDecision.Block).reason)

        // Epoch mismatch.
        val wrongEpoch = guard.checkPreDispatch(req(expectedEpoch = 3L)) { live }
        assertEquals(UnifiedDispatchBlockReason.RUN_IDENTITY_MISMATCH, (wrongEpoch as UnifiedPreDispatchDecision.Block).reason)

        // Revision regression.
        val regressed = guard.checkPreDispatch(req(expectedRevision = 8L)) { live }
        assertEquals(UnifiedDispatchBlockReason.RUN_STALE_REVISION, (regressed as UnifiedPreDispatchDecision.Block).reason)

        // Non-RUNNING state (e.g., cancelled/paused while approval was in flight).
        val paused = guard.checkPreDispatch(req()) { live.copy(state = AgentRunState.PAUSED) }
        assertEquals(UnifiedDispatchBlockReason.RUN_NOT_DISPATCHABLE, (paused as UnifiedPreDispatchDecision.Block).reason)

        // Interjection arriving before approved command dispatches.
        queues.offerEntryWithMetadata(live.runId, "cmd-ij", "cancel submit", 101L, taskId = live.taskId)
        val interjected = guard.checkPreDispatch(req()) { live }
        assertEquals(UnifiedDispatchBlockReason.INTERJECTED_BEFORE_DISPATCH, (interjected as UnifiedPreDispatchDecision.Block).reason)
        queues.drain(live.runId)

        // Seed page A, dispatch once, verify same-page duplicate blocked and page-change allowed.
        guard.recordPostDispatch(
            runId = live.runId,
            toolKey = "device.screen",
            normalizedArgumentsJson = """{"action":"read"}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "page A",
                dataJson = envelope("""{"guiOutcome":"SATISFIED","pageSignature":"page-A"}""")
            ),
            sideEffecting = false
        )
        assertEquals(UnifiedPreDispatchDecision.Allow, guard.checkPreDispatch(req()) { live })

        guard.recordPostDispatch(
            runId = live.runId,
            toolKey = "device.screen",
            normalizedArgumentsJson = args,
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "submitted",
                dataJson = envelope("""{"guiOutcome":"SATISFIED","pageSignature":"page-A"}""")
            ),
            sideEffecting = true,
            preDispatchPageSignature = "page-A"
        )
        val samePageDup = guard.checkPreDispatch(req()) { live }
        assertEquals(UnifiedDispatchBlockReason.DUPLICATE_SIDE_EFFECT, (samePageDup as UnifiedPreDispatchDecision.Block).reason)

        // Moving to a distinct page signature lets an independent action proceed.
        guard.recordPostDispatch(
            runId = live.runId,
            toolKey = "device.screen",
            normalizedArgumentsJson = """{"action":"read"}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "page B",
                dataJson = envelope("""{"guiOutcome":"SATISFIED","pageSignature":"page-B"}""")
            ),
            sideEffecting = false
        )
        assertEquals(UnifiedPreDispatchDecision.Allow, guard.checkPreDispatch(req()) { live })
    }

    @Test
    fun navigationTapAllowsUnsatisfiedRetryAndPageChangeButBlocksSamePageDuplicate() = runTest {
        val (guard, _) = newGuard()
        val live = AgentTestFixtures.run(taskId = "task-nav", state = AgentRunState.RUNNING)
            .copy(revision = 2L, epoch = 1L)
        val tapBattery = """{"action":"tap","text":"省电与电池"}"""
        val req = UnifiedPreDispatchRequest(
            runId = live.runId,
            taskId = live.taskId,
            expectedRevision = live.revision,
            toolKey = "device.screen",
            normalizedArgumentsJson = tapBattery,
            sideEffecting = true,
            expectedEpoch = live.epoch
        )

        guard.recordPostDispatch(
            runId = live.runId,
            toolKey = "device.screen",
            normalizedArgumentsJson = tapBattery,
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "not transitioned yet",
                dataJson = envelope("""{"guiOutcome":"UNSATISFIED","pageSignature":"settings-home"}""")
            ),
            sideEffecting = true,
            preDispatchPageSignature = "settings-home"
        )
        // First UNSATISFIED does not remember side-effect key, so bounded retry is allowed.
        assertEquals(UnifiedPreDispatchDecision.Allow, guard.checkPreDispatch(req) { live })

        // Once SATISFIED on settings-home, exact repeat on settings-home is blocked.
        guard.recordPostDispatch(
            runId = live.runId,
            toolKey = "device.screen",
            normalizedArgumentsJson = tapBattery,
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "opened battery",
                dataJson = envelope("""{"guiOutcome":"SATISFIED","pageSignature":"settings-home"}""")
            ),
            sideEffecting = true,
            preDispatchPageSignature = "settings-home"
        )
        val dup = guard.checkPreDispatch(req) { live }
        assertEquals(UnifiedDispatchBlockReason.DUPLICATE_SIDE_EFFECT, (dup as UnifiedPreDispatchDecision.Block).reason)
    }

    @Test
    fun unknownSideEffectBlocksAutomaticReplayAndRequestsReview() = runTest {
        val (guard, _) = newGuard()
        val live = AgentTestFixtures.run(taskId = "task-unk", state = AgentRunState.RUNNING)
            .copy(revision = 4L, epoch = 1L)
        val payArgs = """{"action":"tap","text":"Pay"}"""

        val post = guard.recordPostDispatch(
            runId = live.runId,
            toolKey = "device.screen",
            normalizedArgumentsJson = payArgs,
            result = AgentToolResult(
                status = AgentToolResultStatus.UNKNOWN,
                summary = "tool timed out during payment",
                possibleSideEffects = true
            ),
            sideEffecting = true,
            preDispatchPageSignature = "checkout-v1"
        )
        assertEquals(AgentTaskVerificationStatus.UNKNOWN_SIDE_EFFECT, post.verificationReport.status)

        val replaySamePage = guard.checkPreDispatch(
            UnifiedPreDispatchRequest(
                runId = live.runId,
                taskId = live.taskId,
                expectedRevision = live.revision,
                toolKey = "device.screen",
                normalizedArgumentsJson = payArgs,
                sideEffecting = true,
                expectedEpoch = live.epoch
            )
        ) { live }
        assertTrue(replaySamePage is UnifiedPreDispatchDecision.Block)
        assertEquals(
            UnifiedDispatchBlockReason.DUPLICATE_SIDE_EFFECT,
            (replaySamePage as UnifiedPreDispatchDecision.Block).reason
        )
    }
}
