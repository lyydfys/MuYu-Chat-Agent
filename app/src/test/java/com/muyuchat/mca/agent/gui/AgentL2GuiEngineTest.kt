package com.muyuchat.mca.agent.gui

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.GuiActionOutcome
import com.muyuchat.mca.agent.tools.GuiOutcomeMeta
import com.muyuchat.mca.agent.tools.RecoveryDirective
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentL2GuiEngineTest {

    @Test
    fun `battery usage ranking completes end-to-end with zero LLM calls and real extracted data`() = runBlocking {
        val goal = "打开设置，看看哪个应用最耗电。"
        val plan = AgentL2GuiSkills.matchSkill(goal, setOf("device.screen"))
        assertNotNull(plan)
        assertEquals("battery_usage_ranking", plan!!.skillId)

        val settingsHome = obs(
            pkg = "com.android.settings",
            gen = 1,
            nodes = listOf(
                node(0, "WLAN", y = 200, clickable = true),
                node(1, "电池", y = 320, clickable = true),
                node(2, "存储", y = 440, clickable = true)
            )
        )
        val batteryPage = obs(
            pkg = "com.android.settings",
            gen = 2,
            nodes = listOf(
                node(0, "电池", y = 100),
                node(1, "当前电量 78%", y = 220),
                node(2, "省电模式", y = 340, clickable = true),
                node(3, "耗电排行", y = 460, clickable = true)
            )
        )
        val rankingPage = obs(
            pkg = "com.android.settings",
            gen = 3,
            nodes = listOf(
                node(0, "耗电排行", y = 100),
                node(1, "视频播放器", y = 260),
                node(2, "24.5%", y = 260),
                node(3, "社交聊天", y = 400),
                node(4, "18.2%", y = 400),
                node(5, "地图导航", y = 540),
                node(6, "9.1%", y = 540)
            )
        )

        var llmCalls = 0
        val requests = mutableListOf<GuiStepRequest>()
        val cache = AgentGuiPathCache()
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                requests += req
                when {
                    req.argumentsJson.contains("launch") -> GuiStepResponse.Success("launched", "{}", settingsHome)
                    req.argumentsJson.contains("read") -> GuiStepResponse.Success("read", "{}", settingsHome)
                    req.argumentsJson.contains("电池") -> GuiStepResponse.Success("tapped", "{}", batteryPage)
                    req.argumentsJson.contains("耗电排行") -> GuiStepResponse.Success("tapped", "{}", rankingPage)
                    else -> GuiStepResponse.Failure("UNEXPECTED", "unexpected ${req.argumentsJson}")
                }
            },
            pathCache = cache,
            optionalExtractFallback = { _, _ -> llmCalls += 1; "fallback" }
        )

        val result = engine.execute(plan)
        assertTrue("expected Completed, got $result", result is GuiExecutionResult.Completed)
        val done = result as GuiExecutionResult.Completed
        assertEquals(0, done.llmCallsUsed)
        assertEquals(0, llmCalls)
        assertTrue(done.finalText.contains("视频播放器：24.5%"))
        assertTrue(done.finalText.contains("社交聊天：18.2%"))
        assertTrue(done.finalText.contains("地图导航：9.1%"))
        assertTrue(cache.size() >= 1)
    }

    @Test
    fun `battery usage ranking reports OS restriction honestly without hallucinating numbers`() = runBlocking {
        val plan = AgentL2GuiSkills.planBatteryUsageRanking("检查耗电排行")
        val settingsHome = obs("com.android.settings", 1, listOf(node(0, "电池", y = 240, clickable = true)))
        val batteryPage = obs(
            "com.android.settings", 2,
            listOf(node(0, "电池", y = 100), node(1, "电量 60%", y = 200), node(2, "应用耗电", y = 320, clickable = true))
        )
        val restrictedPage = obs(
            "com.android.settings", 3,
            listOf(node(0, "应用耗电", y = 100), node(1, "受系统限制，暂无耗电数据", y = 240))
        )
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                when {
                    req.argumentsJson.contains("launch") -> GuiStepResponse.Success("ok", "{}", settingsHome)
                    req.argumentsJson.contains("read") -> GuiStepResponse.Success("ok", "{}", settingsHome)
                    req.argumentsJson.contains("电池") -> GuiStepResponse.Success("ok", "{}", batteryPage)
                    req.argumentsJson.contains("应用耗电") -> GuiStepResponse.Success("ok", "{}", restrictedPage)
                    else -> GuiStepResponse.Success("ok", "{}", restrictedPage)
                }
            }
        )
        val result = engine.execute(plan) as GuiExecutionResult.Completed
        assertEquals(0, result.llmCallsUsed)
        assertTrue(result.finalText.contains("受系统限制"))
        assertFalse(result.finalText.contains("%"))
    }

    @Test
    fun `ambiguous target pauses for user without ever tapping blindly`() = runBlocking {
        val plan = AgentL2GuiSkills.planOpenBatterySettings("打开电池设置")
        val ambiguousSettings = obs(
            "com.android.settings", 1,
            listOf(
                node(0, "电池健康", y = 200, clickable = true),
                node(1, "电池优化", y = 320, clickable = true)
            )
        )
        val taps = mutableListOf<GuiStepRequest>()
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                if (req.argumentsJson.contains("\"tap\"")) taps += req
                GuiStepResponse.Success("ok", "{}", ambiguousSettings)
            }
        )
        val result = engine.execute(plan)
        assertTrue("expected Paused, got $result", result is GuiExecutionResult.Paused)
        assertEquals("TARGET_AMBIGUOUS", (result as GuiExecutionResult.Paused).reason)
        assertTrue("must NEVER blindly click an ambiguous target", taps.isEmpty())
    }

    @Test
    fun `no-progress loop stops repeating after two failures and escalates cleanly`() = runBlocking {
        val plan = GuiTaskPlan(
            skillId = "test_no_progress",
            goal = "tap button",
            targetPackage = "com.example",
            subGoals = listOf(
                GuiSubGoal(
                    id = "tap_btn",
                    title = "tap",
                    actionKind = GuiActionKind.TapTarget(listOf("进入")),
                    postcondition = GuiPostcondition.AnyTextPresent(listOf("目标页"), requirePageChange = true),
                    expectedEvidence = "target_page",
                    retryBudget = 5
                )
            )
        )
        val samePage = obs("com.example", 1, listOf(node(0, "进入", y = 200, clickable = true)))
        var tapCount = 0
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                if (req.argumentsJson.contains("\"tap\"")) tapCount += 1
                GuiStepResponse.Success("ok", "{}", samePage)
            }
        )
        val result = engine.execute(plan)
        assertTrue("expected EscalateToL3, got $result", result is GuiExecutionResult.EscalateToL3)
        assertEquals("must stop after 2 failed attempts", 2, tapCount)
    }

    @Test
    fun `hostsTasks false halts immediately without faking success`() = runBlocking {
        val plan = AgentL2GuiSkills.planOpenSettings("打开设置", surfaceHint = "virtual_screen")
        val engine = AgentL2GuiEngine(
            dispatcher = {
                GuiStepResponse.Success(
                    summary = "opened",
                    dataJson = """{"hostsTasks":false}""",
                    observation = obs("com.android.launcher", 1, emptyList(), hostsTasks = false)
                )
            }
        )
        val result = engine.execute(plan)
        assertTrue(result is GuiExecutionResult.Failed)
        assertEquals("VIRTUAL_SCREEN_NO_TASK_HOSTING", (result as GuiExecutionResult.Failed).errorCode)
    }

    @Test
    fun `UNKNOWN_SIDE_EFFECT immediately returns NeedsReview`() = runBlocking {
        val plan = AgentL2GuiSkills.planOpenSettings("打开设置")
        val engine = AgentL2GuiEngine(
            dispatcher = {
                GuiStepResponse.Success(
                    summary = "side effect unverified",
                    dataJson = "{}",
                    guiMeta = GuiOutcomeMeta(
                        outcome = GuiActionOutcome.UNKNOWN_SIDE_EFFECT,
                        directive = RecoveryDirective.HALT_VERIFY_SIDE_EFFECT,
                        noProgressCount = 1,
                        cycleDetected = false,
                        pageChanged = false,
                        pageSignature = "sig",
                        evidenceIndices = emptyList(),
                        reason = "lost_after_snapshot"
                    )
                )
            }
        )
        val result = engine.execute(plan)
        assertTrue(result is GuiExecutionResult.NeedsReview)
        assertTrue((result as GuiExecutionResult.NeedsReview).possibleSideEffects)
    }

    @Test
    fun `TAKEOVER_REQUIRED pauses immediately`() = runBlocking {
        val plan = AgentL2GuiSkills.planOpenSettings("打开设置")
        val engine = AgentL2GuiEngine(
            dispatcher = {
                GuiStepResponse.Failure(
                    errorCode = "TAKEOVER",
                    safeMessage = "user driving",
                    guiOutcome = GuiActionOutcome.TAKEOVER_REQUIRED
                )
            }
        )
        val result = engine.execute(plan)
        assertTrue(result is GuiExecutionResult.Paused)
        assertEquals("TAKEOVER_REQUIRED", (result as GuiExecutionResult.Paused).reason)
    }

    @Test
    fun `interjection aborts cleanly mid-plan before dispatching next step`() = runBlocking {
        val plan = AgentL2GuiSkills.planOpenBatterySettings("打开电池设置")
        var interjected = false
        var calls = 0
        val engine = AgentL2GuiEngine(
            dispatcher = {
                calls += 1
                interjected = true
                GuiStepResponse.Success("ok", "{}", obs("com.android.settings", 1, listOf(node(0, "电池", y = 200, clickable = true))))
            },
            interjectionCheck = { interjected }
        )
        val result = engine.execute(plan)
        assertTrue(result is GuiExecutionResult.Paused)
        assertEquals("INTERJECTED", (result as GuiExecutionResult.Paused).reason)
        assertEquals(1, calls)
    }

    @Test
    fun `safe path cache hits, invalidates on version upgrade, and rejects password or side-effecting nodes`() {
        val cache = AgentGuiPathCache()
        val batteryNode = node(0, "电池", y = 240, clickable = true)
        val passwordNode = node(1, "密码", y = 360, clickable = true, password = true)

        assertTrue(
            cache.put(
                appPackage = "com.android.settings",
                appVersionCode = 100L,
                goalIntentKey = "battery_usage_ranking:open_battery_page",
                pageSignature = "sig-v1",
                controlSemanticDesc = "电池",
                actionKind = "tap",
                nextPageSignature = "sig-battery",
                targetNode = batteryNode,
                isSideEffecting = false,
                permissionGranted = true
            )
        )
        // Cache hit on matching version + signature + unique node.
        val hit = cache.lookup(
            appPackage = "com.android.settings",
            appVersionCode = 100L,
            goalIntentKey = "battery_usage_ranking:open_battery_page",
            pageSignature = "sig-v1",
            currentNodes = listOf(batteryNode),
            permissionGranted = true
        )
        assertNotNull(hit)
        assertEquals("电池", hit!!.controlSemanticDesc)

        // Revoked permission refuses reuse.
        assertNull(
            cache.lookup("com.android.settings", 100L, "battery_usage_ranking:open_battery_page", "sig-v1", listOf(batteryNode), permissionGranted = false)
        )

        // App version upgrade auto-invalidates old version entry.
        assertNull(
            cache.lookup("com.android.settings", 101L, "battery_usage_ranking:open_battery_page", "sig-v1", listOf(batteryNode), permissionGranted = true)
        )
        assertEquals(0, cache.size())

        // Rejects password nodes, side-effecting actions, input actions, and sensitive keywords.
        assertFalse(cache.put("com.example", 1L, "intent", "s1", "继续", "tap", "s2", passwordNode, isSideEffecting = false, permissionGranted = true))
        assertFalse(cache.put("com.example", 1L, "intent", "s1", "支付", "tap", "s2", batteryNode, isSideEffecting = false, permissionGranted = true))
        assertFalse(cache.put("com.example", 1L, "intent", "s1", "确定", "tap", "s2", batteryNode, isSideEffecting = true, permissionGranted = true))
        assertFalse(cache.put("com.example", 1L, "intent", "s1", "搜索框", "input", "s2", batteryNode, isSideEffecting = false, permissionGranted = true))
        assertEquals(0, cache.size())
    }

    @Test
    fun `all 10 skill planners route and verifier rejects top-level settings false positive`() {
        val allTools = setOf("device.screen", "device.status", "workspace.list", "workspace.read_text")
        assertEquals("open_app", AgentL2GuiSkills.matchSkill("打开微信", allTools)?.skillId)
        assertEquals("open_settings", AgentL2GuiSkills.matchSkill("打开系统设置", allTools)?.skillId)
        assertEquals("query_battery_status", AgentL2GuiSkills.matchSkill("查电量", allTools)?.skillId)
        assertEquals("open_battery_settings", AgentL2GuiSkills.matchSkill("打开电池设置", allTools)?.skillId)
        assertEquals("battery_usage_ranking", AgentL2GuiSkills.matchSkill("打开设置，看看哪个应用最耗电。", allTools)?.skillId)
        assertEquals("inspect_storage", AgentL2GuiSkills.matchSkill("查看存储空间", allTools)?.skillId)
        assertEquals("find_in_app_page", AgentL2GuiSkills.matchSkill("在设置里进入蓝牙", allTools)?.skillId)
        assertEquals("in_app_search", AgentL2GuiSkills.matchSkill("搜索WiFi", allTools)?.skillId)
        assertEquals("scroll_to_locate", AgentL2GuiSkills.matchSkill("向下找开发者选项", allTools)?.skillId)
        assertEquals("workspace_file_summary", AgentL2GuiSkills.matchSkill("整理当前工作区里最近的文件摘要", allTools)?.skillId)

        // Sensitive task never enters L2 fast GUI.
        assertNull(AgentL2GuiSkills.matchSkill("打开支付宝转账100元", allTools))

        // Top-level Settings page containing only a single "电池" row must NOT satisfy BatteryPageReached.
        val settingsTop = obs("com.android.settings", 1, listOf(node(0, "WLAN"), node(1, "电池")))
        val stillSettings = obs("com.android.settings", 2, listOf(node(0, "WLAN"), node(1, "电池")))
        assertEquals(
            ActionVerificationStatus.NOT_SATISFIED,
            AgentSemanticPostconditionVerifier.verify(settingsTop, stillSettings, GuiPostcondition.BatteryPageReached()).status
        )
        // Even with pageChanged=true, a single left-pane "省电与电池" row overlaps "电池" + "省电与电池"
        // hints and must NOT falsely satisfy BatteryPageReached before PowerMainActivity paints.
        val settingsScrolledLeftPane = obs("com.android.settings", 2, listOf(node(0, "显示与亮度"), node(1, "省电与电池")))
        assertEquals(
            ActionVerificationStatus.NOT_SATISFIED,
            AgentSemanticPostconditionVerifier.verify(settingsTop, settingsScrolledLeftPane, GuiPostcondition.BatteryPageReached()).status
        )
    }

    @Test
    fun `delayed HyperOS PowerMainActivity render reverifies once without double tapping and skips nonexistent ranking tap`() = runBlocking {
        val goal = "请打开系统设置，查看当前各应用耗电排行，告诉我最耗电的三个应用。"
        val plan = AgentL2GuiSkills.matchSkill(goal, setOf("device.screen"))!!
        val settingsTop = obs("com.android.settings", 1, listOf(node(0, "省电与电池", y = 600, clickable = true)))
        val transitionPane = obs("com.android.settings", 2, listOf(node(0, "显示与亮度", y = 400), node(1, "省电与电池", y = 600, clickable = true)))
        val renderedPowerPane = obs(
            "com.miui.securitycenter", 3,
            listOf(
                rawNode(0, "android.widget.TextView", A11yRect(926, 255, 415, 111), text = "省电与电池"),
                rawNode(1, "android.widget.TextView", A11yRect(1260, 628, 225, 51), text = "剩余电量76%"),
                rawNode(2, "android.widget.LinearLayout", A11yRect(905, 2360, 1180, 238), desc = "MCA应用耗电占比为47.26%", clickable = true),
                rawNode(3, "android.widget.LinearLayout", A11yRect(905, 2598, 1180, 238), desc = "QQ应用耗电占比为16.11%", clickable = true),
                rawNode(4, "android.widget.LinearLayout", A11yRect(905, 2836, 1180, 238), desc = "微信应用耗电占比为8.18%", clickable = true)
            )
        )
        var readCount = 0
        val requests = mutableListOf<GuiStepRequest>()
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                requests += req
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", settingsTop)
                    req.argumentsJson.contains("\"read\"") -> {
                        readCount += 1
                        GuiStepResponse.Success("read", "{}", if (readCount == 1) settingsTop else renderedPowerPane)
                    }
                    req.argumentsJson.contains("省电与电池") -> GuiStepResponse.Success("tapped", "{}", transitionPane)
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )
        val result = engine.execute(plan)
        assertTrue("expected Completed, got $result", result is GuiExecutionResult.Completed)
        val done = result as GuiExecutionResult.Completed
        assertEquals(0, done.llmCallsUsed)
        assertEquals(1, requests.count { it.argumentsJson.contains("省电与电池") })
        assertEquals(0, requests.count { it.argumentsJson.contains("\"scroll\"") })
        assertTrue(done.finalText.contains("1. MCA：47.26%"))
        assertTrue(done.finalText.contains("2. QQ：16.11%"))
        assertTrue(done.finalText.contains("3. 微信：8.18%"))
    }

    @Test
    fun `usage ranking appearing after first scroll stops scrolling immediately and extracts rows`() = runBlocking {
        val goal = "open settings and check battery usage ranking"
        val plan = AgentL2GuiSkills.matchSkill(goal, setOf("device.screen"))!!
        val settingsTop = obs("com.android.settings", 1, listOf(node(0, "省电与电池", y = 600, clickable = true)))
        val batteryHeaderOnly = obs(
            "com.miui.securitycenter", 2,
            listOf(
                rawNode(0, "android.widget.TextView", A11yRect(926, 255, 415, 111), text = "省电与电池"),
                rawNode(1, "android.widget.TextView", A11yRect(1260, 628, 225, 51), text = "剩余电量76%")
            )
        )
        val batteryWithRows = obs(
            "com.miui.securitycenter", 3,
            listOf(
                rawNode(0, "android.widget.TextView", A11yRect(926, 255, 415, 111), text = "省电与电池"),
                rawNode(1, "android.widget.LinearLayout", A11yRect(905, 1200, 1180, 238), desc = "MCA应用耗电占比为47.26%", clickable = true),
                rawNode(2, "android.widget.LinearLayout", A11yRect(905, 1440, 1180, 238), desc = "MCA应用耗电占比为23.50%", clickable = true),
                rawNode(3, "android.widget.LinearLayout", A11yRect(905, 1680, 1180, 238), desc = "QQ应用耗电占比为16.11%", clickable = true)
            )
        )
        val requests = mutableListOf<GuiStepRequest>()
        val engine = AgentL2GuiEngine(
            dispatcher = { req ->
                requests += req
                when {
                    req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", settingsTop)
                    req.argumentsJson.contains("\"read\"") -> GuiStepResponse.Success(
                        "read", "{}", if (requests.count { it.argumentsJson.contains("\"read\"") } == 1) settingsTop else batteryHeaderOnly
                    )
                    req.argumentsJson.contains("省电与电池") -> GuiStepResponse.Success("tapped", "{}", batteryHeaderOnly)
                    req.argumentsJson.contains("\"scroll\"") -> GuiStepResponse.Success("scrolled", "{}", batteryWithRows)
                    else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                }
            }
        )
        val result = engine.execute(plan)
        assertTrue("expected Completed, got $result", result is GuiExecutionResult.Completed)
        val done = result as GuiExecutionResult.Completed
        assertEquals("must stop after the single scroll that reveals ranking rows", 1, requests.count { it.argumentsJson.contains("\"scroll\"") })
        assertTrue(done.finalText.contains("1. MCA：47.26%"))
        assertTrue(done.finalText.contains("2. MCA：23.50%"))
        assertTrue(done.finalText.contains("3. QQ：16.11%"))
    }

    @Test
    fun `HyperOS two-pane battery page extracts duplicate-named MCA rows and honors top-1 top-3 top-5 without extra tap`() = runBlocking {
        val batteryNodesPage1 = listOf(
            rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 536, 854, 2664), scrollable = true),
            rawNode(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(874, 391, 1242, 2809), scrollable = true),
            rawNode(2, "android.widget.Spinner", A11yRect(1864, 797, 180, 73), scrollable = true),
            rawNode(3, "android.widget.TextView", A11yRect(920, 460, 400, 70), text = "省电与电池"),
            rawNode(4, "android.widget.TextView", A11yRect(920, 620, 400, 70), text = "耗电占比"),
            // Container desc + child text/percentage for the same physical row (must collapse to 1!)
            rawNode(5, "android.view.ViewGroup", A11yRect(900, 1000, 1180, 140), desc = "MCA应用耗电占比为43.66%", clickable = true),
            rawNode(6, "android.widget.TextView", A11yRect(1020, 1030, 260, 60), text = "MCA"),
            rawNode(7, "android.widget.TextView", A11yRect(1880, 1030, 180, 60), text = "43.66%"),
            rawNode(8, "android.view.ViewGroup", A11yRect(900, 1180, 1180, 140), desc = "QQ应用耗电占比为20.78%", clickable = true),
            rawNode(9, "android.widget.TextView", A11yRect(1020, 1210, 260, 60), text = "QQ"),
            rawNode(10, "android.widget.TextView", A11yRect(1880, 1210, 180, 60), text = "20.78%"),
            // Second distinct row also labelled MCA! Must NOT be overwritten or dropped.
            rawNode(11, "android.view.ViewGroup", A11yRect(900, 1360, 1180, 140), desc = "MCA应用耗电占比为18.25%", clickable = true),
            rawNode(12, "android.widget.TextView", A11yRect(1020, 1390, 260, 60), text = "MCA"),
            rawNode(13, "android.widget.TextView", A11yRect(1880, 1390, 180, 60), text = "18.25%"),
            rawNode(14, "android.view.ViewGroup", A11yRect(900, 1540, 1180, 140), desc = "微信应用耗电占比为10.86%", clickable = true),
            rawNode(15, "android.widget.TextView", A11yRect(1020, 1570, 260, 60), text = "微信"),
            rawNode(16, "android.widget.TextView", A11yRect(1880, 1570, 180, 60), text = "10.86%")
        )
        val batteryNodesPage2 = listOf(
            rawNode(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(874, 391, 1242, 2809), scrollable = true),
            // Overlapping row from page 1 (must NOT double!)
            rawNode(1, "android.view.ViewGroup", A11yRect(900, 900, 1180, 140), desc = "微信应用耗电占比为10.86%", clickable = true),
            rawNode(2, "android.view.ViewGroup", A11yRect(900, 1080, 1180, 140), desc = "系统桌面应用耗电占比为4.12%", clickable = true)
        )
        val settingsTop = obs("com.android.settings", 1, listOf(node(0, "省电与电池", y = 600, clickable = true)))
        val page1 = obs("com.android.settings", 2, batteryNodesPage1)
        val page2 = obs("com.android.settings", 3, batteryNodesPage2)

        suspend fun runGoal(goal: String): Pair<GuiExecutionResult.Completed, List<GuiStepRequest>> {
            val plan = AgentL2GuiSkills.matchSkill(goal, setOf("device.screen"))
            assertNotNull("expected skill match for: $goal", plan)
            assertEquals("battery_usage_ranking", plan!!.skillId)
            val sent = mutableListOf<GuiStepRequest>()
            val engine = AgentL2GuiEngine(
                dispatcher = { req ->
                    sent += req
                    when {
                        req.argumentsJson.contains("\"launch\"") -> GuiStepResponse.Success("launched", "{}", settingsTop)
                        req.argumentsJson.contains("\"read\"") -> GuiStepResponse.Success("read", "{}", settingsTop)
                        req.argumentsJson.contains("省电与电池") -> GuiStepResponse.Success("tapped", "{}", page1)
                        req.argumentsJson.contains("\"scroll\"") -> GuiStepResponse.Success("scrolled", "{}", page2)
                        else -> GuiStepResponse.Failure("UNEXPECTED", req.argumentsJson)
                    }
                }
            )
            val out = engine.execute(plan)
            assertTrue("expected Completed for '$goal', got $out", out is GuiExecutionResult.Completed)
            return (out as GuiExecutionResult.Completed) to sent
        }

        val (top3, top3Sent) = runGoal("请打开系统设置，查看当前各应用耗电排行，告诉我最耗电的三个应用，以及各自的耗电情况。")
        assertFalse(
            "must NOT tap nonexistent 耗电排行 button when ranking rows are already visible",
            top3Sent.any { it.argumentsJson.contains("耗电排行") }
        )
        assertTrue(top3.finalText.contains("1. MCA：43.66%"))
        assertTrue(top3.finalText.contains("2. QQ：20.78%"))
        assertTrue(top3.finalText.contains("3. MCA：18.25%"))
        assertFalse("top-3 must cap output at 3 rows", top3.finalText.contains("微信"))
        assertEquals(0, top3Sent.count { it.argumentsJson.contains("\"scroll\"") })

        val (top1, top1Sent) = runGoal("看看耗电第一的应用是什么")
        assertTrue(top1.finalText.contains("1. MCA：43.66%"))
        assertFalse(top1.finalText.contains("2. QQ"))
        assertEquals(0, top1Sent.count { it.argumentsJson.contains("\"scroll\"") })

        val (top5, top5Sent) = runGoal("查一下前五个最耗电的应用")
        assertEquals(1, top5Sent.count { it.argumentsJson.contains("\"scroll\"") })
        assertTrue(
            "extract scroll must target main_content pane",
            top5Sent.first { it.argumentsJson.contains("\"scroll\"") }.argumentsJson.contains("\"regionHint\":\"main_content\"")
        )
        assertTrue(top5.finalText.contains("1. MCA：43.66%"))
        assertTrue(top5.finalText.contains("2. QQ：20.78%"))
        assertTrue(top5.finalText.contains("3. MCA：18.25%"))
        assertTrue(top5.finalText.contains("4. 微信：10.86%"))
        assertTrue(top5.finalText.contains("5. 系统桌面：4.12%"))
        assertEquals(5, top5.finalText.lines().count { it.matches(Regex("""^\d+\..*""")) })
    }

    @Test
    fun `EscalateToL3 carries verified ids, remaining goals, package, signature, node summary, counts, and side effects`() = runBlocking {
        val plan = GuiTaskPlan(
            skillId = "test_rich_escalate",
            goal = "multi step",
            targetPackage = "com.example.app",
            subGoals = listOf(
                GuiSubGoal(
                    id = "step_launch",
                    title = "launch",
                    actionKind = GuiActionKind.LaunchApp("com.example.app"),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "foreground",
                    isSideEffecting = true
                ),
                GuiSubGoal(
                    id = "step_tap",
                    title = "tap missing",
                    actionKind = GuiActionKind.TapTarget(listOf("不存在")),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "done",
                    recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
                ),
                GuiSubGoal(
                    id = "step_extract",
                    title = "extract",
                    actionKind = GuiActionKind.ExtractData(GuiExtractionKind.TARGET_CONTENT, listOf("结果")),
                    postcondition = GuiPostcondition.EvidenceExtracted,
                    expectedEvidence = "text"
                )
            )
        )
        val screen = obs(
            pkg = "com.example.app",
            gen = 4L,
            nodes = listOf(node(0, "主页", y = 200), node(1, "设置项", y = 320, clickable = true))
        )
        val engine = AgentL2GuiEngine(
            dispatcher = { GuiStepResponse.Success("launched", "{}", screen) }
        )
        val result = engine.execute(plan)
        assertTrue(result is GuiExecutionResult.EscalateToL3)
        val esc = result as GuiExecutionResult.EscalateToL3
        assertEquals(listOf("step_launch"), esc.verifiedSubGoalIds)
        assertEquals(listOf("step_tap", "step_extract"), esc.remainingSubGoals)
        assertEquals("com.example.app", esc.lastPackageName)
        assertTrue(esc.lastPageSignature.isNotBlank())
        assertTrue(esc.lastNodeSummary.contains("主页"))
        assertTrue(esc.executedStepSummaries.any { it.contains("step_launch") })
        assertEquals(1, esc.stepsExecuted)
        assertEquals(0, esc.llmCallsUsed)
        assertTrue(esc.hadSideEffects)
    }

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
        depth = index,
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

    private fun obs(
        pkg: String,
        gen: Long,
        nodes: List<A11yNode>,
        hostsTasks: Boolean = true
    ) = GuiObservationSnapshot(
        displayId = 0,
        sessionKey = "run-l2",
        packageName = pkg,
        appVersionCode = 100L,
        generation = gen,
        nodes = nodes,
        rawText = nodes.joinToString("\n") { it.text },
        hostsTasks = hostsTasks
    )

    private fun node(
        index: Int,
        text: String,
        y: Int = index * 100,
        clickable: Boolean = false,
        password: Boolean = false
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
        password = password,
        redacted = false,
        ref = A11yNodeRef(1L, index)
    )
}
