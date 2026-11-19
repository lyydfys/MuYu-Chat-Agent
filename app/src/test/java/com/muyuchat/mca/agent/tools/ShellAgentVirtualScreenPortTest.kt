package com.muyuchat.mca.agent.tools

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `ShellAgentVirtualScreenPort` 的决定逻辑。
 *
 * 这组断言钉的是**出错时的说法**，不只是 happy path：shell 建屏被拒、启动失败、
 * 注入退出码非零，三者都必须给出可执行的错误码，而不是笼统地"失败了"。
 * 假 gateway / 假 sink 让这些分支能在 JVM 上跑，不需要真机。
 */
class ShellAgentVirtualScreenPortTest {

    private class FakeGateway(
        val alive: Boolean = true,
        val createResult: Int = Int.MIN_VALUE,
        val startResult: Int = 0,
        val commandResult: Int = 0,
        val createThrows: Throwable? = null,
        val commandThrows: Throwable? = null
    ) : ShellDisplayGateway {
        val created = mutableListOf<List<Any>>()
        val started = mutableListOf<Triple<Int, String, String>>()
        val destroyed = mutableListOf<Int>()
        val commands = mutableListOf<String>()

        override fun createDisplay(surface: Any, width: Int, height: Int, dpi: Int): Int {
            createThrows?.let { throw it }
            created += listOf(surface, width, height, dpi)
            // MIN_VALUE 表示"按需生成"：每块屏拿到不同 id，才能验证"一会话一屏"；
            // 其余值（含负数失败码）原样返回。
            return if (createResult == Int.MIN_VALUE) 41 + created.size else createResult
        }

        override fun startApp(displayId: Int, packageName: String, componentName: String): Int {
            started += Triple(displayId, packageName, componentName)
            return startResult
        }

        override fun destroyDisplay(displayId: Int) {
            destroyed += displayId
        }

        override fun runShellCommand(command: String): Int {
            commandThrows?.let { throw it }
            commands += command
            return commandResult
        }

        override fun isAlive(): Boolean = alive
    }

    private class FakeSink(private val jpeg: ByteArray?) : FrameSink {
        override val surface: Any = Any()
        var closed = false
        var captures = 0

        override fun captureJpeg(): ByteArray? {
            captures++
            return jpeg
        }

        override fun close() {
            closed = true
        }
    }

    private fun port(
        gateway: ShellDisplayGateway?,
        sink: FrameSink? = FakeSink(byteArrayOf(1, 2, 3)),
        encoder: (ByteArray) -> String? = { "data:image/jpeg;base64,AA==" },
        delay: suspend (Long) -> Unit = { }
    ) = ShellAgentVirtualScreenPort(
        gatewayProvider = { gateway },
        sinkFactory = { _, _ -> sink },
        encodeImage = encoder,
        clockDelay = delay
    )

    @Test
    fun `status without a gateway reports the privileged channel instead of pretending`() = runBlocking {
        val outcome = port(gateway = null).status("s")
        assertTrue(outcome is AgentVirtualScreenOutcome.Unavailable)
        assertTrue((outcome as AgentVirtualScreenOutcome.Unavailable).reason.contains("Shizuku"))
    }

    @Test
    fun `status says inactive before any display exists`() = runBlocking {
        val outcome = port(FakeGateway()).status("s")
        assertTrue(outcome is AgentVirtualScreenOutcome.Status)
        val status = outcome as AgentVirtualScreenOutcome.Status
        assertEquals(false, status.active)
        assertEquals(0, status.displayId)
        assertTrue(status.privilegeReady)
    }

    @Test
    fun `open creates the display once and reports that it hosts tasks`() = runBlocking {
        val gateway = FakeGateway()
        val outcome = port(gateway).open("s", "com.android.settings", null, null, null, null)
        assertTrue(outcome is AgentVirtualScreenOutcome.Opened)
        val opened = outcome as AgentVirtualScreenOutcome.Opened
        assertEquals(42, opened.displayId)
        // shell 用 OWN_CONTENT_ONLY 建的屏真的能承载应用；这里不能像 MediaProjection 那样报 false。
        assertTrue(opened.hostsTasks)
        assertEquals(1, gateway.created.size)
        assertEquals(720, gateway.created[0][1])
        assertEquals(1280, gateway.created[0][2])
        assertEquals(320, gateway.created[0][3])
        assertEquals(Triple(42, "com.android.settings", ""), gateway.started.single())
    }

    @Test
    fun `open reuses an existing display instead of building a second one`() = runBlocking {
        val gateway = FakeGateway()
        val port = port(gateway)
        port.open("s", "com.android.settings", null, null, null, null)
        port.open("s", "com.android.settings", null, null, null, null)
        // 重建会先销毁用户可能正在看的会话，所以第二次只能复用。
        assertEquals(1, gateway.created.size)
        assertEquals(2, gateway.started.size)
    }

    @Test
    fun `open surfaces a rejected display creation with a code`() = runBlocking {
        val outcome = port(FakeGateway(createResult = -2)).open("s", null, null, null, null, null)
        assertTrue(outcome is AgentVirtualScreenOutcome.Failed)
        val failed = outcome as AgentVirtualScreenOutcome.Failed
        assertEquals("DISPLAY_CREATE_FAILED", failed.code)
        assertTrue(failed.message.contains("Shizuku"))
    }

    @Test
    fun `open surfaces a failed launch instead of reporting success`() = runBlocking {
        val outcome = port(FakeGateway(startResult = 1)).open("s", "com.example", null, null, null, null)
        assertTrue(outcome is AgentVirtualScreenOutcome.Failed)
        assertEquals("LAUNCH_FAILED", (outcome as AgentVirtualScreenOutcome.Failed).code)
    }

    @Test
    fun `tap without a display refuses instead of guessing coordinates`() = runBlocking {
        val outcome = port(FakeGateway()).tap("s", 10, 20)
        assertTrue(outcome is AgentVirtualScreenOutcome.Failed)
        assertEquals("NO_DISPLAY", (outcome as AgentVirtualScreenOutcome.Failed).code)
    }

    @Test
    fun `tap addresses the display through input -d`() = runBlocking {
        val gateway = FakeGateway()
        val port = port(gateway)
        port.open("s", null, null, null, null, null)
        val outcome = port.tap("s", 300, 600)
        assertTrue(outcome is AgentVirtualScreenOutcome.Done)
        assertEquals("input -d 42 tap 300 600", gateway.commands.single())
    }

    @Test
    fun `swipe and key keep the display flag and map the key code`() = runBlocking {
        val gateway = FakeGateway()
        val port = port(gateway)
        port.open("s", null, null, null, null, null)
        port.swipe("s", 1, 2, 3, 4, 500)
        port.key("s", "BACK")
        assertEquals("input -d 42 swipe 1 2 3 4 500", gateway.commands[0])
        assertEquals("input -d 42 keyevent KEYCODE_BACK", gateway.commands[1])
    }

    @Test
    fun `a non zero injection exit code is reported as a failure`() = runBlocking {
        val gateway = FakeGateway(commandResult = 1)
        val port = port(gateway)
        port.open("s", null, null, null, null, null)
        val outcome = port.tap("s", 1, 1)
        assertTrue(outcome is AgentVirtualScreenOutcome.Failed)
        assertEquals("INPUT_INJECTION_FAILED", (outcome as AgentVirtualScreenOutcome.Failed).code)
    }

    @Test
    fun `see returns the encoded frame when the sink has one`() = runBlocking {
        val sink = FakeSink(byteArrayOf(9, 9))
        val port = port(FakeGateway(), sink = sink)
        port.open("s", null, null, null, null, null)
        val outcome = port.see("s", 100)
        assertTrue(outcome is AgentVirtualScreenOutcome.Seen)
        val seen = outcome as AgentVirtualScreenOutcome.Seen
        assertNotNull(seen.imageDataUrl)
        assertEquals(720, seen.widthPx)
        assertEquals(1280, seen.heightPx)
    }

    @Test
    fun `see without a new frame says so instead of inventing a picture`() = runBlocking {
        val port = port(FakeGateway(), sink = FakeSink(null))
        port.open("s", null, null, null, null, null)
        val outcome = port.see("s", 0)
        assertTrue(outcome is AgentVirtualScreenOutcome.Seen)
        val seen = outcome as AgentVirtualScreenOutcome.Seen
        assertNull(seen.imageDataUrl)
        assertTrue(seen.text.contains("没有新帧"))
    }

    @Test
    fun `two sessions get their own display instead of sharing one`() = runBlocking {
        val gateway = FakeGateway()
        val port = port(gateway)
        val first = port.open("run-a", null, null, null, null, null) as AgentVirtualScreenOutcome.Opened
        val second = port.open("run-b", null, null, null, null, null) as AgentVirtualScreenOutcome.Opened
        // 并发放开后两条 run 必须各有一块屏：共用会让它们互相看到、互相点乱画面。
        assertEquals(2, gateway.created.size)
        assertTrue("两个会话必须拿到不同的 displayId", first.displayId != second.displayId)
    }

    @Test
    fun `closing one session leaves the other running`() = runBlocking {
        val gateway = FakeGateway()
        val port = port(gateway)
        val first = port.open("run-a", null, null, null, null, null) as AgentVirtualScreenOutcome.Opened
        val second = port.open("run-b", null, null, null, null, null) as AgentVirtualScreenOutcome.Opened

        port.close("run-a")

        assertEquals("只销毁自己那块", listOf(first.displayId), gateway.destroyed)
        val survivor = port.status("run-b") as AgentVirtualScreenOutcome.Status
        assertTrue(survivor.active)
        assertEquals(second.displayId, survivor.displayId)
    }

    @Test
    fun `input injection addresses the session own display`() = runBlocking {
        val gateway = FakeGateway()
        val port = port(gateway)
        port.open("run-a", null, null, null, null, null)
        val second = port.open("run-b", null, null, null, null, null) as AgentVirtualScreenOutcome.Opened
        port.tap("run-b", 5, 6)
        assertEquals("input -d ${second.displayId} tap 5 6", gateway.commands.single())
    }

    @Test
    fun `close destroys the display and is idempotent`() = runBlocking {
        val gateway = FakeGateway()
        val sink = FakeSink(byteArrayOf(1))
        val port = port(gateway, sink = sink)
        port.open("s", null, null, null, null, null)
        assertTrue(port.close("s") is AgentVirtualScreenOutcome.Done)
        assertEquals(listOf(42), gateway.destroyed)
        assertTrue(sink.closed)
        // 第二次关闭不该再向 shell 发销毁请求。
        assertTrue(port.close("s") is AgentVirtualScreenOutcome.Done)
        assertEquals(1, gateway.destroyed.size)
    }
}
