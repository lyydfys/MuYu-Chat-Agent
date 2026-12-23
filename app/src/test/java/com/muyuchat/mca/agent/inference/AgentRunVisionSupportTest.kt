package com.muyuchat.mca.agent.inference

import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.engine.LocalChatRuntime
import com.muyuchat.mca.CloudApiFormat
import com.muyuchat.mca.CloudModelKind
import com.muyuchat.mca.CloudModelRecord
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunVisionSupportTest {

    private fun cloudRecord(id: String, supportsVision: Boolean) = CloudModelRecord(
        id = id,
        kind = CloudModelKind.CHAT,
        apiFormat = CloudApiFormat.OPENAI_COMPATIBLE,
        providerName = "Test",
        displayName = "Cloud $id",
        baseUrl = "https://example.test/v1",
        apiKey = "k",
        modelName = "m-$id",
        supportsVision = supportsVision
    )

    private fun cloudBinding(recordId: String) = AgentModelBinding(
        providerId = "cloud:$recordId",
        modelId = "m-$recordId",
        runtime = "CLOUD_OPENAI_COMPATIBLE",
        assetFingerprint = "fp-$recordId",
        protocolMode = AgentProtocolMode.PROMPTED_V1,
        modelDisplayName = "Cloud $recordId"
    )

    private fun localBinding() = modelBinding("fp-local", modelId = "qwen3-vl-4b", runtime = "mnn_cpu")

    @Test
    fun `local binding uses local engine readiness and ignores cloud supportsVision flag`() {
        assertTrue(
            AgentRunVisionSupport.modelAcceptsImages(
                binding = localBinding(),
                cloudRecordSupportsVision = { false },
                localEngineVisionReady = { true }
            )
        )
        assertFalse(
            AgentRunVisionSupport.modelAcceptsImages(
                binding = localBinding(),
                cloudRecordSupportsVision = { true },
                localEngineVisionReady = { false }
            )
        )
    }

    @Test
    fun `cloud binding resolves supportsVision for its exact record`() {
        val records = listOf(
            cloudRecord("vision-on", supportsVision = true),
            cloudRecord("vision-off", supportsVision = false)
        )
        assertTrue(
            AgentRunVisionSupport.modelAcceptsImages(
                binding = cloudBinding("vision-on"),
                cloudRecordSupportsVision = { id ->
                    AgentRunVisionSupport.recordSupportsVision(records, false, id)
                },
                localEngineVisionReady = { false }
            )
        )
        assertFalse(
            AgentRunVisionSupport.modelAcceptsImages(
                binding = cloudBinding("vision-off"),
                cloudRecordSupportsVision = { id ->
                    AgentRunVisionSupport.recordSupportsVision(records, true, id)
                },
                localEngineVisionReady = { true }
            )
        )
    }

    @Test
    fun `local stats vision check handles mnn and litert bundles`() {
        assertTrue(
            AgentRunVisionSupport.isLocalEngineStatsVisionReady(
                runtime = LocalChatRuntime.MNN_CPU,
                loaded = true,
                nativeStatsJson = """{"loaded":true,"visionReady":true}"""
            )
        )
        assertFalse(
            AgentRunVisionSupport.isLocalEngineStatsVisionReady(
                runtime = LocalChatRuntime.LLAMA_CPP,
                loaded = true,
                nativeStatsJson = """{"loaded":true,"visionReady":false}"""
            )
        )
        assertTrue(
            AgentRunVisionSupport.isLocalEngineStatsVisionReady(
                runtime = LocalChatRuntime.LITERT_LM,
                loaded = true,
                nativeStatsJson = """{"loaded":true,"visionInputTransportReady":true,"visionModelVisualComponentsPresent":true}"""
            )
        )
        assertFalse(
            AgentRunVisionSupport.isLocalEngineStatsVisionReady(
                runtime = LocalChatRuntime.LITERT_LM,
                loaded = true,
                nativeStatsJson = """{"loaded":true,"visionInputTransportReady":true,"visionModelVisualComponentsPresent":false}"""
            )
        )
    }
}
