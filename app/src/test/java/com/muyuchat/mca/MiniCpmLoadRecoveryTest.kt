package com.muyuchat.mca

import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MiniCpmLoadRecoveryTest {
    private val paired = setOf("minicpm5_lco_dspark")

    @Test fun commonBackendAndSignatureFailuresAreNotGeneric() {
        assertEquals(LocalModelLoadFailureKind.BACKEND_UNAVAILABLE,
            LocalModelLoadFailureClassifier.classify("No registered HTP session for the expert cache.", "{}").kind)
        assertEquals(LocalModelLoadFailureKind.LOAD_SIGNATURE_MISMATCH,
            LocalModelLoadFailureClassifier.classify("Native effective parameter verification failed", "{}").kind)
    }

    @Test fun rollbackRejectsCancelledOrInvalidLoads() {
        assertFalse(canRetryGgufLoad(CancellationException(), JSONObject(), emptySet()))
        assertFalse(retryableLoadKind(LocalModelLoadFailureKind.FILE_INTEGRITY))
        assertFalse(retryableLoadKind(LocalModelLoadFailureKind.LOAD_SIGNATURE_MISMATCH))
        assertTrue(retryableLoadKind(LocalModelLoadFailureKind.CONTEXT_CREATION_FAILED))
    }

    @Test fun preparationErrorsDoNotReportNativeFileFailures() {
        val message = loadFailureMessage(IllegalArgumentException("profile"), "正在准备运行环境", "")
        assertTrue(message.contains("准备运行环境"))
        assertFalse(message.contains("请展开诊断查看结构化"))
    }

    @Test fun mainOnlyKeepsContextAndLeavesOriginalProfileIntact() {
        val raw = JSONObject("""{"n_ctx":8192,"spec_type":"draft-dspark","moe_cache_elastic":true,"moe_cache_mib":6144}""")
        val retry = ggufMainOnlyValues(raw)
        assertEquals(8192, retry.getInt("n_ctx"))
        assertEquals(0, retry.getInt("n_gpu_layers"))
        assertEquals(0, retry.getInt("moe_cache_mib"))
        assertFalse(retry.has("moe_cache_elastic"))
        assertEquals("none", retry.getString("spec_type"))
        assertEquals("draft-dspark", raw.getString("spec_type"))
    }

    @Test fun statusDistinguishesMissingFromDisabledAndRunning() {
        assertTrue(miniCpmStatus(setOf("minicpm5_lco_unpaired"), null, "").contains("缺失"))
        assertTrue(miniCpmStatus(paired, "gguf-main-only-1", "none").contains("CPU"))
        assertTrue(miniCpmStatus(paired, null, "draft-dspark").contains("已启用"))
        assertTrue(miniCpmStatus(paired, null, "none").contains("未启用"))
        assertEquals("", miniCpmStatus(emptySet(), null, "none"))
    }
}
