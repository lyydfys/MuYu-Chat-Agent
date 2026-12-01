package com.muyuchat.core.modelstore

import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * Extracts a Qualcomm AI Hub / Genie QAIRT package delivered as a ZIP archive.
 *
 * The MNN installer cannot be reused: it enforces MNN's own component contract and would reject a
 * Genie package exactly as the import preflight does. The safety rules that matter here are
 * shared instead — every entry path is normalised, absolute or traversal paths are rejected, and
 * entry count/size are bounded so a hostile archive cannot fill the device.
 *
 * The top-level folder is preserved; [resolveQairtBundleRoot] (or the engine's resolver) accepts
 * either a flat layout or a single nested directory.
 */
internal object QairtZipImportSupport {
    private const val MAX_ENTRIES = 4096
    private const val MAX_ENTRY_BYTES = 4L * 1024L * 1024L * 1024L
    private const val MAX_TOTAL_BYTES = 8L * 1024L * 1024L * 1024L

    /**
     * Writes the archive contents under [targetRoot] and returns the root that actually holds the
     * bundle files (the archive itself when it is flat, otherwise its single sub-directory).
     */
    fun extract(
        source: InputStream,
        targetRoot: File,
        onProgress: (ModelImportProgress) -> Unit = {},
        checkCancelled: () -> Unit = {}
    ): File {
        require(targetRoot.mkdirs() || targetRoot.isDirectory) { "无法创建 QAIRT 解压目录。" }
        var entries = 0
        var totalBytes = 0L
        ZipInputStream(source.buffered()).use { zip ->
            while (true) {
                checkCancelled()
                val entry: ZipEntry = zip.nextEntry ?: break
                entries += 1
                require(entries <= MAX_ENTRIES) { "QAIRT 压缩包条目过多（上限 $MAX_ENTRIES）。" }
                val relative = entryRelativePath(entry)
                if (relative == null) {
                    zip.closeEntry()
                    continue
                }
                val target = safeMnnImportFile(targetRoot, relative)
                if (entry.isDirectory) {
                    require(target.mkdirs() || target.isDirectory) { "无法创建 QAIRT 目录：$relative" }
                    zip.closeEntry()
                    continue
                }
                require(target.parentFile?.mkdirs() != false || target.parentFile?.isDirectory == true) {
                    "无法创建 QAIRT 组件目录：$relative"
                }
                var entryBytes = 0L
                target.outputStream().buffered().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        checkCancelled()
                        val read = zip.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        entryBytes += read.toLong()
                        totalBytes += read.toLong()
                        require(entryBytes <= MAX_ENTRY_BYTES) { "QAIRT 组件过大：$relative" }
                        require(totalBytes <= MAX_TOTAL_BYTES) { "QAIRT 压缩包超出支持的体积上限。" }
                        output.write(buffer, 0, read)
                    }
                }
                require(entry.size < 0L || entry.size == entryBytes) {
                    "QAIRT 组件大小与压缩包记录不一致：$relative"
                }
                onProgress(ModelImportProgress("copying", relative, entries, 0, totalBytes))
                zip.closeEntry()
            }
        }
        require(entries > 0) { "QAIRT 压缩包是空的。" }
        return resolveQairtPackageRoot(targetRoot)
    }

    /** Null for archive bookkeeping entries (the root and any empty ancestor folders). */
    private fun entryRelativePath(entry: ZipEntry): String? {
        val raw = entry.name
        require(raw.isNotBlank()) { "QAIRT 压缩包包含空条目名。" }
        require('\u0000' !in raw) { "QAIRT 压缩包条目名包含 NUL 字符。" }
        val normalized = raw.replace('\\', '/').let { path ->
            if (entry.isDirectory) path.trimEnd('/') else path
        }
        if (normalized.isBlank() || normalized == ".") return null
        require(!normalized.startsWith('/')) { "QAIRT 压缩包条目必须是相对路径：$raw" }
        require(!WINDOWS_DRIVE_PREFIX.containsMatchIn(normalized)) { "QAIRT 压缩包条目不能使用盘符绝对路径：$raw" }
        val safe = normalizeMnnImportPath(normalized)
        require(safe.isNotBlank()) { "QAIRT 压缩包条目路径无效：$raw" }
        return safe
    }

    private val WINDOWS_DRIVE_PREFIX = Regex("^[A-Za-z]:[\\\\/]")
}

/** Locates the directory that actually holds `genie_config.json`, flat or one level deep. */
internal fun resolveQairtPackageRoot(root: File): File {
    val canonical = runCatching { root.canonicalFile }.getOrNull()
        ?.takeIf { it.isDirectory } ?: return root
    if (canonical.hasQairtRootMarker()) return canonical
    val children = canonical.listFiles().orEmpty()
    val only = children.singleOrNull()?.takeIf { it.isDirectory } ?: return canonical
    return if (only.hasQairtRootMarker()) only else canonical
}

private fun File.hasQairtRootMarker(): Boolean = listOf("genie_config.json", "metadata.json").any { name ->
    val candidate = File(this, name)
    candidate.isFile && candidate.length() > 0L
}

/** Lower-cased relative names of every bundle file, used for readiness diagnostics and tests. */
internal fun qairtBundleFileNames(root: File): List<String> = root.walkTopDown()
    .filter { it.isFile }
    .map { it.relativeTo(root).path.lowercase(Locale.ROOT) }
    .sorted()
    .toList()

/**
 * Supplies a minimal `metadata.json` when a real Genie package ships only `genie_config.json`.
 *
 * Qualcomm AI Hub exports carry `metadata.json`, but third-party repacks (and the Opt-AI Genie
 * bundle used for on-device verification) keep `metadata.yaml` instead. The readiness analyzer
 * treats `metadata.json` as mandatory because it is the authoritative shard inventory when
 * present. Deriving it from the files that are actually on disk restores the documented generic
 * QAIRT path without inventing shards: the inventory lists exactly the root-level `.bin` files and
 * the tokenizer that the package already contains.
 *
 * The file is only written when it is absent, so an official package is never rewritten.
 */
internal fun ensureQairtMetadata(packageRoot: File): File {
    val metadata = File(packageRoot, "metadata.json")
    if (metadata.isFile && metadata.length() > 0L) return metadata
    if (!File(packageRoot, "genie_config.json").isFile) return metadata
    // A Genie repack that ships metadata.yaml already contains the vendor's per-shard tensor
    // specification. Carrying it into metadata.json is what lets GenieX create the LLM at all;
    // the inventory-only fallback below is rejected as "no recognisable shard entries".
    QairtYamlMetadata.toMetadataJson(packageRoot)?.let { derived ->
        metadata.writeText(derived.toString(2) + "\n", Charsets.UTF_8)
        return metadata
    }
    val ctxBins = packageRoot.listFiles().orEmpty()
        .filter { it.isFile && it.extension.equals("bin", ignoreCase = true) }
        .map { it.name }
        .sorted()
    val tokenizer = File(packageRoot, "tokenizer.json").takeIf { it.isFile }?.name
    val json = buildString {
        append("{")
        append("\"model_id\":\"").append(escapeJson(packageRoot.name)).append("\",")
        // GenieX's llm_spec_loader reads model_files as an OBJECT keyed by file name; an array
        // makes the native create fail with -100201 "missing model_files object".
        append("\"model_files\":{")
        append(ctxBins.joinToString(",") { "\"${escapeJson(it)}\":{}" })
        append("},")
        append("\"genie\":{\"supports_vision\":false},")
        append("\"derived_by\":\"mca-import\"")
        if (tokenizer != null) {
            append(",\"tokenizer\":\"").append(escapeJson(tokenizer)).append("\"")
        }
        append("}")
    }
    metadata.writeText(json + "\n", Charsets.UTF_8)
    return metadata
}

private fun escapeJson(value: String): String = value
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")
