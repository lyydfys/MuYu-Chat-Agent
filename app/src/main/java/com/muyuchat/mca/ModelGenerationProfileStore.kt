package com.muyuchat.mca

import android.content.Context
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.LlamaAdvancedParams
import org.json.JSONObject

/**
 * Stable identity used for chat generation settings.
 *
 * Runtime/execution profiles already isolate load and device parameters.  This
 * store deliberately covers only user-facing generation semantics (sampling,
 * output budget and reasoning), so changing a chat model does not overwrite a
 * different model's preferred settings or native load profile.
 */
internal object ModelGenerationProfileKey {
    private const val LOCAL_PREFIX = "local:"
    private const val CLOUD_PREFIX = "cloud:"

    fun local(modelId: String): String = prefixed(LOCAL_PREFIX, modelId)

    fun cloud(modelId: String): String = prefixed(CLOUD_PREFIX, modelId)

    private fun prefixed(prefix: String, modelId: String): String {
        val clean = modelId.trim()
        require(clean.isNotEmpty()) { "Model id must not be blank." }
        return prefix + clean
    }
}

/** A model with no profile must never take another model's effective settings. */
internal fun freshModelParams(modelKey: String, systemPrompt: String): GenerationParams {
    val base = GenerationParams(systemPrompt = systemPrompt)
    return if (modelKey.startsWith("cloud:")) {
        base.copy(nPredict = GenerationPreferences.CLOUD_DEFAULT_OUTPUT_TOKENS)
    } else base
}

// Additive v1 extension. Older readers ignore these fields and keep the semantic profile.
internal fun GenerationParams.scopedModelJson(): JSONObject = toModelGenerationProfileJson()
    .put("load_settings_v1", JSONObject()
        .put("n_ctx", nCtx)
        .put("n_threads", nThreads)
        .put("history_limit", historyLimit)
        .put("chat_template_mode", chatTemplateMode))

internal fun restoreScopedModel(json: JSONObject, defaults: GenerationParams): GenerationParams {
    val settings = json.optJSONObject("load_settings_v1")
    val base = if (settings == null) defaults else defaults.copy(
        nCtx = settings.optInt("n_ctx", defaults.nCtx).takeIf { it > 0 } ?: defaults.nCtx,
        nThreads = settings.optInt("n_threads", defaults.nThreads).takeIf { it > 0 } ?: defaults.nThreads,
        historyLimit = settings.optInt("history_limit", defaults.historyLimit).coerceAtLeast(0),
        chatTemplateMode = settings.optString("chat_template_mode", defaults.chatTemplateMode)
    )
    return modelGenerationParamsFromJson(json, base)
}

/** Semantic fields persisted per model; persona/system text remains assistant-scoped. */
internal fun GenerationParams.toModelGenerationProfileJson(): JSONObject = JSONObject()
    .put("n_predict", nPredict.coerceAtLeast(1))
    .put("temperature", temperature)
    .put("top_k", topK)
    .put("top_p", topP)
    .put("min_p", minP)
    .put("repeat_penalty", repeatPenalty)
    .put("presence_penalty", presencePenalty)
    .put("frequency_penalty", frequencyPenalty)
    .apply {
        // Keep an explicit null so clearing a seed on one model does not
        // accidentally inherit a different model's seed on the next switch.
        put("seed", seed ?: JSONObject.NULL)
        put("stop_words", org.json.JSONArray(stopWords))
        put("reasoning_mode", reasoningMode.name.lowercase())
        put("hide_reasoning", hideReasoning)
        // Native execution choices are model-scoped as well.  Keep the advanced
        // object here so a GGUF model's CPU/GPU/custom layer policy survives a
        // switch to another model and back.
        put(
            "advanced_json",
            runCatching { JSONObject(advancedJson.ifBlank { "{}" }) }
                .getOrElse { JSONObject() }
        )
    }

/**
 * Restores a model profile on top of [defaults].  Load-bound fields and the
 * current assistant's system prompt are intentionally retained from defaults.
 */
internal fun modelGenerationParamsFromJson(
    json: JSONObject,
    defaults: GenerationParams
): GenerationParams {
    val parsed = GenerationParams.fromJson(json, defaults)
    val profileSeed = when {
        !json.has("seed") -> defaults.seed
        json.isNull("seed") -> null
        else -> json.optInt("seed")
    }
    return defaults.copy(
        nPredict = parsed.nPredict,
        temperature = parsed.temperature,
        topK = parsed.topK,
        topP = parsed.topP,
        minP = parsed.minP,
        repeatPenalty = parsed.repeatPenalty,
        presencePenalty = parsed.presencePenalty,
        frequencyPenalty = parsed.frequencyPenalty,
        seed = profileSeed,
        stopWords = parsed.stopWords,
        reasoningMode = parsed.reasoningMode,
        hideReasoning = parsed.hideReasoning,
        advancedJson = if (json.has("advanced_json")) parsed.advancedJson else defaults.withoutInheritedModelLoadChoices().advancedJson
    )
}

internal data class ModelGenerationProfileDocument(
    val schema: String = SCHEMA,
    val updatedAt: Long,
    val paramsJson: JSONObject
) {
    fun toJson(): JSONObject = JSONObject()
        .put("schema", SCHEMA)
        .put("updatedAt", updatedAt)
        .put("params", paramsJson)

    companion object {
        const val SCHEMA = "mca.model.generation.profile.v1"

        fun fromJson(json: JSONObject): ModelGenerationProfileDocument? {
            if (json.optString("schema", SCHEMA) != SCHEMA) return null
            val params = json.optJSONObject("params") ?: return null
            return ModelGenerationProfileDocument(
                updatedAt = json.optLong("updatedAt", 0L).coerceAtLeast(0L),
                paramsJson = JSONObject(params.toString())
            )
        }
    }
}

private val inheritedModelLoadAdvancedFields = setOf(
    "geniex_compute_unit",
    LlamaAdvancedParams.KEY_MOE_CACHE_MIB,
    LlamaAdvancedParams.KEY_MOE_CACHE_ELASTIC,
    "n_gpu_layers",
    "n_cpu_moe",
    "split_mode",
    "main_gpu",
    "spec_type",
    "spec_draft_n_max"
)

/**
 * A new model does not inherit model-scoped load choices from the previously selected model:
 * a GenieX compute unit, or a sparse-MoE expert cache size meant for another model. The
 * adaptive execution profile supplies the new model's own defaults. Other advanced values
 * such as `n_batch` are preserved. Draft settings belong to the paired target only.
 */
internal fun GenerationParams.withoutInheritedModelLoadChoices(): GenerationParams {
    val advanced = runCatching { JSONObject(advancedJson) }.getOrNull() ?: return this
    val removed = inheritedModelLoadAdvancedFields.filterTo(linkedSetOf()) { advanced.has(it) }
    if (removed.isEmpty()) return this
    removed.forEach(advanced::remove)
    return copy(advancedJson = advanced.toString())
}

/**
 * Small SharedPreferences-backed store.  It is intentionally independent from
 * [ModelRuntimeProfileStore], whose identity is tied to native execution and
 * device capability rather than user sampling preferences.
 */
internal class ModelGenerationProfileStore(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    // The chat projection reads once per model per frame. Cache only the current
    // preferences document and invalidate on any write, including backup restore.
    private var cachedRaw: String? = null
    private var cachedProfiles: Map<String, ModelGenerationProfileDocument> = emptyMap()

    fun load(modelKey: String, defaults: GenerationParams): GenerationParams = synchronized(lock) {
        val base = freshModelParams(modelKey, defaults.systemPrompt)
        val document = currentProfiles()[modelKey] ?: return@synchronized base
        runCatching { restoreScopedModel(document.paramsJson, base) }.getOrDefault(base)
    }

    /** Restore legacy global values only for the previously selected model during startup. */
    fun restoreAtStartup(modelKey: String, legacy: GenerationParams, fields: Set<String>): GenerationParams =
        synchronized(lock) {
            val profiles = readProfiles()
            val existing = profiles[modelKey]
            if (existing == null && profiles.isNotEmpty()) return@synchronized loadOrCreate(modelKey, legacy)
            if (existing?.paramsJson?.has("load_settings_v1") == true) return@synchronized load(modelKey, legacy)
            val restored = existing?.let { modelGenerationParamsFromJson(it.paramsJson, legacy) }
                ?: legacy.withoutInheritedModelLoadChoices()
            val migrated = restored.scopedModelJson()
            existing?.paramsJson?.optJSONArray("execution_edits_v1")?.let { migrated.put("execution_edits_v1", it) }
            migrated.put("runtime_edits_v1", org.json.JSONArray(fields.sorted()))
            profiles[modelKey] = ModelGenerationProfileDocument(updatedAt = System.currentTimeMillis(), paramsJson = migrated)
            writeProfiles(profiles)
            restored
        }

    /** New models always start from their own backend defaults. */
    fun loadOrCreate(modelKey: String, defaults: GenerationParams): GenerationParams = synchronized(lock) {
        val profiles = readProfiles()
        val existing = profiles[modelKey]
        val base = freshModelParams(modelKey, defaults.systemPrompt)
        if (existing != null) {
            return@synchronized runCatching {
                restoreScopedModel(existing.paramsJson, base)
            }.getOrDefault(base)
        }
        val initial = base
        profiles[modelKey] = ModelGenerationProfileDocument(
            updatedAt = System.currentTimeMillis(),
            paramsJson = initial.scopedModelJson()
        )
        writeProfiles(profiles)
        initial
    }

    fun save(modelKey: String, params: GenerationParams) = synchronized(lock) {
        val profiles = readProfiles()
        val previous = profiles[modelKey]?.paramsJson
        val base = freshModelParams(modelKey, params.systemPrompt)
        val before = previous?.let { restoreScopedModel(it, base) } ?: base
        val fields = previous?.runtimeEdits().orEmpty() + runtimeParameterChanges(before, params)
        profiles[modelKey] = ModelGenerationProfileDocument(
            updatedAt = System.currentTimeMillis(),
            paramsJson = params.scopedModelJson().recordAccelerationEdits(previous)
                .put("runtime_edits_v1", org.json.JSONArray(fields.sorted()))
        )
        writeProfiles(profiles)
    }

    private fun JSONObject.runtimeEdits(): Set<String> {
        val fields = optJSONArray("runtime_edits_v1") ?: return modelAccelerationEdits(this)
        return (0 until fields.length()).mapNotNull { fields.optString(it).takeIf(String::isNotBlank) }.toSet()
    }

    fun runtimeEditsFor(modelId: String): Set<String> = synchronized(lock) {
        currentProfiles()[ModelGenerationProfileKey.local(modelId)]?.paramsJson?.runtimeEdits().orEmpty()
    }

    fun accelerationEdits(modelId: String): Set<String> = synchronized(lock) {
        readProfiles()[ModelGenerationProfileKey.local(modelId)]?.paramsJson?.let(::modelAccelerationEdits).orEmpty()
    }

    fun contains(modelKey: String): Boolean = synchronized(lock) {
        readProfiles().containsKey(modelKey)
    }

    /** Copy an old local-model profile without overwriting an existing target choice. */
    fun migrateLocalModelIds(idMapping: Map<String, String>) = synchronized(lock) {
        val profiles = readProfiles()
        var changed = false
        idMapping.forEach { (oldId, newId) ->
            if (oldId == newId) return@forEach
            val oldKey = ModelGenerationProfileKey.local(oldId)
            val newKey = ModelGenerationProfileKey.local(newId)
            val old = profiles[oldKey] ?: return@forEach
            if (newKey !in profiles) {
                profiles[newKey] = old
                changed = true
            }
        }
        if (changed) writeProfiles(profiles, durable = true)
    }

    fun remove(modelKey: String) = synchronized(lock) {
        val profiles = readProfiles()
        if (profiles.remove(modelKey) != null) writeProfiles(profiles)
    }

    fun clear() = synchronized(lock) {
        preferences.edit().remove(PROFILES_KEY).apply()
    }

    private fun readProfiles() = currentProfiles().toMutableMap()

    private fun currentProfiles(): Map<String, ModelGenerationProfileDocument> {
        val raw = preferences.getString(PROFILES_KEY, null)
        if (raw != cachedRaw) {
            cachedProfiles = raw?.let(::decodeProfiles).orEmpty()
            cachedRaw = raw
        }
        return cachedProfiles
    }

    private fun decodeProfiles(raw: String): Map<String, ModelGenerationProfileDocument> {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return linkedMapOf()
        if (root.optString("schema", SCHEMA) != SCHEMA) return linkedMapOf()
        val values = root.optJSONObject("profiles") ?: return linkedMapOf()
        return linkedMapOf<String, ModelGenerationProfileDocument>().apply {
            values.keys().forEach { key ->
                ModelGenerationProfileDocument.fromJson(values.optJSONObject(key) ?: return@forEach)
                    ?.let { put(key, it) }
            }
        }
    }

    private fun writeProfiles(profiles: Map<String, ModelGenerationProfileDocument>, durable: Boolean = false) {
        val values = JSONObject()
        profiles.forEach { (key, document) -> values.put(key, document.toJson()) }
        val edit = preferences.edit()
            .putString(
                PROFILES_KEY,
                JSONObject().put("schema", SCHEMA).put("profiles", values).toString()
            )
        if (durable) check(edit.commit()) { "Model generation profile migration was not persisted." }
        else edit.apply()
    }

    companion object {
        private const val PREFERENCES_NAME = "mca_model_generation_profiles_v1"
        private const val PROFILES_KEY = "profiles_json"
        private const val SCHEMA = "mca.model.generation.profiles.v1"
    }
}
