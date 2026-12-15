package com.muyuchat.feature.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageEditorSketchViewportAndUltrafixTest {

    @Test
    fun `sketch viewport transforms map bitmap and view coordinates consistently under zoom and pan`() {
        val canvasSize = IntSize(1000, 1000)
        val zoomed = applySketchViewportTransform(
            current = SketchViewportTransform(scale = 1f, offset = Offset.Zero),
            canvasSize = canvasSize,
            centroid = Offset(250f, 750f),
            zoomChange = 2f,
            panChange = Offset(20f, -10f)
        )
        assertEquals(2f, zoomed.scale, 0.001f)

        val bmpPoint = Offset(128f, 384f)
        val viewPoint = sketchBitmapToViewPoint(
            bmpPoint = bmpPoint,
            canvasSize = canvasSize,
            bitmapWidth = 512,
            bitmapHeight = 512,
            viewport = zoomed
        )
        val roundTripped = viewPointToSketchBitmap(
            viewPoint = viewPoint,
            canvasSize = canvasSize,
            bitmapWidth = 512,
            bitmapHeight = 512,
            viewport = zoomed
        )
        assertNotNull(roundTripped)
        assertEquals(bmpPoint.x, roundTripped!!.x, 0.5f)
        assertEquals(bmpPoint.y, roundTripped.y, 0.5f)
    }

    @Test
    fun `ultrafix import size plan bounds 4096px enforces 8 alignment and flags small photos for pre-upscale`() {
        val largePlan = computeUltrafixImportSizePlan(
            sourceWidth = 6000,
            sourceHeight = 4000,
            scaleFraction = 1f,
            tileSize = 512
        )
        assertEquals(4096, largePlan.clampedSourceWidth)
        assertEquals(0, largePlan.targetWidth % 8)
        assertEquals(0, largePlan.targetHeight % 8)
        assertFalse(largePlan.needsPreUpscale)
        assertTrue(largePlan.readyForDirectUltrafix)

        val minScalePlan = computeUltrafixImportSizePlan(
            sourceWidth = 2048,
            sourceHeight = 1536,
            scaleFraction = 0.25f,
            tileSize = 512
        )
        assertTrue(minScalePlan.targetWidth > 1024)
        assertEquals(0, minScalePlan.targetWidth % 8)
        assertEquals(0, minScalePlan.targetHeight % 8)
        assertTrue(minScalePlan.readyForDirectUltrafix)

        val smallPlan = computeUltrafixImportSizePlan(
            sourceWidth = 768,
            sourceHeight = 1024,
            scaleFraction = 1f,
            tileSize = 512
        )
        assertTrue(smallPlan.needsPreUpscale)
        assertFalse(smallPlan.readyForDirectUltrafix)
    }
}
