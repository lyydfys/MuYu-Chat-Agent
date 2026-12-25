package com.muyuchat.core.download

import java.io.File

/**
 * Cheap inventory check for the recommendation card. Reuse the installer’s observed digests,
 * never hash gigabytes while scrolling. The installer remains responsible for byte verification.
 * Call on an IO dispatcher.
 */
fun ModelScopeRecommendedModel.installedGgufBytes(primary: File, boundProjector: String?): Long? {
    val root = primary.parentFile ?: return null
    if (primary.name != ggufShards.firstOrNull()?.fileName?.substringAfterLast('/')) return null
    val auditFile = File(root, ModelBundleInstaller.AUDIT_FILE_NAME)
    if (!auditFile.isFile || auditFile.length() !in 1L..2_097_152L) return null
    val audit = readAuditManifest(auditFile) ?: return null
    val expected = buildList {
        ggufShards.forEach { add(it.copy(fileName = it.fileName.substringAfterLast('/'))) }
        dflash2Draft?.let { add(GgufShardSpec(DFlash2DraftSpec.FILE_NAME, it.expectedSizeBytes, it.sha256)) }
        ggufShardProjector?.let {
            val path = it.relativePath ?: it.fileName.substringAfterLast('/')
            if (boundProjector != File(root, path).absolutePath) return null
            add(GgufShardSpec(path, it.expectedSizeBytes, it.sha256))
        }
    }
    var total = 0L
    for (spec in expected) {
        val observed = audit.singleOrNull { it.relativePath == spec.fileName } ?: return null
        val file = File(root, spec.fileName)
        if (!file.isFile || !file.canRead() || file.length() != observed.observedSizeBytes ||
            observed.observedSizeBytes <= 0 || observed.transformed ||
            (spec.expectedSizeBytes != null && observed.observedSizeBytes != spec.expectedSizeBytes) ||
            (spec.sha256 != null && !observed.observedSha256.equals(spec.sha256, true))
        ) return null
        total += observed.observedSizeBytes
    }
    return total
}
