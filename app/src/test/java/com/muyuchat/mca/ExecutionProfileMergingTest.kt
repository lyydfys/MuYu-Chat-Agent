package com.muyuchat.mca

import com.muyuchat.core.engine.CanonicalParameterSet
import com.muyuchat.core.engine.CompletionPreflight
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.LlamaCppRuntimeParameterAdapter
import com.muyuchat.core.engine.LocalChatRuntime
import com.muyuchat.core.engine.ModelExecutionProfile
import com.muyuchat.core.engine.ModelRuntimeIdentity
import com.muyuchat.core.engine.ParameterCoordinator
import com.muyuchat.core.modelstore.ChatModelRuntime
import com.muyuchat.core.modelstore.ModelManifest
import com.muyuchat.core.modelstore.ModelSource
import com.muyuchat.feature.chat.ChatBackendFamily
import com.muyuchat.feature.chat.withChatBackend
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Direct tests for [ExecutionProfileMerging].
 *
 * These four functions are pure -- they read no ViewModel state -- so they need no fake, no
 * Robolectric and no Android stub: the whole file runs against real values. Until this existed they
 * were only covered indirectly through the ViewModel, which is exactly the kind of coverage that
 * silently disappears when a caller changes.
 *
 * The two merge functions are the ones worth pinning hardest: `mergeUserRequestedIntoProfile` decides
 * whether an edit is even a change (it returns `base` when both signatures are untouched), and a
 * regression there would make a no-op edit look like a new profile.
 */
class ExecutionProfileMergingTest {

    @Test
    fun unloadedGenieXSelectionReachesNativeLoadWithoutGlobalEdits() {
        val id = identity().copy(runtime = LocalChatRuntime.GENIEX_LLAMA_CPP)
        val adapter = LlamaCppRuntimeParameterAdapter()
        val base = adapter.resolveLoadProfile(id, "{}").profile
        for (unit in listOf("cpu", "npu", "gpu", "hybrid")) {
            val saved = GenerationParams().withChatBackend(ChatBackendFamily.GENIEX_LLAMA_CPP, unit)
            val params = modelGenerationParamsFromJson(saved.toModelGenerationProfileJson(), GenerationParams())
            val fields = modelLoadOverrideFields(id.runtime, params, emptySet())
            val requested = adapter.resolveLoadProfile(id, params.toJson()).profile
            val merged = mergeUserRequestedIntoProfile(base, requested, fields)
            assertEquals(unit, JSONObject(adapter.nativeLoadJson(merged)).getString("geniex_compute_unit"))
            assertEquals(base.resolvedLoadBoundValues.value("n_ctx"), merged.resolvedLoadBoundValues.value("n_ctx"))
        }
    }

    @Test
    fun cpuSelectionRequiresReloadOnlyWhenGenieXUnitChanges() {
        val cpu = GenerationParams().withChatBackend(ChatBackendFamily.GENIEX_LLAMA_CPP, "cpu")
        val active = profile().copy(runtimeIdentity = identity().copy(runtime = LocalChatRuntime.GENIEX_LLAMA_CPP))
        assertTrue(profileDiffersFrom(cpu, active))
        assertFalse(profileDiffersFrom(cpu, active.copy(
            resolvedLoadBoundValues = CanonicalParameterSet.of(mapOf("geniex_compute_unit" to "cpu"))
        )))
        assertFalse(profileDiffersFrom(cpu, profile()))
        assertEquals(setOf("n_ctx"), modelLoadOverrideFields(LocalChatRuntime.LLAMA_CPP, cpu, setOf("n_ctx")))
    }

    @Test
    fun newModelDoesNotInheritModelLoadChoicesOrLoseOtherValues() {
        val params = GenerationParams(
            advancedJson = """{"geniex_compute_unit":"cpu","moe_cache_mib":3072,"moe_cache_elastic":true,"n_batch":128}"""
        )
        val initial = params.withoutInheritedModelLoadChoices()
        val advanced = JSONObject(initial.advancedJson)
        assertEquals(128, advanced.getInt("n_batch"))
        assertFalse(advanced.has("geniex_compute_unit"))
        assertFalse(advanced.has("moe_cache_mib"))
        assertFalse(advanced.has("moe_cache_elastic"))
        assertTrue(modelLoadOverrideFields(LocalChatRuntime.GENIEX_LLAMA_CPP, initial, emptySet()).isEmpty())
        assertEquals("cpu", JSONObject(params.advancedJson).getString("geniex_compute_unit"))
        assertEquals(3072, JSONObject(params.advancedJson).getInt("moe_cache_mib"))
    }

    @Test
    fun newAndLegacyModelsDoNotInheritSpeculationFromAnotherTarget() {
        val previous = GenerationParams(advancedJson = """{"spec_type":"draft-dspark","spec_draft_n_max":7,"n_batch":128}""")
        val legacy = modelGenerationParamsFromJson(JSONObject(), previous)
        for (params in listOf(legacy, previous.withoutInheritedModelLoadChoices())) {
            val advanced = JSONObject(params.advancedJson)
            assertFalse(advanced.has("spec_type"))
            assertFalse(advanced.has("spec_draft_n_max"))
            assertEquals(128, advanced.getInt("n_batch"))
        }
        val own = modelGenerationParamsFromJson(previous.toModelGenerationProfileJson(), GenerationParams())
        assertEquals("draft-dspark", JSONObject(own.advancedJson).getString("spec_type"))
    }

    // ---- buildLoadParamsFor ------------------------------------------------------------

    @Test
    fun `load params copy the caller's sampling settings`() {
        val params = GenerationParams(nCtx = 4096, nThreads = 6, advancedJson = """{"flash_attn":"off"}""")

        val load = manifest(runtime = ChatModelRuntime.MNN).buildLoadParamsFor(params)

        assertEquals(4096, load.nCtx)
        assertEquals(6, load.nThreads)
        assertEquals("""{"flash_attn":"off"}""", load.advancedJson)
    }

    @Test
    fun `a non llama dot cpp runtime never resolves a vision projector`() {
        val params = GenerationParams(nCtx = 2048, nThreads = 4)
        val withProjector = manifest(
            runtime = ChatModelRuntime.MNN,
            visionProjectorPath = "/models/mmproj.gguf"
        )

        // The projector is deliberately dropped for runtimes that do not take one: passing it through
        // would advertise a visual component the runner cannot load.
        assertNull(withProjector.buildLoadParamsFor(params).visionProjectorPath)
    }

    @Test
    fun `llama dot cpp keeps a vision projector it can resolve`() {
        val params = GenerationParams(nCtx = 2048, nThreads = 4)
        val withProjector = manifest(
            runtime = ChatModelRuntime.LLAMA_CPP,
            visionProjectorPath = "/models/mmproj.gguf"
        )

        assertNotNull(withProjector.buildLoadParamsFor(params).visionProjectorPath)
    }

    @Test
    fun `llama dot cpp without a projector stays null`() {
        val params = GenerationParams(nCtx = 2048, nThreads = 4)

        assertNull(
            manifest(runtime = ChatModelRuntime.LLAMA_CPP, visionProjectorPath = null)
                .buildLoadParamsFor(params).visionProjectorPath
        )
    }

    // ---- mergedExecutionProfile --------------------------------------------------------

    @Test
    fun `the merged generation is built from all three profile value sets`() {
        val generation = GenerationParams(nCtx = 1024, nThreads = 2, temperature = 0.5f)
        val profile = profile(
            resolvedLoadBoundValues = CanonicalParameterSet.of(mapOf("n_ctx" to 4096)),
            hotExecutionValues = CanonicalParameterSet.of(mapOf("n_threads" to 8)),
            // A key the generation parser actually reads. `modelBehaviorValues` still has to be
            // folded in -- it is simply not observable through `advancedJson`, because the parser
            // only lifts the keys it knows and does not copy unknown ones through.
            modelBehaviorValues = CanonicalParameterSet.of(mapOf("temperature" to 0.9))
        )

        val merged = mergedExecutionProfile(generation, profile)

        assertEquals(4096, merged.nCtx)
        assertEquals(8, merged.nThreads)
        assertEquals(0.9f, merged.temperature, 0.0001f)
    }

    @Test
    fun `an unreadable profile value leaves the caller's default in place`() {
        // `template_policy_ref` is not a generation key, so folding it in must not disturb the value
        // the caller already had. This pins that the merge is a fallback chain, not a replacement.
        val generation = GenerationParams(nCtx = 1024, nThreads = 2, temperature = 0.5f)
        val profile = profile(
            modelBehaviorValues = CanonicalParameterSet.of(mapOf("template_policy_ref" to "gemma-v1"))
        )

        val merged = mergedExecutionProfile(generation, profile)

        assertEquals(1024, merged.nCtx)
        assertEquals(2, merged.nThreads)
        assertEquals(0.5f, merged.temperature, 0.0001f)
    }

    @Test
    fun `an empty profile leaves the caller's generation untouched`() {
        val generation = GenerationParams(nCtx = 1024, nThreads = 2)

        val merged = mergedExecutionProfile(generation, profile())

        assertEquals(generation.nCtx, merged.nCtx)
        assertEquals(generation.nThreads, merged.nThreads)
    }

    // ---- mergeUserRequestedIntoProfile -------------------------------------------------

    @Test
    fun miniCpmPackageDoesNotReuseAnInheritedDraftCodeOrPlacement() {
        val id = identity().copy(capabilities = setOf("gpu_offload", "sparse_moe", "minicpm5_lco_dspark"))
        val adapter = LlamaCppRuntimeParameterAdapter()
        val fast = adapter.resolveLoadProfile(id,
            """{"n_gpu_layers":-1,"spec_type":"draft-dspark","spec_draft_n_max":7,"moe_cache_mib":6144,"moe_cache_elastic":true}""").profile
        val old = adapter.resolveLoadProfile(id,
            """{"n_gpu_layers":29,"n_cpu_moe":28,"spec_type":"draft-code","spec_draft_n_max":3}""").profile
        val global = setOf("n_gpu_layers", "n_cpu_moe", "spec_type", "spec_draft_n_max", "n_ctx")
        val allowed = packageLoadOverrides(id.capabilities, global, emptySet())
        assertEquals(setOf("n_ctx"), allowed)
        assertFalse(old.matchesPackageDefaults(fast, allowed))
        assertTrue(fast.matchesPackageDefaults(fast, allowed))
        assertEquals("draft-dspark", mergeUserRequestedIntoProfile(fast, old, allowed).resolvedLoadBoundValues.value("spec_type"))
        assertEquals(global, packageLoadOverrides(setOf("sparse_moe"), global, emptySet()))
        assertEquals(setOf("n_ctx", "spec_type"), packageLoadOverrides(setOf("minicpm5_lco_hybrid"), global, setOf("spec_type")))
    }

    @Test
    fun newChoicesAreScopedAndAutoRestoresPackagePlacement() {
        fun doc(layer: Int, spec: String) = JSONObject().put("advanced_json",
            JSONObject().put("n_gpu_layers", layer).put("spec_type", spec))
        val legacy = doc(29, "draft-code")
        assertTrue(modelAccelerationEdits(legacy).isEmpty())
        assertEquals(setOf("n_gpu_layers"), modelAccelerationEdits(doc(0, "none")))
        val cpu = doc(0, "none").recordAccelerationEdits(legacy)
        assertEquals(setOf("n_gpu_layers", "spec_type"), modelAccelerationEdits(cpu))
        val auto = doc(-1, "none").recordAccelerationEdits(cpu)
        assertEquals(setOf("spec_type"), modelAccelerationEdits(auto))
    }

    @Test
    fun mergedCpuExpertOverrideCannotContradictTheNativeCacheMapping() {
        val id = identity().copy(capabilities = setOf("gpu_offload", "sparse_moe"))
        val adapter = LlamaCppRuntimeParameterAdapter()
        val base = adapter.resolveLoadProfile(id,
            """{"n_gpu_layers":-1,"moe_cache_mib":6144,"moe_cache_elastic":true,"n_ubatch":32,"n_cpu_moe":0}""").profile
        val manual = adapter.resolveLoadProfile(id, """{"n_cpu_moe":28,"n_gpu_layers":29}""").profile
        val merged = mergeUserRequestedIntoProfile(base, manual, setOf("n_gpu_layers", "n_cpu_moe"))
        assertEquals(28, merged.desiredLoadBoundValues.value("n_cpu_moe"))
        assertEquals(0, merged.resolvedLoadBoundValues.value("n_cpu_moe"))
        assertEquals(29, merged.resolvedLoadBoundValues.value("n_gpu_layers"))
        assertEquals(6144, merged.resolvedLoadBoundValues.value("moe_cache_mib"))
        assertSame(merged, merged.normalizedExpertPlacement())
        val cpu = adapter.resolveLoadProfile(id, """{"n_gpu_layers":0}""").profile
        val switched = mergeUserRequestedIntoProfile(base, cpu, setOf("n_gpu_layers"))
        assertEquals(0, switched.resolvedLoadBoundValues.value("moe_cache_mib"))
    }

    @Test
    fun disablingMtpWithoutADraftLengthResetsOnlyTheResolvedDraftLimit() {
        val base = profile(
            resolvedLoadBoundValues = CanonicalParameterSet.of(
                mapOf("spec_type" to "draft-mtp", "spec_draft_n_max" to 1, "moe_cache_mib" to 1472)
            )
        )
        val requested = profile(
            resolvedLoadBoundValues = CanonicalParameterSet.of(
                mapOf("spec_type" to "none", "spec_draft_n_max" to 0, "moe_cache_mib" to 0)
            ),
            userOverrides = setOf("spec_type")
        )

        val merged = mergeUserRequestedIntoProfile(base, requested, setOf("spec_type"))

        assertEquals("none", merged.resolvedLoadBoundValues.value("spec_type"))
        assertEquals(0, merged.resolvedLoadBoundValues.value("spec_draft_n_max"))
        assertEquals(1472, merged.resolvedLoadBoundValues.value("moe_cache_mib"))
        assertEquals(setOf("spec_type"), merged.userOverrides)
        assertEquals(1, merged.desiredLoadBoundValues.value("spec_draft_n_max"))
        assertSame(merged, mergeUserRequestedIntoProfile(merged, requested, setOf("spec_type")))
    }

    @Test
    fun unrelatedChangesKeepTheActiveMtpDraftLimit() {
        val base = profile(resolvedLoadBoundValues = CanonicalParameterSet.of(
            mapOf("spec_type" to "draft-mtp", "spec_draft_n_max" to 1, "n_ctx" to 8192)
        ))
        val requested = profile(
            resolvedLoadBoundValues = CanonicalParameterSet.of(
                mapOf("spec_type" to "none", "spec_draft_n_max" to 0, "n_ctx" to 12288)
            ),
            userOverrides = setOf("spec_type", "n_ctx")
        )
        val merged = mergeUserRequestedIntoProfile(base, requested, setOf("n_ctx"))
        assertEquals("draft-mtp", merged.resolvedLoadBoundValues.value("spec_type"))
        assertEquals(1, merged.resolvedLoadBoundValues.value("spec_draft_n_max"))
        assertEquals(12288, merged.resolvedLoadBoundValues.value("n_ctx"))
    }

    @Test
    fun `merging a candidate from another runtime identity is refused`() {
        val base = profile(modelId = "model-a")
        val requested = profile(modelId = "model-b")

        val thrown = runCatching { mergeUserRequestedIntoProfile(base, requested, setOf("n_ctx")) }
            .exceptionOrNull()

        assertTrue("expected the identity guard to fire, got $thrown", thrown is IllegalArgumentException)
        assertEquals("用户参数候选与当前运行身份不一致", thrown?.message)
    }

    @Test
    fun `a candidate that overrides no authoritative field returns the base instance`() {
        val base = profile(userOverrides = setOf("n_ctx"))
        val requested = profile(userOverrides = setOf("n_ctx"))

        // Same instance, not merely equal: callers compare identity to decide whether to publish.
        assertSame(base, mergeUserRequestedIntoProfile(base, requested, setOf("n_threads")))
    }

    @Test
    fun `an authoritative override is merged and the signature change is reported`() {
        val base = profile(
            resolvedLoadBoundValues = CanonicalParameterSet.of(mapOf("n_ctx" to 2048)),
            userOverrides = emptySet()
        )
        val requested = profile(
            resolvedLoadBoundValues = CanonicalParameterSet.of(mapOf("n_ctx" to 8192)),
            userOverrides = setOf("n_ctx")
        )

        val merged = mergeUserRequestedIntoProfile(base, requested, setOf("n_ctx"))

        assertEquals(8192, merged.resolvedLoadBoundValues.value("n_ctx"))
        assertTrue(merged.userOverrides.contains("n_ctx"))
    }

    @Test
    fun `a merge that leaves both signatures identical still returns the base instance`() {
        val base = profile()
        // The candidate declares an override, but on a field the profile is not authoritative for,
        // so `selected` is empty and the base is returned before any signature comparison happens.
        val requested = profile(userOverrides = setOf("n_ctx"))

        assertSame(base, mergeUserRequestedIntoProfile(base, requested, setOf("n_threads")))
    }

    // ---- profileDiffersFrom ------------------------------------------------------------

    @Test
    fun `a null active profile is never a difference`() {
        assertFalse(profileDiffersFrom(GenerationParams(nCtx = 4096, nThreads = 8), null))
    }

    @Test
    fun `a requested value that differs on a governed field is a difference`() {
        val active = profile(resolvedLoadBoundValues = CanonicalParameterSet.of(mapOf("n_ctx" to 2048)))

        assertTrue(profileDiffersFrom(GenerationParams(nCtx = 4096, nThreads = 8), active))
    }

    @Test
    fun `matching every governed field is not a difference`() {
        val active = profile(
            resolvedLoadBoundValues = CanonicalParameterSet.of(mapOf("n_ctx" to 4096)),
            hotExecutionValues = CanonicalParameterSet.of(mapOf("n_threads" to 8))
        )

        assertFalse(profileDiffersFrom(GenerationParams(nCtx = 4096, nThreads = 8), active))
    }

    @Test
    fun `a field the profile does not govern is ignored`() {
        // n_threads is only in the requested parameters here; the profile governs n_ctx alone, so the
        // difference on n_threads must not report a profile change.
        val active = profile(resolvedLoadBoundValues = CanonicalParameterSet.of(mapOf("n_ctx" to 4096)))

        assertFalse(profileDiffersFrom(GenerationParams(nCtx = 4096, nThreads = 64), active))
    }

    // ---- reload-required roundtrip diagnostic ------------------------------------------

    @Test
    fun `merged request roundtrips every llama load field`() {
        val adapter = LlamaCppRuntimeParameterAdapter()
        val baseId = identity()
        val capabilitySets = listOf(
            emptySet(),
            setOf("gpu_offload"),
            setOf("gpu_offload", "sparse_moe"),
            setOf("gpu_offload", "sparse_moe_16gb_tier"),
            setOf("verified_q4_kv_cache"),
            setOf("draft_mtp")
        )
        val advancedSamples = listOf(
            "{}",
            """{"flash_attn":"off","n_batch":256,"n_ubatch":128}""",
            """{"spec_type":"draft-mtp","spec_draft_n_max":1}"""
        )
        for (caps in capabilitySets) {
            val rid = baseId.copy(capabilities = caps)
            for (userAdvanced in advancedSamples) {
                val params = GenerationParams(nCtx = 8192, nThreads = 4, advancedJson = userAdvanced)
                val profile = adapter.resolveLoadProfile(rid, params.toJson(), "p", 1, null).profile
                val merged = mergedExecutionProfile(params, profile)
                val partition = adapter.partition(rid, merged.toJson())
                val diff = partition.loadBound.differences(profile.resolvedLoadBoundValues)
                    .filter { partition.loadBound.fields.contains(it) }.toSet()
                assertTrue(
                    "caps=$caps advanced=$userAdvanced diff=$diff\n" +
                        "profile=${profile.resolvedLoadBoundValues.toJsonObject()}\n" +
                        "request=${partition.loadBound.toJsonObject()}",
                    diff.isEmpty()
                )
            }
        }
    }

    @Test
    fun `merged request drops ungoverned inherited MoE cache and preflight accepts it`() {
        val adapter = LlamaCppRuntimeParameterAdapter()
        val denseId = identity().copy(capabilities = emptySet())
        val base = adapter.resolveLoadProfile(denseId, "{}").profile
        val inherited = GenerationParams(
            nCtx = 8192,
            nThreads = 4,
            advancedJson = """{"moe_cache_mib":3072,"moe_cache_elastic":true,"n_batch":256}"""
        )
        val merged = mergedExecutionProfile(inherited, base)
        val advanced = JSONObject(merged.advancedJson)
        assertFalse(advanced.has("moe_cache_mib"))
        assertFalse(advanced.has("moe_cache_elastic"))
        assertEquals(512, advanced.getInt("n_batch"))
        val partition = adapter.partition(denseId, merged.toJson())
        assertTrue(partition.loadBound.fields.none { it == "moe_cache_mib" || it == "moe_cache_elastic" })
        assertTrue(
            partition.loadBound.differences(base.resolvedLoadBoundValues)
                .filter { partition.loadBound.fields.contains(it) }.isEmpty()
        )

        val coordinator = ParameterCoordinator()
        coordinator.commit(base)
        coordinator.publishLoaded(
            base,
            JSONObject().put("loaded", true)
                .put("effectiveConfig", base.resolvedLoadBoundValues.toJsonObject())
                .toString()
        )
        val preflight = coordinator.preflight(denseId, merged.toJson())
        assertTrue("expected Ready but was $preflight", preflight is CompletionPreflight.Ready)
    }

    @Test
    fun `merged request keeps MoE cache when the active profile governs it`() {
        val adapter = LlamaCppRuntimeParameterAdapter()
        val moeId = identity().copy(capabilities = setOf("gpu_offload", "sparse_moe"))
        val moe = adapter.resolveLoadProfile(
            moeId,
            """{"n_gpu_layers":-1,"split_mode":"layer","moe_cache_mib":3072,"moe_cache_elastic":true}"""
        ).profile
        val merged = mergedExecutionProfile(
            GenerationParams(advancedJson = """{"moe_cache_mib":0,"moe_cache_elastic":false}"""),
            moe
        )
        val advanced = JSONObject(merged.advancedJson)
        assertEquals(3072, advanced.getInt("moe_cache_mib"))
        assertTrue(advanced.getBoolean("moe_cache_elastic"))
    }

    @Test
    fun `merged request drops a saved GenieX unit that the active profile did not load`() {
        val adapter = LlamaCppRuntimeParameterAdapter()
        val gid = identity().copy(runtime = LocalChatRuntime.GENIEX_LLAMA_CPP, capabilities = emptySet())
        val legacy = adapter.resolveLoadProfile(gid, "{}").profile
        val user = GenerationParams(advancedJson = """{"geniex_compute_unit":"cpu"}""")
        val mergedLegacy = mergedExecutionProfile(user, legacy)
        assertFalse(JSONObject(mergedLegacy.advancedJson).has("geniex_compute_unit"))
        val legacyPartition = adapter.partition(gid, mergedLegacy.toJson())
        assertTrue(legacyPartition.loadBound.fields.none { it == "geniex_compute_unit" })

        val loadedWithSavedUnit = adapter.resolveLoadProfile(
            gid,
            """{"geniex_compute_unit":"cpu"}"""
        ).profile
        val mergedSaved = mergedExecutionProfile(user, loadedWithSavedUnit)
        assertEquals("cpu", JSONObject(mergedSaved.advancedJson).getString("geniex_compute_unit"))
        val savedPartition = adapter.partition(gid, mergedSaved.toJson())
        assertTrue(
            savedPartition.loadBound.differences(loadedWithSavedUnit.resolvedLoadBoundValues)
                .filter { savedPartition.loadBound.fields.contains(it) }.isEmpty()
        )
    }

    // ---- fixtures ----------------------------------------------------------------------

    private fun identity(modelId: String = "gemma-vision") = ModelRuntimeIdentity(
        modelId = modelId,
        artifactFingerprint = "artifact-sha",
        runtime = LocalChatRuntime.LLAMA_CPP,
        runtimeVersion = "runtime-1",
        nativeLibrarySha256 = "native-sha",
        abi = "arm64-v8a",
        backendFingerprint = "backend-sha",
        projectorFingerprint = "projector-sha",
        bundleFingerprint = "bundle-sha",
        tokenizerFingerprint = "tokenizer-sha",
        templateFingerprint = "template-sha",
        deviceCapabilityFingerprint = "device-capability-sha",
        installationScopeId = "81012bd3-c920-440d-9cc1-bc3b5a598667",
        ruleSetFingerprint = "rules-v1",
        evaluatorFingerprint = "evaluator-v1",
        engineContractVersion = "engine-contract-v2",
        schemaFingerprint = "schema-v2",
        parameterPolicyVersion = "policy-v2",
        capabilities = setOf("vision", "tool-use")
    )

    private fun profile(
        modelId: String = "gemma-vision",
        resolvedLoadBoundValues: CanonicalParameterSet = CanonicalParameterSet.of(emptyMap()),
        hotExecutionValues: CanonicalParameterSet = CanonicalParameterSet.of(emptyMap()),
        modelBehaviorValues: CanonicalParameterSet = CanonicalParameterSet.of(emptyMap()),
        userOverrides: Set<String> = emptySet()
    ): ModelExecutionProfile {
        val runtimeIdentity = identity(modelId)
        return ModelExecutionProfile(
            modelId = runtimeIdentity.modelId,
            runtimeIdentity = runtimeIdentity,
            desiredLoadBoundValues = resolvedLoadBoundValues,
            resolvedLoadBoundValues = resolvedLoadBoundValues,
            hotExecutionValues = hotExecutionValues,
            desiredHotExecutionValues = hotExecutionValues,
            modelBehaviorValues = modelBehaviorValues,
            desiredModelBehaviorValues = modelBehaviorValues,
            profileId = "profile-1",
            revision = 1,
            userOverrides = userOverrides,
            resolvedAt = 1234L
        )
    }

    private fun manifest(
        runtime: ChatModelRuntime,
        visionProjectorPath: String? = null
    ) = ModelManifest(
        id = "model-1",
        displayName = "Model One",
        path = "/models/model.gguf",
        runtime = runtime,
        source = ModelSource.LOCAL,
        fileName = "model.gguf",
        sizeBytes = 1024L,
        sha256 = "model-sha",
        visionProjectorPath = visionProjectorPath
    )
}
