package com.muyuchat.mca.agent.gui

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.tools.GuiActionOutcome
import com.muyuchat.mca.agent.tools.GuiOutcomeMeta
import com.muyuchat.mca.agent.tools.RecoveryDirective
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AgentL2GuiAutonomousReplanTest {

    @Test
    fun `executeWithReplanning filters out verified sub-goals and completes without replaying them`() = runBlocking {
        val initialPlan = GuiTaskPlan(
            skillId = "settings_nav",
            goal = "open display settings",
            targetPackage = "com.android.settings",
            maxSteps = 10,
            maxLlmCalls = 2,
            subGoals = listOf(
                GuiSubGoal(
                    id = "s1_launch",
                    title = "launch settings",
                    actionKind = GuiActionKind.LaunchApp("com.android.settings"),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "settings_open"
                ),
                GuiSubGoal(
                    id = "s2_missing_entry",
                    title = "tap old label",
                    actionKind = GuiActionKind.TapTarget(listOf("旧显示入口")),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "display_open",
                    recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
                )
            )
        )
        val settingsObs = obs(
            pkg = "com.android.settings",
            gen = 1L,
            nodes = listOf(node(0, "显示与亮度", y = 200, clickable = true))
        )
        val displayObs = obs(
            pkg = "com.android.settings",
            gen = 2L,
            nodes = listOf(node(0, "亮度", y = 200), node(1, "深色模式", y = 320))
        )
        val dispatchedIds = mutableListOf<String>()
        var capturedRequest: GuiReplanRequest? = null

        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                dispatchedIds += req.subGoalId
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", settingsObs)
                    req.argumentsJson.contains("\"read\"") -> GuiStepResponse.Success("read", "{}", settingsObs)
                    req.argumentsJson.contains("显示与亮度") -> GuiStepResponse.Success("tapped", "{}", displayObs)
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )

        val result = engine.executeWithReplanning(
            initialPlan = initialPlan,
            replanGenerator = { req ->
                capturedRequest = req
                // Intentionally echo verified s1_launch; engine must filter it out and never replay it.
                AgentL2GuiPlanner.parseAndValidate(
                    """
                    {
                      "version": 1,
                      "goal": "open display settings",
                      "maxSteps": 10,
                      "steps": [
                        {"id": "s1_launch", "action": "launch", "target": "com.android.settings"},
                        {"id": "s2_alt_entry", "action": "tap", "target": "显示与亮度", "expected": "page_changed"}
                      ]
                    }
                    """.trimIndent()
                )
            },
            maxReplans = 1
        )

        assertTrue("expected Completed, got $result", result is GuiExecutionResult.Completed)
        val done = result as GuiExecutionResult.Completed
        assertEquals(1, done.llmCallsUsed)
        assertEquals("s1_launch must be dispatched exactly once", 1, dispatchedIds.count { it == "s1_launch" })
        assertTrue(dispatchedIds.contains("s2_alt_entry"))
        assertNotNull(capturedRequest)
        assertEquals(listOf("s1_launch"), capturedRequest!!.verifiedSubGoalIds)
        assertEquals(listOf("s2_missing_entry"), capturedRequest!!.remainingSubGoalIds)
        assertFalse(capturedRequest!!.hadSideEffects)
        assertEquals(settingsObs, capturedRequest!!.latestObservation)
        assertTrue(done.stepsExecuted >= 2)
    }

    @Test
    fun `rejected replan escalates cleanly preserving verifiedSubGoalIds and execution metadata`() = runBlocking {
        val initialPlan = GuiTaskPlan(
            skillId = "rejected_replan",
            goal = "navigate",
            targetPackage = "com.example.app",
            maxSteps = 8,
            maxLlmCalls = 2,
            subGoals = listOf(
                GuiSubGoal(
                    id = "step_launch",
                    title = "launch",
                    actionKind = GuiActionKind.LaunchApp("com.example.app"),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "foreground"
                ),
                GuiSubGoal(
                    id = "step_tap",
                    title = "tap missing",
                    actionKind = GuiActionKind.TapTarget(listOf("不存在")),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "done",
                    recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
                )
            )
        )
        val screen = obs("com.example.app", 3L, listOf(node(0, "主页", y = 200)))
        var replanCalls = 0
        val engine = AgentL2GuiEngine(
            dispatcher = { GuiStepResponse.Success("launched", "{}", screen) }
        )

        val result = engine.executeWithReplanning(
            initialPlan = initialPlan,
            replanGenerator = {
                replanCalls += 1
                GuiPlanParseResult.Rejected("UNKNOWN_ACTION", "bad action")
            },
            maxReplans = 2
        )

        assertEquals(1, replanCalls)
        assertTrue("expected EscalateToL3, got $result", result is GuiExecutionResult.EscalateToL3)
        val esc = result as GuiExecutionResult.EscalateToL3
        assertEquals(listOf("step_launch"), esc.verifiedSubGoalIds)
        assertEquals(listOf("step_tap"), esc.remainingSubGoals)
        assertEquals(1, esc.stepsExecuted)
        assertEquals(0, esc.llmCallsUsed)
        assertFalse(esc.hadSideEffects)
        assertTrue(esc.executedStepSummaries.any { it.contains("step_launch") })
        assertTrue(esc.lastObservation.contains("主页"))
    }

    @Test
    fun `hadSideEffects true blocks auto-replanning and escalates honestly`() = runBlocking {
        val initialPlan = GuiTaskPlan(
            skillId = "side_effect_guard",
            goal = "mutating step then missing target",
            targetPackage = "com.example.app",
            maxSteps = 8,
            maxLlmCalls = 2,
            subGoals = listOf(
                GuiSubGoal(
                    id = "step_mutate",
                    title = "mutating launch",
                    actionKind = GuiActionKind.LaunchApp("com.example.app"),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "foreground",
                    isSideEffecting = true
                ),
                GuiSubGoal(
                    id = "step_missing",
                    title = "tap missing",
                    actionKind = GuiActionKind.TapTarget(listOf("不存在")),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "done",
                    recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
                )
            )
        )
        var replanInvoked = false
        val engine = AgentL2GuiEngine(
            dispatcher = { GuiStepResponse.Success("ok", "{}", obs("com.example.app", 1L, listOf(node(0, "页")))) }
        )

        val result = engine.executeWithReplanning(
            initialPlan = initialPlan,
            replanGenerator = {
                replanInvoked = true
                null
            },
            maxReplans = 2
        )

        assertFalse("must NEVER auto-replan over unknown/prior side effects", replanInvoked)
        assertTrue(result is GuiExecutionResult.EscalateToL3)
        val esc = result as GuiExecutionResult.EscalateToL3
        assertTrue(esc.hadSideEffects)
        assertEquals(listOf("step_mutate"), esc.verifiedSubGoalIds)
    }

    @Test
    fun `replan returning only already-verified steps or zero LLM budget escalates without re-execution`() = runBlocking {
        val screen = obs("com.example.app", 1L, listOf(node(0, "页")))
        val basePlan = GuiTaskPlan(
            skillId = "budget_check",
            goal = "test",
            targetPackage = "com.example.app",
            maxSteps = 6,
            maxLlmCalls = 0,
            subGoals = listOf(
                GuiSubGoal("s1", "launch", GuiActionKind.LaunchApp("com.example.app"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok"),
                GuiSubGoal("s2", "miss", GuiActionKind.TapTarget(listOf("缺失")), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok")
            )
        )
        var replanCalls = 0
        val engine = AgentL2GuiEngine(dispatcher = { GuiStepResponse.Success("ok", "{}", screen) })

        val zeroBudgetResult = engine.executeWithReplanning(
            initialPlan = basePlan,
            replanGenerator = { replanCalls += 1; null }
        )
        assertEquals(0, replanCalls)
        assertTrue(zeroBudgetResult is GuiExecutionResult.EscalateToL3)

        val onlyVerifiedResult = engine.executeWithReplanning(
            initialPlan = basePlan.copy(maxLlmCalls = 2),
            replanGenerator = {
                replanCalls += 1
                AgentL2GuiPlanner.parseAndValidate(
                    """{"version":1,"goal":"test","steps":[{"id":"s1","action":"launch","target":"com.example.app"}]}"""
                )
            }
        )
        assertEquals(1, replanCalls)
        assertTrue(onlyVerifiedResult is GuiExecutionResult.EscalateToL3)
        assertEquals(0, (onlyVerifiedResult as GuiExecutionResult.EscalateToL3).llmCallsUsed)
    }

    @Test
    fun `pageChangeWaiter is invoked with current package, windowId, and 900ms timeout on battery transition`() = runBlocking {
        val plan = AgentL2GuiSkills.planOpenBatterySettings("打开电池设置")
        val settingsTop = obs("com.android.settings", 1L, listOf(node(0, "省电与电池", y = 400, clickable = true)), windowId = 7)
        val staleTransition = obs("com.android.settings", 2L, listOf(node(0, "显示与亮度", y = 200)), windowId = 7)
        val batteryPage = obs(
            "com.miui.securitycenter",
            3L,
            listOf(
                node(0, "省电与电池", y = 200),
                node(1, "剩余电量 82%", y = 320),
                node(2, "耗电排行", y = 440, clickable = true)
            ),
            windowId = 9
        )
        val waiterCalls = mutableListOf<Triple<String, Int, Long>>()
        var readCalls = 0
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", settingsTop)
                    req.argumentsJson.contains("\"read\"") -> {
                        readCalls += 1
                        GuiStepResponse.Success("read", "{}", if (readCalls == 1) settingsTop else batteryPage)
                    }
                    req.argumentsJson.contains("省电与电池") -> GuiStepResponse.Success("tapped", "{}", staleTransition)
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            },
            pageChangeWaiter = { pkg, windowId, timeoutMs ->
                waiterCalls += Triple(pkg, windowId, timeoutMs)
                true
            }
        )

        val result = engine.execute(plan)
        assertTrue("expected Completed, got $result", result is GuiExecutionResult.Completed)
        assertEquals(listOf(Triple("com.android.settings", 7, 900L)), waiterCalls)
    }

    @Test
    fun `CancellationException from replanGenerator and pageChangeWaiter propagates untouched`() = runBlocking {
        val basePlan = GuiTaskPlan(
            skillId = "cancel_replan",
            goal = "test",
            targetPackage = "com.example.app",
            maxSteps = 6,
            maxLlmCalls = 2,
            subGoals = listOf(
                GuiSubGoal("s1", "miss", GuiActionKind.TapTarget(listOf("缺失")), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok")
            )
        )
        val replanEngine = AgentL2GuiEngine(
            dispatcher = { GuiStepResponse.Success("ok", "{}", obs("com.example.app", 1L, listOf(node(0, "主页")))) }
        )
        try {
            replanEngine.executeWithReplanning(
                initialPlan = basePlan,
                replanGenerator = { throw CancellationException("replan cancelled") }
            )
            fail("expected CancellationException from replanGenerator")
        } catch (expected: CancellationException) {
            assertEquals("replan cancelled", expected.message)
        }

        val waiterPlan = AgentL2GuiSkills.planOpenBatterySettings("打开电池设置")
        val settingsTop = obs("com.android.settings", 1L, listOf(node(0, "省电与电池", y = 400, clickable = true)), windowId = 3)
        val staleTransition = obs("com.android.settings", 2L, listOf(node(0, "WLAN", y = 200)), windowId = 3)
        val waiterEngine = AgentL2GuiEngine(
            dispatcher = { req ->
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", settingsTop)
                    req.argumentsJson.contains("\"read\"") -> GuiStepResponse.Success("read", "{}", settingsTop)
                    else -> GuiStepResponse.Success("tapped", "{}", staleTransition)
                }
            },
            pageChangeWaiter = { _, _, _ -> throw CancellationException("wait cancelled") }
        )
        try {
            waiterEngine.execute(waiterPlan)
            fail("expected CancellationException from pageChangeWaiter")
        } catch (expected: CancellationException) {
            assertEquals("wait cancelled", expected.message)
        }
    }

    @Test
    fun `scroll refreshes observation once after STALE_SCREEN block instead of escalating immediately`() = runBlocking {
        val staleObs = obs("com.android.settings", 1L, listOf(node(0, "WLAN", y = 100)), windowId = 1)
        val freshObs = obs("com.android.settings", 2L, listOf(node(0, "关于平板", y = 300)), windowId = 1)
        val afterScrollObs = obs("com.android.settings", 3L, listOf(node(0, "声音与振动", y = 300, clickable = true)), windowId = 1)
        var calls = mutableListOf<String>()
        var scrollAttempts = 0
        val plan = GuiTaskPlan(
            skillId = "stale_scroll_recovery",
            goal = "打开声音设置",
            targetPackage = "com.android.settings",
            maxSteps = 8,
            maxLlmCalls = 1,
            subGoals = listOf(
                GuiSubGoal("s1", "launch", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok"),
                GuiSubGoal("s2", "scroll", GuiActionKind.Scroll(forward = true, maxScrolls = 2), postcondition = GuiPostcondition.ScrollProgressedOrFound(emptyList()), expectedEvidence = "ok")
            )
        )
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                when {
                    req.argumentsJson.contains("\"launch\"") -> {
                        calls += "launch"
                        GuiStepResponse.Success(
                            summary = "launched",
                            dataJson = "{}",
                            observation = staleObs,
                            guiMeta = GuiOutcomeMeta(GuiActionOutcome.STALE_SCREEN, RecoveryDirective.SWITCH_STRATEGY, 0, false, true, "sig1", emptyList(), "stale_after_launch")
                        )
                    }
                    req.argumentsJson.contains("\"read\"") -> {
                        calls += "read"
                        GuiStepResponse.Success(
                            summary = "read",
                            dataJson = "{}",
                            observation = freshObs,
                            guiMeta = GuiOutcomeMeta(GuiActionOutcome.SATISFIED, RecoveryDirective.CONTINUE, 0, false, true, "sig2", emptyList(), "observed")
                        )
                    }
                    req.argumentsJson.contains("\"scroll\"") -> {
                        scrollAttempts += 1
                        calls += "scroll#$scrollAttempts"
                        if (scrollAttempts == 1) {
                            GuiStepResponse.Failure("GUI_STALE_SCREEN_BLOCKED", "stale", guiOutcome = GuiActionOutcome.STALE_SCREEN)
                        } else {
                            GuiStepResponse.Success(
                                summary = "scrolled",
                                dataJson = "{}",
                                observation = afterScrollObs,
                                guiMeta = GuiOutcomeMeta(GuiActionOutcome.SATISFIED, RecoveryDirective.CONTINUE, 0, false, true, "sig3", emptyList(), "scrolled")
                            )
                        }
                    }
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )
        val result = engine.execute(plan)
        assertTrue("expected Completed after stale refresh, got $result (calls=$calls)", result is GuiExecutionResult.Completed)
        assertEquals(listOf("launch", "read", "scroll#1", "read", "scroll#2"), calls)
    }

    private fun obs(
        pkg: String,
        gen: Long,
        nodes: List<A11yNode>,
        windowId: Int = 0
    ) = GuiObservationSnapshot(
        displayId = 0,
        sessionKey = "run-replan",
        packageName = pkg,
        appVersionCode = 100L,
        generation = gen,
        windowId = windowId,
        nodes = nodes,
        rawText = nodes.joinToString("\n") { it.text }
    )

    private fun node(
        index: Int,
        text: String,
        y: Int = index * 100,
        clickable: Boolean = false
    ) = A11yNode(
        index = index,
        depth = 0,
        text = text,
        desc = "",
        cls = "android.widget.TextView",
        rect = A11yRect(20, y, 400, 70),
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
