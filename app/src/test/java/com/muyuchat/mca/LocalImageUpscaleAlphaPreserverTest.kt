package com.muyuchat.mca

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocalImageUpscaleAlphaPreserverTest {

    @Test
    fun `opaque image returns null alpha plane with zero extra work`() {
        val pixels = IntArray(4) { i ->
            (0xFF shl 24) or ((i * 40) shl 16) or (0x80 shl 8) or 0x20
        }
        val extracted = LocalImageUpscaleAlphaPreserver.extractAlphaPlaneFromArgbPixels(
            argbPixels = pixels,
            width = 2,
            height = 2
        )
        assertNull(extracted)
    }

    @Test
    fun `transparent rgba image preserves exact scaled alpha gradients`() {
        val srcPixels = intArrayOf(
            0x00102030, // alpha 0
            0x80405060.toInt(), // alpha 128
            0xFF708090.toInt(), // alpha 255
            0x40A0B0C0  // alpha 64
        )
        val extracted = LocalImageUpscaleAlphaPreserver.extractAlphaPlaneFromArgbPixels(
            argbPixels = srcPixels,
            width = 2,
            height = 2
        )
        assertNotNull(extracted)
        val plane = requireNotNull(extracted)
        assertArrayEquals(
            byteArrayOf(0x00, 0x80.toByte(), 0xFF.toByte(), 0x40),
            plane.alphaBytes
        )

        val scaledAlpha = LocalImageUpscaleAlphaPreserver.bilinearScaleAlphaPlane(
            srcAlpha = plane.alphaBytes,
            srcW = 2,
            srcH = 2,
            dstW = 4,
            dstH = 4
        )
        assertEquals(16, scaledAlpha.size)
        // Corner pixels map directly to source corners
        assertEquals(0, scaledAlpha[0].toInt() and 0xFF)
        assertEquals(128, scaledAlpha[3].toInt() and 0xFF)
        assertEquals(255, scaledAlpha[12].toInt() and 0xFF)
        assertEquals(64, scaledAlpha[15].toInt() and 0xFF)

        val rgbUpscaled = IntArray(16) { 0xFF112233.toInt() }
        val merged = LocalImageUpscaleAlphaPreserver.mergeRgbAndAlphaPixels(rgbUpscaled, scaledAlpha)
        assertEquals(0x00112233, merged[0])
        assertEquals(0x80112233.toInt(), merged[3])
        assertEquals(0xFF112233.toInt(), merged[12])
        assertEquals(0x40112233, merged[15])
    }
}
