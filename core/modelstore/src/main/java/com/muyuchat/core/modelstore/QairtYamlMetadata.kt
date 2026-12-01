package com.muyuchat.core.modelstore

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Genie packages exported by third parties (and by some Qualcomm AI Hub variants) ship the
 * per-shard tensor specification as `metadata.yaml` instead of `metadata.json`.
 *
 * GenieX's `llm_spec_loader` only reads `metadata.json`. Measured on the SM8750P validation
 * device (2026-11-24), the loader recognises a shard entry only when the `model_files` key is the
 * **QNN graph/component name** from the export (`ar128_cl4096_1_of_3`, `ar1_cl4096_2_of_3`, ...).
 * Keying the entries by the shipped `.bin` file name makes the loader report
 * `metadata.json contains no recognisable shard entries` and `Llm create` fails with `-100201`,
 * even though the tensor specifications themselves are valid.
 *
 * This converter therefore carries the vendor's own component entries over verbatim (shapes,
 * dtypes and quantization values are never recomputed) and adds only the surrounding fields
 * GenieX reads: `runtime`, `precision` and `genie.context_lengths` derived from the `cl<ctx>`
 * component-name suffix.
 */
internal object QairtYamlMetadata {

    fun toMetadataJson(packageRoot: File): JSONObject? {
        val yaml = File(packageRoot, "metadata.yaml")
        if (!yaml.isFile || yaml.length() == 0L) return null
        val root = parseYaml(yaml.readText()) as? YamlMap ?: return null
        val components = root.get("components") as? YamlMap ?: return null
        if (components.size == 0) return null

        val modelFiles = JSONObject()
        components.entries.forEach { (name, spec) ->
            if (spec is YamlMap) modelFiles.put(name, spec.toJson())
        }
        if (modelFiles.length() == 0) return null

        val contextLengths = contextLengthsFromComponentNames(modelFiles.keys().asSequence().toList())

        return JSONObject().apply {
            put("model_id", packageRoot.name)
            put("model_name", packageRoot.name)
            put("runtime", "geniex_qairt")
            (root.get("precision") as? String)?.let { put("precision", it) }
            put("model_files", modelFiles)
            if (contextLengths.isNotEmpty()) {
                put("genie", JSONObject().put("context_lengths", JSONArray(contextLengths)))
            }
            put("derived_by", "mca-import-metadata-yaml")
        }
    }

    /** `ar128_cl4096_1_of_3` → 4096; the sorted list feeds `genie.context_lengths`. */
    private fun contextLengthsFromComponentNames(names: List<String>): List<Int> = names
        .mapNotNull { Regex("cl(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull() }
        .distinct()
        .sorted()

    // --- minimal YAML subset -------------------------------------------------
    // The vendor metadata uses only nested maps, `- value` lists, and scalar values. Anchors,
    // multi-line strings and flow collections are deliberately unsupported: returning null keeps
    // the caller's previous behaviour instead of misreading the document.

    internal sealed interface YamlValue

    internal data class YamlMap(val entries: List<Pair<String, Any?>>) : YamlValue {
        val size get() = entries.size
        operator fun get(key: String): Any? = entries.firstOrNull { it.first == key }?.second
        fun toJson(): JSONObject = JSONObject().also { json ->
            entries.forEach { (key, value) -> json.put(key, toJsonValue(value)) }
        }
    }

    private fun toJsonValue(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is YamlMap -> value.toJson()
        is List<*> -> JSONArray().also { array -> value.forEach { array.put(toJsonValue(it)) } }
        is String, is Boolean, is Int, is Long, is Double -> value
        else -> value.toString()
    }

    internal fun parseYaml(text: String): Any? {
        val lines = text.lineSequence()
            .map { it.replace("\r", "").trimEnd() }
            .filter { it.isNotBlank() && !it.trimStart().startsWith("#") && it.trimStart() != "---" }
            .toList()
        if (lines.isEmpty()) return null
        val cursor = intArrayOf(0)
        val root = parseNode(lines, cursor, lines[0].indent()) ?: return null
        return if (cursor[0] >= lines.size) root else null
    }

    private fun parseNode(lines: List<String>, cursor: IntArray, indent: Int): Any? {
        if (cursor[0] >= lines.size) return null
        if (lines[cursor[0]].indent() != indent) return null
        return if (lines[cursor[0]].trimStart().startsWith("- ")) {
            parseList(lines, cursor, indent)
        } else {
            parseMap(lines, cursor, indent)
        }
    }

    private fun parseMap(lines: List<String>, cursor: IntArray, indent: Int): YamlMap? {
        val entries = mutableListOf<Pair<String, Any?>>()
        while (cursor[0] < lines.size) {
            val line = lines[cursor[0]]
            val currentIndent = line.indent()
            if (currentIndent < indent) break
            if (currentIndent > indent) return null
            val trimmed = line.trimStart()
            if (trimmed.startsWith("- ")) break
            val colon = trimmed.indexOf(':')
            if (colon <= 0) return null
            val key = trimmed.substring(0, colon).trim()
            val rest = trimmed.substring(colon + 1).trim()
            cursor[0] += 1
            val value: Any? = if (rest.isEmpty()) {
                val nextIndent = if (cursor[0] < lines.size) lines[cursor[0]].indent() else -1
                val nextIsSequence = cursor[0] < lines.size &&
                    lines[cursor[0]].trimStart().startsWith("- ")
                // YAML permits a block sequence at the same indentation as its key.
                if (nextIndent > indent || (nextIndent == indent && nextIsSequence)) {
                    parseNode(lines, cursor, nextIndent)
                } else {
                    null
                }
            } else {
                if (rest.startsWith("[") || rest.startsWith("{") ||
                    rest.startsWith("&") || rest.startsWith("*") ||
                    rest.startsWith("|") || rest.startsWith(">")) return null
                scalar(rest)
            }
            entries += key to value
        }
        return YamlMap(entries)
    }

    private fun parseList(lines: List<String>, cursor: IntArray, indent: Int): List<Any?>? {
        val items = mutableListOf<Any?>()
        while (cursor[0] < lines.size) {
            val line = lines[cursor[0]]
            val currentIndent = line.indent()
            if (currentIndent < indent) break
            if (currentIndent > indent) return null
            val trimmed = line.trimStart()
            if (!trimmed.startsWith("- ")) break
            val itemText = trimmed.removePrefix("- ").trim()
            cursor[0] += 1
            items += if (itemText.isEmpty()) {
                val nextIndent = if (cursor[0] < lines.size) lines[cursor[0]].indent() else -1
                if (nextIndent > indent) parseNode(lines, cursor, nextIndent) else null
            } else {
                scalar(itemText)
            }
        }
        return items
    }

    private fun scalar(raw: String): Any {
        val value = raw.trim().trim('"', '\'')
        return when {
            value == "true" -> true
            value == "false" -> false
            value == "null" || value == "~" -> null as Any
            value.toLongOrNull() != null -> value.toLong()
            value.toDoubleOrNull() != null -> value.toDouble()
            else -> value
        }
    }
}

private fun String.indent(): Int = takeWhile { it == ' ' }.length
