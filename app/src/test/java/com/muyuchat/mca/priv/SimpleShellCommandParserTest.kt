package com.muyuchat.mca.priv

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleShellCommandParserTest {

    @Test
    fun `splits plain commands into argv`() {
        assertEquals(listOf("input", "-d", "3", "tap", "12", "34"),
            SimpleShellCommandParser.split("input -d 3 tap 12 34"))
        assertEquals(listOf("screencap", "-p", "/data/local/tmp/a.png"),
            SimpleShellCommandParser.split("screencap -p /data/local/tmp/a.png"))
    }

    @Test
    fun `supports quoted arguments`() {
        assertEquals(listOf("input", "text", "hello world"),
            SimpleShellCommandParser.split("""input text "hello world""""))
        assertEquals(listOf("echo", "a b"),
            SimpleShellCommandParser.split("echo 'a b'"))
    }

    @Test
    fun `rejects shell metacharacters instead of falling back to sh -c`() {
        for (bad in listOf(
            "input tap 1 2 | cat",
            "id && rm -rf /",
            "echo hi > /sdcard/x",
            "input tap `whoami` 2",
            "echo \$HOME",
            "input tap 1 2; id",
            "ls *",
            "echo (1)"
        )) {
            assertNull("必须拒绝: $bad", SimpleShellCommandParser.split(bad))
        }
    }

    @Test
    fun `rejects unbalanced quotes and blank commands`() {
        assertNull(SimpleShellCommandParser.split("input text \"unterminated"))
        assertNull(SimpleShellCommandParser.split("input text 'x"))
        assertNull(SimpleShellCommandParser.split("   "))
        assertNull(SimpleShellCommandParser.split("input tap 1\n2"))
    }
}

class EmbeddedPrivShellTransportTest {

    private fun transport(run: suspend (List<String>) -> PrivExecOutcome) = EmbeddedPrivShellTransport(run)

    @Test
    fun `successful command maps to exit code and capped streams`() = runBlocking {
        val t = transport { argv ->
            assertEquals(listOf("screencap", "-p", "/tmp/a.png"), argv)
            PrivExecOutcome.Ok(0, "ok", "")
        }
        val out = t.run("screencap -p /tmp/a.png")
        assertTrue(out.ok)
        assertEquals(0, out.exitCode)
        assertEquals("ok", out.stdout)
        assertNull(out.failureReason)
    }

    @Test
    fun `long output is truncated and flagged`() = runBlocking {
        val t = EmbeddedPrivShellTransport(
            executeArgv = { PrivExecOutcome.Ok(0, "x".repeat(50), "y".repeat(50)) },
            stdoutLimit = 10,
            stderrLimit = 5
        )
        val out = t.run("id")
        assertEquals(10, out.stdout.length)
        assertEquals(5, out.stderr.length)
        assertTrue(out.stdoutTruncated)
        assertTrue(out.stderrTruncated)
    }

    @Test
    fun `unsupported syntax never reaches the channel`() = runBlocking {
        var called = false
        val t = transport { called = true; PrivExecOutcome.Ok(0, "", "") }
        val out = t.run("id | cat")
        assertEquals("UNSUPPORTED_SHELL_SYNTAX", out.failureReason)
        assertTrue("带元字符的命令不能下发", !called)
    }

    @Test
    fun `channel unavailable and rejection surface as failures`() = runBlocking {
        val unavailable = transport { PrivExecOutcome.Unavailable("channel-not-running") }
            .run("input keyevent KEYCODE_WAKEUP")
        assertEquals(-1, unavailable.exitCode)
        assertEquals("channel-not-running", unavailable.failureReason)

        val rejected = transport { PrivExecOutcome.Rejected("command-not-allowlisted") }
            .run("input keyevent KEYCODE_WAKEUP")
        assertEquals("command-not-allowlisted", rejected.failureReason)
    }
}