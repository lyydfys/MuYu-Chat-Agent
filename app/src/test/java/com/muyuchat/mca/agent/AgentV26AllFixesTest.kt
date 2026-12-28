package com.muyuchat.mca.agent

import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.gui.AgentL2GuiEngine
import com.muyuchat.mca.agent.gui.AgentSemanticPostconditionVerifier
import com.muyuchat.mca.agent.gui.BatteryUsageEntry
import com.muyuchat.mca.agent.gui.GuiActionKind
import com.muyuchat.mca.agent.gui.GuiExecutionResult
import com.muyuchat.mca.agent.gui.GuiExtractionKind
import com.muyuchat.mca.agent.gui.GuiFailureStrategy
import com.muyuchat.mca.agent.gui.GuiObservationSnapshot
import com.muyuchat.mca.agent.gui.GuiPlanParseResult
import com.muyuchat.mca.agent.gui.GuiPostcondition
import com.muyuchat.mca.agent.gui.GuiRecoveryStrategy
import com.muyuchat.mca.agent.gui.GuiStepDispatcher
import com.muyuchat.mca.agent.gui.GuiStepResponse
import com.muyuchat.mca.agent.gui.GuiSubGoal
import com.muyuchat.mca.agent.gui.GuiTaskPlan
import com.muyuchat.mca.agent.gui.PlannedGuiTask
import com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference
import com.muyuchat.mca.agent.live.AgentSurfaceSource
import com.muyuchat.mca.agent.live.AgentTaskExecutionPolicy
import com.muyuchat.mca.agent.tools.AgentScreenErrors
import com.muyuchat.mca.agent.tools.AgentVirtualScreenOutcome
import com.muyuchat.mca.agent.tools.AgentVirtualScreenPort
import com.muyuchat.mca.agent.tools.AgentVirtualScreenTool
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Focused regression tests covering the v2.6 real-device defects fixed in full repair pass. */
class AgentV26AllFixesTest {

    @Test
    fun batteryPercentageDuplicatesFarApartAreDeduplicated_issV26_05() {
        val nodes = listOf(
            node(0, "MCA", y = 300),
            node(1, "82.68%", y = 300),
            node(2, "MCA", y = 620),
            node(3, "82.68%", y = 620),
            node(4, "MCA", y = 900),
            node(5, "9.50%", y = 900)
        )
        val extracted = AgentSemanticPostconditionVerifier.extractBatteryUsageRanking(nodes)
        val merged = LinkedHashMap<String, BatteryUsageEntry>()
        AgentSemanticPostconditionVerifier.mergeBatteryUsageFrame(merged, extracted.entries)
        AgentSemanticPostconditionVerifier.mergeBatteryUsageFrame(merged, extracted.entries)
        val values = merged.values.map { "${it.appName}:${it.metricText}" }
        assertEquals(listOf("MCA:82.68%", "MCA:9.50%"), values)
    }

    @Test
    fun screenToolPreservesStructuredFailureCodes_issV26_07() {
        assertEquals(
            "LAUNCH_DID_NOT_CHANGE_FOREGROUND",
            AgentScreenErrors.codeForFailure("launch_did_not_change_foreground")
        )
        assertEquals("INVALID_LAUNCH_TARGET", AgentScreenErrors.codeForFailure("invalid_launch_target"))
        assertEquals("APP_NOT_FOUND", AgentScreenErrors.codeForFailure("app_not_found: foo"))
        assertEquals("SCREEN_PERMISSION_DENIED", AgentScreenErrors.codeForFailure("permission denied"))
        assertEquals("SCREEN_TIMEOUT", AgentScreenErrors.codeForFailure("wait timed out"))
        assertEquals("APP_NOT_FOUND", AgentScreenErrors.codeForFailure("找不到应用 'wifi settings'。"))
        assertEquals("APP_NOT_FOUND", AgentScreenErrors.codeForFailure("'Foo' 没有可启动的入口"))
        assertEquals("SCROLL_NOT_AVAILABLE", AgentScreenErrors.codeForFailure("nothing on this screen can scroll"))
        assertEquals("SCREEN_UNAVAILABLE", AgentScreenErrors.codeForFailure("random unknown error"))
    }

    @Test
    fun replanAfterFailedExtractorScrollUsesMonotonicStepIndex() = runBlocking {
        val seenIndices = mutableListOf<Int>()
        val obs = GuiObservationSnapshot(
            displayId = 0,
            sessionKey = "main",
            packageName = "com.android.settings",
            windowId = 1,
            generation = 1L,
            nodes = listOf(node(0, "省电与电池", y = 120)),
            rawText = "省电与电池"
        )
        val replanObs = obs.copy(
            generation = 2L,
            nodes = listOf(
                node(0, "省电与电池", y = 120),
                node(1, "AppA", y = 300),
                node(2, "24.5%", y = 300)
            ),
            rawText = "省电与电池\nAppA 24.5%"
        )
        var failScrollOnce = true
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { req ->
                seenIndices += req.stepIndex
                val action = JSONObject(req.argumentsJson).optString("action")
                when {
                    action == "scroll" && failScrollOnce -> {
                        failScrollOnce = false
                        GuiStepResponse.Failure("SCREEN_UNAVAILABLE", "temp failure")
                    }
                    !failScrollOnce -> GuiStepResponse.Success("ok", "{}", observation = replanObs)
                    else -> GuiStepResponse.Success("ok", "{}", observation = obs)
                }
            }
        )
        val initialPlan = GuiTaskPlan(
            skillId = "battery_usage_ranking",
            goal = "check battery usage ranking",
            targetPackage = "com.android.settings",
            surfaceHint = "main_screen",
            subGoals = listOf(
                GuiSubGoal(
                    id = "s0",
                    title = "obs",
                    actionKind = GuiActionKind.ObserveScreen,
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "obs"
                ),
                GuiSubGoal(
                    id = "s1",
                    title = "extract",
                    actionKind = GuiActionKind.ExtractData(GuiExtractionKind.BATTERY_USAGE_RANKING, maxScrolls = 2),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "rank"
                )
            ),
            maxSteps = 8,
            maxLlmCalls = 2
        )
        val replanPlan = initialPlan.copy(
            subGoals = listOf(
                GuiSubGoal(
                    id = "s2",
                    title = "obs2",
                    actionKind = GuiActionKind.ObserveScreen,
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "obs2"
                )
            )
        )
        val result = engine.executeWithReplanning(
            initialPlan = initialPlan,
            replanGenerator = {
                GuiPlanParseResult.Accepted(
                    PlannedGuiTask(
                        plan = replanPlan,
                        allowedActions = setOf("observe"),
                        preconditions = emptyList(),
                        evidenceRequirements = emptyList(),
                        completionCriteria = emptyList(),
                        failureStrategy = GuiFailureStrategy.ESCALATE_L3
                    )
                )
            },
            maxReplans = 1
        )
        assertTrue("Expected Completed after replan, got $result", result is GuiExecutionResult.Completed)
        assertEquals("Every dispatched step index must be strictly unique & monotonic", seenIndices.distinct(), seenIndices)
        assertEquals(listOf(0, 1, 2), seenIndices)
    }

    @Test
    fun batteryExtractorReturnsVisibleRowsWhenScrollUnavailable() = runBlocking {
        val obs = GuiObservationSnapshot(
            displayId = 0,
            sessionKey = "main",
            packageName = "com.miui.securitycenter",
            windowId = 2,
            generation = 1L,
            nodes = listOf(node(0, "MCA", y = 300), node(1, "42.5%", y = 300)),
            rawText = "MCA 42.5%"
        )
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { req ->
                when (JSONObject(req.argumentsJson).optString("action")) {
                    "read" -> GuiStepResponse.Success("read", "{}", observation = obs)
                    "scroll" -> GuiStepResponse.Failure("SCROLL_NOT_AVAILABLE", "nothing on this screen can scroll")
                    else -> GuiStepResponse.Failure("UNEXPECTED", "unexpected")
                }
            }
        )
        val plan = GuiTaskPlan(
            skillId = "battery_usage_ranking",
            goal = "check top 5 battery usage ranking",
            targetPackage = "com.android.settings",
            surfaceHint = "main_screen",
            subGoals = listOf(
                GuiSubGoal(
                    id = "s0",
                    title = "obs",
                    actionKind = GuiActionKind.ObserveScreen,
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "obs"
                ),
                GuiSubGoal(
                    id = "s1",
                    title = "extract",
                    actionKind = GuiActionKind.ExtractData(GuiExtractionKind.BATTERY_USAGE_RANKING, maxScrolls = 3),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "rank"
                )
            ),
            maxSteps = 8
        )
        val result = engine.executeWithReplanning(plan, replanGenerator = null, maxReplans = 0)
        assertTrue("Expected Completed with partial visible ranking, got $result", result is GuiExecutionResult.Completed)
        assertTrue((result as GuiExecutionResult.Completed).finalText.contains("MCA：42.5%"))
    }

    @Test
    fun completionIncludesObservedNodeSummaryInsteadOfBareDone_issV26_25() = runBlocking {
        val obs = GuiObservationSnapshot(
            displayId = 0,
            sessionKey = "main",
            packageName = "com.android.settings",
            windowId = 1,
            generation = 1L,
            nodes = listOf(node(0, "蓝牙", y = 200), node(1, "已开启", y = 300)),
            rawText = "蓝牙\n已开启"
        )
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { GuiStepResponse.Success("read", "{}", observation = obs) }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_incremental",
            goal = "check bluetooth status",
            targetPackage = "com.android.settings",
            surfaceHint = "main_screen",
            subGoals = listOf(
                GuiSubGoal(
                    id = "s0",
                    title = "obs",
                    actionKind = GuiActionKind.ObserveScreen,
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "obs"
                )
            ),
            maxSteps = 4
        )
        val res = engine.executeWithReplanning(plan, replanGenerator = null, maxReplans = 0)
        assertTrue("Expected Completed, got $res", res is GuiExecutionResult.Completed)
        val completed = res as GuiExecutionResult.Completed
        assertTrue("Expected observed text, got: ${completed.finalText}", completed.finalText.contains("蓝牙") && completed.finalText.contains("已开启"))
        assertTrue(completed.evidence.isNotEmpty())
    }

    @Test
    fun batteryLevelExtractorRefusesNonBatteryGoal_issV26_24() = runBlocking {
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { GuiStepResponse.Success("ok", """{"batteryPercent":55,"charging":true}""") }
        )
        val plan = GuiTaskPlan(
            skillId = "replan",
            goal = "open notification settings and inspect alert rules",
            targetPackage = "com.android.settings",
            surfaceHint = "main_screen",
            subGoals = listOf(
                GuiSubGoal(
                    id = "s0",
                    title = "extract",
                    actionKind = GuiActionKind.ExtractData(GuiExtractionKind.BATTERY_LEVEL),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "rules"
                )
            ),
            maxSteps = 4
        )
        val res = engine.executeWithReplanning(plan, replanGenerator = null, maxReplans = 0)
        assertTrue("Expected EscalateToL3 instead of fake battery SUCCEEDED, got $res", res is GuiExecutionResult.EscalateToL3)
    }

    @Test
    fun bilingualEnglishHintMatchesChineseSettingsLabel_issV26_09() = runBlocking {
        val tapped = mutableListOf<String>()
        val settingsObs = GuiObservationSnapshot(
            displayId = 0,
            sessionKey = "main",
            packageName = "com.android.settings",
            windowId = 1,
            generation = 1L,
            nodes = listOf(
                node(0, "WLAN", clickable = true, y = 200),
                node(1, "蓝牙", clickable = true, y = 320),
                node(2, "应用设置", clickable = true, y = 440)
            ),
            rawText = "WLAN\n蓝牙\n应用设置"
        )
        val afterObs = settingsObs.copy(
            generation = 2L,
            nodes = listOf(node(0, "已连接 Wi-Fi", y = 200)),
            rawText = "已连接 Wi-Fi"
        )
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { req ->
                val json = JSONObject(req.argumentsJson)
                val action = json.optString("action")
                if (action == "read") {
                    GuiStepResponse.Success("read", "{}", observation = settingsObs)
                } else {
                    tapped += json.optString("text")
                    GuiStepResponse.Success("tap", "{}", observation = afterObs)
                }
            }
        )
        val plan = GuiTaskPlan(
            skillId = "novel_wifi",
            goal = "open wifi settings",
            targetPackage = "com.android.settings",
            surfaceHint = "main_screen",
            subGoals = listOf(
                GuiSubGoal(
                    id = "s1",
                    title = "observe",
                    actionKind = GuiActionKind.ObserveScreen,
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "observed"
                ),
                GuiSubGoal(
                    id = "s2",
                    title = "open wifi",
                    actionKind = GuiActionKind.TapTarget(labelHints = listOf("wifi")),
                    postcondition = GuiPostcondition.AnyTextPresent(listOf("Wi-Fi", "WLAN"), requirePageChange = true),
                    targetHints = listOf("wifi"),
                    expectedEvidence = "wifi page visible"
                )
            ),
            maxSteps = 6
        )
        val result = engine.executeWithReplanning(plan, replanGenerator = null, maxReplans = 0)
        assertTrue("Expected Completed but got $result", result is GuiExecutionResult.Completed)
        assertEquals(listOf("WLAN"), tapped)
    }

    @Test
    fun landscapeTwoPaneSettingsScrollsSidebarFirst_issV26_14() = runBlocking {
        val scrollRegions = mutableListOf<String>()
        val twoPaneNodes = listOf(
            A11yNode(
                index = 0,
                depth = 1,
                text = "",
                desc = "",
                cls = "androidx.recyclerview.widget.RecyclerView",
                rect = A11yRect(0, 100, 1000, 1900),
                clickable = false,
                input = false,
                checked = false,
                selected = false,
                scrollable = true,
                password = false,
                redacted = false,
                ref = A11yNodeRef(1L, 0)
            ),
            A11yNode(
                index = 1,
                depth = 1,
                text = "",
                desc = "",
                cls = "androidx.recyclerview.widget.RecyclerView",
                rect = A11yRect(1020, 100, 2180, 1900),
                clickable = false,
                input = false,
                checked = false,
                selected = false,
                scrollable = true,
                password = false,
                redacted = false,
                ref = A11yNodeRef(1L, 1)
            ),
            node(2, "WLAN", clickable = true, y = 220)
        )
        val initialObs = GuiObservationSnapshot(
            displayId = 0,
            sessionKey = "main",
            packageName = "com.android.settings",
            windowId = 1,
            generation = 1L,
            nodes = twoPaneNodes,
            rawText = "WLAN",
            widthPx = 3200,
            heightPx = 2136
        )
        val batteryVisibleObs = initialObs.copy(
            generation = 2L,
            nodes = twoPaneNodes + node(3, "省电与电池", clickable = true, y = 500),
            rawText = "WLAN\n省电与电池"
        )
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { req ->
                val json = JSONObject(req.argumentsJson)
                when (json.optString("action")) {
                    "read" -> GuiStepResponse.Success("read", "{}", observation = initialObs)
                    "scroll" -> {
                        scrollRegions += json.optString("regionHint")
                        GuiStepResponse.Success("scroll", "{}", observation = batteryVisibleObs)
                    }
                    "tap" -> GuiStepResponse.Success(
                        "tap",
                        "{}",
                        observation = batteryVisibleObs.copy(
                            generation = 3L,
                            nodes = listOf(node(0, "省电与电池", y = 200), node(1, "剩余电量 65%", y = 320)),
                            rawText = "省电与电池\n剩余电量 65%"
                        )
                    )
                    else -> GuiStepResponse.Failure("UNEXPECTED", "unexpected action")
                }
            }
        )
        val plan = GuiTaskPlan(
            skillId = "battery_usage_ranking",
            goal = "open settings and check battery",
            targetPackage = "com.android.settings",
            surfaceHint = "main_screen",
            subGoals = listOf(
                GuiSubGoal(
                    id = "s1",
                    title = "obs",
                    actionKind = GuiActionKind.ObserveScreen,
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "observed"
                ),
                GuiSubGoal(
                    id = "s2",
                    title = "tap battery",
                    actionKind = GuiActionKind.TapTarget(labelHints = listOf("省电与电池", "电池")),
                    postcondition = GuiPostcondition.BatteryPageReached(listOf("省电与电池", "电池")),
                    recoveryStrategy = GuiRecoveryStrategy.SCROLL_AND_RETRY,
                    targetHints = listOf("省电与电池", "电池"),
                    expectedEvidence = "battery page reached"
                )
            ),
            maxSteps = 8
        )
        val result = engine.executeWithReplanning(plan, replanGenerator = null, maxReplans = 0)
        assertTrue("Expected Completed but got $result", result is GuiExecutionResult.Completed)
        assertEquals(listOf("sidebar"), scrollRegions)
    }

    @Test
    fun virtualScreenDisplayCreateFailedTriggersMismatchPrompt_issV26_20() = runBlocking {
        var publishedMismatch: Triple<String, String, Boolean>? = null
        val tool = AgentVirtualScreenTool(
            port = object : AgentVirtualScreenPort {
                override suspend fun status(sessionKey: String) =
                    AgentVirtualScreenOutcome.Status(false, -1, 0, 0, "no")
                override suspend fun open(
                    sessionKey: String,
                    packageName: String?,
                    width: Int?,
                    height: Int?,
                    dpi: Int?,
                    orientation: String?
                ) = AgentVirtualScreenOutcome.Failed("DISPLAY_CREATE_FAILED", "virtual display failed")
                override suspend fun see(sessionKey: String, waitMs: Long) =
                    AgentVirtualScreenOutcome.Failed("DISPLAY_CREATE_FAILED", "virtual display failed")
                override suspend fun tap(sessionKey: String, x: Int, y: Int) =
                    AgentVirtualScreenOutcome.Failed("DISPLAY_CREATE_FAILED", "virtual display failed")
                override suspend fun swipe(
                    sessionKey: String,
                    x1: Int,
                    y1: Int,
                    x2: Int,
                    y2: Int,
                    durationMs: Int
                ) = AgentVirtualScreenOutcome.Failed("DISPLAY_CREATE_FAILED", "virtual display failed")
                override suspend fun key(sessionKey: String, keyName: String) =
                    AgentVirtualScreenOutcome.Failed("DISPLAY_CREATE_FAILED", "virtual display failed")
                override suspend fun close(sessionKey: String) =
                    AgentVirtualScreenOutcome.Done("closed")
            },
            taskPolicyForRun = {
                AgentTaskExecutionPolicy(
                    fastGuiEnabled = false,
                    surfacePreference = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
                    surfaceSource = AgentSurfaceSource.EXPLICIT_USER_CHOICE,
                    frozenAtMillis = 1L
                )
            },
            mainScreenReady = { true },
            onSurfaceMismatch = { runId, surface, _, canOffer ->
                publishedMismatch = Triple(runId, surface, canOffer)
            }
        )
        val cmd = FrozenToolCommand(
            invocationId = "inv-1",
            runId = "run-vs",
            stepId = "step-1",
            callOrdinal = 0,
            toolKey = AgentVirtualScreenTool.DESCRIPTOR.toolKey,
            toolVersion = AgentVirtualScreenTool.DESCRIPTOR.version,
            schemaHash = AgentVirtualScreenTool.DESCRIPTOR.schemaHash,
            normalizedArgumentsJson = """{"action":"open","pkg":"com.android.settings"}""",
            argumentsHash = "h",
            resourceFingerprint = "rf",
            runEpoch = 1L,
            policyVersion = 1L,
            expiresAtMillis = Long.MAX_VALUE
        )
        val res = tool.execute(
            cmd,
            AgentToolContext(
                taskId = "task-1",
                workspaceId = "ws-1",
                runId = "run-vs",
                stepIndex = 0,
                runEpoch = 1L,
                policyVersion = 1L,
                workspaceReadGranted = false
            )
        )
        assertEquals("EXECUTION_SURFACE_MISMATCH", res.errorCode)
        assertEquals(Triple("run-vs", "virtual_screen", true), publishedMismatch)
    }

    private fun node(
        index: Int,
        text: String,
        clickable: Boolean = false,
        y: Int = 200
    ): A11yNode = A11yNode(
        index = index,
        depth = 1,
        text = text,
        desc = "",
        cls = "android.widget.TextView",
        rect = A11yRect(100, y, 400, 80),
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
