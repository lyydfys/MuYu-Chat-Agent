package com.muyuchat.mca.agent.routing

import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.runtime.run.EXPAND_TOOLS_TOOL_KEY
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Pure compact-stub rendering, token estimation, context compaction, and expansion-trigger
 * parsing helpers extracted from [AgentDynamicToolSelector] with 100% behavior parity.
 */
internal object AgentDynamicToolStubs {

    private const val MAX_STUB_SUMMARY_CHARS: Int = 72
    private const val MAX_STUB_ARGS: Int = 6

    private fun canonicalOrder(): Comparator<AgentToolDescriptor> =
        compareBy<AgentToolDescriptor> { AgentDynamicToolSelector.groupOf(it).ordinal }
            .thenBy { it.toolKey }

    /**
     * Zero-regex parser extracting valid catalog tool keys mentioned in a `ProtocolError` hint
     * or assistant expansion message. Returns keys in canonical sorted order.
     */
    fun parseRequestedTools(hintText: String?, catalogToolKeys: Set<String>): Set<String> {
        if (hintText.isNullOrBlank() || catalogToolKeys.isEmpty()) return emptySet()
        val canonicalByLower = HashMap<String, String>(catalogToolKeys.size * 2 + 1)
        for (key in catalogToolKeys) canonicalByLower[key.lowercase(Locale.ROOT)] = key
        val matched = LinkedHashSet<String>()
        val len = hintText.length
        var i = 0
        while (i < len) {
            if (!isToolKeyChar(hintText[i])) { i++; continue }
            val start = i
            while (i < len && isToolKeyChar(hintText[i])) i++
            var end = i
            while (end > start && (hintText[end - 1] == '.' || hintText[end - 1] == ':')) end--
            var tokStart = start
            while (tokStart < end && (hintText[tokStart] == '.' || hintText[tokStart] == ':')) tokStart++
            if (tokStart < end) {
                val tokenLower = hintText.substring(tokStart, end).lowercase(Locale.ROOT)
                val exact = canonicalByLower[tokenLower]
                if (exact != null) {
                    matched.add(exact)
                } else {
                    var colon = tokenLower.indexOf(':')
                    while (colon >= 0 && colon + 1 < tokenLower.length) {
                        val suffix = canonicalByLower[tokenLower.substring(colon + 1)]
                        if (suffix != null) { matched.add(suffix); break }
                        colon = tokenLower.indexOf(':', colon + 1)
                    }
                }
            }
        }
        return if (matched.size <= 1) matched else matched.sorted().toCollection(LinkedHashSet())
    }

    fun canonicalizeToCatalog(requested: Set<String>, catalogKeys: Set<String>): Set<String> {
        if (requested.isEmpty() || catalogKeys.isEmpty()) return emptySet()
        val byLower = HashMap<String, String>(catalogKeys.size * 2 + 1)
        for (key in catalogKeys) byLower[key.lowercase(Locale.ROOT)] = key
        val out = LinkedHashSet<String>()
        for (raw in requested) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            val exact = if (trimmed in catalogKeys) trimmed else byLower[trimmed.lowercase(Locale.ROOT)]
            if (exact != null) out += exact
        }
        return out
    }

    fun renderStubEntries(entries: List<ToolDisclosureEntry>): String {
        if (entries.isEmpty()) return ""
        val order = canonicalOrder()
        val ordered = entries
            .distinctBy { it.descriptor.toolKey }
            .sortedWith { a, b -> order.compare(a.descriptor, b.descriptor) }
        return buildString {
            append("[TOOLS_STUBS_EXPANDABLE]\n")
            for (entry in ordered) {
                append(entry.renderedText.ifBlank { formatCompactStub(entry.descriptor, entry.group) }).append('\n')
            }
            append("To expand a stub schema, emit its exact toolKey or request it via ")
            append(EXPAND_TOOLS_TOOL_KEY)
            append(" / error hint.")
        }
    }

    fun renderStableToolManifest(result: DynamicToolSelectionResult): String {
        val order = canonicalOrder()
        val expandedOrdered = result.expandedEntries
            .distinctBy { it.descriptor.toolKey }
            .sortedWith { a, b -> order.compare(a.descriptor, b.descriptor) }
        val stubSection = renderStubEntries(result.stubEntries)
        return buildString {
            append("[TOOLS_FULL]\n")
            for (entry in expandedOrdered) {
                append(entry.renderedText.ifBlank { formatFullSchema(entry.descriptor, entry.group) }).append('\n')
            }
            if (stubSection.isNotEmpty()) append(stubSection)
        }.trimEnd()
    }

    fun buildStablePromptPrefix(
        staticRules: String,
        selection: DynamicToolSelectionResult,
        dynamicTurnState: String,
        tokenizer: ((String) -> Int)? = null
    ): StablePromptSections {
        val staticPrefix = staticRules.replace("\r\n", "\n").trim()
        val toolSection = renderStableToolManifest(selection)
        val dynamicSuffix = dynamicTurnState.replace("\r\n", "\n").trim()
        val stableBlock = if (staticPrefix.isEmpty()) toolSection else "$staticPrefix\n\n$toolSection"
        val combined = if (dynamicSuffix.isEmpty()) stableBlock else "$stableBlock\n\n[TURN_STATE]\n$dynamicSuffix"
        return StablePromptSections(
            staticPrefix,
            toolSection,
            dynamicSuffix,
            combined,
            measureTokens(stableBlock, tokenizer),
            measureTokens(dynamicSuffix, tokenizer)
        )
    }

    fun compactDuplicateObservations(observations: List<String>, maxKeepUnique: Int = 6): List<String> {
        if (observations.isEmpty() || maxKeepUnique <= 0) return emptyList()
        val collapsed = ArrayList<String>(observations.size)
        var current = observations[0]
        var count = 1
        for (i in 1 until observations.size) {
            val next = observations[i]
            if (next == current) {
                count++
            } else {
                collapsed += if (count > 1) "$current [x$count]" else current
                current = next
                count = 1
            }
        }
        collapsed += if (count > 1) "$current [x$count]" else current
        return if (collapsed.size <= maxKeepUnique) collapsed else collapsed.takeLast(maxKeepUnique)
    }

    fun deduplicateToolResultSummaries(entries: List<Pair<String, String>>): List<Pair<String, String>> {
        if (entries.size <= 1) return entries
        val latestIndex = HashMap<Pair<String, String>, Int>(entries.size * 2)
        for (i in entries.indices) {
            val entry = entries[i]
            if (entry.second.isNotEmpty() && !isDuplicateSummaryRef(entry.second)) latestIndex[entry] = i
        }
        var changed = false
        val out = ArrayList<Pair<String, String>>(entries.size)
        for (i in entries.indices) {
            val entry = entries[i]
            val latest = latestIndex[entry]
            if (latest != null && latest > i) {
                out += entry.first to "[dup:#${latest + 1}]"
                changed = true
            } else {
                out += entry
            }
        }
        return if (changed) out else entries
    }

    /** Measures tokens via a real tokenizer only when it succeeds and returns >0; else estimates. */
    fun measureTokens(text: String, tokenizer: ((String) -> Int)? = null): TokenCount {
        if (tokenizer != null) {
            val measured = try {
                tokenizer(text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }
            if (measured != null && measured > 0) {
                return TokenCount(measured, TokenCountSource.REAL_TOKENIZER)
            }
        }
        val bytes = utf8ByteLength(text)
        return TokenCount(if (bytes == 0) 0 else (bytes + 2) / 3 + 1, TokenCountSource.ESTIMATED_UTF8_HEURISTIC)
    }

    fun formatCompactStub(
        descriptor: AgentToolDescriptor,
        group: AgentToolGroup = AgentDynamicToolSelector.groupOf(descriptor)
    ): String {
        val summary = singleLine(descriptor.description.ifBlank { descriptor.displayName }, MAX_STUB_SUMMARY_CHARS)
        val argKeys = extractTopLevelPropertyNames(descriptor.schemaJson)
        val argsPart = if (argKeys.isEmpty()) "" else " args(${argKeys.joinToString(",")})"
        return "- ${descriptor.toolKey} [${group.label}|${sideEffectTag(descriptor.sideEffect)}]$argsPart: $summary"
    }

    fun formatFullSchema(descriptor: AgentToolDescriptor, group: AgentToolGroup): String {
        val compactSchema = descriptor.schemaJson.replace("\r\n", "\n").trim()
        val desc = singleLine(descriptor.description.ifBlank { descriptor.displayName }, 160)
        return "- ${descriptor.toolKey} [${group.label}|${sideEffectTag(descriptor.sideEffect)}]: $desc\n  schema: $compactSchema"
    }

    fun buildRecencyMap(recentTools: List<String>): Map<String, Int> {
        if (recentTools.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, Int>()
        for ((idx, key) in recentTools.takeLast(8).withIndex()) map[key] = idx + 1
        return map
    }

    fun tokenizeForOverlap(normalized: String): Set<String> {
        val tokens = LinkedHashSet<String>()
        var latinStart = -1; var prevCjk = '\u0000'
        for (i in normalized.indices) {
            val ch = normalized[i]
            if ((ch in 'a'..'z') || (ch in '0'..'9')) {
                if (latinStart < 0) latinStart = i
                prevCjk = '\u0000'
            } else {
                if (latinStart >= 0) {
                    if (i - latinStart >= 3) tokens += normalized.substring(latinStart, i)
                    latinStart = -1
                }
                if (ch.code in 0x4E00..0x9FFF) {
                    if (prevCjk != '\u0000') tokens += "$prevCjk$ch"
                    prevCjk = ch
                } else prevCjk = '\u0000'
            }
        }
        if (latinStart >= 0 && normalized.length - latinStart >= 3) tokens += normalized.substring(latinStart)
        return tokens
    }

    fun normalize(raw: String): String = raw.replace("\r\n", "\n").trim().lowercase(Locale.ROOT)

    private fun isDuplicateSummaryRef(summary: String): Boolean =
        summary.startsWith("[dup:#") && summary.endsWith(']') && summary.length > 7

    private fun sideEffectTag(effect: AgentToolSideEffect): String = when (effect) {
        AgentToolSideEffect.READ_ONLY -> "ro"
        AgentToolSideEffect.WORKSPACE_WRITE -> "write"
        AgentToolSideEffect.NETWORK -> "net"
        AgentToolSideEffect.EXTERNAL_SIDE_EFFECT -> "ext"
    }

    private fun isToolKeyChar(ch: Char): Boolean =
        (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') ||
            ch == '.' || ch == '_' || ch == '-' || ch == ':'

    /** Zero-regex extraction of top-level keys inside `"properties": { ... }` for compact stubs. */
    private fun extractTopLevelPropertyNames(schemaJson: String): List<String> {
        val marker = "\"properties\""
        val openIdx = schemaJson.indexOf(marker).takeIf { it >= 0 }
            ?.let { schemaJson.indexOf('{', it + marker.length) } ?: -1
        if (openIdx < 0) return emptyList()
        val names = ArrayList<String>(MAX_STUB_ARGS)
        var i = openIdx + 1; var depth = 1; var expectingKey = true
        while (i < schemaJson.length && depth > 0 && names.size < MAX_STUB_ARGS) {
            val ch = schemaJson[i]
            when {
                ch == '"' -> {
                    val end = findClosingQuote(schemaJson, i + 1).takeIf { it >= 0 } ?: break
                    if (depth == 1 && expectingKey) {
                        val name = schemaJson.substring(i + 1, end)
                        if (name.isNotEmpty() && name.length <= 32) names += name
                        expectingKey = false
                    }
                    i = end + 1
                }
                ch == '{' || ch == '[' -> { depth++; i++ }
                ch == '}' || ch == ']' -> { depth--; i++ }
                ch == ',' && depth == 1 -> { expectingKey = true; i++ }
                else -> i++
            }
        }
        return names
    }

    private fun findClosingQuote(text: String, start: Int): Int {
        var i = start
        while (i < text.length) if (text[i] == '\\') i += 2 else if (text[i] == '"') return i else i++
        return -1
    }

    private fun singleLine(raw: String, maxChars: Int): String {
        val clean = raw.replace('\n', ' ').replace('\r', ' ').trim()
        return if (clean.length <= maxChars) clean else clean.substring(0, maxChars - 1).trimEnd() + "…"
    }

    private fun utf8ByteLength(text: String): Int {
        var bytes = 0; var i = 0; val len = text.length
        while (i < len) {
            val ch = text[i]
            when {
                ch.code < 0x80 -> { bytes += 1; i += 1 }
                ch.code < 0x800 -> { bytes += 2; i += 1 }
                ch.isHighSurrogate() && i + 1 < len && text[i + 1].isLowSurrogate() -> { bytes += 4; i += 2 }
                else -> { bytes += 3; i += 1 }
            }
        }
        return bytes
    }
}
