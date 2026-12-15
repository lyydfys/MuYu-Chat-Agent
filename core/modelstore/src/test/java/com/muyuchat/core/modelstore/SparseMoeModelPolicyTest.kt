package com.muyuchat.core.modelstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SparseMoeModelPolicyTest {
    @Test
    fun qwenArchitectureIsAuthoritative() {
        val info = SparseMoeModelPolicy.inspect(
            architecture = "qwen35moe",
            names = listOf("local-model.gguf")
        )

        assertTrue(info.isSparseMoe)
        assertEquals(SparseMoeEvidence.GGUF_ARCHITECTURE, info.evidence)
    }

    @Test
    fun explicitTotalActiveScaleWithoutArchitectureIsNotAdmissionEvidence() {
        val info = SparseMoeModelPolicy.inspect(
            architecture = null,
            names = listOf("Qwen3.6-35B-A3B-APEX-MTP-I-Nano.gguf")
        )

        assertFalse(info.isSparseMoe)
        assertEquals(SparseMoeEvidence.NONE, info.evidence)
    }

    @Test
    fun denseArchitectureCannotBeOverriddenByTotalActiveNameScale() {
        val info = SparseMoeModelPolicy.inspect(
            architecture = "qwen3",
            names = listOf("Qwen3.6-35B-A3B-renamed-dense.gguf")
        )

        assertFalse(info.isSparseMoe)
        assertEquals(SparseMoeEvidence.NONE, info.evidence)
    }

    @Test
    fun qwen4ExpArchitectureIsSparseMoe() {
        val info = SparseMoeModelPolicy.inspect(
            architecture = "qwen4exp",
            names = listOf("Qwen4-35B-A3B-UD-IQ1_S-00001-of-00002.gguf")
        )

        assertTrue(info.isSparseMoe)
        assertEquals(35.0, info.totalParametersB!!, 0.0)
        assertEquals(3.0, info.activeParametersB!!, 0.0)
    }

    @Test
    fun gemmaA4bScaleIsRecognized() {
        val info = SparseMoeModelPolicy.inspect(
            architecture = "gemma4_moe",
            names = listOf("google-gemma-4-26B-A4B-it-IQ2_XXS.gguf")
        )

        assertTrue(info.isSparseMoe)
        assertEquals(26.0, info.totalParametersB!!, 0.0)
        assertEquals(4.0, info.activeParametersB!!, 0.0)
    }

    @Test
    fun prunedExpertPopulationIsDetectedAgainstFamilyFullCount() {
        assertTrue(SparseMoeModelPolicy.isPrunedExperts("qwen4exp", 128))
        assertFalse(SparseMoeModelPolicy.isPrunedExperts("qwen4exp", 256))
        assertFalse(SparseMoeModelPolicy.isPrunedExperts("qwen4exp", null))
        assertFalse(SparseMoeModelPolicy.isPrunedExperts("qwen3", 128))
        assertEquals(256, SparseMoeModelPolicy.fullExpertCount("qwen4exp") ?: -1)
        assertTrue(SparseMoeModelPolicy.fullExpertCount("qwen3") == null)
    }

    @Test
    fun denseModelIsNotMisclassifiedBySizeOrNameFragment() {
        val dense = SparseMoeModelPolicy.inspect(
            architecture = "qwen3",
            names = listOf("some-model-35B-IQ2_XXS.gguf", "awesome-chat.gguf")
        )

        assertFalse(dense.isSparseMoe)
        assertEquals(SparseMoeEvidence.NONE, dense.evidence)
    }
}
