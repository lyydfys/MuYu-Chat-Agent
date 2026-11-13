package com.muyuchat.core.dsh.runtime.config

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The mobile-seam off switch must survive an isolated generation.
 *
 * `forIsolatedGeneration` copies fields one at a time; a forgotten field silently reverts to its default. If
 * `mobileSeamDisabled` were omitted there, "off" would quietly become "on" in the next generation and the
 * `disabled: true` row would never reach a device.
 *
 * Asserted on the CONFIG rather than on the installer, because the loss happens in the copy.
 */
class DshRuntimeConfigMobileSeamDisabledTest {

    private fun base(disabled: Boolean) = DshRuntimeConfig(
        dataRoot = File("/tmp/mca-dsh-test"),
        mobileSeamDisabled = disabled
    )

    @Test
    fun theDefaultIsOffSoExistingBehaviourIsUnchanged() {
        assertFalse(
            "the switch must default to false, or every existing install silently changes behaviour",
            DshRuntimeConfig(dataRoot = File("/tmp/mca-dsh-test")).mobileSeamDisabled
        )
    }

    @Test
    fun anIsolatedGenerationCarriesTheSwitchWhenItIsOn() {
        val roots = DshRoots(
            home = File("/tmp/h"),
            workspace = File("/tmp/w"),
            tmp = File("/tmp/t"),
            payload = File("/tmp/p")
        )
        val carried = base(true).forIsolatedGeneration(File("/tmp/next"), roots)
        assertTrue("the switch was dropped by forIsolatedGeneration", carried.mobileSeamDisabled)
    }

    @Test
    fun anIsolatedGenerationCarriesTheSwitchWhenItIsOff() {
        val roots = DshRoots(
            home = File("/tmp/h"),
            workspace = File("/tmp/w"),
            tmp = File("/tmp/t"),
            payload = File("/tmp/p")
        )
        val carried = base(false).forIsolatedGeneration(File("/tmp/next"), roots)
        assertFalse(carried.mobileSeamDisabled)
    }
}
