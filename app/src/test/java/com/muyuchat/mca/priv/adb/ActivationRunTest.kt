package com.muyuchat.mca.priv.adb

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ActivationRunTest {
    @Test fun manualAndQuickStartBothAcquireDiscoveryBeforeWork() = runTest {
        val owner = ActivationRun(this)
        val events = mutableListOf<String>()
        repeat(2) {
            owner.start({ events.add("discovery"); it }, { fail() }) { id -> events.add("work$id") }
            yield()
        }
        assertEquals(listOf("discovery", "work0", "discovery", "work1"), events)
    }

    @Test fun replacementAndStopCannotDeliverStaleFailure() = runTest {
        val owner = ActivationRun(this)
        var failures = 0
        owner.start({}, { failures++ }) { try { awaitCancellation() } finally { error("stale") } }
        yield()
        owner.start({}, { failures++ }) { error("storage") }
        yield()
        yield()
        assertEquals(1, failures)
        owner.start({}, { failures++ }) { fail() }
        owner.cancel()
        yield()
        assertEquals(1, failures)
    }

    @Test fun validateBothNotificationAndManualInput() {
        assertTrue(validPairingInput(65535, "001234"))
        assertFalse(validPairingInput(0, "123456"))
        assertFalse(validPairingInput(65536, "123456"))
        assertFalse(validPairingInput(42, "01234a"))
        assertFalse(validPairingInput(42, "12345"))
    }
}
