package com.muyuchat.core.tuning

import com.muyuchat.core.deviceprofile.DeviceProfile
import com.muyuchat.core.deviceprofile.ThermalStatus
import com.muyuchat.core.engine.LlamaAdvancedParams
import com.muyuchat.core.engine.LocalChatRuntime
import com.muyuchat.core.engine.ModelRuntimeIdentity
import com.muyuchat.core.telemetry.SocFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveTuningContractsTest {
    @Test
    fun miniCpmProfilesSeparateTheDraftFromHybridAndHonorUserFallback() {
        fun plan(draft: Boolean, gpu: Boolean = true, mode: PerformanceMode = PerformanceMode.Balanced) =
            TuningEngine().recommendAdaptive(
                device = device(), modelParametersB = 15.0,
                runtimeIdentity = identity("minicpm5_moe", buildSet {
                    add("sparse_moe")
                    add(if (draft) "minicpm5_lco_dspark" else "minicpm5_lco_hybrid")
                    if (gpu) add("gpu_offload")
                }),
                capabilities = ModelTuningCapabilities(
                    runtime = TuningRuntime.LLAMA_CPP, supportsBatchTuning = true, supportsGpuOffload = gpu
                ),
                preference = UserPreference(mode), modelSizeBytes = 6_819_610_624L
            ).executionProfile.loadBound
        val fast = plan(true)
        assertEquals(16_384, fast.nCtx)
        assertEquals(32, fast.nUbatch)
        assertEquals(6144, fast.moeCacheMib)
        assertEquals(true, fast.moeCacheElastic)
        assertEquals("draft-dspark", fast.speculativeType)
        assertEquals(7, fast.speculativeDraftMax)
        val hybrid = plan(false)
        assertEquals(-1, hybrid.gpuLayers)
        assertEquals(0, hybrid.moeCacheMib)
        assertNotEquals("draft-dspark", hybrid.speculativeType)
        assertNotEquals("draft-dspark", plan(true, gpu = false).speculativeType)
        assertNotEquals("draft-dspark", plan(true, mode = PerformanceMode.PowerSave).speculativeType)
    }

    @Test
    fun nanbeigePairUsesSevenOnlyForAnAcceleratedNonPowerSavingPlan() {
        fun plan(capability: String, mode: PerformanceMode) = TuningEngine().recommendAdaptive(
            device = device(), modelParametersB = 3.0, modelName = "Nanbeige",
            runtimeIdentity = identity("nb", setOf(capability, "gpu_offload")),
            capabilities = ModelTuningCapabilities(runtime = TuningRuntime.LLAMA_CPP,
                supportsBatchTuning = true, supportsGpuOffload = true),
            preference = UserPreference(mode), modelSizeBytes = 2_793_675_360L
        ).executionProfile.loadBound
        val pair = "nanbeige_q4km_dynamic"
        assertEquals("draft-dflash2", plan(pair, PerformanceMode.Speed).speculativeType)
        assertEquals(7, plan(pair, PerformanceMode.Speed).speculativeDraftMax)
        assertNotEquals("draft-dflash2", plan(pair, PerformanceMode.PowerSave).speculativeType)
        assertNotEquals("draft-dflash2", plan("nanbeige_unpaired", PerformanceMode.Speed).speculativeType)
    }

    @Test
    fun codeV3SpeedUsesFullVerificationBlockAndRespectsContextLimit() {
        fun plan(offload: Boolean, cap: Int? = null, mode: PerformanceMode = PerformanceMode.Speed): AdaptiveTuningRecommendation {
            val flags = buildSet {
                add("sparse_moe")
                add("hexq2k_dflash2")
                add("hexq2k_code_v3")
                if (offload) add("gpu_offload")
            }
            return TuningEngine().recommendAdaptive(
                device = device(), modelParametersB = 35.0, modelName = "Qwen4-35B-A3B HEXQ2K + Code v3",
                runtimeIdentity = identity("qwen4", flags),
                capabilities = ModelTuningCapabilities(
                    runtime = TuningRuntime.LLAMA_CPP, supportsBatchTuning = true,
                    supportsGpuOffload = offload, maxContextTokens = cap
                ),
                preference = UserPreference(mode), modelSizeBytes = 24_443_228_448L
            )
        }
        val result = plan(true)
        val fast = result.executionProfile
        assertEquals(16_384, fast.loadBound.nCtx)
        assertEquals(8_192, result.generationRecommendation.maxOutputTokens)
        assertTrue(result.generationRecommendation.explicitApplyRequired)
        assertEquals(7, fast.engineProfile.resolvedLoadBoundValues.value("spec_draft_n_max"))
        assertEquals("draft-dflash2", fast.loadBound.speculativeType)
        assertEquals(3072, fast.loadBound.moeCacheMib)
        assertEquals(true, fast.loadBound.moeCacheElastic)
        assertEquals(512, fast.loadBound.nBatch)
        assertEquals(32, fast.loadBound.nUbatch)
        assertEquals(0, fast.engineProfile.hotExecutionValues.value("cache_reuse"))
        assertEquals(8192, plan(true, 8192).executionProfile.loadBound.nCtx)
        assertEquals(3, plan(false).executionProfile.loadBound.speculativeDraftMax)
        assertEquals(3, plan(true, mode = PerformanceMode.Balanced).executionProfile.loadBound.speculativeDraftMax)
        assertEquals("none", plan(true, mode = PerformanceMode.PowerSave).executionProfile.loadBound.speculativeType)
    }

    @Test
    fun pairedHexq2kDefaultsAreScopedAndRespectCpuFallbackAndPowerSave() {
        val engine = TuningEngine()
        fun recommend(paired: Boolean, offload: Boolean, mode: PerformanceMode = PerformanceMode.Balanced): AdaptiveTuningRecommendation {
            val flags = buildSet {
                add("sparse_moe")
                if (paired) add("hexq2k_dflash2")
                if (offload) add("gpu_offload")
            }
            return engine.recommendAdaptive(
                device = device(), modelParametersB = 35.0, modelName = "Qwen4-35B-A3B HEXQ2K + DFlash2",
                runtimeIdentity = identity("qwen4", flags),
                capabilities = ModelTuningCapabilities(
                    runtime = TuningRuntime.LLAMA_CPP, supportsBatchTuning = true, supportsGpuOffload = offload
                ),
                preference = UserPreference(mode), modelSizeBytes = 24_443_228_448L
            )
        }
        val paired = recommend(paired = true, offload = true)
        val profile = paired.executionProfile
        assertEquals("draft-dflash2", profile.loadBound.speculativeType)
        assertEquals(3, profile.loadBound.speculativeDraftMax)
        val fast = recommend(paired = true, offload = true, mode = PerformanceMode.Speed).executionProfile
        assertEquals(7, fast.loadBound.speculativeDraftMax)
        assertEquals(true, fast.loadBound.moeCacheElastic)
        assertEquals(true, fast.engineProfile.resolvedLoadBoundValues.value("moe_cache_elastic"))
        assertEquals(16, fast.engineProfile.hotExecutionValues.value("cache_reuse"))
        assertEquals(3072, fast.loadBound.moeCacheMib)
        assertEquals(7, fast.engineProfile.resolvedLoadBoundValues.value("spec_draft_n_max"))
        assertEquals("draft-dflash2", fast.loadBound.speculativeType)
        assertEquals(3, recommend(true, false, PerformanceMode.Speed).executionProfile.loadBound.speculativeDraftMax)
        assertEquals(3, recommend(true, true, PerformanceMode.Quality).executionProfile.loadBound.speculativeDraftMax)
        assertNotEquals(7, recommend(false, true, PerformanceMode.Speed).executionProfile.loadBound.speculativeDraftMax)
        assertEquals(-1, profile.loadBound.gpuLayers)
        assertEquals(3072, profile.loadBound.moeCacheMib)
        assertEquals(true, profile.loadBound.moeCacheElastic)
        assertEquals(32, profile.loadBound.nUbatch)
        assertEquals(6, profile.hotExecution.nThreads)
        assertEquals("none", profile.engineProfile.resolvedLoadBoundValues.value("split_mode"))
        assertEquals(16, profile.engineProfile.hotExecutionValues.value("cache_reuse"))
        val cpu = recommend(paired = true, offload = false).executionProfile.loadBound
        assertEquals(0, cpu.gpuLayers)
        assertEquals(0, cpu.moeCacheMib)
        assertEquals(false, cpu.moeCacheElastic)
        val plain = recommend(paired = false, offload = true)
        assertEquals("none", plain.executionProfile.loadBound.speculativeType)
        assertEquals(plain.generationRecommendation, paired.generationRecommendation)
        val saving = recommend(true, true, PerformanceMode.PowerSave)
        assertEquals("none", saving.executionProfile.loadBound.speculativeType)
        assertTrue(saving.executionProfile.hotExecution.nThreads <= 4)
    }

    @Test
    fun explicitPredictionAndElasticCeilingSurviveTuningWithoutMtp() {
        for (type in listOf("draft-code", "draft-dflash2")) for (budget in listOf(3072, 7168, 8192)) {
            val params = LlamaAdvancedParams(
                nGpuLayers = -1, nBatch = 512, nUbatch = 32, moeCacheMib = budget, moeCacheElastic = true,
                specType = type, specDraftNMax = 3
            )
            val adaptive = TuningPlan(
                nCtx = 16384, nPredict = 8192, nThreads = 6, temperature = 0.6f,
                topK = 20, topP = 0.9f, minP = 0f, repeatPenalty = 1.05f, presencePenalty = 0f,
                advancedJson = params.toJsonString()
            ).toAdaptive(
                runtimeIdentity = identity("mapped-experts", setOf("gpu_offload", "sparse_moe")),
                capabilities = ModelTuningCapabilities(
                    runtime = TuningRuntime.LLAMA_CPP, supportsBatchTuning = true, supportsGpuOffload = true
                ),
                profileKind = ExecutionProfileKind.BALANCED,
                device = device()
            )
            val legacy = LlamaAdvancedParams.parse(adaptive.toLegacyPlan().advancedJson).params
            assertEquals(true, legacy?.moeCacheElastic)
            assertEquals(budget, adaptive.executionProfile.loadBound.moeCacheMib)
            assertEquals(budget, legacy?.moeCacheMib)
            assertEquals(type, legacy?.specType)
            assertEquals(3, legacy?.specDraftNMax)
        }
    }

    @Test
    fun onlyExplicitElasticBudgetsAllowPhysicalPages() {
        fun rejected(mib: Int, elastic: Boolean?) = runCatching {
            LoadBoundExecutionParams(nCtx = 16384, moeCacheMib = mib, moeCacheElastic = elastic)
        }.exceptionOrNull() is IllegalArgumentException
        assertTrue(rejected(4097, null))
        assertTrue(rejected(4097, false))
        assertTrue(rejected(8193, true))
        assertTrue(rejected(-1, true))
        assertFalse(rejected(4096, null))
        assertFalse(rejected(8192, true))
    }

    @Test
    fun mappedExpertsSurviveAdaptiveAndLegacyPlanRoundTrip() {
        val plan = TuningPlan(
            nCtx = 4096, nPredict = 128, nThreads = 6, temperature = 0.0f,
            topK = 1, topP = 1f, minP = 0f, repeatPenalty = 1f, presencePenalty = 0f,
            advancedJson = LlamaAdvancedParams(
                nGpuLayers = -1, nBatch = 512, nUbatch = 256, moeCacheMib = 1904
            ).toJsonString()
        )
        val adaptive = plan.toAdaptive(
            runtimeIdentity = identity("mapped-experts", setOf("gpu_offload", "sparse_moe")),
            capabilities = ModelTuningCapabilities(
                runtime = TuningRuntime.LLAMA_CPP, supportsBatchTuning = true, supportsGpuOffload = true
            ),
            profileKind = ExecutionProfileKind.BALANCED,
            device = device()
        )
        assertEquals(1904, adaptive.executionProfile.loadBound.moeCacheMib)
        assertEquals(32, adaptive.executionProfile.loadBound.nUbatch)
        val legacy = LlamaAdvancedParams.parse(adaptive.toLegacyPlan().advancedJson).params
        assertEquals(1904, legacy?.moeCacheMib)
        assertEquals(32, legacy?.nUbatch)
    }

    @Test
    fun adaptiveOutputSeparatesExecutionGenerationAndCanaryValues() {
        val plan = TuningPlan(
            nCtx = 8192,
            nPredict = 4096,
            nThreads = 8,
            temperature = 0.73f,
            topK = 31,
            topP = 0.82f,
            minP = 0.04f,
            repeatPenalty = 1.07f,
            presencePenalty = 0.1f,
            advancedJson = LlamaAdvancedParams(
                nBatch = 1024,
                nUbatch = 256,
                cacheTypeK = "q4_0",
                cacheTypeV = "q4_0",
                flashAttn = "on",
                specType = "draft-mtp",
                specDraftNMax = 2
            ).toJsonString()
        )
        val adaptive = plan.toAdaptive(
            runtimeIdentity = identity("model-a", setOf("draft_mtp")),
            capabilities = ModelTuningCapabilities(
                runtime = TuningRuntime.LLAMA_CPP,
                supportsBatchTuning = true,
                supportsQuantizedKv = true,
                supportsFlashAttention = true,
                supportsSpeculativeMtp = true
            ),
            profileKind = ExecutionProfileKind.BALANCED,
            device = device()
        )

        assertEquals(8192, adaptive.executionProfile.loadBound.nCtx)
        assertEquals(8, adaptive.executionProfile.hotExecution.nThreads)
        assertEquals("draft-mtp", adaptive.executionProfile.loadBound.speculativeType)
        assertEquals(0.73f, adaptive.generationRecommendation.temperature)
        assertEquals(4096, adaptive.generationRecommendation.maxOutputTokens)
        assertTrue(adaptive.generationRecommendation.explicitApplyRequired)
        assertEquals(0.0f, adaptive.canaryParams.temperature)
        assertEquals(1, adaptive.canaryParams.topK)
        assertNotEquals(
            adaptive.generationRecommendation.maxOutputTokens,
            adaptive.canaryParams.maxOutputTokens
        )
    }

    @Test
    fun verifiedMtpCapabilitySuppliesFallbackWhenTheModelWasRenamed() {
        val plan = TuningPlan(
            nCtx = 4096,
            nPredict = 512,
            nThreads = 8,
            temperature = 0.7f,
            topK = 20,
            topP = 0.9f,
            minP = 0.0f,
            repeatPenalty = 1.0f,
            presencePenalty = 0.0f,
            advancedJson = "{}"
        )

        val adaptive = plan.toAdaptive(
            runtimeIdentity = identity("renamed-exact-model", setOf("draft_mtp")),
            capabilities = ModelTuningCapabilities(
                runtime = TuningRuntime.LLAMA_CPP,
                supportsSpeculativeMtp = true
            ),
            profileKind = ExecutionProfileKind.BALANCED,
            device = device()
        )

        assertEquals("draft-mtp", adaptive.executionProfile.loadBound.speculativeType)
        assertEquals(2, adaptive.executionProfile.loadBound.speculativeDraftMax)
    }

    /**
     * 权重放不进常驻内存时，默认档位必须保留前缀缓存复用而不是 speculative MTP：
     * 原生层在 spec_requested 时把 cache_reuse 归零，多轮对话每轮都要重算整段上下文
     * （真机 12GB / 19.8GB 稀疏 MoE：第二轮 642 token 的 TTFT 60–79s 对 5–6s）。
     */
    @Test
    fun nonResidentWeightsKeepPrefixCacheInsteadOfSpeculativeMtp() {
        fun recommend(modelSizeBytes: Long): AdaptiveTuningRecommendation =
            TuningEngine().recommendAdaptive(
                device = device(),
                modelParametersB = 3.0,
                modelName = "qwen4 sparse moe",
                runtimeIdentity = identity("sparse-moe", setOf("draft_mtp")),
                capabilities = ModelTuningCapabilities(
                    runtime = TuningRuntime.LLAMA_CPP,
                    supportsSpeculativeMtp = true
                ),
                modelSizeBytes = modelSizeBytes
            )

        // 5GB 可用内存：20GB 权重只能 mmap 边算边读，MTP 与前缀复用互斥时选前缀复用。
        val thrashing = recommend(20L * GB)
        assertEquals("none", thrashing.executionProfile.loadBound.speculativeType)
        assertEquals(0, thrashing.executionProfile.loadBound.speculativeDraftMax)
        assertNotEquals(
            "draft-mtp",
            LlamaAdvancedParams.parse(thrashing.toLegacyPlan().advancedJson).params?.specType
        )
        // 权重可常驻时保持原有 MTP 默认，避免改动已有收益档位。
        val resident = recommend(2L * GB)
        assertEquals("draft-mtp", resident.executionProfile.loadBound.speculativeType)
        assertEquals(
            "draft-mtp",
            LlamaAdvancedParams.parse(resident.toLegacyPlan().advancedJson).params?.specType
        )
    }

    @Test
    fun unknownModelAlwaysUsesIndependentCpuSafeBaseline() {
        val aggressive = TuningPlan(
            nCtx = 32768,
            nPredict = 8192,
            nThreads = 12,
            temperature = 0.6f,
            topK = 20,
            topP = 0.95f,
            minP = 0.0f,
            repeatPenalty = 1.0f,
            presencePenalty = 0.0f,
            advancedJson = LlamaAdvancedParams(
                nBatch = 4096,
                nUbatch = 1024,
                nGpuLayers = -2,
                mainGpu = 1,
                cacheTypeK = "q4_0",
                cacheTypeV = "q4_0",
                flashAttn = "on",
                specType = "draft-mtp",
                specDraftNMax = 4
            ).toJsonString(),
            backend = "gpu"
        )
        val adaptive = aggressive.toAdaptive(
            runtimeIdentity = identity("unknown-model"),
            capabilities = ModelTuningCapabilities(
                runtime = TuningRuntime.LLAMA_CPP,
                knowledgeLevel = ModelKnowledgeLevel.UNKNOWN,
                maxContextTokens = 131072,
                supportsBatchTuning = true,
                supportsQuantizedKv = true,
                supportsFlashAttention = true,
                supportsGpuOffload = true,
                supportsSpeculativeMtp = true
            ),
            profileKind = ExecutionProfileKind.SPEED,
            device = device()
        )
        val profile = adaptive.executionProfile

        assertEquals(ExecutionProfileKind.SAFE_BASELINE, profile.kind)
        assertEquals(4096, profile.loadBound.nCtx)
        assertEquals("cpu", profile.loadBound.backend)
        assertEquals(0, profile.loadBound.gpuLayers)
        assertEquals(0, profile.loadBound.mainGpu)
        assertEquals("f16", profile.loadBound.cacheTypeK)
        assertEquals("f16", profile.loadBound.cacheTypeV)
        assertEquals("off", profile.loadBound.flashAttention)
        assertEquals("none", profile.loadBound.speculativeType)
        assertEquals(0, profile.loadBound.speculativeDraftMax)
        assertTrue(profile.reason.contains("未继承其他模型"))
    }

    @Test
    fun preferredLiteRtTransportSurvivesTheSafeBaseline() {
        val profile = SafeBaselineFactory.create(
            runtimeIdentity = identity(
                modelId = "gemma4-qualcomm",
                runtime = LocalChatRuntime.LITERT_LM
            ),
            device = device(),
            capabilities = ModelTuningCapabilities(
                runtime = TuningRuntime.UNKNOWN,
                knowledgeLevel = ModelKnowledgeLevel.UNKNOWN,
                preferredBackend = "npu"
            )
        )

        assertEquals("npu", profile.loadBound.backend)
        assertEquals("npu", profile.engineProfile.resolvedLoadBoundValues.value("backend"))
    }

    @Test
    fun missingUnknownTemplateIsBlockedWithAnAction() {
        val profile = SafeBaselineFactory.create(
            runtimeIdentity = identity("unknown-no-template"),
            device = device(),
            capabilities = ModelTuningCapabilities(
                runtime = TuningRuntime.LLAMA_CPP,
                knowledgeLevel = ModelKnowledgeLevel.UNKNOWN,
                chatTemplateReady = false
            )
        )

        assertEquals(ProfileEligibility.BLOCKED_WITH_ACTION, profile.eligibility)
        assertNotNull(profile.blockedAction)
        assertTrue(profile.blockedAction!!.contains("chat template"))
    }

    @Test
    fun missingQairtDiagnosticEvidenceDoesNotBlockTheSafeBaseline() {
        val profile = SafeBaselineFactory.create(
            runtimeIdentity = identity(
                modelId = "unverified-qairt",
                runtime = LocalChatRuntime.GENIEX_QAIRT
            ),
            device = device(),
            capabilities = ModelTuningCapabilities(
                runtime = TuningRuntime.QAIRT,
                qairtAdmissionPassed = false
            )
        )

        assertEquals(ProfileEligibility.ELIGIBLE, profile.eligibility)
        assertNull(profile.blockedAction)
        assertEquals("qairt", profile.loadBound.backend)
    }

    @Test
    fun thermalThreadOverrideNeverMutatesCommittedProfileOrSignature() {
        val engine = TuningEngine()
        val recommendation = engine.recommendAdaptive(
            device = device(thermal = ThermalStatus.Severe, battery = 10),
            modelParametersB = 3.0,
            runtimeIdentity = identity("stable-model"),
            preference = UserPreference(PerformanceMode.Speed)
        )
        val profile = recommendation.executionProfile
        val committedBefore = profile.expectedSignatures()
        val override = recommendation.runtimeOverride

        assertNotNull(override)
        assertTrue(profile.hotExecution.nThreads > override!!.nThreads)
        assertEquals(committedBefore, profile.expectedSignatures())
        assertEquals(profile.hotExecution.nThreads, profile.copy().hotExecution.nThreads)
        assertNotEquals(
            committedBefore.effectiveExecution,
            profile.expectedSignatures(override).effectiveExecution
        )
    }

    @Test
    fun adaptiveBalancedProfileUsesSixtyPercentOfBigCoresWhenModelCannotBeResident() {
        // 加载时的自适应 profile 必须知道真实模型体积，否则放不进内存的模型仍会占满大核。
        val engine = TuningEngine()
        val identity = identity("sharded-qwen")
        val fits = engine.recommendAdaptive(
            device = device(),
            modelParametersB = 3.0,
            runtimeIdentity = identity,
            modelSizeBytes = 3L * GB
        )
        val streamed = engine.recommendAdaptive(
            device = device(),
            modelParametersB = 3.0,
            runtimeIdentity = identity,
            modelSizeBytes = 21L * GB
        )

        assertEquals(6, fits.executionProfile.hotExecution.nThreads)
        assertEquals(4, streamed.executionProfile.hotExecution.nThreads)
    }

    @Test
    fun adaptiveProfileGivesPrefillMoreThreadsThanCacheBoundDecode() {
        // 权重放不进内存时 decode 要少线程，但 prefill 是算力受限，仍应吃满大核。
        val engine = TuningEngine()
        val recommendation = engine.recommendAdaptive(
            device = device(),
            modelParametersB = 3.0,
            runtimeIdentity = identity("streaming-qwen"),
            modelSizeBytes = 21L * GB
        )

        assertEquals(4, recommendation.executionProfile.hotExecution.nThreads)
        assertEquals(6, recommendation.executionProfile.hotExecution.nThreadsBatch)
    }

    @Test
    fun powerSaveKeepsPrefillThreadsAlignedWithDecode() {
        val engine = TuningEngine()
        val recommendation = engine.recommendAdaptive(
            device = device(),
            modelParametersB = 3.0,
            runtimeIdentity = identity("streaming-qwen"),
            modelSizeBytes = 21L * GB,
            preference = UserPreference(PerformanceMode.PowerSave)
        )

        assertEquals(
            recommendation.executionProfile.hotExecution.nThreads,
            recommendation.executionProfile.hotExecution.nThreadsBatch
        )
    }

    @Test
    fun correctnessHardGateInvalidatesFastCandidateBeforeSpeedScore() {
        val measurement = MeasurementEnvelope(
            start = point(),
            end = point(),
            samples = listOf(
                PerformanceSample(ttftMs = 50, decodeTps = 100.0),
                PerformanceSample(ttftMs = 55, decodeTps = 110.0)
            )
        )
        val failed = CandidateScorer.score(
            hardGate = passingGate().copy(correctnessPassed = false),
            measurement = measurement
        )
        val slowerButCorrect = CandidateScorer.score(
            hardGate = passingGate(),
            measurement = measurement.copy(
                samples = listOf(
                    PerformanceSample(ttftMs = 400, decodeTps = 4.0),
                    PerformanceSample(ttftMs = 420, decodeTps = 4.1)
                )
            )
        )

        assertFalse(failed.eligible)
        assertNull(failed.value)
        assertTrue(slowerButCorrect.eligible)
        assertNotNull(slowerButCorrect.value)
    }

    private fun passingGate(): CandidateHardGate = CandidateHardGate(
        correctnessPassed = true,
        crashCount = 0,
        anrCount = 0,
        nativeFatalSignalCount = 0,
        lowMemoryTriggered = false,
        outputVisible = true,
        templateValid = true,
        safetyPassed = true,
        signaturesMatch = true
    )

    private fun point(): MeasurementPoint = MeasurementPoint(
        thermalStatus = ThermalStatus.None,
        batteryPercent = 80,
        isCharging = true,
        availableMemoryBytes = 4L * GB,
        pssBytes = 1L * GB,
        rssBytes = 1L * GB
    )

    private fun identity(
        modelId: String,
        capabilities: Set<String> = emptySet(),
        runtime: LocalChatRuntime = LocalChatRuntime.LLAMA_CPP
    ): ModelRuntimeIdentity = ModelRuntimeIdentity(
        modelId = modelId,
        artifactFingerprint = "artifact-$modelId",
        runtime = runtime,
        runtimeVersion = "test",
        nativeLibrarySha256 = "native-test",
        capabilities = capabilities
    )

    private fun device(
        thermal: ThermalStatus = ThermalStatus.None,
        battery: Int = 80
    ): DeviceProfile = DeviceProfile(
        socManufacturer = "Qualcomm",
        socModel = "Test",
        socFamily = SocFamily.Snapdragon,
        cpuCores = 8,
        estimatedBigCores = 6,
        totalRamBytes = 12L * GB,
        availableRamBytes = 5L * GB,
        storageFreeBytes = 64L * GB,
        androidApi = 36,
        thermalStatus = thermal,
        batteryPercent = battery,
        isCharging = false,
        supportedAbis = listOf("arm64-v8a"),
        primaryAbi = "arm64-v8a"
    )

    private companion object {
        const val GB = 1024L * 1024L * 1024L
    }
}
