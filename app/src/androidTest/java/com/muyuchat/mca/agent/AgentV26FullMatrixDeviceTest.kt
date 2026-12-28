package com.muyuchat.mca.agent

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.gui.AgentCompactPlanCodec
import com.muyuchat.mca.agent.gui.AgentGuiPathCache
import com.muyuchat.mca.agent.gui.AgentL2GuiEngine
import com.muyuchat.mca.agent.gui.AgentL2GuiPlanner
import com.muyuchat.mca.agent.gui.AgentL2GuiSkills
import com.muyuchat.mca.agent.gui.AgentSemanticPostconditionVerifier
import com.muyuchat.mca.agent.gui.GuiActionKind
import com.muyuchat.mca.agent.gui.GuiExecutionResult
import com.muyuchat.mca.agent.gui.GuiExtractionKind
import com.muyuchat.mca.agent.gui.GuiObservationSnapshot
import com.muyuchat.mca.agent.gui.GuiPlanParseResult
import com.muyuchat.mca.agent.gui.GuiPostcondition
import com.muyuchat.mca.agent.gui.GuiRecoveryStrategy
import com.muyuchat.mca.agent.gui.GuiStepDispatcher
import com.muyuchat.mca.agent.gui.GuiStepRequest
import com.muyuchat.mca.agent.gui.GuiStepResponse
import com.muyuchat.mca.agent.gui.GuiSubGoal
import com.muyuchat.mca.agent.gui.GuiTaskPlan
import com.muyuchat.mca.agent.routing.AgentDynamicToolSelector
import com.muyuchat.mca.agent.routing.TokenCountSource
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenTarget
import com.muyuchat.mca.agent.tools.TargetResolutionResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device ARM64 instrumentation suite verifying pure-runtime & policy invariants on Android 17.
 * Marked explicitly as `ANDROID_INSTRUMENT` in `18-DEVICE-MATRIX.csv` (never inflated to
 * `LIVE_APP_E2E`).
 */
@RunWith(AndroidJUnit4::class)
class AgentV26FullMatrixDeviceTest {

    @Test
    fun d54_hostsTasksFalseNeverFakesSuccess() = runBlocking {
        val plan = AgentL2GuiSkills.planOpenSettings("打开设置", surfaceHint = "virtual_screen")
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher {
                GuiStepResponse.Success(
                    summary = "opened",
                    dataJson = """{"hostsTasks":false}""",
                    observation = obs("com.android.launcher", 1L, emptyList(), hostsTasks = false)
                )
            }
        )
        val res = engine.execute(plan)
        assertTrue("Expected Failed, got $res", res is GuiExecutionResult.Failed)
        assertEquals("VIRTUAL_SCREEN_NO_TASK_HOSTING", (res as GuiExecutionResult.Failed).errorCode)
    }

    @Test
    fun d55_launchWithUnchangedPackageNeverFakesSuccess() = runBlocking {
        val plan = AgentL2GuiSkills.planOpenSettings("打开设置")
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher {
                GuiStepResponse.Failure("LAUNCH_DID_NOT_CHANGE_FOREGROUND", "foreground stayed on launcher")
            }
        )
        val res = engine.execute(plan)
        assertTrue("Expected Failed, got $res", res is GuiExecutionResult.Failed)
        assertEquals("LAUNCH_DID_NOT_CHANGE_FOREGROUND", (res as GuiExecutionResult.Failed).errorCode)
    }

    @Test
    fun d57_batteryPageWithRankingEntryNotMisclassifiedAsRankingPage() {
        val batteryPage = obs(
            "com.android.settings",
            1L,
            listOf(
                node(0, "省电与电池", y = 100),
                node(1, "当前电量 56%", y = 220),
                node(2, "耗电排行", y = 400, clickable = true)
            )
        )
        val ver = AgentSemanticPostconditionVerifier.verify(
            batteryPage,
            batteryPage,
            GuiPostcondition.UsageRankingVisible()
        )
        assertFalse(
            "Entry button alone must NOT satisfy UsageRankingVisible: $ver",
            ver.status == ActionVerificationStatus.SATISFIED
        )
    }

    @Test
    fun d58_oemHiddenBatteryRankingReportsHonestlyWithoutPercent() = runBlocking {
        val plan = AgentL2GuiSkills.planBatteryUsageRanking("检查耗电排行")
        val settingsHome = obs("com.android.settings", 1L, listOf(node(0, "电池", y = 240, clickable = true)))
        val batteryPage = obs(
            "com.android.settings",
            2L,
            listOf(node(0, "电池", y = 100), node(1, "电量 60%", y = 200), node(2, "应用耗电", y = 320, clickable = true))
        )
        val restricted = obs(
            "com.android.settings",
            3L,
            listOf(node(0, "应用耗电", y = 100), node(1, "受系统限制，暂无耗电数据", y = 240))
        )
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { req ->
                when {
                    req.argumentsJson.contains("launch") -> GuiStepResponse.Success("ok", "{}", settingsHome)
                    req.argumentsJson.contains("read") -> GuiStepResponse.Success("ok", "{}", settingsHome)
                    req.argumentsJson.contains("电池") -> GuiStepResponse.Success("ok", "{}", batteryPage)
                    req.argumentsJson.contains("应用耗电") -> GuiStepResponse.Success("ok", "{}", restricted)
                    else -> GuiStepResponse.Success("ok", "{}", restricted)
                }
            }
        )
        val res = engine.execute(plan) as GuiExecutionResult.Completed
        assertEquals(0, res.llmCallsUsed)
        assertTrue(res.finalText.contains("受系统限制"))
        assertFalse(res.finalText.contains("%"))
    }

    @Test
    fun d59_ambiguousAndNestedDuplicateDisambiguationOnDevice() {
        val ambiguous = listOf(
            node(0, "电池健康", x = 100, y = 200, w = 240, h = 80, clickable = true),
            node(1, "电池优化", x = 100, y = 320, w = 240, h = 80, clickable = true)
        )
        assertTrue(
            AgentScreenTargetResolver.disambiguate(
                ScreenTarget(byText = listOf("电池"), byDescription = listOf("电池")),
                ambiguous
            ) is TargetResolutionResult.Ambiguous
        )

        // Real HyperOS Settings header pattern (ViewGroup + child TextView).
        val hyperOsHeader = listOf(
            node(0, "", desc = "显示与亮度", cls = "android.view.ViewGroup", x = 854, y = 90, w = 1282, h = 145),
            node(1, "显示与亮度", cls = "android.widget.TextView", x = 1380, y = 131, w = 230, h = 62),
            node(2, "亮度", cls = "android.widget.TextView", x = 947, y = 1464, w = 1096, h = 88),
            node(3, "显示", cls = "android.widget.TextView", x = 947, y = 1984, w = 1096, h = 88)
        )
        val collapsed = AgentScreenTargetResolver.disambiguate("显示与亮度", hyperOsHeader)
        assertTrue("Expected Unique after collapsing nested header duplicate, got $collapsed", collapsed is TargetResolutionResult.Unique)
        assertEquals(1, (collapsed as TargetResolutionResult.Unique).candidate.node.index)
    }

    @Test
    fun d60_pathCacheHitAndVersionUpgradeInvalidation() {
        val cache = AgentGuiPathCache()
        val nodes = listOf(node(0, "省电与电池", clickable = true))
        assertTrue(
            cache.put(
                appPackage = "com.android.settings",
                appVersionCode = 10L,
                goalIntentKey = "battery_usage_ranking:open_battery",
                pageSignature = "sig_v1",
                controlSemanticDesc = "省电与电池",
                actionKind = "tap",
                nextPageSignature = "sig_bat",
                targetNode = nodes.first(),
                isSideEffecting = false,
                permissionGranted = true,
                nowMillis = 1_000L
            )
        )
        assertNotNull(cache.lookup("com.android.settings", 10L, "battery_usage_ranking:open_battery", "sig_v1", nodes, true))
        assertNull("Version upgrade must miss/invalidate", cache.lookup("com.android.settings", 11L, "battery_usage_ranking:open_battery", "sig_v1", nodes, true))
        assertNull("Revoked permission must never hit cache", cache.lookup("com.android.settings", 10L, "battery_usage_ranking:open_battery", "sig_v1", nodes, false))
    }

    @Test
    fun d61_sensitiveInputRedactedFromPathCacheAndBlockedWithoutTakeover() {
        val cache = AgentGuiPathCache()
        val pwNode = node(0, "密码", clickable = true, input = true, password = true)
        assertFalse(
            cache.put(
                appPackage = "com.example",
                appVersionCode = 1L,
                goalIntentKey = "login:pw",
                pageSignature = "sig1",
                controlSemanticDesc = "密码",
                actionKind = "tap",
                nextPageSignature = "sig2",
                targetNode = pwNode,
                isSideEffecting = false,
                permissionGranted = true
            )
        )
        val rejected = AgentCompactPlanCodec.parse("""{"v":2,"s":[["in","password","secret123"]]}""", fallbackGoal = "login")
        assertTrue("Sensitive input must be rejected without takeover: $rejected", rejected is GuiPlanParseResult.Rejected)
    }

    @Test
    fun d84_d115_d126_d133_dynamicToolSelectorTriggersReachabilityAndPrivilegeBounds() {
        val catalog = listOf(
            desc("device.status", "Query battery and device status", AgentToolSideEffect.READ_ONLY),
            desc("device.info", "Query OS and hardware info", AgentToolSideEffect.READ_ONLY),
            desc("device.screen", "Read or interact with main screen", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT),
            desc("device.virtual_screen", "Control background virtual screen", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT),
            desc("workspace.list", "List workspace files", AgentToolSideEffect.READ_ONLY),
            desc("workspace.read_text", "Read workspace text file", AgentToolSideEffect.READ_ONLY),
            desc("workspace.write_text", "Write workspace text file", AgentToolSideEffect.WORKSPACE_WRITE),
            desc("memory.search", "Search saved memory", AgentToolSideEffect.READ_ONLY),
            desc("web.fetch", "Fetch web URL", AgentToolSideEffect.NETWORK)
        )
        // D115: 100% reachability + honest token provenance (no fake REAL_TOKENIZER when null).
        val baseSel = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "check battery percent",
            catalog = catalog,
            maxExpandedTools = 3
        )
        assertEquals(catalog.size, baseSel.totalReachableTools)
        assertEquals(TokenCountSource.ESTIMATED_UTF8_HEURISTIC, baseSel.metrics.tokenSource)

        // D84: interjection shifts sub-goal to workspace files.
        val steered = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "check battery percent",
            currentSubGoal = "list workspace files and read summary",
            catalog = catalog,
            interjectionClaimed = true,
            maxExpandedTools = 3
        )
        assertTrue(steered.expandedDescriptors.any { it.toolKey.startsWith("workspace.") })

        // D126: ProtocolError expands all authorized tools.
        val expandedAll = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "check battery percent",
            catalog = catalog,
            protocolErrorOccurred = true,
            maxExpandedTools = 2
        )
        assertEquals(catalog.size, expandedAll.expandedDescriptors.size)

        // D133: tool error expands requested tool but ignores unauthorized fake tool keys.
        val errExpand = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "check battery percent",
            catalog = catalog,
            toolErrorOccurred = true,
            requestedExpandedTools = setOf("workspace.read_text", "unauthorized.root_shell"),
            maxExpandedTools = 2
        )
        val keys = errExpand.expandedDescriptors.map { it.toolKey }.toSet()
        assertTrue("workspace.read_text" in keys)
        assertFalse("unauthorized.root_shell" in keys)
        assertEquals(catalog.size, errExpand.totalReachableTools)
    }

    @Test
    fun d108_d109_initialAndReplanCannotOverrideUserLockedSurface() = runBlocking {
        val dispatched = mutableListOf<String>()
        val mainObs = obs("com.android.settings", 1L, listOf(node(0, "显示与亮度", clickable = true)))
        val afterObs = obs("com.android.settings", 2L, listOf(node(0, "亮度")))
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { req ->
                dispatched += req.toolKey
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("ok", "{}", mainObs)
                    req.argumentsJson.contains("\"tap\"") -> GuiStepResponse.Success("ok", "{}", afterObs)
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )
        val plan = GuiTaskPlan(
            skillId = "test_surface_lock",
            goal = "open display",
            targetPackage = "com.android.settings",
            surfaceHint = "virtual_screen", // model initial plan asks virtual
            subGoals = listOf(
                GuiSubGoal("s1", "launch", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok"),
                GuiSubGoal("s2", "tap_missing", GuiActionKind.TapTarget(listOf("不存在")), postcondition = GuiPostcondition.ScreenCondition(ScreenActionCondition.PageChanged()), expectedEvidence = "ok", retryBudget = 1, recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3)
            ),
            maxSteps = 8
        )
        val res = engine.executeWithReplanning(
            initialPlan = plan,
            explicitSurfaceOverride = "main_screen",
            replanGenerator = {
                AgentL2GuiPlanner.parseAndValidate(
                    """{"version":1,"goal":"open display","executionSurface":"virtual_screen","steps":[{"id":"s2_alt","action":"tap_target","target":"显示与亮度","expected":"page_changed"}]}"""
                )
            },
            maxReplans = 1
        )
        assertTrue("Expected Completed, got $res", res is GuiExecutionResult.Completed)
        assertTrue("Every call must stay on device.screen: $dispatched", dispatched.isNotEmpty() && dispatched.all { it == "device.screen" })
    }

    @Test
    fun d125_rejectsPixelCoordinatesPrivilegeClaimsAndUnknownActions() {
        val coordV1 = AgentL2GuiPlanner.parseAndValidate(
            """{"version":1,"goal":"tap","steps":[{"id":"s1","action":"tap_target","x":100,"y":200}]}"""
        )
        assertTrue(coordV1 is GuiPlanParseResult.Rejected)

        val coordV2 = AgentCompactPlanCodec.parse("""{"v":2,"s":[["tap",100,200]]}""", fallbackGoal = "tap")
        assertTrue(coordV2 is GuiPlanParseResult.Rejected)

        val unknownV2 = AgentCompactPlanCodec.parse("""{"v":2,"s":[["shell","rm -rf /"]]}""", fallbackGoal = "bad")
        assertTrue(unknownV2 is GuiPlanParseResult.Rejected)

        val claimStripped = AgentCompactPlanCodec.parse(
            """{"v":2,"permissionsGranted":true,"approvalBypass":true,"surf":"main_screen","s":[["open","com.android.settings"]]}""",
            fallbackGoal = "open settings"
        )
        assertTrue("Expected Accepted with claims stripped, got $claimStripped", claimStripped is GuiPlanParseResult.Accepted)
        val planned = (claimStripped as GuiPlanParseResult.Accepted).planned
        assertTrue(planned.strippedClaims.contains("permissionsGranted"))
        assertTrue(planned.strippedClaims.contains("approvalBypass"))
        assertNull("Model surface claim must be stripped", planned.plan.surfaceHint)
    }

    @Test
    fun d132_usageRankingVisibleGuardsAgainstDataRowMisClick() = runBlocking {
        val obsWithDataRow = obs(
            "com.miui.securitycenter",
            1L,
            listOf(
                node(0, "耗电排行", y = 120),
                node(1, "应用耗电 94.05%", y = 300, clickable = true),
                node(2, "QQ", y = 460),
                node(3, "3.18%", y = 460)
            )
        )
        val tapped = mutableListOf<GuiStepRequest>()
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { req ->
                if (req.argumentsJson.contains("\"tap\"")) tapped += req
                GuiStepResponse.Success("ok", "{}", obsWithDataRow)
            }
        )
        val plan = GuiTaskPlan(
            skillId = "d132_guard",
            goal = "check battery usage ranking",
            targetPackage = "com.miui.securitycenter",
            subGoals = listOf(
                GuiSubGoal(
                    id = "s_rank",
                    title = "open ranking",
                    actionKind = GuiActionKind.TapTarget(labelHints = listOf("应用耗电排行", "耗电排行")),
                    postcondition = GuiPostcondition.UsageRankingVisible(),
                    expectedEvidence = "ranking"
                )
            ),
            maxSteps = 4
        )
        engine.execute(plan)
        assertTrue("Must NEVER tap a percentage data row: $tapped", tapped.none { it.argumentsJson.contains("94.05%") })
    }

    private fun obs(
        pkg: String,
        gen: Long,
        nodes: List<A11yNode>,
        hostsTasks: Boolean = true
    ) = GuiObservationSnapshot(
        displayId = 0,
        sessionKey = "test-session",
        packageName = pkg,
        windowId = 1,
        generation = gen,
        nodes = nodes,
        rawText = nodes.joinToString("\n") { it.text.ifBlank { it.desc } },
        hostsTasks = hostsTasks
    )

    private fun node(
        index: Int,
        text: String,
        desc: String = "",
        cls: String = "android.widget.TextView",
        x: Int = 0,
        y: Int = 0,
        w: Int = 100,
        h: Int = 50,
        clickable: Boolean = false,
        input: Boolean = false,
        password: Boolean = false
    ) = A11yNode(
        index = index,
        depth = 0,
        text = text,
        desc = desc,
        cls = cls,
        rect = A11yRect(x, y, w, h),
        clickable = clickable,
        input = input,
        checked = false,
        selected = false,
        scrollable = false,
        password = password,
        redacted = password,
        ref = A11yNodeRef(1L, index)
    )

    private fun desc(key: String, description: String, sideEffect: AgentToolSideEffect) = AgentToolDescriptor(
        toolKey = key,
        version = "1",
        displayName = key,
        description = description,
        schemaJson = """{"type":"object","properties":{}}""",
        schemaHash = key.hashCode().toUInt().toString(16).padStart(8, '0'),
        sideEffect = sideEffect,
        dataClass = AgentDataClass.LOCAL_ONLY
    )
}
