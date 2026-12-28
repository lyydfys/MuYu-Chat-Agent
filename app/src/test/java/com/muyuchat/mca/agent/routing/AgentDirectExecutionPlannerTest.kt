package com.muyuchat.mca.agent.routing

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentDirectExecutionPlannerTest {

    private val allTools = setOf(
        "device.status",
        "device.info",
        "device.screen",
        "device.virtual_screen",
        "workspace.read_text",
        "workspace.list"
    )
    private val fixedInstant = Instant.parse("2026-12-25T06:30:00Z")
    private val shanghai = ZoneId.of("Asia/Shanghai")

    private fun route(
        goal: String,
        hasAttachments: Boolean = false,
        template: String? = null,
        surface: String? = null
    ) = AgentTaskRouter.route(
        AgentRouteInput(
            goal = goal,
            hasAttachments = hasAttachments,
            selectedTemplateId = template,
            explicitSurface = surface,
            availableToolKeys = allTools
        )
    )

    @Test
    fun l0ClockQueryProducesLocalAnswerWithoutTools() {
        val goal = "现在几点了"
        val plan = AgentDirectExecutionPlanner.plan(
            goal = goal,
            decision = route(goal),
            availableToolKeys = allTools,
            nowInstant = fixedInstant,
            zoneId = shanghai
        )
        assertTrue(plan is DirectExecutionPlan.LocalAnswer)
        val local = plan as DirectExecutionPlan.LocalAnswer
        assertEquals(RouteTier.L0_DETERMINISTIC, local.tier)
        assertTrue(local.answer.contains("14:30:00"))

        val enGoal = "what time is it and how long until tomorrow"
        val enPlan = AgentDirectExecutionPlanner.plan(
            goal = enGoal,
            decision = route(enGoal),
            availableToolKeys = allTools,
            nowInstant = fixedInstant,
            zoneId = shanghai
        )
        assertTrue("expected LocalAnswer for D18 English pair, got $enPlan", enPlan is DirectExecutionPlan.LocalAnswer)
        val enAns = (enPlan as DirectExecutionPlan.LocalAnswer).answer
        assertTrue(enAns.contains("14:30:00"))
        assertTrue(enAns.contains("9 hours 30 minutes 0 seconds"))
    }

    @Test
    fun l0ArithmeticComputesDeterministicallyAndHandlesUnicodeOperators() {
        assertEquals("60", AgentL0Calculator.evaluate("(12 + 8) × 3"))
        assertEquals("14", AgentL0Calculator.evaluate("计算 100 ÷ 10 + 4"))
        assertEquals("2.5", AgentL0Calculator.evaluate("what is 5 / 2?"))
        assertEquals("555", AgentL0Calculator.evaluate("123+432"))

        val plan = AgentDirectExecutionPlanner.plan(
            goal = "计算 123 × 4 + 8",
            decision = route("计算 123 × 4 + 8"),
            availableToolKeys = allTools
        )
        assertTrue(plan is DirectExecutionPlan.LocalAnswer)
        assertEquals("计算结果：500", (plan as DirectExecutionPlan.LocalAnswer).answer)
    }

    @Test
    fun l0ArithmeticRejectsUnsafeOrCompoundExpressions() {
        assertNull(AgentL0Calculator.evaluate("42"))
        assertNull(AgentL0Calculator.evaluate("1/0"))
        assertNull(AgentL0Calculator.evaluate("1+2 然后发给张三"))
        assertNull(AgentL0Calculator.evaluate("1 + x"))
        assertNull(AgentL0Calculator.evaluate("(".repeat(20) + "1+1" + ")".repeat(20)))
        assertNull(AgentL0Calculator.evaluate("999999999999999 * 999999999999999"))
    }

    @Test
    fun compoundClockInstructionNeverTakesL0Shortcut() {
        val goal = "现在几点了，帮我明早设置闹钟"
        val plan = AgentDirectExecutionPlanner.plan(
            goal = goal,
            decision = route(goal),
            availableToolKeys = allTools,
            nowInstant = fixedInstant,
            zoneId = shanghai
        )
        assertNull(plan)
    }

    @Test
    fun l1BatteryQueryProducesDeviceStatusSingleToolPlanAndFormatsResult() {
        val goal = "查询电量"
        val plan = AgentDirectExecutionPlanner.plan(
            goal = goal,
            decision = route(goal),
            availableToolKeys = allTools
        ) as? DirectExecutionPlan.SingleTool
        assertNotNull(plan)
        assertEquals("device.status", plan!!.toolKey)
        assertEquals("{}", plan.argumentsJson)
        val formatted = plan.formatSuccess(
            "ok",
            """{"data":{"batteryPercent":82,"charging":true,"networkType":"wifi","storageFreeBytes":10737418240,"storageTotalBytes":21474836480}}"""
        )
        assertTrue(formatted.contains("82%"))
        assertTrue(formatted.contains("正在充电"))
        assertTrue(formatted.contains("wifi"))
    }

    @Test
    fun l1DeviceInfoProducesDeviceInfoSingleToolPlan() {
        val goal = "查看设备信息"
        val plan = AgentDirectExecutionPlanner.plan(
            goal = goal,
            decision = route(goal),
            availableToolKeys = allTools
        ) as? DirectExecutionPlan.SingleTool
        assertNotNull(plan)
        assertEquals("device.info", plan!!.toolKey)
        val formatted = plan.formatSuccess(
            "ok",
            """{"data":{"manufacturer":"Xiaomi","model":"25091RP04C","androidRelease":"16","sdkInt":36,"supportedAbis":["arm64-v8a"]}}"""
        )
        assertTrue(formatted.contains("Xiaomi 25091RP04C"))
        assertTrue(formatted.contains("arm64-v8a"))
    }

    @Test
    fun l1AppLaunchUsesMainOrVirtualSurfaceHonesty() {
        val mainPlan = AgentDirectExecutionPlanner.plan(
            goal = "打开微信",
            decision = route("打开微信", surface = "main_screen"),
            availableToolKeys = allTools,
            explicitSurface = "main_screen"
        ) as? DirectExecutionPlan.SingleTool
        assertNotNull(mainPlan)
        assertEquals("device.screen", mainPlan!!.toolKey)
        assertTrue(mainPlan.argumentsJson.contains("\"action\":\"launch\""))
        assertTrue(mainPlan.argumentsJson.contains("微信"))

        // Virtual screen open requires a package id, not a fuzzy app display name.
        assertNull(
            AgentDirectExecutionPlanner.plan(
                goal = "打开微信",
                decision = route("打开微信", surface = "virtual_screen"),
                availableToolKeys = allTools,
                explicitSurface = "virtual_screen"
            )
        )
        val vPlan = AgentDirectExecutionPlanner.plan(
            goal = "打开 com.tencent.mm",
            decision = route("打开 com.tencent.mm", surface = "virtual_screen"),
            availableToolKeys = allTools,
            explicitSurface = "virtual_screen"
        ) as? DirectExecutionPlan.SingleTool
        assertNotNull(vPlan)
        assertEquals("device.virtual_screen", vPlan!!.toolKey)
        assertTrue(vPlan.argumentsJson.contains("\"pkg\":\"com.tencent.mm\""))
    }

    @Test
    fun l1WorkspaceReadAndListRespectSafetyAndTemplates() {
        val readPlan = AgentDirectExecutionPlanner.plan(
            goal = "读取文件 inputs/notes.txt",
            decision = route("读取文件 inputs/notes.txt"),
            availableToolKeys = allTools
        ) as? DirectExecutionPlan.SingleTool
        assertNotNull(readPlan)
        assertEquals("workspace.read_text", readPlan!!.toolKey)
        assertTrue(readPlan.argumentsJson.contains("inputs/notes.txt"))

        val listPlan = AgentDirectExecutionPlanner.plan(
            goal = "列出文件",
            decision = route("列出文件"),
            availableToolKeys = allTools
        ) as? DirectExecutionPlan.SingleTool
        assertNotNull(listPlan)
        assertEquals("workspace.list", listPlan!!.toolKey)

        // Attachments and templates must always enter the full loop.
        assertNull(
            AgentDirectExecutionPlanner.plan(
                goal = "查询电量",
                decision = route("查询电量", hasAttachments = true),
                availableToolKeys = allTools,
                hasAttachments = true
            )
        )
        assertNull(
            AgentDirectExecutionPlanner.plan(
                goal = "查询电量",
                decision = route("查询电量", template = "BATTERY"),
                availableToolKeys = allTools,
                selectedTemplateId = "BATTERY"
            )
        )
    }

    @Test
    fun simpleEnglishBatteryCompoundGoalGuardAcceptsRankingOnlyAndRejectsExtraActions() {
        assertTrue(
            com.muyuchat.mca.agent.composition.DirectExecutionVerification.isSimpleBatteryCompoundGoal(
                "open settings and check battery usage ranking"
            )
        )
        assertTrue(
            !com.muyuchat.mca.agent.composition.DirectExecutionVerification.isSimpleBatteryCompoundGoal(
                "open settings and check battery usage and remind me to charge"
            )
        )
        assertTrue(
            !com.muyuchat.mca.agent.composition.DirectExecutionVerification.isSimpleBatteryCompoundGoal(
                "open settings, check battery usage ranking"
            )
        )
        assertTrue(
            !com.muyuchat.mca.agent.composition.DirectExecutionVerification.isSimpleBatteryCompoundGoal(
                "open settings and then check battery usage"
            )
        )
    }
}
