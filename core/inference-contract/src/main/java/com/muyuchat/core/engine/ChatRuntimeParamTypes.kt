package com.muyuchat.core.engine

import org.json.JSONArray
import org.json.JSONObject

enum class LocalBackendFallbackPolicy(val wireName: String) {
    ALLOW_CPU("allow_cpu"),
    REQUIRE_REQUESTED_BACKEND("require_requested_backend")
}

data class LoadParams(
    val nCtx: Int = 8192,
    val nThreads: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(2) - 1,
    val mmap: Boolean = true,
    val mlock: Boolean = false,
    val visionProjectorPath: String? = null,
    val geniexComputeUnit: String? = null,
    val advancedJson: String = "{}",
    val fallbackPolicy: LocalBackendFallbackPolicy? = null
) {
    companion object {
        fun fromJson(json: String, defaults: LoadParams = LoadParams()): LoadParams {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return defaults
            return LoadParams(
                nCtx = root.optInt("n_ctx", defaults.nCtx),
                nThreads = root.optInt("n_threads", defaults.nThreads),
                mmap = root.optBoolean("mmap", defaults.mmap),
                mlock = root.optBoolean("mlock", defaults.mlock),
                fallbackPolicy = root.optString("fallback_policy").takeIf { it.isNotBlank() }?.let { value ->
                    requireNotNull(LocalBackendFallbackPolicy.entries.firstOrNull { it.wireName == value }) {
                        "Unsupported fallback_policy: $value"
                    }
                } ?: defaults.fallbackPolicy,
                visionProjectorPath = root.optString("mmproj_path", defaults.visionProjectorPath.orEmpty())
                    .takeIf { it.isNotBlank() },
                geniexComputeUnit = root.optString(
                    "geniex_compute_unit",
                    root.optString("compute_unit", defaults.geniexComputeUnit.orEmpty())
                ).trim().takeIf { it.isNotBlank() },
                advancedJson = LlamaAdvancedParams.collectFromRoot(root, defaults.advancedJson)
            )
        }
    }

    fun advancedValidationErrors(): List<String> =
        LlamaAdvancedParams.parse(advancedJson).errorMessages

    fun toJson(): String {
        val advanced = LlamaAdvancedParams.parse(advancedJson)
        return JSONObject()
            .put("n_ctx", nCtx)
            .put("n_threads", nThreads)
            .put("mmap", mmap)
            .put("mlock", mlock)
            .put("fallback_policy", fallbackPolicy?.wireName)
            .apply {
                // Valid advanced canonical values override the LoadParams defaults.
                advanced.putCanonicalFields(this)
                put("advanced_json", advanced.advancedJsonValue())
            if (!visionProjectorPath.isNullOrBlank()) {
                put("mmproj_path", visionProjectorPath)
            }
            if (!geniexComputeUnit.isNullOrBlank()) {
                put("geniex_compute_unit", geniexComputeUnit)
            }
        }
        .toString()
    }
}

/** Half of the window, floored at 512 and capped at the profile ceiling. */
fun defaultOutputBudget(nCtx: Int, ceiling: Int = MAX_OUTPUT_TOKENS): Int {
    val window = if (nCtx > 0) nCtx else 8192
    return (window / 2).coerceIn(MIN_OUTPUT_TOKENS, ceiling)
}

const val MIN_OUTPUT_TOKENS: Int = 512
/**
 * Upper bound accepted for `n_predict` / `max_tokens`.
 *
 * Long-output cloud models advertise hundreds of thousands of output tokens; the parameter model must
 * be able to carry such a request. This is a parse/validation ceiling, not a product limit — local
 * runtimes still clamp to what their context window can hold.
 */
const val MAX_OUTPUT_TOKENS: Int = 1_000_000

/** Upper bound accepted by [GenerationParams.historyLimit]; 0 means no explicit cap. */
const val MAX_HISTORY_LIMIT: Int = 512

data class GenerationParams(
    val nCtx: Int = 8192,
    /**
     * Output budget when nobody specified one.
     *
     * It follows the context window instead of a fixed 8192: a long-context model should not be
     * limited to a short answer, and a small window must never ask for more output than it can
     * hold. An explicit `n_predict`/`max_tokens` always wins (see [fromJson]).
     */
    val nPredict: Int = defaultOutputBudget(nCtx),
    /**
     * Maximum number of history messages (excluding durable/system/pinned messages and the
     * newest user turn) carried into one request. `0` keeps the previous behaviour: the whole
     * persisted conversation is offered to the budget/compression pipeline.
     *
     * This is a request-assembly policy, not a native load parameter: it never changes n_ctx or
     * model quality, it only bounds how much of the transcript is re-prefilled on every turn.
     */
    val historyLimit: Int = 0,
    val nThreads: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(2) - 1,
    val temperature: Float = 0.6f,
    val topK: Int = 20,
    val topP: Float = 0.95f,
    val minP: Float = 0.0f,
    val repeatPenalty: Float = 1.08f,
    val presencePenalty: Float = 0.0f,
    val frequencyPenalty: Float = 0.2f,
    val seed: Int? = null,
    val systemPrompt: String = "你是霂榆Chat Agent（MCA），一名运行在本机的离线助手。默认使用中文回答，回答要清晰、直接、自然。用户要求代码时，必须使用 Markdown 代码块并标注语言，代码块内保留正确换行和缩进。",
    val stopWords: List<String> = emptyList(),
    val chatTemplateMode: String = "auto",
    val advancedJson: String = "{}",
    val reasoningMode: ReasoningMode = ReasoningMode.OFF,
    val hideReasoning: Boolean = false
) {
    companion object {
        fun fromJson(json: String, defaults: GenerationParams = GenerationParams()): GenerationParams {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return defaults
            return fromJson(root, defaults)
        }

        fun fromJson(root: JSONObject, defaults: GenerationParams = GenerationParams()): GenerationParams =
            GenerationParams(
                // LiteRT-LM profiles call the context-length constructor field
                // `max_num_tokens`; it is the same value MCA exposes as
                // `n_ctx`.  Keep this alias in the generation parser because
                // profile merging passes the canonical load-bound map here.
                nCtx = root.optInt(
                    "n_ctx",
                    root.optInt("max_num_tokens", root.optInt("maxNumTokens", defaults.nCtx))
                ),
                // Preset first, model second: a preset that states a budget keeps it (the author's
                // number is respected), and only an unstated budget falls back to the local model's
                // window. Never a fixed 8192.
                nPredict = root.optInt("n_predict", root.optInt("max_tokens", 0)).takeIf { it > 0 }
                    ?: defaultOutputBudget(
                        root.optInt(
                            "n_ctx",
                            root.optInt("max_num_tokens", root.optInt("maxNumTokens", defaults.nCtx))
                        )
                    ),
                historyLimit = root.optInt("history_limit", defaults.historyLimit)
                    .coerceIn(0, MAX_HISTORY_LIMIT),
                nThreads = root.optInt("n_threads", defaults.nThreads),
                temperature = root.optDouble("temperature", defaults.temperature.toDouble()).toFloat(),
                topK = root.optInt("top_k", defaults.topK),
                topP = root.optDouble("top_p", defaults.topP.toDouble()).toFloat(),
                minP = root.optDouble("min_p", defaults.minP.toDouble()).toFloat(),
                repeatPenalty = root.optDouble(
                    "repeat_penalty",
                    root.optDouble("repetition_penalty", defaults.repeatPenalty.toDouble())
                ).toFloat(),
                presencePenalty = root.optDouble("presence_penalty", defaults.presencePenalty.toDouble()).toFloat(),
                frequencyPenalty = root.optDouble("frequency_penalty", defaults.frequencyPenalty.toDouble()).toFloat(),
                seed = if (root.has("seed") && !root.isNull("seed")) root.optInt("seed") else defaults.seed,
                systemPrompt = root.optString("system_prompt", defaults.systemPrompt),
                stopWords = root.optJSONArray("stop_words")?.toStringList()
                    ?: root.optJSONArray("stop")?.toStringList()
                    ?: defaults.stopWords,
                chatTemplateMode = root.optString("chat_template_mode", defaults.chatTemplateMode),
                advancedJson = LlamaAdvancedParams.collectFromRoot(root, defaults.advancedJson),
                reasoningMode = root.optReasoningMode(defaults.reasoningMode),
                hideReasoning = root.optBoolean("hide_reasoning", defaults.hideReasoning)
            )

        private fun JSONObject.optReasoningMode(default: ReasoningMode): ReasoningMode {
            val raw = optString("reasoning_mode", optString("thinking_mode", "")).trim()
            if (raw.isBlank()) {
                return if (has("enable_thinking")) {
                    if (optBoolean("enable_thinking", default != ReasoningMode.OFF)) ReasoningMode.STANDARD else ReasoningMode.OFF
                } else {
                    default
                }
            }
            return when (raw.lowercase()) {
                "off", "none", "disable", "disabled", "false", "关闭" -> ReasoningMode.OFF
                "advanced", "deep", "high", "进阶", "深度" -> ReasoningMode.ADVANCED
                "standard", "normal", "default", "true", "标准" -> ReasoningMode.STANDARD
                else -> ReasoningMode.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: default
            }
        }

    }

    fun effectiveNPredict(): Int {
        val reasoningFloor = when (reasoningMode) {
            ReasoningMode.OFF -> nPredict
            ReasoningMode.STANDARD -> 2048
            ReasoningMode.ADVANCED -> 8192
        }
        return nPredict
            .coerceAtLeast(reasoningFloor)
            .coerceAtLeast(1)
    }

    fun effectiveThinkingBudget(): Int = when (reasoningMode) {
        ReasoningMode.OFF -> 0
        ReasoningMode.STANDARD -> 192
        ReasoningMode.ADVANCED -> 1536
    }

    fun advancedValidationErrors(): List<String> =
        LlamaAdvancedParams.parse(advancedJson).errorMessages

    fun toJson(): String {
        val advanced = LlamaAdvancedParams.parse(advancedJson)
        return JSONObject()
            .put("n_ctx", nCtx)
            .put("n_predict", effectiveNPredict())
            .put("history_limit", historyLimit)
            .put("n_threads", nThreads)
            .put("temperature", temperature)
            .put("top_k", topK)
            .put("top_p", topP)
            .put("min_p", minP)
            .put("repeat_penalty", repeatPenalty)
            .put("repetition_penalty", repeatPenalty)
            .put("presence_penalty", presencePenalty)
            .put("frequency_penalty", frequencyPenalty)
            .put("seed", seed)
            .put("system_prompt", systemPrompt)
            .put("stop_words", JSONArray(stopWords))
            .put("chat_template_mode", chatTemplateMode)
            .put("reasoning_mode", reasoningMode.name.lowercase())
            .put("enable_thinking", reasoningMode != ReasoningMode.OFF && !hideReasoning)
            .put("thinking_budget", effectiveThinkingBudget())
            .put("hide_reasoning", hideReasoning || reasoningMode == ReasoningMode.OFF)
            .apply {
                advanced.putCanonicalFields(this)
                put("advanced_json", advanced.advancedJsonValue())
            }
            .toString()
    }
}
