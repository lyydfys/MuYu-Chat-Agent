package com.muyuchat.mca.video.dag

import com.muyuchat.core.video.contract.VideoDagNodeSpec
import com.muyuchat.core.video.contract.VideoDagNodeStatus
import com.muyuchat.core.video.contract.VideoDagPlan
import com.muyuchat.core.video.contract.VideoDagPlanResult
import com.muyuchat.core.video.contract.VideoDagPlanner
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject

/**
 * ComfyUI-grade Hybrid Cloud-Edge DAG Executor with:
 * - Parallel execution of independent topological waves (`coroutineScope` + `async`)
 * - Content-addressed node output cache persisted on disk (`dag_node_cache.json`)
 * - Single-node rerun via transitive downstream cache invalidation (`invalidateFrom`)
 */
class VideoHybridDagExecutor(
    private val cacheFile: File? = null,
) {
    data class NodeOutput(
        val nodeId: String,
        val cacheKey: String,
        val artifactPath: String? = null,
        val metadata: Map<String, String> = emptyMap(),
        val fromCache: Boolean = false,
    )

    data class ExecutionReport(
        val plan: VideoDagPlan,
        val outputs: Map<String, NodeOutput>,
        val statuses: Map<String, VideoDagNodeStatus>,
        val cacheHits: Int,
        val executedCount: Int,
        val failedNodeId: String? = null,
        val errorMessage: String? = null,
    ) {
        val succeeded: Boolean get() = failedNodeId == null
    }

    fun interface NodeHandler {
        suspend fun execute(
            node: VideoDagNodeSpec,
            upstreamOutputs: Map<String, NodeOutput>,
        ): NodeOutput
    }

    private val cache = ConcurrentHashMap<String, CachedEntry>()

    private data class CachedEntry(
        val nodeId: String,
        val cacheKey: String,
        val artifactPath: String?,
        val metadata: Map<String, String>,
    )

    init {
        loadCacheFromDisk()
    }

    fun cachedEntryCount(): Int = cache.size

    fun clearCache() {
        cache.clear()
        cacheFile?.delete()
    }

    /**
     * Invalidates cached outputs for [startNodeId] and all transitive downstream nodes so the
     * next run re-executes only that subgraph while keeping unaffected upstream nodes cached.
     */
    fun invalidateFrom(nodes: List<VideoDagNodeSpec>, startNodeId: String): Set<String> {
        val affected = VideoDagPlanner.downstreamNodeIds(nodes, startNodeId)
        val keysToRemove = cache.entries
            .filter { it.value.nodeId in affected }
            .map { it.key }
        keysToRemove.forEach { cache.remove(it) }
        persistCacheToDisk()
        return affected
    }

    suspend fun execute(
        nodes: List<VideoDagNodeSpec>,
        handler: NodeHandler,
        onNodeStatus: (nodeId: String, status: VideoDagNodeStatus) -> Unit = { _, _ -> },
    ): ExecutionReport {
        val planResult = VideoDagPlanner.planWaves(nodes)
        if (planResult !is VideoDagPlanResult.Planned) {
            val msg = when (planResult) {
                is VideoDagPlanResult.CycleDetected ->
                    "Cycle detected in workflow DAG: ${planResult.cycleNodeIds.joinToString()}"
                is VideoDagPlanResult.MissingDependency ->
                    "Node ${planResult.nodeId} references missing input ${planResult.missingInputId}"
                is VideoDagPlanResult.Planned -> ""
            }
            return ExecutionReport(
                plan = VideoDagPlan(emptyList(), emptyList()),
                outputs = emptyMap(),
                statuses = emptyMap(),
                cacheHits = 0,
                executedCount = 0,
                failedNodeId = "<plan>",
                errorMessage = msg,
            )
        }

        val plan = planResult.plan
        val outputs = ConcurrentHashMap<String, NodeOutput>()
        val cacheKeys = ConcurrentHashMap<String, String>()
        val statuses = ConcurrentHashMap<String, VideoDagNodeStatus>()
        plan.orderedIds.forEach { statuses[it] = VideoDagNodeStatus.PENDING }

        var cacheHits = 0
        var executedCount = 0

        for (wave in plan.waves) {
            val waveResults = coroutineScope {
                wave.map { node ->
                    async {
                        val upstreamKeys = node.inputs.associateWith { cacheKeys[it].orEmpty() }
                        val key = VideoDagPlanner.computeCacheKey(node, upstreamKeys)
                        cacheKeys[node.id] = key

                        val cached = cache[key]
                        val artifactValid = cached?.artifactPath == null || File(cached.artifactPath).isFile
                        if (cached != null && artifactValid) {
                            statuses[node.id] = VideoDagNodeStatus.CACHED
                            onNodeStatus(node.id, VideoDagNodeStatus.CACHED)
                            val out = NodeOutput(
                                nodeId = node.id,
                                cacheKey = key,
                                artifactPath = cached.artifactPath,
                                metadata = cached.metadata,
                                fromCache = true,
                            )
                            Triple(node.id, Result.success(out), true)
                        } else {
                            statuses[node.id] = VideoDagNodeStatus.RUNNING
                            onNodeStatus(node.id, VideoDagNodeStatus.RUNNING)
                            val upstreamMap = node.inputs.mapNotNull { id -> outputs[id]?.let { id to it } }.toMap()
                            val res = runCatching {
                                handler.execute(node, upstreamMap).copy(
                                    nodeId = node.id,
                                    cacheKey = key,
                                    fromCache = false,
                                )
                            }.onFailure {
                                if (it is kotlinx.coroutines.CancellationException || it is Error) throw it
                            }
                            Triple(node.id, res, false)
                        }
                    }
                }.awaitAll()
            }

            var waveFailure: Pair<String, Throwable>? = null
            for ((nodeId, res, wasCached) in waveResults) {
                res.fold(
                    onSuccess = { out ->
                        outputs[nodeId] = out
                        if (wasCached) {
                            cacheHits++
                        } else {
                            executedCount++
                            statuses[nodeId] = VideoDagNodeStatus.SUCCEEDED
                            onNodeStatus(nodeId, VideoDagNodeStatus.SUCCEEDED)
                            cache[out.cacheKey] = CachedEntry(
                                nodeId = nodeId,
                                cacheKey = out.cacheKey,
                                artifactPath = out.artifactPath,
                                metadata = out.metadata,
                            )
                        }
                    },
                    onFailure = { err ->
                        statuses[nodeId] = VideoDagNodeStatus.FAILED
                        onNodeStatus(nodeId, VideoDagNodeStatus.FAILED)
                        if (waveFailure == null) waveFailure = nodeId to err
                    },
                )
            }

            if (waveFailure != null) {
                val (failedId, err) = waveFailure
                plan.orderedIds.forEach { id ->
                    if (statuses[id] == VideoDagNodeStatus.PENDING) {
                        statuses[id] = VideoDagNodeStatus.SKIPPED
                        onNodeStatus(id, VideoDagNodeStatus.SKIPPED)
                    }
                }
                persistCacheToDisk()
                return ExecutionReport(
                    plan = plan,
                    outputs = outputs.toMap(),
                    statuses = statuses.toMap(),
                    cacheHits = cacheHits,
                    executedCount = executedCount,
                    failedNodeId = failedId,
                    errorMessage = err.message ?: err.javaClass.simpleName,
                )
            }
        }

        persistCacheToDisk()
        return ExecutionReport(
            plan = plan,
            outputs = outputs.toMap(),
            statuses = statuses.toMap(),
            cacheHits = cacheHits,
            executedCount = executedCount,
        )
    }

    private fun loadCacheFromDisk() {
        val file = cacheFile ?: return
        if (!file.isFile) return
        runCatching {
            val root = JSONObject(file.readText())
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val obj = root.optJSONObject(key) ?: continue
                val metaObj = obj.optJSONObject("metadata")
                val meta = linkedMapOf<String, String>()
                if (metaObj != null) {
                    val mk = metaObj.keys()
                    while (mk.hasNext()) {
                        val k = mk.next()
                        meta[k] = metaObj.optString(k)
                    }
                }
                cache[key] = CachedEntry(
                    nodeId = obj.optString("nodeId"),
                    cacheKey = key,
                    artifactPath = obj.optString("artifactPath").takeIf { it.isNotBlank() },
                    metadata = meta,
                )
            }
        }
    }

    private fun persistCacheToDisk() {
        val file = cacheFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject()
            for ((key, entry) in cache) {
                val metaObj = JSONObject()
                entry.metadata.forEach { (k, v) -> metaObj.put(k, v) }
                val obj = JSONObject().apply {
                    put("nodeId", entry.nodeId)
                    entry.artifactPath?.let { put("artifactPath", it) }
                    put("metadata", metaObj)
                }
                root.put(key, obj)
            }
            file.writeText(root.toString())
        }
    }
}
