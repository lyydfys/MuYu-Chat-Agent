package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import org.json.JSONArray
import org.json.JSONObject

/**
 * Appends Tavern's `assistant_prefill` as a trailing assistant turn. Request-scoped only: the
 * persisted chat never receives this message, and the model continues from its text.
 */
internal fun List<ChatMessage>.withAssistantPrefill(prefill: String?): List<ChatMessage> {
    val content = prefill?.trim().orEmpty()
    if (content.isBlank()) return this
    return this + ChatMessage(role = Role.ASSISTANT, content = content)
}

/**
 * Tavern's `wrap_in_quotes` wraps user turns. System/assistant turns and image-bearing turns are
 * left alone, and already-quoted content is not double-quoted.
 */
internal fun List<ChatMessage>.withPresetUserQuotes(enabled: Boolean): List<ChatMessage> {
    if (!enabled) return this
    return map { message ->
        if (message.role != Role.USER ||
            message.content.isBlank() ||
            message.imageAttachments.isNotEmpty()
        ) {
            message
        } else {
            val trimmed = message.content.trim()
            if (trimmed.length >= 2 && trimmed.startsWith('"') && trimmed.endsWith('"')) {
                message
            } else {
                message.copy(content = "\"${message.content}\"")
            }
        }
    }
}

/**
 * Structured Tavern prompt bundle: the part of a SillyTavern chat-completion preset that decides
 * *what* is sent, not just the sampler.
 *
 * `prompts` is stored in `prompt_order` order with disabled rows removed at import time. Marker rows
 * keep their identity so the renderer can place MCA's world-book text at Tavern's
 * `worldInfoBefore` / `worldInfoAfter` anchors; `chatHistory` and the character-card markers are
 * structural (their content already exists as chat messages / the assistant system prompt).
 */
internal data class TavernPresetPromptBundleEntry(
    val identifier: String,
    val content: String,
    val role: String = "system",
    val marker: Boolean = false,
    val enabled: Boolean = true,
    val injectionDepth: Int = 0,
    /** Tavern `injection_position`: 0 relative, 1 absolute (insert at [injectionDepth]). */
    val injectionPosition: Int = 0
) {
    val injectAtDepth: Boolean
        get() = injectionPosition == 1
}

internal data class TavernPresetPromptBundle(
    val entries: List<TavernPresetPromptBundleEntry> = emptyList(),
    val systemPrompt: String? = null,
    val jailbreakPrompt: String? = null,
    /** Tavern `assistant_prefill`: a trailing assistant turn the model continues from. */
    val assistantPrefill: String? = null,
    /** Tavern `wrap_in_quotes`: quote user turns when building the prompt. */
    val wrapInQuotes: Boolean = false,
    /** Tavern `use_sysprompt`: when false the character-card system prompt is not sent. */
    val useSysprompt: Boolean = true,
    /**
     * Tavern `continue_prefill`: keep the assistant prefill when the user continues a partial
     * answer instead of regenerating it. Defaults to true, Tavern's own default.
     */
    val continuePrefill: Boolean = true
) {
    val isEmpty: Boolean
        get() = entries.none { it.content.isNotBlank() } &&
            systemPrompt.isNullOrBlank() &&
            jailbreakPrompt.isNullOrBlank() &&
            assistantPrefill.isNullOrBlank()
}

internal data class TavernPresetRenderedPrompt(
    val text: String,
    val includesWorldBook: Boolean
)

/**
 * A request-scoped preset prompt, already macro-expanded for this turn.
 *
 * Rendering is a separate step because the world-book selection only exists inside
 * [ChatContextComposer]; the preset either places that text at its own anchor or receives it at the
 * end, but it is never duplicated.
 */
internal data class TavernPresetPromptPlan(
    val presetName: String,
    val systemPrompt: String?,
    val jailbreakPrompt: String?,
    val entries: List<TavernPresetPromptBundleEntry>,
    /** Trailing assistant turn, appended to the request messages but never persisted. */
    val assistantPrefill: String? = null,
    /** Tavern `wrap_in_quotes`: quote user turns in this request. */
    val wrapInQuotes: Boolean = false,
    /** Tavern `use_sysprompt`: false omits the character-card system prompt for this request. */
    val useSysprompt: Boolean = true,
    /** Tavern `continue_prefill`: keep the preset prefill when continuing a partial answer. */
    val continuePrefill: Boolean = true
) {
    /**
     * Prompts Tavern marks as absolute-depth injections. They travel as request messages rather
     * than system text, exactly like `@depth` world-book entries.
     */
    fun depthInjections(): List<WorldBookDepthInjection> = entries
        .filter { it.enabled && !it.marker && it.injectAtDepth && it.content.isNotBlank() }
        .map { entry ->
            WorldBookDepthInjection(
                entryId = "preset:${entry.identifier}",
                bookId = "preset:$presetName",
                content = entry.content,
                role = entry.role,
                depth = entry.injectionDepth
            )
        }

    fun render(
        worldBookContext: String,
        maxChars: Int,
        /** When false the caller places [systemPrompt] before the role card instead of in the block. */
        includeSystemPrompt: Boolean = true
    ): TavernPresetRenderedPrompt {
        val parts = mutableListOf<String>()
        if (includeSystemPrompt) {
            systemPrompt?.takeIf { it.isNotBlank() }?.let(parts::add)
        }
        var worldBookInserted = false
        var worldBookPlaced = false

        fun placeWorldBook() {
            if (worldBookPlaced || worldBookContext.isBlank()) return
            parts += worldBookContext
            worldBookPlaced = true
            worldBookInserted = true
        }

        entries.forEach { entry ->
            if (!entry.enabled || entry.injectAtDepth) return@forEach
            val identifier = entry.identifier.lowercase()
            if (entry.marker) {
                when {
                    identifier.contains("worldinfo") -> placeWorldBook()
                    identifier == "chathistory" -> Unit
                    // Character-card markers already exist in the assistant system prompt; the
                    // dialogue-example markers have no equivalent persisted turn list here.
                    else -> Unit
                }
                return@forEach
            }
            entry.content.trim().takeIf { it.isNotBlank() }?.let(parts::add)
        }
        jailbreakPrompt?.takeIf { it.isNotBlank() }?.let(parts::add)
        if (worldBookContext.isNotBlank() && !worldBookPlaced) {
            parts += worldBookContext
            worldBookInserted = true
        }

        val text = parts.joinToString("\n\n").trim()
        if (text.isEmpty()) return TavernPresetRenderedPrompt("", includesWorldBook = false)
        val limit = maxChars.coerceAtLeast(1_024)
        val bounded = if (text.length <= limit) {
            text
        } else {
            text.take(limit) + "\n\n[预设提示已按上下文预算截断]"
        }
        return TavernPresetRenderedPrompt(bounded, includesWorldBook = worldBookInserted)
    }
}

internal object TavernPresetPromptBundleCodec {
    /** JSON key stored beside the sampler values in a preset's `paramsJson`. */
    const val PARAMS_KEY: String = "tavern_prompt_bundle"
    const val SCHEMA: String = "mca.tavern.prompt_bundle.v1"

    private const val MAX_ENTRIES = 256
    private const val MAX_ENTRY_CHARS = 16_000
    private const val MAX_TOTAL_CHARS = 64_000

    fun fromPresetRoot(root: JSONObject): TavernPresetPromptBundle? {
        val prompts = root.optJSONArray("prompts") ?: return null
        val byIdentifier = linkedMapOf<String, JSONObject>()
        for (index in 0 until prompts.length()) {
            val item = prompts.optJSONObject(index) ?: continue
            val identifier = item.optString("identifier")
                .ifBlank { item.optString("id") }
                .ifBlank { "prompt_$index" }
            byIdentifier.putIfAbsent(identifier, item)
        }

        val ordered = orderedIdentifiers(root, byIdentifier.keys.toList())
        val entries = ordered.mapNotNull { (identifier, enabled) ->
            val item = byIdentifier[identifier] ?: return@mapNotNull null
            val content = item.optString("content").take(MAX_ENTRY_CHARS)
            val marker = item.optBoolean("marker", false) ||
                identifier.lowercase() in KNOWN_MARKERS
            if (!marker && content.isBlank()) return@mapNotNull null
            TavernPresetPromptBundleEntry(
                identifier = identifier,
                content = content,
                role = item.optString("role").takeIf { it.isNotBlank() } ?: "system",
                marker = marker,
                enabled = enabled,
                injectionDepth = item.optInt("injection_depth", 0).coerceIn(0, 9_999),
                injectionPosition = item.optInt("injection_position", 0).coerceIn(0, 1)
            )
        }.filter { it.enabled }.take(MAX_ENTRIES).fold(mutableListOf<TavernPresetPromptBundleEntry>()) { acc, entry ->
            val used = acc.sumOf { it.content.length }
            if (used + entry.content.length <= MAX_TOTAL_CHARS) acc += entry
            acc
        }

        val systemPrompt = root.optString("system_prompt").take(MAX_ENTRY_CHARS)
            .takeIf { it.isNotBlank() }
        val jailbreakPrompt = root.optString("jailbreak_prompt").take(MAX_ENTRY_CHARS)
            .takeIf { it.isNotBlank() }
        val assistantPrefill = root.optString("assistant_prefill").take(MAX_ENTRY_CHARS)
            .takeIf { it.isNotBlank() }
        val wrapInQuotes = root.optBoolean("wrap_in_quotes", false)
        val useSysprompt = !root.has("use_sysprompt") || root.optBoolean("use_sysprompt", true)
        val continuePrefill = !root.has("continue_prefill") || root.optBoolean("continue_prefill", true)
        val bundle = normalizeLegacyFields(entries, systemPrompt, jailbreakPrompt, assistantPrefill, wrapInQuotes, useSysprompt, continuePrefill)
        return bundle.takeUnless { it.isEmpty }
    }

    fun parseParamsJson(paramsJson: String): TavernPresetPromptBundle? {
        val root = runCatching { JSONObject(paramsJson) }.getOrNull() ?: return null
        if (!root.has(PARAMS_KEY)) return null
        val raw = root.opt(PARAMS_KEY)
        val bundleRoot = when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull()
            else -> null
        } ?: return null
        return fromBundleJson(bundleRoot)
    }

    fun fromBundleJson(root: JSONObject): TavernPresetPromptBundle? {
        val array = root.optJSONArray("entries") ?: return null
        val entries = buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(
                    TavernPresetPromptBundleEntry(
                        identifier = item.optString("identifier").ifBlank { "prompt_$index" },
                        content = item.optString("content").take(MAX_ENTRY_CHARS),
                        role = item.optString("role").ifBlank { "system" },
                        marker = item.optBoolean("marker", false),
                        enabled = !item.has("enabled") || item.optBoolean("enabled", true),
                        injectionDepth = item.optInt("injection_depth", 0).coerceIn(0, 9_999),
                        injectionPosition = item.optInt("injection_position", 0).coerceIn(0, 1)
                    )
                )
            }
        }.take(MAX_ENTRIES)
        val systemPrompt = root.optString("system_prompt").take(MAX_ENTRY_CHARS)
            .takeIf { it.isNotBlank() }
        val jailbreakPrompt = root.optString("jailbreak_prompt").take(MAX_ENTRY_CHARS)
            .takeIf { it.isNotBlank() }
        val assistantPrefill = root.optString("assistant_prefill").take(MAX_ENTRY_CHARS)
            .takeIf { it.isNotBlank() }
        val wrapInQuotes = root.optBoolean("wrap_in_quotes", false)
        val useSysprompt = !root.has("use_sysprompt") || root.optBoolean("use_sysprompt", true)
        val continuePrefill = !root.has("continue_prefill") || root.optBoolean("continue_prefill", true)
        return normalizeLegacyFields(entries, systemPrompt, jailbreakPrompt, assistantPrefill, wrapInQuotes, useSysprompt, continuePrefill)
            .takeUnless { it.isEmpty }
    }

    fun toJson(bundle: TavernPresetPromptBundle): String = JSONObject()
        .put("schema", SCHEMA)
        .put("entries", JSONArray().apply {
            bundle.entries.take(MAX_ENTRIES).forEach { entry ->
                put(
                    JSONObject()
                        .put("identifier", entry.identifier.take(128))
                        .put("content", entry.content.take(MAX_ENTRY_CHARS))
                        .put("role", entry.role.take(32))
                        .put("marker", entry.marker)
                        .put("enabled", entry.enabled)
                        .put("injection_depth", entry.injectionDepth)
                        .put("injection_position", entry.injectionPosition)
                )
            }
        })
        .put("system_prompt", bundle.systemPrompt?.take(MAX_ENTRY_CHARS) ?: "")
        .put("jailbreak_prompt", bundle.jailbreakPrompt?.take(MAX_ENTRY_CHARS) ?: "")
        .put("assistant_prefill", bundle.assistantPrefill?.take(MAX_ENTRY_CHARS) ?: "")
        .put("wrap_in_quotes", bundle.wrapInQuotes)
        .put("use_sysprompt", bundle.useSysprompt)
        .put("continue_prefill", bundle.continuePrefill)
        .toString()

    /** Compatibility path for presets imported before the structured bundle existed. */
    fun fromAppendix(appendix: String): TavernPresetPromptBundle? =
        appendix.takeIf { it.isNotBlank() }?.let {
            TavernPresetPromptBundle(
                entries = listOf(
                    TavernPresetPromptBundleEntry(
                        identifier = "appendix",
                        content = it.take(MAX_TOTAL_CHARS),
                        enabled = true
                    )
                )
            )
        }

    /**
     * Tavern presets carry both legacy `system_prompt`/`jailbreak_prompt` and entries with the
     * same text (`main`/`jailbreak`). Sending both duplicates the instruction; keep the entry and
     * drop the legacy field only when the normalized text is identical, so a genuinely different
     * legacy prompt still reaches the model.
     */
    private fun normalizeLegacyFields(
        entries: List<TavernPresetPromptBundleEntry>,
        systemPrompt: String?,
        jailbreakPrompt: String?,
        assistantPrefill: String? = null,
        wrapInQuotes: Boolean = false,
        useSysprompt: Boolean = true,
        continuePrefill: Boolean = true
    ): TavernPresetPromptBundle {
        val mainContent = entries.firstOrNull { it.identifier.equals("main", ignoreCase = true) }
            ?.content?.trim()
        val jailbreakContent = entries.firstOrNull { it.identifier.equals("jailbreak", ignoreCase = true) }
            ?.content?.trim()
        return TavernPresetPromptBundle(
            entries = entries,
            systemPrompt = systemPrompt?.takeUnless { it.trim() == mainContent },
            jailbreakPrompt = jailbreakPrompt?.takeUnless { it.trim() == jailbreakContent },
            assistantPrefill = assistantPrefill,
            wrapInQuotes = wrapInQuotes,
            useSysprompt = useSysprompt,
            continuePrefill = continuePrefill
        )
    }

    private fun orderedIdentifiers(
        root: JSONObject,
        fallback: List<String>
    ): List<Pair<String, Boolean>> {
        val order = linkedMapOf<String, Boolean>()
        val groups = root.optJSONArray("prompt_order")
        if (groups != null) {
            for (groupIndex in 0 until groups.length()) {
                val group = groups.optJSONObject(groupIndex) ?: continue
                val rows = group.optJSONArray("order") ?: continue
                for (rowIndex in 0 until rows.length()) {
                    val row = rows.optJSONObject(rowIndex) ?: continue
                    val identifier = row.optString("identifier")
                        .ifBlank { row.optString("id") }
                        .takeIf { it.isNotBlank() } ?: continue
                    val enabled = !row.has("enabled") || row.optBoolean("enabled", true)
                    order[identifier] = enabled
                }
            }
        }
        return if (order.isNotEmpty()) {
            order.map { it.key to it.value }
        } else {
            fallback.map { it to true }
        }
    }

    private val KNOWN_MARKERS = setOf(
        "worldinfobefore",
        "worldinfoafter",
        "chathistory",
        "chardescription",
        "charpersonality",
        "scenario",
        "enhancedefinitions",
        "dialogueexamples",
        "nsfw"
    )
}
