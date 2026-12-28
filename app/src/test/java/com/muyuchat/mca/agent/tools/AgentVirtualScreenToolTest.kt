package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.mca.agent.security.AgentArgumentNormalization
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `device.virtual_screen` 的动作映射与参数校验。
 *
 * 这组断言的立场：**看不见的显示上宁可失败，也不要猜**。所以"缺坐标就拒绝"
 * 与"不可用要说清原因"各钉一条，而不是只测 happy path。
 */
class AgentVirtualScreenToolTest {

    private class FakePort(
        val statusOutcome: AgentVirtualScreenOutcome = AgentVirtualScreenOutcome.Status(
            active = false, displayId = -1, widthPx = 0, heightPx = 0, detail = null
        ),
        val openOutcome: AgentVirtualScreenOutcome = AgentVirtualScreenOutcome.Opened(
            displayId = 7, widthPx = 720, heightPx = 1280, launched = "com.example"
        ),
        val seeOutcome: AgentVirtualScreenOutcome = AgentVirtualScreenOutcome.Seen(
            text = "虚拟屏画面 720x1280", imageDataUrl = null,
            widthPx = 720, heightPx = 1280
        )
    ) : AgentVirtualScreenPort {
        val calls = mutableListOf<String>()
        var lastSwipe: List<Int>? = null
        var lastOpen: List<Any?>? = null

        override suspend fun status(sessionKey: String): AgentVirtualScreenOutcome {
            calls += "status"
            return statusOutcome
        }

        override suspend fun open(
        sessionKey: String,
            packageName: String?,
            width: Int?,
            height: Int?,
            dpi: Int?,
            orientation: String?
        ): AgentVirtualScreenOutcome {
            calls += "open"
            lastOpen = listOf(packageName, width, height, dpi, orientation)
            return openOutcome
        }

        override suspend fun see(sessionKey: String, waitMs: Long): AgentVirtualScreenOutcome {
            calls += "see:$waitMs"
            return seeOutcome
        }

        override suspend fun tap(sessionKey: String, x: Int, y: Int): AgentVirtualScreenOutcome {
            calls += "tap:$x,$y"
            return AgentVirtualScreenOutcome.Done("tapped")
        }

        override suspend fun swipe(
        sessionKey: String,
            x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int
        ): AgentVirtualScreenOutcome {
            calls += "swipe"
            lastSwipe = listOf(x1, y1, x2, y2, durationMs)
            return AgentVirtualScreenOutcome.Done("swiped")
        }

        override suspend fun key(sessionKey: String, keyName: String): AgentVirtualScreenOutcome {
            calls += "key:$keyName"
            return AgentVirtualScreenOutcome.Done("key")
        }

        override suspend fun close(sessionKey: String): AgentVirtualScreenOutcome {
            calls += "close"
            return AgentVirtualScreenOutcome.Done("closed")
        }
    }

    /**
     * 按脚本依次返回结果的端口：用来钉"瞬时失败重试一次"。
     */
    private class ScriptedPort(
        private val openOutcomes: List<AgentVirtualScreenOutcome>
    ) : AgentVirtualScreenPort {
        var openCalls = 0
            private set

        override suspend fun status(sessionKey: String): AgentVirtualScreenOutcome =
            AgentVirtualScreenOutcome.Status(false, -1, 0, 0, null)

        override suspend fun open(
        sessionKey: String,
            packageName: String?,
            width: Int?,
            height: Int?,
            dpi: Int?,
            orientation: String?
        ): AgentVirtualScreenOutcome {
            val index = openCalls.coerceAtMost(openOutcomes.lastIndex)
            openCalls += 1
            return openOutcomes[index]
        }

        override suspend fun see(sessionKey: String, waitMs: Long) = AgentVirtualScreenOutcome.Seen("x", null, 1, 1)
        override suspend fun tap(sessionKey: String, x: Int, y: Int) = AgentVirtualScreenOutcome.Done("tap")
        override suspend fun swipe(
        sessionKey: String,
            x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int
        ) = AgentVirtualScreenOutcome.Done("swipe")
        override suspend fun key(sessionKey: String, keyName: String) = AgentVirtualScreenOutcome.Done("key")
        override suspend fun close(sessionKey: String) = AgentVirtualScreenOutcome.Done("close")
    }

    @Test
    fun mainScreenStillAllowsVirtualStatusAndCleanup() = runBlocking {
        val port = FakePort()
        val tool = AgentVirtualScreenTool(port, preferVirtual = { false })
        suspend fun call(action: String) = tool.execute(
            toolCommand(AgentVirtualScreenTool.DESCRIPTOR, """{"action":"$action"}"""), toolContext()
        )
        assertEquals("EXECUTION_SURFACE_MISMATCH", call("see").errorCode)
        call("status")
        call("close")
        assertEquals(listOf("status", "close"), port.calls)
    }

    @Test
    fun `status reports whether the privileged channel is ready`() {
        // 这条字段让模型在尝试 open 之前就知道"特权通道缺失"，
        // 而不是先撞一次 PRIVILEGE_UNAVAILABLE 再解释。
        val ready = run(
            FakePort(
                statusOutcome = AgentVirtualScreenOutcome.Status(
                    active = true,
                    displayId = 3,
                    widthPx = 720,
                    heightPx = 1280,
                    detail = null,
                    privilegeReady = true
                )
            ),
            """{"action":"status"}"""
        )
        assertTrue(resultData(ready).getBoolean("privilegeReady"))

        val missing = run(
            FakePort(
                statusOutcome = AgentVirtualScreenOutcome.Status(
                    active = true,
                    displayId = 3,
                    widthPx = 720,
                    heightPx = 1280,
                    detail = null,
                    privilegeReady = false
                )
            ),
            """{"action":"status"}"""
        )
        assertFalse(resultData(missing).getBoolean("privilegeReady"))
    }

    @Test
    fun `open on a display that cannot host tasks is reported honestly`() {
        // 真机 2026-11-15：Android 14+ 的 MediaProjection 虚拟屏 canHostTasks=false，
        // `am start --display N` 会"成功"但应用不会出现在那个屏上，投影仍在镜像主屏。
        // 工具必须当场说明，否则模型会基于假成功编造它没见过的画面。
        val result = run(
            FakePort(
                openOutcome = AgentVirtualScreenOutcome.Opened(
                    displayId = 6,
                    widthPx = 720,
                    heightPx = 1280,
                    launched = "com.android.settings",
                    hostsTasks = false
                )
            ),
            """{"action":"open","pkg":"com.android.settings"}"""
        )

        assertFalse("不能承载任务的屏不该被报成普通成功", resultData(result).getBoolean("hostsTasks"))
        assertTrue(
            "摘要必须点明系统会把应用开在别处",
            result.summary.contains("不能承载应用任务")
        )
    }

    private fun runScripted(port: ScriptedPort): AgentToolResult = runBlocking {
        AgentVirtualScreenTool(port).execute(
            toolCommand(AgentVirtualScreenTool.DESCRIPTOR, """{"action":"open","pkg":"com.example"}"""),
            toolContext()
        )
    }

    @Test
    fun `a transient privilege failure is retried once and then succeeds`() {
        // 真机场景：刚授权过，第一次探测抖动报不可用，第二次就正常。
        val port = ScriptedPort(
            listOf(
                AgentVirtualScreenOutcome.Failed(AgentVirtualScreenTool.TRANSIENT_PRIVILEGE_CODE, "flaky"),
                AgentVirtualScreenOutcome.Opened(7, 720, 1280, "com.example")
            )
        )

        val result = runScripted(port)

        assertEquals(2, port.openCalls)
        assertEquals(AgentToolResultStatus.SUCCEEDED, result.status)
    }

    @Test
    fun `a persistent privilege failure stops after the capped retries`() {
        val port = ScriptedPort(
            listOf(
                AgentVirtualScreenOutcome.Failed(AgentVirtualScreenTool.TRANSIENT_PRIVILEGE_CODE, "flaky")
            )
        )

        val result = runScripted(port)

        // 1 次首发 + TRANSIENT_RETRY_ATTEMPTS 次重试；再多就不该继续等了。
        assertEquals(
            "重试次数必须封顶",
            1 + AgentVirtualScreenTool.TRANSIENT_RETRY_ATTEMPTS,
            port.openCalls
        )
        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertEquals(AgentVirtualScreenTool.TRANSIENT_PRIVILEGE_CODE, result.errorCode)
    }

    @Test
    fun `a deterministic failure is not retried`() {
        // 坐标越界这类确定性失败，重试一百次也一样，重试只会拖慢反馈。
        val port = ScriptedPort(
            listOf(AgentVirtualScreenOutcome.Failed("INVALID_COORDINATE", "outside the display"))
        )

        runScripted(port)

        assertEquals(1, port.openCalls)
    }

    private fun run(port: FakePort, argumentsJson: String): AgentToolResult = runBlocking {
        AgentVirtualScreenTool(port).execute(
            toolCommand(AgentVirtualScreenTool.DESCRIPTOR, argumentsJson),
            toolContext()
        )
    }

    @Test
    fun `an unavailable privileged channel fails with an actionable code`() {
        val port = FakePort(
            statusOutcome = AgentVirtualScreenOutcome.Unavailable("外部特权服务未运行")
        )

        val result = run(port, """{"action":"status"}""")

        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertEquals(AgentVirtualScreenTool.ERROR_UNAVAILABLE, result.errorCode)
        assertTrue(
            "必须说清「怎么才能用」，而不是只说不可用",
            result.summary.contains("外部特权服务")
        )
    }

    @Test
    fun `an embedded channel failure does not tell the user to start the external privileged service`() {
        // 主路径是 App 内置特权通道；这句写死的话 2026-11-18 真机把用户引去过一个不存在的开关。
        val port = FakePort(
            statusOutcome = AgentVirtualScreenOutcome.Unavailable(
                "内置特权通道当前不可用：在「Agent 配置」里执行一次启动命令后再试。"
            )
        )

        val result = run(port, """{"action":"status"}""")

        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertFalse(
            "内置通道的失败原因里不该出现写死的外部特权服务指引：${result.summary}",
            result.summary.contains("请告诉用户需要先启动外部特权服务")
        )
        assertTrue(
            "必须原样转述真正的原因与下一步：${result.summary}",
            result.summary.contains("在「Agent 配置」里执行一次启动命令")
        )
    }

    @Test
    fun `tap without both coordinates is rejected before reaching the port`() {
        val port = FakePort()

        val result = run(port, """{"action":"tap","x":10}""")

        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertEquals(AgentVirtualScreenTool.ERROR_ARGUMENTS, result.errorCode)
        assertTrue("不能猜 y 坐标", port.calls.isEmpty())
    }

    @Test
    fun `tap forwards the exact coordinates`() {
        val port = FakePort()

        run(port, """{"action":"tap","x":12,"y":34}""")

        assertEquals(listOf("tap:12,34"), port.calls)
    }

    @Test
    fun `open forwards the package and geometry to the port`() {
        val port = FakePort()

        run(port, """{"action":"open","pkg":"com.example","width":540,"height":960,"dpi":240}""")

        assertEquals(listOf("open"), port.calls)
        assertEquals(listOf<Any?>("com.example", 540, 960, 240, null), port.lastOpen)
    }

    @Test
    fun `open with a partial geometry is rejected`() {
        val port = FakePort()

        val result = run(port, """{"action":"open","width":540}""")

        assertEquals(AgentVirtualScreenTool.ERROR_ARGUMENTS, result.errorCode)
        assertTrue(port.calls.isEmpty())
    }

    @Test
    fun `see defaults the wait window and surfaces the image when the port has one`() {
        val dataUrl = "data:image/jpeg;base64,/9j/4AAQSkZJRgABAQAAAQ=="
        val port = FakePort(
            seeOutcome = AgentVirtualScreenOutcome.Seen(
                text = "虚拟屏画面 720x1280", imageDataUrl = dataUrl,
                widthPx = 720, heightPx = 1280
            )
        )

        val result = run(port, """{"action":"see"}""")

        assertEquals(
            listOf("see:" + AgentVirtualScreenTool.DEFAULT_SEE_WAIT_MS),
            port.calls
        )
        // 共享夹具会解开结果信封再取 data（直接读 dataJson 拿到的是信封本身）。
        val data = resultData(result)
        assertEquals(dataUrl, data.getString("imageDataUrl"))
        assertTrue(!data.has("imageDropped"))
    }

    @Test
    fun `swipe forwards all four points and the duration`() {
        val port = FakePort()

        run(port, """{"action":"swipe","x":1,"y":2,"x2":3,"y2":4,"durationMs":250}""")

        assertEquals(listOf(1, 2, 3, 4, 250), port.lastSwipe)
    }

    @Test
    fun `key rejects an unknown key name`() {
        val port = FakePort()

        val result = run(port, """{"action":"key","key":"POWER"}""")

        assertEquals(AgentVirtualScreenTool.ERROR_ARGUMENTS, result.errorCode)
        assertTrue(port.calls.isEmpty())
    }

    @Test
    fun `key forwards a known key`() {
        val port = FakePort()

        run(port, """{"action":"key","key":"BACK"}""")

        assertEquals(listOf("key:BACK"), port.calls)
    }

    @Test
    fun `the normalizer keeps only the fields the action uses`() {
        val normalizer = AgentVirtualScreenArgumentNormalizer()

        val normalized = normalizer.normalize(
            AgentVirtualScreenTool.DESCRIPTOR,
            """{"action":"status","x":9,"y":9}"""
        ) as AgentArgumentNormalization.Normalized

        assertEquals("""{"action":"status"}""", normalized.normalizedArgumentsJson)
        assertTrue(normalized.logicalPaths.isEmpty())
        assertNull(normalized.expectedOldHash)
    }

    @Test
    fun `the normalizer rejects a swipe missing a point`() {
        val normalizer = AgentVirtualScreenArgumentNormalizer()

        val outcome = normalizer.normalize(
            AgentVirtualScreenTool.DESCRIPTOR,
            """{"action":"swipe","x":1,"y":2,"x2":3}"""
        )

        assertTrue(outcome is AgentArgumentNormalization.Rejected)
    }

    @Test
    fun `the descriptor declares a device scope and an external side effect`() {
        val descriptor = AgentVirtualScreenTool.DESCRIPTOR

        assertEquals("device.virtual_screen", descriptor.toolKey)
        assertEquals(
            com.muyuchat.core.agent.contract.AgentToolSideEffect.EXTERNAL_SIDE_EFFECT,
            descriptor.sideEffect
        )
        val scope = AgentVirtualScreenTool(FakePort()).scopePrecondition()
        val device = scope.scopes.single()
                as com.muyuchat.core.agent.contract.AgentResourceScope.Device
        assertEquals("virtual_screen", device.operation)
        assertTrue(
            "作用域摘要要让人看懂「这是什么」，而不是一个代号",
            device.userVisibleSummary.contains("虚拟屏")
        )
        assertTrue(
            scope.effects.contains(com.muyuchat.core.agent.contract.AgentEffectKind.DEVICE_ACTION)
        )
    }

    @Test
    fun `guiOutcome is honest across open see blind input failed and unavailable`() = runBlocking {
        val hosted = run(
            FakePort(openOutcome = AgentVirtualScreenOutcome.Opened(1, 720, 1280, "com.example", hostsTasks = true)),
            """{"action":"open","pkg":"com.example"}"""
        )
        assertEquals("SATISFIED", resultData(hosted).getString("guiOutcome"))

        val unhosted = run(
            FakePort(openOutcome = AgentVirtualScreenOutcome.Opened(1, 720, 1280, "com.example", hostsTasks = false)),
            """{"action":"open","pkg":"com.example"}"""
        )
        assertEquals("UNSATISFIED", resultData(unhosted).getString("guiOutcome"))

        val seen = run(
            FakePort(seeOutcome = AgentVirtualScreenOutcome.Seen("Settings", null, 720, 1280)),
            """{"action":"see"}"""
        )
        assertEquals("SATISFIED", resultData(seen).getString("guiOutcome"))

        val stale = run(
            FakePort(seeOutcome = AgentVirtualScreenOutcome.Seen("", null, 720, 1280)),
            """{"action":"see"}"""
        )
        assertEquals("STALE_SCREEN", resultData(stale).getString("guiOutcome"))

        val blindTap = run(FakePort(), """{"action":"tap","x":10,"y":20}""")
        assertEquals("REPLAN_REQUIRED", resultData(blindTap).getString("guiOutcome"))
        assertTrue(resultData(blindTap).getBoolean("requiresObservation"))

        val blindSwipe = run(FakePort(), """{"action":"swipe","x":1,"y":2,"x2":3,"y2":4}""")
        assertEquals("REPLAN_REQUIRED", resultData(blindSwipe).getString("guiOutcome"))

        val blindKey = run(FakePort(), """{"action":"key","key":"BACK"}""")
        assertEquals("REPLAN_REQUIRED", resultData(blindKey).getString("guiOutcome"))

        val failedPort = object : AgentVirtualScreenPort {
            override suspend fun status(sessionKey: String) = AgentVirtualScreenOutcome.Unavailable("offline")
            override suspend fun open(
                sessionKey: String,
                packageName: String?,
                width: Int?,
                height: Int?,
                dpi: Int?,
                orientation: String?
            ) = AgentVirtualScreenOutcome.Failed("OPEN_FAIL", "boom")
            override suspend fun see(sessionKey: String, waitMs: Long) =
                AgentVirtualScreenOutcome.Failed("SEE_FAIL", "boom")
            override suspend fun tap(sessionKey: String, x: Int, y: Int) =
                AgentVirtualScreenOutcome.Failed("TAP_FAIL", "boom")
            override suspend fun swipe(
                sessionKey: String,
                x1: Int,
                y1: Int,
                x2: Int,
                y2: Int,
                durationMs: Int
            ) = AgentVirtualScreenOutcome.Failed("SWIPE_FAIL", "boom")
            override suspend fun key(sessionKey: String, keyName: String) =
                AgentVirtualScreenOutcome.Failed("KEY_FAIL", "boom")
            override suspend fun close(sessionKey: String) = AgentVirtualScreenOutcome.Done("closed")
        }
        val failedTap = AgentVirtualScreenTool(failedPort).execute(
            toolCommand(AgentVirtualScreenTool.DESCRIPTOR, """{"action":"tap","x":1,"y":2}"""),
            toolContext()
        )
        assertEquals("UNSATISFIED", resultData(failedTap).getString("guiOutcome"))

        val unavailableStatus = AgentVirtualScreenTool(failedPort).execute(
            toolCommand(AgentVirtualScreenTool.DESCRIPTOR, """{"action":"status"}"""),
            toolContext()
        )
        assertEquals("TAKEOVER_REQUIRED", resultData(unavailableStatus).getString("guiOutcome"))
    }

    @Test
    fun `onSurfaceMismatch fires when virtual screen is unavailable under frozen virtual policy`() = runBlocking {
        var callbackPayload: Triple<String, String, Boolean>? = null
        val virtualPolicy = com.muyuchat.mca.agent.live.AgentTaskExecutionPolicy(
            fastGuiEnabled = true,
            surfacePreference = com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
            surfaceSource = com.muyuchat.mca.agent.live.AgentSurfaceSource.EXPLICIT_USER_CHOICE,
            frozenAtMillis = 1L
        )
        val unavailablePort = object : AgentVirtualScreenPort {
            override suspend fun status(sessionKey: String) = AgentVirtualScreenOutcome.Unavailable("daemon stopped")
            override suspend fun open(
                sessionKey: String,
                packageName: String?,
                width: Int?,
                height: Int?,
                dpi: Int?,
                orientation: String?
            ) = AgentVirtualScreenOutcome.Unavailable("daemon stopped")
            override suspend fun see(sessionKey: String, waitMs: Long) =
                AgentVirtualScreenOutcome.Unavailable("daemon stopped")
            override suspend fun tap(sessionKey: String, x: Int, y: Int) =
                AgentVirtualScreenOutcome.Unavailable("daemon stopped")
            override suspend fun swipe(
                sessionKey: String,
                x1: Int,
                y1: Int,
                x2: Int,
                y2: Int,
                durationMs: Int
            ) = AgentVirtualScreenOutcome.Unavailable("daemon stopped")
            override suspend fun key(sessionKey: String, keyName: String) =
                AgentVirtualScreenOutcome.Unavailable("daemon stopped")
            override suspend fun close(sessionKey: String) = AgentVirtualScreenOutcome.Done("closed")
        }
        val tool = AgentVirtualScreenTool(
            port = unavailablePort,
            taskPolicyForRun = { virtualPolicy },
            mainScreenReady = { true },
            onSurfaceMismatch = { runId, requestedSurface, _, canOfferSwitch ->
                callbackPayload = Triple(runId, requestedSurface, canOfferSwitch)
            }
        )
        val ctx = toolContext()
        val result = tool.execute(
            toolCommand(AgentVirtualScreenTool.DESCRIPTOR, """{"action":"status"}"""),
            ctx
        )
        assertEquals("EXECUTION_SURFACE_MISMATCH", result.errorCode)
        assertEquals("TAKEOVER_REQUIRED", resultData(result).getString("guiOutcome"))
        assertEquals(Triple(ctx.runId, "virtual_screen", true), callbackPayload)
    }

}
