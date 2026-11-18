package com.muyuchat.mca.priv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

/** 落盘 + 状态机 + 命令结果映射。socket 由假 transport 代替。 */
class EmbeddedPrivChannelTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class FakeTransport(private val replies: MutableList<String?>) : PrivTransport {
        val sent = mutableListOf<String>()
        override fun request(line: String): String? {
            sent += line
            return if (replies.isEmpty()) null else replies.removeAt(0)
        }
        override fun close() = Unit
    }

    @Test
    fun `staging writes jar token and start script`() {
        val base = temp.newFolder("files")
        val jar = ByteArray(64) { 7 }
        val layout = PrivServerStaging.stage(base, jar)
        assertTrue(layout.jar.isFile)
        assertEquals(64L, layout.jar.length())
        assertEquals(32, layout.token.readText().trim().length)
        assertEquals("必须同时落一个服务端证明文件", 32, layout.proof.readText().trim().length)
        val script = layout.script.readText()
        assertTrue(script.contains("app_process"))
        assertTrue(script.contains(layout.jar.absolutePath))
        assertTrue(PrivServerStaging.isStaged(layout))
    }

    @Test
    fun `staging keeps an existing valid token instead of rotating it`() {
        val base = temp.newFolder("files2")
        val first = PrivServerStaging.stage(base, ByteArray(8) { 1 })
        val token = first.token.readText()
        val second = PrivServerStaging.stage(base, ByteArray(8) { 1 })
        assertEquals("重复 stage 不能换掉正在使用的 token", token, second.token.readText())
        assertEquals("proof 也必须稳定", first.proof.readText(), second.proof.readText())
    }

    @Test
    fun `staging replaces the jar when its content changes`() {
        val base = temp.newFolder("files3")
        PrivServerStaging.stage(base, ByteArray(8) { 1 })
        val second = PrivServerStaging.stage(base, ByteArray(8) { 2 })
        assertEquals(2.toByte(), second.jar.readBytes().first())
    }

    @Test
    fun `status separates not staged awaiting start ready and failed`() {
        val t = FakeTransport(mutableListOf("OK pong"))
        val channel = EmbeddedPrivChannel(t)

        assertEquals(PrivChannelState.NotStaged, channel.status(false, "/x/start.sh", null))

        val waiting = EmbeddedPrivChannel(FakeTransport(mutableListOf(null)))
            .status(true, "/x/start.sh", "token")
        assertTrue("连不上必须是 AwaitingStart，不是失败", waiting is PrivChannelState.AwaitingStart)

        assertEquals(PrivChannelState.Ready, channel.status(true, "/x/start.sh", "token"))

        val failed = EmbeddedPrivChannel(FakeTransport(mutableListOf("ERR auth-failed")))
            .status(true, "/x/start.sh", "token")
        assertEquals(PrivChannelState.Failed("auth-failed"), failed)
    }

    @Test
    fun `exec maps server responses to outcomes`() {
        val payload = Base64.getEncoder().encodeToString(
            """{"code":0,"stdout":"hi\n","stderr":""}""".toByteArray()
        )
        val ok = EmbeddedPrivChannel(FakeTransport(mutableListOf("OK $payload")))
            .exec(listOf("echo", "hi"))
        assertTrue(ok is PrivExecOutcome.Ok)
        assertEquals("hi\n", (ok as PrivExecOutcome.Ok).stdout)

        val notRunning = EmbeddedPrivChannel(FakeTransport(mutableListOf(null)))
            .exec(listOf("echo", "hi"))
        assertTrue(notRunning is PrivExecOutcome.Unavailable)

        val rejected = EmbeddedPrivChannel(FakeTransport(mutableListOf("ERR command-not-allowed:ls")))
            .exec(listOf("input", "tap", "1", "2"))
        assertTrue(rejected is PrivExecOutcome.Rejected)

        val allowlist = EmbeddedPrivChannel(FakeTransport(mutableListOf("OK")))
            .exec(listOf("ls", "/"))
        assertTrue("客户端也必须先拦白名单，不能只靠服务端", allowlist is PrivExecOutcome.Rejected)

        val malformed = EmbeddedPrivChannel(FakeTransport(mutableListOf("OK bm90LWpzb24=")))
            .exec(listOf("echo", "x"))
        assertTrue(malformed is PrivExecOutcome.Unavailable)
    }

    @Test
    fun `exec sends the auth style exec line and nothing else`() {
        val t = FakeTransport(mutableListOf("OK " + Base64.getEncoder().encodeToString(
            """{"code":0,"stdout":"","stderr":""}""".toByteArray()
        )))
        EmbeddedPrivChannel(t).exec(listOf("input", "keyevent", "KEYCODE_WAKEUP"))
        assertEquals(1, t.sent.size)
        assertTrue(t.sent.single().startsWith("EXEC "))
        val json = String(Base64.getDecoder().decode(t.sent.single().removePrefix("EXEC ")))
        assertEquals("""["input","keyevent","KEYCODE_WAKEUP"]""", json)
    }
}