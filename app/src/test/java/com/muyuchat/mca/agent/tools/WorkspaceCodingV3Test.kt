package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentFileEntry
import com.muyuchat.core.agent.contract.AgentFileKind
import com.muyuchat.core.agent.contract.AgentFileResult
import com.muyuchat.core.agent.contract.AgentListResult
import com.muyuchat.core.agent.contract.AgentReadResult
import com.muyuchat.core.agent.contract.AgentSearchResult
import com.muyuchat.core.agent.contract.AgentWorkspaceFilePort
import com.muyuchat.core.agent.contract.AgentWriteResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Pure JVM unit tests covering Agent 3.0 Coding & Workspace helpers (C01-C03):
 * [WorkspaceProjectIndex], [WorkspaceEditBatchSupport], and [RattleSourceHelper].
 */
class WorkspaceCodingV3Test {

    // -------------------------------------------------------------------------
    // C01: WorkspaceProjectIndex
    // -------------------------------------------------------------------------

    @Test
    fun `c01 two files with same function name return accurate line numbers and rankings`() = runBlocking {
        val port = RecursiveInMemoryFilePort()
        port.putText(
            "inputs/src/Caller.kt",
            """
            package demo
            val label = "temp"
            fun show() {
                formatTemp(25)
            }
            """.trimIndent() + "\n"
        )
        port.putText(
            "inputs/src/formatTemp.kt",
            """
            package demo

            fun formatTemp(value: Int): String {
                return "${'$'}value C"
            }
            """.trimIndent() + "\n"
        )

        val index = WorkspaceProjectIndex(port)
        val result = index.search(
            workspaceId = "ws-1",
            taskId = "task-1",
            query = "formatTemp",
            errorLines = mapOf("inputs/src/Caller.kt" to setOf(4))
        )

        assertFalse(result.cacheHit)
        assertFalse(result.truncated)
        assertEquals(2, result.indexedFileCount)
        assertEquals(2, result.matches.size)

        val defMatch = result.matches.first { it.relativePath == "inputs/src/formatTemp.kt" }
        val callMatch = result.matches.first { it.relativePath == "inputs/src/Caller.kt" }
        assertEquals(3, defMatch.lineNumber)
        assertEquals(port.sha256Of("inputs/src/formatTemp.kt"), defMatch.sha256)
        assertTrue(defMatch.matchReason.contains("symbol_definition"))
        assertTrue(defMatch.matchReason.contains("filename"))
        assertEquals(4, callMatch.lineNumber)
        assertEquals(port.sha256Of("inputs/src/Caller.kt"), callMatch.sha256)
        assertTrue(callMatch.matchReason.contains("error_line"))
        assertEquals("inputs/src/formatTemp.kt", result.matches.first().relativePath)
    }

    @Test
    fun `c01 excludes credentials build outputs and classifies binary files without reading excluded`() = runBlocking {
        val port = RecursiveInMemoryFilePort()
        port.putText("inputs/src/App.kt", "fun formatTemp() = \"20C\"\n")
        port.putText("inputs/.env", "SECRET=formatTemp\n")
        port.putText("inputs/.env.local", "API_KEY=formatTemp\n")
        port.putText("inputs/local.properties", "sdk.dir=formatTemp\n")
        port.putText("inputs/release.keystore", "formatTemp\n")
        port.putText("inputs/debug.jks", "formatTemp\n")
        port.putText("inputs/build/generated.kt", "fun formatTemp() = \"stale\"\n")
        port.putText("inputs/.git/config", "formatTemp\n")
        port.putText("inputs/node_modules/pkg/index.js", "function formatTemp() {}\n")
        port.putBytes("inputs/src/invalid.dat", byteArrayOf(0xC3.toByte(), 0x28))
        port.putBytes("inputs/src/nul.txt", "abc\u0000def".toByteArray(Charsets.UTF_8))

        val index = WorkspaceProjectIndex(port)
        val result = index.search(workspaceId = "ws-sec", taskId = "task-1", query = "formatTemp")

        assertEquals(1, result.matches.size)
        assertEquals("inputs/src/App.kt", result.matches.single().relativePath)

        val readPaths = port.readPaths.toSet()
        // Known binary extension (.dat) is skipped BEFORE readText is called.
        assertEquals(setOf("inputs/src/App.kt", "inputs/src/nul.txt"), readPaths)

        val skippedByPath = result.skippedFiles.associateBy { it.relativePath }
        assertEquals(ProjectFileClassification.EXCLUDED, skippedByPath["inputs/.env"]?.classification)
        assertEquals(ProjectFileClassification.EXCLUDED, skippedByPath["inputs/.env.local"]?.classification)
        assertEquals(ProjectFileClassification.EXCLUDED, skippedByPath["inputs/local.properties"]?.classification)
        assertEquals(ProjectFileClassification.EXCLUDED, skippedByPath["inputs/release.keystore"]?.classification)
        assertEquals(ProjectFileClassification.EXCLUDED, skippedByPath["inputs/debug.jks"]?.classification)
        assertEquals(ProjectFileClassification.EXCLUDED, skippedByPath["inputs/build"]?.classification)
        assertEquals(ProjectFileClassification.EXCLUDED, skippedByPath["inputs/.git"]?.classification)
        assertEquals(ProjectFileClassification.EXCLUDED, skippedByPath["inputs/node_modules"]?.classification)
        assertEquals(
            ProjectFileClassification.BINARY_OR_UNKNOWN_ENCODING,
            skippedByPath["inputs/src/invalid.dat"]?.classification
        )
        assertEquals(
            ProjectFileClassification.BINARY_OR_UNKNOWN_ENCODING,
            skippedByPath["inputs/src/nul.txt"]?.classification
        )
    }

    @Test
    fun `c01 sets truncated flag when candidate cap or file cap is exceeded`() = runBlocking {
        val port = RecursiveInMemoryFilePort()
        port.putText("inputs/a.txt", "hit 1\nhit 2\nhit 3\n")
        port.putText("inputs/b.txt", "hit 4\n")

        val index = WorkspaceProjectIndex(port)
        val cappedCandidates = index.search(
            workspaceId = "ws-cap",
            taskId = "t",
            query = "hit",
            maxCandidates = 2
        )
        assertTrue(cappedCandidates.truncated)
        assertEquals(2, cappedCandidates.matches.size)
        assertEquals(4, cappedCandidates.totalMatchesBeforeCap)

        val cappedFiles = index.search(
            workspaceId = "ws-cap",
            taskId = "t",
            query = "hit",
            config = ProjectIndexConfig(maxFiles = 1)
        )
        assertTrue(cappedFiles.truncated)
        assertEquals(1, cappedFiles.indexedFileCount)
    }

    @Test
    fun `c01 caches by workspaceId fileVersionsHash indexVersion and invalidates on revoke`() = runBlocking {
        val port = RecursiveInMemoryFilePort()
        port.putText("inputs/a.kt", "fun renderTemp() = 1\n")
        val index = WorkspaceProjectIndex(port)

        val first = index.search("ws-cache", "t1", "renderTemp")
        assertFalse(first.cacheHit)
        assertEquals(1, port.readPaths.size)
        assertEquals(1, index.cachedEntryCount())

        val second = index.search("ws-cache", "t1", "renderTemp")
        assertTrue(second.cacheHit)
        assertEquals(first.cacheKey, second.cacheKey)
        assertEquals(1, port.readPaths.size)

        // Bumping indexVersion produces a distinct cache key and rebuilds.
        val bumped = index.search(
            "ws-cache",
            "t1",
            "renderTemp",
            config = ProjectIndexConfig(indexVersion = 2)
        )
        assertFalse(bumped.cacheHit)
        assertNotEquals(first.cacheKey.indexVersion, bumped.cacheKey.indexVersion)
        assertEquals(2, port.readPaths.size)

        // File content change alters fileVersionsHash and misses cache.
        port.putText("inputs/a.kt", "fun renderTemp() = 2\n")
        val afterEdit = index.search("ws-cache", "t1", "renderTemp", config = ProjectIndexConfig(indexVersion = 2))
        assertFalse(afterEdit.cacheHit)
        assertNotEquals(bumped.cacheKey.fileVersionsHash, afterEdit.cacheKey.fileVersionsHash)

        // Explicit invalidate simulates workspace close / grant revocation.
        index.invalidate("ws-cache")
        assertEquals(0, index.cachedEntryCount())
        val afterRevoke = index.search("ws-cache", "t1", "renderTemp", config = ProjectIndexConfig(indexVersion = 2))
        assertFalse(afterRevoke.cacheHit)

        index.clear()
        assertEquals(0, index.cachedEntryCount())
    }

    // -------------------------------------------------------------------------
    // C02: WorkspaceEditBatchSupport
    // -------------------------------------------------------------------------

    @Test
    fun `c02 normal two file edit validates sorts and binds order independent changeSetHash`() {
        val fileA = "fun unitA() = \"F\"\n".toByteArray(Charsets.UTF_8)
        val fileB = "fun unitB() = \"fahrenheit\"\n".toByteArray(Charsets.UTF_8)
        val current = mapOf("src/b.kt" to fileB, "src/a.kt" to fileA)

        val propA = WorkspaceEditBatchSupport.buildExactProposal("src/a.kt", fileA, "\"F\"", "\"C\"")!!
        val propB = WorkspaceEditBatchSupport.buildExactProposal("src/b.kt", fileB, "\"fahrenheit\"", "\"celsius\"")!!

        val forward = WorkspaceEditBatchSupport.validateBatch(listOf(propB, propA), current)
        val reverse = WorkspaceEditBatchSupport.validateBatch(listOf(propA, propB), current)

        assertTrue(forward.isValid)
        assertEquals(EditBatchStatus.REVIEWED, forward.recommendedStatus)
        assertEquals(listOf("src/a.kt", "src/b.kt"), forward.orderedProposals.map { it.relativePath })
        assertNotNull(forward.changeSetHash)
        assertEquals(forward.changeSetHash, reverse.changeSetHash)
        assertEquals(forward.changeSetHash, WorkspaceEditBatchSupport.computeChangeSetHash(listOf(propB, propA)))

        assertEquals("fun unitA() = \"C\"\n", String(forward.validatedEdits[0].updatedBytes, Charsets.UTF_8))
        assertEquals("fun unitB() = \"celsius\"\n", String(forward.validatedEdits[1].updatedBytes, Charsets.UTF_8))

        assertTrue(WorkspaceEditBatchSupport.canTransition(EditBatchStatus.PROPOSED, EditBatchStatus.REVIEWED))
        assertTrue(WorkspaceEditBatchSupport.canTransition(EditBatchStatus.REVIEWED, EditBatchStatus.STAGED))
        assertTrue(WorkspaceEditBatchSupport.canTransition(EditBatchStatus.STAGED, EditBatchStatus.APPLYING))
        assertTrue(WorkspaceEditBatchSupport.canTransition(EditBatchStatus.APPLYING, EditBatchStatus.APPLIED))
        assertTrue(WorkspaceEditBatchSupport.canTransition(EditBatchStatus.APPLIED, EditBatchStatus.CHECKED))
        assertFalse(WorkspaceEditBatchSupport.canTransition(EditBatchStatus.PROPOSED, EditBatchStatus.CHECKED))
        assertFalse(WorkspaceEditBatchSupport.canTransition(EditBatchStatus.REJECTED, EditBatchStatus.APPLYING))
    }

    @Test
    fun `c02 rejects duplicate paths overlapping ranges traversal and invalid hashes`() {
        val bytes = "line1\nline2\nline3\n".toByteArray(Charsets.UTF_8)
        val oldHash = WorkspaceEditBatchSupport.sha256Hex(bytes)
        val newHash1 = WorkspaceEditBatchSupport.sha256Hex("LINE1\nline2\nline3\n")
        val newHash2 = WorkspaceEditBatchSupport.sha256Hex("line1\nLINE2\nline3\n")

        val dup1 = FileEditProposal("src/a.kt", oldHash, "line1\nline2", "LINE1\nLINE2", newHash1, 1, 2)
        val dup2 = FileEditProposal("src/a.kt", oldHash, "line2", "LINE2", newHash2, 2, 2)
        val dupResult = WorkspaceEditBatchSupport.validateBatch(listOf(dup1, dup2), mapOf("src/a.kt" to bytes))
        assertFalse(dupResult.isValid)
        val codes = dupResult.issues.map { it.code }.toSet()
        assertTrue(EditValidationErrorCode.DUPLICATE_PATH in codes)
        assertTrue(EditValidationErrorCode.OVERLAPPING_RANGE in codes)
        assertTrue(dupResult.validatedEdits.isEmpty())

        val badPaths = listOf("../escape.kt", "src/../../x.kt", "/etc/passwd", "C:/temp/a.kt", "src\\a.kt", "inputs/a.kt")
        for (bad in badPaths) {
            val proposal = FileEditProposal(bad, oldHash, "line1", "X", newHash1, 1, 1)
            val res = WorkspaceEditBatchSupport.validateBatch(
                listOf(proposal),
                mapOf(bad to bytes),
                allowedRoots = setOf("artifacts")
            )
            assertFalse("Expected rejection for path '$bad'", res.isValid)
            assertTrue(res.issues.any { it.code == EditValidationErrorCode.INVALID_PATH })
        }

        val badHashProposal = FileEditProposal("src/a.kt", "not-a-sha256", "line1", "X", newHash1, 1, 1)
        val badHashResult = WorkspaceEditBatchSupport.validateBatch(
            listOf(badHashProposal),
            mapOf("src/a.kt" to bytes)
        )
        assertFalse(badHashResult.isValid)
        assertTrue(badHashResult.issues.any { it.code == EditValidationErrorCode.INVALID_HASH })
    }

    @Test
    fun `c02 ambiguous oldText returns candidate lines without producing edits`() {
        val bytes = "alpha\nrepeat\nmid\nrepeat\nomega\nrepeat\n".toByteArray(Charsets.UTF_8)
        val oldHash = WorkspaceEditBatchSupport.sha256Hex(bytes)
        val dummyNewHash = "1".repeat(64)
        val proposal = FileEditProposal("src/dup.txt", oldHash, "repeat", "changed", dummyNewHash, 1, 6)

        val result = WorkspaceEditBatchSupport.validateBatch(listOf(proposal), mapOf("src/dup.txt" to bytes))

        assertFalse(result.isValid)
        assertEquals(EditBatchStatus.REJECTED, result.recommendedStatus)
        assertTrue(result.validatedEdits.isEmpty())
        val issue = result.issues.single { it.code == EditValidationErrorCode.OLD_TEXT_AMBIGUOUS }
        assertEquals(listOf(2, 4, 6), issue.candidateLineNumbers)
    }

    @Test
    fun `c02 bom crlf and chinese round trip and rollback are byte exact`() {
        val originalText = "\uFEFF温度单位：摄氏度\r\nval unit = \"F\"\r\n结束行"
        val originalBytes = originalText.toByteArray(Charsets.UTF_8)
        assertEquals(0xEF.toByte(), originalBytes[0])
        assertEquals(0xBB.toByte(), originalBytes[1])
        assertEquals(0xBF.toByte(), originalBytes[2])

        val proposal = WorkspaceEditBatchSupport.buildExactProposal(
            relativePath = "src/temp.kt",
            sourceBytes = originalBytes,
            oldText = "val unit = \"F\"",
            newText = "val unit = \"C\""
        )!!
        val applied = WorkspaceEditBatchSupport.validateBatch(listOf(proposal), mapOf("src/temp.kt" to originalBytes))
        assertTrue(applied.isValid)

        val edit = applied.validatedEdits.single()
        assertTrue(edit.oldProfile.hasUtf8Bom)
        assertEquals(LineEndingStyle.CRLF, edit.oldProfile.lineEnding)
        assertFalse(edit.oldProfile.hasTrailingNewline)
        assertEquals(edit.oldProfile, edit.newProfile)
        assertEquals(
            "\uFEFF温度单位：摄氏度\r\nval unit = \"C\"\r\n结束行",
            String(edit.updatedBytes, Charsets.UTF_8)
        )

        val appliedHash = WorkspaceEditBatchSupport.sha256Hex(edit.updatedBytes)
        assertTrue(WorkspaceEditBatchSupport.rollbackGuard(appliedHash, appliedHash).allowed)

        // Rollback via exact inverse edit restores every byte including BOM, CRLF, Chinese, and no trailing newline.
        val inverse = WorkspaceEditBatchSupport.buildExactProposal(
            relativePath = "src/temp.kt",
            sourceBytes = edit.updatedBytes,
            oldText = "val unit = \"C\"",
            newText = "val unit = \"F\""
        )!!
        val rolledBack = WorkspaceEditBatchSupport.validateBatch(
            listOf(inverse),
            mapOf("src/temp.kt" to edit.updatedBytes)
        )
        assertTrue(rolledBack.isValid)
        assertArrayEquals(originalBytes, rolledBack.validatedEdits.single().updatedBytes)
    }

    @Test
    fun `c02 stale hash rejected and mid batch recovery classifies applied unapplied and conflict`() {
        val v1 = "old\n".toByteArray(Charsets.UTF_8)
        val v2 = "external edit\n".toByteArray(Charsets.UTF_8)
        val prop = WorkspaceEditBatchSupport.buildExactProposal("src/a.kt", v1, "old", "new")!!

        val staleResult = WorkspaceEditBatchSupport.validateBatch(listOf(prop), mapOf("src/a.kt" to v2))
        assertFalse(staleResult.isValid)
        assertEquals(EditBatchStatus.STALE, staleResult.recommendedStatus)
        assertTrue(staleResult.issues.any { it.code == EditValidationErrorCode.STALE_HASH })

        val oldHash = prop.expectedOldHash
        val newHash = prop.expectedNewHash
        val userHash = WorkspaceEditBatchSupport.sha256Hex("user touched this\n")

        assertEquals(EditRecoveryState.APPLIED, WorkspaceEditBatchSupport.classifyRecoveryState(newHash, oldHash, newHash))
        assertEquals(EditRecoveryState.UNAPPLIED, WorkspaceEditBatchSupport.classifyRecoveryState(oldHash, oldHash, newHash))
        assertEquals(EditRecoveryState.USER_CONFLICT, WorkspaceEditBatchSupport.classifyRecoveryState(userHash, oldHash, newHash))
        assertEquals(EditRecoveryState.USER_CONFLICT, WorkspaceEditBatchSupport.classifyRecoveryState(null, oldHash, newHash))

        // Mid-batch crash simulation: file 1 applied, file 2 edited by user -> never overwrite conflict.
        val disk = linkedMapOf(
            "src/a.kt" to "new\n".toByteArray(Charsets.UTF_8),
            "src/b.kt" to "user touched this\n".toByteArray(Charsets.UTF_8)
        )
        val propB = WorkspaceEditBatchSupport.buildExactProposal("src/b.kt", v1, "old", "new")!!
        val states = listOf(prop, propB).associate { p ->
            val currentHash = disk[p.relativePath]?.let { WorkspaceEditBatchSupport.sha256Hex(it) }
            p.relativePath to WorkspaceEditBatchSupport.classifyRecoveryState(currentHash, p.expectedOldHash, p.expectedNewHash)
        }
        assertEquals(EditRecoveryState.APPLIED, states["src/a.kt"])
        assertEquals(EditRecoveryState.USER_CONFLICT, states["src/b.kt"])
        assertFalse(WorkspaceEditBatchSupport.rollbackGuard(userHash, newHash).allowed)
        assertTrue(WorkspaceEditBatchSupport.rollbackGuard(newHash, newHash).allowed)
        assertEquals("user touched this\n", String(disk.getValue("src/b.kt"), Charsets.UTF_8))
    }

    // -------------------------------------------------------------------------
    // C03: RattleSourceHelper
    // -------------------------------------------------------------------------

    @Test
    fun `c03 extracts multiline signatures and clauses while ignoring comments and strings`() {
        val source = """
            // fn fake_in_comment() requires false { }
            /* nested /* fn also_fake() ensures false {} */ still comment */
            const DOC: &str = "fn fake_in_str() requires x > 0 \"ensures\"";
            const RAW: &str = r#"fn fake_in_raw() requires true"#;

            fn allow_commit(
                identity_current: bool,
                required_mask: u8,
            ) -> bool
                requires // inline comment must not split clause
                    required_mask <= 15
                ensures
                    result == false || identity_current
            {
                identity_current && required_mask != 0
            }
        """.trimIndent() + "\n"

        val report = RattleSourceHelper.inspectSource(source)

        assertEquals(RattleSourceHelper.PROOF_STATUS_UNPROVED, report.proofStatus)
        assertTrue(report.honestNote.contains("NEVER"))
        assertFalse(report.isTruncated)
        assertEquals(1, report.functions.size)

        val fn = report.functions.single()
        assertEquals("allow_commit", fn.name)
        assertEquals(6, fn.lineStart)
        assertEquals(RattleSourceHelper.PROOF_STATUS_UNPROVED, fn.proofStatus)
        assertEquals(2, fn.clauses.size)
        assertEquals("requires", fn.clauses[0].kind)
        assertTrue(fn.clauses[0].text.contains("required_mask <= 15"))
        assertEquals("ensures", fn.clauses[1].kind)
        assertTrue(fn.clauses[1].text.contains("identity_current"))
        assertEquals(2, fn.pendingProofPoints.size)
    }

    @Test
    fun `c03 truncated or macro input remains conservative and always unproved`() {
        val truncated = """
            fn partial_fn(x: i32) -> i32
                requires x > 0
                /* unclosed block comment
        """.trimIndent()

        val report = RattleSourceHelper.inspectSource(truncated)
        assertTrue(report.isTruncated)
        assertEquals(RattleSourceHelper.PROOF_STATUS_UNPROVED, report.proofStatus)
        assertTrue(report.warnings.isNotEmpty())
        assertEquals(1, report.functions.size)
        assertEquals("partial_fn", report.functions.single().name)
        assertNull(report.functions.single().bodyOpenOffset)
        assertEquals(RattleSourceHelper.PROOF_STATUS_UNPROVED, report.functions.single().proofStatus)
    }

    @Test
    fun `c03 generates exact crlf preserving preview edit without modifying source`() {
        val bytes = "fn clamp_temp(c: i32) -> i32 {\r\n    c\r\n}\r\n".toByteArray(Charsets.UTF_8)
        val originalCopy = bytes.copyOf()

        val preview = RattleSourceHelper.proposeClauseInsertion(
            relativePath = "specs/temp.rt",
            sourceBytes = bytes,
            functionName = "clamp_temp",
            clauseLines = listOf("requires c >= -273", "ensures result >= -273")
        )

        assertTrue(preview.previewOnly)
        assertEquals(RattleSourceHelper.PROOF_STATUS_UNPROVED, preview.proofStatus)
        assertNull(preview.errorReason)
        val proposal = preview.proposal!!
        assertArrayEquals(originalCopy, bytes)

        val validated = WorkspaceEditBatchSupport.validateBatch(listOf(proposal), mapOf("specs/temp.rt" to bytes))
        assertTrue(validated.isValid)
        val updated = validated.validatedEdits.single()
        assertEquals(LineEndingStyle.CRLF, updated.newProfile.lineEnding)
        assertEquals(
            "fn clamp_temp(c: i32) -> i32\r\n    requires c >= -273\r\n    ensures result >= -273\r\n{\r\n    c\r\n}\r\n",
            String(updated.updatedBytes, Charsets.UTF_8)
        )
    }

    // -------------------------------------------------------------------------
    // Test double supporting nested subdirectories (unlike FakeAgentWorkspaceFilePort)
    // -------------------------------------------------------------------------

    private class RecursiveInMemoryFilePort : AgentWorkspaceFilePort {
        private val files = LinkedHashMap<String, ByteArray>()
        val readPaths = ArrayList<String>()

        fun putText(path: String, text: String) {
            files[path] = text.toByteArray(Charsets.UTF_8)
        }

        fun putBytes(path: String, bytes: ByteArray) {
            files[path] = bytes.copyOf()
        }

        fun sha256Of(path: String): String = WorkspaceEditBatchSupport.sha256Hex(files.getValue(path))

        override suspend fun list(
            workspaceId: String,
            taskId: String,
            path: String,
            limit: Int,
            cursor: String?
        ): AgentFileResult<AgentListResult> {
            val prefix = "${path.removeSuffix("/")}/"
            val children = LinkedHashMap<String, Boolean>()
            for (filePath in files.keys) {
                if (!filePath.startsWith(prefix)) continue
                val rest = filePath.removePrefix(prefix)
                if (rest.isEmpty()) continue
                val slash = rest.indexOf('/')
                if (slash < 0) children[rest] = false else children[rest.substring(0, slash)] = true
            }
            val entries = children.entries.sortedBy { it.key }.map { (name, isDir) ->
                val logicalPath = "$prefix$name"
                if (isDir) {
                    AgentFileEntry(logicalPath, AgentFileKind.DIRECTORY, 0L, null)
                } else {
                    val bytes = files.getValue(logicalPath)
                    AgentFileEntry(logicalPath, AgentFileKind.FILE, bytes.size.toLong(), WorkspaceEditBatchSupport.sha256Hex(bytes))
                }
            }
            val offset = cursor?.toIntOrNull() ?: 0
            val page = entries.drop(offset).take(limit)
            val next = if (offset + page.size < entries.size) (offset + page.size).toString() else null
            return AgentFileResult.Ok(AgentListResult(page, next))
        }

        override suspend fun readText(
            workspaceId: String,
            taskId: String,
            path: String,
            offsetBytes: Long,
            limitBytes: Int
        ): AgentFileResult<AgentReadResult> {
            readPaths.add(path)
            val bytes = files[path] ?: return AgentFileResult.Failure("NOT_FOUND", "Missing file.")
            val decoded = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (_: CharacterCodingException) {
                return AgentFileResult.Failure("TOOL_INPUT_INVALID", "File content is not valid UTF-8 text.")
            }
            val slice = decoded
            val sha = WorkspaceEditBatchSupport.sha256Hex(bytes)
            return AgentFileResult.Ok(
                AgentReadResult(
                    content = slice,
                    offsetBytes = offsetBytes,
                    nextOffsetBytes = bytes.size.toLong(),
                    eof = true,
                    totalBytes = bytes.size.toLong(),
                    sha256 = sha
                )
            )
        }

        override suspend fun searchText(
            workspaceId: String,
            taskId: String,
            query: String,
            path: String,
            maxMatches: Int
        ): AgentFileResult<AgentSearchResult> = AgentFileResult.Ok(AgentSearchResult(emptyList(), false, 0L))

        override suspend fun writeArtifact(
            workspaceId: String,
            taskId: String,
            invocationId: String,
            logicalPath: String,
            content: String,
            expectedOldHash: String?,
            policyVersion: Long
        ): AgentFileResult<AgentWriteResult> = error("Not used in C01 tests")
    }
}
