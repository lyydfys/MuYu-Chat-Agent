package com.muyuchat.mca.video.worker

import java.io.File
import java.security.MessageDigest

/**
 * Bounded LRU disk cache manager for external-engine UMT5/T5 pure-text conditioning embeddings.
 *
 * The directory is scoped by encoder fingerprint (`<root>/<encoderSha16>/`) so switching between
 * Q4_K_M and Q8_0 (or any future encoder quantization) never collides. The native side reads/writes
 * atomic `.emb` files when `MCA_UMT5_CACHE_DIR` points at the directory prepared here; until the
 * rebuilt `libstable-diffusion.so` carrying patch `0018-umt5-embedding-cache.patch` is packaged,
 * the directory stays cleanly provisioned and empty with zero overhead or error.
 */
object UmT5EmbeddingCache {
    const val DEFAULT_MAX_BYTES: Long = 256L * 1024L * 1024L
    const val DEFAULT_MAX_ENTRIES: Int = 32
    private const val EMB_EXTENSION = ".emb"
    private const val TMP_INFIX = ".tmp."

    fun scopedDirectory(cacheRoot: File, encoderFingerprint: String): File {
        val cleanKey = sanitizeKey(encoderFingerprint)
        return File(cacheRoot, cleanKey)
    }

    /**
     * Ensures the scoped cache directory exists, removes stale `.tmp.*` leftovers older than
     * [staleTmpAgeMs], and evicts least-recently-modified `.emb` files until both count and byte
     * budgets hold. Returns the scoped directory when ready, or null if creation failed.
     */
    fun prepareAndPrune(
        cacheRoot: File,
        encoderFingerprint: String,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        nowMs: Long = System.currentTimeMillis(),
        staleTmpAgeMs: Long = 60L * 60L * 1000L,
    ): File? {
        val dir = scopedDirectory(cacheRoot, encoderFingerprint)
        if (!dir.exists() && !dir.mkdirs()) return null
        if (!dir.isDirectory) return null
        pruneDirectory(dir, maxBytes, maxEntries, nowMs, staleTmpAgeMs)
        return dir
    }

    fun pruneDirectory(
        scopedDir: File,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        maxEntries: Int = DEFAULT_MAX_ENTRIES,
        nowMs: Long = System.currentTimeMillis(),
        staleTmpAgeMs: Long = 60L * 60L * 1000L,
    ) {
        val entries = scopedDir.listFiles()?.toList().orEmpty()
        entries.filter { it.isFile && it.name.contains(TMP_INFIX) && nowMs - it.lastModified() >= staleTmpAgeMs }
            .forEach { runCatching { it.delete() } }

        val cached = entries
            .filter { it.isFile && it.name.endsWith(EMB_EXTENSION) }
            .sortedBy { it.lastModified() }
            .toMutableList()
        var totalBytes = cached.sumOf { it.length() }
        while (cached.isNotEmpty() && (cached.size > maxEntries || totalBytes > maxBytes)) {
            val victim = cached.removeAt(0)
            val len = victim.length()
            if (runCatching { victim.delete() }.getOrDefault(false)) {
                totalBytes -= len
            }
        }
    }

    fun sanitizeKey(encoderFingerprint: String): String {
        val normalized = encoderFingerprint.trim().lowercase()
        val hex = if (normalized.matches(Regex("^[0-9a-f]{16,}$"))) {
            normalized.take(16)
        } else {
            sha256Hex(normalized.ifEmpty { "default" }).take(16)
        }
        return "enc-$hex"
    }

    private fun sha256Hex(input: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { b -> (b.toInt() and 0xff).toString(16).padStart(2, '0') }
}
