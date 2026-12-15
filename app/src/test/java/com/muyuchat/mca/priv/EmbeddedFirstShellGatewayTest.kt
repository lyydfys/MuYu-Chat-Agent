package com.muyuchat.mca.priv

import com.muyuchat.mca.agent.tools.ShellDisplayGateway
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedFirstShellGatewayTest {

    private class FakeGateway(
        private val shellExit: Int = 0,
        private val alive: Boolean = true
    ) : ShellDisplayGateway {
        val shellCalls = mutableListOf<String>()
        var created = false
        var started = false
        var destroyed = -1
        override fun runShellCommand(command: String): Int {
            shellCalls += command
            return shellExit
        }
        override fun createDisplay(surface: Any, width: Int, height: Int, dpi: Int): Int {
            created = true; return 7
        }
        override fun startApp(displayId: Int, packageName: String, componentName: String): Int {
            started = true; return 0
        }
        override fun destroyDisplay(displayId: Int) { destroyed = displayId }
        override fun isAlive(): Boolean = alive
    }

    @Test
    fun `command goes through the embedded channel when it is available`() {
        val externalPrivilege = FakeGateway()
        val seen = mutableListOf<String>()
        val gateway = EmbeddedFirstShellGateway(
            externalPrivilege = externalPrivilege,
            embeddedAvailable = { true },
            embeddedRun = { cmd -> seen += cmd; 0 }
        )
        assertEquals(0, gateway.runShellCommand("input -d 3 tap 1 2"))
        assertEquals(listOf("input -d 3 tap 1 2"), seen)
        assertTrue("内置通道成功后不应再调用外部特权服务", externalPrivilege.shellCalls.isEmpty())
    }

    @Test
    fun `falls back to the external privileged service when the embedded channel fails`() {
        val externalPrivilege = FakeGateway(shellExit = 0)
        val gateway = EmbeddedFirstShellGateway(
            externalPrivilege = externalPrivilege,
            embeddedAvailable = { true },
            embeddedRun = { 1 }
        )
        assertEquals(0, gateway.runShellCommand("input -d 3 keyevent KEYCODE_BACK"))
        assertEquals(listOf("input -d 3 keyevent KEYCODE_BACK"), externalPrivilege.shellCalls)
    }

    @Test
    fun `skips the embedded channel entirely when it is unavailable`() {
        val externalPrivilege = FakeGateway()
        var embeddedCalled = false
        val gateway = EmbeddedFirstShellGateway(
            externalPrivilege = externalPrivilege,
            embeddedAvailable = { false },
            embeddedRun = { embeddedCalled = true; 0 }
        )
        gateway.runShellCommand("input -d 1 tap 5 6")
        assertTrue(!embeddedCalled)
        assertEquals(1, externalPrivilege.shellCalls.size)
    }

    @Test
    fun `display operations always stay on the external privileged service in M1`() {
        val externalPrivilege = FakeGateway()
        val gateway = EmbeddedFirstShellGateway(externalPrivilege, { true }, { 0 })
        assertEquals(7, gateway.createDisplay(Any(), 720, 1280, 320))
        assertTrue(externalPrivilege.created)
        assertEquals(0, gateway.startApp(7, "com.tencent.mm", ""))
        assertTrue(externalPrivilege.started)
        gateway.destroyDisplay(7)
        assertEquals(7, externalPrivilege.destroyed)
        assertTrue(gateway.isAlive())
    }
}
