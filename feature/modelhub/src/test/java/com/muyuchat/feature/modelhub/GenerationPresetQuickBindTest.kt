package com.muyuchat.feature.modelhub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GenerationPresetQuickBindTest {

    private fun preset(
        local: Set<String> = emptySet(),
        cloud: Set<String> = emptySet()
    ) = GenerationPresetUiItem(
        id = "preset-1",
        name = "Tavern 预设",
        summary = "",
        boundLocalModelIds = local,
        boundCloudModelIds = cloud
    )

    @Test
    fun unboundPresetBindsToTheCurrentLocalModel() {
        val target = quickBindTarget(preset(), "local-1", null)
        assertEquals(setOf("local-1"), target?.first)
        assertEquals(emptySet<String>(), target?.second)
    }

    @Test
    fun unboundPresetBindsToTheCurrentCloudModel() {
        val target = quickBindTarget(preset(), null, "cloud-1")
        assertEquals(emptySet<String>(), target?.first)
        assertEquals(setOf("cloud-1"), target?.second)
    }

    @Test
    fun localModelWinsWhenBothAreSupplied() {
        val target = quickBindTarget(preset(), "local-1", "cloud-1")
        assertEquals(setOf("local-1"), target?.first)
        assertEquals(emptySet<String>(), target?.second)
    }

    @Test
    fun alreadyBoundPresetNeverGetsAQuickBindTarget() {
        assertNull(quickBindTarget(preset(local = setOf("local-1")), "local-2", null))
        assertNull(quickBindTarget(preset(cloud = setOf("cloud-1")), null, "cloud-2"))
    }

    @Test
    fun missingOrBlankCurrentModelProducesNoTarget() {
        assertNull(quickBindTarget(preset(), null, null))
        assertNull(quickBindTarget(preset(), "  ", "  "))
    }
}
