package com.muyuchat.mca.agent.gui

import com.muyuchat.core.agent.contract.AgentEvidenceSourceKind
import com.muyuchat.core.agent.contract.AgentGoalEvidence
import com.muyuchat.core.agent.contract.AgentGoalKind
import com.muyuchat.core.agent.contract.AgentGoalSpec
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for dual-pane Settings formatting, bounded sidebar->detail scrolling,
 * bidirectional bilingual alias fallback, detail-pane extraction, and read-only post-navigation
 * verification (`ISS-V3-11` / `ISS-V3-12`).
 */
class AgentL2GuiDualPaneAndExtractionTest {

    @Test
    fun compactFormatterLabelsDualPaneRegionsAndExposesNodePropertiesWithinBudget() {
        val nodes = listOf(
            rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
            rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
            rawNode(2, "android.widget.TextView", A11yRect(1400, 130, 200, 60), text = "显示与亮度")
                .copy(resourceId = "com.android.settings:id/action_bar_title"),
            rawNode(3, "android.widget.TextView", A11yRect(180, 400, 220, 60), text = "WLAN"),
            rawNode(4, "android.widget.TextView", A11yRect(180, 560, 220, 60), text = "蓝牙"),
            rawNode(5, "android.widget.Switch", A11yRect(940, 400, 1000, 80), text = "自动调整亮度", clickable = true)
                .copy(checkable = true, checked = true),
            rawNode(6, "android.widget.Switch", A11yRect(940, 520, 1000, 80), text = "深色模式", clickable = true)
                .copy(checkable = true, checked = false, stateDescription = "已关闭"),
            rawNode(7, "android.widget.SeekBar", A11yRect(940, 640, 1000, 80), text = "屏幕亮度")
                .copy(rangeMin = 0f, rangeMax = 100f, rangeCurrent = 0f),
            rawNode(8, "android.widget.TextView", A11yRect(940, 760, 600, 60), text = "位置 0 次")
        )
        val snap = obs("com.android.settings", 3L, nodes, widthPx = 2136, heightPx = 3200)
        val out = AgentCompactObservationFormatter.format(snap, targetHints = listOf("亮度"), maxChars = 800)

        assertTrue(out.text.length <= 800)
        assertEquals("right", out.region)
        assertTrue("expected [header] section marker in:\n${out.text}", out.text.contains("[header]"))
        assertTrue("expected [left-nav] section marker in:\n${out.text}", out.text.contains("[left-nav]"))
        assertTrue("expected [detail] section marker in:\n${out.text}", out.text.contains("[detail]"))
        assertTrue(out.text.contains("自动调整亮度 [ON]"))
        assertTrue(out.text.contains("深色模式 [OFF] [state=已关闭]"))
        assertTrue(out.text.contains("屏幕亮度 [val=0/0..100]"))
        assertTrue(out.text.contains("位置 0 次"))
    }

    @Test
    fun postNavReadOnlyExtractionVerifiesDetailPageAndBluetoothSwitchWithoutMutating() = runBlocking {
        val settingsHome = obs(
            "com.android.settings",
            1L,
            listOf(
                rawNode(0, "android.widget.TextView", A11yRect(40, 100, 400, 60), text = "搜索系统设置项"),
                rawNode(1, "android.widget.TextView", A11yRect(40, 260, 400, 60), text = "WLAN"),
                rawNode(2, "android.widget.LinearLayout", A11yRect(30, 400, 700, 120), clickable = true),
                rawNode(3, "android.widget.TextView", A11yRect(120, 430, 200, 60), text = "蓝牙").copy(parentIndex = 2)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val btDetail = obs(
            "com.android.settings",
            2L,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                // Left sidebar still shows "搜索系统设置项" on a dual-pane tablet!
                rawNode(2, "android.widget.TextView", A11yRect(40, 260, 300, 60), text = "搜索系统设置项"),
                rawNode(3, "android.widget.TextView", A11yRect(40, 400, 200, 60), text = "WLAN"),
                // Right detail pane has the real Bluetooth switch.
                rawNode(4, "android.widget.Switch", A11yRect(906, 246, 1178, 145), desc = "蓝牙", clickable = true)
                    .copy(checkable = true, checked = true)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        var readCalls = 0
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", settingsHome)
                    req.argumentsJson.contains("\"tap\"") -> GuiStepResponse.Success("tapped", "{}", settingsHome)
                    req.argumentsJson.contains("\"read\"") -> {
                        readCalls += 1
                        GuiStepResponse.Success("read", "{}", btDetail)
                    }
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_plan",
            goal = "Open Bluetooth settings and check adapter status",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal("s1", "open", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "open"),
                GuiSubGoal("s2", "tap", GuiActionKind.TapTarget(listOf("蓝牙")), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "tap")
            ),
            hasMoreSteps = false
        )

        val res = engine.executeWithReplanning(
            initialPlan = plan,
            isIncompletePlan = { p, _, _ -> p.hasMoreSteps }
        )
        assertTrue("Expected Completed via bounded post-nav read, got $res", res is GuiExecutionResult.Completed)
        val done = res as GuiExecutionResult.Completed
        assertEquals(1, readCalls)
        assertTrue(done.finalText.contains("蓝牙已开启"))
        assertTrue(done.evidence.any { it.contains("d0/w1/g2/r4") })
    }

    @Test
    fun postNavExtractionNeverFabricatesStateFromTitleOnlyOrSettingsHome() = runBlocking {
        val btTitleOnly = obs(
            "com.android.settings",
            5L,
            listOf(
                rawNode(0, "android.widget.TextView", A11yRect(1400, 130, 160, 60), text = "蓝牙")
                    .copy(resourceId = "com.android.settings:id/action_bar_title")
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val engine = AgentL2GuiEngine(
            dispatcher = { GuiStepResponse.Success("ok", "{}", btTitleOnly) }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_plan",
            goal = "Open Bluetooth settings and check adapter status",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal("s1", "obs", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs")
            ),
            hasMoreSteps = false
        )
        val res = engine.executeWithReplanning(
            initialPlan = plan,
            isIncompletePlan = { p, _, _ -> p.hasMoreSteps }
        )
        assertTrue("Title-only Bluetooth page MUST escalate honestly, got $res", res is GuiExecutionResult.EscalateToL3)
    }

    @Test
    fun postNavExtractionReadsPermissionCountsPreservingZeroValues() = runBlocking {
        val privacyPage = obs(
            "com.miui.securitycenter",
            8L,
            listOf(
                rawNode(0, "android.widget.TextView", A11yRect(926, 255, 415, 111), text = "隐私与安全")
                    .copy(resourceId = "com.miui.securitycenter:id/action_bar_title_expand"),
                rawNode(1, "android.widget.TextView", A11yRect(947, 535, 400, 88), text = "近7天权限使用记录"),
                rawNode(2, "android.widget.TextView", A11yRect(947, 664, 100, 46), text = "位置"),
                rawNode(3, "android.widget.TextView", A11yRect(947, 720, 40, 83), text = "0"),
                rawNode(4, "android.widget.TextView", A11yRect(1552, 664, 100, 46), text = "麦克风"),
                rawNode(5, "android.widget.TextView", A11yRect(1552, 720, 40, 83), text = "3")
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val engine = AgentL2GuiEngine(
            dispatcher = { GuiStepResponse.Success("ok", "{}", privacyPage) }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_plan",
            goal = "Open privacy dashboard and inspect permission usage",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal("s1", "obs", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs")
            ),
            hasMoreSteps = false
        )
        val res = engine.executeWithReplanning(
            initialPlan = plan,
            isIncompletePlan = { p, _, _ -> p.hasMoreSteps }
        )
        assertTrue("Expected Completed with extracted detail lines, got $res", res is GuiExecutionResult.Completed)
        val done = res as GuiExecutionResult.Completed
        assertTrue("Expected 位置 in ${done.finalText}", done.finalText.contains("位置"))
        assertTrue("0 must be preserved as a valid reading: ${done.finalText}", done.finalText.contains("0"))
        assertTrue("Expected 麦克风 in ${done.finalText}", done.finalText.contains("麦克风"))
        assertTrue("Expected 3 in ${done.finalText}", done.finalText.contains("3"))
    }

    @Test
    fun dualPaneScrollProbesSidebarFirstThenFallsBackToMainContent() = runBlocking {
        val scrollRegions = mutableListOf<String>()
        var gen = 1L
        fun frame(marker: String) = obs(
            "com.android.settings",
            gen++,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                rawNode(2, "android.widget.TextView", A11yRect(120, 400, 300, 60), text = marker)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                if (req.argumentsJson.contains("\"scroll\"")) {
                    val region = Regex(""""regionHint"\s*:\s*"([^"]+)"""").find(req.argumentsJson)?.groupValues?.get(1) ?: "auto"
                    scrollRegions += region
                }
                GuiStepResponse.Success("ok", "{}", frame("item_$gen"))
            }
        )
        val plan = GuiTaskPlan(
            skillId = "dual_pane_scroll_test",
            goal = "Find missing item",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal(
                    id = "s1",
                    title = "find missing",
                    actionKind = GuiActionKind.TapTarget(listOf("不存在的特殊设置")),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "found",
                    recoveryStrategy = GuiRecoveryStrategy.SCROLL_AND_RETRY
                )
            ),
            maxSteps = 12
        )
        val res = engine.execute(plan)
        assertTrue(res is GuiExecutionResult.EscalateToL3)
        assertTrue("Expected sidebar first, got $scrollRegions", scrollRegions.firstOrNull() == "sidebar")
        assertTrue("Expected fallback to main_content after bounded sidebar scrolls, got $scrollRegions", "main_content" in scrollRegions)
        assertFalse("Should not spend all 4 scrolls solely in sidebar", scrollRegions.all { it == "sidebar" })
    }

    @Test
    fun bidirectionalChineseSynonymFindsSoundRowWithoutScrollWaste() = runBlocking {
        val settingsHome = obs(
            "com.android.settings",
            1L,
            listOf(
                rawNode(0, "android.widget.LinearLayout", A11yRect(30, 200, 794, 145), clickable = true),
                rawNode(1, "android.widget.TextView", A11yRect(184, 240, 100, 60), text = "声音").copy(parentIndex = 0)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val soundPage = obs(
            "com.android.settings",
            2L,
            listOf(
                rawNode(0, "android.widget.TextView", A11yRect(940, 300, 220, 60), text = "媒体音量"),
                rawNode(1, "android.widget.SeekBar", A11yRect(940, 380, 1000, 80), text = "媒体音量")
                    .copy(rangeMin = 0f, rangeMax = 15f, rangeCurrent = 7f)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val tappedLabels = mutableListOf<String>()
        val scrolls = mutableListOf<String>()
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                when {
                    req.argumentsJson.contains("\"scroll\"") -> {
                        scrolls += req.argumentsJson
                        GuiStepResponse.Success("ok", "{}", settingsHome)
                    }
                    req.argumentsJson.contains("\"tap\"") -> {
                        tappedLabels += req.argumentsJson
                        GuiStepResponse.Success("tapped", "{}", soundPage)
                    }
                    else -> GuiStepResponse.Success("ok", "{}", settingsHome)
                }
            }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_plan",
            goal = "Open sound settings and inspect media volume row",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal("s1", "open", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "open"),
                GuiSubGoal("s2", "find", GuiActionKind.TapTarget(listOf("音量")), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "tap", recoveryStrategy = GuiRecoveryStrategy.SCROLL_AND_RETRY)
            ),
            hasMoreSteps = false
        )
        val res = engine.executeWithReplanning(
            initialPlan = plan,
            isIncompletePlan = { p, _, _ -> p.hasMoreSteps }
        )
        assertTrue("Expected Completed with media volume readout, got $res", res is GuiExecutionResult.Completed)
        assertTrue("Expected zero scrolls when bidirectional alias hits 声音 directly, got $scrolls", scrolls.isEmpty())
        assertTrue(tappedLabels.any { it.contains("声音") })
        assertTrue((res as GuiExecutionResult.Completed).finalText.contains("7/15"))
    }

    @Test
    fun targetContentExtractorScrollsMainContentPaneOnDualPaneScreen() = runBlocking {
        val scrollArgs = mutableListOf<String>()
        val page1 = obs(
            "com.android.settings",
            1L,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                rawNode(2, "android.widget.TextView", A11yRect(940, 400, 300, 60), text = "其他内容")
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val page2 = obs(
            "com.android.settings",
            2L,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                rawNode(2, "android.widget.TextView", A11yRect(940, 400, 300, 60), text = "屏幕刷新率 最高到144Hz")
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val call = AgentL2GuiExtractors.run(
            kind = GuiActionKind.ExtractData(GuiExtractionKind.TARGET_CONTENT, listOf("刷新率"), maxScrolls = 2),
            plan = GuiTaskPlan("extract", "check refresh rate", subGoals = emptyList()),
            initialObs = page1,
            latestToolDataJson = "",
            verifier = AgentSemanticPostconditionVerifier,
            optionalExtractFallback = null,
            baseStepIndex = 0,
            initialLlmCalls = 0,
            signatureOf = { "${it.generation}" },
            scrollOnce = { _, _, _, _, regionHint ->
                scrollArgs += regionHint.orEmpty()
                Result.success(page2)
            },
            onTerminal = { GuiExtractOutcome.Terminal(it) },
            onScrolled = {}
        )
        assertEquals(listOf("main_content"), scrollArgs)
        assertTrue(call.outcome is GuiExtractOutcome.Done)
        assertTrue((call.outcome as GuiExtractOutcome.Done).finalText.contains("144Hz"))
    }

    @Test
    fun semanticMissingOnAlreadySelectedCategoryTriggersBoundedReplanAfterOneTap() = runBlocking {
        val beforeObs = obs(
            "com.android.settings",
            1L,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                rawNode(2, "android.widget.TextView", A11yRect(1400, 130, 260, 60), text = "WLAN")
                    .copy(resourceId = "com.android.settings:id/action_bar_title"),
                rawNode(3, "android.widget.LinearLayout", A11yRect(30, 420, 794, 140), clickable = true),
                rawNode(4, "android.widget.TextView", A11yRect(160, 455, 280, 60), text = "更多连接")
                    .copy(parentIndex = 3)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val afterCategoryTap = obs(
            "com.android.settings",
            2L,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                rawNode(2, "android.widget.TextView", A11yRect(1400, 130, 260, 60), text = "更多连接")
                    .copy(resourceId = "com.android.settings:id/action_bar_title"),
                rawNode(3, "android.widget.LinearLayout", A11yRect(30, 420, 794, 140), clickable = true)
                    .copy(selected = true),
                rawNode(4, "android.widget.TextView", A11yRect(160, 455, 280, 60), text = "更多连接")
                    .copy(parentIndex = 3),
                rawNode(5, "android.widget.TextView", A11yRect(940, 420, 260, 60), text = "个人热点", clickable = true)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val hotspotDetail = obs(
            "com.android.settings",
            3L,
            listOf(
                rawNode(0, "android.widget.TextView", A11yRect(1400, 130, 260, 60), text = "个人热点")
                    .copy(resourceId = "com.android.settings:id/action_bar_title"),
                rawNode(1, "android.widget.Switch", A11yRect(940, 420, 800, 80), text = "个人热点", clickable = true)
                    .copy(checkable = true, checked = false)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val tappedLabels = mutableListOf<String>()
        var replanCalls = 0
        var replanSawHotspot = false
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", beforeObs)
                    req.argumentsJson.contains("更多连接") -> {
                        tappedLabels += "更多连接"
                        GuiStepResponse.Success("tapped", "{}", afterCategoryTap)
                    }
                    req.argumentsJson.contains("个人热点") -> {
                        tappedLabels += "个人热点"
                        GuiStepResponse.Success("tapped", "{}", hotspotDetail)
                    }
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_plan",
            goal = "Open hotspot settings and check status",
            targetPackage = "com.android.settings",
            maxSteps = 10,
            maxLlmCalls = 2,
            subGoals = listOf(
                GuiSubGoal("s1", "open", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "open"),
                GuiSubGoal(
                    id = "s2",
                    title = "open connections",
                    actionKind = GuiActionKind.TapTarget(listOf("更多连接")),
                    postcondition = GuiPostcondition.AnyTextPresent(listOf("便携式热点"), requirePageChange = false),
                    expectedEvidence = "hotspot_entry",
                    retryBudget = 3
                )
            )
        )
        val res = engine.executeWithReplanning(
            initialPlan = plan,
            replanGenerator = { req ->
                replanCalls += 1
                replanSawHotspot = req.latestObservation?.nodes?.any { it.text == "个人热点" } == true
                assertEquals("s1", req.verifiedSubGoalIds.single())
                assertTrue(req.failedReason.startsWith("no_progress:s2:semantic_text_missing"))
                AgentL2GuiPlanner.parseAndValidate(
                    """{"version":1,"goal":"Open hotspot settings and check status","steps":[{"id":"s3_hotspot","action":"tap_target","target":"个人热点","expected":"page_changed"}]}"""
                )
            },
            maxReplans = 1
        )
        assertTrue("Expected Completed after bounded replan, got $res", res is GuiExecutionResult.Completed)
        assertEquals(1, replanCalls)
        assertTrue("Expected replan to receive observed 个人热点 node", replanSawHotspot)
        assertEquals(listOf("更多连接", "个人热点"), tappedLabels)
        assertTrue((res as GuiExecutionResult.Completed).finalText.contains("个人热点已关闭"))
    }

    @Test
    fun sidebarPreSelectedCategorySkipsRedundantTapAndReplansImmediately() = runBlocking {
        val alreadyOpenObs = obs(
            "com.android.settings",
            1L,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                rawNode(2, "android.widget.TextView", A11yRect(1400, 130, 320, 60), text = "手写笔与键盘")
                    .copy(resourceId = "com.android.settings:id/action_bar_title"),
                rawNode(3, "android.widget.LinearLayout", A11yRect(30, 420, 794, 140), clickable = true),
                rawNode(4, "android.widget.TextView", A11yRect(160, 455, 320, 60), text = "手写笔与键盘")
                    .copy(parentIndex = 3),
                rawNode(5, "android.widget.TextView", A11yRect(940, 420, 200, 60), text = "键盘", clickable = true)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val tappedLabels = mutableListOf<String>()
        var replanCalls = 0
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", alreadyOpenObs)
                    req.argumentsJson.contains("\"tap\"") -> {
                        tappedLabels += req.argumentsJson
                        GuiStepResponse.Success("tapped", "{}", alreadyOpenObs)
                    }
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_plan",
            goal = "Open keyboard settings",
            targetPackage = "com.android.settings",
            maxSteps = 8,
            maxLlmCalls = 2,
            subGoals = listOf(
                GuiSubGoal("s1", "open", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "open"),
                GuiSubGoal(
                    id = "s2",
                    title = "tap stylus",
                    actionKind = GuiActionKind.TapTarget(listOf("手写笔与键盘")),
                    postcondition = GuiPostcondition.AnyTextPresent(listOf("输入法"), requirePageChange = false),
                    expectedEvidence = "ime_entry"
                )
            )
        )
        val res = engine.executeWithReplanning(
            initialPlan = plan,
            replanGenerator = { req ->
                replanCalls += 1
                assertEquals("category_already_selected:s2", req.failedReason)
                assertTrue(req.latestObservation?.nodes?.any { it.text == "键盘" } == true)
                AgentL2GuiPlanner.parseAndValidate(
                    """{"version":1,"goal":"Open keyboard settings","steps":[{"id":"s3_keyboard","action":"tap_target","target":"键盘"}]}"""
                )
            },
            maxReplans = 1
        )
        assertTrue("Expected Completed via replan, got $res", res is GuiExecutionResult.Completed)
        assertEquals(1, replanCalls)
        assertEquals(1, tappedLabels.size)
        assertTrue(tappedLabels.single().contains("键盘"))
    }

    @Test
    fun sidebarNotFoundAfterTwoScrollsEscalatesToReplanWithObservedNodes() = runBlocking {
        val scrollRegions = mutableListOf<String>()
        var gen = 1L
        fun settingsFrame(items: List<String>) = obs(
            "com.android.settings",
            gen++,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true)
            ) + items.mapIndexed { idx, label ->
                rawNode(idx + 2, "android.widget.TextView", A11yRect(120, 400 + idx * 160, 320, 60), text = label, clickable = true)
            },
            widthPx = 2136,
            heightPx = 3200
        )
        val frame0 = settingsFrame(listOf("WLAN", "蓝牙"))
        val frame1 = settingsFrame(listOf("显示与亮度", "声音"))
        val frame2 = settingsFrame(listOf("应用设置", "更多设置"))
        val devPage = obs(
            "com.android.settings",
            10L,
            listOf(rawNode(0, "android.widget.Switch", A11yRect(940, 400, 800, 80), text = "USB调试", clickable = true).copy(checkable = true, checked = false)),
            widthPx = 2136,
            heightPx = 3200
        )
        var replanCalls = 0
        var sawMoreSettings = false
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", frame0)
                    req.argumentsJson.contains("\"scroll\"") -> {
                        val region = Regex(""""regionHint"\s*:\s*"([^"]+)"""").find(req.argumentsJson)?.groupValues?.get(1) ?: "auto"
                        scrollRegions += region
                        GuiStepResponse.Success("scrolled", "{}", if (scrollRegions.size == 1) frame1 else frame2)
                    }
                    req.argumentsJson.contains("更多设置") -> GuiStepResponse.Success("tapped", "{}", devPage)
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_plan",
            goal = "Open developer options and check USB debugging",
            targetPackage = "com.android.settings",
            maxSteps = 12,
            maxLlmCalls = 2,
            subGoals = listOf(
                GuiSubGoal("s1", "open", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "open"),
                GuiSubGoal(
                    id = "s2",
                    title = "find dev options",
                    actionKind = GuiActionKind.TapTarget(listOf("开发者选项")),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "dev_page",
                    recoveryStrategy = GuiRecoveryStrategy.SCROLL_AND_RETRY
                )
            )
        )
        val res = engine.executeWithReplanning(
            initialPlan = plan,
            replanGenerator = { req ->
                replanCalls += 1
                assertEquals("sidebar_scroll_target_not_found:s2", req.failedReason)
                sawMoreSettings = req.latestObservation?.nodes?.any { it.text == "更多设置" } == true
                AgentL2GuiPlanner.parseAndValidate(
                    """{"version":1,"goal":"Open developer options and check USB debugging","steps":[{"id":"s3_more","action":"tap_target","target":"更多设置"}]}"""
                )
            },
            maxReplans = 1
        )
        assertTrue("Expected Completed after replan, got $res", res is GuiExecutionResult.Completed)
        assertEquals(listOf("sidebar", "sidebar"), scrollRegions)
        assertEquals(1, replanCalls)
        assertTrue("Expected observed 更多设置 node in replan request", sawMoreSettings)
        val finalText = (res as GuiExecutionResult.Completed).finalText
        assertTrue("Expected USB调试 readout in: $finalText", finalText.contains("USB调试") && (finalText.contains("已关闭") || finalText.contains("[OFF]")))
    }

    @Test
    fun formatVerifiedEvidenceFormatsAllNewDomainSubjectsCleanly() {
        val engine = AgentL2GuiEngine(dispatcher = { GuiStepResponse.Failure("UNUSED", "unused") })
        fun fmt(subject: String, value: String, field: String = "value"): String =
            engine.formatVerifiedEvidence(
                spec = AgentGoalSpec(goalVersion = 1, kind = AgentGoalKind.INSPECT, subject = subject, requiredFields = listOf(field)),
                evidence = listOf(
                    AgentGoalEvidence(
                        evidenceId = "ev1",
                        goalVersion = 1,
                        subject = subject,
                        field = field,
                        typedValue = value,
                        sourceKind = AgentEvidenceSourceKind.NODE_PROPERTY,
                        sourceRef = "d0/w1/g2/r3",
                        observedAtMillis = 1L
                    )
                ),
                obsFallback = "fallback"
            )

        assertEquals("勿扰模式已开启（证据：d0/w1/g2/r3）。", fmt("device.dnd", "true", "enabled"))
        assertEquals("勿扰模式已关闭（证据：d0/w1/g2/r3）。", fmt("device.dnd", "false", "enabled"))
        assertEquals("当前铃声：MiRemix（证据：d0/w1/g2/r3）。", fmt("sound.ringtone", "MiRemix"))
        assertEquals("当前输入法/键盘：Gboard（证据：d0/w1/g2/r3）。", fmt("input.active_keyboard", "Gboard"))
        assertEquals("备份已关闭（证据：d0/w1/g2/r3）。", fmt("device.backup", "false", "enabled"))
        assertEquals("当前屏幕亮度：42/100（证据：d0/w1/g2/r3）。", fmt("display.brightness", "42/100"))
        assertEquals("USB调试已关闭（证据：d0/w1/g2/r3）。", fmt("system.developer_usb_debugging", "false", "enabled"))
        assertEquals("VPN已开启（证据：d0/w1/g2/r3）。", fmt("device.vpn", "true", "enabled"))
        assertEquals("WLAN 已连接（证据：d0/w1/g2/r3）。", fmt("device.wifi_connected", "true", "enabled"))
        val jsonCleaned = fmt("device.privacy_dashboard", """{"location":0,"mic":3}""")
        assertFalse("Must not emit raw JSON braces: $jsonCleaned", jsonCleaned.contains("{") || jsonCleaned.contains("}"))
        assertTrue(jsonCleaned.contains("location=0") && jsonCleaned.contains("mic=3"))
    }

    @Test
    fun compactReplanExecutesInsteadOfDroppingOnCollidingStepIds() = runBlocking {
        val homeObs = obs(
            "com.android.settings",
            1L,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                rawNode(2, "android.widget.TextView", A11yRect(184, 217, 200, 60), text = "WLAN"),
                rawNode(3, "android.widget.TextView", A11yRect(184, 350, 200, 60), text = "蓝牙"),
                rawNode(4, "android.widget.TextView", A11yRect(184, 500, 200, 60), text = "键盘", clickable = true)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val keyboardObs = obs(
            "com.android.settings",
            2L,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                rawNode(2, "android.widget.TextView", A11yRect(184, 217, 200, 60), text = "WLAN"),
                rawNode(3, "android.widget.TextView", A11yRect(184, 350, 200, 60), text = "蓝牙"),
                rawNode(4, "android.widget.TextView", A11yRect(947, 300, 260, 60), text = "当前输入法"),
                rawNode(5, "android.widget.TextView", A11yRect(1500, 300, 260, 60), text = "Gboard")
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val dispatched = mutableListOf<String>()
        var currentObs = homeObs
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                dispatched += "${req.subGoalId}:${req.argumentsJson}"
                if (req.argumentsJson.contains("键盘")) {
                    currentObs = keyboardObs
                }
                GuiStepResponse.Success("ok", "{}", currentObs)
            }
        )
        val initialPlan = GuiTaskPlan(
            skillId = "compact_v2_plan",
            goal = "Open Languages & input or Keyboard settings and read which virtual keyboard input method is currently active without switching it",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal("s1", "launch", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "launch"),
                GuiSubGoal(
                    "s2",
                    "missing_alias",
                    GuiActionKind.TapTarget(labelHints = listOf("不存在的菜单项")),
                    postcondition = GuiPostcondition.ScreenCondition(com.muyuchat.mca.agent.tools.ScreenActionCondition.TextPresent("不存在的菜单项")),
                    expectedEvidence = "tap",
                    recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
                )
            ),
            maxSteps = 8,
            maxLlmCalls = 3
        )
        val replanPlan = initialPlan.copy(
            skillId = "compact_v2_plan",
            subGoals = listOf(
                // Collides with already-verified s1 and targets already-foreground settings -> skipped.
                GuiSubGoal("s1", "launch_dup", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "launch"),
                // Collides with s2 in compact numbering (or single-step s1 in real model output) -> MUST run as rp1_s2.
                GuiSubGoal(
                    "s2",
                    "tap_keyboard",
                    GuiActionKind.TapTarget(labelHints = listOf("键盘")),
                    postcondition = GuiPostcondition.ScreenCondition(com.muyuchat.mca.agent.tools.ScreenActionCondition.TextPresent("当前输入法")),
                    expectedEvidence = "ime"
                )
            )
        )
        val res = engine.executeWithReplanning(
            initialPlan = initialPlan,
            replanGenerator = {
                GuiPlanParseResult.Accepted(
                    PlannedGuiTask(
                        plan = replanPlan,
                        allowedActions = setOf("launch", "tap"),
                        preconditions = emptyList(),
                        evidenceRequirements = emptyList(),
                        completionCriteria = emptyList(),
                        failureStrategy = GuiFailureStrategy.ESCALATE_L3
                    )
                )
            },
            maxReplans = 2
        )
        assertTrue("Expected Completed after compact replan, got $res", res is GuiExecutionResult.Completed)
        assertTrue("Redundant foreground launch must be skipped on replan: $dispatched", dispatched.none { it.startsWith("rp1_s1:") })
        assertTrue("Non-redundant replan step must run with prefixed ID: $dispatched", dispatched.any { it.startsWith("rp1_s2:") && it.contains("键盘") })
        assertTrue((res as GuiExecutionResult.Completed).finalText.contains("Gboard"))
    }

    @Test
    fun inputActiveKeyboardRejectsStylusHandwritingDescription() {
        val stylusPage = obs(
            "com.android.settings",
            10L,
            listOf(
                rawNode(0, "android.widget.TextView", A11yRect(1357, 131, 276, 62), text = "手写笔与键盘"),
                rawNode(1, "android.widget.TextView", A11yRect(1149, 272, 108, 49), text = "手写笔"),
                rawNode(2, "android.widget.TextView", A11yRect(1750, 272, 72, 49), text = "键盘"),
                rawNode(3, "android.widget.TextView", A11yRect(947, 1107, 132, 59), text = "随手写"),
                rawNode(4, "android.widget.TextView", A11yRect(947, 1166, 920, 97), text = "使用手写笔在输入区域书写并转为文字，仅部分输入法支持"),
                rawNode(5, "android.widget.TextView", A11yRect(1888, 1160, 108, 49), text = "已启用")
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val spec = AgentGoalSpec(
            goalVersion = 1,
            kind = AgentGoalKind.INSPECT,
            subject = "input.active_keyboard",
            requiredFields = listOf("active_input_method")
        )
        val ev = AgentGoalEvidenceVerifier.extractEvidence(spec, stylusPage, emptyList(), "com.android.settings", 1L)
        assertTrue("Stylus handwriting description MUST NOT verify active keyboard: $ev", ev.isEmpty())
    }

    @Test
    fun displayRefreshRateMatchesCjkPrefixedHzValue() {
        val displayPage = obs(
            "com.android.settings",
            11L,
            listOf(
                rawNode(0, "android.widget.TextView", A11yRect(947, 2440, 220, 59), text = "屏幕刷新率"),
                rawNode(1, "android.widget.TextView", A11yRect(1785, 2445, 211, 49), text = "最高到144Hz")
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val spec = AgentGoalSpec(
            goalVersion = 1,
            kind = AgentGoalKind.INSPECT,
            subject = "display.refresh_rate",
            requiredFields = listOf("value")
        )
        val ev = AgentGoalEvidenceVerifier.extractEvidence(spec, displayPage, emptyList(), "com.android.settings", 1L)
        assertTrue("Expected 144Hz evidence, got $ev", ev.any { it.typedValue.contains("144Hz") })
    }

    @Test
    fun stopOnSemanticMissingCompletesWhenReadOnlyGoalAlreadySatisfiedOnNewPage() = runBlocking {
        val homeObs = obs(
            "com.android.settings",
            1L,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                rawNode(2, "android.widget.TextView", A11yRect(184, 217, 200, 60), text = "WLAN"),
                rawNode(3, "android.widget.TextView", A11yRect(184, 350, 200, 60), text = "蓝牙"),
                rawNode(4, "android.widget.TextView", A11yRect(184, 900, 260, 60), text = "健康使用平板", clickable = true)
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val wellbeingObs = obs(
            "com.android.settings",
            2L,
            listOf(
                rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 235, 854, 2965), scrollable = true),
                rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(854, 235, 1282, 2965), scrollable = true),
                rawNode(2, "android.widget.TextView", A11yRect(184, 217, 200, 60), text = "WLAN"),
                rawNode(3, "android.widget.TextView", A11yRect(184, 350, 200, 60), text = "蓝牙"),
                rawNode(4, "android.widget.TextView", A11yRect(1018, 291, 400, 59), text = "今日屏幕使用时长"),
                rawNode(5, "android.widget.TextView", A11yRect(946, 360, 400, 83), text = "10小时5分钟")
            ),
            widthPx = 2136,
            heightPx = 3200
        )
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                if (req.argumentsJson.contains("健康使用平板")) GuiStepResponse.Success("tapped", "{}", wellbeingObs)
                else GuiStepResponse.Success("ok", "{}", homeObs)
            }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_plan",
            goal = "Open Digital Wellbeing or Screen time page and read today's summary label if available without changing limits",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal("s1", "launch", GuiActionKind.LaunchApp("com.android.settings"), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "launch"),
                GuiSubGoal(
                    "s2",
                    "open_wellbeing",
                    GuiActionKind.TapTarget(labelHints = listOf("健康使用平板")),
                    postcondition = GuiPostcondition.AnyTextPresent(listOf("Digital Wellbeing")),
                    expectedEvidence = "wellbeing"
                )
            ),
            maxSteps = 6,
            maxLlmCalls = 2
        )
        val res = engine.executeWithReplanning(initialPlan = plan)
        assertTrue("Expected Completed with grounded screen time instead of escalating on alias mismatch, got $res", res is GuiExecutionResult.Completed)
        assertTrue((res as GuiExecutionResult.Completed).finalText.contains("10小时5分钟"))
    }

    private fun obs(
        pkg: String,
        gen: Long,
        nodes: List<A11yNode>,
        widthPx: Int = 0,
        heightPx: Int = 0
    ) = GuiObservationSnapshot(
        displayId = 0,
        sessionKey = "dual-pane-test",
        packageName = pkg,
        windowId = 1,
        generation = gen,
        nodes = nodes,
        rawText = nodes.joinToString("\n") { it.text.ifBlank { it.desc } },
        widthPx = widthPx,
        heightPx = heightPx
    )

    private fun rawNode(
        index: Int,
        cls: String,
        rect: A11yRect,
        text: String = "",
        desc: String = "",
        clickable: Boolean = false,
        scrollable: Boolean = false
    ) = A11yNode(
        index = index,
        depth = 1,
        text = text,
        desc = desc,
        cls = cls,
        rect = rect,
        clickable = clickable,
        input = false,
        checked = false,
        selected = false,
        scrollable = scrollable,
        password = false,
        redacted = false,
        ref = A11yNodeRef(1L, index)
    )
}
