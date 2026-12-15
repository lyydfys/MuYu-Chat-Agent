package com.muyuchat.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalApiPeerControllerTest {

    @Test
    fun `normalizePeerBaseUrl strips api path suffixes and validates scheme`() {
        assertEquals("http://192.168.1.12:11435", normalizePeerBaseUrl(" http://192.168.1.12:11435/v1/ "))
        assertEquals("http://192.168.1.12:11435", normalizePeerBaseUrl("http://192.168.1.12:11435/sdapi/v1"))
        assertEquals("https://peer.local:8443", normalizePeerBaseUrl("https://peer.local:8443/"))
        assertEquals("", normalizePeerBaseUrl("ftp://192.168.1.12:11435"))
        assertEquals("", normalizePeerBaseUrl("   "))
    }

    @Test
    fun `parsePeerModelsResponse and parsePeerStatusResponse decode structured payloads`() {
        val models = parsePeerModelsResponse(
            """{"object":"list","data":[{"id":"image:sdxl","selected":true},{"id":"image:sd15","selected":false}]}"""
        )
        assertEquals(2, models.size)
        assertEquals("image:sdxl", models[0].id)
        assertTrue(models[0].selected)
        assertEquals("image:sd15", models[1].id)
        assertFalse(models[1].selected)

        val status = parsePeerStatusResponse(
            """{"busy":true,"busy_code":"image_generation_busy","active_image_requests":1,"selected_model":"image:sdxl"}"""
        )
        assertTrue(status.busy)
        assertEquals("image_generation_busy", status.busyCode)
        assertEquals(1, status.activeRequests)
        assertEquals("image:sdxl", status.selectedModel)

        val idle = parsePeerStatusResponse(
            """{"busy":false,"busy_code":"idle","active_image_requests":0,"selected_model":null}"""
        )
        assertFalse(idle.busy)
        assertNull(idle.selectedModel)
    }
}
