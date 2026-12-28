package com.muyuchat.mca.agent.composition

import com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference
import com.muyuchat.mca.agent.live.AgentSurfaceSource
import com.muyuchat.mca.agent.live.AgentTaskExecutionPolicy
import com.muyuchat.mca.agent.live.AgentTaskPolicyStore
import com.muyuchat.mca.agent.routing.RouteDecision
import java.util.concurrent.ConcurrentHashMap

/**
 * Lock-free per-run execution-policy and route-decision index for [AgentRuntimeAssembly].
 *
 * Eliminates `runBlocking { journal.readRun(runId) }` from hot tool-execution paths by caching
 * `runId -> taskId` bindings as runs are observed/started/continued. Changing global preferences
 * never mutates an already-frozen task entry.
 */
internal class AgentRuntimeTaskPolicy(
    private val store: AgentTaskPolicyStore,
    private val maxCachedRuns: Int = MAX_CACHED_RUNS
) {
    private val runToTask = ConcurrentHashMap<String, String>()
    private val taskRoutes = ConcurrentHashMap<String, RouteDecision>()
    private val taskTemplates = ConcurrentHashMap<String, String>()

    /** Associates [runId] with [taskId] for lock-free lookups inside tool execution. */
    fun bindRun(runId: String, taskId: String) {
        if (runId.isBlank() || taskId.isBlank()) return
        if (runToTask.size >= maxCachedRuns && !runToTask.containsKey(runId)) {
            val victim = runToTask.keys().nextElement()
            runToTask.remove(victim)
        }
        runToTask[runId] = taskId
    }

    /** Drops a finished run's cached mapping without deleting its task-level frozen policy. */
    fun clearRun(runId: String) {
        runToTask.remove(runId)
    }

    /** Freezes [policy] for [taskId] once; replays return the originally frozen policy. */
    fun freeze(taskId: String, policy: AgentTaskExecutionPolicy): AgentTaskExecutionPolicy =
        store.freeze(taskId, policy)

    /** Reads the frozen policy for [taskId] directly from the policy store. */
    fun forTask(taskId: String): AgentTaskExecutionPolicy? = store.get(taskId)

    /**
     * Lock-free lookup of a run's frozen policy via the cached `runId -> taskId` mapping.
     * Never blocks on Room or performs disk queries on the caller thread.
     */
    fun forRun(runId: String): AgentTaskExecutionPolicy? {
        val taskId = runToTask[runId] ?: return null
        return store.get(taskId)
    }

    /** Records the validated [RouteDecision] and frozen composer template id for [taskId]. */
    fun recordRoute(taskId: String, decision: RouteDecision, selectedTemplateId: String? = null) {
        if (taskId.isBlank()) return
        if (taskRoutes.size >= maxCachedRuns && !taskRoutes.containsKey(taskId)) {
            val victim = taskRoutes.keys().nextElement()
            taskRoutes.remove(victim)
            taskTemplates.remove(victim)
        }
        taskRoutes[taskId] = decision
        val cleanTemplate = selectedTemplateId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanTemplate != null) {
            taskTemplates[taskId] = cleanTemplate
        } else {
            taskTemplates.remove(taskId)
        }
    }

    /** Reads the validated [RouteDecision] for [taskId], or null when absent (e.g. cold restart). */
    fun routeForTask(taskId: String): RouteDecision? = taskRoutes[taskId]

    /** Reads the validated [RouteDecision] for [runId] via the lock-free index. */
    fun routeForRun(runId: String): RouteDecision? {
        val taskId = runToTask[runId] ?: return null
        return taskRoutes[taskId]
    }

    /** Reads the template id frozen at submission time for [taskId], if any. */
    fun templateForTask(taskId: String): String? = taskTemplates[taskId]

    /** Reads the template id frozen at submission time for [runId], if any. */
    fun templateForRun(runId: String): String? {
        val taskId = runToTask[runId] ?: return null
        return taskTemplates[taskId]
    }

    /** Explicitly switches one task's surface to [AgentExecutionSurfacePreference.MAIN_SCREEN]. */
    fun switchTaskSurfaceToMainScreen(taskId: String, updatedAtMillis: Long): AgentTaskExecutionPolicy? =
        store.updateSurface(
            taskId = taskId,
            surface = AgentExecutionSurfacePreference.MAIN_SCREEN,
            source = AgentSurfaceSource.EXPLICIT_USER_CHOICE,
            updatedAtMillis = updatedAtMillis
        )

    /** Switches the task owning [runId] to main screen using either the cache or [resolveTaskId]. */
    suspend fun switchRunSurfaceToMainScreen(
        runId: String,
        updatedAtMillis: Long,
        resolveTaskId: suspend (String) -> String?
    ): AgentTaskExecutionPolicy? {
        val taskId = runToTask[runId] ?: resolveTaskId(runId)?.also { bindRun(runId, it) } ?: return null
        return switchTaskSurfaceToMainScreen(taskId, updatedAtMillis)
    }

    /** Explicitly switches a task's surface back to [AgentExecutionSurfacePreference.VIRTUAL_SCREEN]. */
    fun switchTaskSurfaceToVirtualScreen(taskId: String, updatedAtMillis: Long): AgentTaskExecutionPolicy? =
        store.updateSurface(
            taskId = taskId,
            surface = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
            source = AgentSurfaceSource.EXPLICIT_USER_CHOICE,
            updatedAtMillis = updatedAtMillis
        )

    companion object {
        const val MAX_CACHED_RUNS: Int = 512
    }
}
