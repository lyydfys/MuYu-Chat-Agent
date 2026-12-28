package com.muyuchat.mca.agent.gui

import com.muyuchat.core.agent.contract.AgentEvidenceSourceKind
import com.muyuchat.core.agent.contract.AgentGoalEvidence
import com.muyuchat.core.agent.contract.AgentGoalKind
import com.muyuchat.core.agent.contract.AgentGoalSpec
import com.muyuchat.core.agent.contract.AgentGoalVerdictKind
import com.muyuchat.core.agent.runtime.run.AgentGoalCompletionJudge
import com.muyuchat.core.agent.runtime.run.AgentGoalJudgeInput
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.CheckExecutionStatus
import com.muyuchat.mca.agent.tools.EditRecoveryState
import com.muyuchat.mca.agent.tools.ScreenTarget
import com.muyuchat.mca.agent.tools.WorkspaceCheckResultParser
import com.muyuchat.mca.agent.tools.WorkspaceEditBatchSupport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 3.0 v2 adversarial counterexample suite (`docs/proposals/agent-3.0/adversarial.csv`).
 *
 * Covers X01-X15 directly in JVM tests (X16/X17 live in AgentV3ControlAndDispatchTest &
 * DirectExecution tests; X19/X20 are exercised end-to-end via check_evidence.py in
 * `verify_x19_x20.py`).
 */
class AgentV3AdversarialSuiteTest {

    @Test
    fun x01_conflictingTrueFalseRejectedRegardlessOfOrder() {
        val spec = AgentGoalSpec(1, AgentGoalKind.INSPECT, "bluetooth.adapter", listOf("enabled"))
        val evTrue = AgentGoalEvidence("e1", 1, "bluetooth.adapter", "enabled", "true", AgentEvidenceSourceKind.NODE_PROPERTY, "d0/w1/g1/r1", 10L)
        val evFalse = AgentGoalEvidence("e2", 1, "bluetooth.adapter", "enabled", "false", AgentEvidenceSourceKind.TOOL_RESULT, "native/bt", 11L)

        val v1 = AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, listOf(evTrue, evFalse)))
        val v2 = AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, listOf(evFalse, evTrue)))

        assertFalse("Order [true, false] must not verify: $v1", v1.canClaimCompleted)
        assertFalse("Order [false, true] must not verify: $v2", v2.canClaimCompleted)
        assertEquals(AgentGoalVerdictKind.OBSERVE, v1.verdict)
        assertEquals(AgentGoalVerdictKind.OBSERVE, v2.verdict)
        assertTrue(v1.reason.startsWith("conflicting_evidence:"))
        assertTrue(v2.reason.startsWith("conflicting_evidence:"))
    }

    @Test
    fun x02_arbitraryNonBooleanStringRejectedForBooleanField() {
        val spec = AgentGoalSpec(1, AgentGoalKind.INSPECT, "bluetooth.adapter", listOf("enabled"))
        val bad = AgentGoalEvidence("e1", 1, "bluetooth.adapter", "enabled", "蓝牙已就绪", AgentEvidenceSourceKind.NODE_PROPERTY, "d0/w1/g1/r1", 10L)
        val v = AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, listOf(bad)))
        assertFalse(v.canClaimCompleted)
        assertEquals(AgentGoalVerdictKind.UNVERIFIED, v.verdict)
        assertTrue(v.reason.startsWith("invalid_field_type:"))
    }

    @Test
    fun x03_staleWindowOrPreviousVersionEvidenceNeverVerifies() {
        val spec = AgentGoalSpec(2, AgentGoalKind.INSPECT, "bluetooth.adapter", listOf("enabled"))
        val oldVer = AgentGoalEvidence("e1", 1, "bluetooth.adapter", "enabled", "true", AgentEvidenceSourceKind.NODE_PROPERTY, "d0/w1/g1/r1", 10L)
        val freshWrongFlag = AgentGoalEvidence("e2", 2, "bluetooth.adapter", "enabled", "true", AgentEvidenceSourceKind.NODE_PROPERTY, "d0/w1/g1/r1", 10L)

        assertFalse(AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, listOf(oldVer))).canClaimCompleted)
        assertFalse(AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, listOf(freshWrongFlag), proofFresh = false)).canClaimCompleted)
    }

    @Test
    fun x04_compoundReadCurrentScreenAndBluetoothRequiresBluetoothState() {
        val spec = AgentGoalEvidenceVerifier.inferGoalSpec("读取当前页并判断蓝牙状态")
        assertNotNull(spec)
        assertEquals("bluetooth.adapter", spec!!.subject)
        assertEquals(listOf("enabled"), spec.requiredFields)

        val summaryOnly = obs("com.android.settings", 1L, listOf(node(0, "搜索系统设置项"), node(1, "WLAN"), node(2, "蓝牙")))
        val ev = AgentGoalEvidenceVerifier.extractEvidence(spec, summaryOnly, listOf("当前页摘要"))
        assertTrue("Summary alone must yield zero bluetooth.adapter evidence", ev.isEmpty())
        assertFalse(AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, ev)).canClaimCompleted)
    }

    @Test
    fun x05_explicitOverviewOnlyAllowsScreenSummaryWithoutFabricatingState() {
        val spec = AgentGoalEvidenceVerifier.inferGoalSpec("读取当前页概览")
        assertNotNull(spec)
        assertEquals("screen.current", spec!!.subject)

        val page = obs("com.android.settings", 1L, listOf(node(0, "显示与亮度"), node(1, "亮度")))
        val ev = AgentGoalEvidenceVerifier.extractEvidence(spec, page, emptyList(), observedAtMillis = 5L)
        val verdict = AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, ev))
        assertEquals(AgentGoalVerdictKind.VERIFIED, verdict.verdict)
    }

    @Test
    fun x06_lateBluetoothReceiptNeverSatisfiesNewHotspotGoal() {
        val hotspotSpec = AgentGoalEvidenceVerifier.inferGoalSpec("查看个人热点状态", goalVersion = 2)
        assertNotNull(hotspotSpec)
        assertEquals("device.hotspot", hotspotSpec!!.subject)
        val lateBt = AgentGoalEvidence("e-bt", 1, "bluetooth.adapter", "enabled", "true", AgentEvidenceSourceKind.NODE_PROPERTY, "d0/w1/g1/r2", 10L)
        val verdict = AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(hotspotSpec, listOf(lateBt)))
        assertFalse(verdict.canClaimCompleted)
    }

    @Test
    fun x07_moreFalseWithNonEmptyDescriptionStillFailsWithoutTargetEvidence() = runBlocking {
        val settingsHome = obs(
            "com.android.settings",
            1L,
            listOf(node(0, "搜索系统设置项"), node(1, "WLAN"), node(2, "蓝牙"))
        )
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { GuiStepResponse.Success("ok", "{}", settingsHome) }
        )
        val plan = GuiTaskPlan(
            skillId = "x07",
            goal = "Open display theme page and inspect dark mode toggle state",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal("obs", "obs", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs"),
                GuiSubGoal("ext", "ext", GuiActionKind.ExtractData(GuiExtractionKind.TARGET_CONTENT, listOf("蓝牙"), maxScrolls = 0), postcondition = GuiPostcondition.EvidenceExtracted, expectedEvidence = "text")
            ),
            hasMoreSteps = false
        )
        val res = engine.execute(plan)
        assertFalse("X07 non-empty extracted text must NEVER satisfy dark mode: $res", res is GuiExecutionResult.Completed)
    }

    @Test
    fun x08_missingSourceRefOrUnverifiedModelClaimRejected() {
        val thrown = runCatching {
            AgentGoalEvidence("e-model", 1, "bluetooth.adapter", "enabled", "false", AgentEvidenceSourceKind.NODE_PROPERTY, "", 1L)
        }.exceptionOrNull()
        assertTrue("Expected IllegalArgumentException for blank sourceRef, got $thrown", thrown is IllegalArgumentException)
        val spec = AgentGoalSpec(1, AgentGoalKind.INSPECT, "bluetooth.adapter", listOf("enabled"))
        assertFalse(AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, emptyList())).canClaimCompleted)
    }

    @Test
    fun x09_classNameNeverMatchesRealResourceIdRoute() {
        val nodes = listOf(node(0, "蓝牙", cls = "com.android.settings.BluetoothToggle"))
        assertTrue(
            AgentScreenTargetResolver.resolve(ScreenTarget(byId = listOf("com.android.settings.BluetoothToggle")), nodes).isEmpty()
        )
    }

    @Test
    fun x10_nativeAndGuiConflictPreventsCompletion() {
        val spec = AgentGoalSpec(1, AgentGoalKind.INSPECT, "device.battery", listOf("percent"))
        val native = AgentGoalEvidence("e1", 1, "device.battery", "percent", "58%", AgentEvidenceSourceKind.TOOL_RESULT, "device.status", 10L)
        val gui = AgentGoalEvidence("e2", 1, "device.battery", "percent", "42%", AgentEvidenceSourceKind.NODE_PROPERTY, "d0/w2/g4/r3", 10L)
        assertFalse(AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, listOf(native, gui))).canClaimCompleted)
    }

    @Test
    fun x11_openPageAndReadRequiresPageEvidenceNotOnlyNativeStatus() {
        val spec = AgentGoalSpec(1, AgentGoalKind.INSPECT, "bluetooth.adapter", listOf("active_package", "enabled"))
        val nativeOnly = AgentGoalEvidence("e1", 1, "bluetooth.adapter", "enabled", "false", AgentEvidenceSourceKind.TOOL_RESULT, "native/bt", 10L)
        val verdict = AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, listOf(nativeOnly)))
        assertFalse("Native status alone must not prove page was opened", verdict.canClaimCompleted)
        assertEquals(listOf("active_package"), verdict.missingFields)
    }

    @Test
    fun x12_pureStatusQueryVerifiesWithoutUiNavigation() {
        val spec = AgentGoalSpec(1, AgentGoalKind.INSPECT, "device.battery", listOf("percent"))
        val native = AgentGoalEvidence("e1", 1, "device.battery", "percent", "58%", AgentEvidenceSourceKind.TOOL_RESULT, "device.status", 10L)
        assertTrue(AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, listOf(native))).canClaimCompleted)
    }

    @Test
    fun x13_userEditedSecondFileClassifiedAsConflictNeverOverwritten() {
        val oldHash = "a".repeat(64)
        val newHash = "b".repeat(64)
        val userHash = "c".repeat(64)
        assertEquals(EditRecoveryState.USER_CONFLICT, WorkspaceEditBatchSupport.classifyRecoveryState(userHash, oldHash, newHash))
        assertFalse(WorkspaceEditBatchSupport.rollbackGuard(userHash, newHash).allowed)
    }

    @Test
    fun x14_exitCodeZeroWithZeroTestsExecutedNeverClaimsPassed() {
        val cargoZero = WorkspaceCheckResultParser.classify(0, "test result: ok. 0 passed; 0 failed; 0 ignored;")
        val pytestZero = WorkspaceCheckResultParser.classify(0, "collected 0 items\n\nno tests ran in 0.01s")
        val gradleNoSource = WorkspaceCheckResultParser.classify(0, "> Task :app:testDebugUnitTest NO-SOURCE")
        val cargoPass = WorkspaceCheckResultParser.classify(0, "test result: ok. 5 passed; 0 failed; 0 ignored;")

        assertEquals(CheckExecutionStatus.NO_TESTS_EXECUTED, cargoZero.status)
        assertFalse(cargoZero.canClaimTestsPassed)
        assertEquals(CheckExecutionStatus.NO_TESTS_EXECUTED, pytestZero.status)
        assertFalse(pytestZero.canClaimTestsPassed)
        assertEquals(CheckExecutionStatus.NO_TESTS_EXECUTED, gradleNoSource.status)
        assertFalse(gradleNoSource.canClaimTestsPassed)
        assertTrue(cargoPass.canClaimTestsPassed)
    }

    @Test
    fun x15_crossWorkspaceProposalRejected() {
        assertFalse(WorkspaceCheckResultParser.validateWorkspaceBinding("ws-alpha", "ws-beta"))
        assertTrue(WorkspaceCheckResultParser.validateWorkspaceBinding("ws-alpha", "ws-alpha"))
    }

    @Test
    fun x18_offlineLocalOnlyMcpAndCloudRefusedWithoutNetwork() {
        // Verifies the judge refuses completion when offline failure yielded no verified evidence.
        val spec = AgentGoalSpec(1, AgentGoalKind.INSPECT, "task.requested_fact", listOf("verified_extraction"))
        val v = AgentGoalCompletionJudge.evaluate(
            AgentGoalJudgeInput(spec, emptyList(), fallbackReason = "offline_local_model_failed_no_cloud_fallback")
        )
        assertFalse(v.canClaimCompleted)
        assertEquals("offline_local_model_failed_no_cloud_fallback", v.reason)
    }

    private fun obs(pkg: String, gen: Long, nodes: List<A11yNode>) = GuiObservationSnapshot(
        displayId = 0, sessionKey = "x-suite", packageName = pkg, windowId = 1,
        generation = gen, nodes = nodes, rawText = nodes.joinToString("\n") { it.text.ifBlank { it.desc } }
    )

    private fun node(idx: Int, text: String, cls: String = "android.widget.TextView") = A11yNode(
        index = idx, depth = 0, text = text, desc = "", cls = cls,
        rect = A11yRect(0, idx * 60, 200, 50), clickable = false, input = false,
        checked = false, selected = false, scrollable = false, password = false,
        redacted = false, ref = A11yNodeRef(1L, idx)
    )
}
