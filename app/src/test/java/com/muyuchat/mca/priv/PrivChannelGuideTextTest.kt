package com.muyuchat.mca.priv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivChannelGuideTextTest {

    @Test
    fun `canonical path matches what staging writes`() {
        assertEquals(
            "/sdcard/Android/data/com.muyuchat.mca/files/priv/start.sh",
            PrivChannelGuideText.canonicalScriptPath("com.muyuchat.mca")
        )
    }

    @Test
    fun `adb command is one line the user can paste`() {
        assertEquals(
            "adb shell sh /sdcard/Android/data/com.muyuchat.mca/files/priv/start.sh",
            PrivChannelGuideText.adbCommandForPackage("com.muyuchat.mca")
        )
    }

    @Test
    fun `commandFor prefers the real staged path but never an unreachable one`() {
        val real = "/sdcard/Android/data/com.muyuchat.mca/files/priv/start.sh"
        assertEquals(PrivChannelGuideText.adbCommand(real),
            PrivChannelGuideText.commandFor(real, "com.muyuchat.mca"))

        // 内部目录 shell 读不到：退回规范路径，而不是印一条执行不了的文件
        val internal = "/data/user/0/com.muyuchat.mca/files/priv/start.sh"
        assertEquals(PrivChannelGuideText.adbCommandForPackage("com.muyuchat.mca"),
            PrivChannelGuideText.commandFor(internal, "com.muyuchat.mca"))

        assertEquals(PrivChannelGuideText.adbCommandForPackage("com.muyuchat.mca"),
            PrivChannelGuideText.commandFor(null, "com.muyuchat.mca"))
    }

    @Test
    fun `only external paths are shown to users`() {
        assertTrue(PrivChannelGuideText.isUserRunnable(
            "/sdcard/Android/data/com.muyuchat.mca/files/priv/start.sh"))
        assertFalse("内部目录的脚本 shell 读不到，不能给用户",
            PrivChannelGuideText.isUserRunnable("/data/user/0/com.muyuchat.mca/files/priv/start.sh"))
        assertFalse(PrivChannelGuideText.isUserRunnable("/sdcard/x/priv/start"))
    }
}