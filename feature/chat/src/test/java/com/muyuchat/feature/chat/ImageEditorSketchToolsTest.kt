package com.muyuchat.feature.chat

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImageEditorSketchToolsTest {

    @Test
    fun `eraser tool mode is exposed and clears pixel alpha to transparent`() {
        assertTrue(SketchToolMode.entries.contains(SketchToolMode.ERASER))

        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(AndroidColor.argb(255, 220, 80, 40))

        applySketchEraserStroke(
            bitmap = bmp,
            fromX = 16f,
            fromY = 16f,
            toX = 32f,
            toY = 32f,
            radiusPx = 6f
        )

        assertEquals(0, AndroidColor.alpha(bmp.getPixel(24, 24)))
        assertEquals(255, AndroidColor.alpha(bmp.getPixel(2, 2)))
        bmp.recycle()
    }
}
