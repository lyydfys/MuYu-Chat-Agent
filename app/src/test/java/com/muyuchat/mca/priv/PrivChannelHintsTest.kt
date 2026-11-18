package com.muyuchat.mca.priv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivChannelHintsTest {

    @Test
    fun `ready asks for nothing`() {
        val hint = PrivChannelHints.of(PrivChannelState.Ready)
        assertEquals(PrivChannelHints.Action.NONE, hint.action)
        assertNull(hint.scriptPath)
        assertEquals("ready", hint.reasonCode)
    }

    @Test
    fun `awaiting start carries the script path`() {
        val hint = PrivChannelHints.of(PrivChannelState.AwaitingStart("/sdcard/x/priv/start.sh"))
        assertEquals(PrivChannelHints.Action.RUN_SCRIPT, hint.action)
        assertEquals("/sdcard/x/priv/start.sh", hint.scriptPath)
        assertEquals("awaiting-start", hint.reasonCode)
    }

    @Test
    fun `probing is neutral not an error`() {
        val hint = PrivChannelHints.of(PrivChannelState.Probing)
        assertEquals("还没探测过不能算错误", PrivChannelHints.Action.NONE, hint.action)
        assertEquals("probing", hint.reasonCode)
        assertNull(hint.scriptPath)
    }

    @Test
    fun `missing asset is a build problem not a user problem`() {
        val hint = PrivChannelHints.of(PrivChannelState.NotStaged)
        assertEquals(PrivChannelHints.Action.REPORT_ASSET_MISSING, hint.action)
        assertEquals("asset-missing", hint.reasonCode)
    }

    @Test
    fun `failure keeps the machine readable reason`() {
        assertEquals("auth-failed", PrivChannelHints.of(PrivChannelState.Failed("auth-failed")).reasonCode)
        assertEquals("unknown", PrivChannelHints.of(PrivChannelState.Failed("")).reasonCode)
    }

    @Test
    fun `satisfied is true when either implementation path works`() {
        assertTrue("Shizuku 已授权", PrivChannelHints.satisfied(PrivChannelState.AwaitingStart("/x"), true))
        assertTrue("内置通道已就绪", PrivChannelHints.satisfied(PrivChannelState.Ready, false))
        assertFalse(PrivChannelHints.satisfied(PrivChannelState.AwaitingStart("/x"), false))
        assertFalse(PrivChannelHints.satisfied(PrivChannelState.Failed("x"), false))
    }
}