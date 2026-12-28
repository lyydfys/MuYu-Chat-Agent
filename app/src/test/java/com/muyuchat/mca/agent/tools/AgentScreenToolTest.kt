package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.core.dsh.a11y.policy.A11yTreePolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the `device.screen` tool against a fake port.
 *
 * The port is where the real accessibility engine would be, so these tests describe the tool's
 * contract only: every action reaches the port as the right typed request, the reported outcome has
 * the right shape, and — the case that must never regress — a disabled service is reported as
 * `SCREEN_SERVICE_DISABLED` rather than a fabricated success.
 */
class AgentScreenToolTest {

    private val descriptor = AgentScreenTool.DESCRIPTOR

    private class RecordingPort(
        private val outcome: AgentScreenOutcome = AgentScreenOutcome.Observed("ok")
    ) : AgentScreenPort {
        val actions = mutableListOf<AgentScreenAction>()

        override suspend fun act(action: AgentScreenAction): AgentScreenOutcome {
            actions += action
            return outcome
        }
    }

    private fun command(json: String) = toolCommand(descriptor, json)

    private fun execute(port: AgentScreenPort, json: String) = runBlocking {
        AgentScreenTool(port).execute(command(json), toolContext())
    }

    @Test
    fun executionScreenIsCheckedForEveryCall() = runBlocking {
        val port = RecordingPort()
        var background = true
        val tool = AgentScreenTool(port, preferVirtual = { background })
        val cmd = command("""{"action":"read"}""")
        assertEquals("EXECUTION_SURFACE_MISMATCH", tool.execute(cmd, toolContext()).errorCode)
        assertTrue(port.actions.isEmpty())
        background = false
        tool.execute(cmd, toolContext())
        assertEquals(1, port.actions.size)
    }

    @Test
    fun `read returns the screen text the port observed`() {
        val port = RecordingPort(AgentScreenOutcome.Observed("设置\n[0,0 1080x2400] WLAN (tap)"))
        val result = execute(port, """{"action":"read"}""")

        assertEquals(AgentToolResultStatus.SUCCEEDED, result.status)
        assertEquals(listOf<AgentScreenAction>(AgentScreenAction.ReadScreen), port.actions)
        assertEquals(
            "设置\n[0,0 1080x2400] WLAN (tap)",
            resultData(result).getString("text")
        )
    }

    @Test
    fun `tap by coordinates keeps both axes`() {
        val port = RecordingPort()
        execute(port, """{"action":"tap","x":320,"y":640}""")

        assertEquals(listOf(AgentScreenAction.Tap(x = 320, y = 640, text = "")), port.actions)
    }

    @Test
    fun `tap by text carries the control label and no coordinates`() {
        val port = RecordingPort()
        execute(port, """{"action":"tap","text":"确定"}""")

        assertEquals(listOf(AgentScreenAction.Tap(x = -1, y = -1, text = "确定")), port.actions)
    }

    @Test
    fun `input forwards the text verbatim`() {
        val port = RecordingPort()
        execute(port, """{"action":"input","text":"你好，世界"}""")

        assertEquals(listOf(AgentScreenAction.InputText("你好，世界")), port.actions)
    }

    @Test
    fun `scroll keeps its direction and distance`() {
        val forward = RecordingPort()
        execute(forward, """{"action":"scroll","forward":true,"distance":500}""")
        assertEquals(listOf(AgentScreenAction.Scroll(forward = true, distance = 500)), forward.actions)

        val backward = RecordingPort()
        execute(backward, """{"action":"scroll","forward":false}""")
        assertEquals(listOf(AgentScreenAction.Scroll(forward = false, distance = 0)), backward.actions)

        val targeted = RecordingPort()
        execute(
            targeted,
            """{"action":"scroll","forward":true,"targetBounds":{"x":874,"y":391,"w":1242,"h":2809},"regionHint":"main_content","containerIndex":1,"hints":["耗电","MCA"]}"""
        )
        assertEquals(
            listOf(
                AgentScreenAction.Scroll(
                    forward = true,
                    distance = 0,
                    targetBounds = A11yRect(874, 391, 1242, 2809),
                    regionHint = "main_content",
                    containerIndex = 1,
                    targetHints = listOf("耗电", "MCA")
                )
            ),
            targeted.actions
        )
    }

    @Test
    fun `back and home map to the two global actions`() {
        val back = RecordingPort()
        execute(back, """{"action":"back"}""")
        assertEquals(listOf<AgentScreenAction>(AgentScreenAction.GlobalBack), back.actions)

        val home = RecordingPort()
        execute(home, """{"action":"home"}""")
        assertEquals(listOf<AgentScreenAction>(AgentScreenAction.GlobalHome), home.actions)
    }

    @Test
    fun `a disabled service is reported as service disabled and never as success`() {
        val result = execute(RecordingPort(AgentScreenOutcome.ServiceDisabled), """{"action":"read"}""")

        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertEquals(AgentScreenErrors.SERVICE_DISABLED, result.errorCode)
        assertTrue("the user must be told what to enable", result.summary.contains("accessibility"))
    }

    @Test
    fun `a failed action keeps the port's reason under the screen unavailable code`() {
        val result = execute(
            RecordingPort(AgentScreenOutcome.Failed("no clickable control matched the request")),
            """{"action":"tap","text":"不存在的按钮"}"""
        )

        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertEquals(AgentScreenErrors.SCREEN_UNAVAILABLE, result.errorCode)
        assertEquals("no clickable control matched the request", result.summary)
    }

    @Test
    fun `an unknown action never reaches the port`() {
        val port = RecordingPort()
        val result = execute(port, """{"action":"reboot"}""")

        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertEquals("SCREEN_ARGUMENTS_INVALID", result.errorCode)
        assertTrue("the port must not be called for invalid arguments", port.actions.isEmpty())
    }

    @Test
    fun `the descriptor is the frozen device screen contract`() {
        assertEquals("device.screen", descriptor.toolKey)
        assertEquals(descriptor.schemaHash, AgentToolJson.sha256Hex(descriptor.schemaJson))
        assertTrue(descriptor.schemaJson.contains("\"additionalProperties\":false"))
        assertTrue(descriptor.schemaJson.contains("\"action\""))
        assertTrue(descriptor.schemaJson.contains("\"screenshot\""))
        assertTrue(descriptor.schemaJson.contains("\"tap\""))
    }

    // ── the production renderer (pure) ─────────────────────────────────────────────────

    private fun node(
        index: Int,
        text: String,
        desc: String = "",
        x: Int = 0,
        y: Int = 0,
        w: Int = 100,
        h: Int = 50,
        clickable: Boolean = false,
        input: Boolean = false,
        depth: Int = 0
    ) = A11yNode(
        index = index,
        depth = depth,
        text = text,
        desc = desc,
        cls = "android.widget.TextView",
        rect = A11yRect(x, y, w, h),
        clickable = clickable,
        input = input,
        checked = false,
        selected = false,
        scrollable = false,
        password = false,
        redacted = false,
        ref = A11yNodeRef(1L, index)
    )

    @Test
    fun `the renderer keeps labels geometry and one compact flag suffix`() {
        val text = renderSnapshotText(
            listOf(
                node(0, "WLAN", x = 10, y = 20, w = 300, h = 80, clickable = true),
                node(1, "", desc = "搜索框", x = 10, y = 120, w = 900, h = 90, input = true),
                node(2, "") // a container with no label must not produce an empty line
            )
        )

        assertTrue(text.contains("[10,20 300x80] WLAN (tap)"))
        assertTrue(text.contains("[10,120 900x90] 搜索框 (input)"))
        assertEquals("one line per labelled node", 2, text.lines().size)
        assertFalse("password content is never rendered", text.contains("password"))
    }

    @Test
    fun `an unreadable screen returns the engine's own hint`() {
        assertEquals(A11yTreePolicy.EMPTY_SCREEN_HINT, renderSnapshotText(emptyList()))
        assertEquals(A11yTreePolicy.EMPTY_SCREEN_HINT, renderSnapshotText(listOf(node(0, ""))))
    }

    @Test
    fun `every mutating action sends a non-null postcondition and non-blank goal`() = runBlocking {
        data class SessionCall(
            val action: AgentScreenAction,
            val condition: ScreenActionCondition?,
            val goal: String
        )
        val calls = mutableListOf<SessionCall>()
        val port = object : AgentScreenPort {
            override suspend fun act(action: AgentScreenAction): AgentScreenOutcome =
                AgentScreenOutcome.Observed("ok")

            override suspend fun actInSession(
                sessionKey: String,
                action: AgentScreenAction,
                expectedCondition: ScreenActionCondition?,
                isSideEffecting: Boolean,
                goal: String
            ): AgentScreenOutcome {
                calls += SessionCall(action, expectedCondition, goal)
                return AgentScreenOutcome.Observed("ok")
            }
        }
        val tool = AgentScreenTool(port)
        val longText = "a".repeat(60)
        listOf(
            """{"action":"launch","text":"com.android.settings"}""",
            """{"action":"launch","text":"Settings App"}""",
            """{"action":"input","text":"$longText"}""",
            """{"action":"tap","text":"Save"}""",
            """{"action":"scroll","forward":true}""",
            """{"action":"back"}""",
            """{"action":"home"}"""
        ).forEach { args ->
            assertEquals(
                AgentToolResultStatus.SUCCEEDED,
                tool.execute(command(args), toolContext()).status
            )
        }

        assertEquals(7, calls.size)
        assertEquals(ScreenActionCondition.AppForeground("com.android.settings"), calls[0].condition)
        assertEquals(ScreenActionCondition.PageChanged(targetText = null), calls[1].condition)
        // Privacy fix: InputText must never copy raw user text into postconditions or goal logs.
        assertEquals(ScreenActionCondition.PageChanged(targetText = null), calls[2].condition)
        assertEquals("input text (len=60)", calls[2].goal)
        assertFalse(calls[2].goal.contains("aaaa"))
        assertEquals(ScreenActionCondition.PageChanged(targetText = null), calls[3].condition)
        assertEquals(ScreenActionCondition.PageChanged(targetText = null), calls[4].condition)
        assertEquals(ScreenActionCondition.PageChanged(targetText = null), calls[5].condition)
        assertEquals(ScreenActionCondition.PageChanged(targetText = null), calls[6].condition)
        calls.forEach { call ->
            assertTrue("goal must be non-blank for ${call.action}", call.goal.isNotBlank())
        }
    }

    @Test
    fun `structured guiMeta fields are written at top level of result data`() = runBlocking {
        val meta = GuiOutcomeMeta(
            outcome = GuiActionOutcome.LOOP_DETECTED,
            directive = RecoveryDirective.SWITCH_STRATEGY,
            noProgressCount = 2,
            cycleDetected = true,
            pageChanged = true,
            pageSignature = "deadbeef01234567",
            evidenceIndices = listOf(1, 4),
            reason = "aba_cycle"
        )
        val port = RecordingPort(AgentScreenOutcome.Observed("ok", guiMeta = meta))
        val result = AgentScreenTool(port).execute(command("""{"action":"tap","text":"Back"}"""), toolContext())
        val data = resultData(result)

        assertEquals("LOOP_DETECTED", data.getString("guiOutcome"))
        assertEquals("SWITCH_STRATEGY", data.getString("guiDirective"))
        assertEquals(2, data.getInt("noProgressCount"))
        assertTrue(data.getBoolean("cycleDetected"))
        assertTrue(data.getBoolean("pageChanged"))
        assertEquals("deadbeef01234567", data.getString("pageSignature"))
        val indices = data.getJSONArray("evidenceIndices")
        assertEquals(2, indices.length())
        assertEquals(1, indices.getInt(0))
        assertEquals(4, indices.getInt(1))
    }

    @Test
    fun `surface mismatch invokes onSurfaceMismatch callback`() = runBlocking {
        var reported: Triple<String, String, Boolean>? = null
        val tool = AgentScreenTool(
            port = RecordingPort(),
            preferVirtual = { true },
            onSurfaceMismatch = { runId, surface, _, canSwitch ->
                reported = Triple(runId, surface, canSwitch)
            }
        )
        val ctx = toolContext()
        val res = tool.execute(command("""{"action":"read"}"""), ctx)
        assertEquals("EXECUTION_SURFACE_MISMATCH", res.errorCode)
        assertEquals(Triple(ctx.runId, "virtual_screen", true), reported)
    }
}
