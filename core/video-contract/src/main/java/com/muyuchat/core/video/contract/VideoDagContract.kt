package com.muyuchat.core.video.contract

/**
 * Pure-contract hybrid cloud-edge DAG planner and content-addressed cache key engine.
 *
 * Keeps zero Android, JSON, or `:app` dependencies. Used by both `:feature:video-workspace`
 * (to preview topological execution waves and single-node rerun scope in Advanced Mode) and
 * `:app`'s hybrid DAG executor (to run independent wave nodes concurrently with persistent cache).
 */
enum class VideoExecutionTarget(val id: String) {
    /** Automatically chooses the best backend for the node type and user configuration. */
    AUTO("auto"),

    /** Runs strictly on-device (Wan 2.2, MiniMax-H3, RIFE, RealESRGAN, MediaMuxer). */
    LOCAL_NATIVE("local_native"),

    /** Runs via the configured commercial/gateway Cloud Video API. */
    CLOUD_API("cloud_api"),

    /** Runs via an explicitly configured remote ComfyUI server. */
    REMOTE_COMFY("remote_comfy"),
    ;

    companion object {
        fun fromIdOrDefault(id: String?): VideoExecutionTarget =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: AUTO
    }
}

enum class VideoDagNodeStatus {
    PENDING,
    CACHED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    SKIPPED,
}

data class VideoDagNodeSpec(
    val id: String,
    val typeId: String,
    val target: VideoExecutionTarget = VideoExecutionTarget.AUTO,
    val inputs: List<String> = emptyList(),
    val params: Map<String, String> = emptyMap(),
) {
    init {
        require(id.isNotBlank()) { "DAG node id must not be blank" }
        require(typeId.isNotBlank()) { "DAG node typeId must not be blank" }
    }
}

data class VideoDagPlan(
    /** Nodes grouped into parallelizable topological waves (wave 0 has zero dependencies). */
    val waves: List<List<VideoDagNodeSpec>>,
    /** Deterministic flat topological order of node ids. */
    val orderedIds: List<String>,
) {
    val nodeCount: Int get() = orderedIds.size
    val waveCount: Int get() = waves.size
}

sealed interface VideoDagPlanResult {
    data class Planned(val plan: VideoDagPlan) : VideoDagPlanResult
    data class CycleDetected(val cycleNodeIds: List<String>) : VideoDagPlanResult
    data class MissingDependency(val nodeId: String, val missingInputId: String) : VideoDagPlanResult
}

object VideoDagPlanner {
    private val SECRET_PARAM_FRAGMENTS = listOf("apikey", "api_key", "authorization", "secret", "token", "password")

    /**
     * Converts a [VideoWorkflowDocument] into executable [VideoDagNodeSpec] entries, preserving
     * deterministic parameter strings and deduplicated upstream dependencies.
     */
    fun fromWorkflowDocument(
        document: VideoWorkflowDocument,
        targetOverrides: Map<String, VideoExecutionTarget> = emptyMap(),
    ): List<VideoDagNodeSpec> {
        val inputsByNode = mutableMapOf<String, LinkedHashSet<String>>()
        for (edge in document.edges) {
            inputsByNode.getOrPut(edge.toNodeId) { linkedSetOf() }.add(edge.fromNodeId)
        }
        return document.nodes.map { node ->
            val explicitTarget = targetOverrides[node.nodeId]
                ?: (node.params["executionTarget"] as? VideoNodeValue.TextValue)
                    ?.text
                    ?.let(VideoExecutionTarget::fromIdOrDefault)
                ?: VideoExecutionTarget.AUTO
            VideoDagNodeSpec(
                id = node.nodeId,
                typeId = node.typeId,
                target = explicitTarget,
                inputs = inputsByNode[node.nodeId]?.toList()?.sorted() ?: emptyList(),
                params = node.params.mapValues { (_, value) -> formatNodeValue(value) },
            )
        }
    }

    /**
     * Groups nodes into parallel execution waves using Kahn's topological sort.
     * Detects missing dependencies and cycles deterministically.
     */
    fun planWaves(nodes: List<VideoDagNodeSpec>): VideoDagPlanResult {
        if (nodes.isEmpty()) {
            return VideoDagPlanResult.Planned(VideoDagPlan(waves = emptyList(), orderedIds = emptyList()))
        }
        val byId = linkedMapOf<String, VideoDagNodeSpec>()
        for (node in nodes) {
            byId[node.id] = node
        }
        val inDegree = mutableMapOf<String, Int>()
        val dependents = mutableMapOf<String, MutableList<String>>()
        for (node in byId.values) {
            inDegree[node.id] = 0
            dependents[node.id] = mutableListOf()
        }
        for (node in byId.values) {
            val uniqueInputs = node.inputs.distinct()
            for (inputId in uniqueInputs) {
                if (inputId !in byId) {
                    return VideoDagPlanResult.MissingDependency(nodeId = node.id, missingInputId = inputId)
                }
                if (inputId == node.id) {
                    return VideoDagPlanResult.CycleDetected(listOf(node.id))
                }
                dependents.getValue(inputId).add(node.id)
                inDegree[node.id] = inDegree.getValue(node.id) + 1
            }
        }

        val waves = mutableListOf<List<VideoDagNodeSpec>>()
        val orderedIds = mutableListOf<String>()
        var ready = inDegree.filterValues { it == 0 }.keys.sorted()

        while (ready.isNotEmpty()) {
            val currentWave = ready.map { byId.getValue(it) }
            waves.add(currentWave)
            val nextReady = mutableListOf<String>()
            for (id in ready) {
                orderedIds.add(id)
                for (dependentId in dependents.getValue(id)) {
                    val remaining = inDegree.getValue(dependentId) - 1
                    inDegree[dependentId] = remaining
                    if (remaining == 0) {
                        nextReady.add(dependentId)
                    }
                }
            }
            ready = nextReady.sorted()
        }

        if (orderedIds.size != byId.size) {
            val cycleNodes = byId.keys.filter { it !in orderedIds }.sorted()
            return VideoDagPlanResult.CycleDetected(cycleNodes)
        }
        return VideoDagPlanResult.Planned(VideoDagPlan(waves = waves, orderedIds = orderedIds))
    }

    /**
     * Returns [startNodeId] plus all transitive downstream nodes that must be invalidated
     * when the user triggers a single-node rerun from [startNodeId].
     */
    fun downstreamNodeIds(
        nodes: List<VideoDagNodeSpec>,
        startNodeId: String,
    ): Set<String> {
        val dependents = mutableMapOf<String, MutableList<String>>()
        for (node in nodes) {
            for (inputId in node.inputs) {
                dependents.getOrPut(inputId) { mutableListOf() }.add(node.id)
            }
        }
        val visited = linkedSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.add(startNodeId)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!visited.add(current)) continue
            for (next in dependents[current].orEmpty()) {
                if (next !in visited) queue.add(next)
            }
        }
        return visited
    }

    /**
     * Computes a deterministic 128-bit hex content-addressed cache key for [node].
     * Secret-like parameters are stripped so keys never depend on or leak credentials.
     */
    fun computeCacheKey(
        node: VideoDagNodeSpec,
        upstreamCacheKeys: Map<String, String>,
    ): String {
        val canonical = buildString {
            append("v1|type=").append(node.typeId)
            append("|target=").append(node.target.id)
            append("|inputs=")
            for (inputId in node.inputs.distinct().sorted()) {
                append(inputId).append('=').append(upstreamCacheKeys[inputId].orEmpty()).append(';')
            }
            append("|params=")
            for ((k, v) in node.params.entries.sortedBy { it.key }) {
                if (isSecretParam(k)) continue
                append(k).append('=').append(v).append(';')
            }
        }
        val h1 = fnv1a64(canonical, seed = -3750763034362895579L)
        val h2 = fnv1a64(canonical.reversed(), seed = -7809847782465536322L)
        return hex64(h1) + hex64(h2)
    }

    private fun isSecretParam(key: String): Boolean {
        val lower = key.lowercase()
        return SECRET_PARAM_FRAGMENTS.any { lower.contains(it) }
    }

    private fun formatNodeValue(value: VideoNodeValue): String = when (value) {
        is VideoNodeValue.TextValue -> "t:${value.text}"
        is VideoNodeValue.LongValue -> "l:${value.value}"
        is VideoNodeValue.DecimalValue -> "d:${value.unscaled}e-${value.scale}"
        is VideoNodeValue.ImageAssetRefValue -> "img:${value.assetId}"
        is VideoNodeValue.ModelRefValue -> "mdl:${value.modelId}"
    }

    private fun fnv1a64(input: String, seed: Long): Long {
        var hash = seed
        for (i in input.indices) {
            hash = hash xor input[i].code.toLong()
            hash *= 1099511628211L
        }
        return hash
    }

    private fun hex64(value: Long): String {
        val chars = CharArray(16)
        val hex = "0123456789abcdef"
        var v = value
        for (i in 15 downTo 0) {
            chars[i] = hex[(v and 0xFL).toInt()]
            v = v ushr 4
        }
        return String(chars)
    }
}
