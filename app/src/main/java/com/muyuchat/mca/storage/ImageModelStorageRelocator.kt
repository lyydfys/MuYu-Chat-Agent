package com.muyuchat.mca.storage

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal data class ModelRelocationProgress(
    val completedFiles: Int,
    val totalFiles: Int,
    val copiedBytes: Long,
    val totalBytes: Long,
    val currentFileName: String
)

internal data class ModelRelocationResult(
    val movedFileCount: Int,
    val movedBytes: Long,
    val reusedExistingCount: Int,
    val updatedCatalogRecords: Int,
    val targetMode: ModelStorageMode,
    val targetRoot: File
)

private data class RelocatorJournalEntry(
    val category: ModelStorageCategory,
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String
)

private enum class StageMatchState {
    AT_DESTINATION,
    AT_STAGING,
    NEEDS_COPY
}

/**
 * Transactionally relocates downloaded/imported image models and companion assets
 * (`image_loras`, `image_upscalers`, `textual_inversions`) between app-private storage and public
 * `Download/MCA/`:
 * 1. Pre-checks case-insensitive path collisions and free disk space (+ 256 MB margin).
 * 2. Writes `.moving.json` journal and stages copies under `.staging/`, reusing already-verified
 *    `.staging/` files across interrupted/crash-resumed runs with matching direction.
 * 3. Promotes staged files into targets, rewrites companion TI `records.json` paths when migrated,
 *    atomically rewrites the persisted catalog paths via [onCommitCatalogRewrite], persists the new
 *    [ModelStorageMode], creates `.nomedia` on public Downloads, and removes `.moving.json`.
 * 4. Deletes migrated source files ONLY after target SHA-256 verification and catalog commit.
 *
 * Native `.so` libraries and `lib/` / `native_libs/` / `jniLibs/` directories are explicitly
 * skipped so native engine binaries never leave app-private storage.
 */
internal class ImageModelStorageRelocator(
    private val locationStore: ModelStorageLocationStore,
    private val minFreeMarginBytes: Long = DEFAULT_FREE_MARGIN_BYTES,
    private val usableSpaceProvider: (File) -> Long = ::defaultUsableSpaceBytes
) {
    fun inspectPendingRelocationMode(): ModelStorageMode? {
        for (mode in ModelStorageMode.entries) {
            val root = runCatching { locationStore.dirForMode(mode).canonicalFile }.getOrNull() ?: continue
            val journalFile = File(root, JOURNAL_FILE_NAME)
            val stagingDir = File(root, STAGING_DIR_NAME)
            if (!journalFile.isFile || !stagingDir.isDirectory) continue
            val sourceMode = oppositeMode(mode)
            val sourceRoot = runCatching { locationStore.dirForMode(sourceMode).canonicalFile }.getOrNull() ?: continue
            if (readResumableJournalTargetMode(journalFile, sourceRoot, root, mode) == mode) {
                return mode
            }
        }
        return null
    }

    fun resumePendingRelocationIfAny(
        onCommitCatalogRewrite: (oldRoot: File, newRoot: File) -> Int,
        onProgress: (ModelRelocationProgress) -> Unit = {},
        checkCancelled: () -> Unit = {}
    ): ModelRelocationResult? {
        val pendingMode = inspectPendingRelocationMode() ?: return null
        if (pendingMode == ModelStorageMode.EXTERNAL_DOWNLOADS && !locationStore.hasExternalStorageAccess()) {
            return null
        }
        return relocate(
            targetMode = pendingMode,
            onCommitCatalogRewrite = onCommitCatalogRewrite,
            onProgress = onProgress,
            checkCancelled = checkCancelled
        )
    }

    fun relocate(
        targetMode: ModelStorageMode,
        onCommitCatalogRewrite: (oldRoot: File, newRoot: File) -> Int,
        onProgress: (ModelRelocationProgress) -> Unit = {},
        checkCancelled: () -> Unit = {}
    ): ModelRelocationResult {
        if (targetMode == ModelStorageMode.EXTERNAL_DOWNLOADS) {
            check(locationStore.hasExternalStorageAccess()) {
                "External storage permission is required before moving models to Download/MCA."
            }
        }

        val sourceMode = oppositeMode(targetMode)
        val sourceRoot = locationStore.dirForMode(sourceMode)
        val targetRoot = locationStore.dirForMode(targetMode)

        val canonicalSource = sourceRoot.canonicalFile
        val canonicalTarget = targetRoot.canonicalFile
        require(canonicalSource.path != canonicalTarget.path) {
            "Source and target model directories must differ."
        }
        require(!canonicalTarget.path.startsWith(canonicalSource.path + File.separator)) {
            "Target directory cannot be nested inside source directory."
        }

        recoverInterruptedRelocation(sourceRoot)
        val stagingDir = File(canonicalTarget, STAGING_DIR_NAME)
        val journalFile = File(canonicalTarget, JOURNAL_FILE_NAME)
        val canResumeExisting = readResumableJournalTargetMode(
            journalFile = journalFile,
            expectedSourceRoot = canonicalSource,
            expectedTargetRoot = canonicalTarget,
            expectedTargetMode = targetMode
        ) == targetMode && stagingDir.isDirectory
        if (!canResumeExisting) {
            recoverInterruptedRelocation(targetRoot)
        }
        if (!targetRoot.exists()) {
            check(targetRoot.mkdirs()) {
                "Unable to create target model directory: ${targetRoot.absolutePath}"
            }
        }
        if (targetMode == ModelStorageMode.EXTERNAL_DOWNLOADS) {
            ensureNoMediaMarker(canonicalTarget)
            canonicalTarget.parentFile?.takeIf { it.name == "MCA" }?.let(::ensureNoMediaMarker)
        }

        val categoryPairs = ModelStorageCategory.entries.map { category ->
            val src = locationStore.categoryDirForMode(category, sourceMode).canonicalFile
            val dst = locationStore.categoryDirForMode(category, targetMode).canonicalFile
            Triple(category, src, dst)
        }
        val categoryLookup = categoryPairs.associate { (cat, src, dst) -> cat to (src to dst) }

        val candidates = buildList {
            for ((category, src, _) in categoryPairs) {
                val files = collectRelocatableFiles(src)
                if (files.isEmpty()) continue
                val relPaths = files.map { file ->
                    file.canonicalFile.relativeTo(src).invariantSeparatorsPath
                }
                validateNoCaseInsensitiveCollisions(category, relPaths)
                files.zip(relPaths).forEach { (file, rel) ->
                    add(Triple(category, file, rel))
                }
            }
        }

        if (candidates.isEmpty()) {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            if (journalFile.exists()) journalFile.delete()
            val updated = onCommitCatalogRewrite(canonicalSource, canonicalTarget)
            check(locationStore.saveMode(targetMode)) { "Unable to persist active storage mode." }
            return ModelRelocationResult(
                movedFileCount = 0,
                movedBytes = 0L,
                reusedExistingCount = 0,
                updatedCatalogRecords = updated,
                targetMode = targetMode,
                targetRoot = targetRoot
            )
        }

        val totalBytes = candidates.sumOf { (_, file, _) -> file.length() }
        val entries = candidates.map { (category, file, rel) ->
            checkCancelled()
            RelocatorJournalEntry(
                category = category,
                relativePath = rel,
                sizeBytes = file.length(),
                sha256 = computeSha256(file, checkCancelled)
            )
        }

        val initialStates = entries.map { entry ->
            checkCancelled()
            val (_, dstRoot) = categoryLookup.getValue(entry.category)
            val targetFile = File(dstRoot, entry.relativePath)
            val stagedFile = stagedFileForEntry(stagingDir, entry)
            when {
                isVerifiedMatch(targetFile, entry, checkCancelled) -> StageMatchState.AT_DESTINATION
                canResumeExisting && isVerifiedMatch(stagedFile, entry, checkCancelled) -> StageMatchState.AT_STAGING
                else -> StageMatchState.NEEDS_COPY
            }
        }

        val neededUncopiedBytes = entries.indices
            .filter { initialStates[it] == StageMatchState.NEEDS_COPY }
            .sumOf { entries[it].sizeBytes }
        val availableBytes = usableSpaceProvider(canonicalTarget)
        val requiredBytes = neededUncopiedBytes + minFreeMarginBytes
        check(availableBytes >= requiredBytes) {
            "Insufficient free space at ${canonicalTarget.absolutePath}: " +
                "need ${requiredBytes}B (${neededUncopiedBytes}B data + ${minFreeMarginBytes}B margin), " +
                "available ${availableBytes}B"
        }

        writeJournal(journalFile, canonicalSource, canonicalTarget, targetMode, entries)

        var copiedBytes = 0L
        var reusedCount = 0
        try {
            entries.forEachIndexed { index, entry ->
                checkCancelled()
                val (srcRoot, dstRoot) = categoryLookup.getValue(entry.category)
                val sourceFile = File(srcRoot, entry.relativePath)
                val targetFile = File(dstRoot, entry.relativePath)
                val stagedFile = stagedFileForEntry(stagingDir, entry)

                onProgress(
                    ModelRelocationProgress(
                        completedFiles = index,
                        totalFiles = entries.size,
                        copiedBytes = copiedBytes,
                        totalBytes = totalBytes,
                        currentFileName = sourceFile.name
                    )
                )

                when (initialStates[index]) {
                    StageMatchState.AT_DESTINATION, StageMatchState.AT_STAGING -> {
                        reusedCount += 1
                        copiedBytes += entry.sizeBytes
                        return@forEachIndexed
                    }
                    StageMatchState.NEEDS_COPY -> {
                        if (isVerifiedMatch(targetFile, entry, checkCancelled)) {
                            reusedCount += 1
                            copiedBytes += entry.sizeBytes
                            return@forEachIndexed
                        }
                    }
                }

                stagedFile.parentFile?.let { parent ->
                    if (!parent.exists()) {
                        check(parent.mkdirs()) { "Unable to create staging dir: ${parent.absolutePath}" }
                    }
                }
                copyFileVerified(sourceFile, stagedFile, entry.sizeBytes, entry.sha256, checkCancelled)
                copiedBytes += entry.sizeBytes
            }

            checkCancelled()

            // Commit staged files into final destination before updating catalog or pruning sources.
            for (entry in entries) {
                val (_, dstRoot) = categoryLookup.getValue(entry.category)
                if (!dstRoot.exists()) {
                    check(dstRoot.mkdirs()) { "Unable to create destination root: ${dstRoot.absolutePath}" }
                }
                if (targetMode == ModelStorageMode.EXTERNAL_DOWNLOADS) {
                    ensureNoMediaMarker(dstRoot)
                }
                val targetFile = File(dstRoot, entry.relativePath)
                if (isVerifiedMatch(targetFile, entry, checkCancelled)) {
                    continue
                }
                val stagedFile = stagedFileForEntry(stagingDir, entry)
                require(stagedFile.isFile) { "Missing staged file for commit: ${entry.relativePath}" }
                targetFile.parentFile?.let { parent ->
                    if (!parent.exists()) {
                        check(parent.mkdirs()) { "Unable to create destination dir: ${parent.absolutePath}" }
                    }
                }
                if (targetFile.exists()) {
                    check(targetFile.delete()) { "Unable to replace stale target file: ${targetFile.absolutePath}" }
                }
                if (!stagedFile.renameTo(targetFile)) {
                    copyFileVerified(stagedFile, targetFile, entry.sizeBytes, entry.sha256, checkCancelled)
                }
                check(isVerifiedMatch(targetFile, entry, checkCancelled)) {
                    "Committed file verification failed: ${targetFile.absolutePath}"
                }
            }

            val (tiSrc, tiDst) = categoryLookup.getValue(ModelStorageCategory.IMAGE_TEXTUAL_INVERSIONS)
            rewriteTextualInversionManifestPathsIfPresent(tiSrc, tiDst)

            val updatedCatalogRecords = onCommitCatalogRewrite(canonicalSource, canonicalTarget)
            check(locationStore.saveMode(targetMode)) { "Unable to persist relocated storage mode." }

            // Journal & staging removed once new location and catalog are committed.
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            if (journalFile.exists()) journalFile.delete()

            // Prune only verified source files. Native .so and unmigrated files remain untouched.
            for (entry in entries) {
                val (srcRoot, dstRoot) = categoryLookup.getValue(entry.category)
                val src = File(srcRoot, entry.relativePath)
                val dst = File(dstRoot, entry.relativePath)
                if (dst.isFile && (dst.length() == entry.sizeBytes || isRewrittenManifest(entry, dst)) && src.isFile) {
                    runCatching { src.delete() }
                }
            }
            for ((_, srcRoot, _) in categoryPairs) {
                pruneEmptyModelSubdirs(srcRoot)
            }

            onProgress(
                ModelRelocationProgress(
                    completedFiles = entries.size,
                    totalFiles = entries.size,
                    copiedBytes = totalBytes,
                    totalBytes = totalBytes,
                    currentFileName = ""
                )
            )

            return ModelRelocationResult(
                movedFileCount = entries.size,
                movedBytes = totalBytes,
                reusedExistingCount = reusedCount,
                updatedCatalogRecords = updatedCatalogRecords,
                targetMode = targetMode,
                targetRoot = targetRoot
            )
        } catch (cancelled: CancellationException) {
            runCatching {
                if (stagingDir.exists()) stagingDir.deleteRecursively()
                if (journalFile.exists()) journalFile.delete()
            }
            throw cancelled
        } catch (failure: Throwable) {
            runCatching {
                if (stagingDir.exists()) stagingDir.deleteRecursively()
                if (journalFile.exists()) journalFile.delete()
            }
            throw failure
        }
    }

    companion object {
        internal const val JOURNAL_FILE_NAME = ".moving.json"
        internal const val STAGING_DIR_NAME = ".staging"
        internal const val COMPANION_STAGING_DIR = "__companion__"
        internal const val NOMEDIA_FILE_NAME = ".nomedia"
        internal const val DEFAULT_FREE_MARGIN_BYTES = 256L * 1024L * 1024L
        private const val IO_BUFFER_BYTES = 256 * 1024

        internal fun recoverInterruptedRelocation(root: File): Int {
            if (!root.isDirectory) return 0
            var cleaned = 0
            val staging = File(root, STAGING_DIR_NAME)
            if (staging.exists()) {
                if (staging.deleteRecursively()) cleaned += 1
            }
            val journal = File(root, JOURNAL_FILE_NAME)
            if (journal.exists()) {
                if (journal.delete()) cleaned += 1
            }
            return cleaned
        }

        internal fun isNativeBinaryOrControlRelativePath(relativeInvariantPath: String): Boolean {
            val segments = relativeInvariantPath
                .replace('\\', '/')
                .split('/')
                .filter { it.isNotEmpty() }
            if (segments.isEmpty()) return true
            if (segments.any { it.startsWith(".") }) return true
            if (segments.any { it.lowercase() in NATIVE_BINARY_DIR_NAMES }) return true
            val leaf = segments.last().lowercase()
            return leaf.endsWith(".so") || ".so." in leaf
        }

        private fun oppositeMode(mode: ModelStorageMode): ModelStorageMode = when (mode) {
            ModelStorageMode.EXTERNAL_DOWNLOADS -> ModelStorageMode.INTERNAL_APP_PRIVATE
            ModelStorageMode.INTERNAL_APP_PRIVATE -> ModelStorageMode.EXTERNAL_DOWNLOADS
        }

        internal fun validateNoCaseInsensitiveCollisions(
            category: ModelStorageCategory,
            relativePaths: List<String>
        ) {
            val collision = relativePaths
                .groupBy { it.lowercase(Locale.ROOT) }
                .values
                .firstOrNull { group -> group.distinct().size > 1 }
            if (collision != null) {
                throw IllegalStateException(
                    "Case-insensitive filename collision in ${category.subDir}: ${collision.joinToString()}"
                )
            }
        }

        private fun stagedFileForEntry(stagingDir: File, entry: RelocatorJournalEntry): File =
            if (entry.category == ModelStorageCategory.IMAGE_MODELS) {
                File(stagingDir, entry.relativePath)
            } else {
                File(stagingDir, "$COMPANION_STAGING_DIR/${entry.category.subDir}/${entry.relativePath}")
            }

        private fun isVerifiedMatch(
            file: File,
            entry: RelocatorJournalEntry,
            checkCancelled: () -> Unit
        ): Boolean = file.isFile &&
            file.length() == entry.sizeBytes &&
            computeSha256(file, checkCancelled) == entry.sha256

        private fun isRewrittenManifest(entry: RelocatorJournalEntry, dst: File): Boolean =
            entry.category == ModelStorageCategory.IMAGE_TEXTUAL_INVERSIONS &&
                entry.relativePath == "records.json" &&
                dst.length() > 0L

        private fun ensureNoMediaMarker(dir: File) {
            if (!dir.isDirectory) return
            runCatching {
                val nomedia = File(dir, NOMEDIA_FILE_NAME)
                if (!nomedia.exists()) nomedia.createNewFile()
            }
        }

        private fun readResumableJournalTargetMode(
            journalFile: File,
            expectedSourceRoot: File,
            expectedTargetRoot: File,
            expectedTargetMode: ModelStorageMode
        ): ModelStorageMode? = runCatching {
            if (!journalFile.isFile) return null
            val json = JSONObject(journalFile.readText(Charsets.UTF_8))
            val recordedMode = ModelStorageMode.fromWireName(json.optString("targetMode"))
            val recordedSource = File(json.getString("sourceRoot")).canonicalFile
            val recordedTarget = File(json.getString("targetRoot")).canonicalFile
            if (recordedMode == expectedTargetMode &&
                recordedSource.path == expectedSourceRoot.path &&
                recordedTarget.path == expectedTargetRoot.path
            ) {
                recordedMode
            } else {
                null
            }
        }.getOrNull()

        private fun rewriteTextualInversionManifestPathsIfPresent(oldTiRoot: File, newTiRoot: File) {
            val manifest = File(newTiRoot, "records.json")
            if (!manifest.isFile) return
            val oldCanonical = oldTiRoot.canonicalFile
            val newCanonical = newTiRoot.canonicalFile
            if (oldCanonical.path == newCanonical.path) return
            runCatching {
                val raw = manifest.readText(Charsets.UTF_8)
                val envelope = JSONObject(raw)
                val records = envelope.optJSONArray("records") ?: return@runCatching
                var changed = false
                for (index in 0 until records.length()) {
                    val obj = records.optJSONObject(index) ?: continue
                    val fileName = obj.optString("fileName")
                    val currentPath = obj.optString("path")
                    if (fileName.isNotBlank() && currentPath.isNotBlank()) {
                        val candidate = runCatching { File(currentPath).canonicalFile }.getOrNull()
                        if (candidate == null || candidate.parentFile == oldCanonical) {
                            obj.put("path", File(newCanonical, fileName).canonicalPath)
                            changed = true
                        }
                    }
                }
                if (changed) {
                    val tmp = File(newCanonical, ".records.json.reloc.tmp")
                    tmp.writeText(envelope.toString(), Charsets.UTF_8)
                    if (manifest.exists()) manifest.delete()
                    if (!tmp.renameTo(manifest)) {
                        manifest.writeText(envelope.toString(), Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            }
        }

        private fun defaultUsableSpaceBytes(dir: File): Long {
            val existing = generateSequence(dir) { it.parentFile }.firstOrNull { it.exists() } ?: dir
            return existing.usableSpace
        }

        private fun collectRelocatableFiles(root: File): List<File> {
            if (!root.isDirectory) return emptyList()
            return root.walkTopDown()
                .onEnter { dir ->
                    val name = dir.name
                    dir == root || (!name.startsWith(".") && name.lowercase() !in NATIVE_BINARY_DIR_NAMES)
                }
                .filter { file ->
                    if (!file.isFile) return@filter false
                    val rel = file.canonicalFile.relativeTo(root).invariantSeparatorsPath
                    !isNativeBinaryOrControlRelativePath(rel)
                }
                .sortedBy { it.canonicalPath }
                .toList()
        }

        private fun pruneEmptyModelSubdirs(root: File) {
            if (!root.isDirectory) return
            root.walkBottomUp()
                .filter { it.isDirectory && it != root && !it.name.startsWith(".") }
                .forEach { dir ->
                    if (dir.listFiles().isNullOrEmpty()) {
                        runCatching { dir.delete() }
                    }
                }
        }

        private fun copyFileVerified(
            source: File,
            destination: File,
            expectedBytes: Long,
            expectedSha256: String,
            checkCancelled: () -> Unit
        ) {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(IO_BUFFER_BYTES)
            var total = 0L
            FileInputStream(source).use { input ->
                FileOutputStream(destination).use { output ->
                    while (true) {
                        checkCancelled()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        total += read
                    }
                    output.fd.sync()
                }
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            check(total == expectedBytes && actualSha == expectedSha256) {
                "Staged file checksum mismatch for ${source.name}: expected=$expectedSha256 actual=$actualSha"
            }
        }

        private fun computeSha256(file: File, checkCancelled: () -> Unit): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(IO_BUFFER_BYTES)
            FileInputStream(file).use { input ->
                while (true) {
                    checkCancelled()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        private fun writeJournal(
            journalFile: File,
            sourceRoot: File,
            targetRoot: File,
            targetMode: ModelStorageMode,
            entries: List<RelocatorJournalEntry>
        ) {
            val payload = JSONObject()
                .put("version", 2)
                .put("sourceRoot", sourceRoot.absolutePath)
                .put("targetRoot", targetRoot.absolutePath)
                .put("targetMode", targetMode.wireName)
                .put("startedAtMs", System.currentTimeMillis())
                .put(
                    "entries",
                    JSONArray().apply {
                        entries.forEach { entry ->
                            put(
                                JSONObject()
                                    .put("category", entry.category.subDir)
                                    .put("relativePath", entry.relativePath)
                                    .put("sizeBytes", entry.sizeBytes)
                                    .put("sha256", entry.sha256)
                            )
                        }
                    }
                )
            val tmp = File(journalFile.parentFile, "$JOURNAL_FILE_NAME.tmp")
            tmp.writeText(payload.toString(2), Charsets.UTF_8)
            if (journalFile.exists()) journalFile.delete()
            if (!tmp.renameTo(journalFile)) {
                journalFile.writeText(payload.toString(2), Charsets.UTF_8)
                tmp.delete()
            }
        }

        private val NATIVE_BINARY_DIR_NAMES = setOf("lib", "libs", "native_libs", "jnilibs")
    }
}
