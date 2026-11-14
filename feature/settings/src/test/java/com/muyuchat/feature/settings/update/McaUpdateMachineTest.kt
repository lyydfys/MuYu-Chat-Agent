package com.muyuchat.feature.settings.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ordering rules around an update. Each test pins a mistake that would be expensive in the field: installing something half-downloaded,
 * starting two downloads from two taps, or losing the progress display because an event arrived out of order.
 */
class McaUpdateMachineTest {

    private val manifest = McaUpdateManifest(
        versionCode = 120,
        versionName = "1.2.0",
        apkUrl = "https://example.com/mca.apk",
        sha256 = "a".repeat(64),
        sizeBytes = 1024
    )

    @Test
    fun `a newer manifest moves to available and an older one back to idle`() {
        val available = McaUpdateMachine.reduce(
            McaUpdateState.Idle,
            McaUpdateEvent.Checked(McaUpdateDecision.Available(manifest))
        )
        assertEquals(McaUpdateState.Available(manifest), available)

        val idle = McaUpdateMachine.reduce(
            available,
            McaUpdateEvent.Checked(McaUpdateDecision.UpToDate)
        )
        assertEquals(McaUpdateState.Idle, idle)
    }

    @Test
    fun `a refused manifest becomes a non retryable failure`() {
        val failed = McaUpdateMachine.reduce(
            McaUpdateState.Idle,
            McaUpdateEvent.Checked(McaUpdateDecision.Refused("apkUrl must be https"))
        )
        assertEquals(McaUpdateState.Failed("apkUrl must be https", retryable = false), failed)
    }

    @Test
    fun `nothing can be installed before the archive is downloaded and verified`() {
        assertFalse(McaUpdateMachine.canInstall(McaUpdateState.Idle))
        assertFalse(McaUpdateMachine.canInstall(McaUpdateState.Available(manifest)))
        assertFalse(McaUpdateMachine.canInstall(McaUpdateState.Downloading(manifest, 10)))
        assertFalse(McaUpdateMachine.canInstall(McaUpdateState.Failed("x", true)))
        assertTrue(McaUpdateMachine.canInstall(McaUpdateState.Ready(manifest, "/tmp/mca.apk")))
    }

    @Test
    fun `a second download tap is ignored while one is running`() {
        val downloading = McaUpdateMachine.reduce(
            McaUpdateState.Available(manifest),
            McaUpdateEvent.DownloadStarted
        )
        assertTrue(downloading is McaUpdateState.Downloading)

        val again = McaUpdateMachine.reduce(downloading, McaUpdateEvent.DownloadStarted)
        assertSame(downloading, again)

        val withProgress = McaUpdateMachine.reduce(downloading, McaUpdateEvent.Progress(512))
        assertEquals(512L, (withProgress as McaUpdateState.Downloading).bytesSoFar)

        val secondStart = McaUpdateMachine.reduce(withProgress, McaUpdateEvent.DownloadStarted)
        assertSame(withProgress, secondStart)
        assertEquals(512L, (secondStart as McaUpdateState.Downloading).bytesSoFar)
    }

    @Test
    fun `progress never runs backwards`() {
        val downloading = McaUpdateMachine.reduce(
            McaUpdateState.Available(manifest),
            McaUpdateEvent.DownloadStarted
        )
        val high = McaUpdateMachine.reduce(downloading, McaUpdateEvent.Progress(800))
        val low = McaUpdateMachine.reduce(high, McaUpdateEvent.Progress(100))
        assertEquals(800L, (low as McaUpdateState.Downloading).bytesSoFar)
    }

    @Test
    fun `progress before a download starts does not invent a state`() {
        val idle = McaUpdateState.Idle
        assertSame(idle, McaUpdateMachine.reduce(idle, McaUpdateEvent.Progress(10)))
    }

    @Test
    fun `a downloaded signal only counts while downloading`() {
        val ready = McaUpdateMachine.reduce(
            McaUpdateState.Downloading(manifest, 1024),
            McaUpdateEvent.Downloaded("/tmp/mca.apk")
        )
        assertEquals(McaUpdateState.Ready(manifest, "/tmp/mca.apk"), ready)

        // A stray "downloaded" for a state that is not downloading must not produce an installable state.
        assertSame(idleState, McaUpdateMachine.reduce(idleState, McaUpdateEvent.Downloaded("/tmp/x.apk")))
    }

    private val idleState = McaUpdateState.Idle

    @Test
    fun `a failure after the archive is ready does not undo readiness`() {
        val ready = McaUpdateState.Ready(manifest, "/tmp/mca.apk")
        assertSame(ready, McaUpdateMachine.reduce(ready, McaUpdateEvent.Failed("late error", true)))
    }

    @Test
    fun `reset clears any state`() {
        val ready = McaUpdateState.Ready(manifest, "/tmp/mca.apk")
        assertEquals(McaUpdateState.Idle, McaUpdateMachine.reduce(ready, McaUpdateEvent.Reset))
    }
}
