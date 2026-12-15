package com.muyuchat.mca.priv

import com.muyuchat.mca.agent.tools.AgentVirtualScreenOutcome
import com.muyuchat.mca.agent.tools.AgentVirtualScreenPort
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivVirtualScreenRouterTest {

    private class FakePort(
        val name: String,
        private val openOutcome: AgentVirtualScreenOutcome
    ) : AgentVirtualScreenPort {
        val calls = mutableListOf<String>()
        override suspend fun status(sessionKey: String): AgentVirtualScreenOutcome {
            calls += "status"; return AgentVirtualScreenOutcome.Done("ok")
        }
        override suspend fun open(
            sessionKey: String, packageName: String?, width: Int?, height: Int?, dpi: Int?, orientation: String?
        ): AgentVirtualScreenOutcome {
            calls += "open"; return openOutcome
        }
        override suspend fun see(sessionKey: String, waitMs: Long): AgentVirtualScreenOutcome {
            calls += "see"; return AgentVirtualScreenOutcome.Done(name)
        }
        override suspend fun tap(sessionKey: String, x: Int, y: Int): AgentVirtualScreenOutcome {
            calls += "tap"; return AgentVirtualScreenOutcome.Done(name)
        }
        override suspend fun swipe(
            sessionKey: String, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int
        ): AgentVirtualScreenOutcome {
            calls += "swipe"; return AgentVirtualScreenOutcome.Done(name)
        }
        override suspend fun key(sessionKey: String, keyName: String): AgentVirtualScreenOutcome {
            calls += "key"; return AgentVirtualScreenOutcome.Done(name)
        }
        override suspend fun close(sessionKey: String): AgentVirtualScreenOutcome {
            calls += "close"; return AgentVirtualScreenOutcome.Done(name)
        }
    }

    private val opened = AgentVirtualScreenOutcome.Opened(
        displayId = 1, widthPx = 720, heightPx = 1280, launched = null, hostsTasks = true
    )
    private val unavailable = AgentVirtualScreenOutcome.Unavailable("no channel")

    @Test
    fun `embedded is used when it can open`() = runBlocking {
        val embedded = FakePort("embedded", opened)
        val externalPrivilege = FakePort("external-privilege", opened)
        val router = PrivVirtualScreenRouter(embedded, externalPrivilege)

        val outcome = router.open("run-1", null, null, null, null, null)
        assertTrue(outcome is AgentVirtualScreenOutcome.Opened)
        assertEquals(listOf("open"), embedded.calls)
        assertTrue("后备不应被调用", externalPrivilege.calls.isEmpty())

        router.tap("run-1", 1, 2)
        assertEquals("tap 必须回到同一条路径", listOf("open", "tap"), embedded.calls)
        assertTrue(externalPrivilege.calls.isEmpty())
    }

    @Test
    fun `both channels unavailable reports the embedded reason first`() = runBlocking {
        // 真机教训：只回后备通道（外部特权服务）的原因，会让人以为问题在外部特权服务，
        // 而真正该做的是启动 App 内置通道。
        val embedded = FakePort(
            "embedded",
            AgentVirtualScreenOutcome.Unavailable("内置通道未启动：在「Agent 配置」里执行一次启动命令")
        )
        val externalPrivilege = FakePort(
            "external-privilege",
            AgentVirtualScreenOutcome.Unavailable("外部特权服务未运行或未授权")
        )
        val router = PrivVirtualScreenRouter(embedded, externalPrivilege)

        val outcome = router.open("run-1", null, null, null, null, null)
        assertTrue(outcome is AgentVirtualScreenOutcome.Unavailable)
        outcome as AgentVirtualScreenOutcome.Unavailable
        assertTrue("内置原因必须在前：${outcome.reason}", outcome.reason.startsWith("内置通道未启动"))
        assertTrue("后备原因也必须出现：${outcome.reason}", outcome.reason.contains("外部特权服务"))
    }

    @Test
    fun `falls back to the external privileged service only when embedded is unavailable`() = runBlocking {
        val embedded = FakePort("embedded", unavailable)
        val externalPrivilege = FakePort("external-privilege", opened)
        val router = PrivVirtualScreenRouter(embedded, externalPrivilege)

        val outcome = router.open("run-1", null, null, null, null, null)
        assertTrue(outcome is AgentVirtualScreenOutcome.Opened)
        assertEquals(listOf("open"), externalPrivilege.calls)

        router.see("run-1", 0)
        assertEquals("后续动作落在外部特权服务", listOf("open", "see"), externalPrivilege.calls)
        assertTrue(embedded.calls.size == 1)
    }

    @Test
    fun `failed open does not silently switch backends`() = runBlocking {
        val failed = AgentVirtualScreenOutcome.Failed("DISPLAY_CREATE_FAILED", "boom")
        val embedded = FakePort("embedded", failed)
        val externalPrivilege = FakePort("external-privilege", opened)
        val router = PrivVirtualScreenRouter(embedded, externalPrivilege)

        val outcome = router.open("run-1", null, null, null, null, null)
        assertTrue("Failed 必须原样返回，不能当成不可用", outcome is AgentVirtualScreenOutcome.Failed)
        assertTrue("这时候不该去试后备", externalPrivilege.calls.isEmpty())
    }

    @Test
    fun `actions without an open session report both options`() = runBlocking {
        val router = PrivVirtualScreenRouter(FakePort("e", opened), FakePort("s", opened))
        val outcome = router.tap("nope", 1, 2)
        assertTrue(outcome is AgentVirtualScreenOutcome.Unavailable)
        val message = (outcome as AgentVirtualScreenOutcome.Unavailable).reason
        assertTrue(message.contains("外部特权服务"))
        assertTrue(message.contains("内置"))
    }

    @Test
    fun `close removes the session mapping`() = runBlocking {
        val embedded = FakePort("embedded", opened)
        val router = PrivVirtualScreenRouter(embedded, FakePort("external-privilege", opened))
        router.open("run-1", null, null, null, null, null)
        assertTrue(router.close("run-1") is AgentVirtualScreenOutcome.Done)
        assertEquals(listOf("open", "close"), embedded.calls)
        assertTrue("关掉之后动作不能再命中这条路径", router.tap("run-1", 1, 2) is AgentVirtualScreenOutcome.Unavailable)
    }
}
