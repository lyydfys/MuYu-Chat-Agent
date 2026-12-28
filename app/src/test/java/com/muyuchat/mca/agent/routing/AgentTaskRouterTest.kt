package com.muyuchat.mca.agent.routing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTaskRouterTest {

    private val defaultTools = setOf(
        "device.info",
        "device.status",
        "device.screen",
        "device.virtual_screen",
        "workspace.list",
        "workspace.read_text",
        "workspace.search_text",
        "http.get",
        "web.fetch"
    )

    @Test
    fun unambiguousClockQueriesRouteToL0WithoutHistoryOrFiles() {
        val decision = AgentTaskRouter.route(
            AgentRouteInput(
                goal = "现在几点了？",
                availableToolKeys = defaultTools
            )
        )
        assertEquals(RouteTier.L0_DETERMINISTIC, decision.tier)
        assertTrue(decision.clockMatched)
        assertTrue(decision.fallbackAllowed)
        assertTrue(decision.exclusions.isEmpty())
        assertTrue(decision.suggestedToolKeys.isEmpty())
    }

    @Test
    fun clockQueriesWithDisqualifiersNeverRouteToL0() {
        val withAttachment = AgentTaskRouter.route(
            AgentRouteInput(goal = "现在几点了？", hasAttachments = true, availableToolKeys = defaultTools)
        )
        assertEquals(RouteTier.L3_GENERAL_PLAN, withAttachment.tier)
        assertTrue(withAttachment.exclusions.contains("has_attachments"))

        val withTemplate = AgentTaskRouter.route(
            AgentRouteInput(goal = "现在几点了？", selectedTemplateId = "express", availableToolKeys = defaultTools)
        )
        assertEquals(RouteTier.L3_GENERAL_PLAN, withTemplate.tier)
        assertTrue(withTemplate.exclusions.contains("template_selected"))

        for (goal in listOf(
            "东京现在几点",
            "现在几点，明早提醒我",
            "现在几点了，帮我明早设置闹钟",
            "现在几点了\n帮我明早设置闹钟",
            "文件里写的现在几点"
        )) {
            val d = AgentTaskRouter.route(AgentRouteInput(goal = goal, availableToolKeys = defaultTools))
            assertFalse("Must not route to L0 for '$goal'", d.tier == RouteTier.L0_DETERMINISTIC)
            assertFalse("Clock must not match compound/disqualified '$goal'", d.clockMatched)
        }
    }

    @Test
    fun continuationsNegationsInterjectionsAndPendingQuestionsNeverStartShortcuts() {
        for (goal in listOf("继续", "不要发", "按刚才的时间继续", "continue", "don't send")) {
            val d = AgentTaskRouter.route(AgentRouteInput(goal = goal, availableToolKeys = defaultTools))
            assertEquals("Expected L3 for '$goal'", RouteTier.L3_GENERAL_PLAN, d.tier)
            assertFalse(d.fallbackAllowed)
            assertTrue(d.needsDisambiguation)
            assertTrue(d.exclusions.contains("continuation_or_negation"))
        }

        val interjection = AgentTaskRouter.route(
            AgentRouteInput(goal = "现在几点了", isActiveInterjection = true, availableToolKeys = defaultTools)
        )
        assertEquals(RouteTier.L3_GENERAL_PLAN, interjection.tier)
        assertTrue(interjection.exclusions.contains("active_interjection"))

        val pending = AgentTaskRouter.route(
            AgentRouteInput(goal = "查电量", hasPendingQuestion = true, availableToolKeys = defaultTools)
        )
        assertEquals(RouteTier.L3_GENERAL_PLAN, pending.tier)
        assertTrue(pending.exclusions.contains("pending_question"))
    }

    @Test
    fun l1AllowsBatteryDeviceInfoUniqueAppLaunchAndAuthorizedFileReadOnly() {
        val status = AgentTaskRouter.route(AgentRouteInput(goal = "查电量", availableToolKeys = defaultTools))
        assertEquals(RouteTier.L1_SINGLE_TOOL, status.tier)
        assertEquals(listOf("device.status"), status.suggestedToolKeys)
        assertTrue(status.fallbackAllowed)

        val info = AgentTaskRouter.route(AgentRouteInput(goal = "device info", availableToolKeys = defaultTools))
        assertEquals(RouteTier.L1_SINGLE_TOOL, info.tier)
        assertEquals(listOf("device.info"), info.suggestedToolKeys)
        assertTrue(info.fallbackAllowed)

        val launch = AgentTaskRouter.route(AgentRouteInput(goal = "打开开发者选项", availableToolKeys = defaultTools))
        assertEquals(RouteTier.L1_SINGLE_TOOL, launch.tier)
        assertEquals(listOf("device.screen"), launch.suggestedToolKeys)
        assertFalse("Side-effecting launch must not auto-fallback", launch.fallbackAllowed)

        val launchMultiWord = AgentTaskRouter.route(AgentRouteInput(goal = "open Google Maps", availableToolKeys = defaultTools))
        assertEquals(RouteTier.L1_SINGLE_TOOL, launchMultiWord.tier)

        val launchAmbiguous = AgentTaskRouter.route(AgentRouteInput(goal = "打开微信或QQ", availableToolKeys = defaultTools))
        assertEquals(RouteTier.L3_GENERAL_PLAN, launchAmbiguous.tier)
        assertTrue(launchAmbiguous.exclusions.contains("ambiguous_app_target"))

        val fileOk = AgentTaskRouter.route(AgentRouteInput(goal = "读取 inputs/notes.txt", availableToolKeys = defaultTools))
        assertEquals(RouteTier.L1_SINGLE_TOOL, fileOk.tier)
        assertEquals(listOf("workspace.read_text"), fileOk.suggestedToolKeys)
        assertTrue(fileOk.fallbackAllowed)

        val fileTraversal = AgentTaskRouter.route(AgentRouteInput(goal = "读取 ../secret.txt", availableToolKeys = defaultTools))
        assertEquals(RouteTier.L3_GENERAL_PLAN, fileTraversal.tier)
        assertTrue(fileTraversal.exclusions.contains("unauthorized_path"))

        val statusNoTool = AgentTaskRouter.route(AgentRouteInput(goal = "查电量", availableToolKeys = emptySet()))
        assertEquals(RouteTier.L3_GENERAL_PLAN, statusNoTool.tier)
        assertTrue(statusNoTool.exclusions.contains("tool_unavailable:device.status"))
    }

    @Test
    fun l2BoundedGuiRespectsExplicitSurfaceAndExcludesSensitiveAndComplexTasks() {
        val guiVirtual = AgentTaskRouter.route(
            AgentRouteInput(
                goal = "点击设置页的WLAN开关",
                explicitSurface = "virtual_screen",
                availableToolKeys = defaultTools,
                offlineForced = true,
                isCloud = false
            )
        )
        assertEquals(RouteTier.L2_BOUNDED_GUI, guiVirtual.tier)
        assertEquals(listOf("device.virtual_screen"), guiVirtual.suggestedToolKeys)
        assertFalse(guiVirtual.fallbackAllowed)
        assertTrue(guiVirtual.exclusions.contains("offline_no_cloud_vision"))

        val sensitive = AgentTaskRouter.route(
            AgentRouteInput(goal = "点击登录并输入密码", availableToolKeys = defaultTools)
        )
        assertEquals(RouteTier.L3_GENERAL_PLAN, sensitive.tier)
        assertTrue(sensitive.needsDisambiguation)
        assertTrue(sensitive.exclusions.contains("sensitive_or_auth_action"))

        val complex = AgentTaskRouter.route(
            AgentRouteInput(goal = "打开微信然后发消息给张三", availableToolKeys = defaultTools)
        )
        assertEquals(RouteTier.L3_GENERAL_PLAN, complex.tier)
        assertTrue(complex.exclusions.contains("compound_or_action"))
    }
}
