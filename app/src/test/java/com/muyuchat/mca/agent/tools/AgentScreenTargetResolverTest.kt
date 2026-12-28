package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract for the screen tool's "I could not find that control" self-rescue.
 *
 * The exact-match reader stays authoritative; this only has to answer the question a failed tap
 * leaves open — *what did the model probably mean?* — with a short, ranked, bounded list. The cases
 * therefore pin ranking (exact beats contains beats fuzzy), the negative path (no candidates beats a
 * wrong candidate), and that a candidate line is actionable (it carries the bounds a coordinate tap
 * needs).
 */
class AgentScreenTargetResolverTest {

    @Test
    fun `an exact match outranks a containment match`() {
        val nodes = listOf(
            node(0, "搜索联系人"),          // contains "搜索"
            node(1, "搜索"),                // exact
            node(2, "搜索好友")             // contains, deeper capture order
        )

        val resolved = AgentScreenTargetResolver.resolve("搜索", nodes)

        assertEquals(3, resolved.size)
        assertEquals("exact first", "搜索", resolved[0].text)
        assertEquals("containment second", "搜索联系人", resolved[1].text)
        assertEquals("containment keeps capture order", "搜索好友", resolved[2].text)
    }

    @Test
    fun `a lookalike that merely resembles the needle is not offered`() {
        val nodes = listOf(
            node(0, "搜索联系人"),
            // Shares the character "搜" with the needle but is a different control; a fuzzy grade
            // cannot separate it from a genuine near-miss, so it must not become a candidate.
            node(1, "搜图"),
            node(2, "联系人")
        )

        val resolved = AgentScreenTargetResolver.resolve("搜索", nodes)

        assertEquals(listOf("搜索联系人"), resolved.map { it.text })
    }

    @Test
    fun `matching ignores case and surrounding or inner whitespace`() {
        val nodes = listOf(
            node(0, "  Search   Contacts "),
            node(1, "Log In")
        )

        assertTrue(
            "case and whitespace must not matter",
            AgentScreenTargetResolver.resolve("search contacts", nodes).single().text == "  Search   Contacts "
        )
        assertTrue(AgentScreenTargetResolver.resolve("  LOG   IN  ", nodes).single().text == "Log In")
    }

    @Test
    fun `no resemblance returns no candidates instead of the closest guess`() {
        val nodes = listOf(
            node(0, "WLAN"),
            node(1, "蓝牙"),
            node(2, "电池")
        )

        assertTrue(AgentScreenTargetResolver.resolve("微信", nodes).isEmpty())
        assertTrue(AgentScreenTargetResolver.resolve("", nodes).isEmpty())
        assertTrue(AgentScreenTargetResolver.resolve("搜索", emptyList()).isEmpty())
    }

    @Test
    fun `at most five candidates are returned`() {
        val nodes = (0 until 40).map { index -> node(index, "搜索项 $index") }

        val resolved = AgentScreenTargetResolver.resolve("搜索", nodes)

        assertEquals(AgentScreenTargetResolver.MAX_CANDIDATES, resolved.size)
        assertEquals(5, resolved.size)
        // Deterministic: the same tree must always yield the same list.
        assertEquals(
            resolved.map { it.index },
            AgentScreenTargetResolver.resolve("搜索", nodes).map { it.index }
        )
    }

    @Test
    fun `a candidate line carries bounds so a coordinate tap is possible`() {
        val nodes = listOf(
            node(3, "设置", x = 40, y = 120, w = 300, h = 88, clickable = true)
        )

        val text = AgentScreenTargetResolver.describeCandidatesOf("设置", nodes)

        assertFalse(text.isEmpty())
        assertTrue("index must be addressable", text.contains("index=3"))
        assertTrue("pixel bounds must be present", text.contains("bounds=40,120 300x88"))
        assertTrue(text.contains("text=\"设置\""))
        assertTrue("actionability must be visible", text.contains("(tap)"))
        assertTrue(text.contains("match=exact/text"))
    }

    @Test
    fun `an empty candidate list describes as an empty string`() {
        assertEquals("", AgentScreenTargetResolver.describeCandidates(emptyList()))
        assertEquals("", AgentScreenTargetResolver.describeCandidatesOf("微信", listOf(node(0, "WLAN"))))
    }

    @Test
    fun `a sentence-shaped goal finds the control it names`() {
        val nodes = listOf(
            node(0, "首页"),
            node(1, "搜索", clickable = true),
            node(2, "我的")
        )

        // The model's original goal, not a label: the resolver must still reach the button.
        val resolved = AgentScreenTargetResolver.resolve("帮我点开「搜索」按钮", nodes)

        assertEquals("搜索", resolved.first().text)
    }

    @Test
    fun `description route resolves icon-only rows whose text is empty`() {
        val nodes = listOf(
            node(0, "", desc = "返回上一页", clickable = true),
            node(1, "", desc = "更多选项", clickable = true)
        )

        val resolved = AgentScreenTargetResolver.resolve("返回上一页", nodes)

        assertEquals(1, resolved.size)
        assertEquals("返回上一页", resolved.single().desc)
    }

    @Test
    fun `a password field is never offered as a candidate`() {
        val nodes = listOf(
            node(0, "输入密码", password = true),
            node(1, "输入邮箱")
        )

        val resolved = AgentScreenTargetResolver.resolve("输入", nodes)

        assertEquals(1, resolved.size)
        assertFalse("redacted credentials must not be tappable candidates", resolved.single().password)
    }

    @Test
    fun `actionable nodes win a tie inside the same match kind`() {
        val nodes = listOf(
            node(0, "搜索", clickable = false),
            node(1, "搜索", clickable = true)
        )

        val resolved = AgentScreenTargetResolver.resolve("搜索", nodes)

        assertEquals("the clickable twin must come first", 1, resolved.first().index)
    }

    @Test
    fun `explicit text id and description targets all match`() {
        val nodes = listOf(
            node(0, "确定", cls = "android.widget.Button"),
            node(1, "", desc = "确定按钮", cls = "android.widget.ImageButton")
        )

        val byText = AgentScreenTargetResolver.resolve(ScreenTarget(byText = listOf("确定")), nodes)
        // Only node 0 has text; node 1 is reached through its description, which is exactly why
        // resolve(goal) sends its needles down both routes.
        assertEquals(listOf(0), byText.map { it.index })

        // Real resourceId never falls back to cls; legacy class selectors are explicit.
        val idMissOnNullResId = AgentScreenTargetResolver.resolve(
            ScreenTarget(byId = listOf("android.widget.button")), nodes
        )
        assertTrue(idMissOnNullResId.isEmpty())

        val byLegacyClass = AgentScreenTargetResolver.resolve(
            ScreenTarget(byLegacyClass = listOf("android.widget.button")), nodes
        )
        assertEquals(listOf(0), byLegacyClass.map { it.index })

        val withResId = listOf(
            node(0, "确定", cls = "android.widget.Button").copy(resourceId = "com.example:id/confirm_btn"),
            node(1, "取消", cls = "android.widget.Button").copy(resourceId = "com.example:id/cancel_btn")
        )
        val byRealId = AgentScreenTargetResolver.resolve(
            ScreenTarget(byId = listOf("com.example:id/confirm_btn")), withResId
        )
        assertEquals(listOf(0), byRealId.map { it.index })

        val byDesc = AgentScreenTargetResolver.resolve(
            ScreenTarget(byDescription = listOf("确定按钮")), nodes
        )
        assertEquals(listOf(1), byDesc.map { it.index })
    }

    @Test
    fun `a near-miss word returns nothing rather than the wrong control`() {
        // "登陆" vs "登录": one character differs with no containment either way. The resolver
        // deliberately does not guess here — a wrong control is worse than no candidate — so the
        // model is told to retry with a different word instead of tapping blindly.
        val nodes = listOf(
            node(0, "登录", clickable = true),
            node(1, "注册", clickable = true)
        )

        assertTrue(AgentScreenTargetResolver.resolve("登陆", nodes).isEmpty())
        // The same graph still resolves when the model uses the visible label.
        assertEquals(listOf("登录"), AgentScreenTargetResolver.resolve("登录", nodes).map { it.text })
    }

    @Test
    fun `sibling identifiers never match each other`() {
        // Real resourceId never matches cls, and explicit legacy class matches only the exact class.
        val nodes = listOf(
            node(0, "确定", cls = "android.widget.Button"),
            node(1, "图片", cls = "android.widget.ImageButton")
        )

        assertTrue(
            AgentScreenTargetResolver.resolve(
                ScreenTarget(byId = listOf("android.widget.Button")), nodes
            ).isEmpty()
        )
        val resolved = AgentScreenTargetResolver.resolve(
            ScreenTarget(byLegacyClass = listOf("android.widget.Button")), nodes
        )

        assertEquals("只有真正的 legacy class 命中才算候选", listOf(0), resolved.map { it.index })
    }

    @Test
    fun `weighted scorer requires threshold margin two evidences and real row binding`() {
        val nodes = listOf(
            node(0, "蓝牙", cls = "android.widget.TextView", x = 40, y = 200, w = 200, h = 60)
                .copy(parentIndex = 10, visible = true, enabled = true, role = "text"),
            node(1, "蓝牙", cls = "android.widget.Switch", x = 800, y = 200, w = 120, h = 60, clickable = true)
                .copy(
                    parentIndex = 10,
                    visible = true,
                    enabled = true,
                    checkable = true,
                    checked = false,
                    role = "switch",
                    resourceId = "com.android.settings:id/switch_widget",
                    actions = listOf("click")
                ),
            node(2, "蓝牙", cls = "android.widget.Switch", x = 800, y = 500, w = 120, h = 60, clickable = false)
                .copy(parentIndex = 11, visible = false, enabled = false, checkable = true, role = "switch")
        )
        val weighted = AgentScreenTargetResolver.disambiguateWeighted(
            ScreenTarget(
                byText = listOf("蓝牙"),
                byId = listOf("com.android.settings:id/switch_widget"),
                targetRole = "switch",
                preferredRowLabel = "蓝牙"
            ),
            nodes
        )
        assertTrue("Expected Confident weighted hit, got $weighted", weighted is WeightedTargetResolution.Confident)
        assertEquals(1, (weighted as WeightedTargetResolution.Confident).winner.candidate.node.index)
        assertTrue(weighted.winner.score >= AgentScreenTargetResolver.WEIGHTED_CONFIDENT_THRESHOLD)
        assertTrue(weighted.winner.evidenceCount >= 2)

        val sibling = AgentScreenTargetResolver.findUniqueRowSiblingControl(
            rowLabel = "蓝牙",
            nodes = nodes,
            requireCheckable = true,
            requiredRole = "switch"
        )
        assertEquals(1, sibling?.index)
    }

    @Test
    fun `needles drop one-character noise and spaces`() {
        val needles = AgentScreenTargetResolver.needlesOf("打开 微信")

        assertTrue(needles.contains("微信"))
        assertTrue("single characters are too broad", needles.none { it.length < 2 })
    }

    @Test
    fun `disambiguate distinguishes unique ambiguous not found and sensitive filtered`() {
        val uniqueNodes = listOf(
            node(0, "搜索联系人", clickable = true),
            node(1, "搜索", clickable = true)
        )
        val uniqueRes = AgentScreenTargetResolver.disambiguate("搜索", uniqueNodes)
        assertTrue(uniqueRes is TargetResolutionResult.Unique)
        assertEquals(1, (uniqueRes as TargetResolutionResult.Unique).candidate.node.index)

        val actionableWins = listOf(
            node(0, "设置", clickable = false),
            node(1, "设置", clickable = true)
        )
        val winRes = AgentScreenTargetResolver.disambiguate("设置", actionableWins)
        assertTrue(winRes is TargetResolutionResult.Unique)
        assertEquals(1, (winRes as TargetResolutionResult.Unique).candidate.node.index)

        val duplicateNodes = listOf(
            node(2, "确定", clickable = true),
            node(5, "确定", clickable = true)
        )
        val ambRes = AgentScreenTargetResolver.disambiguate("确定", duplicateNodes)
        assertTrue(ambRes is TargetResolutionResult.Ambiguous)
        assertEquals(listOf(2, 5), (ambRes as TargetResolutionResult.Ambiguous).candidates.map { it.node.index })

        val missing = AgentScreenTargetResolver.disambiguate("蓝牙", duplicateNodes)
        assertEquals(TargetResolutionResult.NotFound, missing)

        val passwordOnly = listOf(
            node(0, "输入密码", password = true, clickable = true),
            node(1, "取消", clickable = true)
        )
        val sensitive = AgentScreenTargetResolver.disambiguate("输入密码", passwordOnly)
        assertEquals(TargetResolutionResult.SensitiveFiltered(1), sensitive)

        // Unrelated miss on a screen that merely contains a redacted password row stays NotFound.
        val unrelatedMiss = AgentScreenTargetResolver.disambiguate("蓝牙", passwordOnly)
        assertEquals(TargetResolutionResult.NotFound, unrelatedMiss)
    }

    @Test
    fun `disambiguate collapses strictly nested parent child duplicates with identical label`() {
        val nodes = listOf(
            node(0, "", desc = "显示与亮度", cls = "android.view.ViewGroup", x = 854, y = 90, w = 1282, h = 145),
            node(1, "显示与亮度", cls = "android.widget.TextView", x = 1380, y = 131, w = 230, h = 62),
            node(2, "亮度", cls = "android.widget.TextView", x = 947, y = 1464, w = 1096, h = 88),
            node(3, "显示", cls = "android.widget.TextView", x = 947, y = 1984, w = 1096, h = 88)
        )
        val res = AgentScreenTargetResolver.disambiguate("显示与亮度", nodes)
        assertTrue("expected Unique after collapsing nested header duplicate, got $res", res is TargetResolutionResult.Unique)
        assertEquals(1, (res as TargetResolutionResult.Unique).candidate.node.index)

        // Separate non-overlapping rows with the same label MUST remain Ambiguous.
        val separateRows = listOf(
            node(10, "确定", x = 100, y = 200, w = 200, h = 80, clickable = true),
            node(11, "确定", x = 100, y = 600, w = 200, h = 80, clickable = true)
        )
        assertTrue(AgentScreenTargetResolver.disambiguate("确定", separateRows) is TargetResolutionResult.Ambiguous)

        // Distinct sibling labels overlapping a container remain Ambiguous.
        val distinctLabels = listOf(
            node(20, "电池健康", x = 100, y = 200, w = 240, h = 80, clickable = true),
            node(21, "电池优化", x = 100, y = 320, w = 240, h = 80, clickable = true)
        )
        assertTrue(
            AgentScreenTargetResolver.disambiguate(
                ScreenTarget(byText = listOf("电池"), byDescription = listOf("电池")),
                distinctLabels
            ) is TargetResolutionResult.Ambiguous
        )
    }

    @Test
    fun `dual-pane header title plus clickable sidebar row resolves uniquely to sidebar row`() {
        val nodes = listOf(
            // Left navigation sidebar row (clickable LinearLayout wrapping non-clickable TextView)
            node(0, "", cls = "android.widget.LinearLayout", x = 30, y = 29, w = 794, h = 145, clickable = true)
                .copy(displayId = 0),
            node(1, "WLAN", cls = "android.widget.TextView", x = 184, y = 72, w = 132, h = 59, clickable = false)
                .copy(parentIndex = 0, displayId = 0, resourceId = "android:id/title"),
            // Right pane action bar (action_bar_container is clickable=true on HyperOS!)
            node(2, "", cls = "android.widget.FrameLayout", x = 854, y = 0, w = 1282, h = 235, clickable = true)
                .copy(displayId = 0, resourceId = "com.android.settings:id/action_bar_container"),
            node(3, "", desc = "WLAN", cls = "android.view.ViewGroup", x = 854, y = 90, w = 1282, h = 145, clickable = false)
                .copy(parentIndex = 2, displayId = 0, resourceId = "com.android.settings:id/action_bar"),
            node(4, "WLAN", cls = "android.widget.TextView", x = 1426, y = 131, w = 137, h = 62, clickable = false)
                .copy(parentIndex = 3, displayId = 0, resourceId = "com.android.settings:id/action_bar_title")
        )

        val res = AgentScreenTargetResolver.disambiguate("WLAN", nodes)
        assertTrue("Expected Unique(sidebar row 1), got $res", res is TargetResolutionResult.Unique)
        assertEquals(1, (res as TargetResolutionResult.Unique).candidate.node.index)
    }

    @Test
    fun `header text without clickable ancestor loses to sidebar text inside clickable LinearLayout`() {
        val nodes = listOf(
            node(10, "", cls = "android.widget.LinearLayout", x = 30, y = 180, w = 794, h = 145, clickable = true)
                .copy(displayId = 0),
            node(11, "我的设备", cls = "android.widget.TextView", x = 184, y = 220, w = 176, h = 60, clickable = false)
                .copy(parentIndex = 10, displayId = 0, resourceId = "android:id/title"),
            node(12, "我的设备", cls = "android.widget.TextView", x = 1403, y = 131, w = 184, h = 62, clickable = false)
                .copy(parentIndex = -1, displayId = 0, role = "heading", resourceId = "com.android.settings:id/action_bar_title")
        )

        val res = AgentScreenTargetResolver.disambiguate("我的设备", nodes)
        assertTrue("Expected Unique(sidebar row 11), got $res", res is TargetResolutionResult.Unique)
        assertEquals(11, (res as TargetResolutionResult.Unique).candidate.node.index)
    }

    @Test
    fun `distinct clickable rows or sidebar row plus detail switch with identical text stay ambiguous`() {
        // Two distinct clickable LinearLayout rows wrapping identically labelled TextViews.
        val twoRows = listOf(
            node(0, "", cls = "android.widget.LinearLayout", x = 30, y = 100, w = 700, h = 120, clickable = true),
            node(1, "WLAN", x = 120, y = 130, w = 150, h = 60, clickable = false).copy(parentIndex = 0),
            node(2, "", cls = "android.widget.LinearLayout", x = 30, y = 300, w = 700, h = 120, clickable = true),
            node(3, "WLAN", x = 120, y = 330, w = 150, h = 60, clickable = false).copy(parentIndex = 2)
        )
        assertTrue(AgentScreenTargetResolver.disambiguate("WLAN", twoRows) is TargetResolutionResult.Ambiguous)

        // Left sidebar navigation row + right detail pane Switch: MUST stay ambiguous so we never toggle Wi-Fi.
        val navAndSwitch = listOf(
            node(0, "", cls = "android.widget.LinearLayout", x = 30, y = 29, w = 794, h = 145, clickable = true),
            node(1, "WLAN", x = 184, y = 72, w = 132, h = 59, clickable = false).copy(parentIndex = 0),
            node(2, "", desc = "WLAN", cls = "android.widget.Switch", x = 906, y = 247, w = 1178, h = 145, clickable = true)
                .copy(checkable = true, checked = true)
        )
        assertTrue(AgentScreenTargetResolver.disambiguate("WLAN", navAndSwitch) is TargetResolutionResult.Ambiguous)
    }

    @Test
    fun `same parentIndex collapses duplicates only on the same displayId`() {
        val sameDisplay = listOf(
            node(0, "", cls = "android.widget.LinearLayout", x = 0, y = 100, w = 800, h = 140, clickable = true).copy(displayId = 0),
            node(1, "蓝牙", x = 40, y = 130, w = 100, h = 40, clickable = false).copy(parentIndex = 0, displayId = 0),
            node(2, "", desc = "蓝牙", x = 500, y = 130, w = 100, h = 40, clickable = false).copy(parentIndex = 0, displayId = 0)
        )
        assertTrue(AgentScreenTargetResolver.disambiguate("蓝牙", sameDisplay) is TargetResolutionResult.Unique)

        val diffDisplay = listOf(
            node(0, "", cls = "android.widget.LinearLayout", x = 0, y = 100, w = 800, h = 140, clickable = true).copy(displayId = 0),
            node(1, "蓝牙", x = 40, y = 130, w = 100, h = 40, clickable = false).copy(parentIndex = 0, displayId = 0),
            node(2, "蓝牙", x = 40, y = 130, w = 100, h = 40, clickable = true).copy(parentIndex = 0, displayId = 1)
        )
        assertTrue(AgentScreenTargetResolver.disambiguate("蓝牙", diffDisplay) is TargetResolutionResult.Ambiguous)
    }

    @Test
    fun `t10 display header including clickable action_bar resolves uniquely to sidebar row`() {
        val nodes = listOf(
            // Left navigation sidebar clickable row wrapping non-clickable TextView
            node(0, "", cls = "android.widget.LinearLayout", x = 30, y = 460, w = 794, h = 145, clickable = true)
                .copy(displayId = 0),
            node(1, "显示与亮度", cls = "android.widget.TextView", x = 184, y = 502, w = 230, h = 60, clickable = false)
                .copy(parentIndex = 0, displayId = 0, resourceId = "android:id/title"),
            // Right pane header (action_bar with content-desc marked clickable on some OEM ROMs + expandable title)
            node(2, "", desc = "显示与亮度", cls = "android.view.ViewGroup", x = 854, y = 90, w = 1282, h = 145, clickable = true)
                .copy(displayId = 0, resourceId = "com.android.settings:id/action_bar"),
            node(3, "显示与亮度", cls = "android.widget.TextView", x = 1380, y = 131, w = 230, h = 62, clickable = false)
                .copy(parentIndex = 2, displayId = 0, resourceId = "com.android.settings:id/action_bar_title_expand"),
            // Right pane section title and secondary row for dark mode
            node(4, "深色模式", cls = "android.widget.TextView", x = 947, y = 420, w = 200, h = 60, clickable = false)
                .copy(displayId = 0),
            node(5, "深色模式设置", cls = "android.widget.TextView", x = 947, y = 520, w = 320, h = 80, clickable = true)
                .copy(displayId = 0)
        )

        val single = AgentScreenTargetResolver.disambiguate("显示与亮度", nodes)
        assertTrue("Expected Unique(sidebar row 1), got $single", single is TargetResolutionResult.Unique)
        assertEquals(1, (single as TargetResolutionResult.Unique).candidate.node.index)

        // Multi-needle target: exact actionable sidebar row wins over non-actionable section title
        // and containment row; result stays deterministic.
        val multi = AgentScreenTargetResolver.disambiguate(
            ScreenTarget(byText = listOf("显示与亮度", "深色模式")),
            nodes
        )
        assertTrue("Expected Unique(sidebar row 1), got $multi", multi is TargetResolutionResult.Unique)
        assertEquals(1, (multi as TargetResolutionResult.Unique).candidate.node.index)
    }

    @Test
    fun `t04 wlan header plus sidebar row plus switch stays ambiguous`() {
        val nodes = listOf(
            node(0, "", cls = "android.widget.LinearLayout", x = 30, y = 29, w = 794, h = 145, clickable = true)
                .copy(displayId = 0),
            node(1, "WLAN", cls = "android.widget.TextView", x = 184, y = 72, w = 132, h = 59, clickable = false)
                .copy(parentIndex = 0, displayId = 0, resourceId = "android:id/title"),
            node(2, "", desc = "WLAN", cls = "android.view.ViewGroup", x = 854, y = 90, w = 1282, h = 145, clickable = false)
                .copy(displayId = 0, resourceId = "com.android.settings:id/action_bar"),
            node(3, "WLAN", cls = "android.widget.TextView", x = 1426, y = 131, w = 137, h = 62, clickable = false)
                .copy(parentIndex = 2, displayId = 0, resourceId = "com.android.settings:id/action_bar_title"),
            node(4, "", desc = "WLAN", cls = "android.widget.Switch", x = 906, y = 247, w = 1178, h = 145, clickable = true)
                .copy(displayId = 0, checkable = true, checked = true),
            node(5, "选取附近的WLAN", cls = "android.widget.TextView", x = 947, y = 420, w = 400, h = 60, clickable = false)
                .copy(displayId = 0)
        )

        val res = AgentScreenTargetResolver.disambiguate("WLAN", nodes)
        assertTrue("Expected Ambiguous when sidebar row and Switch both match, got $res", res is TargetResolutionResult.Ambiguous)
    }

    @Test
    fun `multi-needle target with non-actionable section title before actionable row stays deterministic and safe`() {
        val safeNodes = listOf(
            // Non-actionable section title appears at an earlier capture index than the sidebar row.
            node(0, "深色模式", cls = "android.widget.TextView", x = 947, y = 420, w = 200, h = 60, clickable = false)
                .copy(displayId = 0),
            node(1, "深色模式设置", cls = "android.widget.TextView", x = 947, y = 520, w = 320, h = 80, clickable = true)
                .copy(displayId = 0),
            node(2, "", cls = "android.widget.LinearLayout", x = 30, y = 460, w = 794, h = 145, clickable = true)
                .copy(displayId = 0),
            node(3, "显示与亮度", cls = "android.widget.TextView", x = 184, y = 502, w = 230, h = 60, clickable = false)
                .copy(parentIndex = 2, displayId = 0, resourceId = "android:id/title")
        )
        val multiTarget = ScreenTarget(byText = listOf("显示与亮度", "深色模式"))
        val res = AgentScreenTargetResolver.disambiguate(multiTarget, safeNodes)
        assertTrue("Expected Unique(sidebar row 3), got $res", res is TargetResolutionResult.Unique)
        assertEquals(3, (res as TargetResolutionResult.Unique).candidate.node.index)
        assertEquals(res, AgentScreenTargetResolver.disambiguate(multiTarget, safeNodes))

        // If both needles match distinct actionable controls, resolution must stay Ambiguous.
        val bothActionable = safeNodes.map {
            if (it.index == 0) it.copy(clickable = true) else it
        }
        assertTrue(AgentScreenTargetResolver.disambiguate(multiTarget, bothActionable) is TargetResolutionResult.Ambiguous)
    }

    // ---------------------------------------------------------------- fixtures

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
    ): A11yNode = A11yNode(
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
}
