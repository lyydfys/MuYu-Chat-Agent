package com.muyuchat.feature.video.workspace.lora

import com.muyuchat.core.video.contract.SafetensorsHeaderSniffer
import com.muyuchat.core.video.contract.SafetensorsSniffResult
import com.muyuchat.core.video.contract.VideoLoraEntry
import com.muyuchat.core.video.contract.VideoLoraFamily
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * File-backed registry for custom and built-in LoRA weights under `files/video_models/`.
 *
 * Pure JVM + `org.json` (no Compose or Activity coupling) so SAF import, directory scanning,
 * bounded URL download, deletion, and header sniffing are all unit-testable. Built-in weights
 * under `wan2.2-ti2v-5b/loras/` and `minimax-h3/loras/` are discovered read-only and cannot be
 * deleted through [deleteCustomLora].
 */
class VideoCustomLoraStore(
    private val videoModelsRoot: File,
) {
    private val registryFile: File = File(videoModelsRoot, "custom_loras/registry.json")

    sealed class ImportResult {
        data class Imported(val entry: VideoLoraEntry, val deduplicated: Boolean) : ImportResult()

        data class Rejected(val reason: String) : ImportResult()
    }

    fun listAll(): List<VideoLoraEntry> {
        val custom = loadCustomRegistry().filter { File(it.filePath).isFile }
        val knownPaths = custom.mapTo(mutableSetOf()) { runCatching { File(it.filePath).canonicalPath }.getOrDefault(it.filePath) }
        val builtIns = discoverBuiltInLoras().filter {
            val canon = runCatching { File(it.filePath).canonicalPath }.getOrDefault(it.filePath)
            canon !in knownPaths
        }
        return builtIns + custom
    }

    fun listCustom(): List<VideoLoraEntry> =
        loadCustomRegistry().filter { File(it.filePath).isFile }

    fun importFromStream(
        displayName: String,
        inputProvider: () -> InputStream,
        knownSizeBytes: Long = -1L,
        preferredFamily: VideoLoraFamily? = null,
        triggerWordsOverride: String? = null,
        defaultWeight: Double = 0.75,
        maxBytes: Long = MAX_LORA_BYTES,
    ): ImportResult {
        if (knownSizeBytes > maxBytes) {
            return ImportResult.Rejected("LoRA 文件超过 ${maxBytes / (1024L * 1024L)} MB 上限")
        }
        val cleanName = sanitizeDisplayName(displayName)
        val tmpDir = File(videoModelsRoot, "custom_loras/tmp").apply { mkdirs() }
        val tempFile = File(tmpDir, "import_${System.nanoTime()}.part")
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            inputProvider().use { input ->
                FileOutputStream(tempFile).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        totalBytes += read
                        if (totalBytes > maxBytes) {
                            return ImportResult.Rejected("LoRA 文件超过 ${maxBytes / (1024L * 1024L)} MB 上限")
                        }
                        digest.update(buf, 0, read)
                        out.write(buf, 0, read)
                    }
                }
            }
            val sha = digest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            val sniff = FileInputStream(tempFile).use { stream ->
                SafetensorsHeaderSniffer.sniff(stream, fileLengthBytes = totalBytes)
            }
            val info = when (sniff) {
                is SafetensorsSniffResult.Valid -> sniff.info
                is SafetensorsSniffResult.Invalid -> {
                    return ImportResult.Rejected("无效的 .safetensors 文件：${sniff.reason}")
                }
            }
            val existing = loadCustomRegistry()
            existing.firstOrNull { it.sha256.equals(sha, ignoreCase = true) && File(it.filePath).isFile }?.let { dup ->
                return ImportResult.Imported(dup, deduplicated = true)
            }
            val family = preferredFamily?.takeIf { it != VideoLoraFamily.UNKNOWN } ?: info.suggestedFamily
            val familyFolder = when (family) {
                VideoLoraFamily.MINIMAX_H3 -> "minimax-h3"
                VideoLoraFamily.WAN22 -> "wan2.2-ti2v-5b"
                VideoLoraFamily.UNKNOWN -> "custom_loras"
            }
            val targetDir = File(videoModelsRoot, "$familyFolder/loras/custom").apply { mkdirs() }
            val finalFile = File(targetDir, "${sha.take(16)}.safetensors")
            val existedBefore = finalFile.exists()
            try {
                if (!tempFile.renameTo(finalFile)) {
                    tempFile.copyTo(finalFile, overwrite = true)
                    tempFile.delete()
                }
                val entry = VideoLoraEntry(
                    id = "custom_${sha.take(16)}",
                    displayName = cleanName,
                    family = family,
                    filePath = finalFile.canonicalPath,
                    sha256 = sha,
                    sizeBytes = totalBytes,
                    triggerWords = triggerWordsOverride?.trim()?.take(240).takeUnless { it.isNullOrEmpty() }
                        ?: info.metadataTriggerWords,
                    defaultWeight = defaultWeight.coerceIn(0.05, 1.5),
                    tensorCount = info.tensorCount,
                    hasAdalnProj = info.hasAdalnProj,
                    isBuiltIn = false,
                )
                saveCustomRegistry(existing.filterNot { it.id == entry.id } + entry)
                ImportResult.Imported(entry, deduplicated = false)
            } catch (writeError: Exception) {
                if (!existedBefore && finalFile.exists()) {
                    finalFile.delete()
                }
                throw writeError
            }
        } catch (error: Exception) {
            ImportResult.Rejected("导入失败：${error.message ?: error.javaClass.simpleName}")
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    fun importFromUrl(
        urlText: String,
        displayName: String? = null,
        maxBytes: Long = MAX_LORA_BYTES,
    ): ImportResult {
        val trimmed = urlText.trim()
        if (trimmed.isEmpty()) {
            return ImportResult.Rejected("下载链接不能为空")
        }
        var currentUrl = runCatching { URL(trimmed) }.getOrNull()
            ?: return ImportResult.Rejected("URL 格式无效")
        if (currentUrl.protocol != "https" && currentUrl.protocol != "http") {
            return ImportResult.Rejected("仅支持 http/https 下载链接")
        }
        val inferredName = displayName?.takeIf { it.isNotBlank() }
            ?: currentUrl.path.substringAfterLast('/').takeIf { it.isNotBlank() }
            ?: "remote_lora.safetensors"
        try {
            var redirects = 0
            while (true) {
                val conn = (currentUrl.openConnection() as? HttpURLConnection)
                    ?: return ImportResult.Rejected("仅支持 http/https 下载链接")
                conn.apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                }
                try {
                    val code = conn.responseCode
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        val location = conn.getHeaderField("Location")?.trim()
                        if (location.isNullOrEmpty() || redirects >= MAX_REDIRECTS) {
                            return ImportResult.Rejected("下载失败：重定向次数过多或目标无效 (HTTP $code)")
                        }
                        val nextUrl = runCatching { URL(currentUrl, location) }.getOrNull()
                            ?: return ImportResult.Rejected("下载失败：重定向链接无效")
                        if (nextUrl.protocol != "https" && nextUrl.protocol != "http") {
                            return ImportResult.Rejected("下载失败：重定向协议不受支持")
                        }
                        currentUrl = nextUrl
                        redirects += 1
                        continue
                    }
                    if (code !in 200..299) {
                        return ImportResult.Rejected("下载失败：HTTP $code")
                    }
                    val contentLength = conn.contentLengthLong
                    if (contentLength > maxBytes) {
                        return ImportResult.Rejected("远端文件超过 ${maxBytes / (1024L * 1024L)} MB 上限")
                    }
                    return importFromStream(
                        displayName = inferredName,
                        inputProvider = { conn.inputStream },
                        knownSizeBytes = contentLength,
                        maxBytes = maxBytes,
                    )
                } finally {
                    conn.disconnect()
                }
            }
        } catch (error: Exception) {
            return ImportResult.Rejected("下载异常：${error.message ?: error.javaClass.simpleName}")
        }
    }

    fun updateCustomMetadata(
        id: String,
        displayName: String? = null,
        triggerWords: String? = null,
        defaultWeight: Double? = null,
    ): Boolean {
        val current = loadCustomRegistry()
        var changed = false
        val updated = current.map { entry ->
            if (entry.id != id) {
                entry
            } else {
                changed = true
                entry.copy(
                    displayName = displayName?.let(::sanitizeDisplayName) ?: entry.displayName,
                    triggerWords = triggerWords?.trim()?.take(240) ?: entry.triggerWords,
                    defaultWeight = defaultWeight?.takeIf { it.isFinite() }?.coerceIn(0.05, 1.5)
                        ?: entry.defaultWeight,
                )
            }
        }
        if (changed) saveCustomRegistry(updated)
        return changed
    }

    fun deleteCustomLora(id: String): Boolean {
        val current = loadCustomRegistry()
        val target = current.firstOrNull { it.id == id } ?: return false
        val file = File(target.filePath)
        val rootCanon = runCatching { videoModelsRoot.canonicalPath }.getOrNull() ?: return false
        val fileCanon = runCatching { file.canonicalPath }.getOrNull() ?: return false
        if (fileCanon.startsWith(rootCanon + File.separator) && fileCanon.contains("${File.separator}custom${File.separator}")) {
            if (file.exists()) file.delete()
        }
        saveCustomRegistry(current.filterNot { it.id == id })
        return true
    }

    private fun discoverBuiltInLoras(): List<VideoLoraEntry> {
        val results = mutableListOf<VideoLoraEntry>()
        val wanTurbo = File(videoModelsRoot, "wan2.2-ti2v-5b/loras/turbo.safetensors")
        if (wanTurbo.isFile && wanTurbo.length() > 8L) {
            results += VideoLoraEntry(
                id = "builtin_wan22_turbo",
                displayName = "Wan 2.2 Turbo 4 步（内置）",
                family = VideoLoraFamily.WAN22,
                filePath = wanTurbo.canonicalPath,
                sha256 = "",
                sizeBytes = wanTurbo.length(),
                triggerWords = "",
                defaultWeight = 1.0,
                isBuiltIn = true,
            )
        }
        val h3LorasDir = File(videoModelsRoot, "minimax-h3/loras")
        if (h3LorasDir.isDirectory) {
            val builtInHints = mapOf(
                "Dance_Choreography_minimaxh3_3394768_epoch_10.safetensors" to Triple(
                    "Dance Choreography v2",
                    "dance, choreographed dancing, dance moves, dynamic movements",
                    0.75,
                ),
                "h3-realism-people-t2v-i2v-r2v.safetensors" to Triple(
                    "H3 Realism People",
                    "r34l1sm",
                    0.65,
                ),
                "ig_tiktok_aesthetic_h3_lora_v2_500.safetensors" to Triple(
                    "Insta/TikTok Aesthetics v2",
                    "",
                    0.55,
                ),
            )
            h3LorasDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".safetensors", ignoreCase = true) }
                ?.sortedBy { it.name }
                ?.forEach { file ->
                    val hint = builtInHints[file.name]
                    // Recipe distillation LoRAs are managed by the H3 recipe selector; skip exposing them as style toggles.
                    val lower = file.name.lowercase()
                    if (hint == null && (lower.contains("turbo_") || lower.contains("hyperflow_"))) return@forEach
                    val sniff = runCatching {
                        FileInputStream(file).use { SafetensorsHeaderSniffer.sniff(it, file.length()) }
                    }.getOrNull() as? SafetensorsSniffResult.Valid
                    results += VideoLoraEntry(
                        id = "builtin_h3_${file.name.substringBeforeLast('.').take(32)}",
                        displayName = hint?.first ?: file.name.removeSuffix(".safetensors"),
                        family = VideoLoraFamily.MINIMAX_H3,
                        filePath = file.canonicalPath,
                        sha256 = "",
                        sizeBytes = file.length(),
                        triggerWords = hint?.second ?: sniff?.info?.metadataTriggerWords.orEmpty(),
                        defaultWeight = hint?.third ?: 0.7,
                        tensorCount = sniff?.info?.tensorCount ?: 0,
                        hasAdalnProj = sniff?.info?.hasAdalnProj ?: false,
                        isBuiltIn = true,
                    )
                }
        }
        return results
    }

    private fun loadCustomRegistry(): List<VideoLoraEntry> {
        if (!registryFile.isFile) return emptyList()
        return runCatching {
            val raw = registryFile.readText(Charsets.UTF_8)
            val objectRegex = Regex("""\{([^{}]*)}""")
            fun strField(body: String, key: String): String {
                val m = Regex(""""$key"\s*:\s*"((?:\\.|[^"\\])*)"""").find(body) ?: return ""
                return unescapeJson(m.groupValues[1])
            }
            fun longField(body: String, key: String, fallback: Long): Long =
                Regex(""""$key"\s*:\s*(-?\d+)""").find(body)?.groupValues?.get(1)?.toLongOrNull() ?: fallback
            fun doubleField(body: String, key: String, fallback: Double): Double =
                Regex(""""$key"\s*:\s*(-?\d+(?:\.\d+)?)""").find(body)?.groupValues?.get(1)?.toDoubleOrNull()
                    ?.takeIf { it.isFinite() } ?: fallback
            fun boolField(body: String, key: String): Boolean =
                Regex(""""$key"\s*:\s*(true|false)""").find(body)?.groupValues?.get(1) == "true"

            objectRegex.findAll(raw).mapNotNull { match ->
                val body = match.groupValues[1]
                val id = strField(body, "id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val path = strField(body, "filePath").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                VideoLoraEntry(
                    id = id,
                    displayName = strField(body, "displayName").ifBlank { id },
                    family = VideoLoraFamily.fromId(strField(body, "family")),
                    filePath = path,
                    sha256 = strField(body, "sha256"),
                    sizeBytes = longField(body, "sizeBytes", 0L),
                    triggerWords = strField(body, "triggerWords"),
                    defaultWeight = doubleField(body, "defaultWeight", 0.75),
                    tensorCount = longField(body, "tensorCount", 0L).toInt(),
                    hasAdalnProj = boolField(body, "hasAdalnProj"),
                    isBuiltIn = false,
                )
            }.toList()
        }.getOrDefault(emptyList())
    }

    private fun saveCustomRegistry(entries: List<VideoLoraEntry>) {
        registryFile.parentFile?.mkdirs()
        val json = buildString {
            append("[\n")
            entries.forEachIndexed { idx, entry ->
                if (idx > 0) append(",\n")
                append("  {\n")
                append("    \"id\": ").append(jsonString(entry.id)).append(",\n")
                append("    \"displayName\": ").append(jsonString(entry.displayName)).append(",\n")
                append("    \"family\": ").append(jsonString(entry.family.id)).append(",\n")
                append("    \"filePath\": ").append(jsonString(entry.filePath)).append(",\n")
                append("    \"sha256\": ").append(jsonString(entry.sha256)).append(",\n")
                append("    \"sizeBytes\": ").append(entry.sizeBytes).append(",\n")
                append("    \"triggerWords\": ").append(jsonString(entry.triggerWords)).append(",\n")
                append("    \"defaultWeight\": ").append(entry.defaultWeight).append(",\n")
                append("    \"tensorCount\": ").append(entry.tensorCount).append(",\n")
                append("    \"hasAdalnProj\": ").append(entry.hasAdalnProj).append('\n')
                append("  }")
            }
            append("\n]\n")
        }
        val tmp = File(registryFile.parentFile, ".registry.json.tmp")
        try {
            tmp.writeText(json, Charsets.UTF_8)
            if (!tmp.renameTo(registryFile)) {
                tmp.copyTo(registryFile, overwrite = true)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    private fun jsonString(raw: String): String = buildString(raw.length + 2) {
        append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }

    private fun unescapeJson(raw: String): String = buildString(raw.length) {
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '\\' && i + 1 < raw.length) {
                when (val esc = raw[i + 1]) {
                    '"', '\\', '/' -> append(esc)
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    else -> append('\\').append(esc)
                }
                i += 2
            } else {
                append(raw[i])
                i += 1
            }
        }
    }

    private fun sanitizeDisplayName(raw: String): String =
        raw.removeSuffix(".safetensors")
            .removeSuffix(".SAFETENSORS")
            .replace(Regex("[\\r\\n\\t]+"), " ")
            .trim()
            .ifBlank { "自定义 LoRA" }
            .take(80)

    companion object {
        const val MAX_LORA_BYTES: Long = 3L * 1024L * 1024L * 1024L
        private const val MAX_REDIRECTS: Int = 5
    }
}
