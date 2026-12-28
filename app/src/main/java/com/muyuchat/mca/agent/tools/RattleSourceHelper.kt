package com.muyuchat.mca.agent.tools

/**
 * Conservative `.rt` (Rattle) source inspector and read-only contract edit preview builder (C03).
 *
 * Skips comments, strings, char literals, and raw strings during lexing so keywords inside non-code
 * regions are never misread as signatures or contracts. Extracting `requires`/`ensures` text NEVER
 * proves correctness: every result carries [PROOF_STATUS_UNPROVED] and [HONEST_PROOF_NOTE].
 */
data class RattleContractClause(val kind: String, val text: String, val lineStart: Int, val lineEnd: Int)

data class RattleFunctionContract(
    val name: String,
    val signature: String,
    val lineStart: Int,
    val signatureEndLine: Int,
    val bodyOpenOffset: Int?,
    val clauses: List<RattleContractClause>,
    val pendingProofPoints: List<String>,
    val proofStatus: String = RattleSourceHelper.PROOF_STATUS_UNPROVED,
    val honestNote: String = RattleSourceHelper.HONEST_PROOF_NOTE,
    val warnings: List<String> = emptyList()
)

data class RattleInspectionReport(
    val functions: List<RattleFunctionContract>,
    val isTruncated: Boolean,
    val proofStatus: String = RattleSourceHelper.PROOF_STATUS_UNPROVED,
    val honestNote: String = RattleSourceHelper.HONEST_PROOF_NOTE,
    val warnings: List<String> = emptyList(),
    val rawSnippet: String
)

data class RattlePreviewEditResult(
    val proposal: FileEditProposal?,
    val previewOnly: Boolean = true,
    val proofStatus: String = RattleSourceHelper.PROOF_STATUS_UNPROVED,
    val honestNote: String = RattleSourceHelper.HONEST_PROOF_NOTE,
    val errorReason: String? = null
)

object RattleSourceHelper {
    const val PROOF_STATUS_UNPROVED: String = "UNPROVED_NO_COMPILER"
    const val HONEST_PROOF_NOTE: String =
        "Contract text was extracted statically only. Reading requires/ensures clauses NEVER means the code is proved; no Rattle compiler or verifier was run."

    private const val MAX_RAW_SNIPPET_CHARS = 1_200
    private enum class TokenKind { IDENT, SYMBOL }
    private data class CodeToken(val kind: TokenKind, val text: String, val start: Int, val end: Int)
    private data class ScanResult(val tokens: List<CodeToken>, val truncated: Boolean, val warnings: List<String>)
    private data class ParsedFn(val function: RattleFunctionContract?, val nextIndex: Int, val truncated: Boolean, val warnings: List<String>)

    /** Conservatively inspects `.rt` source text for functions and `requires`/`ensures` clauses. */
    fun inspectSource(source: String, inputTruncated: Boolean = false): RattleInspectionReport {
        val scan = scanCodeTokens(source)
        val warnings = ArrayList(scan.warnings)
        var truncated = inputTruncated || scan.truncated
        if (inputTruncated) warnings.add("Caller marked input as truncated; extracted contracts may be incomplete.")

        val functions = ArrayList<RattleFunctionContract>()
        var i = 0
        while (i < scan.tokens.size) {
            val token = scan.tokens[i]
            if (token.kind == TokenKind.IDENT && token.text == "fn") {
                val parsed = parseFunctionFrom(source, scan.tokens, i)
                if (parsed.truncated) truncated = true
                parsed.function?.let(functions::add)
                warnings.addAll(parsed.warnings)
                i = parsed.nextIndex
            } else {
                if (token.kind == TokenKind.SYMBOL && token.text == "!" && i > 0 && scan.tokens[i - 1].kind == TokenKind.IDENT) {
                    warnings.add("Macro invocation '${scan.tokens[i - 1].text}!' at line ${lineOf(source, token.start)} was left unexpanded.")
                }
                i++
            }
        }
        val snippet = if (source.length <= MAX_RAW_SNIPPET_CHARS) source else {
            truncated = true; source.take(MAX_RAW_SNIPPET_CHARS) + "\u2026"
        }
        return RattleInspectionReport(functions, truncated, PROOF_STATUS_UNPROVED, HONEST_PROOF_NOTE, warnings.distinct(), snippet)
    }

    /** Generates a byte-exact preview [FileEditProposal] without executing or modifying any file. */
    fun proposeExactEdit(relativePath: String, sourceBytes: ByteArray, oldText: String, newText: String): RattlePreviewEditResult {
        WorkspaceEditBatchSupport.validateRelativePath(relativePath)?.let { return RattlePreviewEditResult(null, errorReason = it) }
        val proposal = WorkspaceEditBatchSupport.buildExactProposal(relativePath, sourceBytes, oldText, newText)
            ?: return RattlePreviewEditResult(null, errorReason = "Target text missing, ambiguous, or file not valid UTF-8.")
        return RattlePreviewEditResult(proposal = proposal)
    }

    /** Generates a preview edit inserting `requires`/`ensures` lines before a unique function's `{`, preserving CRLF/LF. */
    fun proposeClauseInsertion(
        relativePath: String,
        sourceBytes: ByteArray,
        functionName: String,
        clauseLines: List<String>
    ): RattlePreviewEditResult {
        if (clauseLines.isEmpty() || clauseLines.any { it.isBlank() }) {
            return RattlePreviewEditResult(null, errorReason = "clauseLines must be non-empty.")
        }
        WorkspaceEditBatchSupport.validateRelativePath(relativePath)?.let { return RattlePreviewEditResult(null, errorReason = it) }
        val source = WorkspaceEditBatchSupport.decodeStrictUtf8(sourceBytes)
            ?: return RattlePreviewEditResult(null, errorReason = "Source bytes are not valid UTF-8.")
        val matches = inspectSource(source).functions.filter { it.name == functionName }
        val target = when (matches.size) {
            0 -> return RattlePreviewEditResult(null, errorReason = "Function '$functionName' was not found.")
            1 -> matches.single()
            else -> return RattlePreviewEditResult(null, errorReason = "Function '$functionName' is ambiguous (${matches.size} occurrences).")
        }
        val braceOffset = target.bodyOpenOffset
            ?: return RattlePreviewEditResult(null, errorReason = "Function '$functionName' has no concrete '{' body opening.")

        val eol = if (WorkspaceEditBatchSupport.detectEncodingProfile(sourceBytes).lineEnding == LineEndingStyle.CRLF) "\r\n" else "\n"
        val lineStartOffset = source.lastIndexOf('\n', braceOffset - 1).let { if (it < 0) 0 else it + 1 }
        val leadingSlice = source.substring(lineStartOffset, braceOffset)
        val lineIndent = leadingSlice.takeWhile { it == ' ' || it == '\t' }
        val clauseIndent = if (leadingSlice.isBlank()) lineIndent else "$lineIndent    "
        val anchorText = source.substring(lineStartOffset, braceOffset + 1)
        val formattedClauses = clauseLines.joinToString(eol) { "$clauseIndent${it.trim()}" }
        val replacement = if (leadingSlice.isBlank()) {
            "$formattedClauses$eol$anchorText"
        } else {
            "${leadingSlice.trimEnd(' ', '\t')}$eol$formattedClauses$eol$lineIndent{"
        }
        val proposal = WorkspaceEditBatchSupport.buildExactProposal(relativePath, sourceBytes, anchorText, replacement)
            ?: return RattlePreviewEditResult(null, errorReason = "Anchor text before '{' for '$functionName' is not unique; use proposeExactEdit.")
        return RattlePreviewEditResult(proposal = proposal)
    }

    private fun parseFunctionFrom(source: String, tokens: List<CodeToken>, fnIndex: Int): ParsedFn {
        val fnToken = tokens[fnIndex]
        val nameToken = tokens.getOrNull(fnIndex + 1)
        if (nameToken == null || nameToken.kind != TokenKind.IDENT) {
            return ParsedFn(null, fnIndex + 1, nameToken == null, listOf("Encountered 'fn' without an identifiable name at line ${lineOf(source, fnToken.start)}."))
        }
        var paren = 0; var bracket = 0; var angle = 0
        var inContractOrReturn = false
        var bodyIndex = -1
        var declOnly = false
        var j = fnIndex + 2
        while (j < tokens.size) {
            val t = tokens[j]
            if (t.kind == TokenKind.IDENT && paren == 0 && bracket == 0 &&
                (t.text == "requires" || t.text == "ensures" || t.text == "where")
            ) {
                inContractOrReturn = true
                angle = 0
            } else if (t.kind == TokenKind.SYMBOL) {
                when (t.text) {
                    "(" -> paren++
                    ")" -> paren = (paren - 1).coerceAtLeast(0)
                    "[" -> bracket++
                    "]" -> bracket = (bracket - 1).coerceAtLeast(0)
                    "-" -> if (paren == 0 && bracket == 0 && tokens.getOrNull(j + 1)?.text == ">") {
                        inContractOrReturn = true
                    }
                    "<" -> if (paren == 0 && !inContractOrReturn) angle++
                    ">" -> if (paren == 0 && !inContractOrReturn && angle > 0) angle--
                    "{" -> if (paren == 0 && bracket == 0 && angle == 0) { bodyIndex = j; break }
                    ";" -> if (paren == 0 && bracket == 0 && angle == 0) { bodyIndex = j; declOnly = true; break }
                }
            }
            j++
        }
        val lineStart = lineOf(source, fnToken.start)
        if (bodyIndex < 0) {
            val warn = listOf("Function '${nameToken.text}' signature at line $lineStart is truncated before '{' or ';'.")
            val clauses = extractClauses(source, tokens, fnIndex + 2, tokens.size)
            val fn = RattleFunctionContract(
                name = nameToken.text,
                signature = compact(source.substring(fnToken.start, source.length)),
                lineStart = lineStart,
                signatureEndLine = lineOf(source, (source.length - 1).coerceAtLeast(0)),
                bodyOpenOffset = null,
                clauses = clauses,
                pendingProofPoints = pendingPoints(nameToken.text, clauses),
                warnings = warn
            )
            return ParsedFn(fn, tokens.size, true, warn)
        }
        val endToken = tokens[bodyIndex]
        val clauses = extractClauses(source, tokens, fnIndex + 2, bodyIndex)
        val fn = RattleFunctionContract(
            name = nameToken.text,
            signature = compact(source.substring(fnToken.start, endToken.start)),
            lineStart = lineStart,
            signatureEndLine = lineOf(source, (endToken.start - 1).coerceAtLeast(fnToken.start)),
            bodyOpenOffset = if (declOnly) null else endToken.start,
            clauses = clauses,
            pendingProofPoints = pendingPoints(nameToken.text, clauses)
        )
        return ParsedFn(fn, bodyIndex + 1, false, emptyList())
    }

    private fun extractClauses(source: String, tokens: List<CodeToken>, startIndex: Int, endExclusive: Int): List<RattleContractClause> {
        val clauses = ArrayList<RattleContractClause>()
        var paren = 0; var bracket = 0; var angle = 0
        var inContract = false
        var i = startIndex
        while (i < endExclusive) {
            val t = tokens[i]
            if (t.kind == TokenKind.SYMBOL) {
                when (t.text) {
                    "(" -> paren++
                    ")" -> paren = (paren - 1).coerceAtLeast(0)
                    "[" -> bracket++
                    "]" -> bracket = (bracket - 1).coerceAtLeast(0)
                    "<" -> if (paren == 0 && !inContract) angle++
                    ">" -> if (paren == 0 && !inContract && angle > 0) angle--
                }
                i++; continue
            }
            if (paren == 0 && bracket == 0 && angle == 0 && (t.text == "requires" || t.text == "ensures")) {
                inContract = true
                val clauseStart = t.start
                var clauseEnd = if (i + 1 < endExclusive) tokens[endExclusive - 1].end else t.end
                var k = i + 1; var ip = 0; var ib = 0
                while (k < endExclusive) {
                    val next = tokens[k]
                    if (next.kind == TokenKind.SYMBOL) {
                        when (next.text) { "(" -> ip++; ")" -> ip = (ip - 1).coerceAtLeast(0); "[" -> ib++; "]" -> ib = (ib - 1).coerceAtLeast(0) }
                    } else if (ip == 0 && ib == 0 && (next.text == "requires" || next.text == "ensures" || next.text == "where")) {
                        clauseEnd = tokens[k - 1].end; break
                    }
                    k++
                }
                val raw = source.substring(clauseStart, clauseEnd).trim()
                clauses.add(RattleContractClause(t.text, compact(raw), lineOf(source, clauseStart), lineOf(source, (clauseEnd - 1).coerceAtLeast(clauseStart))))
                i = k; continue
            }
            i++
        }
        return clauses
    }

    private fun pendingPoints(name: String, clauses: List<RattleContractClause>): List<String> =
        if (clauses.isEmpty()) listOf("UNPROVED: no explicit requires/ensures contract clauses extracted for '$name'.")
        else clauses.map { "UNPROVED (${it.kind} at L${it.lineStart}): ${it.text}" }

    private fun scanCodeTokens(source: String): ScanResult {
        val tokens = ArrayList<CodeToken>()
        val warnings = ArrayList<String>()
        var truncated = false
        var i = 0; val n = source.length
        while (i < n) {
            val ch = source[i]
            when {
                ch.isWhitespace() -> i++
                ch == '/' && i + 1 < n && source[i + 1] == '/' -> { i += 2; while (i < n && source[i] != '\n') i++ }
                ch == '/' && i + 1 < n && source[i + 1] == '*' -> {
                    val start = i; i += 2; var depth = 1
                    while (i < n && depth > 0) {
                        if (i + 1 < n && source[i] == '/' && source[i + 1] == '*') { depth++; i += 2 }
                        else if (i + 1 < n && source[i] == '*' && source[i + 1] == '/') { depth--; i += 2 }
                        else i++
                    }
                    if (depth > 0) { truncated = true; warnings.add("Unclosed block comment starting at line ${lineOf(source, start)}.") }
                }
                ch == 'r' && isRawStringStart(source, i) -> {
                    val start = i; i++; var hashes = 0
                    while (i < n && source[i] == '#') { hashes++; i++ }
                    val closing = "\"" + "#".repeat(hashes)
                    val endAt = source.indexOf(closing, i + 1)
                    if (endAt < 0) { truncated = true; warnings.add("Unclosed raw string starting at line ${lineOf(source, start)}."); i = n }
                    else i = endAt + closing.length
                }
                ch == '"' -> {
                    val start = i; i++; var closed = false
                    while (i < n) {
                        when (source[i]) { '\\' -> i += 2; '"' -> { i++; closed = true; break }; else -> i++ }
                    }
                    if (!closed) { truncated = true; warnings.add("Unclosed string literal starting at line ${lineOf(source, start)}.") }
                }
                ch == '\'' -> {
                    val next = source.getOrNull(i + 1)
                    if (next == '\\') { i += 2; while (i < n && source[i] != '\'' && source[i] != '\n') i++; if (i < n && source[i] == '\'') i++ }
                    else if (source.getOrNull(i + 2) == '\'') i += 3
                    else i++
                }
                ch == '_' || ch.isLetter() -> {
                    val start = i; i++
                    while (i < n && (source[i] == '_' || source[i].isLetterOrDigit())) i++
                    tokens.add(CodeToken(TokenKind.IDENT, source.substring(start, i), start, i))
                }
                else -> { tokens.add(CodeToken(TokenKind.SYMBOL, ch.toString(), i, i + 1)); i++ }
            }
        }
        return ScanResult(tokens, truncated, warnings)
    }

    private fun isRawStringStart(source: String, index: Int): Boolean {
        if (index > 0 && (source[index - 1] == '_' || source[index - 1].isLetterOrDigit())) return false
        var cursor = index + 1
        while (cursor < source.length && source[cursor] == '#') cursor++
        return cursor < source.length && source[cursor] == '"'
    }

    private fun lineOf(source: String, offset: Int): Int = WorkspaceEditBatchSupport.lineNumberAtOffset(source, offset)
    private fun compact(text: String): String = text.replace(Regex("\\s+"), " ").trim()
}
