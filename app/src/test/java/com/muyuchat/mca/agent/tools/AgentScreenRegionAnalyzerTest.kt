package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.a11y.policy.A11yCommand
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yOutcome
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.core.dsh.a11y.policy.A11yScrollDirection
import com.muyuchat.core.dsh.a11y.policy.A11yScrollResult
import com.muyuchat.core.dsh.a11y.policy.A11yTreeSnapshot
import com.muyuchat.mca.agent.gui.AgentGoalEvidenceVerifier
import com.muyuchat.mca.agent.gui.AgentL2GuiExtractors
import com.muyuchat.mca.agent.gui.GuiObservationSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for [AgentScreenRegionAnalyzer] and its [AndroidAgentScreenPort] scroll wiring.
 *
 * Uses the real Xiaomi Pad 8 Pro HyperOS two-pane Settings geometry (2136x3200) without any
 * hardcoded device-model rules or Android imports.
 */
class AgentScreenRegionAnalyzerTest {

    @Test
    fun `two-pane HyperOS Settings selects main RecyclerView over left sidebar and Spinner`() {
        val nodes = twoPaneBatteryNodes()
        val analysis = AgentScreenRegionAnalyzer.analyze(
            nodes = nodes,
            screenWidth = 2136,
            screenHeight = 3200
        )

        assertTrue(analysis.isTwoPane)
        val sidebar = analysis.scrollableCandidates.first { it.node.index == 0 }
        val main = analysis.scrollableCandidates.first { it.node.index == 1 }
        val spinner = analysis.scrollableCandidates.first { it.node.index == 2 }

        assertEquals(ScreenRegionKind.SIDEBAR, sidebar.kind)
        assertEquals(ScreenRegionKind.MAIN_CONTENT, main.kind)
        assertTrue(spinner.isPickerOrControl)

        val plan = AgentScreenRegionAnalyzer.selectScrollTarget(
            nodes = nodes,
            forward = true,
            screenWidth = 2136,
            screenHeight = 3200
        )
        assertNotNull(plan.selected)
        assertEquals(1, plan.selected!!.node.index)
        assertEquals(ScreenRegionKind.MAIN_CONTENT, plan.selected!!.kind)
        assertSwipeInsideBounds(plan, main.visibleBounds)
    }

    @Test
    fun `sidebar hint or matching sidebar item selects left navigation pane`() {
        val nodes = twoPaneBatteryNodes()
        val byHint = AgentScreenRegionAnalyzer.selectScrollTarget(
            nodes = nodes,
            forward = true,
            screenWidth = 2136,
            screenHeight = 3200,
            targetHints = listOf("蓝牙", "WLAN")
        )
        assertEquals(0, byHint.selected?.node?.index)
        assertEquals(ScreenRegionKind.SIDEBAR, byHint.selected?.kind)
        assertSwipeInsideBounds(byHint, A11yRect(0, 536, 854, 2664))

        val byRegion = AgentScreenRegionAnalyzer.selectScrollTarget(
            nodes = nodes,
            forward = false,
            screenWidth = 2136,
            screenHeight = 3200,
            regionHint = "sidebar"
        )
        assertEquals(0, byRegion.selected?.node?.index)
        assertEquals(ScreenRegionKind.SIDEBAR, byRegion.selected?.kind)
        assertTrue(byRegion.swipeStart!!.y < byRegion.swipeEnd!!.y)
    }

    @Test
    fun `portrait single-pane and landscape two-pane classify cleanly`() {
        val portrait = listOf(
            node(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 220, 1080, 2000), scrollable = true),
            node(1, "android.widget.Spinner", A11yRect(820, 420, 180, 72), scrollable = true),
            node(2, "android.widget.TextView", A11yRect(0, 0, 1080, 160), text = "电池"),
            node(3, "android.widget.LinearLayout", A11yRect(0, 2220, 1080, 180))
        )
        val portraitAnalysis = AgentScreenRegionAnalyzer.analyze(portrait, 1080, 2400)
        assertTrue(!portraitAnalysis.isTwoPane)
        assertEquals(0, portraitAnalysis.scrollableCandidates.first().node.index)
        assertEquals(ScreenRegionKind.HEADER, portraitAnalysis.regions.first { it.node.index == 2 }.kind)
        assertEquals(ScreenRegionKind.BOTTOM_NAV, portraitAnalysis.regions.first { it.node.index == 3 }.kind)

        val landscape = listOf(
            node(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 180, 900, 1620), scrollable = true),
            node(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(920, 180, 1960, 1620), scrollable = true)
        )
        val landscapePlan = AgentScreenRegionAnalyzer.selectScrollTarget(landscape, screenWidth = 2880, screenHeight = 1800)
        assertTrue(AgentScreenRegionAnalyzer.analyze(landscape, 2880, 1800).isTwoPane)
        assertEquals(1, landscapePlan.selected?.node?.index)
    }

    @Test
    fun `dialog scrollable takes precedence over background main content`() {
        val nodes = listOf(
            node(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 200, 1080, 2000), scrollable = true),
            node(1, "androidx.appcompat.app.AlertDialog", A11yRect(120, 600, 840, 1000), scrollable = true)
        )
        val plan = AgentScreenRegionAnalyzer.selectScrollTarget(nodes, screenWidth = 1080, screenHeight = 2400)
        assertEquals(1, plan.selected?.node?.index)
        assertEquals(ScreenRegionKind.DIALOG, plan.selected?.kind)
        assertEquals("dialog_precedence", plan.reason)
        assertSwipeInsideBounds(plan, A11yRect(120, 600, 840, 1000))
    }

    @Test
    fun `horizontal swipe points stay strictly inside container bounds`() {
        val rect = A11yRect(200, 400, 700, 300)
        val forward = AgentScreenRegionAnalyzer.computeSwipePoints(rect, forward = true, horizontal = true, screenWidth = 1200, screenHeight = 2400)
        val backward = AgentScreenRegionAnalyzer.computeSwipePoints(rect, forward = false, horizontal = true, screenWidth = 1200, screenHeight = 2400)
        assertNotNull(forward)
        assertNotNull(backward)
        assertTrue(forward!!.first.x > forward.second.x)
        assertTrue(backward!!.first.x < backward.second.x)
        assertTrue(rect.contains(forward.first) && rect.contains(forward.second))
        assertTrue(rect.contains(backward.first) && rect.contains(backward.second))
        assertNull(AgentScreenRegionAnalyzer.computeSwipePoints(A11yRect(10, 10, 20, 20), true))
    }

    @Test
    fun `AndroidAgentScreenPort forwards analyzed targetBounds to A11yCommand Scroll`() = runBlocking {
        val sentCommands = mutableListOf<A11yCommand>()
        val nodes = twoPaneBatteryNodes()
        val engine = AgentScreenEngine { cmd ->
            sentCommands += cmd
            when (cmd) {
                A11yCommand.Dump -> A11yOutcome.Dump(
                    A11yTreeSnapshot(1L, "com.android.settings", 1, nodes, false, false, 0)
                )
                is A11yCommand.Scroll -> A11yOutcome.Scroll(A11yScrollResult(cmd.direction, "node", null))
                else -> error("unexpected $cmd")
            }
        }
        val port = AndroidAgentScreenPort(
            engineProvider = { engine },
            snapshotParser = { "settings" },
            encodeImage = { null },
            readScreenshot = { null }
        )

        val out = port.act(AgentScreenAction.Scroll(forward = true, regionHint = "main_content"))
        assertTrue(out is AgentScreenOutcome.Observed)
        assertTrue((out as AgentScreenOutcome.Observed).text.contains("region=main_content"))

        val scrollCmd = sentCommands.filterIsInstance<A11yCommand.Scroll>().single()
        assertEquals(A11yScrollDirection.DOWN, scrollCmd.direction)
        assertEquals(A11yRect(874, 391, 1242, 2809), scrollCmd.targetBounds)

        val outOfRange = port.act(AgentScreenAction.Scroll(forward = true, containerIndex = 99))
        assertTrue(outOfRange is AgentScreenOutcome.Failed)
        assertTrue((outOfRange as AgentScreenOutcome.Failed).reason.contains("containerIndex"))
    }

    @Test
    fun `dual-pane tablet with scrollable sidebar and short non-scrollable detail isolates right pane`() {
        val searchBox = node(1, "android.widget.TextView", A11yRect(48, 246, 758, 120), text = "搜索系统设置项")
        val leftWlan = node(2, "android.widget.TextView", A11yRect(120, 700, 300, 80), text = "WLAN")
        val leftBt = node(3, "android.widget.TextView", A11yRect(120, 860, 300, 80), text = "蓝牙")
        val btSwitch = node(
            4,
            "android.widget.LinearLayout",
            A11yRect(906, 246, 1178, 145),
            desc = "蓝牙",
            clickable = true,
            checkable = true,
            checked = true
        )
        val pairedHeader = node(5, "android.widget.TextView", A11yRect(906, 460, 500, 80), text = "已配对设备")
        val topChrome = node(6, "android.widget.LinearLayout", A11yRect(0, 0, 2136, 120), text = "状态栏")
        val nodes = listOf(
            node(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 536, 854, 2664), scrollable = true),
            searchBox,
            leftWlan,
            leftBt,
            btSwitch,
            pairedHeader,
            topChrome
        )

        val analysis = AgentScreenRegionAnalyzer.analyze(nodes, screenWidth = 2136, screenHeight = 3200)
        assertTrue(analysis.isTwoPane)
        assertEquals(854, AgentScreenRegionAnalyzer.effectiveTwoPaneDividerX(analysis))
        assertEquals(ScreenRegionKind.SIDEBAR, AgentScreenRegionAnalyzer.paneKindForNode(searchBox, analysis))
        assertEquals(ScreenRegionKind.SIDEBAR, AgentScreenRegionAnalyzer.paneKindForNode(leftWlan, analysis))
        assertEquals(ScreenRegionKind.SIDEBAR, AgentScreenRegionAnalyzer.paneKindForNode(leftBt, analysis))
        assertEquals(ScreenRegionKind.MAIN_CONTENT, AgentScreenRegionAnalyzer.paneKindForNode(btSwitch, analysis))
        assertEquals(ScreenRegionKind.MAIN_CONTENT, AgentScreenRegionAnalyzer.paneKindForNode(pairedHeader, analysis))
        assertNull(AgentScreenRegionAnalyzer.paneKindForNode(topChrome, analysis))

        val btSpec = AgentGoalEvidenceVerifier.inferGoalSpec("查看蓝牙开关状态")
        assertNotNull(btSpec)
        val obs = GuiObservationSnapshot(
            sessionKey = "test",
            packageName = "com.android.settings",
            generation = 7L,
            windowId = 3,
            nodes = nodes,
            widthPx = 2136,
            heightPx = 3200
        )
        val evidence = AgentL2GuiExtractors.extractReadOnlyDetailEvidence(obs, btSpec!!, "com.android.settings", 10L)
        assertEquals(1, evidence.size)
        assertEquals("bluetooth.adapter", evidence.single().subject)
        assertEquals("enabled", evidence.single().field)
        assertEquals("true", evidence.single().typedValue)

        // Title-only right pane without any checkable switch must stay empty (no fabricated state).
        val titleOnlyNodes = nodes.map {
            if (it.index == 4) {
                node(4, "android.widget.TextView", A11yRect(906, 246, 1178, 145), text = "蓝牙", resourceId = "miui:id/action_bar_title")
            } else {
                it
            }
        }
        val titleOnlyEvidence = AgentL2GuiExtractors.extractReadOnlyDetailEvidence(
            obs.copy(nodes = titleOnlyNodes),
            btSpec,
            "com.android.settings",
            11L
        )
        assertTrue(titleOnlyEvidence.isEmpty())
    }

    @Test
    fun `dual-pane tablet without RecyclerView containers detects two-pane from disjoint clusters`() {
        val searchBox = node(0, "android.widget.LinearLayout", A11yRect(48, 246, 758, 120), text = "搜索系统设置项")
        val leftWlan = node(1, "android.widget.LinearLayout", A11yRect(30, 620, 794, 130), text = "WLAN", clickable = true)
        val leftBt = node(2, "android.widget.LinearLayout", A11yRect(30, 800, 794, 130), text = "蓝牙", clickable = true)
        val leftDisplay = node(3, "android.widget.LinearLayout", A11yRect(30, 1400, 794, 130), text = "显示与亮度", clickable = true)
        val leftA11y = node(4, "android.widget.LinearLayout", A11yRect(30, 2000, 794, 130), text = "辅助功能", clickable = true)
        val rightLabel = node(5, "android.widget.LinearLayout", A11yRect(906, 500, 1178, 130), text = "通知提醒", clickable = true)
        val rightValue = node(6, "android.widget.TextView", A11yRect(1840, 525, 220, 80), text = "水滴", resourceId = "miui:id/text_right")
        val rightSlider = node(
            7,
            "android.widget.SeekBar",
            A11yRect(906, 720, 1178, 120),
            text = "屏幕亮度",
            rangeMin = 0f,
            rangeMax = 100f,
            rangeCurrent = 0f
        )
        val rightToggle = node(
            8,
            "android.widget.Switch",
            A11yRect(906, 920, 1178, 130),
            text = "自动调整亮度",
            checkable = true,
            checked = false
        )
        val nodes = listOf(searchBox, leftWlan, leftBt, leftDisplay, leftA11y, rightLabel, rightValue, rightSlider, rightToggle)

        val analysis = AgentScreenRegionAnalyzer.analyze(nodes, screenWidth = 2136, screenHeight = 3200)
        assertTrue(analysis.isTwoPane)
        val dividerX = AgentScreenRegionAnalyzer.effectiveTwoPaneDividerX(analysis)
        assertNotNull(dividerX)
        assertTrue("dividerX=$dividerX should sit in (824, 906)", dividerX!! in 825..905)
        assertEquals(ScreenRegionKind.SIDEBAR, AgentScreenRegionAnalyzer.paneKindForNode(searchBox, analysis))
        assertEquals(ScreenRegionKind.SIDEBAR, AgentScreenRegionAnalyzer.paneKindForNode(leftWlan, analysis))
        assertEquals(ScreenRegionKind.MAIN_CONTENT, AgentScreenRegionAnalyzer.paneKindForNode(rightLabel, analysis))
        assertEquals(ScreenRegionKind.MAIN_CONTENT, AgentScreenRegionAnalyzer.paneKindForNode(rightValue, analysis))
        assertEquals(ScreenRegionKind.MAIN_CONTENT, AgentScreenRegionAnalyzer.paneKindForNode(rightSlider, analysis))
        assertEquals(ScreenRegionKind.MAIN_CONTENT, AgentScreenRegionAnalyzer.paneKindForNode(rightToggle, analysis))

        val spec = AgentGoalEvidenceVerifier.inferGoalSpec("检查当前详情设置")
        assertNotNull(spec)
        val obs = GuiObservationSnapshot(
            sessionKey = "test",
            packageName = "com.android.settings",
            generation = 8L,
            windowId = 4,
            nodes = nodes,
            widthPx = 2136,
            heightPx = 3200
        )
        val evidence = AgentL2GuiExtractors.extractReadOnlyDetailEvidence(obs, spec!!, "com.android.settings", 20L)
        assertEquals(1, evidence.size)
        val detail = evidence.single().typedValue
        assertTrue(detail.contains("通知提醒"))
        assertTrue(detail.contains("水滴"))
        assertTrue(detail.contains("[val=0/0..100]"))
        assertTrue(detail.contains("[OFF]"))
        assertFalse(detail.contains("WLAN"))
        assertFalse(detail.contains("搜索系统设置项"))
    }

    @Test
    fun `single-pane portrait phone with full-width label and switch rows stays single-pane`() {
        val withContainerAndRows = buildList {
            add(node(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 220, 1080, 2000), scrollable = true))
            var idx = 1
            for (row in 0 until 6) {
                val y = 300 + row * 220
                add(node(idx++, "android.widget.LinearLayout", A11yRect(0, y, 1080, 160), clickable = true))
                add(node(idx++, "android.widget.TextView", A11yRect(48, y + 40, 280, 80), text = "设置项$row"))
                add(node(idx++, "android.widget.Switch", A11yRect(880, y + 40, 152, 80), checkable = true, checked = row % 2 == 0))
            }
        }
        assertFalse(AgentScreenRegionAnalyzer.analyze(withContainerAndRows, 1080, 2400).isTwoPane)

        val leafOnlyLabelAndSwitch = buildList {
            var idx = 0
            for (row in 0 until 6) {
                val y = 300 + row * 220
                add(node(idx++, "android.widget.TextView", A11yRect(48, y + 40, 280, 80), text = "设置项$row"))
                add(node(idx++, "android.widget.Switch", A11yRect(880, y + 40, 152, 80), checkable = true, checked = row % 2 == 0))
            }
        }
        assertFalse(AgentScreenRegionAnalyzer.analyze(leafOnlyLabelAndSwitch, 1080, 2400).isTwoPane)

        val leafOnlySharedRowParents = buildList {
            var idx = 0
            for (row in 0 until 6) {
                val y = 300 + row * 220
                val rowParent = 100 + row
                add(node(idx++, "android.widget.TextView", A11yRect(48, y + 40, 360, 80), text = "设置项$row", parentIndex = rowParent))
                add(node(idx++, "android.widget.TextView", A11yRect(460, y + 40, 560, 80), text = "当前详情值$row", parentIndex = rowParent))
            }
        }
        assertFalse(AgentScreenRegionAnalyzer.analyze(leafOnlySharedRowParents, 1080, 2400).isTwoPane)
    }

    @Test
    fun `top-of-detail switch above main RecyclerView stays in MAIN_CONTENT`() {
        val btSwitch = node(
            6,
            "android.widget.LinearLayout",
            A11yRect(906, 246, 1178, 145),
            desc = "蓝牙",
            clickable = true,
            checkable = true,
            checked = true
        )
        val nodes = twoPaneBatteryNodes() + btSwitch
        val analysis = AgentScreenRegionAnalyzer.analyze(nodes, screenWidth = 2136, screenHeight = 3200)
        assertTrue(analysis.isTwoPane)
        assertEquals(854, AgentScreenRegionAnalyzer.effectiveTwoPaneDividerX(analysis))
        assertEquals(ScreenRegionKind.MAIN_CONTENT, AgentScreenRegionAnalyzer.paneKindForNode(btSwitch, analysis))
        assertEquals(ScreenRegionKind.SIDEBAR, AgentScreenRegionAnalyzer.paneKindForNode(nodes[3], analysis))
    }

    private fun assertSwipeInsideBounds(plan: ScreenScrollTargetPlan, rect: A11yRect) {
        assertNotNull(plan.swipeStart)
        assertNotNull(plan.swipeEnd)
        assertTrue("start ${plan.swipeStart} outside $rect", rect.contains(plan.swipeStart!!))
        assertTrue("end ${plan.swipeEnd} outside $rect", rect.contains(plan.swipeEnd!!))
    }

    private fun twoPaneBatteryNodes(): List<A11yNode> = listOf(
        node(0, "androidx.recyclerview.widget.RecyclerView", A11yRect(0, 536, 854, 2664), scrollable = true),
        node(1, "androidx.recyclerview.widget.RecyclerView", A11yRect(874, 391, 1242, 2809), scrollable = true),
        node(2, "android.widget.Spinner", A11yRect(1864, 797, 180, 73), scrollable = true),
        node(3, "android.widget.TextView", A11yRect(120, 700, 300, 80), text = "WLAN"),
        node(4, "android.widget.TextView", A11yRect(120, 860, 300, 80), text = "蓝牙"),
        node(5, "android.widget.TextView", A11yRect(920, 1200, 400, 80), text = "MCA", desc = "MCA应用耗电占比为43.66%")
    )

    private fun node(
        index: Int,
        cls: String,
        rect: A11yRect,
        text: String = "",
        desc: String = "",
        scrollable: Boolean = false,
        clickable: Boolean = false,
        checkable: Boolean? = null,
        checked: Boolean = false,
        resourceId: String? = null,
        parentIndex: Int = -1,
        rangeMin: Float? = null,
        rangeMax: Float? = null,
        rangeCurrent: Float? = null
    ) = A11yNode(
        index = index,
        depth = index,
        text = text,
        desc = desc,
        cls = cls,
        rect = rect,
        clickable = clickable,
        input = false,
        checked = checked,
        selected = false,
        scrollable = scrollable,
        password = false,
        redacted = false,
        ref = A11yNodeRef(1L, index),
        resourceId = resourceId,
        parentIndex = parentIndex,
        checkable = checkable,
        rangeMin = rangeMin,
        rangeMax = rangeMax,
        rangeCurrent = rangeCurrent
    )
}
