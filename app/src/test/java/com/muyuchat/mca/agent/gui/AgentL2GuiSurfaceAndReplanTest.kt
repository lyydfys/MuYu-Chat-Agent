package com.muyuchat.mca.agent.gui

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AgentL2GuiSurfaceAndReplanTest {

    @Test
    fun `user virtual_screen is never overridden when replan emits main_screen`() = runBlocking {
        val initialPlan = twoStepPlan(surfaceHint = "virtual_screen")
        val screenObs = obs(pkg = "com.android.settings", gen = 1L, displayId = 2, nodes = listOf(node(0, "显示与亮度", clickable = true)))
        val afterObs = obs(pkg = "com.android.settings", gen = 2L, displayId = 2, nodes = listOf(node(0, "亮度")))
        val dispatchedTools = mutableListOf<String>()
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                dispatchedTools += req.toolKey
                when {
                    req.argumentsJson.contains("\"open\"") -> GuiStepResponse.Success("opened", "{}", screenObs)
                    req.argumentsJson.contains("\"tap\"") -> GuiStepResponse.Success("tapped", "{}", afterObs)
                    else -> GuiStepResponse.Failure("UNEXPECTED", "${req.toolKey}:${req.argumentsJson}")
                }
            }
        )

        val result = engine.executeWithReplanning(
            initialPlan = initialPlan,
            replanGenerator = {
                AgentL2GuiPlanner.parseAndValidate(
                    """
                    {
                      "version": 1,
                      "goal": "open display settings",
                      "executionSurface": "main_screen",
                      "maxSteps": 8,
                      "steps": [
                        {"id": "s1_launch", "action": "launch_app", "target": "com.android.settings"},
                        {"id": "s2_alt", "action": "tap_target", "target": "显示与亮度", "expected": "page_changed"}
                      ]
                    }
                    """.trimIndent()
                )
            },
            maxReplans = 1
        )

        assertTrue("expected Completed, got $result", result is GuiExecutionResult.Completed)
        assertTrue("every dispatch must stay on device.virtual_screen: $dispatchedTools", dispatchedTools.all { it == "device.virtual_screen" })
        assertFalse("must never switch to device.screen", dispatchedTools.contains("device.screen"))
    }

    @Test
    fun `user main_screen is never overridden when replan emits virtual_screen`() = runBlocking {
        val initialPlan = twoStepPlan(surfaceHint = "main_screen")
        val screenObs = obs(pkg = "com.android.settings", gen = 1L, displayId = 0, nodes = listOf(node(0, "显示与亮度", clickable = true)))
        val afterObs = obs(pkg = "com.android.settings", gen = 2L, displayId = 0, nodes = listOf(node(0, "亮度")))
        val dispatchedTools = mutableListOf<String>()
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                dispatchedTools += req.toolKey
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", screenObs)
                    req.argumentsJson.contains("\"tap\"") -> GuiStepResponse.Success("tapped", "{}", afterObs)
                    else -> GuiStepResponse.Failure("UNEXPECTED", "${req.toolKey}:${req.argumentsJson}")
                }
            }
        )

        val result = engine.executeWithReplanning(
            initialPlan = initialPlan,
            replanGenerator = {
                AgentL2GuiPlanner.parseAndValidate(
                    """
                    {
                      "version": 1,
                      "goal": "open display settings",
                      "executionSurface": "virtual_screen",
                      "maxSteps": 8,
                      "steps": [
                        {"id": "s1_launch", "action": "launch_app", "target": "com.android.settings"},
                        {"id": "s2_alt", "action": "tap_target", "target": "显示与亮度", "expected": "page_changed"}
                      ]
                    }
                    """.trimIndent()
                )
            },
            maxReplans = 1
        )

        assertTrue("expected Completed, got $result", result is GuiExecutionResult.Completed)
        assertTrue("every dispatch must stay on device.screen: $dispatchedTools", dispatchedTools.all { it == "device.screen" })
        assertFalse("must never switch to device.virtual_screen", dispatchedTools.contains("device.virtual_screen"))
    }

    @Test
    fun `explicitSurfaceOverride blocks override on initial plan and across replans`() = runBlocking {
        // Case 1: initialPlan asks for main_screen, override freezes virtual_screen, replan asks for main_screen.
        val virtualObs = obs(pkg = "com.android.settings", gen = 1L, displayId = 3, nodes = listOf(node(0, "显示与亮度", clickable = true)))
        val virtualAfter = obs(pkg = "com.android.settings", gen = 2L, displayId = 3, nodes = listOf(node(0, "亮度")))
        val virtualTools = mutableListOf<String>()
        val virtualEngine = AgentL2GuiEngine(
            dispatcher = { req ->
                virtualTools += req.toolKey
                when {
                    req.argumentsJson.contains("\"open\"") -> GuiStepResponse.Success("opened", "{}", virtualObs)
                    req.argumentsJson.contains("\"tap\"") -> GuiStepResponse.Success("tapped", "{}", virtualAfter)
                    else -> GuiStepResponse.Failure("UNEXPECTED", "${req.toolKey}:${req.argumentsJson}")
                }
            }
        )
        val resVirtual = virtualEngine.executeWithReplanning(
            initialPlan = twoStepPlan(surfaceHint = "main_screen"),
            explicitSurfaceOverride = "virtual_screen",
            replanGenerator = {
                AgentL2GuiPlanner.parseAndValidate(
                    """{"version":1,"goal":"g","executionSurface":"main_screen","steps":[{"id":"s2_alt","action":"tap_target","target":"显示与亮度","expected":"page_changed"}]}"""
                )
            }
        )
        assertTrue("expected Completed, got $resVirtual", resVirtual is GuiExecutionResult.Completed)
        assertTrue(virtualTools.isNotEmpty() && virtualTools.all { it == "device.virtual_screen" })

        // Case 2: initialPlan asks for virtual_screen, override freezes main_screen, replan asks for virtual_screen.
        val mainObs = obs(pkg = "com.android.settings", gen = 1L, displayId = 0, nodes = listOf(node(0, "显示与亮度", clickable = true)))
        val mainAfter = obs(pkg = "com.android.settings", gen = 2L, displayId = 0, nodes = listOf(node(0, "亮度")))
        val mainTools = mutableListOf<String>()
        val mainEngine = AgentL2GuiEngine(
            dispatcher = { req ->
                mainTools += req.toolKey
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", mainObs)
                    req.argumentsJson.contains("\"tap\"") -> GuiStepResponse.Success("tapped", "{}", mainAfter)
                    else -> GuiStepResponse.Failure("UNEXPECTED", "${req.toolKey}:${req.argumentsJson}")
                }
            }
        )
        val resMain = mainEngine.executeWithReplanning(
            initialPlan = twoStepPlan(surfaceHint = "virtual_screen"),
            explicitSurfaceOverride = "main_screen",
            replanGenerator = {
                AgentL2GuiPlanner.parseAndValidate(
                    """{"version":1,"goal":"g","executionSurface":"virtual_screen","steps":[{"id":"s2_alt","action":"tap_target","target":"显示与亮度","expected":"page_changed"}]}"""
                )
            }
        )
        assertTrue("expected Completed, got $resMain", resMain is GuiExecutionResult.Completed)
        assertTrue(mainTools.isNotEmpty() && mainTools.all { it == "device.screen" })
    }

    @Test
    fun `latestObs is preserved across safe replan without redundant observe dispatch`() = runBlocking {
        // Test main_screen ("read") and virtual_screen ("see").
        for (surface in listOf("main_screen", "virtual_screen")) {
            val isVirtual = surface == "virtual_screen"
            val observeAction = if (isVirtual) "\"see\"" else "\"read\""
            val launchAction = if (isVirtual) "\"open\"" else "\"launch\""
            val displayId = if (isVirtual) 4 else 0
            val settingsObs = obs(pkg = "com.android.settings", gen = 1L, displayId = displayId, nodes = listOf(node(0, "显示与亮度", clickable = true)))
            val displayObs = obs(pkg = "com.android.settings", gen = 2L, displayId = displayId, nodes = listOf(node(0, "亮度")))
            val dispatched = mutableListOf<GuiStepRequest>()
            val engine = AgentL2GuiEngine(
                dispatcher = { req ->
                    dispatched += req
                    when {
                        req.argumentsJson.contains(launchAction) -> GuiStepResponse.Success("launched", "{}", settingsObs)
                        req.argumentsJson.contains(observeAction) -> GuiStepResponse.Success("observed", "{}", settingsObs)
                        req.argumentsJson.contains("\"tap\"") -> GuiStepResponse.Success("tapped", "{}", displayObs)
                        else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                    }
                }
            )

            val result = engine.executeWithReplanning(
                initialPlan = twoStepPlan(surfaceHint = surface),
                replanGenerator = {
                    AgentL2GuiPlanner.parseAndValidate(
                        """{"version":1,"goal":"open display","steps":[{"id":"s2_alt","action":"tap_target","target":"显示与亮度","expected":"page_changed"}]}"""
                    )
                },
                maxReplans = 1
            )

            assertTrue("expected Completed for $surface, got $result", result is GuiExecutionResult.Completed)
            assertEquals(
                "must NOT redundantly re-dispatch observe ($observeAction) after safe replan on $surface: ${dispatched.map { it.argumentsJson }}",
                0,
                dispatched.count { it.argumentsJson.contains(observeAction) }
            )
            assertEquals(2, (result as GuiExecutionResult.Completed).stepsExecuted)
        }
    }

    @Test
    fun `latestObs is invalidated when surface changes or displayId mismatches or failure is stale_screen`() = runBlocking {
        // Surface changes from null (main_screen) to virtual_screen: must NOT reuse main_screen obs.
        val mainObs = obs(pkg = "com.android.settings", gen = 1L, displayId = 0, nodes = listOf(node(0, "显示与亮度", clickable = true)))
        val virtualObs = obs(pkg = "com.android.settings", gen = 2L, displayId = 5, nodes = listOf(node(0, "显示与亮度", clickable = true)))
        val virtualAfter = obs(pkg = "com.android.settings", gen = 3L, displayId = 5, nodes = listOf(node(0, "亮度")))
        val dispatched = mutableListOf<GuiStepRequest>()
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                dispatched += req
                when {
                    req.toolKey == "device.screen" && req.argumentsJson.contains("\"launch\"") ->
                        GuiStepResponse.Success("launched", "{}", mainObs)
                    req.toolKey == "device.virtual_screen" && req.argumentsJson.contains("\"see\"") ->
                        GuiStepResponse.Success("seen", "{}", virtualObs)
                    req.toolKey == "device.virtual_screen" && req.argumentsJson.contains("\"tap\"") ->
                        GuiStepResponse.Success("tapped", "{}", virtualAfter)
                    else -> GuiStepResponse.Failure("UNEXPECTED", "${req.toolKey}:${req.argumentsJson}")
                }
            }
        )

        val res = engine.executeWithReplanning(
            initialPlan = twoStepPlan(surfaceHint = null),
            explicitSurfaceOverride = null,
            replanGenerator = {
                AgentL2GuiPlanner.parseAndValidate(
                    """{"version":1,"goal":"open display","executionSurface":"virtual_screen","steps":[{"id":"s2_virtual","action":"tap_target","target":"显示与亮度","expected":"page_changed"}]}"""
                )
            },
            maxReplans = 1
        )
        assertTrue("expected Completed, got $res", res is GuiExecutionResult.Completed)
        assertEquals(
            "must dispatch fresh 'see' on virtual_screen after surface switch",
            1,
            dispatched.count { it.toolKey == "device.virtual_screen" && it.argumentsJson.contains("\"see\"") }
        )

        // Mismatched displayId != 0 on main_screen must also force a fresh read.
        val wrongDisplayObs = obs(pkg = "com.android.settings", gen = 1L, displayId = 7, nodes = listOf(node(0, "显示与亮度", clickable = true)))
        val validMainObs = obs(pkg = "com.android.settings", gen = 2L, displayId = 0, nodes = listOf(node(0, "显示与亮度", clickable = true)))
        val mainAfter = obs(pkg = "com.android.settings", gen = 3L, displayId = 0, nodes = listOf(node(0, "亮度")))
        val mainDispatched = mutableListOf<GuiStepRequest>()
        val mainEngine = AgentL2GuiEngine(
            dispatcher = { req ->
                mainDispatched += req
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", wrongDisplayObs)
                    req.argumentsJson.contains("\"read\"") -> GuiStepResponse.Success("read", "{}", validMainObs)
                    req.argumentsJson.contains("\"tap\"") -> GuiStepResponse.Success("tapped", "{}", mainAfter)
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )
        val mainRes = mainEngine.executeWithReplanning(
            initialPlan = twoStepPlan(surfaceHint = "main_screen"),
            replanGenerator = {
                AgentL2GuiPlanner.parseAndValidate(
                    """{"version":1,"goal":"open display","steps":[{"id":"s2_main","action":"tap_target","target":"显示与亮度","expected":"page_changed"}]}"""
                )
            }
        )
        assertTrue("expected Completed, got $mainRes", mainRes is GuiExecutionResult.Completed)
        assertEquals(
            "must re-read when carried observation displayId != 0 on main_screen",
            1,
            mainDispatched.count { it.argumentsJson.contains("\"read\"") }
        )

        // stale_screen escalation reason must also invalidate carried latestObs.
        val staleObs = obs(pkg = "com.android.settings", gen = 1L, displayId = 0, nodes = listOf(node(0, "显示与亮度", clickable = true)))
        val freshObs = obs(pkg = "com.android.settings", gen = 2L, displayId = 0, nodes = listOf(node(0, "显示与亮度", clickable = true)))
        val staleAfter = obs(pkg = "com.android.settings", gen = 3L, displayId = 0, nodes = listOf(node(0, "亮度")))
        val staleDispatched = mutableListOf<GuiStepRequest>()
        var staleReadCount = 0
        val staleEngine = AgentL2GuiEngine(
            dispatcher = { req ->
                staleDispatched += req
                when {
                    req.argumentsJson.contains("\"read\"") -> {
                        staleReadCount += 1
                        GuiStepResponse.Success("read", "{}", if (staleReadCount == 1) staleObs else freshObs)
                    }
                    req.argumentsJson.contains("\"launch\"") ->
                        GuiStepResponse.Failure(
                            errorCode = "stale_screen",
                            safeMessage = "window changed",
                            guiOutcome = com.muyuchat.mca.agent.tools.GuiActionOutcome.REPLAN_REQUIRED
                        )
                    req.argumentsJson.contains("\"tap\"") -> GuiStepResponse.Success("tapped", "{}", staleAfter)
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )
        val stalePlan = GuiTaskPlan(
            skillId = "stale_test",
            goal = "open display",
            targetPackage = "com.android.settings",
            maxSteps = 8,
            maxLlmCalls = 2,
            surfaceHint = "main_screen",
            subGoals = listOf(
                GuiSubGoal("s1_obs", "observe", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs"),
                GuiSubGoal("s2_launch", "launch", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "open")
            )
        )
        val staleRes = staleEngine.executeWithReplanning(
            initialPlan = stalePlan,
            replanGenerator = {
                AgentL2GuiPlanner.parseAndValidate(
                    """{"version":1,"goal":"open display","steps":[{"id":"s3_tap","action":"tap_target","target":"显示与亮度","expected":"page_changed"}]}"""
                )
            }
        )
        assertTrue("expected Completed, got $staleRes", staleRes is GuiExecutionResult.Completed)
        assertEquals(
            "must re-read after stale_screen escalation instead of reusing staleObs",
            2,
            staleDispatched.count { it.argumentsJson.contains("\"read\"") }
        )
    }

    @Test
    fun `incremental continuation executes next bounded batch without replaying verified sub-goals or redundant observe`() = runBlocking {
        val batch1 = GuiTaskPlan(
            skillId = "incremental_nav",
            goal = "open settings then display then dark mode",
            targetPackage = "com.android.settings",
            maxSteps = 10,
            maxLlmCalls = 3,
            surfaceHint = "main_screen",
            subGoals = listOf(
                GuiSubGoal(
                    id = "s1_launch",
                    title = "launch settings",
                    actionKind = GuiActionKind.LaunchApp("com.android.settings"),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "settings_open"
                )
            )
        )
        val settingsObs = obs("com.android.settings", 1L, 0, listOf(node(0, "显示与亮度", clickable = true)))
        val displayObs = obs("com.android.settings", 2L, 0, listOf(node(0, "深色模式", clickable = true)))
        val darkObs = obs(
            "com.android.settings",
            3L,
            0,
            listOf(
                node(0, "深色模式", clickable = true).copy(checkable = true, checked = true),
                node(1, "已开启深色模式")
            )
        )
        val dispatchedIds = mutableListOf<String>()
        val dispatchedTools = mutableListOf<String>()
        val dispatchedArgs = mutableListOf<String>()
        var continuationCalls = 0
        var seenDarkMode = false

        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                dispatchedIds += req.subGoalId
                dispatchedTools += req.toolKey
                dispatchedArgs += req.argumentsJson
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", settingsObs)
                    req.argumentsJson.contains("显示与亮度") -> GuiStepResponse.Success("tapped_display", "{}", displayObs)
                    req.argumentsJson.contains("深色模式") -> {
                        seenDarkMode = true
                        GuiStepResponse.Success("tapped_dark", "{}", darkObs)
                    }
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )

        val result = engine.executeWithReplanning(
            initialPlan = batch1,
            explicitSurfaceOverride = "main_screen",
            isIncompletePlan = { _, obs, _ -> !seenDarkMode && obs != null },
            continuationGenerator = { req ->
                continuationCalls += 1
                assertEquals(listOf("s1_launch"), req.verifiedSubGoalIds)
                assertEquals(settingsObs, req.latestObservation)
                // Deliberately include already-verified s1_launch and opposite surface virtual_screen.
                AgentL2GuiPlanner.parseAndValidate(
                    """
                    {
                      "version": 1,
                      "goal": "continue to dark mode",
                      "executionSurface": "virtual_screen",
                      "maxSteps": 6,
                      "steps": [
                        {"id": "s1_launch", "action": "launch_app", "target": "com.android.settings"},
                        {"id": "s2_display", "action": "tap_target", "target": "显示与亮度", "expected": "page_changed"},
                        {"id": "s3_dark", "action": "tap_target", "target": "深色模式", "expected": "page_changed"}
                      ]
                    }
                    """.trimIndent()
                )
            },
            maxContinuations = 2
        )

        assertTrue("expected Completed, got $result", result is GuiExecutionResult.Completed)
        val done = result as GuiExecutionResult.Completed
        assertEquals(1, continuationCalls)
        assertEquals(1, done.llmCallsUsed)
        assertEquals(3, done.stepsExecuted)
        assertEquals("s1_launch must not replay during continuation", 1, dispatchedIds.count { it == "s1_launch" })
        assertEquals(listOf("s1_launch", "s2_display", "s3_dark"), dispatchedIds)
        assertTrue("continuation must keep main_screen", dispatchedTools.all { it == "device.screen" })
        assertFalse("continuation must reuse latestObs without extra read", dispatchedArgs.any { it.contains("\"read\"") })
    }

    @Test
    fun `incremental continuation is blocked after side effect and propagates CancellationException`() = runBlocking {
        val sideEffectPlan = GuiTaskPlan(
            skillId = "side_effect_batch",
            goal = "mutating batch",
            targetPackage = "com.example.app",
            maxSteps = 6,
            maxLlmCalls = 2,
            subGoals = listOf(
                GuiSubGoal(
                    id = "s1_mutate",
                    title = "mutate",
                    actionKind = GuiActionKind.LaunchApp("com.example.app"),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "ok",
                    isSideEffecting = true
                )
            )
        )
        val screen = obs("com.example.app", 1L, 0, listOf(node(0, "页")))
        var contCalled = false
        val engine = AgentL2GuiEngine(dispatcher = { GuiStepResponse.Success("ok", "{}", screen) })
        val blocked = engine.executeWithReplanning(
            initialPlan = sideEffectPlan,
            isIncompletePlan = { _, _, _ -> true },
            continuationGenerator = { contCalled = true; null }
        )
        assertFalse("must never auto-continue after side-effecting step", contCalled)
        // R03 contract: an incomplete plan whose continuation is blocked by side effects must NOT
        // silently return Completed; it escalates honestly with continuation_blocked_side_effects.
        assertTrue("expected EscalateToL3 after blocked side-effect continuation, got $blocked", blocked is GuiExecutionResult.EscalateToL3)
        assertEquals("continuation_blocked_side_effects", (blocked as GuiExecutionResult.EscalateToL3).reason)

        val safePlan = sideEffectPlan.copy(subGoals = listOf(sideEffectPlan.subGoals.first().copy(isSideEffecting = false)))
        try {
            engine.executeWithReplanning(
                initialPlan = safePlan,
                isIncompletePlan = { _, _, _ -> true },
                continuationGenerator = { throw CancellationException("cont cancelled") }
            )
            fail("expected CancellationException from continuationGenerator")
        } catch (expected: CancellationException) {
            assertEquals("cont cancelled", expected.message)
        }
    }

    @Test
    fun replanAndContinuationAdvanceStepIndexMonotonically() = runBlocking {
        val dispatchedIndices = mutableListOf<Int>()
        val dispatchedArgs = mutableListOf<String>()
        val initialObs = obs(
            "com.android.settings",
            gen = 1L,
            displayId = 0,
            nodes = listOf(node(0, "关于平板", clickable = true))
        )
        var replanCount = 0
        var continuationCount = 0
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { req ->
                dispatchedIndices += req.stepIndex
                dispatchedArgs += req.argumentsJson
                GuiStepResponse.Success("ok", "{}", observation = initialObs)
            }
        )
        val result = engine.executeWithReplanning(
            initialPlan = twoStepPlan(surfaceHint = "main_screen"),
            replanGenerator = {
                replanCount += 1
                GuiPlanParseResult.Accepted(
                    PlannedGuiTask(
                        plan = GuiTaskPlan(
                            skillId = "replanned",
                            goal = "open display settings",
                            targetPackage = "com.android.settings",
                            subGoals = listOf(
                                GuiSubGoal(
                                    id = "s3_tap",
                                    title = "tap about",
                                    actionKind = GuiActionKind.TapTarget(listOf("关于平板")),
                                    postcondition = GuiPostcondition.ToolSucceeded,
                                    expectedEvidence = "tapped"
                                )
                            ),
                            maxSteps = 8
                        ),
                        allowedActions = AgentL2GuiPlanner.CLOSED_ACTION_VOCABULARY,
                        preconditions = emptyList(),
                        evidenceRequirements = emptyList(),
                        completionCriteria = emptyList(),
                        failureStrategy = GuiFailureStrategy.ESCALATE_L3
                    )
                )
            },
            isIncompletePlan = { _, _, verified -> "s4_read" !in verified },
            continuationGenerator = {
                continuationCount += 1
                GuiPlanParseResult.Accepted(
                    PlannedGuiTask(
                        plan = GuiTaskPlan(
                            skillId = "continued",
                            goal = "open display settings",
                            targetPackage = "com.android.settings",
                            subGoals = listOf(
                                GuiSubGoal(
                                    id = "s4_read",
                                    title = "observe page",
                                    actionKind = GuiActionKind.ObserveScreen,
                                    postcondition = GuiPostcondition.ToolSucceeded,
                                    expectedEvidence = "observed"
                                )
                            ),
                            maxSteps = 8
                        ),
                        allowedActions = AgentL2GuiPlanner.CLOSED_ACTION_VOCABULARY,
                        preconditions = emptyList(),
                        evidenceRequirements = emptyList(),
                        completionCriteria = emptyList(),
                        failureStrategy = GuiFailureStrategy.ESCALATE_L3
                    )
                )
            },
            maxReplans = 1,
            maxContinuations = 1
        )
        assertTrue("expected Completed, got $result", result is GuiExecutionResult.Completed)
        assertEquals(1, replanCount)
        assertEquals(1, continuationCount)
        assertEquals(dispatchedIndices.size, dispatchedIndices.distinct().size)
        assertEquals((0 until dispatchedIndices.size).toList(), dispatchedIndices)
        assertTrue("expected replanned s3_tap dispatch, got $dispatchedArgs", dispatchedArgs.any { it.contains("关于平板") })
    }

    private fun twoStepPlan(surfaceHint: String?): GuiTaskPlan = GuiTaskPlan(
        skillId = "surface_test",
        goal = "open display settings",
        targetPackage = "com.android.settings",
        maxSteps = 10,
        maxLlmCalls = 2,
        surfaceHint = surfaceHint,
        subGoals = listOf(
            GuiSubGoal(
                id = "s1_launch",
                title = "launch settings",
                actionKind = GuiActionKind.LaunchApp("com.android.settings"),
                postcondition = GuiPostcondition.ToolSucceeded,
                expectedEvidence = "settings_open"
            ),
            GuiSubGoal(
                id = "s2_missing",
                title = "tap missing entry",
                actionKind = GuiActionKind.TapTarget(listOf("旧显示入口")),
                postcondition = GuiPostcondition.ToolSucceeded,
                expectedEvidence = "display_open",
                recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
            )
        )
    )

    private fun obs(
        pkg: String,
        gen: Long,
        displayId: Int,
        nodes: List<A11yNode>
    ) = GuiObservationSnapshot(
        displayId = displayId,
        sessionKey = "run-surface",
        packageName = pkg,
        appVersionCode = 100L,
        generation = gen,
        windowId = displayId + 1,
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
