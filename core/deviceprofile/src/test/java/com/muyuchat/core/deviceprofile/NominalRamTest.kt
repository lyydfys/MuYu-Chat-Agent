package com.muyuchat.core.deviceprofile

import org.junit.Assert.assertEquals
import org.junit.Test

class NominalRamTest {
    private val gib = 1L shl 30

    @Test fun ignoresInflatedExpansionAndKeepsPlausibleCapacity() {
        val total = 11_617_260L * 1024
        assertEquals(12 * gib, nominalRamBytes(total, 15 * gib))
        assertEquals(12 * gib, nominalRamBytes(total, 16_000_000_000L))
        assertEquals(12 * gib, nominalRamBytes(total, 12 * gib))
        assertEquals(16 * gib, nominalRamBytes(14 * gib, 16 * gib))
        assertEquals(8 * gib, nominalRamBytes(8 * gib, 12 * gib))
    }

    @Test fun missingValuesDoNotInventCapacity() {
        assertEquals(0L, nominalRamBytes(0, -1))
        assertEquals(8 * gib, nominalRamBytes(0, 8 * gib))
        assertEquals(12345L, nominalRamBytes(12345, 0))
    }
}
