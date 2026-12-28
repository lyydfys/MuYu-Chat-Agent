package com.muyuchat.mca.agent.tools

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/**
 * Pure-Kotlin multi-file edit batch model, validator, manifest hasher, and crash-recovery guards (C02).
 *
 * Zero filesystem I/O and zero Android imports. Approval hashes bind to the canonical sorted manifest
 * of [FileEditProposal] entries; stale hashes, duplicate paths, overlapping ranges, path traversal,
 * invalid encodings, and ambiguous matches are rejected strictly without fuzzy auto-application.
 * Byte-exact UTF-8 handling preserves BOM (`\uFEFF`), CRLF/LF endings, trailing newlines, and Unicode.
 */
enum class EditBatchStatus {
    PROPOSED, REVIEWED, STAGED, APPLYING, APPLIED, CHECKED, REJECTED, STALE, PARTIAL, RECOVERY_REQUIRED
}

enum class EditRecoveryState { APPLIED, UNAPPLIED, USER_CONFLICT }

enum class LineEndingStyle { LF, CRLF, MIXED, NONE }

data class TextEncodingProfile(val hasUtf8Bom: Boolean, val lineEnding: LineEndingStyle, val hasTrailingNewline: Boolean)

data class FileEditProposal(
    val relativePath: String,
    val expectedOldHash: String,
    val oldText: String,
    val newText: String,
    val expectedNewHash: String,
    val lineStart: Int,
    val lineEnd: Int
)

enum class EditValidationErrorCode {
    EMPTY_BATCH, BATCH_TOO_LARGE, INVALID_PATH, DUPLICATE_PATH, OVERLAPPING_RANGE, INVALID_HASH,
    INVALID_TEXT, INVALID_RANGE, FILE_NOT_FOUND, STALE_HASH, INVALID_ENCODING, RANGE_OUT_OF_BOUNDS,
    OLD_TEXT_NOT_FOUND, OLD_TEXT_AMBIGUOUS, RANGE_MISMATCH, FILE_TOO_LARGE, NEW_HASH_MISMATCH
}

data class EditValidationIssue(
    val code: EditValidationErrorCode,
    val relativePath: String,
    val message: String,
    val candidateLineNumbers: List<Int> = emptyList()
)

data class ValidatedFileEdit(
    val proposal: FileEditProposal,
    val updatedBytes: ByteArray,
    val oldProfile: TextEncodingProfile,
    val newProfile: TextEncodingProfile,
    val matchedLineStart: Int,
    val matchedLineEnd: Int
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is ValidatedFileEdit && proposal == other.proposal &&
            updatedBytes.contentEquals(other.updatedBytes) && oldProfile == other.oldProfile &&
            newProfile == other.newProfile && matchedLineStart == other.matchedLineStart && matchedLineEnd == other.matchedLineEnd)

    override fun hashCode(): Int {
        var r = proposal.hashCode()
        r = 31 * r + updatedBytes.contentHashCode()
        r = 31 * r + oldProfile.hashCode()
        r = 31 * r + newProfile.hashCode()
        r = 31 * r + matchedLineStart
        return 31 * r + matchedLineEnd
    }
}

data class EditBatchValidationResult(
    val isValid: Boolean,
    val recommendedStatus: EditBatchStatus,
    val orderedProposals: List<FileEditProposal>,
    val changeSetHash: String?,
    val validatedEdits: List<ValidatedFileEdit>,
    val issues: List<EditValidationIssue>
)

data class RollbackDecision(val allowed: Boolean, val reason: String)

object WorkspaceEditBatchSupport {
    const val DEFAULT_MAX_FILES_PER_BATCH: Int = 20
    const val DEFAULT_MAX_FILE_BYTES: Int = 32 * 1024
    const val MAX_PATH_CHARS: Int = 512
    const val MAX_PATH_DEPTH: Int = 16

    private const val MANIFEST_VERSION = "mca.edit-batch.v1"
    private const val HEX = "0123456789abcdef"
    private val SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    private val DRIVE_PREFIX_REGEX = Regex("^[A-Za-z]:.*")
    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    private val ALLOWED_TRANSITIONS: Map<EditBatchStatus, Set<EditBatchStatus>> = mapOf(
        EditBatchStatus.PROPOSED to setOf(EditBatchStatus.REVIEWED, EditBatchStatus.REJECTED, EditBatchStatus.STALE),
        EditBatchStatus.REVIEWED to setOf(EditBatchStatus.STAGED, EditBatchStatus.REJECTED, EditBatchStatus.STALE),
        EditBatchStatus.STAGED to setOf(EditBatchStatus.APPLYING, EditBatchStatus.REJECTED, EditBatchStatus.STALE),
        EditBatchStatus.APPLYING to setOf(EditBatchStatus.APPLIED, EditBatchStatus.PARTIAL, EditBatchStatus.RECOVERY_REQUIRED),
        EditBatchStatus.APPLIED to setOf(EditBatchStatus.CHECKED, EditBatchStatus.RECOVERY_REQUIRED),
        EditBatchStatus.PARTIAL to setOf(EditBatchStatus.RECOVERY_REQUIRED),
        EditBatchStatus.RECOVERY_REQUIRED to setOf(EditBatchStatus.APPLIED, EditBatchStatus.STALE, EditBatchStatus.REJECTED),
        EditBatchStatus.CHECKED to emptySet(),
        EditBatchStatus.REJECTED to emptySet(),
        EditBatchStatus.STALE to emptySet()
    )

    fun canTransition(from: EditBatchStatus, to: EditBatchStatus): Boolean = ALLOWED_TRANSITIONS[from]?.contains(to) == true

    /**
     * Validates a multi-file edit batch against byte-exact current snapshots.
     *
     * Proposals are sorted deterministically by canonical `relativePath` (then line range). Nothing
     * is mutated or auto-applied; ambiguous `oldText` reports all matching 1-based candidate lines.
     */
    fun validateBatch(
        proposals: List<FileEditProposal>,
        currentFiles: Map<String, ByteArray>,
        maxFilesPerBatch: Int = DEFAULT_MAX_FILES_PER_BATCH,
        maxFileBytes: Int = DEFAULT_MAX_FILE_BYTES,
        allowedRoots: Set<String>? = null
    ): EditBatchValidationResult {
        if (proposals.isEmpty()) {
            return EditBatchValidationResult(
                isValid = false,
                recommendedStatus = EditBatchStatus.REJECTED,
                orderedProposals = emptyList(),
                changeSetHash = null,
                validatedEdits = emptyList(),
                issues = listOf(EditValidationIssue(EditValidationErrorCode.EMPTY_BATCH, "", "Edit batch must contain at least one proposal."))
            )
        }

        val issues = ArrayList<EditValidationIssue>()
        fun addIssue(code: EditValidationErrorCode, path: String, message: String, candidates: List<Int> = emptyList()) {
            issues.add(EditValidationIssue(code, path, message, candidates))
        }

        if (proposals.size > maxFilesPerBatch) {
            addIssue(EditValidationErrorCode.BATCH_TOO_LARGE, "", "Edit batch exceeds maxFilesPerBatch ($maxFilesPerBatch).")
        }

        val ordered = sortProposals(proposals)
        val seenByPath = LinkedHashMap<String, MutableList<FileEditProposal>>()
        val validated = ArrayList<ValidatedFileEdit>()

        for (p in ordered) {
            val pathError = validateRelativePath(p.relativePath, allowedRoots)
            if (pathError != null) { addIssue(EditValidationErrorCode.INVALID_PATH, p.relativePath, pathError); continue }

            val prior = seenByPath.getOrPut(p.relativePath) { ArrayList() }
            if (prior.isNotEmpty()) {
                addIssue(EditValidationErrorCode.DUPLICATE_PATH, p.relativePath, "Duplicate edit proposals for '${p.relativePath}' in one batch.")
                if (prior.any { it.lineStart <= p.lineEnd && p.lineStart <= it.lineEnd }) {
                    addIssue(EditValidationErrorCode.OVERLAPPING_RANGE, p.relativePath, "Line range ${p.lineStart}-${p.lineEnd} overlaps another edit.")
                }
            }
            prior.add(p)

            if (!isSha256Hex(p.expectedOldHash) || !isSha256Hex(p.expectedNewHash)) {
                addIssue(EditValidationErrorCode.INVALID_HASH, p.relativePath, "Hashes must be lowercase 64-char SHA-256 hex digests."); continue
            }
            if (p.oldText.isEmpty() || !isValidUtf16(p.oldText) || !isValidUtf16(p.newText)) {
                addIssue(EditValidationErrorCode.INVALID_TEXT, p.relativePath, "oldText must be non-empty and oldText/newText valid Unicode."); continue
            }
            if (p.lineStart < 1 || p.lineEnd < p.lineStart) {
                addIssue(EditValidationErrorCode.INVALID_RANGE, p.relativePath, "lineStart/lineEnd (${p.lineStart}-${p.lineEnd}) is invalid."); continue
            }

            val currentBytes = currentFiles[p.relativePath]
            if (currentBytes == null) { addIssue(EditValidationErrorCode.FILE_NOT_FOUND, p.relativePath, "Target file '${p.relativePath}' not found."); continue }

            val currentHash = sha256Hex(currentBytes)
            if (currentHash != p.expectedOldHash) {
                addIssue(EditValidationErrorCode.STALE_HASH, p.relativePath, "File changed; expected ${p.expectedOldHash.take(12)} found ${currentHash.take(12)}."); continue
            }

            val currentText = decodeStrictUtf8(currentBytes)
            if (currentText == null || currentText.indexOf('\u0000') >= 0) {
                addIssue(EditValidationErrorCode.INVALID_ENCODING, p.relativePath, "File content is not valid UTF-8 text."); continue
            }

            val lineCount = countLogicalLines(currentText)
            if (p.lineEnd > lineCount) {
                addIssue(EditValidationErrorCode.RANGE_OUT_OF_BOUNDS, p.relativePath, "Range ${p.lineStart}-${p.lineEnd} exceeds line count ($lineCount)."); continue
            }

            val occurrences = findLiteralOccurrences(currentText, p.oldText)
            if (occurrences.isEmpty()) {
                addIssue(EditValidationErrorCode.OLD_TEXT_NOT_FOUND, p.relativePath, "Requested oldText does not occur verbatim."); continue
            }
            if (occurrences.size > 1) {
                addIssue(
                    EditValidationErrorCode.OLD_TEXT_AMBIGUOUS,
                    p.relativePath,
                    "Requested oldText occurs ${occurrences.size} times; refusing ambiguous or fuzzy edit.",
                    occurrences.map { lineNumberAtOffset(currentText, it) }
                )
                continue
            }

            val matchStart = occurrences.single()
            val matchEnd = matchStart + p.oldText.length
            val actualStart = lineNumberAtOffset(currentText, matchStart)
            val actualEnd = lineNumberAtOffset(currentText, matchEnd - 1)
            if (actualStart < p.lineStart || actualEnd > p.lineEnd) {
                addIssue(
                    EditValidationErrorCode.RANGE_MISMATCH,
                    p.relativePath,
                    "Unique oldText matched lines $actualStart-$actualEnd, outside proposed ${p.lineStart}-${p.lineEnd}.",
                    listOf(actualStart)
                )
                continue
            }

            val updatedBytes = encodeUtf8Exact(currentText.substring(0, matchStart) + p.newText + currentText.substring(matchEnd))
            if (updatedBytes == null) { addIssue(EditValidationErrorCode.INVALID_ENCODING, p.relativePath, "Resulting text has invalid Unicode."); continue }
            if (updatedBytes.size > maxFileBytes) {
                addIssue(EditValidationErrorCode.FILE_TOO_LARGE, p.relativePath, "Resulting file (${updatedBytes.size} bytes) exceeds $maxFileBytes."); continue
            }
            if (sha256Hex(updatedBytes) != p.expectedNewHash) {
                addIssue(EditValidationErrorCode.NEW_HASH_MISMATCH, p.relativePath, "expectedNewHash does not match post-edit SHA-256."); continue
            }

            validated.add(ValidatedFileEdit(p, updatedBytes, detectEncodingProfile(currentBytes), detectEncodingProfile(updatedBytes), actualStart, actualEnd))
        }

        val isValid = issues.isEmpty()
        val recommended = when {
            isValid -> EditBatchStatus.REVIEWED
            issues.any { it.code == EditValidationErrorCode.STALE_HASH } -> EditBatchStatus.STALE
            else -> EditBatchStatus.REJECTED
        }
        return EditBatchValidationResult(
            isValid = isValid,
            recommendedStatus = recommended,
            orderedProposals = ordered,
            changeSetHash = if (isValid) computeChangeSetHash(ordered) else null,
            validatedEdits = if (isValid) validated else emptyList(),
            issues = issues
        )
    }

    /** Computes an order-independent, length-prefixed SHA-256 digest binding approval to the exact sorted manifest. */
    fun computeChangeSetHash(proposals: List<FileEditProposal>): String {
        val sorted = sortProposals(proposals)
        val digest = MessageDigest.getInstance("SHA-256")
        updateLengthPrefixed(digest, MANIFEST_VERSION)
        updateLengthPrefixed(digest, sorted.size.toString())
        for (p in sorted) {
            listOf(p.relativePath, p.expectedOldHash, p.oldText, p.newText, p.expectedNewHash, p.lineStart.toString(), p.lineEnd.toString())
                .forEach { updateLengthPrefixed(digest, it) }
        }
        return digest.digest().toLowerHex()
    }

    /** Classifies crash recovery state; never treat `USER_CONFLICT` as safe to overwrite. */
    fun classifyRecoveryState(currentHash: String?, expectedOldHash: String, expectedNewHash: String): EditRecoveryState {
        require(isSha256Hex(expectedOldHash)) { "expectedOldHash must be a lowercase 64-char SHA-256 hex digest." }
        require(isSha256Hex(expectedNewHash)) { "expectedNewHash must be a lowercase 64-char SHA-256 hex digest." }
        return when {
            currentHash == null || !isSha256Hex(currentHash) -> EditRecoveryState.USER_CONFLICT
            currentHash == expectedNewHash -> EditRecoveryState.APPLIED
            currentHash == expectedOldHash -> EditRecoveryState.UNAPPLIED
            else -> EditRecoveryState.USER_CONFLICT
        }
    }

    /** Grants rollback permission strictly when [currentHash] equals the exact [appliedHash]. */
    fun rollbackGuard(currentHash: String?, appliedHash: String): RollbackDecision = when {
        !isSha256Hex(appliedHash) -> RollbackDecision(false, "appliedHash is not a valid lowercase SHA-256 digest.")
        currentHash == null || !isSha256Hex(currentHash) -> RollbackDecision(false, "Current file is missing or its hash is invalid; refusing rollback.")
        currentHash == appliedHash -> RollbackDecision(true, "Current file matches appliedHash; safe to roll back.")
        else -> RollbackDecision(false, "Current file diverged from appliedHash (USER_CONFLICT); refusing rollback.")
    }

    /** Builds a byte-exact [FileEditProposal] preserving BOM, line endings, trailing newline, and Unicode. */
    fun buildExactProposal(relativePath: String, sourceBytes: ByteArray, oldText: String, newText: String): FileEditProposal? {
        val text = decodeStrictUtf8(sourceBytes) ?: return null
        if (oldText.isEmpty() || !isValidUtf16(oldText) || !isValidUtf16(newText)) return null
        val occurrences = findLiteralOccurrences(text, oldText)
        if (occurrences.size != 1) return null
        val start = occurrences.single()
        val end = start + oldText.length
        val updatedBytes = encodeUtf8Exact(text.substring(0, start) + newText + text.substring(end)) ?: return null
        return FileEditProposal(
            relativePath = relativePath,
            expectedOldHash = sha256Hex(sourceBytes),
            oldText = oldText,
            newText = newText,
            expectedNewHash = sha256Hex(updatedBytes),
            lineStart = lineNumberAtOffset(text, start),
            lineEnd = lineNumberAtOffset(text, end - 1)
        )
    }

    fun validateRelativePath(path: String, allowedRoots: Set<String>? = null): String? {
        if (path.isBlank()) return "Relative path must not be blank."
        if (path.length > MAX_PATH_CHARS) return "Relative path exceeds $MAX_PATH_CHARS characters."
        if (path != path.trim()) return "Relative path must not have leading or trailing whitespace."
        if (path.any { it.isISOControl() || it == '\u0000' }) return "Relative path must not contain control characters."
        if (path.contains('\\')) return "Relative path must use '/' separators only."
        if (path.startsWith('/')) return "Absolute paths are not allowed."
        if (DRIVE_PREFIX_REGEX.matches(path)) return "Drive-letter paths are not allowed."
        if (path.endsWith('/')) return "Relative path must reference a file, not a directory."
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it.isBlank() }) return "Relative path must not contain empty segments."
        if (segments.any { it == "." || it == ".." }) return "Path traversal segments ('.' or '..') are not allowed."
        if (segments.size > MAX_PATH_DEPTH) return "Relative path exceeds maximum depth ($MAX_PATH_DEPTH)."
        if (allowedRoots != null && segments.first() !in allowedRoots) {
            return "Relative path must start under an allowed root: ${allowedRoots.sorted().joinToString(", ")}."
        }
        return null
    }

    fun isSha256Hex(value: String): Boolean = SHA256_REGEX.matches(value)
    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toLowerHex()
    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    fun decodeStrictUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    fun encodeUtf8Exact(text: String): ByteArray? = if (isValidUtf16(text)) text.toByteArray(Charsets.UTF_8) else null

    fun detectEncodingProfile(bytes: ByteArray): TextEncodingProfile {
        val hasBom = bytes.size >= 3 && bytes[0] == UTF8_BOM[0] && bytes[1] == UTF8_BOM[1] && bytes[2] == UTF8_BOM[2]
        val text = decodeStrictUtf8(bytes) ?: return TextEncodingProfile(hasBom, LineEndingStyle.NONE, false)
        var crlf = 0
        var lf = 0
        var i = 0
        while (i < text.length) {
            when (text[i]) {
                '\r' -> if (i + 1 < text.length && text[i + 1] == '\n') { crlf++; i++ }
                '\n' -> lf++
            }
            i++
        }
        val style = when {
            crlf > 0 && lf == 0 -> LineEndingStyle.CRLF
            lf > 0 && crlf == 0 -> LineEndingStyle.LF
            crlf > 0 && lf > 0 -> LineEndingStyle.MIXED
            else -> LineEndingStyle.NONE
        }
        return TextEncodingProfile(hasBom, style, text.endsWith('\n'))
    }

    fun findLiteralOccurrences(text: String, needle: String): List<Int> {
        if (needle.isEmpty()) return emptyList()
        val positions = ArrayList<Int>()
        var from = 0
        while (from <= text.length - needle.length) {
            val found = text.indexOf(needle, from)
            if (found < 0) break
            positions.add(found)
            from = found + needle.length
        }
        return positions
    }

    fun lineNumberAtOffset(text: String, charOffset: Int): Int {
        var line = 1
        val limit = charOffset.coerceIn(0, text.length)
        for (i in 0 until limit) if (text[i] == '\n') line++
        return line
    }

    fun countLogicalLines(text: String): Int {
        if (text.isEmpty()) return 0
        val newlines = text.count { it == '\n' }
        return if (text.endsWith('\n')) newlines else newlines + 1
    }

    fun isValidUtf16(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch.isHighSurrogate() -> {
                    val next = text.getOrNull(i + 1)
                    if (next == null || !next.isLowSurrogate()) return false
                    i += 2
                }
                ch.isLowSurrogate() -> return false
                else -> i++
            }
        }
        return true
    }

    private fun sortProposals(proposals: List<FileEditProposal>): List<FileEditProposal> = proposals.sortedWith(
        compareBy<FileEditProposal> { it.relativePath }.thenBy { it.lineStart }.thenBy { it.lineEnd }
            .thenBy { it.expectedOldHash }.thenBy { it.expectedNewHash }
    )

    private fun updateLengthPrefixed(digest: MessageDigest, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update("${bytes.size}:".toByteArray(Charsets.UTF_8))
        digest.update(bytes)
        digest.update('\n'.code.toByte())
    }

    private fun ByteArray.toLowerHex(): String {
        val out = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            out[i * 2] = HEX[v ushr 4]
            out[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(out)
    }
}
