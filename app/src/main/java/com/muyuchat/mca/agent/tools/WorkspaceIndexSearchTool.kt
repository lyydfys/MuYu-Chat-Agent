package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.contract.AgentWorkspaceFilePort
import com.muyuchat.mca.agent.security.AgentArgValue
import com.muyuchat.mca.agent.security.AgentLogicalPaths
import com.muyuchat.mca.agent.security.AgentPathResult
import org.json.JSONArray
import org.json.JSONObject

/**
 * `workspace.index_search`: ranked project-index search over [AgentWorkspaceFilePort] (C01).
 *
 * Wraps [WorkspaceProjectIndex] without touching host filesystem APIs. Excluded directories,
 * credentials, build outputs, and binary files are skipped safely, paths remain strictly
 * task-relative under `inputs/` or `artifacts/`, and `skippedFiles` is bounded explicitly.
 */
class WorkspaceIndexSearchTool(
    filePort: AgentWorkspaceFilePort,
    private val index: WorkspaceProjectIndex = WorkspaceProjectIndex(filePort)
) : AgentToolExecutor {
    override val descriptor: AgentToolDescriptor = DESCRIPTOR

    /** Clears cached index state for a workspace on close or read-grant revocation. */
    fun invalidate(workspaceId: String) = index.invalidate(workspaceId)

    /** Clears all cached workspace indexes owned by this tool instance. */
    fun clearCache() = index.clear()

    override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult =
        runBuiltInTool(command, descriptor, context, requiresReadGrant = true) {
            val fields = AgentToolArguments.parse(command)
            AgentToolArguments.rejectUnknown(fields, ALLOWED_FIELDS)

            val query = AgentToolArguments.requiredText(fields, FIELD_QUERY, MAX_QUERY_CHARS)
            if (query.isEmpty()) {
                throw AgentToolInputException("Search query must contain at least one character.")
            }
            if (query.any { it < ' ' }) {
                throw AgentToolInputException("Search query must not contain control characters.")
            }
            val maxCandidates = AgentToolArguments.optionalInteger(
                fields,
                FIELD_MAX_CANDIDATES,
                DEFAULT_MAX_CANDIDATES,
                1L,
                MAX_CANDIDATES_LIMIT
            ).toInt()
            val maxExcerptChars = AgentToolArguments.optionalInteger(
                fields,
                FIELD_MAX_EXCERPT_CHARS,
                DEFAULT_MAX_EXCERPT_CHARS,
                MIN_EXCERPT_CHARS,
                MAX_EXCERPT_CHARS_LIMIT
            ).toInt()
            val roots = parseReadPathList(
                fields = fields,
                key = FIELD_ROOTS,
                default = DEFAULT_ROOTS,
                minItems = 1,
                maxItems = MAX_ROOTS
            ).distinct().sorted()
            val recentPaths = parseReadPathList(
                fields = fields,
                key = FIELD_RECENT_PATHS,
                default = emptyList(),
                minItems = 0,
                maxItems = MAX_RECENT_PATHS
            ).distinct()

            val result = index.search(
                workspaceId = context.workspaceId,
                taskId = context.taskId,
                query = query,
                maxCandidates = maxCandidates,
                maxExcerptChars = maxExcerptChars,
                recentPaths = recentPaths,
                config = ProjectIndexConfig(roots = roots)
            )

            val safeMatches = result.matches.mapNotNull { match ->
                val relativePath = sanitizeReturnedPath(match.relativePath) ?: return@mapNotNull null
                JSONObject()
                    .put("relativePath", relativePath)
                    .put("lineNumber", match.lineNumber)
                    .put("lineExcerpt", match.lineExcerpt)
                    .put("sha256", match.sha256)
                    .put("score", match.score)
                    .put("matchReason", match.matchReason)
            }
            val safeSkipped = result.skippedFiles.mapNotNull { skipped ->
                val relativePath = sanitizeReturnedPath(skipped.relativePath) ?: return@mapNotNull null
                JSONObject()
                    .put("relativePath", relativePath)
                    .put("classification", skipped.classification.name)
                    .put("reason", skipped.reason)
            }
            val skippedPage = safeSkipped.take(MAX_SKIPPED_FILES_REPORTED)
            val skippedTruncated = safeSkipped.size > skippedPage.size

            val data = JSONObject()
                .put("query", result.query)
                .put(
                    "cacheKey",
                    JSONObject()
                        .put("workspaceId", result.cacheKey.workspaceId)
                        .put("fileVersionsHash", result.cacheKey.fileVersionsHash)
                        .put("indexVersion", result.cacheKey.indexVersion)
                )
                .put("matches", JSONArray().also { arr -> safeMatches.forEach { arr.put(it) } })
                .put("matchCount", safeMatches.size)
                .put("indexedFileCount", result.indexedFileCount)
                .put("totalMatchesBeforeCap", result.totalMatchesBeforeCap)
                .put("truncated", result.truncated)
                .put("skippedFiles", JSONArray().also { arr -> skippedPage.forEach { arr.put(it) } })
                .put("skippedFileCount", safeSkipped.size)
                .put("skippedFilesTruncated", skippedTruncated)
                .put("cacheHit", result.cacheHit)

            val state = if (result.truncated) "partial index scan" else "complete index scan"
            AgentToolResults.success(
                command = command,
                descriptor = descriptor,
                summary = "Index-searched ${result.indexedFileCount} file(s); ${safeMatches.size} ranked match(es), $state.",
                data = data,
                truncated = result.truncated,
                shrink = indexShrink
            )
        }

    private fun parseReadPathList(
        fields: Map<String, AgentArgValue>,
        key: String,
        default: List<String>,
        minItems: Int,
        maxItems: Int
    ): List<String> {
        val value = fields[key] ?: return default
        val list = value as? AgentArgValue.ListValue
            ?: throw AgentToolInputException("Tool argument '$key' must be an array of logical paths.")
        if (list.items.size < minItems || list.items.size > maxItems) {
            throw AgentToolInputException("Tool argument '$key' size must be within $minItems..$maxItems.")
        }
        return list.items.map { item ->
            val raw = (item as? AgentArgValue.Text)?.value
                ?: throw AgentToolInputException("Tool argument '$key' must contain only strings.")
            AgentToolArguments.readPath(raw)
        }
    }

    private fun sanitizeReturnedPath(raw: String): String? =
        when (val checked = AgentLogicalPaths.normalizeReadPath(raw)) {
            is AgentPathResult.Valid -> checked.path
            is AgentPathResult.Invalid -> null
        }

    private val indexShrink: (JSONObject) -> Boolean = { data ->
        val skipped = data.optJSONArray("skippedFiles")
        if (skipped != null && skipped.length() > 0) {
            skipped.remove(skipped.length() - 1)
            data.put("skippedFilesTruncated", true)
            true
        } else {
            val matches = data.optJSONArray("matches")
            if (matches == null || matches.length() == 0) {
                false
            } else {
                matches.remove(matches.length() - 1)
                data.put("matchCount", matches.length())
                data.put("truncated", true)
                true
            }
        }
    }

    companion object {
        const val TOOL_KEY: String = "workspace.index_search"

        const val FIELD_QUERY: String = "query"
        const val FIELD_MAX_CANDIDATES: String = "maxCandidates"
        const val FIELD_MAX_EXCERPT_CHARS: String = "maxExcerptChars"
        const val FIELD_ROOTS: String = "roots"
        const val FIELD_RECENT_PATHS: String = "recentPaths"

        const val DEFAULT_MAX_CANDIDATES: Long = 20L
        const val MAX_CANDIDATES_LIMIT: Long = 100L
        const val DEFAULT_MAX_EXCERPT_CHARS: Long = 200L
        const val MIN_EXCERPT_CHARS: Long = 16L
        const val MAX_EXCERPT_CHARS_LIMIT: Long = 500L
        const val MAX_QUERY_CHARS: Int = 256
        const val MAX_ROOTS: Int = 8
        const val MAX_RECENT_PATHS: Int = 32
        const val MAX_SKIPPED_FILES_REPORTED: Int = 50

        private val DEFAULT_ROOTS = listOf(AgentLogicalPaths.INPUTS_ROOT, AgentLogicalPaths.ARTIFACTS_ROOT)
        private val ALLOWED_FIELDS = setOf(
            FIELD_QUERY,
            FIELD_MAX_CANDIDATES,
            FIELD_MAX_EXCERPT_CHARS,
            FIELD_ROOTS,
            FIELD_RECENT_PATHS
        )

        val SCHEMA_JSON: String = buildCanonicalSchema()
        val SCHEMA_HASH: String = AgentToolJson.sha256Hex(SCHEMA_JSON)

        val DESCRIPTOR: AgentToolDescriptor = AgentToolDescriptor(
            toolKey = TOOL_KEY,
            version = "1",
            displayName = "Index Search Workspace",
            description = "Ranked project-index search over safe workspace text files under inputs/ " +
                "and artifacts/. Excludes build outputs, VCS internals, credentials, and binary " +
                "files. Returns cacheKey, ranked matches with sha256 and matchReason, bounded " +
                "skippedFiles, and explicit truncation flags.",
            schemaJson = SCHEMA_JSON,
            schemaHash = SCHEMA_HASH,
            sideEffect = AgentToolSideEffect.READ_ONLY,
            dataClass = AgentDataClass.PRIVATE
        )

        private fun buildCanonicalSchema(): String {
            val schema = JSONObject()
                .put("type", "object")
                .put("additionalProperties", false)
                .put("required", JSONArray().put(FIELD_QUERY))
                .put(
                    "properties",
                    JSONObject()
                        .put(FIELD_QUERY, stringProperty(minLength = 1, maxLength = MAX_QUERY_CHARS))
                        .put(FIELD_MAX_CANDIDATES, integerProperty(minimum = 1, maximum = MAX_CANDIDATES_LIMIT.toInt()))
                        .put(FIELD_MAX_EXCERPT_CHARS, integerProperty(minimum = MIN_EXCERPT_CHARS.toInt(), maximum = MAX_EXCERPT_CHARS_LIMIT.toInt()))
                        .put(
                            FIELD_ROOTS,
                            JSONObject()
                                .put("type", "array")
                                .put("minItems", 1)
                                .put("maxItems", MAX_ROOTS)
                                .put("items", stringProperty(minLength = 1, maxLength = AgentLogicalPaths.MAX_PATH_CHARS))
                        )
                        .put(
                            FIELD_RECENT_PATHS,
                            JSONObject()
                                .put("type", "array")
                                .put("maxItems", MAX_RECENT_PATHS)
                                .put("items", stringProperty(minLength = 1, maxLength = AgentLogicalPaths.MAX_PATH_CHARS))
                        )
                )
            val json = AgentToolJson.canonical(schema)
            AgentToolSchemaGuard.requireSupported(json)
            return json
        }

        private fun stringProperty(minLength: Int, maxLength: Int): JSONObject =
            JSONObject().put("type", "string").put("minLength", minLength).put("maxLength", maxLength)

        private fun integerProperty(minimum: Int, maximum: Int): JSONObject =
            JSONObject().put("type", "integer").put("minimum", minimum).put("maximum", maximum)
    }
}
