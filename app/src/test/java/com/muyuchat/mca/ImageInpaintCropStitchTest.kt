package com.muyuchat.mca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageInpaintCropStitchTest {

    @Test
    fun returnsNullForEmptyMaskOrFullFrameMask() {
        val emptyMask = ByteArray(256 * 256)
        assertNull(
            ImageInpaintCropStitch.computeCropRegionFromMaskBytes(
                sourceWidth = 256,
                sourceHeight = 256,
                maskGrayscale = emptyMask,
                targetWidth = 512,
                targetHeight = 512
            )
        )

        val fullMask = ByteArray(256 * 256) { 255.toByte() }
        assertNull(
            ImageInpaintCropStitch.computeCropRegionFromMaskBytes(
                sourceWidth = 256,
                sourceHeight = 256,
                maskGrayscale = fullMask,
                targetWidth = 512,
                targetHeight = 512
            )
        )
    }

    @Test
    fun computesPaddedAspectSnappedCropRegionAroundLocalizedMask() {
        val srcW = 1_000
        val srcH = 1_000
        val mask = ByteArray(srcW * srcH)
        for (y in 400 until 520) {
            for (x in 300 until 420) {
                mask[y * srcW + x] = 255.toByte()
            }
        }
        val region = ImageInpaintCropStitch.computeCropRegionFromMaskBytes(
            sourceWidth = srcW,
            sourceHeight = srcH,
            maskGrayscale = mask,
            targetWidth = 512,
            targetHeight = 512
        )
        assertNotNull(region)
        assertTrue(region!!.left in 0 until 300)
        assertTrue(region.top in 0 until 400)
        assertTrue(region.right in 420..srcW)
        assertTrue(region.bottom in 520..srcH)
        assertEquals(region.width, region.height)
    }

    @Test
    fun chamferFeatherAlphaZeroOutsideMaskMonotonicInsideAndZeroOnClampedInteriorBorder() {
        val w = 64
        val h = 64
        val mask = ByteArray(w * h)
        // Paint a mask touching the left border (x = 0..40, y = 12..52)
        for (y in 12..52) {
            for (x in 0..40) {
                mask[y * w + x] = 255.toByte()
            }
        }
        val alpha = ImageInpaintCropStitch.computeChamferFeatherAlpha(
            width = w,
            height = h,
            maskGrayscale = mask,
            featherRadiusPx = 10,
            clampLeftBorder = true,
            clampTopBorder = true,
            clampRightBorder = true,
            clampBottomBorder = true
        )
        assertEquals(w * h, alpha.size)
        // Outside mask must stay strictly 0
        assertEquals(0f, alpha[0], 1e-6f)
        assertEquals(0f, alpha[30 * w + 55], 1e-6f)
        // Clamped left interior crop boundary must fade strictly to 0 even where mask == 255
        assertEquals(0f, alpha[30 * w + 0], 1e-6f)
        // Deep interior well beyond feather radius must reach 1.0
        assertEquals(1f, alpha[32 * w + 20], 1e-5f)
        // Smooth monotonic ramp from clamped border inward
        val a2 = alpha[32 * w + 2]
        val a5 = alpha[32 * w + 5]
        val a9 = alpha[32 * w + 9]
        assertTrue("Expected monotonic feather ramp: $a2 < $a5 < $a9", a2 > 0f && a2 < a5 && a5 < a9)
    }
}
