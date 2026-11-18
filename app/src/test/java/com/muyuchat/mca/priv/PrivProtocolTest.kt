package com.muyuchat.mca.priv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * 内置特权通道的线协议契约。
 *
 * 这些断言对应服务端 `priv-server/src/PrivServer.java` 的真实行为：
 * 任何改动只要破坏「谁被允许执行」「参数怎么转义」「响应怎么解析」「谁证明自己是谁」，这里就先红。
 */
class PrivProtocolTest {

    @Test
    fun `exec accepts only allowlisted commands`() {
        assertNull("空 argv 必须拒绝", PrivProtocol.execLine(emptyList()))
        assertNull("不在白名单的命令必须拒绝", PrivProtocol.execLine(listOf("ls", "-l", "/")))
        assertNull("带控制字符的参数必须拒绝", PrivProtocol.execLine(listOf("input", "tap\n1")))
        assertTrue(PrivProtocol.execLine(listOf("input", "keyevent", "KEYCODE_WAKEUP"))!!.startsWith("EXEC "))
    }

    @Test
    fun `exec payload is a base64 json array the server can parse`() {
        val line = PrivProtocol.execLine(listOf("input", "tap", "12", "34"))!!
        val json = String(Base64.getDecoder().decode(line.removePrefix("EXEC ")), Charsets.UTF_8)
        assertEquals("""["input","tap","12","34"]""", json)
    }

    @Test
    fun `json escaping covers quotes backslashes and newlines`() {
        val json = PrivProtocol.jsonArray(listOf("""a"b""", "c\\d", "e\nf", "g\th"))
        assertEquals("""["a\"b","c\\d","e\nf","g\th"]""", json)
    }

    @Test
    fun `reply parsing distinguishes ok err and garbage`() {
        assertEquals(PrivProtocol.Reply.Ok(""), PrivProtocol.parseReply("OK"))
        assertEquals(PrivProtocol.Reply.Ok("authenticated"), PrivProtocol.parseReply("OK authenticated"))
        assertEquals(PrivProtocol.Reply.Err("auth-failed"), PrivProtocol.parseReply("ERR auth-failed"))
        assertEquals(PrivProtocol.Reply.Err("malformed-reply"), PrivProtocol.parseReply("<<<>>>"))
    }

    @Test
    fun `decode exec reads code and streams`() {
        val payloadJson = """{"code":0,"stdout":"uid=2000(shell)\n","stderr":""}"""
        val payload = Base64.getEncoder().encodeToString(payloadJson.toByteArray(Charsets.UTF_8))
        val decoded = PrivProtocol.decodeExec(payload)!!
        assertEquals(0, decoded.code)
        assertEquals("uid=2000(shell)\n", decoded.stdout)
        assertEquals("", decoded.stderr)
    }

    @Test
    fun `decode exec rejects truncated or missing fields`() {
        assertNull(PrivProtocol.decodeExec("not-base64!!"))
        val missing = Base64.getEncoder().encodeToString("""{"code":0}""".toByteArray())
        assertNull("缺字段必须当作失败", PrivProtocol.decodeExec(missing))
    }

    @Test
    fun `token is 32 hex chars and unique per call`() {
        val a = PrivProtocol.newToken()
        val b = PrivProtocol.newToken()
        assertEquals(32, a.length)
        assertTrue(a.all { it in "0123456789abcdef" })
        assertTrue("两次生成不应相同", a != b)
    }

    @Test
    fun `start script launches the server as shell with both secrets from files`() {
        val script = PrivProtocol.startScript(
            jarPath = "/sdcard/Android/data/com.muyuchat.mca/files/priv/mca-priv.jar",
            tokenPath = "/sdcard/Android/data/com.muyuchat.mca/files/priv/token",
            proofPath = "/sdcard/Android/data/com.muyuchat.mca/files/priv/proof"
        )
        assertTrue(script.startsWith("#!/system/bin/sh"))
        assertTrue(script.contains("app_process -Djava.class.path="))
        assertTrue(script.contains("com.muyuchat.mca.priv.PrivServer"))
        assertTrue(script.contains("--port ${PrivProtocol.PORT}"))
        assertTrue("token 必须从文件读，不能写死在脚本里", script.contains("TOKEN=$(cat "))
        assertTrue("proof 也必须从文件读", script.contains("PROOF=$(cat "))
        assertTrue(script.contains("--proof"))
    }

    @Test
    fun `authentic server check rejects impostors`() {
        val proof = "a".repeat(32)
        assertTrue(PrivProtocol.isAuthenticServer("OK $proof", proof))
        assertFalse("错误证明必须被拒", PrivProtocol.isAuthenticServer("OK " + "b".repeat(32), proof))
        assertFalse("长度不对必须被拒", PrivProtocol.isAuthenticServer("OK abc", proof))
        assertFalse("没有 OK 前缀必须被拒", PrivProtocol.isAuthenticServer(proof, proof))
        assertFalse("空证明一律拒绝", PrivProtocol.isAuthenticServer("OK ", ""))
    }
}