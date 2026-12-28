package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.a11y.policy.A11yCommand
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yOutcome
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.core.dsh.a11y.policy.A11yRejection
import com.muyuchat.core.dsh.a11y.policy.A11yTapResult
import com.muyuchat.core.dsh.a11y.policy.A11yTreeSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentScreenPortExecutionTest {

    @Test
    fun `tap miss distinguishes Unique, Ambiguous, SensitiveFiltered, and NotFound`() = runBlocking {
        // Unique
        val uniqueEngine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = false, method = "none", error = "miss")) },
            onDump = { snap(listOf(node(0, "搜索联系人", clickable = true), node(1, "设置"))) }
        )
        val uniqueOut = port(uniqueEngine).act(AgentScreenAction.Tap(-1, -1, "搜索"))
        assertTrue(uniqueOut is AgentScreenOutcome.Observed)
        val uniqueText = (uniqueOut as AgentScreenOutcome.Observed).text
        assertTrue(uniqueText.contains("Unique candidate found"))
        assertTrue(uniqueText.contains("nothing was tapped"))
        assertTrue(uniqueText.contains("index=0"))

        // Ambiguous
        val ambEngine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = false, method = "none", error = "miss")) },
            onDump = { snap(listOf(node(0, "发送消息", clickable = true), node(1, "发送邮件", clickable = true))) }
        )
        val ambOut = port(ambEngine).act(AgentScreenAction.Tap(-1, -1, "发送"))
        assertTrue(ambOut is AgentScreenOutcome.Observed)
        val ambText = (ambOut as AgentScreenOutcome.Observed).text
        assertTrue(ambText.contains("ambiguous conflict"))
        assertTrue(ambText.contains("index=0"))
        assertTrue(ambText.contains("index=1"))

        // SensitiveFiltered
        val sensitiveEngine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = false, method = "none", error = "miss")) },
            onDump = { snap(listOf(node(0, "密码输入框", clickable = true, password = true))) }
        )
        val sensitiveOut = port(sensitiveEngine).act(AgentScreenAction.Tap(-1, -1, "密码"))
        assertTrue("Sensitive match must fail honestly", sensitiveOut is AgentScreenOutcome.Failed)
        assertTrue((sensitiveOut as AgentScreenOutcome.Failed).reason.contains("redacted/password"))

        // NotFound
        val missEngine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = false, method = "none", error = "no control")) },
            onDump = { snap(listOf(node(0, "蓝牙", clickable = true))) }
        )
        val missOut = port(missEngine).act(AgentScreenAction.Tap(-1, -1, "相机"))
        assertTrue(missOut is AgentScreenOutcome.Failed)
        assertEquals("no control", (missOut as AgentScreenOutcome.Failed).reason)
    }

    @Test
    fun `guiCandidatesResolver seam is used and still filters password nodes`() = runBlocking {
        var resolverInvoked = false
        val pwNode = node(5, "密码", clickable = true, password = true)
        val engine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = false, method = "none", error = "miss")) },
            onDump = { snap(listOf(pwNode), generation = 7L) }
        )
        val p = AndroidAgentScreenPort(
            engineProvider = { engine },
            snapshotParser = { "screen" },
            encodeImage = { null },
            readScreenshot = { null },
            guiCandidatesResolver = { gen, _, _ ->
                resolverInvoked = (gen == 7L)
                listOf(ScreenCandidate(pwNode, ScreenMatchKind.EXACT, ScreenMatchRoute.TEXT, "密码"))
            }
        )
        val out = p.act(AgentScreenAction.Tap(-1, -1, "密码"))
        assertTrue(resolverInvoked)
        assertTrue(out is AgentScreenOutcome.Failed)
        assertTrue((out as AgentScreenOutcome.Failed).reason.contains("redacted/password"))
    }

    @Test
    fun `no-progress streak escalates SWITCH_STRATEGY after 2 and USER_TAKEOVER after 3`() = runBlocking {
        val pageA = snap(listOf(node(0, "保存", clickable = true)))
        val engine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = true, method = "text", error = null)) },
            onDump = { pageA }
        )
        val p = port(engine)
        val cond = ScreenActionCondition.TextPresent("已保存")

        val step1 = p.actInSession("run-a", AgentScreenAction.Tap(-1, -1, "保存"), cond, false, "")
        assertTrue((step1 as AgentScreenOutcome.Observed).text.contains("directive=CONTINUE"))
        assertTrue(step1.text.contains("noProgress=1"))

        val step2 = p.actInSession("run-a", AgentScreenAction.Tap(-1, -1, "保存"), cond, false, "")
        assertTrue((step2 as AgentScreenOutcome.Observed).text.contains("directive=SWITCH_STRATEGY"))
        assertTrue(step2.text.contains("noProgress=2"))

        val step3 = p.actInSession("run-a", AgentScreenAction.Tap(-1, -1, "保存"), cond, false, "")
        assertTrue((step3 as AgentScreenOutcome.Observed).text.contains("directive=USER_TAKEOVER"))
        assertTrue(step3.text.contains("noProgress=3"))

        // Unrelated session has isolated tracker state.
        val otherRun = p.actInSession("run-b", AgentScreenAction.Tap(-1, -1, "保存"), cond, false, "")
        assertTrue((otherRun as AgentScreenOutcome.Observed).text.contains("noProgress=1"))
        assertTrue(otherRun.text.contains("directive=CONTINUE"))

        // closeSession resets run-a state cleanly.
        p.closeSession("run-a")
        val resetRunA = p.actInSession("run-a", AgentScreenAction.Tap(-1, -1, "保存"), cond, false, "")
        assertTrue((resetRunA as AgentScreenOutcome.Observed).text.contains("noProgress=1"))
    }

    @Test
    fun `ABA cycle detection emits SWITCH_STRATEGY then USER_TAKEOVER`() = runBlocking {
        val pageA = snap(listOf(node(0, "页面A", clickable = true)))
        val pageB = snap(listOf(node(0, "页面B", clickable = true)))
        val sequence = ArrayDeque(listOf(pageA, pageB, pageA, pageB))
        val engine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = true, method = "text", error = null)) },
            onDump = { sequence.removeFirstOrNull() ?: pageB }
        )
        val p = port(engine)
        val cond = ScreenActionCondition.TextPresent("完成")

        val s1 = p.actInSession("run-cyc", AgentScreenAction.Tap(-1, -1, "item1"), cond, false, "")
        assertFalse((s1 as AgentScreenOutcome.Observed).text.contains("cycle=ABA_DETECTED"))

        val s2 = p.actInSession("run-cyc", AgentScreenAction.Tap(-1, -1, "back"), cond, false, "")
        val s2Text = (s2 as AgentScreenOutcome.Observed).text
        assertTrue(s2Text.contains("cycle=ABA_DETECTED"))
        assertTrue(s2Text.contains("directive=SWITCH_STRATEGY"))

        val s3 = p.actInSession("run-cyc", AgentScreenAction.Tap(-1, -1, "item2"), cond, false, "")
        val s3Text = (s3 as AgentScreenOutcome.Observed).text
        assertTrue(s3Text.contains("cycle=ABA_DETECTED"))
        assertTrue(s3Text.contains("directive=USER_TAKEOVER"))
    }

    @Test
    fun `side-effecting action with UNKNOWN post-action snapshot halts immediately`() = runBlocking {
        var dumps = 0
        val before = snap(listOf(node(0, "发送", clickable = true)))
        val engine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = true, method = "text", error = null)) },
            onDump = {
                dumps += 1
                if (dumps == 1) before else A11yOutcome.Rejected(A11yRejection.invalid("dump lost"))
            }
        )
        val out = port(engine).actInSession(
            sessionKey = "run-side",
            action = AgentScreenAction.Tap(-1, -1, "发送"),
            expectedCondition = ScreenActionCondition.TextPresent("已发送"),
            isSideEffecting = true,
            goal = ""
        )
        assertTrue(out is AgentScreenOutcome.Observed)
        val text = (out as AgentScreenOutcome.Observed).text
        assertTrue(text.contains("status=UNKNOWN"))
        assertTrue(text.contains("directive=HALT_VERIFY_SIDE_EFFECT"))
    }

    @Test
    fun `pageDiffVerifier seam overrides default verification`() = runBlocking {
        var verifierCalled = false
        val page = snap(listOf(node(0, "提交", clickable = true)))
        val engine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = true, method = "text", error = null)) },
            onDump = { page }
        )
        val p = AndroidAgentScreenPort(
            engineProvider = { engine },
            snapshotParser = { "screen" },
            encodeImage = { null },
            readScreenshot = { null },
            pageDiffVerifier = { _, _, _, _ ->
                verifierCalled = true
                ActionVerification(
                    status = ActionVerificationStatus.SATISFIED,
                    evidenceIndices = listOf(0),
                    reason = "kernel_verified",
                    pageChanged = true
                )
            }
        )
        val out = p.actInSession(
            "run-kernel",
            AgentScreenAction.Tap(-1, -1, "提交"),
            ScreenActionCondition.PageChanged(),
            false,
            ""
        )
        assertTrue(verifierCalled)
        assertTrue((out as AgentScreenOutcome.Observed).text.contains("reason=kernel_verified"))
        assertTrue(out.text.contains("directive=CONTINUE"))
    }

    @Test
    fun `guiMeta classifies ambiguous unique noProgress loop sideEffect and stale outcomes`() = runBlocking {
        // TARGET_AMBIGUOUS
        val ambEngine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = false, method = "none", error = "miss")) },
            onDump = { snap(listOf(node(0, "Send mail", clickable = true), node(1, "Send chat", clickable = true))) }
        )
        val amb = port(ambEngine).actInSession("run-amb", AgentScreenAction.Tap(-1, -1, "Send"), null, false, "")
        assertEquals(GuiActionOutcome.TARGET_AMBIGUOUS, (amb as AgentScreenOutcome.Observed).guiMeta?.outcome)

        // Unique candidate (observation-only) -> REPLAN_REQUIRED
        val uniqEngine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = false, method = "none", error = "miss")) },
            onDump = { snap(listOf(node(0, "Open Settings", clickable = true))) }
        )
        val uniq = port(uniqEngine).actInSession("run-uniq", AgentScreenAction.Tap(-1, -1, "Settings"), null, false, "")
        assertEquals(GuiActionOutcome.REPLAN_REQUIRED, (uniq as AgentScreenOutcome.Observed).guiMeta?.outcome)

        // NO_PROGRESS (2nd) and TAKEOVER_REQUIRED (3rd)
        val pageA = snap(listOf(node(0, "Save", clickable = true)))
        val stuckEngine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = true, method = "text", error = null)) },
            onDump = { pageA }
        )
        val stuckPort = port(stuckEngine)
        val cond = ScreenActionCondition.TextPresent("Saved")
        val s1 = stuckPort.actInSession("run-np", AgentScreenAction.Tap(-1, -1, "Save"), cond, false, "")
        assertEquals(GuiActionOutcome.UNSATISFIED, (s1 as AgentScreenOutcome.Observed).guiMeta?.outcome)
        val s2 = stuckPort.actInSession("run-np", AgentScreenAction.Tap(-1, -1, "Save"), cond, false, "")
        assertEquals(GuiActionOutcome.NO_PROGRESS, (s2 as AgentScreenOutcome.Observed).guiMeta?.outcome)
        val s3 = stuckPort.actInSession("run-np", AgentScreenAction.Tap(-1, -1, "Save"), cond, false, "")
        assertEquals(GuiActionOutcome.TAKEOVER_REQUIRED, (s3 as AgentScreenOutcome.Observed).guiMeta?.outcome)

        // LOOP_DETECTED
        val pageB = snap(listOf(node(0, "Page B", clickable = true)))
        val seq = ArrayDeque(listOf(pageA, pageB, pageA))
        val loopEngine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = true, method = "text", error = null)) },
            onDump = { seq.removeFirstOrNull() ?: pageA }
        )
        val loopPort = port(loopEngine)
        loopPort.actInSession("run-loop", AgentScreenAction.Tap(-1, -1, "next"), ScreenActionCondition.TextPresent("Done"), false, "")
        val loop2 = loopPort.actInSession("run-loop", AgentScreenAction.Tap(-1, -1, "back"), ScreenActionCondition.TextPresent("Done"), false, "")
        assertEquals(GuiActionOutcome.LOOP_DETECTED, (loop2 as AgentScreenOutcome.Observed).guiMeta?.outcome)

        // UNKNOWN_SIDE_EFFECT vs STALE_SCREEN when post-action dump fails
        var sideDumps = 0
        val sideLostEngine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = true, method = "text", error = null)) },
            onDump = {
                sideDumps += 1
                if (sideDumps == 1) pageA else A11yOutcome.Rejected(A11yRejection.invalid("lost"))
            }
        )
        val sideOut = port(sideLostEngine).actInSession(
            "run-se", AgentScreenAction.Tap(-1, -1, "Send"), ScreenActionCondition.TextPresent("Sent"), true, ""
        )
        assertEquals(GuiActionOutcome.UNKNOWN_SIDE_EFFECT, (sideOut as AgentScreenOutcome.Observed).guiMeta?.outcome)

        var staleDumps = 0
        val staleLostEngine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = true, method = "text", error = null)) },
            onDump = {
                staleDumps += 1
                if (staleDumps == 1) pageA else A11yOutcome.Rejected(A11yRejection.invalid("lost"))
            }
        )
        val staleOut = port(staleLostEngine).actInSession(
            "run-stale", AgentScreenAction.Tap(-1, -1, "Open"), ScreenActionCondition.PageChanged(), false, ""
        )
        assertEquals(GuiActionOutcome.STALE_SCREEN, (staleOut as AgentScreenOutcome.Observed).guiMeta?.outcome)
    }

    @Test
    fun `pageDiffer seam compresses duplicate reads and caps snapshot history at 8`() = runBlocking {
        var differCalls = 0
        val page = snap(listOf(node(0, "Home", clickable = true)))
        val engine = ScriptEngine(
            onTap = { A11yOutcome.Tap(A11yTapResult(found = true, method = "text", error = null)) },
            onDump = { page }
        )
        val p = AndroidAgentScreenPort(
            engineProvider = { engine },
            snapshotParser = { "Home ".repeat(100) },
            encodeImage = { null },
            readScreenshot = { null },
            pageDiffer = { _, _, _ ->
                differCalls += 1
                ScreenPageDiffResult.Diff(
                    pageChanged = false,
                    packageChanged = false,
                    layoutChanged = false,
                    beforeSignature = "same1234",
                    afterSignature = "same1234",
                    addedIndices = emptyList(),
                    removedIndices = emptyList(),
                    changedIndices = emptyList(),
                    summary = "no_meaningful_change"
                )
            }
        )
        val firstRead = p.actInSession("run-dup", AgentScreenAction.ReadScreen, null, false, "") as AgentScreenOutcome.Observed
        val secondRead = p.actInSession("run-dup", AgentScreenAction.ReadScreen, null, false, "") as AgentScreenOutcome.Observed
        assertTrue(differCalls >= 1)
        assertEquals(false, secondRead.guiMeta?.pageChanged)
        assertTrue(secondRead.text.contains("page_unchanged"))
        assertTrue(secondRead.text.length <= firstRead.text.length)

        repeat(12) {
            p.actInSession("run-dup", AgentScreenAction.ReadScreen, null, false, "")
        }
        assertEquals(MAX_SESSION_SNAPSHOT_HISTORY, p.snapshotHistorySize("run-dup"))
        assertEquals("same1234", p.lastGuiResult("run-dup")?.pageSignature)
    }

    @Test
    fun `launch by display name fails verification when foreground package stays unchanged`() = runBlocking {
        val launcherBefore = A11yOutcome.Dump(
            A11yTreeSnapshot(
                generation = 1L,
                packageName = "com.android.launcher",
                windowId = 1,
                nodes = listOf(node(0, "12:00", clickable = false)),
                truncated = false,
                textTruncated = false,
                redactedCount = 0
            )
        )
        val launcherAfter = A11yOutcome.Dump(
            A11yTreeSnapshot(
                generation = 2L,
                packageName = "com.android.launcher",
                windowId = 1,
                nodes = listOf(node(0, "Animation", clickable = false)),
                truncated = false,
                textTruncated = false,
                redactedCount = 0
            )
        )
        var dumps = 0
        val engine = ScriptEngine(
            onTap = { A11yOutcome.Rejected(A11yRejection.invalid("unused")) },
            onDump = {
                dumps += 1
                if (dumps == 1) launcherBefore else launcherAfter
            }
        )
        val p = AndroidAgentScreenPort(
            engineProvider = { engine },
            snapshotParser = { "launcher" },
            encodeImage = { null },
            readScreenshot = { null },
            launchApp = { AgentScreenOutcome.Observed("launched Settings") }
        )
        val out = p.actInSession(
            sessionKey = "run-launch",
            action = AgentScreenAction.LaunchApp("Settings"),
            expectedCondition = ScreenActionCondition.PageChanged(),
            isSideEffecting = false,
            goal = "launch app Settings"
        ) as AgentScreenOutcome.Observed
        assertEquals(GuiActionOutcome.UNSATISFIED, out.guiMeta?.outcome)
        assertEquals("launch_did_not_change_foreground", out.guiMeta?.reason)
    }

    private fun port(engine: AgentScreenEngine) = AndroidAgentScreenPort(
        engineProvider = { engine },
        snapshotParser = { "screen" },
        encodeImage = { null },
        readScreenshot = { null }
    )

    private fun snap(nodes: List<A11yNode>, generation: Long = 1L) = A11yOutcome.Dump(
        A11yTreeSnapshot(
            generation = generation,
            packageName = "com.example",
            windowId = 1,
            nodes = nodes,
            truncated = false,
            textTruncated = false,
            redactedCount = 0
        )
    )

    private fun node(
        index: Int,
        text: String,
        clickable: Boolean = false,
        password: Boolean = false
    ) = A11yNode(
        index = index,
        depth = 0,
        text = text,
        desc = "",
        cls = "android.widget.TextView",
        rect = A11yRect(0, index * 80, 200, 60),
        clickable = clickable,
        input = false,
        checked = false,
        selected = false,
        scrollable = false,
        password = password,
        redacted = false,
        ref = A11yNodeRef(1L, index)
    )

    private class ScriptEngine(
        private val onTap: (A11yCommand.Tap) -> A11yOutcome,
        private val onDump: () -> A11yOutcome
    ) : AgentScreenEngine {
        override suspend fun execute(command: A11yCommand): A11yOutcome = when (command) {
            is A11yCommand.Tap -> onTap(command)
            A11yCommand.Dump -> onDump()
            else -> A11yOutcome.Rejected(A11yRejection.invalid("unexpected"))
        }
    }
}
