package com.muyuchat.mca

import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.LlamaCppRuntimeParameterAdapter
import com.muyuchat.core.engine.LoadParams
import com.muyuchat.core.engine.LocalChatRuntime
import com.muyuchat.core.engine.ModelExecutionProfile
import com.muyuchat.core.engine.ParameterFieldPolicyRegistry
import com.muyuchat.core.engine.ParameterMutability
import com.muyuchat.core.modelstore.ChatModelRuntime
import com.muyuchat.core.modelstore.ModelManifest
import org.json.JSONObject

/**
 * Merging and comparing execution profiles: pure functions over `GenerationParams`,
 * `ModelExecutionProfile` and `ModelManifest`.
 *
 * These four moved together because they are one computation with **no owner state at all** -- no
 * `_uiState` read, no field, no coroutine -- so the extraction needs no port and the ViewModel keeps
 * four one-line forwarders. Splitting them would put `mergeExecutionProfile` in one file and the
 * diff that decides whether a merge is even needed in another, which is how the two drift apart.
 *
 * The bodies are the originals, verbatim. `toLoadParams` stays an extension on `ModelManifest`
 * because that is how its callers read it.
 *
 * **The names are deliberately different from the ViewModel members they replace.** A same-named
 * member would *shadow* these top-level functions inside the class, so the forwarder left behind
 * would call itself -- a silent infinite recursion. Kotlin has no way to qualify a top-level
 * extension call, so renaming is the only safe form here.
 */

// The model picker saves a choice for an unloaded model without editing global preferences.
private const val GENIEX_UNIT = "geniex_compute_unit"

private fun GenerationParams.genieXUnit(): String? =
    runtimeParameterDocument(this).optString(GENIEX_UNIT)
        .takeIf { it in setOf("cpu", "gpu", "npu", "hybrid") }

internal fun modelLoadOverrideFields(
    runtime: LocalChatRuntime,
    params: GenerationParams,
    overrides: Set<String>
): Set<String> {
    if (runtime != LocalChatRuntime.GENIEX_LLAMA_CPP) return overrides
    return if (params.genieXUnit() != null) overrides + GENIEX_UNIT else overrides
}

/** Builds the loader parameters for this model, resolving the vision projector only for llama.cpp. */
internal fun ModelManifest.buildLoadParamsFor(params: GenerationParams): LoadParams =
    LoadParams(
        nCtx = params.nCtx,
        nThreads = params.nThreads,
        advancedJson = params.advancedJson,
        visionProjectorPath = if (runtime == ChatModelRuntime.LLAMA_CPP) {
            resolveVisionProjectorPath(path, visionProjectorPath)
        } else {
            null
        }
    )

private val profileFieldPolicies = ParameterFieldPolicyRegistry()

/**
 * Folds a committed execution profile's resolved values into the live generation parameters.
 *
 * The active profile is the only authority for model-execution fields in an ordinary request.
 * A caller's advanced document can still carry load-bound values inherited from another model
 * (for example `moe_cache_mib` / `moe_cache_elastic` after leaving a sparse-MoE model, or a
 * saved GenieX compute unit that an older profile did not load). Such a value is not governed
 * by this profile and would reach preflight as an unauthorized load-bound change, making every
 * ordinary request fail with `model_reload_required` until the user finds a way to clear it.
 * Drop ungoverned load-bound keys from the merged request; explicit changes are handled by the
 * pending-profile transaction instead.
 */
internal fun mergedExecutionProfile(
    generation: GenerationParams,
    profile: ModelExecutionProfile
): GenerationParams {
    val merged = GenerationParams.fromJson(
        profile.resolvedLoadBoundValues
            .plus(profile.hotExecutionValues)
            .plus(profile.modelBehaviorValues)
            .toJsonObject(),
        generation
    )
    val governed = profile.resolvedLoadBoundValues.fields +
        profile.hotExecutionValues.fields +
        profile.modelBehaviorValues.fields
    val advanced = runCatching { JSONObject(merged.advancedJson) }.getOrNull() ?: return merged
    val runtimePolicies = profileFieldPolicies.forRuntime(profile.runtimeIdentity)
    var removed = false
    advanced.keys().asSequence().toList().forEach { field ->
        if (field !in governed && runtimePolicies.policy(field).mutability == ParameterMutability.LOAD_BOUND) {
            advanced.remove(field)
            removed = true
        }
    }
    return if (removed) merged.copy(advancedJson = advanced.toString()) else merged
}

/**
 * Merges the user's requested overrides into the base profile, limited to the fields the profile is
 * authoritative for.
 *
 * Returns `base` unchanged when no authoritative field was overridden, and also when the merge left
 * both signatures identical -- so a no-op edit does not look like a new profile.
 */
internal fun mergeUserRequestedIntoProfile(
    base: ModelExecutionProfile,
    requested: ModelExecutionProfile,
    authoritativeFields: Set<String>
): ModelExecutionProfile {
    require(base.runtimeIdentity.identityHash == requested.runtimeIdentity.identityHash) {
        "用户参数候选与当前运行身份不一致"
    }
    val selected = requested.userOverrides.intersect(authoritativeFields)
    if (selected.isEmpty()) return base
    // The llama adapter resolves the draft limit to zero when MTP is switched off.
    // Carry that dependent value across a partial edit without claiming a user override
    // or replacing unrelated tuning values with the new request's defaults.
    val resolvedFields = if (
        base.runtimeIdentity.runtime == LocalChatRuntime.LLAMA_CPP &&
        "spec_type" in selected && requested.resolvedLoadBoundValues.value("spec_type") == "none"
    ) selected + "spec_draft_n_max" else selected
    val merged = requested.copy(
        desiredLoadBoundValues = base.desiredLoadBoundValues.plus(
            requested.desiredLoadBoundValues.only(selected)
        ),
        resolvedLoadBoundValues = base.resolvedLoadBoundValues.plus(
            requested.resolvedLoadBoundValues.only(resolvedFields)
        ),
        hotExecutionValues = base.hotExecutionValues.plus(
            requested.hotExecutionValues.only(selected)
        ),
        desiredHotExecutionValues = base.desiredHotExecutionValues.plus(
            requested.desiredHotExecutionValues.only(selected)
        ),
        modelBehaviorValues = base.modelBehaviorValues.plus(
            requested.modelBehaviorValues.only(selected)
        ),
        desiredModelBehaviorValues = base.desiredModelBehaviorValues.plus(
            requested.desiredModelBehaviorValues.only(selected)
        ),
        userOverrides = base.userOverrides + selected,
        quarantinedOverrides = (base.quarantinedOverrides + requested.quarantinedOverrides)
            .distinctBy { it.field }
    ).normalizedExpertPlacement()
    return if (merged.resolvedLoadSignature.digest == base.resolvedLoadSignature.digest &&
        merged.committedExecutionSignature.digest == base.committedExecutionSignature.digest
    ) {
        base
    } else {
        merged
    }
}

/**
 * Both partial overrides and older profiles can combine a cache from one
 * configuration with CPU expert layers from another. Reapply the adapter to
 * the complete placement before signing. Keep the user request for editing.
 */
internal fun ModelExecutionProfile.normalizedExpertPlacement(): ModelExecutionProfile {
    if (runtimeIdentity.runtime != LocalChatRuntime.LLAMA_CPP) return this
    val current = resolvedLoadBoundValues
    // A partial profile (e.g. just an MTP edit) does not select a backend.
    if ("n_gpu_layers" !in current.fields) return this
    if (((current.value("moe_cache_mib") as? Number)?.toInt() ?: 0) <= 0) return this
    val normalized = LlamaCppRuntimeParameterAdapter()
        .resolveLoadProfile(runtimeIdentity, runtimeValuesJson().toString(), profileId, revision)
        .profile.resolvedLoadBoundValues
    val placement = setOf("n_cpu_moe", "moe_cache_mib", "n_ubatch", "n_batch", "n_parallel", "mmap", "mlock")
    val effective = current.plus(normalized.only(placement.intersect(current.fields)))
    return if (current.differences(effective).isEmpty()) this else copy(resolvedLoadBoundValues = effective)
}

/**
 * True when the requested generation parameters differ from the active profile on any field the
 * profile governs. Null active profile means "nothing to compare against", which is not a difference.
 */
internal fun profileDiffersFrom(
    requested: GenerationParams,
    active: ModelExecutionProfile?
): Boolean {
    active ?: return false
    val requestedLoad = LoadParams(
        nCtx = requested.nCtx,
        nThreads = requested.nThreads,
        advancedJson = requested.advancedJson
    ).toJson().let(::JSONObject)
    val effective = active.resolvedLoadBoundValues
        .plus(active.hotExecutionValues)
        .plus(active.modelBehaviorValues)
        .toJsonObject()
    if (active.runtimeIdentity.runtime == LocalChatRuntime.GENIEX_LLAMA_CPP) {
        val unit = requested.genieXUnit()
        if (unit != null && unit != effective.optString(GENIEX_UNIT, "hybrid")) return true
    }
    val governedFields = active.resolvedLoadBoundValues.fields +
        active.hotExecutionValues.fields + active.modelBehaviorValues.fields
    return governedFields.any { field ->
        requestedLoad.has(field) &&
            canonicalJsonValue(requestedLoad.opt(field)) != canonicalJsonValue(effective.opt(field))
    }
}
