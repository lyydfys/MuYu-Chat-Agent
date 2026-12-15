package com.muyuchat.core.advisor

import com.muyuchat.core.deviceprofile.DeviceProfile
import com.muyuchat.core.deviceprofile.ThermalStatus
import com.muyuchat.core.modelstore.ModelManifest
import com.muyuchat.core.modelstore.ModelSource
import com.muyuchat.core.engine.LocalChatRuntime
import com.muyuchat.core.engine.ModelRuntimeIdentity
import com.muyuchat.core.telemetry.SocFamily
import com.muyuchat.core.tuning.PerformanceMode
import com.muyuchat.core.tuning.ModelTuningCapabilities
import com.muyuchat.core.tuning.TuningRuntime
import com.muyuchat.core.tuning.UserPreference
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentAdvisorTest {
    private val advisor = AgentAdvisor()

    @Test
    fun prunedSparseMoeRecommendationSurfacesExpertPopulation() {
        val pruned = ModelManifest(
            id = "pruned-p128",
            displayName = "Qwen4-35B-A3B-P128",
            path = "/models/qwen4-p128/Qwen4-35B-A3B-P128-00001-of-00002.gguf",
            source = ModelSource.LOCAL,
            fileName = "Qwen4-35B-A3B-P128-00001-of-00002.gguf",
            sizeBytes = 5_783_216_224L,
            sha256 = "c".repeat(64),
            quant = "IQ1_S",
            architecture = "qwen4exp",
            expertCount = 128,
            expertUsedCount = 8
        )
        val profile = ModelProfile.fromLocal(pruned)
        assertEquals(128, profile.expertCount)
        assertEquals(8, profile.expertUsedCount)
        assertEquals(128, profile.toJson().optInt("expertCount"))

        val result = advisor.recommend(
            device = device(totalGb = 12, availableGb = 6),
            localModels = listOf(pruned),
            remoteFiles = emptyList(),
            preference = UserPreference(PerformanceMode.Balanced)
        )

        assertNotNull(result.recommended)
        assertTrue(result.recommended!!.reason.contains("专家 128 选 8"))
    }

    @Test
    fun prunedExpertsAreDownWeightedBelowFullExpertsOnCapableDevices() {
        val pruned = sparseMoeManifest("pruned", expertCount = 128, sizeBytes = 5_783_216_224L)
        val full = sparseMoeManifest("full", expertCount = 256, sizeBytes = 9_752_076_384L)

        val capable = advisor.recommend(
            device = device(totalGb = 16, availableGb = 10),
            localModels = listOf(pruned, full),
            remoteFiles = emptyList(),
            preference = UserPreference(PerformanceMode.Balanced)
        )
        assertEquals("full", capable.recommended!!.model.id)
        val prunedCandidate = capable.candidates.first { it.model.id == "pruned" }
        val fullCandidate = capable.candidates.first { it.model.id == "full" }
        assertTrue(prunedCandidate.score < fullCandidate.score)
        assertTrue(prunedCandidate.reason.contains("质量降权"))

        val constrained = advisor.recommend(
            device = device(totalGb = 12, availableGb = 6),
            localModels = listOf(pruned, full),
            remoteFiles = emptyList(),
            preference = UserPreference(PerformanceMode.Balanced)
        )
        assertEquals("pruned", constrained.recommended!!.model.id)
    }

    private fun sparseMoeManifest(id: String, expertCount: Int, sizeBytes: Long): ModelManifest =
        ModelManifest(
            id = id,
            displayName = "Qwen4-35B-A3B-$id",
            path = "/models/$id.gguf",
            source = ModelSource.LOCAL,
            fileName = "$id.gguf",
            sizeBytes = sizeBytes,
            sha256 = "d".repeat(64),
            quant = "IQ1_S",
            architecture = "qwen4exp",
            expertCount = expertCount,
            expertUsedCount = 8
        )

    @Test
    fun lowMemoryDevicePrefersSmallQ4Model() {
        val result = advisor.recommend(
            device = device(totalGb = 4, availableGb = 1),
            localModels = models(),
            remoteFiles = emptyList(),
            preference = UserPreference(PerformanceMode.Balanced)
        )

        assertNotNull(result.recommended)
        assertEquals("Qwen3.5-2B-Q4_K_M", result.recommended!!.model.displayName)
        assertTrue(result.tuningPlan.nCtx <= 4096)
    }

    @Test
    fun mainstreamDevicePrefersFourBModel() {
        val result = advisor.recommend(
            device = device(totalGb = 8, availableGb = 3),
            localModels = models(),
            remoteFiles = emptyList(),
            preference = UserPreference(PerformanceMode.Balanced)
        )

        assertNotNull(result.recommended)
        assertEquals("Qwen3.5-4B-Q4_K_M", result.recommended!!.model.displayName)
    }

    @Test
    fun flagshipQualityModeAllowsSevenBWithNonLowRisk() {
        val result = advisor.recommend(
            device = device(totalGb = 12, availableGb = 5),
            localModels = models(),
            remoteFiles = emptyList(),
            preference = UserPreference(PerformanceMode.Quality)
        )

        assertNotNull(result.recommended)
        assertEquals("Qwen3.5-9B-Q4_K_M", result.recommended!!.model.displayName)
        assertTrue(result.recommended!!.risk == RiskLevel.Medium || result.recommended!!.risk == RiskLevel.Low)
    }

    @Test
    fun lowBatteryForcesConservativeTuning() {
        val result = advisor.recommend(
            device = device(totalGb = 8, availableGb = 3, battery = 10, charging = false),
            localModels = models(),
            remoteFiles = emptyList(),
            preference = UserPreference(PerformanceMode.Speed)
        )

        assertTrue(result.tuningPlan.nThreads <= 4)
        assertTrue(result.tuningPlan.nPredict <= 2048)
    }

    @Test
    fun qwen36A3bSeparatesTotalAndActiveParametersAndRemainsExperimentalCandidate() {
        val model = manifest(
            name = "Qwen3.6-35B-A3B-Claude-4.7-Opus-Reasoning-Distilled-APEX-MTP-I-Nano",
            size = 11_686_646_144L,
            quant = "APEX MTP I-Nano"
        )
        val profile = ModelProfile.fromLocal(model)

        assertEquals(35.0, profile.totalParametersB!!, 0.001)
        assertEquals(3.0, profile.activeParametersB!!, 0.001)
        assertEquals(3.0, profile.parametersB!!, 0.001)

        val result = advisor.recommend(
            device = device(totalGb = 16, availableGb = 5),
            localModels = listOf(model),
            remoteFiles = emptyList(),
            preference = UserPreference(PerformanceMode.Balanced)
        )

        assertNotNull(result.recommended)
        assertEquals(RiskLevel.High, result.recommended!!.risk)
        assertTrue(result.recommended!!.reason.contains("总 35.0B / 激活 3.0B"))
        assertEquals(4096, result.tuningPlan.nCtx)
        assertEquals("none", JSONObject(result.tuningPlan.advancedJson).optString("spec_type", "none"))
    }

    @Test
    fun adaptiveRecommendationExposesSeparatedOutputsWithoutBreakingLegacyRecommendation() {
        val result = advisor.recommendAdaptive(
            device = device(totalGb = 12, availableGb = 4),
            localModels = models(),
            remoteFiles = emptyList(),
            runtimeIdentity = ModelRuntimeIdentity(
                modelId = "recommended-model",
                artifactFingerprint = "real-model-runtime-fingerprint",
                runtime = LocalChatRuntime.LLAMA_CPP,
                runtimeVersion = "test",
                nativeLibrarySha256 = "native-test"
            ),
            capabilities = ModelTuningCapabilities(runtime = TuningRuntime.LLAMA_CPP),
            preference = UserPreference(PerformanceMode.Balanced)
        )

        assertNotNull(result.legacy.recommended)
        assertEquals(
            result.adaptive.executionProfile.runtimeIdentity.identityHash,
            result.adaptive.executionProfile.identityHash
        )
        assertTrue(result.adaptive.executionProfile.loadBound.nCtx > 0)
        assertTrue(result.adaptive.executionProfile.hotExecution.nThreads > 0)
        assertTrue(result.adaptive.generationRecommendation.explicitApplyRequired)
        assertEquals(0.0f, result.adaptive.canaryParams.temperature)
    }

    @Test
    fun adaptiveRecommendationForLoadedModelDoesNotBorrowAnotherCandidatesTuningPlan() {
        val requested = manifest(
            name = "Qwen3.6-35B-A3B-Claude-4.7-Opus-Reasoning-Distilled-APEX-MTP-I-Nano",
            size = 11_686_646_144L,
            quant = "IQ2_XXS"
        )
        val identity = ModelRuntimeIdentity(
            modelId = requested.id,
            artifactFingerprint = "qwen36-exact-artifact",
            runtime = LocalChatRuntime.LLAMA_CPP,
            runtimeVersion = "test",
            nativeLibrarySha256 = "native-test",
            capabilities = setOf("draft_mtp")
        )

        val adaptive = advisor.recommendAdaptiveForModel(
            // 权重可常驻的档位：家族预设（MTP + q4_0 KV + flash）保持原样。
            device = device(totalGb = 24, availableGb = 16),
            model = requested,
            runtimeIdentity = identity,
            capabilities = ModelTuningCapabilities(
                runtime = TuningRuntime.LLAMA_CPP,
                supportsBatchTuning = true,
                supportsQuantizedKv = true,
                supportsFlashAttention = true,
                supportsSpeculativeMtp = true
            ),
            preference = UserPreference(PerformanceMode.Balanced)
        )

        assertEquals("draft-mtp", adaptive.executionProfile.loadBound.speculativeType)
        assertEquals(2, adaptive.executionProfile.loadBound.speculativeDraftMax)
        assertEquals(2048, adaptive.executionProfile.loadBound.nBatch)
        assertEquals(256, adaptive.executionProfile.loadBound.nUbatch)
        assertEquals("q4_0", adaptive.executionProfile.loadBound.cacheTypeK)
        assertEquals("q4_0", adaptive.executionProfile.loadBound.cacheTypeV)
        assertEquals("on", adaptive.executionProfile.loadBound.flashAttention)

        // 同一模型放不进可用内存时，MTP 与本机前缀缓存复用互斥，默认档必须让位给复用。
        val thrashing = advisor.recommendAdaptiveForModel(
            device = device(totalGb = 12, availableGb = 4),
            model = requested,
            runtimeIdentity = identity,
            capabilities = ModelTuningCapabilities(
                runtime = TuningRuntime.LLAMA_CPP,
                supportsSpeculativeMtp = true
            ),
            preference = UserPreference(PerformanceMode.Balanced)
        )
        assertEquals("none", thrashing.executionProfile.loadBound.speculativeType)
        assertEquals(0, thrashing.executionProfile.loadBound.speculativeDraftMax)
    }

    @Test
    fun adaptiveRecommendationForLoadedModelUsesWholeShardFootprintWhenProvided() {
        // 清单只登记首个分片（9 GiB）；整组 19 GiB 放不进 10 GiB 可用内存，必须按流式档给线程。
        val requested = manifest("Qwen4-35B-A3B-UD-IQ1_S-00001-of-00002", 9_752_076_384L, "IQ1_S")
        val identity = ModelRuntimeIdentity(
            modelId = requested.id,
            artifactFingerprint = "qwen4-sharded-artifact",
            runtime = LocalChatRuntime.LLAMA_CPP,
            runtimeVersion = "test",
            nativeLibrarySha256 = "native-test"
        )

        val shardOnly = advisor.recommendAdaptiveForModel(
            device = device(totalGb = 16, availableGb = 10),
            model = requested,
            runtimeIdentity = identity,
            preference = UserPreference(PerformanceMode.Balanced)
        )
        val wholeSet = advisor.recommendAdaptiveForModel(
            device = device(totalGb = 16, availableGb = 10),
            model = requested,
            runtimeIdentity = identity,
            preference = UserPreference(PerformanceMode.Balanced),
            modelSizeBytes = 2L * 9_752_076_384L
        )

        assertEquals(5, shardOnly.executionProfile.hotExecution.nThreads)
        assertEquals(2, wholeSet.executionProfile.hotExecution.nThreads)
    }

    private fun device(
        totalGb: Int,
        availableGb: Int,
        battery: Int = 80,
        charging: Boolean = false,
        thermalStatus: ThermalStatus = ThermalStatus.None
    ): DeviceProfile = DeviceProfile(
        socManufacturer = "Qualcomm",
        socModel = "Snapdragon Test",
        socFamily = SocFamily.Snapdragon,
        cpuCores = 8,
        estimatedBigCores = 4,
        totalRamBytes = totalGb * GB,
        availableRamBytes = availableGb * GB,
        storageFreeBytes = 64L * GB,
        androidApi = 36,
        thermalStatus = thermalStatus,
        batteryPercent = battery,
        isCharging = charging,
        supportedAbis = listOf("arm64-v8a"),
        primaryAbi = "arm64-v8a"
    )

    private fun models(): List<ModelManifest> = listOf(
        manifest("Qwen3.5-2B-Q4_K_M", 1_270_000_000L, "Q4_K_M"),
        manifest("Qwen3.5-4B-Q4_K_M", 2_707_000_000L, "Q4_K_M"),
        manifest("Qwen3.5-9B-Q4_K_M", 5_627_000_000L, "Q4_K_M")
    )

    private fun manifest(name: String, size: Long, quant: String): ModelManifest = ModelManifest(
        id = name,
        displayName = name,
        path = "/models/$name.gguf",
        source = ModelSource.LOCAL,
        fileName = "$name.gguf",
        sizeBytes = size,
        sha256 = "test",
        quant = quant,
        architecture = "qwen"
    )

    private companion object {
        const val GB = 1024L * 1024L * 1024L
    }
}
