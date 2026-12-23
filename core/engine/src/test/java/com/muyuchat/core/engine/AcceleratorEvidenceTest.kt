package com.muyuchat.core.engine

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AcceleratorEvidenceTest {
    private fun payload(htp: Long, gpu: Long) = JSONObject()
        .put("actualBackend", "gpu")
        .put("gpuOffloadAllocationObserved", true)
        .put("gpuOffloadExecutionObserved", true)
        .put("gpuOffloadActive", true)
        .put("htpExecutionEvidence", JSONObject().put("available", true).put("batchesCompleted", htp))
        .put("gpuExecutionEvidence", JSONObject().put("status", "observed_counters").put("kernelCompletions", gpu))

    @Test fun htpOverridesGenericOffload() {
        val data = payload(9, 0)
        val evidence = nativeBackendExecutionEvidence(data, RuntimeStats())
        assertEquals("npu", evidence.actualBackend)
        assertEquals(9L, evidence.htpCompleted)
        assertFalse(nativeGpuOffloadEvidence(data, RuntimeStats()).active)
    }

    @Test fun bothCountersSurvive() {
        val data = payload(9, 8)
        val evidence = nativeBackendExecutionEvidence(data, RuntimeStats())
        assertTrue(evidence.npuExecutionObserved)
        assertEquals(8L, evidence.gpuCompleted)
        assertTrue(nativeGpuOffloadEvidence(data, RuntimeStats()).active)
    }

    @Test fun invalidCountersDoNotInheritPriorProof() {
        val data = payload(-1, 3)
        data.getJSONObject("gpuExecutionEvidence").put("status", "unknown")
        val evidence = nativeBackendExecutionEvidence(data, RuntimeStats(npuExecutionObserved = true))
        assertNull(evidence.htpCompleted)
        assertNull(evidence.gpuCompleted)
        assertFalse(evidence.executionObserved)
    }
}
