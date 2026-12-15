package com.muyuchat.mca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LocalImageQnnAspectPadAdapterTest {

    @Test
    fun `computeGeometryFromInputAspectOrNull fits landscape portrait and rejects square or invalid inputs`() {
        val landscape = LocalImageQnnAspectPadAdapter.computeGeometryFromInputAspectOrNull(
            canvasSize = 1024,
            inputWidth = 1920,
            inputHeight = 1080
        )
        assertNotNull(landscape)
        assertEquals(1024, landscape!!.targetWidth)
        assertEquals(576, landscape.targetHeight)
        assertEquals(0, landscape.offsetX)
        assertEquals(224, landscape.offsetY)

        val portrait = LocalImageQnnAspectPadAdapter.computeGeometryFromInputAspectOrNull(
            canvasSize = 1024,
            inputWidth = 1080,
            inputHeight = 1920
        )
        assertNotNull(portrait)
        assertEquals(576, portrait!!.targetWidth)
        assertEquals(1024, portrait.targetHeight)
        assertEquals(224, portrait.offsetX)
        assertEquals(0, portrait.offsetY)

        assertNull(
            LocalImageQnnAspectPadAdapter.computeGeometryFromInputAspectOrNull(
                canvasSize = 1024,
                inputWidth = 1024,
                inputHeight = 1024
            )
        )
        assertNull(
            LocalImageQnnAspectPadAdapter.computeGeometryFromInputAspectOrNull(
                canvasSize = 1024,
                inputWidth = 0,
                inputHeight = 1024
            )
        )
    }
}
