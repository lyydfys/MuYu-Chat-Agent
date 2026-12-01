package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentProtocolMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本地模型争用的判定。
 *
 * ## 为什么需要这层
 *
 * ADR 0013 §7.2 的实测结论：本地模型适配器在模型忙时只能让后来的 run 等，等到 120 秒
 * 就返回 `RESOURCE_BUSY` 并暂停。并发上限放到 2 之后，本地模型用户会看到**两个任务互相把
 * 对方挤停** —— 比串行更糟。§7.3 因此建议「先明确并发面向哪类模型」。
 *
 * 这里的口径：本地模型 = 有争用的资源，云端 = 不争用。资源键交给 `AgentAdmissionPlanner`
 * 判断能否并行。
 */
class AgentModelResourceKeyResolverTest {

    private val resolver = AgentModelResourceKeyResolver()

    private fun binding(runtime: String, fingerprint: String = "sha256:local-weights") =
        AgentModelBinding(
            providerId = "local",
            modelId = "mnn-qwen3-4b",
            runtime = runtime,
            assetFingerprint = fingerprint,
            protocolMode = AgentProtocolMode.PROMPTED_V1,
            modelDisplayName = "Qwen3 4B"
        )

    @Test
    fun `a local runtime keys on the weights it loads`() {
        val key = resolver.resolve(binding("MNN_CPU"))

        assertEquals("model", key?.kind)
        assertEquals("sha256:local-weights", key?.target)
    }

    @Test
    fun `two runs on the same local weights contend`() {
        val first = resolver.resolve(binding("MNN_CPU"))!!
        val second = resolver.resolve(binding("MNN_CPU"))!!

        assertTrue(
            "同一份本地权重只能有一条 run 在跑",
            AgentAdmissionPlanner(maxConcurrentRuns = 2).conflicts(first, second)
        )
    }

    @Test
    fun `different local weights do not contend`() {
        val first = resolver.resolve(binding("MNN_CPU", "sha256:model-a"))!!
        val second = resolver.resolve(binding("MNN_CPU", "sha256:model-b"))!!

        assertTrue(
            "两个不同模型不共享同一份资源",
            !AgentAdmissionPlanner(maxConcurrentRuns = 2).conflicts(first, second)
        )
    }

    @Test
    fun `a cloud runtime does not contend for a local model`() {
        assertNull(resolver.resolve(binding("CLOUD_openai")))
    }

    @Test
    fun `the local judgement is injectable`() {
        val onlyLlama = AgentModelResourceKeyResolver { runtime -> runtime.startsWith("LLAMA") }

        assertNull(onlyLlama.resolve(binding("MNN_CPU")))
        assertTrue(onlyLlama.resolve(binding("LLAMA_METAL")) != null)
    }
}
