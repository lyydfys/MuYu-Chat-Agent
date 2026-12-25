package com.muyuchat.mca

import com.muyuchat.core.engine.ModelExecutionProfile
import org.json.JSONArray
import org.json.JSONObject

private val placement = setOf("n_gpu_layers", "main_gpu", "split_mode", "n_cpu_moe")
private val draft = setOf("spec_type", "spec_draft_n_max")
private val managed = placement + draft + setOf("moe_cache_mib", "moe_cache_elastic", "n_ubatch", "n_parallel")
private const val EDITS = "execution_edits_v1"

// Old presets may contain an entire copy of another model's advanced options.
// CPU and all-GPU sentinels are unambiguous backend choices; auto is not.
internal fun modelAccelerationEdits(document: JSONObject): Set<String> {
    val advanced = document.optJSONObject("advanced_json") ?: return emptySet()
    val edits = document.optJSONArray(EDITS)
    if (edits == null) return if (advanced.optInt("n_gpu_layers", -1) in setOf(0, -2)) {
        placement.filterTo(mutableSetOf(), advanced::has)
    } else emptySet()
    return managed.filterTo(mutableSetOf()) { key ->
        advanced.has(key) && (0 until edits.length()).any { edits.optString(it) == key }
    }
}

internal fun JSONObject.recordAccelerationEdits(previous: JSONObject?): JSONObject {
    val before = previous?.optJSONObject("advanced_json")
    val after = optJSONObject("advanced_json") ?: return this
    val changes = previous?.let(::modelAccelerationEdits).orEmpty().toMutableSet()
    managed.filterTo(changes) { after.has(it) && before?.opt(it) != after.opt(it) }
    changes.removeAll { !after.has(it) }
    if (after.has("n_gpu_layers") && after.optInt("n_gpu_layers") == -1) changes.removeAll(placement)
    return put(EDITS, JSONArray(changes.sorted()))
}

internal fun Set<String>.isMiniCpmPackage() =
    "minicpm5_lco_dspark" in this || "minicpm5_lco_hybrid" in this

internal fun packageLoadOverrides(
    capabilities: Set<String>, global: Set<String>, local: Set<String>
): Set<String> = if (capabilities.isMiniCpmPackage()) (global - managed) + local.intersect(managed) else global

internal fun ModelExecutionProfile.matchesPackageDefaults(defaults: ModelExecutionProfile, edits: Set<String>): Boolean {
    if (!runtimeIdentity.capabilities.isMiniCpmPackage()) return true
    if ("n_gpu_layers" in edits && resolvedLoadBoundValues.value("n_gpu_layers") == 0) return true
    return (managed - edits).all {
        resolvedLoadBoundValues.value(it) == defaults.resolvedLoadBoundValues.value(it)
    }
}
