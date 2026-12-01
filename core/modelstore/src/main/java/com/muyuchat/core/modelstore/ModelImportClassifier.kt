package com.muyuchat.core.modelstore

import java.io.InputStream
import java.util.zip.ZipInputStream

internal enum class ModelImportKind {
    GGUF,
    LITERT_LM,
    MNN_ZIP,
    MNN_COMPONENT,

    /**
     * A flat Qualcomm AI Hub / Genie package (`genie_config.json` + root-level context `.bin`
     * shards + `tokenizer.json`), picked as a directory. QAIRT bundles are executed by the
     * GenieX QAIRT runtime, not by MNN, so they need their own import branch.
     */
    QAIRT_BUNDLE,

    /** The same QAIRT package delivered as a ZIP archive (any top-level folder is allowed). */
    QAIRT_ZIP,

    UNKNOWN
}

/**
 * Recognises a QAIRT/Genie bundle from its file names, ignoring the directory prefix a ZIP or a
 * SAF tree may add. Only the marker file and at least one context shard are required: the full
 * completeness decision stays with [QairtBundleReadinessAnalyzer], which reports exactly which
 * declared component is missing.
 */
internal fun isQairtBundleLayout(names: Collection<String>): Boolean {
    val leafNames = names.mapTo(hashSetOf()) { entry ->
        entry.substringAfterLast('/').substringAfterLast('\\').lowercase()
    }
    if (leafNames.isEmpty()) return false
    val hasConfig = leafNames.contains("genie_config.json")
    val hasContextShard = leafNames.any { it.endsWith(".bin") }
    return hasConfig && hasContextShard
}

/**
 * Classifies user-selected model payloads by their actual header before using
 * the display name supplied by an Android document provider. Some providers
 * return aliases without an extension (or with a misleading one), while the
 * model bytes remain valid.
 */
internal fun classifyModelImport(displayName: String?, header: ByteArray): ModelImportKind {
    val normalizedName = displayName.orEmpty().trim()
    return when {
        header.hasLiteRtLmMagic() -> ModelImportKind.LITERT_LM
        header.hasGgufMagic() -> ModelImportKind.GGUF
        header.hasZipMagic() -> ModelImportKind.MNN_ZIP
        normalizedName.isMnnComponentName() -> ModelImportKind.MNN_COMPONENT
        header.size < LITERT_LM_MAGIC_SIZE && normalizedName.endsWith(".litertlm", ignoreCase = true) ->
            ModelImportKind.LITERT_LM
        header.size < MAGIC_SIZE && normalizedName.endsWith(".gguf", ignoreCase = true) -> ModelImportKind.GGUF
        header.size < MAGIC_SIZE && normalizedName.endsWith(".zip", ignoreCase = true) -> ModelImportKind.MNN_ZIP
        else -> ModelImportKind.UNKNOWN
    }
}

internal fun normalizedGgufImportName(displayName: String?): String {
    val candidate = displayName.orEmpty()
        .trim()
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .ifBlank { "model" }
    return if (candidate.endsWith(".gguf", ignoreCase = true)) candidate else "$candidate.gguf"
}

internal fun normalizedLiteRtLmImportName(displayName: String?): String {
    val candidate = displayName.orEmpty()
        .trim()
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .ifBlank { "model" }
    return if (candidate.endsWith(".litertlm", ignoreCase = true)) candidate else "$candidate.litertlm"
}

private fun ByteArray.hasGgufMagic(): Boolean =
    size >= MAGIC_SIZE &&
        this[0] == 'G'.code.toByte() &&
        this[1] == 'G'.code.toByte() &&
        this[2] == 'U'.code.toByte() &&
        this[3] == 'F'.code.toByte()

private fun ByteArray.hasZipMagic(): Boolean =
    size >= MAGIC_SIZE &&
        this[0] == 'P'.code.toByte() &&
        this[1] == 'K'.code.toByte() &&
        ((this[2] == 3.toByte() && this[3] == 4.toByte()) ||
            (this[2] == 5.toByte() && this[3] == 6.toByte()) ||
            (this[2] == 7.toByte() && this[3] == 8.toByte()))

private fun String.isMnnComponentName(): Boolean {
    val value = lowercase()
    return value.endsWith(".mnn") ||
        value.endsWith(".weight") ||
        value == "config.json" ||
        value == "llm_config.json" ||
        value == "llm.mnn.json" ||
        value.startsWith("tokenizer") ||
        value == "embeddings_bf16.bin"
}

private const val MAGIC_SIZE = 4
/**
 * Reads the entry names of a ZIP payload without extracting it, so a QAIRT package is routed to
 * the QAIRT branch instead of the MNN preflight. Bounded: a hostile or gigantic archive stops at
 * [limit] entries and the caller then falls back to the MNN path.
 */
internal fun zipEntryNames(input: InputStream, limit: Int = 4096): List<String> {
    val names = ArrayList<String>()
    runCatching {
        ZipInputStream(input.buffered()).use { zip ->
            while (names.size < limit) {
                val entry = zip.nextEntry ?: break
                names += entry.name
                zip.closeEntry()
            }
        }
    }
    return names
}
