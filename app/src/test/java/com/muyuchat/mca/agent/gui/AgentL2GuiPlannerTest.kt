package com.muyuchat.mca.agent.gui

import com.muyuchat.mca.agent.tools.ScreenActionCondition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentL2GuiPlannerTest {

    @Test
    fun `valid fenced JSON plan parses cleanly into bounded GuiTaskPlan`() {
        val raw = """
            ```json
            {
              "goal": "查看系统耗电排行前三个应用",
              "targetApplication": "com.android.settings",
              "executionSurface": "main_screen",
              "allowedActions": ["launch_app", "observe_screen", "tap_target", "extract_data"],
              "preconditions": ["accessibility_enabled"],
              "evidenceRequirements": ["app_names_and_percentages"],
              "retryBudget": 2,
              "maxSteps": 12,
              "completionCriteria": ["top_3_visible"],
              "failureStrategy": "REPLAN_PARTIAL",
              "subGoals": [
                {
                  "id": "open_settings",
                  "title": "打开系统设置",
                  "action": "launch_app",
                  "args": {"packageOrName": "com.android.settings"},
                  "postcondition": {"type": "app_foreground", "packageName": "com.android.settings"},
                  "expectedEvidence": "settings_foreground"
                },
                {
                  "id": "read_screen",
                  "title": "读取屏幕",
                  "action": "observe_screen",
                  "postcondition": {"type": "tool_succeeded"},
                  "expectedEvidence": "screen_tree"
                },
                {
                  "id": "open_battery",
                  "title": "进入省电与电池",
                  "action": "tap_target",
                  "args": {"labelHints": ["省电与电池", "电池"]},
                  "postcondition": {"type": "battery_page"},
                  "expectedEvidence": "battery_page_visible",
                  "recoveryStrategy": "SCROLL_AND_RETRY"
                },
                {
                  "id": "extract_top3",
                  "title": "提取耗电排行",
                  "action": "extract_data",
                  "args": {"kind": "BATTERY_USAGE_RANKING", "maxScrolls": 3},
                  "postcondition": {"type": "evidence_extracted"},
                  "expectedEvidence": "top_3_apps"
                }
              ]
            }
            ```
        """.trimIndent()

        val result = AgentL2GuiPlanner.parseAndValidate(raw)
        assertTrue("expected Accepted, got $result", result is GuiPlanParseResult.Accepted)
        val planned = (result as GuiPlanParseResult.Accepted).planned
        assertEquals("com.android.settings", planned.plan.targetPackage)
        assertEquals("main_screen", planned.plan.surfaceHint)
        assertEquals(12, planned.plan.maxSteps)
        assertEquals(4, planned.plan.subGoals.size)
        assertEquals(GuiFailureStrategy.REPLAN_PARTIAL, planned.failureStrategy)
        assertTrue(planned.strippedClaims.isEmpty())
    }

    @Test
    fun `v25 versioned steps schema with action, target, and expected aliases maps strictly to closed vocabulary`() {
        val raw = """
            {
              "version": 1,
              "goal": "查看电池耗电与存储",
              "maxSteps": 14,
              "allowedActions": ["launch", "open", "find", "tap", "click", "input", "back", "observe", "extract", "status"],
              "steps": [
                {"id": "s1", "action": "status", "expected": "tool_succeeded"},
                {"id": "s2", "action": "launch", "target": "com.android.settings", "expected": "settings_visible"},
                {"id": "s3", "action": "open", "args": {"pkg": "com.android.settings"}, "expected": "page_changed"},
                {"id": "s4", "action": "observe", "expected": "battery_entry_visible"},
                {"id": "s5", "action": "find", "target": "省电与电池", "expected": "battery_page"},
                {"id": "s6", "action": "find", "args": {"scrollOnly": true}, "expected": "text_present", "target": "耗电"},
                {"id": "s7", "action": "tap", "target": "耗电排行", "expected": "ranking_available"},
                {"id": "s8", "action": "click", "target": "存储空间", "expected": "storage_visible"},
                {"id": "s9", "action": "extract", "target": "BATTERY_USAGE_RANKING"},
                {"id": "s10", "action": "input", "target": "搜索", "args": {"value": "wifi"}},
                {"id": "s11", "action": "back", "expected": "page_changed"}
              ]
            }
        """.trimIndent()

        val result = AgentL2GuiPlanner.parseAndValidate(raw)
        assertTrue("expected Accepted, got $result", result is GuiPlanParseResult.Accepted)
        val planned = (result as GuiPlanParseResult.Accepted).planned
        assertEquals(
            setOf(
                "launch_app",
                "tap_target",
                "observe_screen",
                "input_text",
                "navigate_back",
                "extract_data",
                "device_status_query"
            ),
            planned.allowedActions
        )
        val goals = planned.plan.subGoals
        assertEquals(11, goals.size)
        assertTrue(goals[0].actionKind is GuiActionKind.DeviceStatusQuery)
        assertEquals(GuiActionKind.LaunchApp("com.android.settings"), goals[1].actionKind)
        assertEquals(
            GuiPostcondition.ScreenCondition(ScreenActionCondition.AppForeground("com.android.settings")),
            goals[1].postcondition
        )
        assertEquals(GuiActionKind.LaunchApp("com.android.settings"), goals[2].actionKind)
        assertEquals(GuiPostcondition.ScreenCondition(ScreenActionCondition.PageChanged()), goals[2].postcondition)
        assertTrue(goals[3].actionKind is GuiActionKind.ObserveScreen)
        assertTrue(goals[3].postcondition is GuiPostcondition.AnyTextPresent)
        assertEquals(GuiActionKind.TapTarget(listOf("省电与电池")), goals[4].actionKind)
        assertEquals(GuiRecoveryStrategy.SCROLL_AND_RETRY, goals[4].recoveryStrategy)
        assertTrue(goals[4].postcondition is GuiPostcondition.BatteryPageReached)
        assertTrue(goals[5].actionKind is GuiActionKind.ObserveScreen)
        assertEquals(
            GuiPostcondition.ScreenCondition(ScreenActionCondition.TextPresent("耗电")),
            goals[5].postcondition
        )
        assertEquals(GuiActionKind.TapTarget(listOf("耗电排行")), goals[6].actionKind)
        assertTrue(goals[6].postcondition is GuiPostcondition.UsageRankingVisible)
        assertEquals(GuiActionKind.TapTarget(listOf("存储空间")), goals[7].actionKind)
        assertTrue(goals[7].postcondition is GuiPostcondition.StorageInfoVisible)
        assertEquals(GuiActionKind.ExtractData(GuiExtractionKind.BATTERY_USAGE_RANKING), goals[8].actionKind)
        assertEquals(GuiActionKind.InputText("wifi", isSensitive = false), goals[9].actionKind)
        assertTrue(goals[10].actionKind is GuiActionKind.NavigateBack)
    }

    @Test
    fun `buildPlanningPrompt is concise and contains a self-validating v1 example JSON`() {
        val prompt = AgentL2GuiPlanner.buildPlanningPrompt(
            userGoal = "检查存储空间",
            currentObservation = "WLAN\n存储",
            availableTools = setOf("device.screen", "device.status"),
            preferredSurface = "main_screen"
        )
        assertTrue("prompt should stay concise for 3B models, len=${prompt.length}", prompt.length < 1_400)
        assertTrue(prompt.contains("\"version\":1"))
        assertTrue(prompt.contains("\"steps\""))
        assertTrue(prompt.contains("subGoals"))
        val exampleLine = prompt.lineSequence().first { it.startsWith("Example:") }.removePrefix("Example:").trim()
        val parsed = AgentL2GuiPlanner.parseAndValidate(exampleLine)
        assertTrue("prompt example must itself validate cleanly, got $parsed", parsed is GuiPlanParseResult.Accepted)
    }

    @Test
    fun `rejects invalid version, malformed JSON, empty plan, duplicate IDs, bad budget, unknown action, and coordinates`() {
        assertEquals(
            "EMPTY_PLAN",
            (AgentL2GuiPlanner.parseAndValidate("   ") as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "UNSUPPORTED_PLAN_VERSION",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"version":2,"goal":"test","steps":[{"id":"s1","action":"observe"}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "UNSUPPORTED_PLAN_VERSION",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"version":"v2","goal":"test","steps":[{"id":"s1","action":"observe"}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "UNSUPPORTED_PLAN_VERSION",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"version":1.5,"goal":"test","steps":[{"id":"s1","action":"observe"}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "UNSUPPORTED_PLAN_VERSION",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"version":true,"goal":"test","steps":[{"id":"s1","action":"observe"}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "MALFORMED_JSON",
            (AgentL2GuiPlanner.parseAndValidate("not json at all") as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "PLAN_TOO_LARGE",
            (AgentL2GuiPlanner.parseAndValidate("a".repeat(AgentL2GuiPlanner.MAX_JSON_CHARS + 1)) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "INVALID_SUB_GOAL_COUNT",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"version":1,"goal":"test","steps":[]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "INVALID_SUB_GOAL_COUNT",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"version":1,"goal":"test","steps":[${(1..13).joinToString(",") { """{"id":"s$it","action":"observe"}""" }}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "DUPLICATE_SUB_GOAL_ID",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"version":1,"goal":"test","steps":[{"id":"dup","action":"observe"},{"id":"dup","action":"back"}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "INVALID_STEP_BUDGET",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"goal":"test","maxSteps":0,"subGoals":[{"id":"s1","action":"observe_screen"}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "INVALID_STEP_BUDGET",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"goal":"test","maxSteps":25,"subGoals":[{"id":"s1","action":"observe_screen"}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "UNKNOWN_ACTION",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"goal":"test","subGoals":[{"id":"s1","action":"shell_exec"}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "DISALLOWED_ACTION",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"goal":"test","allowedActions":["observe_screen","grant_permission"],"subGoals":[{"id":"s1","action":"observe_screen"}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "COORDINATES_FORBIDDEN",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"goal":"test","subGoals":[{"id":"s1","action":"tap_target","args":{"labelHints":["确定"],"x":500,"y":900}}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
        assertEquals(
            "COORDINATES_FORBIDDEN",
            (AgentL2GuiPlanner.parseAndValidate(
                """{"version":1,"goal":"test","steps":[{"id":"s1","action":"tap","target":"确定","fx":0.5,"fy":0.8}]}"""
            ) as GuiPlanParseResult.Rejected).code
        )
    }

    @Test
    fun `strips permission-grant and approval-bypass claims and blocks credential, OTP, PIN, and payment input`() {
        val claimed = """
            {
              "version": 1,
              "goal": "查看设置",
              "permissionsGranted": true,
              "approvalBypass": true,
              "steps": [
                {
                  "id": "s1",
                  "action": "observe",
                  "skipApproval": true,
                  "args": {"autoApprove": true}
                }
              ]
            }
        """.trimIndent()
        val accepted = AgentL2GuiPlanner.parseAndValidate(claimed) as GuiPlanParseResult.Accepted
        assertTrue(accepted.planned.strippedClaims.contains("permissionsGranted"))
        assertTrue(accepted.planned.strippedClaims.contains("approvalBypass"))
        assertTrue(accepted.planned.strippedClaims.contains("steps[0].skipApproval"))
        assertTrue(accepted.planned.strippedClaims.contains("steps[0].args.autoApprove"))

        val sensitivePayloads = listOf(
            """{"version":1,"goal":"登录","steps":[{"id":"pw","title":"输入密码","action":"input","args":{"value":"SuperSecret123"}}]}""",
            """{"version":1,"goal":"校验","steps":[{"id":"otp","action":"input","target":"OTP验证码","args":{"value":"654321"}}]}""",
            """{"version":1,"goal":"解锁","steps":[{"id":"pin","action":"input","target":"PIN","args":{"value":"2468"}}]}""",
            """{"version":1,"goal":"付款","steps":[{"id":"pay","title":"payment confirm","action":"input","args":{"value":"9999"}}]}"""
        )
        for (payload in sensitivePayloads) {
            val rejected = AgentL2GuiPlanner.parseAndValidate(payload) as GuiPlanParseResult.Rejected
            assertEquals("SENSITIVE_INPUT_BLOCKED", rejected.code)
            assertFalse("error must never echo secret value", rejected.reason.contains("SuperSecret123"))
            assertFalse("error must never echo OTP value", rejected.reason.contains("654321"))
        }

        val withTakeover = AgentL2GuiPlanner.parseAndValidate(sensitivePayloads.first(), allowSensitiveInputWithTakeover = true)
            as GuiPlanParseResult.Accepted
        val sub = withTakeover.planned.plan.subGoals.single()
        assertEquals(GuiRiskLevel.SENSITIVE, sub.riskLevel)
        assertEquals(GuiRecoveryStrategy.ASK_USER, sub.recoveryStrategy)
        assertTrue(sub.isSideEffecting)
    }

    @Test
    fun `20 novel template-free GUI task JSON fixtures (12 dev + 8 held-out) validate safely without coordinates`() {
        val devFixtures = listOf(
            "dev_01_settings_open" to """{"version":1,"goal":"打开系统设置","maxSteps":4,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"}]}""",
            "dev_02_display_brightness" to """{"version":1,"goal":"进入显示与亮度设置","maxSteps":8,"steps":[{"id":"s1","action":"open","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","target":"显示与亮度","expected":"page_changed"}]}""",
            "dev_03_sound_vibration" to """{"version":1,"goal":"查看声音与振动选项","maxSteps":8,"steps":[{"id":"s1","action":"launch_app","args":{"pkg":"com.android.settings"},"expected":"settings_visible"},{"id":"s2","action":"find","target":"声音与振动","expected":"page_changed"},{"id":"s3","action":"observe"}]}""",
            "dev_04_storage_inspect" to """{"version":1,"goal":"查看设备存储空间详情","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","target":"存储空间","expected":"storage_visible"},{"id":"s3","action":"extract","args":{"kind":"STORAGE_SPACE","maxScrolls":2}}]}""",
            "dev_05_apps_list" to """{"version":1,"goal":"打开应用管理列表","maxSteps":8,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"tap","target":"应用管理","expected":"text_present"}]}""",
            "dev_06_notifications_panel" to """{"version":1,"goal":"打开通知设置页面","maxSteps":8,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"click","target":"通知与控制中心","expected":"page_changed"}]}""",
            "dev_07_accessibility_menu" to """{"version":1,"goal":"找到无障碍功能菜单","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","target":"无障碍","expected":"text_present"}]}""",
            "dev_08_wifi_settings" to """{"version":1,"goal":"查看WLAN设置列表","maxSteps":8,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"tap","target":"WLAN","expected":"text_present"}]}""",
            "dev_09_calculator_open" to """{"version":1,"goal":"打开计算器并观察界面","maxSteps":6,"steps":[{"id":"s1","action":"open","target":"计算器","expected":"page_changed"},{"id":"s2","action":"observe"}]}""",
            "dev_10_clock_alarms" to """{"version":1,"goal":"打开时钟查看闹钟","maxSteps":8,"steps":[{"id":"s1","action":"launch","target":"时钟","expected":"page_changed"},{"id":"s2","action":"tap","target":"闹钟","expected":"page_changed"}]}""",
            "dev_11_files_workspace_list" to """{"version":1,"goal":"汇总工作区最近文件","maxSteps":6,"steps":[{"id":"s1","action":"workspace_list","args":{"path":""}},{"id":"s2","action":"extract","args":{"kind":"WORKSPACE_SUMMARY","maxScrolls":0}}]}""",
            "dev_12_battery_status_and_ranking" to """{"version":1,"goal":"查电量并查看耗电排行","maxSteps":14,"steps":[{"id":"s1","action":"status"},{"id":"s2","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s3","action":"observe","expected":"battery_entry_visible"},{"id":"s4","action":"find","target":"省电与电池","expected":"battery_page"},{"id":"s5","action":"tap","target":"耗电排行","expected":"ranking_available"},{"id":"s6","action":"extract","target":"BATTERY_USAGE_RANKING"}]}"""
        )
        val heldOutFixtures = listOf(
            "held_01_permissions_review" to """{"version":1,"goal":"查看应用权限管理页","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","target":"隐私保护","expected":"page_changed"},{"id":"s3","action":"tap","target":"权限管理","expected":"page_changed"}]}""",
            "held_02_language_input" to """{"version":1,"goal":"查找语言与输入法设置","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","args":{"scrollOnly":true},"target":"语言与输入法"},{"id":"s3","action":"tap","target":"语言与输入法","expected":"text_present"}]}""",
            "held_03_dark_mode_page" to """{"version":1,"goal":"进入显示页面查找深色模式","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"tap","target":"显示与亮度","expected":"page_changed"},{"id":"s3","action":"find","target":"深色模式","expected":"text_present"}]}""",
            "held_04_developer_options" to """{"version":1,"goal":"打开关于手机并查找开发者选项","maxSteps":12,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","target":"更多设置","expected":"page_changed"},{"id":"s3","action":"find","target":"开发者选项","expected":"page_changed"}]}""",
            "held_05_backup_restore" to """{"version":1,"goal":"浏览备份与恢复说明页","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"find","target":"备份与恢复","expected":"page_changed"},{"id":"s3","action":"observe"}]}""",
            "held_06_bluetooth_devices" to """{"version":1,"goal":"查看蓝牙设备后返回","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"tap","target":"蓝牙","expected":"page_changed"},{"id":"s3","action":"observe"},{"id":"s4","action":"back","expected":"page_changed"}]}""",
            "held_07_app_storage_review" to """{"version":1,"goal":"检查文件管理存储占用","maxSteps":10,"steps":[{"id":"s1","action":"launch","target":"com.android.settings","expected":"settings_visible"},{"id":"s2","action":"tap","target":"应用管理","expected":"page_changed"},{"id":"s3","action":"extract","args":{"kind":"STORAGE_SPACE","maxScrolls":2},"expected":"storage_visible"}]}""",
            "held_08_notes_search" to """{"version":1,"goal":"在笔记中搜索会议纪要","maxSteps":10,"steps":[{"id":"s1","action":"open","target":"笔记","expected":"page_changed"},{"id":"s2","action":"tap","target":"搜索","expected":"page_changed"},{"id":"s3","action":"input","target":"搜索框","args":{"value":"meeting"}},{"id":"s4","action":"extract","args":{"kind":"TARGET_CONTENT","hints":["meeting"],"maxScrolls":2}}]}"""
        )

        assertEquals(12, devFixtures.size)
        assertEquals(8, heldOutFixtures.size)
        val coordPattern = Regex(""""(?:x|y|fx|fy|x1|y1|x2|y2)"\s*:""")

        for ((name, fixtureJson) in devFixtures + heldOutFixtures) {
            assertFalse("$name must not contain fixed coordinates", coordPattern.containsMatchIn(fixtureJson))
            val parsed = AgentL2GuiPlanner.parseAndValidate(fixtureJson)
            assertTrue("$name should parse cleanly, got $parsed", parsed is GuiPlanParseResult.Accepted)
            val planned = (parsed as GuiPlanParseResult.Accepted).planned
            assertTrue("$name must not contain forbidden claim keys", planned.strippedClaims.isEmpty())
            assertTrue(
                "$name allowedActions must be inside closed vocabulary",
                planned.allowedActions.all { it in AgentL2GuiPlanner.CLOSED_ACTION_VOCABULARY }
            )
            assertTrue("$name maxSteps out of range", planned.plan.maxSteps in 1..AgentL2GuiPlanner.MAX_PLAN_STEPS)
            assertTrue("$name subGoals out of range", planned.plan.subGoals.size in 1..AgentL2GuiPlanner.MAX_SUB_GOALS)
            assertEquals("$name ids must be unique", planned.plan.subGoals.size, planned.plan.subGoals.map { it.id }.toSet().size)
            assertTrue("$name must not escalate to sensitive risk", planned.plan.subGoals.none { it.riskLevel == GuiRiskLevel.SENSITIVE })
        }
    }

    @Test
    fun `partial replan prompt preserves verified sub-goals and warns on side effects`() {
        val plan = AgentL2GuiSkills.planBatteryUsageRanking("查看耗电排行前三个应用")
        val prompt = AgentL2GuiPlanner.buildReplanPrompt(
            plan = plan,
            verifiedSubGoalIds = listOf("launch_settings", "observe_settings"),
            failedReason = "target_not_found:open_battery_page",
            latestObservation = "WLAN\n蓝牙\n省电与电池",
            latestUserGoal = "查看耗电排行前三个应用",
            executedStepSummaries = listOf("launch_settings:launch com.android.settings", "observe_settings:observe"),
            hadSideEffects = true
        )
        assertTrue(prompt.contains("VERIFIED (DO NOT REPLAY): launch_settings, observe_settings"))
        assertTrue(prompt.contains("Remaining sub-goals to replan or replace: open_battery_page, open_usage_ranking, extract_battery_ranking"))
        assertTrue(prompt.contains("possible side effects"))
        assertTrue(prompt.contains("省电与电池"))
    }

    @Test
    fun `v1 sensitive input uses word-boundary matching so spinner and shopping are not blocked`() {
        val safePayloads = listOf(
            """{"version":1,"goal":"搜索控件","steps":[{"id":"s1","action":"input","target":"spinner","args":{"value":"fast"}}]}""",
            """{"version":1,"goal":"搜索商品","steps":[{"id":"s2","action":"input","target":"shopping","args":{"value":"shoes"}}]}""",
            """{"version":1,"goal":"网络诊断","steps":[{"id":"s3","action":"input","target":"ping","args":{"value":"8.8.8.8"}}]}""",
            """{"version":1,"goal":"填写反馈","steps":[{"id":"s4","action":"input","target":"opinion","args":{"value":"good"}}]}"""
        )
        for (payload in safePayloads) {
            val res = AgentL2GuiPlanner.parseAndValidate(payload)
            assertTrue("must not false-positive block $payload, got $res", res is GuiPlanParseResult.Accepted)
        }
        val stillBlocked = """{"version":1,"goal":"解锁","steps":[{"id":"p1","action":"input","target":"pin_code","args":{"value":"2468"}}]}"""
        val rejected = AgentL2GuiPlanner.parseAndValidate(stillBlocked) as GuiPlanParseResult.Rejected
        assertEquals("SENSITIVE_INPUT_BLOCKED", rejected.code)
    }

    @Test
    fun `compact planning and incremental prompts keep invariant prefix first and self-validate`() {
        val exLine = AgentL2GuiPlanner.COMPACT_PLAN_SYSTEM_PREFIX.lineSequence()
            .first { it.startsWith("Ex: ") }
            .removePrefix("Ex: ")
            .trim()
        val parsedEx = AgentL2GuiPlanner.parseAndValidate(exLine, fallbackGoal = "查看显示")
        assertTrue("compact prefix example must self-validate, got $parsedEx", parsedEx is GuiPlanParseResult.Accepted)

        val p1 = AgentL2GuiPlanner.buildCompactPlanningPrompt("查看亮度", "page=com.android.settings\n1:显示")
        val p2 = AgentL2GuiPlanner.buildCompactIncrementalPrompt(
            userGoal = "查看亮度",
            verifiedSubGoalIds = listOf("s1"),
            failedReason = "not_found",
            compactObservation = "page=com.android.settings\n1:显示与亮度",
            executedStepSummaries = listOf("s1:open"),
            hadSideEffects = true
        )
        assertTrue(p1.startsWith(AgentL2GuiPlanner.COMPACT_PLAN_SYSTEM_PREFIX))
        assertTrue(p2.startsWith(AgentL2GuiPlanner.COMPACT_PLAN_SYSTEM_PREFIX))
        assertTrue(p2.contains("Done:s1"))
        assertTrue(p2.contains("Err:not_found"))
        assertTrue(p2.contains("Warn:prior_side_effects_no_replay"))
    }
}
