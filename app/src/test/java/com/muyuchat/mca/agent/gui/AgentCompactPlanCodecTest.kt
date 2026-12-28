package com.muyuchat.mca.agent.gui

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCompactPlanCodecTest {

    @Test
    fun `valid v2 plan covers all 11 closed ops and derives strong semantic postconditions`() {
        val raw = """
            {"v":2,"s":[
              ["open","com.android.settings"],
              ["obs"],
              ["tap","省电与电池"],
              ["find","耗电排行"],
              ["in","搜索","wifi"],
              ["scr","up",2],
              ["back"],
              ["stat"],
              ["ls","notes"],
              ["cat","notes/todo.txt"],
              ["read","TARGET_CONTENT","亮度",3]
            ],"more":1}
        """.trimIndent()

        val result = AgentCompactPlanCodec.parse(raw, fallbackGoal = "检查设置与工作区")
        assertTrue("expected Accepted, got $result", result is GuiPlanParseResult.Accepted)
        val planned = (result as GuiPlanParseResult.Accepted).planned
        assertEquals(2, planned.protocolVersion)
        assertTrue(planned.hasMoreSteps)
        assertTrue(planned.plan.hasMoreSteps)
        assertEquals(GuiFailureStrategy.REPLAN_PARTIAL, planned.failureStrategy)
        assertEquals("compact_v2_incremental", planned.plan.skillId)
        assertEquals("com.android.settings", planned.plan.targetPackage)
        assertNull(planned.plan.surfaceHint)
        assertTrue(planned.strippedClaims.isEmpty())

        val goals = planned.plan.subGoals
        assertEquals(11, goals.size)
        assertEquals((1..11).map { "s$it" }, goals.map { it.id })

        assertEquals(GuiActionKind.LaunchApp("com.android.settings"), goals[0].actionKind)
        assertEquals(
            GuiPostcondition.ScreenCondition(ScreenActionCondition.AppForeground("com.android.settings")),
            goals[0].postcondition
        )
        assertEquals(GuiActionKind.ObserveScreen, goals[1].actionKind)
        assertEquals(GuiPostcondition.ToolSucceeded, goals[1].postcondition)

        assertEquals(GuiActionKind.TapTarget(listOf("省电与电池"), descHints = listOf("省电与电池")), goals[2].actionKind)
        assertTrue(goals[2].postcondition is GuiPostcondition.BatteryPageReached)
        assertEquals(GuiRecoveryStrategy.ESCALATE_L3, goals[2].recoveryStrategy)

        assertEquals(GuiActionKind.TapTarget(listOf("耗电排行"), descHints = listOf("耗电排行")), goals[3].actionKind)
        assertTrue(goals[3].postcondition is GuiPostcondition.UsageRankingVisible)
        assertEquals(GuiRecoveryStrategy.SCROLL_AND_RETRY, goals[3].recoveryStrategy)

        assertEquals(GuiActionKind.InputText("wifi", isSensitive = false), goals[4].actionKind)
        assertEquals(GuiPostcondition.InputFieldStateChanged(expectNonEmpty = true), goals[4].postcondition)

        assertEquals(GuiActionKind.Scroll(forward = false, maxScrolls = 2), goals[5].actionKind)
        assertTrue(goals[5].postcondition is GuiPostcondition.ScrollProgressedOrFound)

        assertEquals(GuiActionKind.NavigateBack, goals[6].actionKind)
        assertEquals(GuiPostcondition.ScreenCondition(ScreenActionCondition.PageChanged()), goals[6].postcondition)

        assertEquals(GuiActionKind.DeviceStatusQuery, goals[7].actionKind)
        assertEquals(GuiActionKind.WorkspaceList("notes"), goals[8].actionKind)
        assertEquals(GuiActionKind.WorkspaceReadText("notes/todo.txt"), goals[9].actionKind)

        assertEquals(
            GuiActionKind.ExtractData(GuiExtractionKind.TARGET_CONTENT, listOf("亮度"), maxScrolls = 3),
            goals[10].actionKind
        )
        assertEquals(GuiPostcondition.EvidenceExtracted, goals[10].postcondition)
    }

    @Test
    fun `incremental 1-to-3 step v2 plans round-trip cleanly and auto-dispatch through planner`() {
        val raw = """{"v":2,"s":[["open","com.android.settings"],["find","显示"],["read","TARGET_CONTENT","亮度"]],"more":1}"""
        val dispatched = AgentL2GuiPlanner.parseAndValidate(raw, fallbackGoal = "查看屏幕亮度")
        assertTrue("expected Accepted, got $dispatched", dispatched is GuiPlanParseResult.Accepted)
        val planned = (dispatched as GuiPlanParseResult.Accepted).planned
        assertEquals(2, planned.protocolVersion)
        assertTrue(planned.hasMoreSteps)
        assertEquals(3, planned.plan.subGoals.size)
        assertEquals(
            GuiPostcondition.AnyTextPresent(listOf("显示"), requirePageChange = false),
            planned.plan.subGoals[1].postcondition
        )

        val encoded = AgentCompactPlanCodec.encode(planned.plan)
        val reparsed = AgentCompactPlanCodec.parse(encoded, fallbackGoal = "查看屏幕亮度")
        assertTrue("re-encoded v2 should parse, got $reparsed", reparsed is GuiPlanParseResult.Accepted)
        val reparsedPlanned = (reparsed as GuiPlanParseResult.Accepted).planned
        assertTrue(reparsedPlanned.hasMoreSteps)
        assertEquals(3, reparsedPlanned.plan.subGoals.size)
    }

    @Test
    fun `strips permission, approval-bypass, and surface override claims`() {
        val raw = """
            {
              "v":2,
              "permissionsGranted":true,
              "approvalBypass":true,
              "skipApproval":true,
              "surf":"main",
              "executionSurface":"virtual_screen",
              "displayId":99,
              "s":[["obs"]]
            }
        """.trimIndent()
        val result = AgentCompactPlanCodec.parse(raw, fallbackGoal = "观察当前页") as GuiPlanParseResult.Accepted
        assertNull("v2 model must never force execution surface", result.planned.plan.surfaceHint)
        assertTrue(result.planned.strippedClaims.contains("permissionsGranted"))
        assertTrue(result.planned.strippedClaims.contains("approvalBypass"))
        assertTrue(result.planned.strippedClaims.contains("skipApproval"))
        assertTrue(result.planned.strippedClaims.contains("surf"))
        assertTrue(result.planned.strippedClaims.contains("executionSurface"))
        assertTrue(result.planned.strippedClaims.contains("displayId"))
    }

    @Test
    fun `rejects invalid version, unknown ops, bad bounds, missing targets, bad postconditions, and raw coords`() {
        val cases = listOf(
            "" to "EMPTY_PLAN",
            "not json" to "MALFORMED_JSON",
            "a".repeat(AgentCompactPlanCodec.MAX_JSON_CHARS + 1) to "PLAN_TOO_LARGE",
            """{"v":1,"s":[["obs"]]}""" to "UNSUPPORTED_PLAN_VERSION",
            """{"v":3,"s":[["obs"]]}""" to "UNSUPPORTED_PLAN_VERSION",
            """{"v":"2","s":[["obs"]]}""" to "UNSUPPORTED_PLAN_VERSION",
            """{"v":true,"s":[["obs"]]}""" to "UNSUPPORTED_PLAN_VERSION",
            """{"v":2.0,"s":[["obs"]]}""" to "UNSUPPORTED_PLAN_VERSION",
            """{"v":2,"extra":1,"s":[["obs"]]}""" to "UNKNOWN_FIELD",
            """{"v":2,"more":2,"s":[["obs"]]}""" to "INVALID_MORE_FLAG",
            """{"v":2,"max":0,"s":[["obs"]]}""" to "INVALID_STEP_BUDGET",
            """{"v":2,"max":21,"s":[["obs"]]}""" to "INVALID_STEP_BUDGET",
            """{"v":2,"s":[]}""" to "INVALID_SUB_GOAL_COUNT",
            """{"v":2,"s":[${(1..13).joinToString(",") { """["obs"]""" }}]}""" to "INVALID_SUB_GOAL_COUNT",
            """{"v":2,"s":[{"op":"obs"}]}""" to "INVALID_SUB_GOAL",
            """{"v":2,"s":[["shell","ls"]]}""" to "UNKNOWN_ACTION",
            """{"v":2,"x":100,"y":200,"s":[["obs"]]}""" to "COORDINATES_FORBIDDEN",
            """{"v":2,"s":[["tap",500,900]]}""" to "COORDINATES_FORBIDDEN",
            """{"v":2,"s":[["find",120,340]]}""" to "COORDINATES_FORBIDDEN",
            """{"v":2,"s":[["tap",{"x":1,"y":2}]]}""" to "COORDINATES_FORBIDDEN",
            """{"v":2,"s":[["open",""]]}""" to "MISSING_TARGET",
            """{"v":2,"s":[["tap",""]]}""" to "MISSING_TARGET",
            """{"v":2,"s":[["find","   "]]}""" to "MISSING_TARGET",
            """{"v":2,"s":[["cat",""]]}""" to "MISSING_PATH",
            """{"v":2,"s":[["read","TARGET_CONTENT"]]}""" to "MISSING_TARGET",
            """{"v":2,"s":[["read","MAGIC_DUMP"]]}""" to "UNKNOWN_EXTRACTION_KIND",
            """{"v":2,"s":[["open","com.android.settings","made_up_state"]]}""" to "INVALID_POSTCONDITION",
            """{"v":2,"s":[["scr","sideways"]]}""" to "INVALID_SCROLL_DIRECTION",
            """{"v":2,"s":[["tap","${"a".repeat(201)}"]]}""" to "ARG_TOO_LARGE"
        )
        for ((payload, expectedCode) in cases) {
            val res = AgentCompactPlanCodec.parse(payload, fallbackGoal = "测试目标")
            assertTrue("expected Rejected($expectedCode) for $payload, got $res", res is GuiPlanParseResult.Rejected)
            assertEquals("mismatch for $payload", expectedCode, (res as GuiPlanParseResult.Rejected).code)
        }
    }

    @Test
    fun `blocks sensitive inputs without leaking secrets and never false-positives on pin substrings`() {
        val blocked = listOf(
            """{"v":2,"s":[["in","密码","SuperSecret123"]]}""",
            """{"v":2,"s":[["in","OTP验证码","654321"]]}""",
            """{"v":2,"s":[["in","PIN","2468"]]}""",
            """{"v":2,"s":[["in","pin_code","1357"]]}""",
            """{"v":2,"s":[["in","cvv","987"]]}""",
            """{"v":2,"s":[["in","payment","9999"]]}"""
        )
        for (payload in blocked) {
            val rejected = AgentCompactPlanCodec.parse(payload, fallbackGoal = "校验输入") as GuiPlanParseResult.Rejected
            assertEquals("SENSITIVE_INPUT_BLOCKED", rejected.code)
            assertFalse(rejected.reason.contains("SuperSecret123"))
            assertFalse(rejected.reason.contains("654321"))
        }

        val takeover = AgentCompactPlanCodec.parse(
            blocked.first(),
            fallbackGoal = "登录",
            allowSensitiveInputWithTakeover = true
        ) as GuiPlanParseResult.Accepted
        val sub = takeover.planned.plan.subGoals.single()
        assertEquals(GuiRiskLevel.SENSITIVE, sub.riskLevel)
        assertEquals(GuiRecoveryStrategy.ASK_USER, sub.recoveryStrategy)
        assertTrue(sub.isSideEffecting)

        val safeSubstrings = listOf(
            """{"v":2,"s":[["in","spinner","fast"]]}""",
            """{"v":2,"s":[["in","shopping","shoes"]]}""",
            """{"v":2,"s":[["in","ping","8.8.8.8"]]}""",
            """{"v":2,"s":[["in","opinion","great"]]}""",
            """{"v":2,"s":[["in","搜索","spinner"]]}""",
            """{"v":2,"s":[["in","shipping","Shanghai"]]}""",
            """{"v":2,"s":[["in","tokenize","hello"]]}"""
        )
        for (payload in safeSubstrings) {
            val accepted = AgentCompactPlanCodec.parse(payload, fallbackGoal = "输入普通词")
            assertTrue("must not false-positive block $payload, got $accepted", accepted is GuiPlanParseResult.Accepted)
        }
    }

    @Test
    fun `compact v2 prompt and output achieve at least 40pct input and 60pct output reduction across 16 tasks`() {
        val tasks = listOf(
            Triple(
                "打开系统设置",
                """{"version":1,"goal":"打开系统设置","maxSteps":4,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"}]}""",
                """{"v":2,"s":[["open","com.android.settings"]]}"""
            ),
            Triple(
                "进入显示与亮度设置",
                """{"version":1,"goal":"进入显示与亮度设置","maxSteps":8,"steps":[{"id":"s1","action":"open","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","target":"显示与亮度","expected":"page_changed"}]}""",
                """{"v":2,"s":[["open","com.android.settings"],["find","显示与亮度"]]}"""
            ),
            Triple(
                "查看声音与振动选项",
                """{"version":1,"goal":"查看声音与振动选项","maxSteps":8,"steps":[{"id":"s1","action":"launch_app","args":{"pkg":"com.android.settings"},"expected":"settings_visible"},{"id":"s2","action":"find","target":"声音与振动","expected":"page_changed"},{"id":"s3","action":"observe"}]}""",
                """{"v":2,"s":[["open","com.android.settings"],["find","声音与振动"],["obs"]]}"""
            ),
            Triple(
                "查看设备存储空间详情",
                """{"version":1,"goal":"查看设备存储空间详情","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","target":"存储空间","expected":"storage_visible"},{"id":"s3","action":"extract","args":{"kind":"STORAGE_SPACE","maxScrolls":2}}]}""",
                """{"v":2,"s":[["open","com.android.settings"],["find","存储空间"],["read","STORAGE_SPACE"]]}"""
            ),
            Triple(
                "打开应用管理列表",
                """{"version":1,"goal":"打开应用管理列表","maxSteps":8,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"tap","target":"应用管理","expected":"text_present"}]}""",
                """{"v":2,"s":[["open","com.android.settings"],["tap","应用管理"]]}"""
            ),
            Triple(
                "打开通知设置页面",
                """{"version":1,"goal":"打开通知设置页面","maxSteps":8,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"click","target":"通知与控制中心","expected":"page_changed"}]}""",
                """{"v":2,"s":[["open","com.android.settings"],["tap","通知与控制中心"]]}"""
            ),
            Triple(
                "找到无障碍功能菜单",
                """{"version":1,"goal":"找到无障碍功能菜单","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","target":"无障碍","expected":"text_present"}]}""",
                """{"v":2,"s":[["open","com.android.settings"],["find","无障碍"]]}"""
            ),
            Triple(
                "查看WLAN设置列表",
                """{"version":1,"goal":"查看WLAN设置列表","maxSteps":8,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"tap","target":"WLAN","expected":"text_present"}]}""",
                """{"v":2,"s":[["open","com.android.settings"],["tap","WLAN"]]}"""
            ),
            Triple(
                "打开计算器并观察界面",
                """{"version":1,"goal":"打开计算器并观察界面","maxSteps":6,"steps":[{"id":"s1","action":"open","target":"计算器","expected":"page_changed"},{"id":"s2","action":"observe"}]}""",
                """{"v":2,"s":[["open","计算器"],["obs"]]}"""
            ),
            Triple(
                "打开时钟查看闹钟",
                """{"version":1,"goal":"打开时钟查看闹钟","maxSteps":8,"steps":[{"id":"s1","action":"launch","target":"时钟","expected":"page_changed"},{"id":"s2","action":"tap","target":"闹钟","expected":"page_changed"}]}""",
                """{"v":2,"s":[["open","时钟"],["tap","闹钟"]]}"""
            ),
            Triple(
                "汇总工作区最近文件",
                """{"version":1,"goal":"汇总工作区最近文件","maxSteps":6,"steps":[{"id":"s1","action":"workspace_list","args":{"path":""}},{"id":"s2","action":"extract","args":{"kind":"WORKSPACE_SUMMARY","maxScrolls":0}}]}""",
                """{"v":2,"s":[["ls"],["read","WORKSPACE_SUMMARY"]]}"""
            ),
            Triple(
                "查电量并查看耗电排行",
                """{"version":1,"goal":"查电量并查看耗电排行","maxSteps":14,"steps":[{"id":"s1","action":"status"},{"id":"s2","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s3","action":"observe","expected":"battery_entry_visible"},{"id":"s4","action":"find","target":"省电与电池","expected":"battery_page"},{"id":"s5","action":"tap","target":"耗电排行","expected":"ranking_available"},{"id":"s6","action":"extract","target":"BATTERY_USAGE_RANKING"}]}""",
                """{"v":2,"s":[["stat"],["open","com.android.settings"],["find","省电与电池"]],"more":1}"""
            ),
            Triple(
                "进入显示页面查找深色模式",
                """{"version":1,"goal":"进入显示页面查找深色模式","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"tap","target":"显示与亮度","expected":"page_changed"},{"id":"s3","action":"find","target":"深色模式","expected":"text_present"}]}""",
                """{"v":2,"s":[["open","com.android.settings"],["tap","显示与亮度"],["find","深色模式"]]}"""
            ),
            Triple(
                "打开关于手机并查找开发者选项",
                """{"version":1,"goal":"打开关于手机并查找开发者选项","maxSteps":12,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","target":"更多设置","expected":"page_changed"},{"id":"s3","action":"find","target":"开发者选项","expected":"page_changed"}]}""",
                """{"v":2,"s":[["open","com.android.settings"],["find","更多设置"],["find","开发者选项"]]}"""
            ),
            Triple(
                "查看蓝牙设备后返回",
                """{"version":1,"goal":"查看蓝牙设备后返回","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"tap","target":"蓝牙","expected":"page_changed"},{"id":"s3","action":"observe"},{"id":"s4","action":"back","expected":"page_changed"}]}""",
                """{"v":2,"s":[["open","com.android.settings"],["tap","蓝牙"],["back"]]}"""
            ),
            Triple(
                "在笔记中搜索会议纪要",
                """{"version":1,"goal":"在笔记中搜索会议纪要","maxSteps":10,"steps":[{"id":"s1","action":"open","target":"笔记","expected":"page_changed"},{"id":"s2","action":"tap","target":"搜索","expected":"page_changed"},{"id":"s3","action":"input","target":"搜索框","args":{"value":"meeting"}},{"id":"s4","action":"extract","args":{"kind":"TARGET_CONTENT","hints":["meeting"],"maxScrolls":2}}]}""",
                """{"v":2,"s":[["open","笔记"],["in","搜索框","meeting"],["read","TARGET_CONTENT","meeting"]]}"""
            )
        )

        val verboseObs = (1..25).joinToString("\n") { i ->
            "android.widget.LinearLayout bounds=[0,${i * 120},1080,${i * 120 + 110}] clickable=true scrollable=false SettingItem$i 描述信息文本 数值${i}%"
        }
        val compactObs = AgentCompactObservationFormatter.formatText(
            GuiObservationSnapshot(
                sessionKey = "bench",
                packageName = "com.android.settings",
                generation = 7L,
                windowId = 3,
                nodes = (1..25).map { i ->
                    node(index = i, text = "设置项$i ${i}%", clickable = true, y = i * 120, gen = 7L)
                },
                rawText = verboseObs,
                widthPx = 1080,
                heightPx = 2400
            )
        )

        var totalV1PromptTok = 0
        var totalV2PromptTok = 0
        var totalV1OutTok = 0
        var totalV2OutTok = 0
        val tools = setOf("device.screen", "device.status", "workspace.list", "workspace.read_text")

        for ((goal, v1Json, v2Json) in tasks) {
            assertTrue("v1 must validate for $goal", AgentL2GuiPlanner.parseAndValidate(v1Json) is GuiPlanParseResult.Accepted)
            assertTrue("v2 must validate for $goal", AgentL2GuiPlanner.parseAndValidate(v2Json, fallbackGoal = goal) is GuiPlanParseResult.Accepted)
            val v1Prompt = AgentL2GuiPlanner.buildPlanningPrompt(goal, verboseObs, tools)
            val v2Prompt = AgentL2GuiPlanner.buildCompactPlanningPrompt(goal, compactObs)
            totalV1PromptTok += estimateTokens(v1Prompt)
            totalV2PromptTok += estimateTokens(v2Prompt)
            totalV1OutTok += estimateTokens(v1Json)
            totalV2OutTok += estimateTokens(v2Json)
        }

        val inputReduction = 1.0 - (totalV2PromptTok.toDouble() / totalV1PromptTok.toDouble())
        val outputReduction = 1.0 - (totalV2OutTok.toDouble() / totalV1OutTok.toDouble())
        assertTrue(
            "expected >=40% input token reduction, got ${(inputReduction * 100).toInt()}% (v1=$totalV1PromptTok, v2=$totalV2PromptTok)",
            inputReduction >= 0.40
        )
        assertTrue(
            "expected >=60% output token reduction, got ${(outputReduction * 100).toInt()}% (v1=$totalV1OutTok, v2=$totalV2OutTok)",
            outputReduction >= 0.60
        )
        assertTrue(
            "static prefix must stay <= 160 est tokens, got ${estimateTokens(AgentL2GuiPlanner.COMPACT_PLAN_SYSTEM_PREFIX)}",
            estimateTokens(AgentL2GuiPlanner.COMPACT_PLAN_SYSTEM_PREFIX) <= 160
        )
    }

    @Test
    fun `observation formatter preserves Chinese, units, toggles, redacts secrets, bounds output, and binds snapshots`() {
        val nodes = listOf(
            node(0, "显示与亮度", y = 100, clickable = true, gen = 12L),
            node(1, "自动调节亮度", y = 200, cls = "android.widget.Switch", checked = true, clickable = true, gen = 12L),
            node(2, "深色模式", y = 300, cls = "android.widget.Switch", checked = false, clickable = true, gen = 12L),
            node(3, "刷新率 120 Hz", y = 400, gen = 12L),
            node(4, "剩余存储 64.5 GB", y = 500, gen = 12L),
            node(5, "音量 45 dB", y = 600, gen = 12L),
            node(6, "电量 82%", y = 700, gen = 12L),
            node(7, "SuperSecretPassword", y = 800, password = true, gen = 12L),
            node(8, "REDACTED_CARD", y = 900, redacted = true, gen = 12L),
            node(9, "密码与安全", y = 1000, clickable = true, gen = 12L),
            node(10, "••••••••", y = 1100, gen = 12L),
            node(11, "列表", y = 0, h = 2000, scrollable = true, cls = "androidx.recyclerview.widget.RecyclerView", gen = 12L)
        )
        val snap = GuiObservationSnapshot(
            sessionKey = "s1",
            packageName = "com.android.settings",
            generation = 12L,
            windowId = 5,
            nodes = nodes,
            widthPx = 1080,
            heightPx = 2400
        )

        val formatted = AgentCompactObservationFormatter.format(
            snapshot = snap,
            targetHints = listOf("亮度"),
            lastResult = "tap_ok:display",
            maxRows = 32,
            maxChars = 800,
            canScrollDown = true,
            canScrollUp = false
        )
        assertTrue(formatted.text.startsWith("page=com.android.settings/显示与亮度\n"))
        assertTrue(formatted.text.contains("gen=12 win=5"))
        assertTrue(formatted.text.contains("自动调节亮度 [ON]"))
        assertTrue(formatted.text.contains("深色模式 [OFF]"))
        assertTrue(formatted.text.contains("120 Hz"))
        assertTrue(formatted.text.contains("64.5 GB"))
        assertTrue(formatted.text.contains("45 dB"))
        assertTrue(formatted.text.contains("82%"))
        assertTrue(formatted.text.contains("密码与安全"))
        assertTrue(formatted.text.contains("scroll=down"))
        assertTrue(formatted.text.contains("last=tap_ok:display"))
        assertFalse(formatted.text.contains("SuperSecretPassword"))
        assertFalse(formatted.text.contains("REDACTED_CARD"))
        assertFalse(formatted.text.contains("••••••••"))

        assertTrue(formatted.isFreshFor(snap))
        assertFalse(formatted.isFreshFor(snap.copy(generation = 13L)))
        assertFalse(formatted.isFreshFor(snap.copy(windowId = 6)))
        assertNotNull(formatted.resolveRow(1, currentWindowId = 5, currentGeneration = 12L))
        assertNull(formatted.resolveRow(1, currentWindowId = 5, currentGeneration = 13L))
        assertNull(formatted.resolveRow(1, currentWindowId = 6, currentGeneration = 12L))

        val manyNodes = (1..60).map { i ->
            node(i, "项目$i 详情内容", y = i * 80, clickable = true, gen = 20L)
        } + node(61, "目标亮度调节", y = 5000, clickable = true, gen = 20L)
        val truncated = AgentCompactObservationFormatter.format(
            snapshot = snap.copy(generation = 20L, nodes = manyNodes),
            targetHints = listOf("亮度"),
            maxRows = 10,
            maxChars = 420
        )
        assertTrue(truncated.truncated)
        assertTrue(truncated.rows.size <= 10)
        assertTrue(truncated.text.length <= 420)
        assertTrue("target hint row must survive truncation", truncated.text.contains("目标亮度调节"))
    }

    @Test
    fun `observation formatter handles rawText redaction and two-pane region labeling`() {
        val rawFallback = AgentCompactObservationFormatter.format(
            GuiObservationSnapshot(
                sessionKey = "raw",
                packageName = "com.example.app",
                generation = 4L,
                windowId = 2,
                rawText = "密码与安全\npassword=Hunter2\n验证码: 654321\n电量 76%\n••••••"
            )
        )
        assertTrue(rawFallback.text.contains("密码与安全"))
        assertTrue(rawFallback.text.contains("password=[REDACTED]"))
        assertTrue(rawFallback.text.contains("验证码=[REDACTED]"))
        assertFalse(rawFallback.text.contains("Hunter2"))
        assertFalse(rawFallback.text.contains("654321"))
        assertTrue(rawFallback.text.contains("76%"))
        assertFalse(rawFallback.text.contains("••••••"))

        val twoPaneNodes = listOf(
            node(0, "左侧菜单", x = 0, y = 100, w = 400, h = 1600, scrollable = true, cls = "androidx.recyclerview.widget.RecyclerView", gen = 9L),
            node(1, "右侧详情", x = 440, y = 100, w = 1400, h = 1600, scrollable = true, cls = "androidx.recyclerview.widget.RecyclerView", gen = 9L),
            node(2, "亮度设置", x = 500, y = 200, w = 800, h = 100, gen = 9L)
        )
        val twoPane = AgentCompactObservationFormatter.format(
            GuiObservationSnapshot(
                sessionKey = "tab",
                packageName = "com.android.settings",
                generation = 9L,
                windowId = 1,
                nodes = twoPaneNodes,
                widthPx = 1920,
                heightPx = 1800
            ),
            targetHints = listOf("亮度")
        )
        assertEquals("right", twoPane.region)
    }

    @Test
    fun `rejects literal template placeholder launch targets`() {
        for (bad in listOf("pkg", "<app>", "<pkg>", "package", "app_name")) {
            val res = AgentCompactPlanCodec.parse("""{"v":2,"s":[["open","$bad"]]}""", fallbackGoal = "open app")
            assertTrue("expected Rejected for '$bad', got $res", res is GuiPlanParseResult.Rejected)
            assertEquals("INVALID_LAUNCH_TARGET", (res as GuiPlanParseResult.Rejected).code)
        }
    }

    private fun estimateTokens(text: String): Int {
        var cjk = 0
        var other = 0
        for (ch in text) {
            if (ch.code >= 0x2E80) cjk += 1 else other += 1
        }
        return ceil(cjk * 0.9 + other / 3.8).toInt().coerceAtLeast(1)
    }

    private fun node(
        index: Int,
        text: String,
        desc: String = "",
        cls: String = "android.widget.TextView",
        x: Int = 0,
        y: Int = 0,
        w: Int = 1000,
        h: Int = 80,
        clickable: Boolean = false,
        input: Boolean = false,
        checked: Boolean = false,
        selected: Boolean = false,
        scrollable: Boolean = false,
        password: Boolean = false,
        redacted: Boolean = false,
        gen: Long = 1L
    ): A11yNode = A11yNode(
        index = index,
        depth = 1,
        text = text,
        desc = desc,
        cls = cls,
        rect = A11yRect(x, y, w, h),
        clickable = clickable,
        input = input,
        checked = checked,
        selected = selected,
        scrollable = scrollable,
        password = password,
        redacted = redacted,
        ref = A11yNodeRef(gen, index)
    )
}
