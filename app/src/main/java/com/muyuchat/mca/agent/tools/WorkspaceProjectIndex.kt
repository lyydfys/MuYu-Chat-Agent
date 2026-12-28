package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentFileEntry
import com.muyuchat.core.agent.contract.AgentFileKind
import com.muyuchat.core.agent.contract.AgentFileResult
import com.muyuchat.core.agent.contract.AgentWorkspaceFilePort
import java.security.MessageDigest
import kotlin.math.min

/**
 * Bounded, pure-Kotlin project indexer and ranked searcher over [AgentWorkspaceFilePort] (C01).
 *
 * Uses only [filePort] (no host filesystem APIs). Excluded dirs, build outputs, and credentials
 * are never read. Cache entries are keyed by `(workspaceId, fileVersionsHash, indexVersion)` and
 * cleared explicitly via [invalidate] or [clear] on workspace close or grant revocation.
 */
enum class ProjectFileClassification {
    REGULAR_TEXT,
    BINARY_OR_UNKNOWN_ENCODING,
    EXCLUDED,
    OVERSIZED,
    UNREADABLE
}

data class ProjectIndexCacheKey(val workspaceId: String, val fileVersionsHash: String, val indexVersion: Int)

data class ProjectIndexConfig(
    val roots: List<String> = listOf("inputs", "artifacts"),
    val indexVersion: Int = WorkspaceProjectIndex.DEFAULT_INDEX_VERSION,
    val userExcludedPaths: Set<String> = emptySet(),
    val maxDirectories: Int = 64,
    val maxFiles: Int = 256,
    val maxPagesPerDirectory: Int = 8,
    val listPageSize: Int = 100,
    val maxFileBytes: Long = 128L * 1024,
    val maxTotalIndexedBytes: Long = 2L * 1024 * 1024,
    val readWindowBytes: Int = 16_384,
    val maxReadWindowsPerFile: Int = 8,
    val maxCachedWorkspaces: Int = 4
)

data class SkippedProjectFile(val relativePath: String, val classification: ProjectFileClassification, val reason: String)

data class IndexedMatch(
    val relativePath: String,
    val lineNumber: Int,
    val lineExcerpt: String,
    val sha256: String,
    val score: Int,
    val matchReason: String
)

data class WorkspaceIndexSummary(
    val cacheKey: ProjectIndexCacheKey, val indexedFileCount: Int, val indexedBytes: Long,
    val skippedFiles: List<SkippedProjectFile>, val truncated: Boolean, val cacheHit: Boolean
)

data class ProjectSearchResult(
    val query: String, val cacheKey: ProjectIndexCacheKey, val matches: List<IndexedMatch>,
    val truncated: Boolean, val indexedFileCount: Int, val totalMatchesBeforeCap: Int,
    val skippedFiles: List<SkippedProjectFile>, val cacheHit: Boolean
)

class WorkspaceProjectIndex(private val filePort: AgentWorkspaceFilePort) {
    private data class IndexedFile(val relativePath: String, val sha256: String, val lines: List<String>)
    private data class LoadedIndex(val entry: CachedIndex, val cacheHit: Boolean)
    private data class ExcerptResult(val text: String, val trimmed: Boolean)
    private data class CachedIndex(
        val cacheKey: ProjectIndexCacheKey,
        val configDigest: String,
        val files: List<IndexedFile>,
        val skippedFiles: List<SkippedProjectFile>,
        val indexedBytes: Long,
        val truncated: Boolean
    )
    private data class DiscoveryResult(
        val allEntries: List<AgentFileEntry>,
        val candidateFiles: List<AgentFileEntry>,
        val skipped: List<SkippedProjectFile>,
        val truncated: Boolean
    )
    private sealed interface ReadOutcome {
        data class Ok(val content: String, val sha256: String) : ReadOutcome
        data class Skipped(
            val classification: ProjectFileClassification,
            val reason: String,
            val truncated: Boolean = false
        ) : ReadOutcome
    }

    private val cacheLock = Any()
    private val cache = LinkedHashMap<ProjectIndexCacheKey, CachedIndex>()

    suspend fun indexWorkspace(
        workspaceId: String,
        taskId: String,
        config: ProjectIndexConfig = ProjectIndexConfig(),
        externalVersionToken: String? = null
    ): WorkspaceIndexSummary {
        val (entry, hit) = loadOrBuildIndex(workspaceId, taskId, config, externalVersionToken)
        return WorkspaceIndexSummary(entry.cacheKey, entry.files.size, entry.indexedBytes, entry.skippedFiles, entry.truncated, hit)
    }

    suspend fun search(
        workspaceId: String,
        taskId: String,
        query: String,
        maxCandidates: Int = DEFAULT_MAX_CANDIDATES,
        maxExcerptChars: Int = DEFAULT_MAX_EXCERPT_CHARS,
        recentPaths: List<String> = emptyList(),
        errorLines: Map<String, Set<Int>> = emptyMap(),
        config: ProjectIndexConfig = ProjectIndexConfig(),
        externalVersionToken: String? = null
    ): ProjectSearchResult {
        require(query.isNotEmpty() && query.length <= MAX_QUERY_CHARS) { "Search query length must be within 1..$MAX_QUERY_CHARS." }
        require(query.none { it < ' ' }) { "Search query must not contain control characters." }
        val cappedCandidates = maxCandidates.coerceIn(1, HARD_MAX_CANDIDATES)
        val cappedExcerpt = maxExcerptChars.coerceIn(16, HARD_MAX_EXCERPT_CHARS)
        val (entry, hit) = loadOrBuildIndex(workspaceId, taskId, config, externalVersionToken)

        val recentBoosts = HashMap<String, Int>(recentPaths.size).also { map ->
            recentPaths.forEachIndexed { idx, path -> map.putIfAbsent(path, (MAX_RECENT_BOOST - idx).coerceAtLeast(1)) }
        }
        val queryLower = query.lowercase()
        val symbolDefPattern = buildSymbolDefinitionPattern(query)
        val wordPattern = buildWordPattern(query)
        val candidates = ArrayList<IndexedMatch>()
        var excerptTrimmed = false

        for (file in entry.files) {
            val fileName = file.relativePath.substringAfterLast('/')
            val fileMatches = fileName.contains(query, ignoreCase = true) || file.relativePath.contains(query, ignoreCase = true)
            val fileErrorLines = errorLines[file.relativePath].orEmpty()
            val recentBoost = recentBoosts[file.relativePath] ?: 0
            for (index in file.lines.indices) {
                val cleanLine = if (index == 0) file.lines[index].removePrefix("\uFEFF") else file.lines[index]
                val exactCase = cleanLine.contains(query, ignoreCase = false)
                if (!exactCase && !cleanLine.contains(query, ignoreCase = true)) continue

                val lineNumber = index + 1
                val reasons = ArrayList<String>(5)
                var score = BASE_REFERENCE_SCORE
                if (exactCase) {
                    score += EXACT_CASE_SCORE; reasons.add("exact_case")
                } else {
                    reasons.add("case_insensitive")
                }
                when {
                    symbolDefPattern.containsMatchIn(cleanLine) -> { score += SYMBOL_DEF_SCORE; reasons.add("symbol_definition") }
                    wordPattern.containsMatchIn(cleanLine) -> { score += EXACT_WORD_SCORE; reasons.add("exact_symbol") }
                    else -> reasons.add("reference")
                }
                if (fileMatches) { score += FILENAME_SCORE; reasons.add("filename") }
                if (lineNumber in fileErrorLines) { score += ERROR_LINE_SCORE; reasons.add("error_line") }
                if (recentBoost > 0) { score += recentBoost; reasons.add("recent_file") }

                val matchAt = cleanLine.lowercase().indexOf(queryLower).coerceAtLeast(0)
                val excerpt = boundedExcerpt(cleanLine, matchAt, query.length, cappedExcerpt)
                if (excerpt.trimmed) excerptTrimmed = true
                candidates.add(IndexedMatch(file.relativePath, lineNumber, excerpt.text, file.sha256, score, reasons.joinToString(",")))
            }
        }

        val sorted = candidates.sortedWith(
            compareByDescending<IndexedMatch> { it.score }.thenBy { it.relativePath }.thenBy { it.lineNumber }
        )
        val totalBeforeCap = sorted.size
        val page = if (totalBeforeCap > cappedCandidates) sorted.take(cappedCandidates) else sorted
        return ProjectSearchResult(
            query = query,
            cacheKey = entry.cacheKey,
            matches = page,
            truncated = entry.truncated || totalBeforeCap > cappedCandidates || excerptTrimmed,
            indexedFileCount = entry.files.size,
            totalMatchesBeforeCap = totalBeforeCap,
            skippedFiles = entry.skippedFiles,
            cacheHit = hit
        )
    }

    /** Clears cached index state for a workspace on close or read-grant revocation. */
    fun invalidate(workspaceId: String) {
        synchronized(cacheLock) { cache.keys.removeAll { it.workspaceId == workspaceId } }
    }

    /** Clears all cached workspace indexes. */
    fun clear() {
        synchronized(cacheLock) { cache.clear() }
    }

    fun cachedEntryCount(): Int = synchronized(cacheLock) { cache.size }

    private suspend fun loadOrBuildIndex(
        workspaceId: String,
        taskId: String,
        config: ProjectIndexConfig,
        externalVersionToken: String?
    ): LoadedIndex {
        require(workspaceId.isNotBlank()) { "workspaceId must not be blank." }
        require(config.maxDirectories > 0 && config.maxFiles > 0) { "Index bounds must be positive." }
        require(config.readWindowBytes in 1..MAX_PORT_READ_WINDOW) { "readWindowBytes must be within 1..$MAX_PORT_READ_WINDOW." }

        val userExcluded = config.userExcludedPaths.map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }.toSortedSet()
        val roots = config.roots.map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() }.distinct().sorted()
        val discovered = discoverEntries(workspaceId, taskId, roots, userExcluded, config)
        val cacheKey = ProjectIndexCacheKey(workspaceId, computeFileVersionsHash(discovered.allEntries, externalVersionToken), config.indexVersion)
        val configDigest = computeConfigDigest(roots, userExcluded, config)

        synchronized(cacheLock) {
            cache[cacheKey]?.takeIf { it.configDigest == configDigest }?.let { hit ->
                cache.remove(cacheKey); cache[cacheKey] = hit
                return LoadedIndex(hit, cacheHit = true)
            }
        }

        val indexedFiles = ArrayList<IndexedFile>()
        val skipped = ArrayList(discovered.skipped)
        var indexedBytes = 0L
        var truncated = discovered.truncated
        fun skip(path: String, kind: ProjectFileClassification, reason: String, markTruncated: Boolean = false) {
            if (markTruncated) truncated = true
            skipped.add(SkippedProjectFile(path, kind, reason))
        }

        for (entry in discovered.candidateFiles.sortedBy { it.logicalPath }) {
            when {
                indexedFiles.size >= config.maxFiles -> skip(entry.logicalPath, ProjectFileClassification.OVERSIZED, "maxFiles cap reached", true)
                entry.sizeBytes > config.maxFileBytes -> skip(entry.logicalPath, ProjectFileClassification.OVERSIZED, "file exceeds maxFileBytes", true)
                indexedBytes + entry.sizeBytes > config.maxTotalIndexedBytes -> skip(entry.logicalPath, ProjectFileClassification.OVERSIZED, "total index byte budget reached", true)
                hasKnownBinaryExtension(entry.logicalPath) -> skip(entry.logicalPath, ProjectFileClassification.BINARY_OR_UNKNOWN_ENCODING, "known binary file extension")
                else -> when (val read = readTextBounded(workspaceId, taskId, entry.logicalPath, config)) {
                    is ReadOutcome.Skipped -> skip(entry.logicalPath, read.classification, read.reason, read.truncated)
                    is ReadOutcome.Ok -> {
                        val contentBytes = read.content.toByteArray(Charsets.UTF_8).size.toLong()
                        when {
                            read.content.indexOf('\u0000') >= 0 -> skip(entry.logicalPath, ProjectFileClassification.BINARY_OR_UNKNOWN_ENCODING, "contains NUL byte")
                            indexedBytes + contentBytes > config.maxTotalIndexedBytes -> skip(entry.logicalPath, ProjectFileClassification.OVERSIZED, "total index byte budget reached", true)
                            else -> {
                                indexedBytes += contentBytes
                                indexedFiles.add(IndexedFile(entry.logicalPath, read.sha256, splitLinesPreserveContent(read.content)))
                            }
                        }
                    }
                }
            }
        }

        val built = CachedIndex(cacheKey, configDigest, indexedFiles, skipped.sortedBy { it.relativePath }, indexedBytes, truncated)
        synchronized(cacheLock) {
            cache.keys.removeAll { it.workspaceId == workspaceId && it != cacheKey }
            cache[cacheKey] = built
            while (cache.size > config.maxCachedWorkspaces.coerceAtLeast(1)) {
                val eldest = cache.keys.firstOrNull() ?: break
                cache.remove(eldest)
            }
        }
        return LoadedIndex(built, cacheHit = false)
    }

    private suspend fun discoverEntries(
        workspaceId: String,
        taskId: String,
        roots: List<String>,
        userExcluded: Set<String>,
        config: ProjectIndexConfig
    ): DiscoveryResult {
        val queue = ArrayDeque<String>().also { roots.forEach(it::addLast) }
        val visited = HashSet<String>()
        val allEntries = ArrayList<AgentFileEntry>()
        val candidates = ArrayList<AgentFileEntry>()
        val skipped = ArrayList<SkippedProjectFile>()
        var truncated = false

        while (queue.isNotEmpty()) {
            if (visited.size >= config.maxDirectories) { truncated = true; break }
            val dir = queue.removeFirst()
            if (!visited.add(dir)) continue
            exclusionReason(dir, isDirectory = true, userExcluded)?.let {
                skipped.add(SkippedProjectFile(dir, ProjectFileClassification.EXCLUDED, it)); continue
            }
            var cursor: String? = null
            var pages = 0
            while (pages < config.maxPagesPerDirectory) {
                pages++
                when (val listed = filePort.list(workspaceId, taskId, dir, config.listPageSize, cursor)) {
                    is AgentFileResult.Failure -> {
                        if (listed.errorCode != "NOT_FOUND" && listed.errorCode != "TOOL_NOT_FOUND") {
                            skipped.add(SkippedProjectFile(dir, ProjectFileClassification.UNREADABLE, listed.errorCode))
                        }
                        break
                    }
                    is AgentFileResult.Ok -> {
                        for (entry in listed.value.entries.sortedBy { it.logicalPath }) {
                            allEntries.add(entry)
                            val isDir = entry.kind == AgentFileKind.DIRECTORY
                            val reason = exclusionReason(entry.logicalPath, isDir, userExcluded)
                            when {
                                reason != null -> skipped.add(SkippedProjectFile(entry.logicalPath, ProjectFileClassification.EXCLUDED, reason))
                                isDir -> queue.addLast(entry.logicalPath)
                                else -> candidates.add(entry)
                            }
                        }
                        cursor = listed.value.nextCursor
                        if (cursor == null) break
                        if (pages >= config.maxPagesPerDirectory) truncated = true
                    }
                }
            }
        }
        return DiscoveryResult(allEntries, candidates, skipped, truncated)
    }

    private suspend fun readTextBounded(workspaceId: String, taskId: String, path: String, config: ProjectIndexConfig): ReadOutcome {
        val builder = StringBuilder()
        var offset = 0L
        var observedSha: String? = null
        repeat(config.maxReadWindowsPerFile) {
            when (val read = filePort.readText(workspaceId, taskId, path, offset, config.readWindowBytes)) {
                is AgentFileResult.Failure -> {
                    val isEnc = looksLikeBinaryOrEncodingFailure(read.errorCode, read.safeMessage)
                    return ReadOutcome.Skipped(
                        if (isEnc) ProjectFileClassification.BINARY_OR_UNKNOWN_ENCODING else ProjectFileClassification.UNREADABLE,
                        if (isEnc) "binary or invalid UTF-8" else read.errorCode
                    )
                }
                is AgentFileResult.Ok -> {
                    val v = read.value
                    if (v.offsetBytes != offset) return ReadOutcome.Skipped(ProjectFileClassification.UNREADABLE, "inconsistent read offset")
                    if (observedSha != null && v.sha256 != observedSha) {
                        return ReadOutcome.Skipped(ProjectFileClassification.UNREADABLE, "file changed during indexing", true)
                    }
                    observedSha = v.sha256
                    builder.append(v.content)
                    offset = v.nextOffsetBytes
                    if (v.eof) return ReadOutcome.Ok(builder.toString(), v.sha256)
                    if (offset > config.maxFileBytes) return ReadOutcome.Skipped(ProjectFileClassification.OVERSIZED, "file exceeds maxFileBytes", true)
                }
            }
        }
        return ReadOutcome.Skipped(ProjectFileClassification.OVERSIZED, "exceeded maxReadWindowsPerFile", true)
    }

    private fun boundedExcerpt(line: String, matchAt: Int, queryLength: Int, maxChars: Int): ExcerptResult {
        val trimmedLine = line.trim()
        if (trimmedLine.length <= maxChars) return ExcerptResult(trimmedLine, trimmed = false)
        val leadingTrim = line.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        val budget = maxChars - 1
        val start = ((matchAt - leadingTrim).coerceAtLeast(0) - (budget - queryLength) / 2)
            .coerceAtLeast(0)
            .coerceAtMost((trimmedLine.length - budget).coerceAtLeast(0))
        val body = trimmedLine.substring(start, min(trimmedLine.length, start + budget))
        return ExcerptResult(if (start > 0) "\u2026$body" else "$body\u2026", trimmed = true)
    }

    private fun splitLinesPreserveContent(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val raw = text.split('\n')
        return (if (text.endsWith('\n')) raw.dropLast(1) else raw).map { it.removeSuffix("\r") }
    }

    companion object {
        const val DEFAULT_INDEX_VERSION: Int = 1
        private const val DEFAULT_MAX_CANDIDATES = 20
        private const val HARD_MAX_CANDIDATES = 100
        private const val DEFAULT_MAX_EXCERPT_CHARS = 200
        private const val HARD_MAX_EXCERPT_CHARS = 500
        private const val MAX_QUERY_CHARS = 256
        private const val MAX_PORT_READ_WINDOW = 16_384
        private const val BASE_REFERENCE_SCORE = 10
        private const val EXACT_CASE_SCORE = 15
        private const val EXACT_WORD_SCORE = 25
        private const val SYMBOL_DEF_SCORE = 60
        private const val FILENAME_SCORE = 40
        private const val ERROR_LINE_SCORE = 50
        private const val MAX_RECENT_BOOST = 20

        val DEFAULT_EXCLUDED_DIRS: Set<String> = setOf(".git", "build", "node_modules", ".gradle", "__pycache__", ".versions")
        val DEFAULT_EXCLUDED_FILES: Set<String> = setOf(".env", "local.properties", "credentials.json")
        val DEFAULT_EXCLUDED_EXTENSIONS: Set<String> = setOf(".keystore", ".jks", ".p12", ".pfx", ".pem")
        private val KNOWN_BINARY_EXTENSIONS: Set<String> = setOf(
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".bmp", ".ico", ".zip", ".jar", ".gz", ".tar", ".7z",
            ".so", ".dll", ".exe", ".dylib", ".class", ".dex", ".apk", ".aab", ".pdf", ".bin", ".dat", ".db",
            ".sqlite", ".mp3", ".mp4", ".wav", ".ogg", ".ttf", ".otf", ".woff", ".woff2", ".gguf", ".pt", ".onnx", ".safetensors"
        )
        private val ENCODING_ERROR_CODES: Set<String> = setOf("BINARY_FILE", "UNSUPPORTED_ENCODING", "INVALID_ENCODING", "UNKNOWN_ENCODING")

        fun exclusionReason(relativePath: String, isDirectory: Boolean, userExcludedPaths: Set<String> = emptySet()): String? {
            val normalized = relativePath.trimEnd('/')
            if (userExcludedPaths.any { normalized == it || normalized.startsWith("$it/") }) return "user_excluded_path"
            val segments = normalized.split('/')
            segments.firstOrNull { it in DEFAULT_EXCLUDED_DIRS }?.let { return "excluded_dir:$it" }
            if (!isDirectory) {
                val fileName = segments.lastOrNull().orEmpty().lowercase()
                if (fileName in DEFAULT_EXCLUDED_FILES || fileName.startsWith(".env.")) return "excluded_credential_or_local:$fileName"
                DEFAULT_EXCLUDED_EXTENSIONS.firstOrNull { fileName.endsWith(it) }?.let { return "excluded_credential_ext:$it" }
            }
            return null
        }

        fun hasKnownBinaryExtension(relativePath: String): Boolean {
            val lower = relativePath.substringAfterLast('/').lowercase()
            return KNOWN_BINARY_EXTENSIONS.any { lower.endsWith(it) }
        }

        fun computeFileVersionsHash(entries: List<AgentFileEntry>, externalVersionToken: String? = null): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("mca.index.versions.v1\n".toByteArray(Charsets.UTF_8))
            if (!externalVersionToken.isNullOrEmpty()) {
                val ext = externalVersionToken.toByteArray(Charsets.UTF_8)
                digest.update("ext:${ext.size}:$externalVersionToken\n".toByteArray(Charsets.UTF_8))
            }
            entries.sortedWith(compareBy<AgentFileEntry> { it.logicalPath }.thenBy { it.kind.name }).forEach { entry ->
                digest.update("${entry.logicalPath}\u0000${entry.kind.name}\u0000${entry.sizeBytes}\u0000${entry.sha256.orEmpty()}\n".toByteArray(Charsets.UTF_8))
            }
            return digest.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
        }

        private fun computeConfigDigest(roots: List<String>, excluded: Set<String>, config: ProjectIndexConfig): String =
            WorkspaceEditBatchSupport.sha256Hex(
                listOf(roots.joinToString(","), excluded.joinToString(","), config.maxDirectories, config.maxFiles, config.maxFileBytes, config.maxTotalIndexedBytes).joinToString("\u0000")
            )

        private fun looksLikeBinaryOrEncodingFailure(errorCode: String, safeMessage: String): Boolean {
            if (errorCode in ENCODING_ERROR_CODES) return true
            val lower = safeMessage.lowercase()
            return "utf-8" in lower || "encoding" in lower || "binary" in lower || "charset" in lower || "malformed" in lower
        }

        private fun buildSymbolDefinitionPattern(query: String): Regex =
            Regex("""\b(?:fun|class|interface|object|fn|def|function|const|val|var|struct|enum|type)\s+${Regex.escape(query)}\b""", RegexOption.IGNORE_CASE)

        private fun buildWordPattern(query: String): Regex =
            Regex("""\b${Regex.escape(query)}\b""", RegexOption.IGNORE_CASE)
    }
}
