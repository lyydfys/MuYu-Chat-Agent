package com.muyuchat.mca

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalImageUiPreparationTest {
    private fun model(id: String, path: String) = LocalImageModelRecord(
        id = id,
        displayName = id,
        path = path,
        fileName = path.substringAfterLast('/'),
        sizeBytes = 1024L,
        sha256 = "0".repeat(64),
        runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
        family = LocalImageModelFamily.QWEN_IMAGE,
        imageSize = "512x512",
        source = "local:test"
    )

    @Test
    fun `retries transient file change error and preserves previous snapshot until recovered`() = runBlocking {
        val target = model("qwen", "/models/qwen/qwen-image-2.1-Q4_K_M.gguf")
        val previousGood = PreparedLocalImageUi(capabilities = null, readiness = null, label = "可用")
        val transientError = PreparedLocalImageUi(
            capabilities = null,
            readiness = "图像模型包执行配置无效：模型组件在校验期间发生变化，请重试：dit-turbo-convrot.safetensors",
            label = "配置错误"
        )
        val recovered = PreparedLocalImageUi(capabilities = null, readiness = null, label = "已恢复")
        var calls = 0
        val snapshots = mutableListOf<Map<String, PreparedLocalImageUi>>()
        val delays = mutableListOf<Long>()

        prepareLocalImageUiMapWithRetry(
            localImageModels = listOf(target),
            qnnImageVerificationCurrentByModelId = emptyMap(),
            previous = mapOf(target.path to previousGood),
            maxAttempts = 3,
            retryDelayMs = 1_500L,
            prepare = { _, _ ->
                calls += 1
                if (calls == 1) transientError else recovered
            },
            waitBeforeRetry = { delays += it },
            onSnapshot = { snapshots += it }
        )

        assertEquals(2, calls)
        assertEquals(listOf(1_500L), delays)
        assertEquals(previousGood, snapshots.first()[target.path])
        assertEquals(recovered, snapshots.last()[target.path])
    }

    @Test
    fun `publishes transient error honestly after max attempts are exhausted`() = runBlocking {
        val target = model("qwen", "/models/qwen/qwen-image-2.1-Q4_K_M.gguf")
        val previousGood = PreparedLocalImageUi(capabilities = null, readiness = null, label = "可用")
        val transientError = PreparedLocalImageUi(
            capabilities = null,
            readiness = "图像模型包执行配置无效：模型组件在校验期间发生变化，请重试：dit-turbo-convrot.safetensors",
            label = "配置错误"
        )
        var calls = 0
        val snapshots = mutableListOf<Map<String, PreparedLocalImageUi>>()

        prepareLocalImageUiMapWithRetry(
            localImageModels = listOf(target),
            qnnImageVerificationCurrentByModelId = emptyMap(),
            previous = mapOf(target.path to previousGood),
            maxAttempts = 2,
            retryDelayMs = 10L,
            prepare = { _, _ ->
                calls += 1
                transientError
            },
            waitBeforeRetry = {},
            onSnapshot = { snapshots += it }
        )

        assertEquals(2, calls)
        assertEquals(previousGood, snapshots.first()[target.path])
        assertEquals(transientError, snapshots.last()[target.path])
    }

    @Test
    fun `does not retry non-transient configuration errors`() = runBlocking {
        val target = model("qwen", "/models/qwen/qwen-image-2.1-Q4_K_M.gguf")
        val permanentError = PreparedLocalImageUi(
            capabilities = null,
            readiness = "图像模型包执行配置无效：manifest is not valid JSON.",
            label = "配置错误"
        )
        var calls = 0
        val snapshots = mutableListOf<Map<String, PreparedLocalImageUi>>()

        prepareLocalImageUiMapWithRetry(
            localImageModels = listOf(target),
            qnnImageVerificationCurrentByModelId = emptyMap(),
            previous = emptyMap(),
            maxAttempts = 5,
            prepare = { _, _ ->
                calls += 1
                permanentError
            },
            waitBeforeRetry = {},
            onSnapshot = { snapshots += it }
        )

        assertEquals(1, calls)
        assertEquals(permanentError, snapshots.single()[target.path])
        assertFalse(isTransientLocalImagePreparationError(permanentError.readiness))
        assertTrue(isTransientLocalImagePreparationError("模型组件在校验期间发生变化，请重试：x"))
        assertNull(snapshots.single()[target.path]?.capabilities)
    }
}
