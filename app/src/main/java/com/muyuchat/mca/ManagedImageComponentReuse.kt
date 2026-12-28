package com.muyuchat.mca

import com.muyuchat.core.download.ModelBundleInstaller
import com.muyuchat.core.download.ModelBundleComponentVerificationStatus
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale

/**
 * Reuses byte-identical components across installed image bundles by pinned SHA-256 and exact
 * byte size. Hard links are preferred so switching between split Qwen-Image-2.1 bundles (e.g.
 * Turbo <-> FP8, sharing ~6.62 GB of VAE + Qwen3-VL-8B + mmproj) takes zero extra disk space and
 * remains safe when either bundle is deleted. Cross-filesystem targets fall back to a verified
 * copy. Never trusts metadata alone before linking: the source bytes are hashed end-to-end.
 */
internal object ManagedImageComponentReuse {
    private val SHA256_HEX = Regex("^[0-9a-f]{64}$")

    fun collectCandidateBundleRoots(
        models: List<LocalImageModelRecord>,
        excludeRoots: Set<File> = emptySet()
    ): List<File> {
        val excludedPaths = excludeRoots.mapNotNull { runCatching { it.canonicalPath }.getOrNull() }.toSet()
        return models.flatMap { model ->
            buildList {
                model.bundleRoot?.takeIf(String::isNotBlank)?.let(::File)?.let(::add)
                File(model.path).parentFile?.let(::add)
                model.allPhysicalCopies().forEach { copy ->
                    copy.bundleRoot?.takeIf(String::isNotBlank)?.let(::File)?.let(::add)
                    File(copy.path).parentFile?.let(::add)
                }
            }
        }.mapNotNull { dir ->
            runCatching { dir.canonicalFile }.getOrNull()
        }.filter { dir ->
            dir.isDirectory && dir.path !in excludedPaths
        }.distinctBy(File::getPath)
    }

    /**
     * Fast, non-hashing check suitable for UI badges ("可秒装复用"). Checks exact size and audit
     * manifest SHA-256 (when available) without scanning multi-GB weight files on the caller thread.
     */
    fun hasReusableCandidate(
        bundleRoots: List<File>,
        expectedSizeBytes: Long?,
        expectedSha256: String?,
        excludeFile: File? = null
    ): Boolean {
        val normalizedSha = normalizeSha256(expectedSha256) ?: return false
        val expectedBytes = expectedSizeBytes?.takeIf { it > 0L } ?: return false
        return findCandidateFiles(bundleRoots, expectedBytes, normalizedSha, excludeFile).isNotEmpty()
    }

    /**
     * Finds a matching regular non-symlink file in [bundleRoots], verifies its exact byte size and
     * SHA-256, and materializes it at [targetFile] via hard link (zero extra bytes) or copy.
     * Returns the verified byte count if reused, or null if a network download is still needed.
     */
    fun tryReuseComponent(
        bundleRoots: List<File>,
        expectedSizeBytes: Long?,
        expectedSha256: String?,
        targetFile: File
    ): Long? {
        val normalizedSha = normalizeSha256(expectedSha256) ?: return null
        val expectedBytes = expectedSizeBytes?.takeIf { it > 0L } ?: return null
        val candidates = findCandidateFiles(bundleRoots, expectedBytes, normalizedSha, targetFile)
        for (source in candidates) {
            if (!isVerifiedRegularFile(source, expectedBytes, normalizedSha)) continue
            materializeFile(source = source, target = targetFile, expectedBytes = expectedBytes, expectedSha = normalizedSha)
            return expectedBytes
        }
        return null
    }

    internal fun findCandidateFiles(
        bundleRoots: List<File>,
        expectedBytes: Long,
        normalizedSha: String,
        excludeFile: File?
    ): List<File> {
        val excludedCanonical = excludeFile?.let { runCatching { it.canonicalPath }.getOrNull() }
        val found = linkedMapOf<String, File>()
        for (root in bundleRoots) {
            val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: continue
            if (!canonicalRoot.isDirectory) continue
            // 1. Check installer audit manifest first (fast exact SHA match).
            val auditFile = File(canonicalRoot, ModelBundleInstaller.AUDIT_FILE_NAME)
            if (auditFile.isFile) {
                val verification = runCatching { ModelBundleInstaller().verifyInstalledBundle(canonicalRoot) }.getOrNull()
                if (verification != null && verification.auditReadable) {
                    verification.components
                        .filter { component ->
                            val audit = component.audit
                            !audit.transformed &&
                                audit.observedSizeBytes == expectedBytes &&
                                audit.observedSha256.equals(normalizedSha, ignoreCase = true) &&
                                component.status in setOf(
                                    ModelBundleComponentVerificationStatus.MATCHED_SOURCE_SHA256,
                                    ModelBundleComponentVerificationStatus.MATCHED_OBSERVED_DIGEST
                                )
                        }
                        .forEach { component ->
                            val file = safeRegularDescendant(canonicalRoot, component.audit.relativePath) ?: return@forEach
                            if (file.canonicalPath != excludedCanonical && file.length() == expectedBytes) {
                                found.putIfAbsent(file.canonicalPath, file)
                            }
                        }
                }
            }
            // 2. Also scan regular files up to depth 2 by exact byte length (covers optional
            //    downloaded sidecars such as dit-turbo-convrot.safetensors or legacy bundles).
            canonicalRoot.walkTopDown()
                .maxDepth(2)
                .filter { file ->
                    !Files.isSymbolicLink(file.toPath()) &&
                        file.isFile &&
                        !file.name.startsWith('.') &&
                        file.length() == expectedBytes
                }
                .forEach { file ->
                    val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return@forEach
                    if (canonical.path.startsWith(canonicalRoot.path + File.separator) &&
                        canonical.path != excludedCanonical &&
                        isRegularNonSymlink(canonical)
                    ) {
                        found.putIfAbsent(canonical.path, canonical)
                    }
                }
        }
        return found.values.toList()
    }

    private fun materializeFile(
        source: File,
        target: File,
        expectedBytes: Long,
        expectedSha: String
    ) {
        val parent = target.canonicalFile.parentFile
            ?: throw IOException("Reuse target has no parent directory: $target")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Unable to create reuse target directory: $parent")
        }
        val tmpTarget = File(parent, ".${target.name}.reuse.tmp")
        runCatching { Files.deleteIfExists(tmpTarget.toPath()) }
        try {
            val linked = try {
                Files.createLink(tmpTarget.toPath(), source.toPath())
                true
            } catch (_: UnsupportedOperationException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: IOException) {
                // Cross-device link (EXDEV) or filesystem without hardlink support.
                false
            }
            if (!linked) {
                copyRegularFile(source, tmpTarget, expectedBytes, expectedSha)
            }
            moveAtomically(tmpTarget, target)
        } catch (error: Throwable) {
            runCatching { Files.deleteIfExists(tmpTarget.toPath()) }
            throw error
        }
    }

    private fun copyRegularFile(source: File, target: File, expectedBytes: Long, expectedSha: String) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1024 * 1024)
        var total = 0L
        FileInputStream(source).use { input ->
            FileOutputStream(target).use { output ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > expectedBytes) {
                        throw IOException("Reused component exceeded expected size: $expectedBytes")
                    }
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
                output.fd.sync()
            }
        }
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (total != expectedBytes || actualSha != expectedSha) {
            throw IOException("Reused component failed integrity verification while copying.")
        }
    }

    internal fun isVerifiedRegularFile(file: File, expectedBytes: Long, normalizedSha: String): Boolean {
        if (!isRegularNonSymlink(file) || file.length() != expectedBytes) return false
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(1024 * 1024)
            var total = 0L
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > expectedBytes) return false
                    digest.update(buffer, 0, read)
                }
            }
            total == expectedBytes &&
                digest.digest().joinToString("") { "%02x".format(it) } == normalizedSha
        }.getOrDefault(false)
    }

    private fun safeRegularDescendant(canonicalRoot: File, rawRelative: String): File? {
        if (rawRelative.isBlank() || rawRelative.startsWith('/') ||
            Regex("^[A-Za-z]:").containsMatchIn(rawRelative) ||
            rawRelative.split('/', '\\').any { it.isBlank() || it == "." || it == ".." }
        ) return null
        val candidate = runCatching {
            File(canonicalRoot, rawRelative.replace('/', File.separatorChar)).canonicalFile
        }.getOrNull() ?: return null
        if (!candidate.path.startsWith(canonicalRoot.path + File.separator)) return null
        return candidate.takeIf(::isRegularNonSymlink)
    }

    private fun isRegularNonSymlink(file: File): Boolean = runCatching {
        val attrs = Files.readAttributes(
            file.toPath(),
            BasicFileAttributes::class.java,
            LinkOption.NOFOLLOW_LINKS
        )
        attrs.isRegularFile && !attrs.isSymbolicLink && file.canRead()
    }.getOrDefault(false)

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun normalizeSha256(value: String?): String? =
        value?.trim()?.lowercase(Locale.ROOT)?.takeIf { SHA256_HEX.matches(it) }
}
