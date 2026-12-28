package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentScreenPageTrackerTest {

    @Test
    fun ignoresClockAndCursorNoiseUnlessGoalReferencesTimeOrNumber() {
        val before = snapshot(
            gen = 1,
            nodes = listOf(
                node(0, "14:32"),
                node(1, "搜索|")
            )
        )
        val after = snapshot(
            gen = 2,
            nodes = listOf(
                node(0, "14:33"),
                node(1, "搜索")
            )
        )

        val diffIgnored = AgentScreenPageTracker.diff(before, after, preserveTimeAndNumbers = false)
        assertTrue(diffIgnored is ScreenPageDiffResult.Diff)
        diffIgnored as ScreenPageDiffResult.Diff
        assertFalse(diffIgnored.pageChanged)
        assertEquals(diffIgnored.beforeSignature, diffIgnored.afterSignature)

        assertTrue(AgentScreenPageTracker.goalReferencesTimeOrNumber("查看当前时间14:33"))
        assertFalse(AgentScreenPageTracker.goalReferencesTimeOrNumber("打开设置页"))

        val diffPreserved = AgentScreenPageTracker.diff(before, after, preserveTimeAndNumbers = true)
        assertTrue(diffPreserved is ScreenPageDiffResult.Diff)
        diffPreserved as ScreenPageDiffResult.Diff
        assertTrue(diffPreserved.pageChanged)
        assertEquals(listOf(0, 1), diffPreserved.changedIndices)
    }

    @Test
    fun rejectsDisplayOrSessionMismatch() {
        val a = snapshot(displayId = 0, sessionKey = "run-a", gen = 1, nodes = emptyList())
        val b = snapshot(displayId = 2, sessionKey = "run-a", gen = 2, nodes = emptyList())
        val c = snapshot(displayId = 0, sessionKey = "run-b", gen = 2, nodes = emptyList())

        assertTrue(AgentScreenPageTracker.diff(a, b) is ScreenPageDiffResult.SessionMismatch)
        assertTrue(AgentScreenPageTracker.diff(a, c) is ScreenPageDiffResult.SessionMismatch)
        assertEquals(
            ActionVerificationStatus.UNKNOWN,
            AgentScreenPageTracker.verifyAction(a, b, ScreenActionCondition.PageChanged()).status
        )
    }

    @Test
    fun pageChangedWithoutTargetIsNeverSatisfied() {
        val before = snapshot(gen = 1, pkg = "com.settings", nodes = listOf(node(0, "主页")))
        val after = snapshot(gen = 2, pkg = "com.settings", nodes = listOf(node(0, "蓝牙")))

        val textCond = AgentScreenPageTracker.verifyAction(
            before, after, ScreenActionCondition.TextPresent("电池")
        )
        assertEquals(ActionVerificationStatus.NOT_SATISFIED, textCond.status)
        assertEquals("page_changed_without_target", textCond.reason)
        assertTrue(textCond.pageChanged)

        val pageChangedWithTarget = AgentScreenPageTracker.verifyAction(
            before, after, ScreenActionCondition.PageChanged(targetText = "电池")
        )
        assertEquals(ActionVerificationStatus.NOT_SATISFIED, pageChangedWithTarget.status)
        assertEquals("page_changed_without_target", pageChangedWithTarget.reason)
    }

    @Test
    fun tracksNoProgressSwitchesAfterTwoFailuresAndRequestsTakeoverOnThird() {
        val tracker = AgentScreenPageTracker()
        val pageA = snapshot(gen = 1, nodes = listOf(node(0, "保存", clickable = true)))
        val pageA2 = snapshot(gen = 2, nodes = listOf(node(0, "保存", clickable = true)))
        val cond = ScreenActionCondition.TextPresent("已保存")

        val step1 = tracker.recordStep("保存", "tap", pageA, pageA2, cond)
        assertEquals(1, step1.noProgressCount)
        assertEquals(RecoveryDirective.CONTINUE, step1.directive)

        val step2 = tracker.recordStep("保存", "tap", pageA, pageA2, cond)
        assertEquals(2, step2.noProgressCount)
        assertEquals(RecoveryDirective.SWITCH_STRATEGY, step2.directive)

        val step3 = tracker.recordStep("保存", "tap", pageA, pageA2, cond)
        assertEquals(3, step3.noProgressCount)
        assertEquals(RecoveryDirective.USER_TAKEOVER, step3.directive)
    }

    @Test
    fun detectsABACycleAndEscalatesToStrategySwitchThenTakeover() {
        val tracker = AgentScreenPageTracker()
        val pageA = snapshot(gen = 1, nodes = listOf(node(0, "页面A")))
        val pageB = snapshot(gen = 2, nodes = listOf(node(0, "页面B")))
        val cond = ScreenActionCondition.TextPresent("目标页面")

        val s1 = tracker.recordStep("item1", "tap", pageA, pageB, cond)
        assertFalse(s1.cycleDetected)
        assertEquals(RecoveryDirective.CONTINUE, s1.directive)

        val s2 = tracker.recordStep("back", "tap", pageB, pageA, cond)
        assertTrue(s2.cycleDetected)
        assertEquals(RecoveryDirective.SWITCH_STRATEGY, s2.directive)

        val s3 = tracker.recordStep("item2", "tap", pageA, pageB, cond)
        assertTrue(s3.cycleDetected)
        assertEquals(RecoveryDirective.USER_TAKEOVER, s3.directive)
    }

    @Test
    fun sideEffectingActionWithUnknownOutcomeHaltsImmediately() {
        val tracker = AgentScreenPageTracker()
        val before = snapshot(gen = 1, nodes = listOf(node(0, "发送", clickable = true)))
        val emptyAfter = snapshot(gen = 2, nodes = emptyList())

        val step = tracker.recordStep(
            targetKey = "发送",
            actionKey = "tap",
            before = before,
            after = emptyAfter,
            condition = ScreenActionCondition.TextPresent("已发送"),
            isSideEffecting = true
        )
        assertEquals(ActionVerificationStatus.UNKNOWN, step.verification.status)
        assertEquals(RecoveryDirective.HALT_VERIFY_SIDE_EFFECT, step.directive)
    }

    @Test
    fun clockScrubberPreservesEmbeddedIds() {
        assertEquals("id123:45", AgentScreenPageTracker.replaceClockTokens("id123:45"))
        assertEquals("<TIME>", AgentScreenPageTracker.replaceClockTokens("上午9:30"))
        assertEquals("Time: <TIME>", AgentScreenPageTracker.replaceClockTokens("Time: 23:59:59 PM"))
        assertEquals("<TIME> 电量 80%", AgentScreenPageTracker.replaceClockTokens("14:32 电量 80%"))
    }

    @Test
    fun classifyOutcomeCoversEveryGuiActionOutcomeBranch() {
        fun recorded(
            status: ActionVerificationStatus,
            cycle: Boolean = false,
            noProgress: Int = 0,
            directive: RecoveryDirective = RecoveryDirective.CONTINUE
        ) = RecordedStepOutcome(
            beforeSignature = "a",
            afterSignature = "b",
            verification = ActionVerification(status, emptyList(), "test", status == ActionVerificationStatus.SATISFIED),
            cycleDetected = cycle,
            noProgressCount = noProgress,
            directive = directive
        )

        assertEquals(
            GuiActionOutcome.UNKNOWN_SIDE_EFFECT,
            classifyOutcome(
                recorded(ActionVerificationStatus.UNKNOWN, directive = RecoveryDirective.HALT_VERIFY_SIDE_EFFECT),
                isSideEffecting = true
            )
        )
        assertEquals(
            GuiActionOutcome.TAKEOVER_REQUIRED,
            classifyOutcome(
                recorded(ActionVerificationStatus.NOT_SATISFIED, noProgress = 3, directive = RecoveryDirective.USER_TAKEOVER),
                isSideEffecting = false
            )
        )
        assertEquals(
            GuiActionOutcome.LOOP_DETECTED,
            classifyOutcome(
                recorded(ActionVerificationStatus.NOT_SATISFIED, cycle = true, noProgress = 1, directive = RecoveryDirective.SWITCH_STRATEGY),
                isSideEffecting = false
            )
        )
        assertEquals(
            GuiActionOutcome.SATISFIED,
            classifyOutcome(
                recorded(ActionVerificationStatus.SATISFIED, noProgress = 0, directive = RecoveryDirective.CONTINUE),
                isSideEffecting = false
            )
        )
        assertEquals(
            GuiActionOutcome.NO_PROGRESS,
            classifyOutcome(
                recorded(ActionVerificationStatus.NOT_SATISFIED, noProgress = 2, directive = RecoveryDirective.SWITCH_STRATEGY),
                isSideEffecting = false
            )
        )
        assertEquals(
            GuiActionOutcome.REPLAN_REQUIRED,
            classifyOutcome(
                recorded(ActionVerificationStatus.NOT_SATISFIED, noProgress = 1, directive = RecoveryDirective.SWITCH_STRATEGY),
                isSideEffecting = false
            )
        )
        assertEquals(
            GuiActionOutcome.UNKNOWN_SIDE_EFFECT,
            classifyOutcome(
                recorded(ActionVerificationStatus.UNKNOWN, noProgress = 1, directive = RecoveryDirective.CONTINUE),
                isSideEffecting = true
            )
        )
        assertEquals(
            GuiActionOutcome.STALE_SCREEN,
            classifyOutcome(
                recorded(ActionVerificationStatus.UNKNOWN, noProgress = 1, directive = RecoveryDirective.CONTINUE),
                isSideEffecting = false
            )
        )
        assertEquals(
            GuiActionOutcome.UNSATISFIED,
            classifyOutcome(
                recorded(ActionVerificationStatus.NOT_SATISFIED, noProgress = 1, directive = RecoveryDirective.CONTINUE),
                isSideEffecting = false
            )
        )
    }

    @Test
    fun guiActionSpecStoresExplicitPostconditionFields() {
        val cond = ScreenActionCondition.AppForeground("com.android.settings")
        val spec = GuiActionSpec(
            sessionKey = "run-1",
            stepId = "step-2",
            actionType = "launch",
            targetApp = "com.android.settings",
            targetControl = null,
            expectedCondition = cond,
            isSideEffecting = false,
            goal = "open settings"
        )
        assertEquals("run-1", spec.sessionKey)
        assertEquals("step-2", spec.stepId)
        assertEquals(cond, spec.expectedCondition)
    }

    private fun snapshot(
        displayId: Int = 0,
        sessionKey: String = "run-1",
        pkg: String = "com.example",
        gen: Long = 1L,
        nodes: List<A11yNode>
    ) = ScreenPageSnapshot(
        displayId = displayId,
        sessionKey = sessionKey,
        packageName = pkg,
        generation = gen,
        nodes = nodes
    )

    private fun node(
        index: Int,
        text: String,
        desc: String = "",
        clickable: Boolean = false
    ) = A11yNode(
        index = index,
        depth = 0,
        text = text,
        desc = desc,
        cls = "android.widget.TextView",
        rect = A11yRect(0, index * 60, 200, 50),
        clickable = clickable,
        input = false,
        checked = false,
        selected = false,
        scrollable = false,
        password = false,
        redacted = false,
        ref = A11yNodeRef(1L, index)
    )
}
