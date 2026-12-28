package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentFileEntry
import com.muyuchat.core.agent.contract.AgentFileKind
import com.muyuchat.core.agent.contract.AgentFileResult
import com.muyuchat.core.agent.contract.AgentListResult
import com.muyuchat.core.agent.contract.AgentReadResult
import com.muyuchat.core.agent.contract.AgentSearchResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.AgentWorkspaceFilePort
import com.muyuchat.core.agent.contract.AgentWriteResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * End-to-end tool tests for Agent 3.0 Coding Workspace integration (`C01-C03`, `X13-X15`):
 * - canonical schema, SHA-256 hash, and `additionalProperties: false` via [BuiltInAgentToolCatalog];
 * - [WorkspaceIndexSearchTool] (`workspace.index_search`);
 * - [WorkspaceEditBatchTool] (`workspace.edit_batch`);
 * - [AgentTerminalExecTool] (`terminal.exec`) wired with [WorkspaceCheckResultParser].
 */
class WorkspaceCodingV3ToolsTest {

    // -------------------------------------------------------------------------
    // Catalog / Schema invariants
    // -------------------------------------------------------------------------

    @Test
    fun `new coding tools pass BuiltInAgentToolCatalog canonical schema and hash invariants`() {
        val port = InMemoryCodingWorkspacePort()
        val indexTool = WorkspaceIndexSearchTool(port)
        val batchTool = WorkspaceEditBatchTool(port)
        val catalog = BuiltInAgentToolCatalog(listOf(indexTool, batchTool))

        assertEquals(
            listOf("workspace.edit_batch", "workspace.index_search"),
            catalog.snapshot().map { it.toolKey }
        )

        val indexDesc = catalog.find("workspace.index_search")!!.descriptor
        assertEquals(AgentToolSideEffect.READ_ONLY, indexDesc.sideEffect)
        assertEquals(AgentToolSchemaGuard.canonicalForm(indexDesc.schemaJson), indexDesc.schemaJson)
        assertEquals(AgentToolJson.sha256Hex(indexDesc.schemaJson), indexDesc.schemaHash)
        assertEquals(false, JSONObject(indexDesc.schemaJson).opt("additionalProperties"))

        val batchDesc = catalog.find("workspace.edit_batch")!!.descriptor
        assertEquals(AgentToolSideEffect.WORKSPACE_WRITE, batchDesc.sideEffect)
        assertEquals(AgentToolSchemaGuard.canonicalForm(batchDesc.schemaJson), batchDesc.schemaJson)
        assertEquals(AgentToolJson.sha256Hex(batchDesc.schemaJson), batchDesc.schemaHash)
        val batchRoot = JSONObject(batchDesc.schemaJson)
        assertEquals(false, batchRoot.opt("additionalProperties"))
        val editItem = batchRoot.getJSONObject("properties").getJSONObject("edits").getJSONObject("items")
        val rollbackItem = batchRoot.getJSONObject("properties").getJSONObject("rollbackEntries").getJSONObject("items")
        assertEquals(false, editItem.opt("additionalProperties"))
        assertEquals(false, rollbackItem.opt("additionalProperties"))
    }

    // -------------------------------------------------------------------------
    // C01: WorkspaceIndexSearchTool
    // -------------------------------------------------------------------------

    @Test
    fun `index_search ranks duplicate symbol definition ahead of caller skips binary and excluded and reports cacheHit`() = runBlocking {
        val port = InMemoryCodingWorkspacePort()
        port.putText("inputs/src/Caller.kt", "package demo\nfun run() {\n    computeScore(1)\n}\n")
        port.putText("inputs/src/computeScore.kt", "package demo\nfun computeScore(x: Int): Int = x * 2\n")
        port.putText("inputs/.env", "API_KEY=computeScore\n")
        port.putText("inputs/build/Gen.kt", "fun computeScore() = 0\n")
        port.putBytes("inputs/src/blob.dat", byteArrayOf(0xC3.toByte(), 0x28))

        val tool = WorkspaceIndexSearchTool(port)
        val args = JSONObject()
            .put("query", "computeScore")
            .put("recentPaths", JSONArray().put("inputs/src/computeScore.kt"))
            .toString()

        val first = tool.execute(ExtendedToolTestSupport.command(tool.descriptor, args), ExtendedToolTestSupport.context())
        assertEquals(AgentToolResultStatus.SUCCEEDED, first.status)
        val data = JSONObject(first.dataJson!!).getJSONObject("data")

        assertFalse(data.getBoolean("cacheHit"))
        assertFalse(data.getBoolean("truncated"))
        assertEquals(2, data.getInt("indexedFileCount"))
        assertEquals(2, data.getInt("totalMatchesBeforeCap"))
        assertEquals("workspace-1", data.getJSONObject("cacheKey").getString("workspaceId"))
        assertEquals(64, data.getJSONObject("cacheKey").getString("fileVersionsHash").length)

        val matches = data.getJSONArray("matches")
        assertEquals(2, matches.length())
        val top = matches.getJSONObject(0)
        assertEquals("inputs/src/computeScore.kt", top.getString("relativePath"))
        assertEquals(2, top.getInt("lineNumber"))
        assertEquals(port.sha256Of("inputs/src/computeScore.kt"), top.getString("sha256"))
        assertTrue(top.getString("matchReason").contains("symbol_definition"))
        assertTrue(top.getString("matchReason").contains("recent_file"))
        assertEquals("inputs/src/Caller.kt", matches.getJSONObject(1).getString("relativePath"))
        assertEquals(3, matches.getJSONObject(1).getInt("lineNumber"))

        val skippedByPath = HashMap<String, JSONObject>()
        val skipped = data.getJSONArray("skippedFiles")
        for (i in 0 until skipped.length()) {
            val obj = skipped.getJSONObject(i)
            skippedByPath[obj.getString("relativePath")] = obj
        }
        assertEquals(ProjectFileClassification.EXCLUDED.name, skippedByPath["inputs/.env"]?.getString("classification"))
        assertEquals(ProjectFileClassification.EXCLUDED.name, skippedByPath["inputs/build"]?.getString("classification"))
        assertEquals(
            ProjectFileClassification.BINARY_OR_UNKNOWN_ENCODING.name,
            skippedByPath["inputs/src/blob.dat"]?.getString("classification")
        )
        assertFalse(port.readPaths.contains("inputs/.env"))
        assertFalse(port.readPaths.contains("inputs/build/Gen.kt"))

        // Second search against unchanged workspace hits cache.
        val second = tool.execute(ExtendedToolTestSupport.command(tool.descriptor, args), ExtendedToolTestSupport.context())
        assertTrue(JSONObject(second.dataJson!!).getJSONObject("data").getBoolean("cacheHit"))
    }

    @Test
    fun `index_search sets truncated when maxCandidates caps results and rejects unsafe roots`() = runBlocking {
        val port = InMemoryCodingWorkspacePort()
        port.putText("inputs/a.kt", "token\ntoken\ntoken\n")
        port.putText("inputs/b.kt", "token\n")
        val tool = WorkspaceIndexSearchTool(port)

        val capped = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject().put("query", "token").put("maxCandidates", 1).toString()
            ),
            ExtendedToolTestSupport.context()
        )
        assertEquals(AgentToolResultStatus.SUCCEEDED, capped.status)
        assertTrue(capped.truncated)
        val data = JSONObject(capped.dataJson!!).getJSONObject("data")
        assertTrue(data.getBoolean("truncated"))
        assertEquals(1, data.getJSONArray("matches").length())
        assertEquals(4, data.getInt("totalMatchesBeforeCap"))

        val escape = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject().put("query", "token").put("roots", JSONArray().put("../escape")).toString()
            ),
            ExtendedToolTestSupport.context()
        )
        assertEquals(AgentToolResultStatus.FAILED, escape.status)
        assertEquals("TOOL_INPUT_INVALID", escape.errorCode)

        val denied = tool.execute(
            ExtendedToolTestSupport.command(tool.descriptor, JSONObject().put("query", "token").toString()),
            ExtendedToolTestSupport.context(workspaceReadGranted = false)
        )
        assertEquals(AgentToolResultStatus.DENIED, denied.status)
        assertEquals("PERMISSION_DENIED", denied.errorCode)
    }

    // -------------------------------------------------------------------------
    // C02: WorkspaceEditBatchTool
    // -------------------------------------------------------------------------

    @Test
    fun `edit_batch preview is deterministic without writing and apply preserves BOM CRLF and Unicode byte exact`() = runBlocking {
        val port = InMemoryCodingWorkspacePort()
        val origA = "\uFEFF温度：摄氏\r\nval unit = \"F\"\r\n末尾".toByteArray(Charsets.UTF_8)
        val origB = "fun label() = \"fahrenheit\"\n".toByteArray(Charsets.UTF_8)
        port.putBytes("artifacts/a.kt", origA)
        port.putBytes("artifacts/b.kt", origB)
        val hashA = port.sha256Of("artifacts/a.kt")
        val hashB = port.sha256Of("artifacts/b.kt")

        val tool = WorkspaceEditBatchTool(port)
        val editA = JSONObject()
            .put("path", "artifacts/a.kt")
            .put("expectedOldHash", hashA)
            .put("oldText", "val unit = \"F\"")
            .put("newText", "val unit = \"C\"")
        val editB = JSONObject()
            .put("path", "artifacts/b.kt")
            .put("expectedOldHash", hashB)
            .put("oldText", "\"fahrenheit\"")
            .put("newText", "\"celsius\"")

        val previewForward = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject().put("mode", "preview").put("edits", JSONArray().put(editA).put(editB)).toString()
            ),
            ExtendedToolTestSupport.context()
        )
        val previewReverse = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject().put("mode", "preview").put("edits", JSONArray().put(editB).put(editA)).toString()
            ),
            ExtendedToolTestSupport.context()
        )

        assertEquals(AgentToolResultStatus.SUCCEEDED, previewForward.status)
        assertEquals(0, port.writeCalls)
        val dataF = JSONObject(previewForward.dataJson!!).getJSONObject("data")
        val dataR = JSONObject(previewReverse.dataJson!!).getJSONObject("data")
        val changeSetHash = dataF.getString("changeSetHash")
        assertEquals(changeSetHash, dataR.getString("changeSetHash"))
        assertEquals("REVIEWED", dataF.getString("batchStatus"))
        assertTrue(dataF.getJSONArray("files").getJSONObject(0).getJSONObject("oldProfile").getBoolean("hasUtf8Bom"))
        assertEquals(
            "CRLF",
            dataF.getJSONArray("files").getJSONObject(0).getJSONObject("oldProfile").getString("lineEnding")
        )
        assertTrue(dataF.getJSONArray("files").getJSONObject(0).getString("diffSummary").contains("-val unit = \"F\""))

        // Apply with exact changeSetHash + active workspaceId.
        val applied = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject()
                    .put("mode", "apply")
                    .put("expectedWorkspaceId", "workspace-1")
                    .put("expectedChangeSetHash", changeSetHash)
                    .put("edits", JSONArray().put(editB).put(editA))
                    .toString()
            ),
            ExtendedToolTestSupport.context()
        )
        assertEquals(AgentToolResultStatus.SUCCEEDED, applied.status)
        assertEquals(2, port.writeCalls)
        assertEquals(2, applied.artifactIds.size)

        val expectedA = "\uFEFF温度：摄氏\r\nval unit = \"C\"\r\n末尾".toByteArray(Charsets.UTF_8)
        assertArrayEquals(expectedA, port.files.getValue("artifacts/a.kt"))
        assertArrayEquals("fun label() = \"celsius\"\n".toByteArray(Charsets.UTF_8), port.files.getValue("artifacts/b.kt"))

        // Verify encoding profile preserved on disk.
        val appliedProfile = JSONObject(applied.dataJson!!).getJSONObject("data").getJSONArray("files").getJSONObject(0)
            .getJSONObject("newProfile")
        assertTrue(appliedProfile.getBoolean("hasUtf8Bom"))
        assertEquals("CRLF", appliedProfile.getString("lineEnding"))
        assertFalse(appliedProfile.getBoolean("hasTrailingNewline"))
    }

    @Test
    fun `edit_batch x13 concurrent edit on file 2 rolls back file 1 and never overwrites user edit`() = runBlocking {
        val port = InMemoryCodingWorkspacePort()
        val origA = "file A v1\n".toByteArray(Charsets.UTF_8)
        val origB = "file B v1\n".toByteArray(Charsets.UTF_8)
        port.putBytes("artifacts/a.txt", origA)
        port.putBytes("artifacts/b.txt", origB)
        val hashA = port.sha256Of("artifacts/a.txt")
        val hashB = port.sha256Of("artifacts/b.txt")

        val tool = WorkspaceEditBatchTool(port)
        val edits = JSONArray()
            .put(JSONObject().put("path", "artifacts/a.txt").put("expectedOldHash", hashA).put("oldText", "v1").put("newText", "v2"))
            .put(JSONObject().put("path", "artifacts/b.txt").put("expectedOldHash", hashB).put("oldText", "v1").put("newText", "v2"))
        val preview = tool.execute(
            ExtendedToolTestSupport.command(tool.descriptor, JSONObject().put("mode", "preview").put("edits", edits).toString()),
            ExtendedToolTestSupport.context()
        )
        val changeSetHash = JSONObject(preview.dataJson!!).getJSONObject("data").getString("changeSetHash")

        // Simulate user concurrently modifying file B right before batch writes file B.
        val userB = "user edited B!\n".toByteArray(Charsets.UTF_8)
        port.onBeforeWrite = { path, _ ->
            if (path == "artifacts/b.txt") {
                port.putBytes("artifacts/b.txt", userB)
            }
            null
        }

        val result = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject()
                    .put("mode", "apply")
                    .put("expectedWorkspaceId", "workspace-1")
                    .put("expectedChangeSetHash", changeSetHash)
                    .put("edits", edits)
                    .toString()
            ),
            ExtendedToolTestSupport.context()
        )

        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertEquals("PRECONDITION_CHANGED", result.errorCode)
        // File B MUST keep the concurrent user edit untouched; File A MUST be rolled back byte-exact.
        assertArrayEquals(origA, port.files.getValue("artifacts/a.txt"))
        assertArrayEquals(userB, port.files.getValue("artifacts/b.txt"))

        val data = JSONObject(result.dataJson!!).getJSONObject("data")
        assertEquals("RECOVERY_REQUIRED", data.getString("batchStatus"))
        assertEquals(1, data.getInt("rolledBackCount"))
        val byPath = fileOutcomesByPath(data.getJSONArray("files"))
        assertEquals("UNAPPLIED", byPath.getValue("artifacts/a.txt").getString("recoveryState"))
        assertTrue(byPath.getValue("artifacts/a.txt").getBoolean("rolledBack"))
        assertEquals("USER_CONFLICT", byPath.getValue("artifacts/b.txt").getString("recoveryState"))
        assertFalse(byPath.getValue("artifacts/b.txt").getBoolean("rolledBack"))
    }

    @Test
    fun `edit_batch x13 double user conflict refuses to overwrite either file 1 or file 2`() = runBlocking {
        val port = InMemoryCodingWorkspacePort()
        port.putText("artifacts/a.txt", "file A v1\n")
        port.putText("artifacts/b.txt", "file B v1\n")
        val edits = JSONArray()
            .put(JSONObject().put("path", "artifacts/a.txt").put("expectedOldHash", port.sha256Of("artifacts/a.txt")).put("oldText", "v1").put("newText", "v2"))
            .put(JSONObject().put("path", "artifacts/b.txt").put("expectedOldHash", port.sha256Of("artifacts/b.txt")).put("oldText", "v1").put("newText", "v2"))
        val tool = WorkspaceEditBatchTool(port)
        val preview = tool.execute(
            ExtendedToolTestSupport.command(tool.descriptor, JSONObject().put("mode", "preview").put("edits", edits).toString()),
            ExtendedToolTestSupport.context()
        )
        val changeSetHash = JSONObject(preview.dataJson!!).getJSONObject("data").getString("changeSetHash")

        val userA = "user edited A!\n".toByteArray(Charsets.UTF_8)
        val userB = "user edited B!\n".toByteArray(Charsets.UTF_8)
        port.onBeforeWrite = { path, _ ->
            if (path == "artifacts/b.txt") {
                port.putBytes("artifacts/a.txt", userA)
                port.putBytes("artifacts/b.txt", userB)
            }
            null
        }

        val result = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject()
                    .put("mode", "apply")
                    .put("expectedWorkspaceId", "workspace-1")
                    .put("expectedChangeSetHash", changeSetHash)
                    .put("edits", edits)
                    .toString()
            ),
            ExtendedToolTestSupport.context()
        )

        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertArrayEquals(userA, port.files.getValue("artifacts/a.txt"))
        assertArrayEquals(userB, port.files.getValue("artifacts/b.txt"))
        val data = JSONObject(result.dataJson!!).getJSONObject("data")
        assertEquals("RECOVERY_REQUIRED", data.getString("batchStatus"))
        assertEquals(0, data.getInt("rolledBackCount"))
        val byPath = fileOutcomesByPath(data.getJSONArray("files"))
        assertEquals("USER_CONFLICT", byPath.getValue("artifacts/a.txt").getString("recoveryState"))
        assertEquals("USER_CONFLICT", byPath.getValue("artifacts/b.txt").getString("recoveryState"))
    }

    @Test
    fun `edit_batch x13 non-conflict mid-batch io failure rolls back file 1 and reports PARTIAL`() = runBlocking {
        val port = InMemoryCodingWorkspacePort()
        val origA = "alpha v1\n".toByteArray(Charsets.UTF_8)
        val origB = "beta v1\n".toByteArray(Charsets.UTF_8)
        port.putBytes("artifacts/a.txt", origA)
        port.putBytes("artifacts/b.txt", origB)
        val edits = JSONArray()
            .put(JSONObject().put("path", "artifacts/a.txt").put("expectedOldHash", port.sha256Of("artifacts/a.txt")).put("oldText", "v1").put("newText", "v2"))
            .put(JSONObject().put("path", "artifacts/b.txt").put("expectedOldHash", port.sha256Of("artifacts/b.txt")).put("oldText", "v1").put("newText", "v2"))
        val tool = WorkspaceEditBatchTool(port)
        val preview = tool.execute(
            ExtendedToolTestSupport.command(tool.descriptor, JSONObject().put("mode", "preview").put("edits", edits).toString()),
            ExtendedToolTestSupport.context()
        )
        val changeSetHash = JSONObject(preview.dataJson!!).getJSONObject("data").getString("changeSetHash")

        port.onBeforeWrite = { path, _ ->
            if (path == "artifacts/b.txt") AgentFileResult.Failure("STORAGE_NO_SPACE", "Disk full.") else null
        }

        val result = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject()
                    .put("mode", "apply")
                    .put("expectedWorkspaceId", "workspace-1")
                    .put("expectedChangeSetHash", changeSetHash)
                    .put("edits", edits)
                    .toString()
            ),
            ExtendedToolTestSupport.context()
        )

        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertArrayEquals(origA, port.files.getValue("artifacts/a.txt"))
        assertArrayEquals(origB, port.files.getValue("artifacts/b.txt"))
        val data = JSONObject(result.dataJson!!).getJSONObject("data")
        assertEquals("PARTIAL", data.getString("batchStatus"))
        assertEquals(1, data.getInt("rolledBackCount"))
    }

    @Test
    fun `edit_batch x15 wrong expectedWorkspaceId is rejected before any read or write`() = runBlocking {
        val port = InMemoryCodingWorkspacePort()
        port.putText("artifacts/a.txt", "hello\n")
        val tool = WorkspaceEditBatchTool(port)
        val args = JSONObject()
            .put("mode", "apply")
            .put("expectedWorkspaceId", "other-workspace")
            .put("expectedChangeSetHash", "a".repeat(64))
            .put(
                "edits",
                JSONArray().put(
                    JSONObject()
                        .put("path", "artifacts/a.txt")
                        .put("expectedOldHash", port.sha256Of("artifacts/a.txt"))
                        .put("oldText", "hello")
                        .put("newText", "world")
                )
            )
            .toString()

        val result = tool.execute(ExtendedToolTestSupport.command(tool.descriptor, args), ExtendedToolTestSupport.context())
        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertEquals("WORKSPACE_MISMATCH", result.errorCode)
        assertEquals(0, port.readCalls)
        assertEquals(0, port.writeCalls)
    }

    @Test
    fun `edit_batch rollback restores original bytes via inline or backupPath and refuses diverged file`() = runBlocking {
        val port = InMemoryCodingWorkspacePort()
        val origA = "\uFEFFline 1\r\noldA\r\n".toByteArray(Charsets.UTF_8)
        val origB = "oldB\n".toByteArray(Charsets.UTF_8)
        port.putBytes("artifacts/a.txt", origA)
        port.putBytes("artifacts/b.txt", origB)
        port.putBytes("inputs/backup_b.txt", origB)
        val origHashA = port.sha256Of("artifacts/a.txt")
        val origHashB = port.sha256Of("artifacts/b.txt")

        val tool = WorkspaceEditBatchTool(port)
        val edits = JSONArray()
            .put(JSONObject().put("path", "artifacts/a.txt").put("expectedOldHash", origHashA).put("oldText", "oldA").put("newText", "newA"))
            .put(JSONObject().put("path", "artifacts/b.txt").put("expectedOldHash", origHashB).put("oldText", "oldB").put("newText", "newB"))
        val preview = tool.execute(
            ExtendedToolTestSupport.command(tool.descriptor, JSONObject().put("mode", "preview").put("edits", edits).toString()),
            ExtendedToolTestSupport.context()
        )
        val changeSetHash = JSONObject(preview.dataJson!!).getJSONObject("data").getString("changeSetHash")

        val applied = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject()
                    .put("mode", "apply")
                    .put("expectedWorkspaceId", "workspace-1")
                    .put("expectedChangeSetHash", changeSetHash)
                    .put("edits", edits)
                    .toString()
            ),
            ExtendedToolTestSupport.context()
        )
        assertEquals(AgentToolResultStatus.SUCCEEDED, applied.status)
        val appliedHashA = port.sha256Of("artifacts/a.txt")
        val appliedHashB = port.sha256Of("artifacts/b.txt")

        val rollbackArgs = JSONObject()
            .put("mode", "rollback")
            .put("expectedWorkspaceId", "workspace-1")
            .put("changeSetHash", changeSetHash)
            .put(
                "rollbackEntries",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("path", "artifacts/a.txt")
                            .put("expectedAppliedHash", appliedHashA)
                            .put("originalSha256", origHashA)
                            .put("originalContent", String(origA, Charsets.UTF_8))
                    )
                    .put(
                        JSONObject()
                            .put("path", "artifacts/b.txt")
                            .put("expectedAppliedHash", appliedHashB)
                            .put("originalSha256", origHashB)
                            .put("backupPath", "inputs/backup_b.txt")
                    )
            )
            .toString()

        // First: mutate file B after apply and verify rollback is refused with zero writes.
        val writesBeforeRefused = port.writeCalls
        port.putText("artifacts/b.txt", "user modified after apply\n")
        val refused = tool.execute(
            ExtendedToolTestSupport.command(tool.descriptor, rollbackArgs),
            ExtendedToolTestSupport.context()
        )
        assertEquals(AgentToolResultStatus.FAILED, refused.status)
        assertEquals("PRECONDITION_CHANGED", refused.errorCode)
        assertEquals(writesBeforeRefused, port.writeCalls)
        assertEquals("RECOVERY_REQUIRED", JSONObject(refused.dataJson!!).getJSONObject("data").getString("batchStatus"))
        assertEquals("user modified after apply\n", String(port.files.getValue("artifacts/b.txt"), Charsets.UTF_8))

        // Restore exact applied bytes for file B and verify rollback succeeds cleanly.
        port.putText("artifacts/b.txt", "newB\n")
        val rolledBack = tool.execute(
            ExtendedToolTestSupport.command(tool.descriptor, rollbackArgs),
            ExtendedToolTestSupport.context()
        )
        assertEquals(AgentToolResultStatus.SUCCEEDED, rolledBack.status)
        assertEquals("ROLLED_BACK", JSONObject(rolledBack.dataJson!!).getJSONObject("data").getString("batchStatus"))
        assertArrayEquals(origA, port.files.getValue("artifacts/a.txt"))
        assertArrayEquals(origB, port.files.getValue("artifacts/b.txt"))
    }

    @Test
    fun `edit_batch preview reports ambiguous candidate lines and rejects reserved versions path`() = runBlocking {
        val port = InMemoryCodingWorkspacePort()
        port.putText("artifacts/dup.txt", "alpha\nrepeat\nmid\nrepeat\n")
        val tool = WorkspaceEditBatchTool(port)

        val ambiguous = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject()
                    .put("mode", "preview")
                    .put(
                        "edits",
                        JSONArray().put(
                            JSONObject()
                                .put("path", "artifacts/dup.txt")
                                .put("expectedOldHash", port.sha256Of("artifacts/dup.txt"))
                                .put("oldText", "repeat")
                                .put("newText", "once")
                        )
                    )
                    .toString()
            ),
            ExtendedToolTestSupport.context()
        )
        assertEquals(AgentToolResultStatus.FAILED, ambiguous.status)
        val issues = JSONObject(ambiguous.dataJson!!).getJSONObject("data").getJSONArray("issues")
        assertEquals("OLD_TEXT_AMBIGUOUS", issues.getJSONObject(0).getString("code"))
        assertEquals("[2,4]", issues.getJSONObject(0).getJSONArray("candidateLineNumbers").toString())

        val reserved = tool.execute(
            ExtendedToolTestSupport.command(
                tool.descriptor,
                JSONObject()
                    .put("mode", "preview")
                    .put(
                        "edits",
                        JSONArray().put(
                            JSONObject()
                                .put("path", "artifacts/.versions/meta.json")
                                .put("expectedOldHash", "0".repeat(64))
                                .put("oldText", "a")
                                .put("newText", "b")
                        )
                    )
                    .toString()
            ),
            ExtendedToolTestSupport.context()
        )
        assertEquals(AgentToolResultStatus.FAILED, reserved.status)
        assertEquals("TOOL_INPUT_INVALID", reserved.errorCode)
        assertEquals(0, port.writeCalls)
    }

    // -------------------------------------------------------------------------
    // C03 / X14: AgentTerminalExecTool + WorkspaceCheckResultParser
    // -------------------------------------------------------------------------

    @Test
    fun `terminal_exec reports NO_TESTS_EXECUTED and canClaimTestsPassed false on exit 0 with zero tests`() = runBlocking {
        val cases = listOf(
            "> Task :app:testDebugUnitTest NO-SOURCE",
            "collected 0 items\n\nno tests ran in 0.01s",
            "test result: ok. 0 passed; 0 failed; 0 ignored; 0 measured; 0 filtered out"
        )
        for (stdout in cases) {
            val tool = AgentTerminalExecTool(FakeTerminalSandbox(AgentTerminalOutcome.Completed(0, stdout, "", false)))
            val result = tool.execute(
                ExtendedToolTestSupport.command(tool.descriptor, """{"command":"echo"}"""),
                ExtendedToolTestSupport.context()
            )
            assertEquals(AgentToolResultStatus.SUCCEEDED, result.status)
            val data = JSONObject(result.dataJson!!).getJSONObject("data")
            assertEquals("echo", data.getString("command"))
            assertEquals(0, data.getInt("exitCode"))
            assertEquals("NO_TESTS_EXECUTED", data.getString("checkStatus"))
            assertFalse(data.getBoolean("canClaimTestsPassed"))
            assertEquals(0, data.getInt("testsPassed"))
            assertNotNull(data.optString("checkReason"))
        }
    }

    @Test
    fun `terminal_exec reports PASSED for cargo pytest and gradle and FAILED for non-zero exit`() = runBlocking {
        val cargo = AgentTerminalExecTool(
            FakeTerminalSandbox(AgentTerminalOutcome.Completed(0, "test result: ok. 12 passed; 0 failed; 1 ignored", "", false))
        )
        val cargoData = JSONObject(
            cargo.execute(ExtendedToolTestSupport.command(cargo.descriptor, """{"command":"echo"}"""), ExtendedToolTestSupport.context()).dataJson!!
        ).getJSONObject("data")
        assertEquals("PASSED", cargoData.getString("checkStatus"))
        assertEquals(12, cargoData.getInt("testsPassed"))
        assertEquals(0, cargoData.getInt("testsFailed"))
        assertEquals(1, cargoData.getInt("testsSkipped"))
        assertTrue(cargoData.getBoolean("canClaimTestsPassed"))

        val pytest = AgentTerminalExecTool(
            FakeTerminalSandbox(AgentTerminalOutcome.Completed(0, "=== 7 passed, 2 skipped in 0.21s ===", "", false))
        )
        val pytestData = JSONObject(
            pytest.execute(ExtendedToolTestSupport.command(pytest.descriptor, """{"command":"echo"}"""), ExtendedToolTestSupport.context()).dataJson!!
        ).getJSONObject("data")
        assertEquals("PASSED", pytestData.getString("checkStatus"))
        assertEquals(7, pytestData.getInt("testsPassed"))
        assertEquals(2, pytestData.getInt("testsSkipped"))
        assertTrue(pytestData.getBoolean("canClaimTestsPassed"))

        val gradle = AgentTerminalExecTool(
            FakeTerminalSandbox(AgentTerminalOutcome.Completed(0, "10 tests completed, 0 failed, 2 skipped", "", false))
        )
        val gradleData = JSONObject(
            gradle.execute(ExtendedToolTestSupport.command(gradle.descriptor, """{"command":"echo"}"""), ExtendedToolTestSupport.context()).dataJson!!
        ).getJSONObject("data")
        assertEquals("PASSED", gradleData.getString("checkStatus"))
        assertEquals(8, gradleData.getInt("testsPassed"))
        assertEquals(2, gradleData.getInt("testsSkipped"))
        assertTrue(gradleData.getBoolean("canClaimTestsPassed"))

        val failed = AgentTerminalExecTool(
            FakeTerminalSandbox(AgentTerminalOutcome.Completed(1, "", "boom", false))
        )
        val failedData = JSONObject(
            failed.execute(ExtendedToolTestSupport.command(failed.descriptor, """{"command":"echo"}"""), ExtendedToolTestSupport.context()).dataJson!!
        ).getJSONObject("data")
        assertEquals(1, failedData.getInt("exitCode"))
        assertEquals("FAILED", failedData.getString("checkStatus"))
        assertFalse(failedData.getBoolean("canClaimTestsPassed"))
        assertEquals("boom", failedData.getString("stderr"))
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun fileOutcomesByPath(array: JSONArray): Map<String, JSONObject> {
        val map = LinkedHashMap<String, JSONObject>()
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            map[obj.getString("relativePath")] = obj
        }
        return map
    }

    private class InMemoryCodingWorkspacePort : AgentWorkspaceFilePort {
        val files = LinkedHashMap<String, ByteArray>()
        val readPaths = ArrayList<String>()
        var readCalls: Int = 0
            private set
        var writeCalls: Int = 0
            private set
        var onBeforeWrite: ((logicalPath: String, writeIndex: Int) -> AgentFileResult.Failure?)? = null
        private var artifactSeq = 0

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
            readCalls++
            readPaths.add(path)
            val bytes = files[path] ?: return AgentFileResult.Failure("NOT_FOUND", "File is not present.")
            val text = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (_: CharacterCodingException) {
                return AgentFileResult.Failure("TOOL_INPUT_INVALID", "File content is not valid UTF-8 text.")
            }
            val boundaries = LinkedHashMap<Long, Int>()
            var b = 0L
            var c = 0
            while (true) {
                boundaries[b] = c
                if (c >= text.length) break
                val cp = text.codePointAt(c)
                b += when {
                    cp < 0x80 -> 1
                    cp < 0x800 -> 2
                    cp < 0x10000 -> 3
                    else -> 4
                }
                c += Character.charCount(cp)
            }
            val startChar = boundaries[offsetBytes]
                ?: return AgentFileResult.Failure("TOOL_INPUT_INVALID", "Read offset is not on a UTF-8 boundary.")
            val endByte = offsetBytes + limitBytes
            val endChar = boundaries.entries.filter { it.key in offsetBytes..endByte }.maxByOrNull { it.key }!!.value
            val slice = text.substring(startChar, endChar)
            val nextOffset = offsetBytes + slice.toByteArray(Charsets.UTF_8).size
            return AgentFileResult.Ok(
                AgentReadResult(
                    content = slice,
                    offsetBytes = offsetBytes,
                    nextOffsetBytes = nextOffset,
                    eof = endChar == text.length,
                    totalBytes = bytes.size.toLong(),
                    sha256 = WorkspaceEditBatchSupport.sha256Hex(bytes)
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
        ): AgentFileResult<AgentWriteResult> {
            writeCalls++
            onBeforeWrite?.invoke(logicalPath, writeCalls)?.let { return it }
            if (!logicalPath.startsWith("artifacts/")) {
                return AgentFileResult.Failure("TOOL_INPUT_INVALID", "Writes are restricted to artifacts/.")
            }
            val bytes = content.toByteArray(Charsets.UTF_8)
            val existing = files[logicalPath]
            if (expectedOldHash == null) {
                if (existing != null) {
                    return AgentFileResult.Failure("STORAGE_PRECONDITION_CHANGED", "Path already exists.")
                }
            } else {
                if (existing == null || WorkspaceEditBatchSupport.sha256Hex(existing) != expectedOldHash) {
                    return AgentFileResult.Failure("STORAGE_PRECONDITION_CHANGED", "File changed since expected hash.")
                }
            }
            files[logicalPath] = bytes
            artifactSeq++
            return AgentFileResult.Ok(
                AgentWriteResult(
                    artifactId = "artifact-$artifactSeq",
                    logicalPath = logicalPath,
                    sizeBytes = bytes.size.toLong(),
                    sha256 = WorkspaceEditBatchSupport.sha256Hex(bytes)
                )
            )
        }
    }
}
