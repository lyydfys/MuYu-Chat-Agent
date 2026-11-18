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

/** 控制器：落盘幂等、懒连接、掉线后下次重新连。全部用假 transport，不碰 socket。 */
class EmbeddedPrivilegeControllerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class ScriptedTransport(
        var replies: MutableList<String?>,
        var connectOk: Boolean = true
    ) : PrivTransport {
        var closed = false
        val sent = mutableListOf<String>()
        override fun request(line: String): String? {
            sent += line
            return if (replies.isEmpty()) null else replies.removeAt(0)
        }
        override fun close() { closed = true }
    }

    private fun controller(
        base: File,
        transports: MutableList<ScriptedTransport>,
        asset: ByteArray? = ByteArray(16) { 3 }
    ) = EmbeddedPrivilegeController(
        baseDir = base,
        assetBytes = { asset },
        transportFactory = { transports.removeAt(0) }
    )

    @Test
    fun `ensureStaged is idempotent and writes the three files`() {
        val base = temp.newFolder("files")
        val t = mutableListOf(ScriptedTransport(mutableListOf("OK pong")))
        val c = controller(base, t)
        val first = c.ensureStaged()!!
        val second = c.ensureStaged()!!
        assertEquals(first.jar.absolutePath, second.jar.absolutePath)
        assertEquals(first.token.readText(), second.token.readText())
        assertTrue(first.script.isFile)
    }

    @Test
    fun `missing asset reports NotStaged instead of pretending a start is pending`() {
        val base = temp.newFolder("files2")
        val t = mutableListOf<ScriptedTransport>()
        val c = controller(base, t, asset = null)
        assertEquals(PrivChannelState.NotStaged, c.refresh())
        assertNull(c.ensureStaged())
        val outcome = c.exec(listOf("id"))
        assertTrue(outcome is PrivExecOutcome.Unavailable)
        assertEquals("asset-missing", (outcome as PrivExecOutcome.Unavailable).reason)
    }

    @Test
    fun `refresh reaches Ready only when the channel answers`() {
        val base = temp.newFolder("files3")
        val t = mutableListOf(ScriptedTransport(mutableListOf("OK pong")))
        val c = controller(base, t)
        assertEquals(PrivChannelState.Ready, c.refresh())
    }

    @Test
    fun `refresh reports AwaitingStart and drops the dead connection`() {
        val base = temp.newFolder("files4")
        val dead = ScriptedTransport(mutableListOf<String?>(null))
        val c = controller(base, mutableListOf(dead))
        val state = c.refresh()
        assertTrue(state is PrivChannelState.AwaitingStart)
        assertTrue("连不上必须关闭连接，避免泄漏", dead.closed)
    }

    @Test
    fun `exec reconnects on the next call after the channel disappears`() {
        val base = temp.newFolder("files5")
        val payload = Base64.getEncoder().encodeToString("""{"code":0,"stdout":"ok","stderr":""}""".toByteArray())
        val first = ScriptedTransport(mutableListOf("OK pong", "OK $payload"))
        // 第二次 exec 时第一条连接已断：新的 transport 正常应答
        val second = ScriptedTransport(mutableListOf("OK pong", "OK $payload"))
        val c = controller(base, mutableListOf(first, second))

        val a = c.exec(listOf("echo", "hi"))
        assertTrue(a is PrivExecOutcome.Ok)

        val b = c.exec(listOf("echo", "hi"))
        assertTrue("掉线后应当重建连接再试", b is PrivExecOutcome.Ok)
        // 第一条连接：PING + EXEC（第一次调用），再加第二次调用时的一次探活 PING。
        assertEquals(listOf("PING", "EXEC", "PING").size, first.sent.size)
        assertTrue("第一次连接被用掉三次", first.sent[0] == "PING" && first.sent[1].startsWith("EXEC"))
        // 第二条连接：重连后的 PING + EXEC。
        assertEquals(2, second.sent.size)
    }


    @Test
    fun `concurrent exec does not open a second connection`() {
        val base = temp.newFolder("files-concurrent")
        val created = java.util.concurrent.atomic.AtomicInteger(0)
        val payload = java.util.Base64.getEncoder().encodeToString(
            """{"code":0,"stdout":"ok","stderr":""}""".toByteArray()
        )
        val controller = EmbeddedPrivilegeController(
            baseDir = base,
            assetBytes = { ByteArray(16) { 5 } },
            transportFactory = {
                created.incrementAndGet()
                object : PrivTransport {
                    override fun request(line: String): String? = when {
                        line == "PING" -> "OK pong"
                        line.startsWith("EXEC ") -> "OK $payload"
                        else -> null
                    }
                    override fun close() = Unit
                }
            }
        )

        val workers = 2
        val perWorker = 10
        val outcomes = java.util.Collections.synchronizedList(mutableListOf<PrivExecOutcome>())
        val threads = (0 until workers).map {
            Thread {
                repeat(perWorker) { outcomes += controller.exec(listOf("echo", "hi")) }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(10_000) }

        assertEquals("所有调用都应成功", workers * perWorker, outcomes.count { it is PrivExecOutcome.Ok })
        assertEquals("只应建立一条连接", 1, created.get())
    }

    @Test
    fun `startCommandScript exposes the staged script path`() {
        val base = temp.newFolder("files6")
        val c = controller(base, mutableListOf())
        val path = c.startCommandScript()!!
        assertTrue(path.endsWith("start.sh"))
        assertTrue(File(path).isFile)
        assertNotNull(path)
    }
}