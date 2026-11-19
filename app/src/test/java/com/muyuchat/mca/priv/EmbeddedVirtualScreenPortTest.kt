package com.muyuchat.mca.priv

import com.muyuchat.mca.agent.tools.AgentVirtualScreenOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * 内置通道虚拟屏端口的协议契约：命令格式、响应映射、失败分支。
 * 用假通道，不碰 socket，也不碰 Android。
 */
class EmbeddedVirtualScreenPortTest {

    private class FakeChannel(private val replies: MutableList<String>) : PrivCommandChannel {
        val sent = mutableListOf<String>()
        override suspend fun command(line: String): PrivProtocol.Reply {
            sent += line
            val next = if (replies.isEmpty()) "ERR no-reply" else replies.removeAt(0)
            return PrivProtocol.parseReply(next)
        }
    }

    private fun okJpeg(bytes: ByteArray = byteArrayOf(1, 2, 3)): String =
        "OK " + Base64.getEncoder().encodeToString(bytes)

    private fun execOk(): String = "OK " + Base64.getEncoder().encodeToString(
        """{"code":0,"stdout":"","stderr":""}""".toByteArray()
    )

    @Test
    fun `open creates display then launches package`() = runBlocking {
        val fake = FakeChannel(mutableListOf("OK 20", "OK 0 com.android.settings"))
        val port = EmbeddedVirtualScreenPort(fake, encodeImage = { null })

        val outcome = port.open("run-1", "com.android.settings", null, null, null, null)

        assertTrue(outcome is AgentVirtualScreenOutcome.Opened)
        assertEquals(20, (outcome as AgentVirtualScreenOutcome.Opened).displayId)
        assertEquals(listOf("VCREATE 720 1280 320", "VSTART 20 com.android.settings"), fake.sent)
    }

    @Test
    fun `landscape orientation swaps the default geometry`() = runBlocking {
        val fake = FakeChannel(mutableListOf("OK 7", "OK 0 com.android.settings"))
        EmbeddedVirtualScreenPort(fake, encodeImage = { null })
            .open("run-1", "com.android.settings", null, null, null, "LANDSCAPE")
        assertEquals("VCREATE 1280 720 320", fake.sent.first())
    }

    @Test
    fun `create failure is reported not swallowed`() = runBlocking {
        val fake = FakeChannel(mutableListOf("ERR create-rejected"))
        val outcome = EmbeddedVirtualScreenPort(fake, encodeImage = { null })
            .open("run-1", null, null, null, null, null)
        assertTrue(outcome is AgentVirtualScreenOutcome.Failed)
        assertEquals("DISPLAY_CREATE_FAILED", (outcome as AgentVirtualScreenOutcome.Failed).code)
    }

    @Test
    fun `launch failure keeps the am exit code`() = runBlocking {
        val fake = FakeChannel(mutableListOf("OK 9", "OK 1 com.android.settings"))
        val outcome = EmbeddedVirtualScreenPort(fake, encodeImage = { null })
            .open("run-1", "com.android.settings", null, null, null, null)
        assertTrue(outcome is AgentVirtualScreenOutcome.Failed)
        assertEquals("LAUNCH_FAILED", (outcome as AgentVirtualScreenOutcome.Failed).code)
        assertTrue(outcome.message.contains("退出码 1"))
    }

    @Test
    fun `see returns the encoded frame from VFRAME`() = runBlocking {
        val fake = FakeChannel(mutableListOf("OK 5", "OK 0 com.android.settings", okJpeg()))
        val port = EmbeddedVirtualScreenPort(fake, encodeImage = { "data:image/jpeg;base64,AAA" })
        port.open("run-1", "com.android.settings", null, null, null, null)
        val seen = port.see("run-1", waitMs = 0)
        assertTrue(seen is AgentVirtualScreenOutcome.Seen)
        assertEquals("data:image/jpeg;base64,AAA", (seen as AgentVirtualScreenOutcome.Seen).imageDataUrl)
        assertTrue(fake.sent.last().startsWith("VFRAME 5 80"))
    }

    @Test
    fun `tap goes through EXEC with input -d and the display id`() = runBlocking {
        val fake = FakeChannel(mutableListOf("OK 5", "OK 0 com.android.settings", execOk()))
        val port = EmbeddedVirtualScreenPort(fake, encodeImage = { null })
        port.open("run-1", "com.android.settings", null, null, null, null)

        val outcome = port.tap("run-1", 12, 34)

        assertTrue(outcome is AgentVirtualScreenOutcome.Done)
        val execLine = fake.sent.last()
        assertTrue(execLine.startsWith("EXEC "))
        val argv = String(Base64.getDecoder().decode(execLine.removePrefix("EXEC ")))
        assertEquals("""["input","-d","5","tap","12","34"]""", argv)
    }

    @Test
    fun `injection non zero exit is a failure`() = runBlocking {
        val failed = "OK " + Base64.getEncoder().encodeToString(
            """{"code":3,"stdout":"","stderr":"bad argument"}""".toByteArray()
        )
        val fake = FakeChannel(mutableListOf("OK 5", "OK 0 com.android.settings", failed))
        val port = EmbeddedVirtualScreenPort(fake, encodeImage = { null })
        port.open("run-1", "com.android.settings", null, null, null, null)
        val outcome = port.tap("run-1", 1, 2)
        assertTrue(outcome is AgentVirtualScreenOutcome.Failed)
        assertTrue((outcome as AgentVirtualScreenOutcome.Failed).message.contains("退出码 3"))
    }

    @Test
    fun `operations without an open session are unavailable`() = runBlocking {
        val fake = FakeChannel(mutableListOf())
        val port = EmbeddedVirtualScreenPort(fake, encodeImage = { null })
        assertTrue(port.tap("nope", 1, 2) is AgentVirtualScreenOutcome.Unavailable)
        assertTrue(port.see("nope", 0) is AgentVirtualScreenOutcome.Unavailable)
        assertTrue(port.close("nope") is AgentVirtualScreenOutcome.Done)
    }

    @Test
    fun `close destroys only its own display`() = runBlocking {
        val fake = FakeChannel(mutableListOf("OK 5", "OK 0 pkg", "OK 6", "OK 0 pkg", "OK destroyed 5"))
        val port = EmbeddedVirtualScreenPort(fake, encodeImage = { null })
        port.open("a", "pkg", null, null, null, null)
        port.open("b", "pkg", null, null, null, null)
        val outcome = port.close("a")
        assertTrue(outcome is AgentVirtualScreenOutcome.Done)
        assertEquals("VDESTROY 5", fake.sent.last())
        assertTrue("b 的会话必须还在", port.status("b") is AgentVirtualScreenOutcome.Opened)
    }
}