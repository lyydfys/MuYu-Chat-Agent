package com.muyuchat.core.modelstore

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** Process-local, bounded reuse for repeated Activity starts only. Explicit audits always hash. */
internal object ModelIdentityAudit {
    data class Stamp(val key: String?, val bytes: Long, val modified: FileTime, val directory: Boolean)
    private data class Verified(val stamp: Stamp, val digest: String)
    private val verified = LinkedHashMap<String, Verified>()

    @Synchronized fun <T> serialized(block: () -> T): T = block()

    private fun stamp(path: String): Stamp? = try {
        val attrs = Files.readAttributes(File(path).toPath(), BasicFileAttributes::class.java)
        // Windows NIO omits fileKey. Creation time also distinguishes replacement files.
        val key = attrs.fileKey()?.toString() ?: attrs.creationTime().takeIf { it.toMillis() > 0 }?.toString()
        Stamp(key, attrs.size(), attrs.lastModifiedTime(), attrs.isDirectory)
    } catch (_: java.io.IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    fun snapshot(models: List<ModelManifest>): Map<String, Stamp?> = models
        .flatMap { listOfNotNull(it.path, it.visionProjectorPath) }.distinct().associateWith(::stamp)

    fun inspect(
        model: ModelManifest, before: Map<String, Stamp?>, startup: Boolean,
        full: (ModelManifest) -> ModelManifest
    ): ModelManifest {
        val path = model.path
        val mark = before[path]
        if (mark == null || mark.directory || mark.key == null || model.visionProjectorPath != null ||
            model.runtime == ChatModelRuntime.MNN || model.runtime == ChatModelRuntime.GENIEX_QAIRT
        ) return full(model)
        if (startup && model.integrityState == ModelIntegrityState.COMPLETE &&
            model.sizeBytes == mark.bytes && verified[path] == Verified(mark, model.sha256) &&
            File(path).canRead()
        ) return model
        verified.remove(path)
        val checked = full(model)
        if (checked.integrityState == ModelIntegrityState.COMPLETE && mark == stamp(path)) {
            if (verified.size >= 128) verified.remove(verified.keys.first())
            verified[path] = Verified(mark, checked.sha256)
        }
        return checked
    }
}
