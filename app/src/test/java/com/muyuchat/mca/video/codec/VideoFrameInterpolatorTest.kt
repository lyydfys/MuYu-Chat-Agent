package com.muyuchat.mca.video.codec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoFrameInterpolatorTest {

    @Test
    fun `frame count and timestep math match 1x 2x and 3x contracts`() {
        assertEquals(0, VideoFrameInterpolationMath.outputFrameCount(0, 2))
        assertEquals(1, VideoFrameInterpolationMath.outputFrameCount(1, 2))
        assertEquals(5, VideoFrameInterpolationMath.outputFrameCount(5, 1))
        assertEquals(9, VideoFrameInterpolationMath.outputFrameCount(5, 2))
        assertEquals(33, VideoFrameInterpolationMath.outputFrameCount(17, 2))
        assertEquals(49, VideoFrameInterpolationMath.outputFrameCount(17, 3))
        assertEquals(emptyList<Float>(), VideoFrameInterpolationMath.pairTimesteps(1))
        assertEquals(listOf(0.5f), VideoFrameInterpolationMath.pairTimesteps(2))
        assertEquals(2, VideoFrameInterpolationMath.pairTimesteps(3).size)
        assertEquals(1.0f / 3.0f, VideoFrameInterpolationMath.pairTimesteps(3)[0], 1e-6f)
        assertEquals(2.0f / 3.0f, VideoFrameInterpolationMath.pairTimesteps(3)[1], 1e-6f)
    }

    @Test
    fun `streaming interpolator emits exact ordered sequence and propagates failure`() {
        val emitted = mutableListOf<Int>()
        val calls = mutableListOf<Triple<Int, Int, Float>>()
        val cachedIds = mutableListOf<Pair<Long, Long>>()
        val fakeSynth = object : FramePairSynthesizer {
            override fun synthesize(
                frame0: ByteArray,
                frame1: ByteArray,
                width: Int,
                height: Int,
                timestep: Float,
                outRgb: ByteArray,
            ): Boolean {
                val a = frame0[0].toInt() and 0xff
                val b = frame1[0].toInt() and 0xff
                calls.add(Triple(a, b, timestep))
                outRgb[0] = ((a + b) / 2).toByte()
                return true
            }

            override fun synthesizeCached(
                frame0: ByteArray,
                frame1: ByteArray,
                width: Int,
                height: Int,
                timestep: Float,
                outRgb: ByteArray,
                frame0Id: Long,
                frame1Id: Long,
            ): Boolean {
                cachedIds.add(frame0Id to frame1Id)
                return synthesize(frame0, frame1, width, height, timestep, outRgb)
            }

            override fun close() = Unit
        }
        StreamingFrameInterpolator(
            width = 1,
            height = 1,
            factor = 2,
            synthesizer = fakeSynth,
            emitFrame = { frame ->
                emitted.add(frame[0].toInt() and 0xff)
                true
            },
        ).use { interp ->
            assertTrue(interp.push(byteArrayOf(0, 0, 0)))
            assertTrue(interp.push(byteArrayOf(20, 0, 0)))
            assertTrue(interp.push(byteArrayOf(40, 0, 0)))
            assertEquals(5, interp.emittedFrames)
            assertFalse(interp.synthesisFailed)
        }
        assertEquals(listOf(0, 10, 20, 30, 40), emitted)
        assertEquals(listOf(Triple(0, 20, 0.5f), Triple(20, 40, 0.5f)), calls)
        assertEquals(listOf(0L to 1L, 1L to 2L), cachedIds)

        val failingSynth = object : FramePairSynthesizer {
            override fun synthesize(
                frame0: ByteArray,
                frame1: ByteArray,
                width: Int,
                height: Int,
                timestep: Float,
                outRgb: ByteArray,
            ): Boolean = false

            override fun close() = Unit
        }
        StreamingFrameInterpolator(
            width = 1,
            height = 1,
            factor = 2,
            synthesizer = failingSynth,
            emitFrame = { true },
        ).use { interp ->
            assertTrue(interp.push(byteArrayOf(1, 1, 1)))
            assertFalse(interp.push(byteArrayOf(2, 2, 2)))
            assertTrue(interp.synthesisFailed)
        }
    }
}
