package com.muyuchat.mca.video.codec

import com.muyuchat.mca.video.model.Wan22Ti2v5bProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class VideoQualityUpgradeTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `mp4 encoder bitrate uses upgraded floors and scales cleanly for 2x upscaled video`() {
        val h264Mobile = VideoMp4Encoder.computeTargetBitrate(480, 832, 16, hevc = false)
        assertEquals(VideoMp4Encoder.H264_MIN_BITRATE_BPS, h264Mobile)
        assertTrue(h264Mobile >= 3_500_000)

        val h264Upscaled = VideoMp4Encoder.computeTargetBitrate(960, 1664, 24, hevc = false)
        assertTrue("2x upscaled 960x1664@24fps should exceed 10 Mbps", h264Upscaled > 10_000_000)
        assertTrue(h264Upscaled <= VideoMp4Encoder.H264_MAX_BITRATE_BPS)

        val hevcUpscaled = VideoMp4Encoder.computeTargetBitrate(960, 1664, 24, hevc = true)
        assertTrue("HEVC bitrate should be more compact than H.264", hevcUpscaled < h264Upscaled)
        assertTrue(hevcUpscaled >= VideoMp4Encoder.HEVC_MIN_BITRATE_BPS)
    }

    @Test
    fun `post enhancer damps sudden brightness flicker within safe gain bounds`() {
        val w = 8
        val h = 8
        val enhancer = VideoFramePostEnhancer(width = w, height = h, deflickerEnabled = true, sharpenEnabled = false)

        val frame1 = solidRgb(w, h, 100)
        val gain1 = enhancer.processInPlace(frame1)
        assertEquals(1.0, gain1, 1e-6)

        val spikeFrame = solidRgb(w, h, 140)
        val gain2 = enhancer.processInPlace(spikeFrame)
        assertTrue("flicker spike should be attenuated (gain < 1.0), got $gain2", gain2 < 1.0)
        assertTrue("gain must respect minGain clamp", gain2 >= 0.94 - 1e-6)
        assertTrue("pixel luminance should move toward smoothed baseline", (spikeFrame[0].toInt() and 0xff) < 140)
    }

    @Test
    fun `adaptive unsharp mask preserves flat regions and sharpens crisp edges`() {
        val w = 5
        val h = 5
        val enhancer = VideoFramePostEnhancer(width = w, height = h, deflickerEnabled = false, sharpenEnabled = true)

        val flat = solidRgb(w, h, 80)
        enhancer.processInPlace(flat)
        assertEquals(80, flat[(2 * w + 2) * 3].toInt() and 0xff)

        val edge = solidRgb(w, h, 60)
        val centerIdx = (2 * w + 2) * 3
        edge[centerIdx] = 180.toByte()
        edge[centerIdx + 1] = 180.toByte()
        edge[centerIdx + 2] = 180.toByte()
        enhancer.processInPlace(edge)
        assertTrue(
            "high-contrast center pixel should be boosted above 180",
            (edge[centerIdx].toInt() and 0xff) > 180,
        )
    }

    @Test
    fun `wan22 manifest resolver selects Q4_K_M when requested and falls back cleanly when missing on disk`() {
        assertEquals(Wan22Ti2v5bProfiles.Q4_0_Q4_K_M, Wan22Ti2v5bProfiles.resolveManifest(null))
        assertEquals(Wan22Ti2v5bProfiles.Q4_0_Q4_K_M, Wan22Ti2v5bProfiles.resolveManifest("q4_0"))
        assertEquals(Wan22Ti2v5bProfiles.Q4_K_M_Q4_K_M, Wan22Ti2v5bProfiles.resolveManifest("q4_k_m"))

        val emptyRoot = temporary.newFolder("wan_empty")
        assertEquals(
            "missing Q4_K_M file on disk must safely fall back to Q4_0_Q4_K_M",
            Wan22Ti2v5bProfiles.Q4_0_Q4_K_M,
            Wan22Ti2v5bProfiles.resolveManifest("q4_k_m", emptyRoot),
        )
    }

    @Test
    fun `upscaler and face restorer resolvers return null cleanly when models are absent`() {
        val root = temporary.newFolder("wan_no_extras")
        assertNull(VideoFrameUpscaler.resolveX2PlusFile(root))
        assertNull(VideoFrameUpscaler.resolveFaceRestoreFiles(root))
        assertNotNull(root)
    }

    private fun solidRgb(width: Int, height: Int, value: Int): ByteArray =
        ByteArray(width * height * 3) { value.toByte() }
}
