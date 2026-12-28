package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentFileResult
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.AgentWorkspaceFilePort
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.mca.agent.security.AgentArgValue
import com.muyuchat.mca.agent.security.AgentLogicalPaths
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/**
 * `workspace.edit_batch`: validated multi-file edit workflow over [AgentWorkspaceFilePort] (C02).
 *
 * Uses only [filePort] (UTF-8 text with optimistic `expectedOldHash` compare-and-swap; no raw host
 * filesystem access). Enforces:
 * - `mode="preview"`: read-only validation, deterministic `changeSetHash`, line-level diff summary,
 *   and encoding profiles; zero writes.
 * - `mode="apply"`: requires `expectedChangeSetHash` and `expectedWorkspaceId` matching the active
 *   workspace binding (X15) before any read/write, re-validates every file byte-exact before writing
 *   sequentially in sorted path order, stages original snapshots in memory, and rolls back
 *   already-written files ONLY when their current hash matches the written hash (never overwriting
 *   concurrent user edits, X13), returning explicit `PARTIAL` / `RECOVERY_REQUIRED` status and
 *   per-file [EditRecoveryState].
 * - `mode="rollback"`: restores original content (inline `originalContent` or `backupPath` read via
 *   [filePort]) verified against `originalSha256`, strictly refusing rollback if any target file's
 *   current hash differs from `expectedAppliedHash`.
 */
class WorkspaceEditBatchTool(private val filePort: AgentWorkspaceFilePort) : AgentToolExecutor {
    override val descriptor: AgentToolDescriptor = DESCRIPTOR

    override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult =
        runBuiltInTool(command, descriptor, context, requiresReadGrant = true) {
            val fields = AgentToolArguments.parse(command)
            AgentToolArguments.rejectUnknown(fields, ALLOWED_FIELDS)

            val mode = AgentToolArguments.requiredText(fields, FIELD_MODE, 16)
            when (mode) {
                MODE_PREVIEW -> executePreview(command, context, fields)
                MODE_APPLY -> executeApply(command, context, fields)
                MODE_ROLLBACK -> executeRollback(command, context, fields)
                else -> throw AgentToolInputException("mode must be one of: preview, apply, rollback.")
            }
        }

    private suspend fun executePreview(
        command: FrozenToolCommand,
        context: AgentToolContext,
        fields: Map<String, AgentArgValue>
    ): AgentToolResult {
        rejectModeForbiddenFields(fields, MODE_PREVIEW, setOf(FIELD_EXPECTED_CHANGE_SET_HASH, FIELD_CHANGE_SET_HASH, FIELD_ROLLBACK_ENTRIES))
        validateOptionalWorkspaceBinding(command, fields, context)?.let { return it }

        val rawEdits = parseEditInputs(fields)
        val loaded = loadAllTargets(context, rawEdits.map { it.relativePath }.distinct())
        if (loaded is TargetLoadOutcome.Failure) {
            return structuredFailure(command, loaded.errorCode, loaded.message, loaded.data)
        }
        val currentFiles = (loaded as TargetLoadOutcome.Loaded).bytesByPath
        val proposals = buildProposals(rawEdits, currentFiles)
        val validation = WorkspaceEditBatchSupport.validateBatch(
            proposals = proposals,
            currentFiles = currentFiles,
            maxFilesPerBatch = MAX_FILES_PER_BATCH,
            maxFileBytes = AgentTextWriteSupport.MAX_CONTENT_BYTES,
            allowedRoots = ALLOWED_WRITE_ROOTS
        )
        if (!validation.isValid) {
            return validationFailureResult(command, context, MODE_PREVIEW, validation)
        }

        var anyDiffTruncated = false
        val filesJson = JSONArray()
        for (edit in validation.validatedEdits) {
            val (diff, truncated) = buildDiffSummary(edit.proposal.oldText, edit.proposal.newText, edit.matchedLineStart, edit.matchedLineEnd)
            if (truncated) anyDiffTruncated = true
            filesJson.put(
                JSONObject()
                    .put("relativePath", edit.proposal.relativePath)
                    .put("expectedOldHash", edit.proposal.expectedOldHash)
                    .put("expectedNewHash", edit.proposal.expectedNewHash)
                    .put("lineStart", edit.proposal.lineStart)
                    .put("lineEnd", edit.proposal.lineEnd)
                    .put("matchedLineStart", edit.matchedLineStart)
                    .put("matchedLineEnd", edit.matchedLineEnd)
                    .put("oldProfile", profileJson(edit.oldProfile))
                    .put("newProfile", profileJson(edit.newProfile))
                    .put("diffSummary", diff)
                    .put("diffTruncated", truncated)
            )
        }
        val data = JSONObject()
            .put("mode", MODE_PREVIEW)
            .put("workspaceId", context.workspaceId)
            .put("batchStatus", validation.recommendedStatus.name)
            .put("valid", true)
            .put("changeSetHash", validation.changeSetHash)
            .put("fileCount", validation.validatedEdits.size)
            .put("files", filesJson)
        return AgentToolResults.success(
            command = command,
            descriptor = descriptor,
            summary = "Previewed ${validation.validatedEdits.size} edit(s); changeSetHash=${validation.changeSetHash?.take(12)}.",
            data = data,
            truncated = anyDiffTruncated,
            shrink = previewShrink
        )
    }

    private suspend fun executeApply(
        command: FrozenToolCommand,
        context: AgentToolContext,
        fields: Map<String, AgentArgValue>
    ): AgentToolResult {
        rejectModeForbiddenFields(fields, MODE_APPLY, setOf(FIELD_CHANGE_SET_HASH, FIELD_ROLLBACK_ENTRIES))

        // X15: validate workspace binding BEFORE any filePort read or write.
        val expectedWorkspaceId = AgentToolArguments.requiredText(fields, FIELD_EXPECTED_WORKSPACE_ID, MAX_WORKSPACE_ID_CHARS)
        if (!WorkspaceCheckResultParser.validateWorkspaceBinding(expectedWorkspaceId, context.workspaceId)) {
            return workspaceMismatchFailure(command, context, MODE_APPLY, expectedWorkspaceId)
        }
        val expectedChangeSetHash = requiredSha256(fields, FIELD_EXPECTED_CHANGE_SET_HASH)
        val rawEdits = parseEditInputs(fields)

        val loaded = loadAllTargets(context, rawEdits.map { it.relativePath }.distinct())
        if (loaded is TargetLoadOutcome.Failure) {
            return structuredFailure(command, loaded.errorCode, loaded.message, loaded.data)
        }
        val currentFiles = (loaded as TargetLoadOutcome.Loaded).bytesByPath
        val proposals = buildProposals(rawEdits, currentFiles)
        val validation = WorkspaceEditBatchSupport.validateBatch(
            proposals = proposals,
            currentFiles = currentFiles,
            maxFilesPerBatch = MAX_FILES_PER_BATCH,
            maxFileBytes = AgentTextWriteSupport.MAX_CONTENT_BYTES,
            allowedRoots = ALLOWED_WRITE_ROOTS
        )
        if (!validation.isValid) {
            return validationFailureResult(command, context, MODE_APPLY, validation)
        }
        if (validation.changeSetHash != expectedChangeSetHash) {
            val data = JSONObject()
                .put("mode", MODE_APPLY)
                .put("workspaceId", context.workspaceId)
                .put("batchStatus", EditBatchStatus.STALE.name)
                .put("expectedChangeSetHash", expectedChangeSetHash)
                .put("actualChangeSetHash", validation.changeSetHash)
                .put("valid", false)
            return structuredFailure(
                command = command,
                errorCode = ERROR_PRECONDITION_CHANGED,
                summary = "The validated edit batch does not match expectedChangeSetHash; re-preview before applying.",
                data = data
            )
        }

        // Stage byte-exact original snapshots in memory before writing a single file.
        val staged = validation.validatedEdits.map { edit ->
            val originalBytes = currentFiles.getValue(edit.proposal.relativePath)
            val originalText = WorkspaceEditBatchSupport.decodeStrictUtf8(originalBytes)
                ?: return structuredFailure(
                    command,
                    "TOOL_INPUT_INVALID",
                    "Target file ${edit.proposal.relativePath} is not valid UTF-8.",
                    JSONObject().put("mode", MODE_APPLY).put("batchStatus", EditBatchStatus.REJECTED.name)
                )
            val updatedText = WorkspaceEditBatchSupport.decodeStrictUtf8(edit.updatedBytes)
                ?: return structuredFailure(
                    command,
                    "TOOL_INPUT_INVALID",
                    "Edited content for ${edit.proposal.relativePath} is not valid UTF-8.",
                    JSONObject().put("mode", MODE_APPLY).put("batchStatus", EditBatchStatus.REJECTED.name)
                )
            StagedEdit(
                path = edit.proposal.relativePath,
                originalText = originalText,
                originalHash = edit.proposal.expectedOldHash,
                updatedText = updatedText,
                appliedHash = edit.proposal.expectedNewHash,
                oldProfile = edit.oldProfile,
                newProfile = edit.newProfile
            )
        }

        val outcomes = LinkedHashMap<String, FileOutcome>(staged.size)
        staged.forEach { edit ->
            outcomes[edit.path] = FileOutcome(
                relativePath = edit.path,
                recoveryState = EditRecoveryState.UNAPPLIED,
                rolledBack = false,
                originalSha256 = edit.originalHash,
                expectedAppliedSha256 = edit.appliedHash,
                observedSha256 = edit.originalHash,
                artifactId = null,
                sizeBytes = null,
                message = "pending"
            )
        }

        val appliedSoFar = ArrayList<StagedEdit>(staged.size)
        for (edit in staged) {
            when (
                val outcome = writeWithCasCheck(
                    command = command,
                    context = context,
                    path = edit.path,
                    content = edit.updatedText,
                    expectedOldHash = edit.originalHash,
                    expectedNewHash = edit.appliedHash,
                    originalHash = edit.originalHash,
                    appliedHash = edit.appliedHash,
                    failPrefix = "write"
                )
            ) {
                is CasWriteOutcome.Verified -> {
                    appliedSoFar.add(edit)
                    outcomes[edit.path] = outcomes.getValue(edit.path).copy(
                        recoveryState = EditRecoveryState.APPLIED,
                        observedSha256 = outcome.sha256,
                        artifactId = outcome.artifactId,
                        sizeBytes = outcome.sizeBytes,
                        message = "applied"
                    )
                }
                is CasWriteOutcome.Failed -> {
                    outcomes[edit.path] = outcomes.getValue(edit.path).copy(
                        recoveryState = outcome.recoveryState,
                        observedSha256 = outcome.observedSha256,
                        artifactId = outcome.artifactId,
                        sizeBytes = outcome.sizeBytes,
                        message = outcome.tag
                    )
                    val rolledBackCount = rollbackApplied(command, context, appliedSoFar.asReversed(), outcomes)
                    return buildMidBatchFailure(
                        command = command,
                        context = context,
                        changeSetHash = expectedChangeSetHash,
                        failureCode = outcome.errorCode,
                        failureMessage = outcome.message,
                        failurePossibleSideEffects = outcome.possibleSideEffects,
                        hadPriorWrites = appliedSoFar.isNotEmpty() || outcome.recoveryState == EditRecoveryState.APPLIED,
                        rolledBackCount = rolledBackCount,
                        outcomes = outcomes
                    )
                }
            }
        }

        val filesJson = JSONArray()
        val artifactIds = ArrayList<String>(staged.size)
        staged.forEach { edit ->
            val outcome = outcomes.getValue(edit.path)
            outcome.artifactId?.let { artifactIds.add(it) }
            filesJson.put(
                outcome.toJson()
                    .put("oldProfile", profileJson(edit.oldProfile))
                    .put("newProfile", profileJson(edit.newProfile))
            )
        }
        val data = JSONObject()
            .put("mode", MODE_APPLY)
            .put("workspaceId", context.workspaceId)
            .put("batchStatus", EditBatchStatus.APPLIED.name)
            .put("changeSetHash", expectedChangeSetHash)
            .put("fileCount", staged.size)
            .put("files", filesJson)
        return AgentToolResults.success(
            command = command,
            descriptor = descriptor,
            summary = "Applied ${staged.size} file edit(s); changeSetHash=${expectedChangeSetHash.take(12)}.",
            data = data,
            artifactIds = artifactIds.distinct()
        )
    }

    private suspend fun executeRollback(
        command: FrozenToolCommand,
        context: AgentToolContext,
        fields: Map<String, AgentArgValue>
    ): AgentToolResult {
        rejectModeForbiddenFields(fields, MODE_ROLLBACK, setOf(FIELD_EDITS, FIELD_EXPECTED_CHANGE_SET_HASH))
        validateOptionalWorkspaceBinding(command, fields, context)?.let { return it }

        val changeSetHash = requiredSha256(fields, FIELD_CHANGE_SET_HASH)
        val entries = parseRollbackInputs(fields).sortedBy { it.relativePath }
        val seen = HashSet<String>(entries.size)
        for (entry in entries) {
            if (!seen.add(entry.relativePath)) {
                throw AgentToolInputException("Duplicate rollback entry for '${entry.relativePath}'.")
            }
        }

        // Phase 1: resolve original backups and verify EVERY target file BEFORE writing anything.
        val resolved = ArrayList<ResolvedRollback>(entries.size)
        val outcomes = LinkedHashMap<String, FileOutcome>(entries.size)
        var anyRefused = false

        for (entry in entries) {
            val originalText = when (val loaded = resolveOriginalBackup(context, entry)) {
                is BackupLoadOutcome.Ok -> loaded.text
                is BackupLoadOutcome.Failure -> {
                    return structuredFailure(
                        command = command,
                        errorCode = loaded.errorCode,
                        summary = loaded.message,
                        data = JSONObject()
                            .put("mode", MODE_ROLLBACK)
                            .put("workspaceId", context.workspaceId)
                            .put("changeSetHash", changeSetHash)
                            .put("batchStatus", EditBatchStatus.REJECTED.name)
                            .put("relativePath", entry.relativePath)
                    )
                }
            }
            val currentHash = loadHashOnly(context, entry.relativePath)
            val guard = WorkspaceEditBatchSupport.rollbackGuard(currentHash, entry.expectedAppliedHash)
            val state = WorkspaceEditBatchSupport.classifyRecoveryState(currentHash, entry.originalSha256, entry.expectedAppliedHash)
            if (!guard.allowed) anyRefused = true
            outcomes[entry.relativePath] = FileOutcome(
                relativePath = entry.relativePath,
                recoveryState = state,
                rolledBack = false,
                originalSha256 = entry.originalSha256,
                expectedAppliedSha256 = entry.expectedAppliedHash,
                observedSha256 = currentHash,
                artifactId = null,
                sizeBytes = null,
                message = guard.reason
            )
            resolved.add(ResolvedRollback(entry, originalText))
        }

        if (anyRefused) {
            val data = JSONObject()
                .put("mode", MODE_ROLLBACK)
                .put("workspaceId", context.workspaceId)
                .put("changeSetHash", changeSetHash)
                .put("batchStatus", EditBatchStatus.RECOVERY_REQUIRED.name)
                .put("rolledBackCount", 0)
                .put("files", outcomesJson(outcomes))
            return structuredFailure(
                command = command,
                errorCode = ERROR_PRECONDITION_CHANGED,
                summary = "Rollback refused because one or more target files diverged from expectedAppliedHash.",
                data = data,
                possibleSideEffects = false
            )
        }

        // Phase 2: restore sequentially in sorted path order with optimistic CAS.
        val restoredIds = ArrayList<String>(resolved.size)
        var rolledBackCount = 0
        for (item in resolved) {
            val e = item.entry
            when (
                val outcome = writeWithCasCheck(
                    command = command,
                    context = context,
                    path = e.relativePath,
                    content = item.originalText,
                    expectedOldHash = e.expectedAppliedHash,
                    expectedNewHash = e.originalSha256,
                    originalHash = e.originalSha256,
                    appliedHash = e.expectedAppliedHash,
                    failPrefix = "rollback"
                )
            ) {
                is CasWriteOutcome.Verified -> {
                    rolledBackCount++
                    restoredIds.add(outcome.artifactId)
                    outcomes[e.relativePath] = outcomes.getValue(e.relativePath).copy(
                        recoveryState = EditRecoveryState.UNAPPLIED,
                        rolledBack = true,
                        observedSha256 = outcome.sha256,
                        artifactId = outcome.artifactId,
                        sizeBytes = outcome.sizeBytes,
                        message = "rolled_back"
                    )
                }
                is CasWriteOutcome.Failed -> {
                    outcomes[e.relativePath] = outcomes.getValue(e.relativePath).copy(
                        recoveryState = outcome.recoveryState,
                        observedSha256 = outcome.observedSha256,
                        artifactId = outcome.artifactId,
                        sizeBytes = outcome.sizeBytes,
                        message = outcome.tag
                    )
                    val data = JSONObject()
                        .put("mode", MODE_ROLLBACK)
                        .put("workspaceId", context.workspaceId)
                        .put("changeSetHash", changeSetHash)
                        .put("batchStatus", EditBatchStatus.RECOVERY_REQUIRED.name)
                        .put("rolledBackCount", rolledBackCount)
                        .put("files", outcomesJson(outcomes))
                    return structuredFailure(
                        command = command,
                        errorCode = outcome.errorCode,
                        summary = "${outcome.message} Recovery required.",
                        data = data,
                        possibleSideEffects = true,
                        artifactIds = restoredIds.distinct()
                    )
                }
            }
        }

        val data = JSONObject()
            .put("mode", MODE_ROLLBACK)
            .put("workspaceId", context.workspaceId)
            .put("changeSetHash", changeSetHash)
            .put("batchStatus", ROLLBACK_COMPLETE_STATUS)
            .put("rolledBackCount", rolledBackCount)
            .put("files", outcomesJson(outcomes))
        return AgentToolResults.success(
            command = command,
            descriptor = descriptor,
            summary = "Rolled back $rolledBackCount file(s) for changeSetHash=${changeSetHash.take(12)}.",
            data = data,
            artifactIds = restoredIds.distinct()
        )
    }

    private suspend fun rollbackApplied(
        command: FrozenToolCommand,
        context: AgentToolContext,
        appliedReversed: List<StagedEdit>,
        outcomes: LinkedHashMap<String, FileOutcome>
    ): Int {
        var rolledBack = 0
        for (prev in appliedReversed) {
            val currentHash = loadHashOnly(context, prev.path)
            val guard = WorkspaceEditBatchSupport.rollbackGuard(currentHash, prev.appliedHash)
            if (!guard.allowed) {
                val state = WorkspaceEditBatchSupport.classifyRecoveryState(currentHash, prev.originalHash, prev.appliedHash)
                outcomes[prev.path] = outcomes.getValue(prev.path).copy(
                    recoveryState = state,
                    rolledBack = false,
                    observedSha256 = currentHash,
                    message = "rollback_refused:${guard.reason}"
                )
                continue
            }
            when (
                val outcome = writeWithCasCheck(
                    command = command,
                    context = context,
                    path = prev.path,
                    content = prev.originalText,
                    expectedOldHash = prev.appliedHash,
                    expectedNewHash = prev.originalHash,
                    originalHash = prev.originalHash,
                    appliedHash = prev.appliedHash,
                    failPrefix = "rollback"
                )
            ) {
                is CasWriteOutcome.Verified -> {
                    rolledBack++
                    outcomes[prev.path] = outcomes.getValue(prev.path).copy(
                        recoveryState = EditRecoveryState.UNAPPLIED,
                        rolledBack = true,
                        observedSha256 = outcome.sha256,
                        artifactId = outcome.artifactId,
                        sizeBytes = outcome.sizeBytes,
                        message = "rolled_back"
                    )
                }
                is CasWriteOutcome.Failed -> {
                    outcomes[prev.path] = outcomes.getValue(prev.path).copy(
                        recoveryState = outcome.recoveryState,
                        rolledBack = false,
                        observedSha256 = outcome.observedSha256,
                        artifactId = outcome.artifactId,
                        sizeBytes = outcome.sizeBytes,
                        message = outcome.tag
                    )
                }
            }
        }
        return rolledBack
    }

    private suspend fun writeWithCasCheck(
        command: FrozenToolCommand,
        context: AgentToolContext,
        path: String,
        content: String,
        expectedOldHash: String,
        expectedNewHash: String,
        originalHash: String,
        appliedHash: String,
        failPrefix: String
    ): CasWriteOutcome {
        val written = filePort.writeArtifact(
            workspaceId = context.workspaceId,
            taskId = context.taskId,
            invocationId = command.invocationId,
            logicalPath = path,
            content = content,
            expectedOldHash = expectedOldHash,
            policyVersion = command.policyVersion
        )
        return when (written) {
            is AgentFileResult.Ok -> {
                val value = written.value
                if (value.sha256 == expectedNewHash) {
                    CasWriteOutcome.Verified(value.artifactId, value.sizeBytes, value.sha256)
                } else {
                    val observed = loadHashOnly(context, path) ?: value.sha256
                    CasWriteOutcome.Failed(
                        errorCode = ERROR_PRECONDITION_CHANGED,
                        message = "Post-write SHA-256 mismatch on $path.",
                        recoveryState = WorkspaceEditBatchSupport.classifyRecoveryState(observed, originalHash, appliedHash),
                        observedSha256 = observed,
                        artifactId = value.artifactId,
                        sizeBytes = value.sizeBytes,
                        possibleSideEffects = true,
                        tag = "${failPrefix}_hash_mismatch"
                    )
                }
            }
            is AgentFileResult.Failure -> {
                val observed = loadHashOnly(context, path)
                val code = AgentToolResults.toolErrorCode(written.errorCode)
                CasWriteOutcome.Failed(
                    errorCode = code,
                    message = written.safeMessage.ifBlank { "Write failed for $path." },
                    recoveryState = WorkspaceEditBatchSupport.classifyRecoveryState(observed, originalHash, appliedHash),
                    observedSha256 = observed,
                    artifactId = null,
                    sizeBytes = null,
                    possibleSideEffects = written.possibleSideEffects,
                    tag = "${failPrefix}_failed:$code"
                )
            }
        }
    }

    private sealed interface CasWriteOutcome {
        data class Verified(val artifactId: String, val sizeBytes: Long, val sha256: String) : CasWriteOutcome
        data class Failed(
            val errorCode: String,
            val message: String,
            val recoveryState: EditRecoveryState,
            val observedSha256: String?,
            val artifactId: String?,
            val sizeBytes: Long?,
            val possibleSideEffects: Boolean,
            val tag: String
        ) : CasWriteOutcome
    }

    private fun buildMidBatchFailure(
        command: FrozenToolCommand,
        context: AgentToolContext,
        changeSetHash: String,
        failureCode: String,
        failureMessage: String,
        failurePossibleSideEffects: Boolean,
        hadPriorWrites: Boolean,
        rolledBackCount: Int,
        outcomes: LinkedHashMap<String, FileOutcome>
    ): AgentToolResult {
        val anyConflict = outcomes.values.any { it.recoveryState == EditRecoveryState.USER_CONFLICT }
        val anyStillApplied = outcomes.values.any { it.recoveryState == EditRecoveryState.APPLIED }
        val status = when {
            anyConflict || anyStillApplied -> EditBatchStatus.RECOVERY_REQUIRED
            hadPriorWrites -> EditBatchStatus.PARTIAL
            else -> EditBatchStatus.STALE
        }
        val errorCode = if (anyConflict) ERROR_PRECONDITION_CHANGED else failureCode
        val survivingIds = outcomes.values
            .filter { it.recoveryState == EditRecoveryState.APPLIED }
            .mapNotNull { it.artifactId }
            .distinct()
        val data = JSONObject()
            .put("mode", MODE_APPLY)
            .put("workspaceId", context.workspaceId)
            .put("changeSetHash", changeSetHash)
            .put("batchStatus", status.name)
            .put("rolledBackCount", rolledBackCount)
            .put("files", outcomesJson(outcomes))
        return structuredFailure(
            command = command,
            errorCode = errorCode,
            summary = "$failureMessage Batch status: ${status.name}.",
            data = data,
            possibleSideEffects = anyStillApplied || failurePossibleSideEffects,
            artifactIds = survivingIds
        )
    }

    private fun buildProposals(
        rawEdits: List<RawEditInput>,
        currentFiles: Map<String, ByteArray>
    ): List<FileEditProposal> = rawEdits.map { edit ->
        val bytes = currentFiles[edit.relativePath]
        val exact = if (bytes != null) {
            WorkspaceEditBatchSupport.buildExactProposal(edit.relativePath, bytes, edit.oldText, edit.newText)
        } else {
            null
        }
        val fallbackEnd = bytes?.let { WorkspaceEditBatchSupport.decodeStrictUtf8(it) }
            ?.let { max(1, WorkspaceEditBatchSupport.countLogicalLines(it)) }
            ?: 1
        FileEditProposal(
            relativePath = edit.relativePath,
            expectedOldHash = edit.expectedOldHash,
            oldText = edit.oldText,
            newText = edit.newText,
            expectedNewHash = edit.expectedNewHash ?: exact?.expectedNewHash ?: PLACEHOLDER_HASH,
            lineStart = edit.lineStart ?: exact?.lineStart ?: 1,
            lineEnd = edit.lineEnd ?: exact?.lineEnd ?: fallbackEnd
        )
    }

    private suspend fun loadAllTargets(
        context: AgentToolContext,
        paths: List<String>
    ): TargetLoadOutcome {
        val result = LinkedHashMap<String, ByteArray>(paths.size)
        for (path in paths.sorted()) {
            when (val loaded = loadExactFile(context, path)) {
                is ExactLoad.Loaded -> result[path] = loaded.bytes
                ExactLoad.Missing -> Unit
                is ExactLoad.Rejected -> return TargetLoadOutcome.Failure(
                    loaded.errorCode,
                    loaded.message,
                    JSONObject().put("relativePath", path).put("batchStatus", EditBatchStatus.REJECTED.name)
                )
            }
        }
        return TargetLoadOutcome.Loaded(result)
    }

    private suspend fun resolveOriginalBackup(
        context: AgentToolContext,
        entry: RawRollbackInput
    ): BackupLoadOutcome {
        val text = if (entry.originalContent != null) {
            if (!WorkspaceEditBatchSupport.isValidUtf16(entry.originalContent)) {
                return BackupLoadOutcome.Failure("TOOL_INPUT_INVALID", "originalContent for ${entry.relativePath} contains invalid Unicode.")
            }
            entry.originalContent
        } else {
            val backupPath = entry.backupPath
                ?: return BackupLoadOutcome.Failure("TOOL_INPUT_INVALID", "Rollback entry for ${entry.relativePath} requires originalContent or backupPath.")
            when (val loaded = loadExactFile(context, backupPath)) {
                is ExactLoad.Loaded -> WorkspaceEditBatchSupport.decodeStrictUtf8(loaded.bytes)
                    ?: return BackupLoadOutcome.Failure("TOOL_INPUT_INVALID", "Backup file '$backupPath' is not valid UTF-8.")
                ExactLoad.Missing -> return BackupLoadOutcome.Failure("TOOL_INPUT_INVALID", "Backup file '$backupPath' was not found.")
                is ExactLoad.Rejected -> return BackupLoadOutcome.Failure(loaded.errorCode, loaded.message)
            }
        }
        val bytes = WorkspaceEditBatchSupport.encodeUtf8Exact(text)
            ?: return BackupLoadOutcome.Failure("TOOL_INPUT_INVALID", "Backup text for ${entry.relativePath} contains invalid Unicode.")
        if (bytes.size > AgentTextWriteSupport.MAX_CONTENT_BYTES) {
            return BackupLoadOutcome.Failure("TOOL_FILE_TOO_LARGE", "Backup text for ${entry.relativePath} exceeds the 32 KiB write budget.")
        }
        if (WorkspaceEditBatchSupport.sha256Hex(bytes) != entry.originalSha256) {
            return BackupLoadOutcome.Failure(ERROR_PRECONDITION_CHANGED, "Backup content for ${entry.relativePath} does not match originalSha256.")
        }
        return BackupLoadOutcome.Ok(text)
    }

    private suspend fun loadHashOnly(context: AgentToolContext, path: String): String? =
        when (
            val first = filePort.readText(
                workspaceId = context.workspaceId,
                taskId = context.taskId,
                path = path,
                offsetBytes = 0L,
                limitBytes = AgentTextWriteSupport.EDIT_READ_WINDOW_BYTES
            )
        ) {
            is AgentFileResult.Ok -> first.value.sha256.takeIf(WorkspaceEditBatchSupport::isSha256Hex)
            is AgentFileResult.Failure -> null
        }

    private suspend fun loadExactFile(context: AgentToolContext, path: String): ExactLoad {
        val builder = StringBuilder()
        var offset = 0L
        var sha256: String? = null
        repeat(MAX_READ_WINDOWS) {
            when (
                val window = filePort.readText(
                    workspaceId = context.workspaceId,
                    taskId = context.taskId,
                    path = path,
                    offsetBytes = offset,
                    limitBytes = AgentTextWriteSupport.EDIT_READ_WINDOW_BYTES
                )
            ) {
                is AgentFileResult.Failure -> {
                    val missing = window.errorCode == "NOT_FOUND" ||
                        window.errorCode == "TOOL_NOT_FOUND" ||
                        window.safeMessage.contains("not present", ignoreCase = true) ||
                        window.safeMessage.contains("not found", ignoreCase = true)
                    return if (missing) {
                        ExactLoad.Missing
                    } else {
                        ExactLoad.Rejected(
                            AgentToolResults.toolErrorCode(window.errorCode),
                            window.safeMessage.ifBlank { "The file '$path' could not be read." }
                        )
                    }
                }
                is AgentFileResult.Ok -> {
                    val value = window.value
                    if (value.offsetBytes != offset) {
                        return ExactLoad.Rejected("INTERNAL_INVARIANT", "The file port returned an inconsistent read window.")
                    }
                    if (sha256 != null && value.sha256 != sha256) {
                        return ExactLoad.Rejected(ERROR_PRECONDITION_CHANGED, "The file '$path' changed while it was being read.")
                    }
                    sha256 = value.sha256
                    builder.append(value.content)
                    offset = value.nextOffsetBytes
                    if (value.eof) {
                        if (offset > AgentTextWriteSupport.MAX_EDIT_FILE_BYTES) {
                            return ExactLoad.Rejected("TOOL_FILE_TOO_LARGE", "The file '$path' exceeds the 32 KiB edit budget.")
                        }
                        val bytes = WorkspaceEditBatchSupport.encodeUtf8Exact(builder.toString())
                            ?: return ExactLoad.Rejected("TOOL_INPUT_INVALID", "The file '$path' contains invalid Unicode.")
                        if (WorkspaceEditBatchSupport.sha256Hex(bytes) != value.sha256) {
                            return ExactLoad.Rejected("TOOL_INPUT_INVALID", "File port did not preserve byte-exact UTF-8 for '$path'.")
                        }
                        return ExactLoad.Loaded(bytes, value.sha256)
                    }
                    if (offset >= AgentTextWriteSupport.MAX_EDIT_FILE_BYTES) {
                        return ExactLoad.Rejected("TOOL_FILE_TOO_LARGE", "The file '$path' exceeds the 32 KiB edit budget.")
                    }
                }
            }
        }
        return ExactLoad.Rejected("TOOL_FILE_TOO_LARGE", "The file '$path' needs more read windows than the edit budget allows.")
    }

    private fun parseEditInputs(fields: Map<String, AgentArgValue>): List<RawEditInput> {
        val array = fields[FIELD_EDITS] as? AgentArgValue.ListValue
            ?: throw AgentToolInputException("Tool argument 'edits' is required and must be an array.")
        if (array.items.isEmpty() || array.items.size > MAX_FILES_PER_BATCH) {
            throw AgentToolInputException("Tool argument 'edits' must contain 1..$MAX_FILES_PER_BATCH items.")
        }
        return array.items.map { item ->
            val obj = item as? AgentArgValue.ObjValue
                ?: throw AgentToolInputException("Each edit entry must be a JSON object.")
            val entry = obj.fields
            AgentToolArguments.rejectUnknown(entry, ALLOWED_EDIT_ITEM_FIELDS)
            val path = validateArtifactWritePath(AgentToolArguments.requiredText(entry, "path", WorkspaceEditBatchSupport.MAX_PATH_CHARS))
            val expectedOldHash = requiredSha256(entry, "expectedOldHash")
            val oldText = AgentToolArguments.requiredText(entry, "oldText", MAX_EDIT_TEXT_CHARS)
            if (oldText.isEmpty()) throw AgentToolInputException("oldText must not be empty.")
            AgentTextWriteSupport.requireValidText(oldText, "oldText")
            val newText = AgentToolArguments.requiredText(entry, "newText", MAX_EDIT_TEXT_CHARS)
            AgentTextWriteSupport.requireValidText(newText, "newText")
            val expectedNewHash = if (entry.containsKey("expectedNewHash")) requiredSha256(entry, "expectedNewHash") else null
            val hasStart = entry.containsKey("lineStart")
            val hasEnd = entry.containsKey("lineEnd")
            if (hasStart != hasEnd) {
                throw AgentToolInputException("lineStart and lineEnd must be provided together.")
            }
            val lineStart = if (hasStart) requiredPositiveInt(entry, "lineStart") else null
            val lineEnd = if (hasEnd) requiredPositiveInt(entry, "lineEnd") else null
            RawEditInput(path, expectedOldHash, oldText, newText, expectedNewHash, lineStart, lineEnd)
        }
    }

    private fun parseRollbackInputs(fields: Map<String, AgentArgValue>): List<RawRollbackInput> {
        val array = fields[FIELD_ROLLBACK_ENTRIES] as? AgentArgValue.ListValue
            ?: throw AgentToolInputException("Tool argument 'rollbackEntries' is required and must be an array.")
        if (array.items.isEmpty() || array.items.size > MAX_FILES_PER_BATCH) {
            throw AgentToolInputException("Tool argument 'rollbackEntries' must contain 1..$MAX_FILES_PER_BATCH items.")
        }
        return array.items.map { item ->
            val obj = item as? AgentArgValue.ObjValue
                ?: throw AgentToolInputException("Each rollback entry must be a JSON object.")
            val entry = obj.fields
            AgentToolArguments.rejectUnknown(entry, ALLOWED_ROLLBACK_ITEM_FIELDS)
            val path = validateArtifactWritePath(AgentToolArguments.requiredText(entry, "path", WorkspaceEditBatchSupport.MAX_PATH_CHARS))
            val expectedAppliedHash = requiredSha256(entry, "expectedAppliedHash")
            val originalSha256 = requiredSha256(entry, "originalSha256")
            val hasInline = entry.containsKey("originalContent")
            val hasBackup = entry.containsKey("backupPath")
            if (hasInline == hasBackup) {
                throw AgentToolInputException("Rollback entry for '$path' must supply exactly one of originalContent or backupPath.")
            }
            val originalContent = if (hasInline) {
                AgentToolArguments.requiredText(entry, "originalContent", AgentTextWriteSupport.MAX_CONTENT_BYTES)
            } else null
            val backupPath = if (hasBackup) {
                val validated = AgentToolArguments.readPath(
                    AgentToolArguments.requiredText(entry, "backupPath", WorkspaceEditBatchSupport.MAX_PATH_CHARS)
                )
                if (isReservedVersionsPath(validated)) {
                    throw AgentToolInputException("artifacts/.versions is reserved internal storage.")
                }
                validated
            } else null
            RawRollbackInput(path, expectedAppliedHash, originalSha256, originalContent, backupPath)
        }
    }

    private fun validateArtifactWritePath(raw: String): String {
        WorkspaceEditBatchSupport.validateRelativePath(raw, ALLOWED_WRITE_ROOTS)?.let {
            throw AgentToolInputException(it)
        }
        val normalized = AgentToolArguments.writePath(raw)
        AgentTextWriteSupport.requireCanonicalArtifactPath(normalized)
        if (isReservedVersionsPath(normalized)) {
            throw AgentToolInputException("artifacts/.versions is reserved internal storage.")
        }
        return normalized
    }

    private fun isReservedVersionsPath(path: String): Boolean =
        path == "artifacts/.versions" || path.startsWith("artifacts/.versions/")

    private fun rejectModeForbiddenFields(fields: Map<String, AgentArgValue>, mode: String, forbidden: Set<String>) {
        val present = forbidden.firstOrNull { fields.containsKey(it) }
        if (present != null) throw AgentToolInputException("Field '$present' is not allowed in mode '$mode'.")
    }

    private fun validateOptionalWorkspaceBinding(
        command: FrozenToolCommand,
        fields: Map<String, AgentArgValue>,
        context: AgentToolContext
    ): AgentToolResult? {
        if (!fields.containsKey(FIELD_EXPECTED_WORKSPACE_ID)) return null
        val expected = AgentToolArguments.requiredText(fields, FIELD_EXPECTED_WORKSPACE_ID, MAX_WORKSPACE_ID_CHARS)
        return if (WorkspaceCheckResultParser.validateWorkspaceBinding(expected, context.workspaceId)) {
            null
        } else {
            workspaceMismatchFailure(
                command = command,
                context = context,
                mode = AgentToolArguments.requiredText(fields, FIELD_MODE, 16),
                expectedWorkspaceId = expected
            )
        }
    }

    private fun workspaceMismatchFailure(
        command: FrozenToolCommand,
        context: AgentToolContext,
        mode: String,
        expectedWorkspaceId: String
    ): AgentToolResult {
        val summary = "Workspace binding mismatch: expected '$expectedWorkspaceId' does not match active workspace."
        return structuredFailure(
            command = command,
            errorCode = ERROR_WORKSPACE_MISMATCH,
            summary = summary,
            data = JSONObject()
                .put("mode", mode)
                .put("workspaceId", context.workspaceId)
                .put("expectedWorkspaceId", expectedWorkspaceId)
                .put("batchStatus", EditBatchStatus.REJECTED.name)
        )
    }

    private fun requiredSha256(fields: Map<String, AgentArgValue>, key: String): String {
        val text = AgentToolArguments.requiredText(fields, key, 64)
        if (!WorkspaceEditBatchSupport.isSha256Hex(text)) {
            throw AgentToolInputException("Tool argument '$key' must be a lowercase 64-char SHA-256 hex digest.")
        }
        return text
    }

    private fun requiredPositiveInt(fields: Map<String, AgentArgValue>, key: String): Int {
        val value = fields[key] ?: throw AgentToolInputException("Missing required integer '$key'.")
        val integer = (value as? AgentArgValue.Integer)?.value
            ?: throw AgentToolInputException("Tool argument '$key' must be an integer.")
        if (integer < 1L || integer > Int.MAX_VALUE.toLong()) {
            throw AgentToolInputException("Tool argument '$key' must be a positive integer.")
        }
        return integer.toInt()
    }

    private fun validationFailureResult(
        command: FrozenToolCommand,
        context: AgentToolContext,
        mode: String,
        validation: EditBatchValidationResult
    ): AgentToolResult {
        val issuesJson = JSONArray()
        validation.issues.forEach { issue ->
            issuesJson.put(
                JSONObject()
                    .put("code", issue.code.name)
                    .put("relativePath", issue.relativePath)
                    .put("message", issue.message)
                    .put("candidateLineNumbers", JSONArray().also { arr -> issue.candidateLineNumbers.forEach { arr.put(it) } })
            )
        }
        val errorCode = if (validation.recommendedStatus == EditBatchStatus.STALE) {
            ERROR_PRECONDITION_CHANGED
        } else {
            "TOOL_INPUT_INVALID"
        }
        val data = JSONObject()
            .put("mode", mode)
            .put("workspaceId", context.workspaceId)
            .put("batchStatus", validation.recommendedStatus.name)
            .put("valid", false)
            .put("changeSetHash", JSONObject.NULL)
            .put("issues", issuesJson)
        return structuredFailure(
            command = command,
            errorCode = errorCode,
            summary = "Edit batch validation failed (${validation.issues.size} issue(s)); status=${validation.recommendedStatus.name}.",
            data = data
        )
    }

    /** Builds a FAILED [AgentToolResult] using the exact [AgentToolResults] envelope schema while retaining structured `data`. */
    private fun structuredFailure(
        command: FrozenToolCommand,
        errorCode: String,
        summary: String,
        data: JSONObject,
        possibleSideEffects: Boolean = false,
        artifactIds: List<String> = emptyList()
    ): AgentToolResult {
        val uniqueArtifacts = artifactIds.distinct()
        val safeCode = if (ERROR_CODE_REGEX.matches(errorCode)) errorCode else "TOOL_FAILED"
        val envelope = JSONObject()
            .put("schemaVersion", AgentToolResults.TOOL_RESULT_SCHEMA_VERSION)
            .put("invocationId", command.invocationId)
            .put("toolKey", descriptor.toolKey)
            .put("toolVersion", descriptor.version)
            .put("ok", false)
            .put("status", AgentToolResultStatus.FAILED.name)
            .put("summary", summary)
            .put("data", data)
            .put("artifactRefs", JSONArray().also { arr -> uniqueArtifacts.forEach { arr.put(it) } })
            .put("truncated", false)
            .put("errorCode", safeCode)
            .put("possibleSideEffects", possibleSideEffects)
            .put("fullResultRef", JSONObject.NULL)
        var truncated = false
        var text = AgentToolJson.canonical(envelope)
        if (AgentToolJson.utf8Size(text) > AgentToolResults.PERSISTED_RESULT_MAX_BYTES) {
            truncated = true
            envelope.put("truncated", true)
            envelope.put("data", JSONObject().put("batchStatus", data.optString("batchStatus", EditBatchStatus.RECOVERY_REQUIRED.name)))
            text = AgentToolJson.canonical(envelope)
        }
        return AgentToolResult(
            status = AgentToolResultStatus.FAILED,
            summary = summary,
            dataJson = text,
            artifactIds = uniqueArtifacts,
            truncated = truncated,
            errorCode = safeCode,
            possibleSideEffects = possibleSideEffects
        )
    }

    private fun buildDiffSummary(oldText: String, newText: String, lineStart: Int, lineEnd: Int): Pair<String, Boolean> {
        val oldLines = oldText.split('\n').map { it.removeSuffix("\r") }
        val newLines = if (newText.isEmpty()) emptyList() else newText.split('\n').map { it.removeSuffix("\r") }
        val builder = StringBuilder()
        builder.append("@@ -").append(lineStart).append(',').append(max(1, lineEnd - lineStart + 1))
            .append(" +").append(lineStart).append(',').append(newLines.size).append(" @@\n")
        oldLines.forEach { builder.append('-').append(it).append('\n') }
        newLines.forEach { builder.append('+').append(it).append('\n') }
        val full = builder.toString().trimEnd('\n')
        return if (full.length <= MAX_DIFF_CHARS_PER_FILE) {
            full to false
        } else {
            (full.take(MAX_DIFF_CHARS_PER_FILE - 1) + "\u2026") to true
        }
    }

    private fun profileJson(profile: TextEncodingProfile): JSONObject = JSONObject()
        .put("hasUtf8Bom", profile.hasUtf8Bom)
        .put("lineEnding", profile.lineEnding.name)
        .put("hasTrailingNewline", profile.hasTrailingNewline)

    private fun outcomesJson(outcomes: Map<String, FileOutcome>): JSONArray = JSONArray().also { arr ->
        outcomes.values.sortedBy { it.relativePath }.forEach { arr.put(it.toJson()) }
    }

    private val previewShrink: (JSONObject) -> Boolean = shrink@{ data ->
        val files = data.optJSONArray("files") ?: return@shrink false
        for (i in 0 until files.length()) {
            val obj = files.optJSONObject(i) ?: continue
            val diff = obj.optString("diffSummary")
            if (diff.length > 64) {
                obj.put("diffSummary", diff.take(63) + "\u2026")
                obj.put("diffTruncated", true)
                return@shrink true
            }
        }
        false
    }

    private data class RawEditInput(
        val relativePath: String,
        val expectedOldHash: String,
        val oldText: String,
        val newText: String,
        val expectedNewHash: String?,
        val lineStart: Int?,
        val lineEnd: Int?
    )

    private data class RawRollbackInput(
        val relativePath: String,
        val expectedAppliedHash: String,
        val originalSha256: String,
        val originalContent: String?,
        val backupPath: String?
    )

    private data class ResolvedRollback(val entry: RawRollbackInput, val originalText: String)

    private data class StagedEdit(
        val path: String,
        val originalText: String,
        val originalHash: String,
        val updatedText: String,
        val appliedHash: String,
        val oldProfile: TextEncodingProfile,
        val newProfile: TextEncodingProfile
    )

    private data class FileOutcome(
        val relativePath: String,
        val recoveryState: EditRecoveryState,
        val rolledBack: Boolean,
        val originalSha256: String,
        val expectedAppliedSha256: String,
        val observedSha256: String?,
        val artifactId: String?,
        val sizeBytes: Long?,
        val message: String
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("relativePath", relativePath)
            .put("recoveryState", recoveryState.name)
            .put("rolledBack", rolledBack)
            .put("originalSha256", originalSha256)
            .put("expectedAppliedSha256", expectedAppliedSha256)
            .put("observedSha256", observedSha256 ?: JSONObject.NULL)
            .put("artifactId", artifactId ?: JSONObject.NULL)
            .put("sizeBytes", sizeBytes ?: JSONObject.NULL)
            .put("message", message)
    }

    private sealed interface ExactLoad {
        data class Loaded(val bytes: ByteArray, val sha256: String) : ExactLoad
        data object Missing : ExactLoad
        data class Rejected(val errorCode: String, val message: String) : ExactLoad
    }

    private sealed interface TargetLoadOutcome {
        data class Loaded(val bytesByPath: Map<String, ByteArray>) : TargetLoadOutcome
        data class Failure(val errorCode: String, val message: String, val data: JSONObject) : TargetLoadOutcome
    }

    private sealed interface BackupLoadOutcome {
        data class Ok(val text: String) : BackupLoadOutcome
        data class Failure(val errorCode: String, val message: String) : BackupLoadOutcome
    }

    companion object {
        const val TOOL_KEY: String = "workspace.edit_batch"

        const val MODE_PREVIEW: String = "preview"
        const val MODE_APPLY: String = "apply"
        const val MODE_ROLLBACK: String = "rollback"
        const val ROLLBACK_COMPLETE_STATUS: String = "ROLLED_BACK"

        const val FIELD_MODE: String = "mode"
        const val FIELD_EDITS: String = "edits"
        const val FIELD_EXPECTED_CHANGE_SET_HASH: String = "expectedChangeSetHash"
        const val FIELD_EXPECTED_WORKSPACE_ID: String = "expectedWorkspaceId"
        const val FIELD_CHANGE_SET_HASH: String = "changeSetHash"
        const val FIELD_ROLLBACK_ENTRIES: String = "rollbackEntries"

        const val ERROR_PRECONDITION_CHANGED: String = "PRECONDITION_CHANGED"
        const val ERROR_WORKSPACE_MISMATCH: String = "WORKSPACE_MISMATCH"

        const val MAX_FILES_PER_BATCH: Int = WorkspaceEditBatchSupport.DEFAULT_MAX_FILES_PER_BATCH
        const val MAX_EDIT_TEXT_CHARS: Int = 8_192
        const val MAX_WORKSPACE_ID_CHARS: Int = 128

        private const val MAX_READ_WINDOWS = 8
        private const val MAX_DIFF_CHARS_PER_FILE = 1_024
        private val PLACEHOLDER_HASH = "0".repeat(64)
        private val ALLOWED_WRITE_ROOTS = setOf(AgentLogicalPaths.ARTIFACTS_ROOT)
        private val ERROR_CODE_REGEX = Regex("^[A-Z][A-Z0-9_]{1,63}$")

        private val ALLOWED_FIELDS = setOf(
            FIELD_MODE, FIELD_EDITS, FIELD_EXPECTED_CHANGE_SET_HASH,
            FIELD_EXPECTED_WORKSPACE_ID, FIELD_CHANGE_SET_HASH, FIELD_ROLLBACK_ENTRIES
        )
        private val ALLOWED_EDIT_ITEM_FIELDS = setOf(
            "path", "expectedOldHash", "oldText", "newText", "expectedNewHash", "lineStart", "lineEnd"
        )
        private val ALLOWED_ROLLBACK_ITEM_FIELDS = setOf(
            "path", "expectedAppliedHash", "originalSha256", "originalContent", "backupPath"
        )

        val SCHEMA_JSON: String = buildCanonicalSchema()
        val SCHEMA_HASH: String = AgentToolJson.sha256Hex(SCHEMA_JSON)

        val DESCRIPTOR: AgentToolDescriptor = AgentToolDescriptor(
            toolKey = TOOL_KEY,
            version = "1",
            displayName = "Batch Edit Workspace Files",
            description = "Validated multi-file UTF-8 edit workflow over files below artifacts/. " +
                "mode='preview' validates without writing and returns deterministic changeSetHash, " +
                "line-level diff summaries, and encoding profiles. mode='apply' requires " +
                "expectedChangeSetHash and expectedWorkspaceId matching the active workspace (X15), " +
                "re-validates every file byte-exact before writing sequentially in sorted path " +
                "order, and rolls back only hash-matching files on mid-batch failure without ever " +
                "overwriting user edits (X13). mode='rollback' refuses rollback when current hash " +
                "differs from expectedAppliedHash.",
            schemaJson = SCHEMA_JSON,
            schemaHash = SCHEMA_HASH,
            sideEffect = AgentToolSideEffect.WORKSPACE_WRITE,
            dataClass = AgentDataClass.PRIVATE
        )

        private fun buildCanonicalSchema(): String {
            val editItemSchema = JSONObject()
                .put("type", "object")
                .put("additionalProperties", false)
                .put("required", JSONArray().put("expectedOldHash").put("newText").put("oldText").put("path"))
                .put(
                    "properties",
                    JSONObject()
                        .put("path", stringProperty(1, WorkspaceEditBatchSupport.MAX_PATH_CHARS))
                        .put("expectedOldHash", stringProperty(64, 64))
                        .put("oldText", stringProperty(1, MAX_EDIT_TEXT_CHARS))
                        .put("newText", stringProperty(0, MAX_EDIT_TEXT_CHARS))
                        .put("expectedNewHash", stringProperty(64, 64))
                        .put("lineStart", JSONObject().put("type", "integer").put("minimum", 1))
                        .put("lineEnd", JSONObject().put("type", "integer").put("minimum", 1))
                )
            val rollbackItemSchema = JSONObject()
                .put("type", "object")
                .put("additionalProperties", false)
                .put("required", JSONArray().put("expectedAppliedHash").put("originalSha256").put("path"))
                .put(
                    "properties",
                    JSONObject()
                        .put("path", stringProperty(1, WorkspaceEditBatchSupport.MAX_PATH_CHARS))
                        .put("expectedAppliedHash", stringProperty(64, 64))
                        .put("originalSha256", stringProperty(64, 64))
                        .put("originalContent", stringProperty(0, AgentTextWriteSupport.MAX_CONTENT_BYTES))
                        .put("backupPath", stringProperty(1, WorkspaceEditBatchSupport.MAX_PATH_CHARS))
                )
            val schema = JSONObject()
                .put("type", "object")
                .put("additionalProperties", false)
                .put("required", JSONArray().put(FIELD_MODE))
                .put(
                    "properties",
                    JSONObject()
                        .put("mode", JSONObject().put("type", "string").put("enum", JSONArray().put(MODE_APPLY).put(MODE_PREVIEW).put(MODE_ROLLBACK)))
                        .put(FIELD_EXPECTED_WORKSPACE_ID, stringProperty(1, MAX_WORKSPACE_ID_CHARS))
                        .put(FIELD_EXPECTED_CHANGE_SET_HASH, stringProperty(64, 64))
                        .put(FIELD_CHANGE_SET_HASH, stringProperty(64, 64))
                        .put(
                            FIELD_EDITS,
                            JSONObject().put("type", "array").put("minItems", 1).put("maxItems", MAX_FILES_PER_BATCH).put("items", editItemSchema)
                        )
                        .put(
                            FIELD_ROLLBACK_ENTRIES,
                            JSONObject().put("type", "array").put("minItems", 1).put("maxItems", MAX_FILES_PER_BATCH).put("items", rollbackItemSchema)
                        )
                )
            val json = AgentToolJson.canonical(schema)
            AgentToolSchemaGuard.requireSupported(json)
            return json
        }

        private fun stringProperty(minLength: Int, maxLength: Int): JSONObject {
            val node = JSONObject().put("type", "string").put("maxLength", maxLength)
            if (minLength > 0) node.put("minLength", minLength)
            return node
        }
    }
}
