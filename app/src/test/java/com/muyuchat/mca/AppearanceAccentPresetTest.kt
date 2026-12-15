package com.muyuchat.mca

import com.muyuchat.core.designsystem.McaAccentPreset
import com.muyuchat.mca.appearance.AppearanceController
import com.muyuchat.mca.appearance.AppearancePreferenceStore
import com.muyuchat.mca.appearance.AppearancePreferences
import com.muyuchat.mca.appearance.AppearanceSelectionOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceAccentPresetTest {

    private class InMemoryStore : AppearancePreferenceStore {
        val values = linkedMapOf<String, String>()
        override fun read(key: String): String? = values[key]
        override fun write(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    @Test
    fun `accent preset defaults to classic blue persists selections and clears key when reset to default`() {
        val store = InMemoryStore()
        val controller = AppearanceController(AppearancePreferences(store))
        assertEquals(McaAccentPreset.DEFAULT, controller.accentPreset.value)

        val emeraldOutcome = controller.selectAccentPreset(McaAccentPreset.EMERALD)
        assertEquals(AppearanceSelectionOutcome.Persisted, emeraldOutcome)
        assertEquals(McaAccentPreset.EMERALD, controller.accentPreset.value)
        assertEquals("emerald", store.values[AppearancePreferences.KEY_ACCENT_PRESET])

        val reloaded = AppearanceController(AppearancePreferences(store))
        assertEquals(McaAccentPreset.EMERALD, reloaded.accentPreset.value)

        reloaded.selectAccentPreset(McaAccentPreset.DEFAULT)
        assertEquals(McaAccentPreset.DEFAULT, reloaded.accentPreset.value)
        assertNull(store.values[AppearancePreferences.KEY_ACCENT_PRESET])

        store.values[AppearancePreferences.KEY_ACCENT_PRESET] = "corrupted_value"
        assertTrue(AppearanceController(AppearancePreferences(store)).accentPreset.value == McaAccentPreset.DEFAULT)
    }
}
