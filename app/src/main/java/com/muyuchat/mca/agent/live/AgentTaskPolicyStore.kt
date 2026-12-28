package com.muyuchat.mca.agent.live

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * Durable per-task frozen [AgentTaskExecutionPolicy] store.
 *
 * Keeps each task's execution surface preference (`VIRTUAL_SCREEN` vs `MAIN_SCREEN`) and Fast GUI
 * flag isolated from global setting changes and preserved across process death without altering the
 * Room database schema. Mirrors the atomic temp+fsync+rename pattern of
 * `FileAgentTaskChatBindingStore`.
 */
internal interface AgentTaskPolicyStore {
    fun freeze(taskId: String, policy: AgentTaskExecutionPolicy): AgentTaskExecutionPolicy
    fun get(taskId: String): AgentTaskExecutionPolicy?
    fun updateSurface(
        taskId: String,
        surface: AgentExecutionSurfacePreference,
        source: AgentSurfaceSource,
        updatedAtMillis: Long
    ): AgentTaskExecutionPolicy?
    fun remove(taskId: String): Boolean
}

internal class FileAgentTaskPolicyStore(
    directory: File,
    private val maxEntries: Int = MAX_ENTRIES
) : AgentTaskPolicyStore {
    private val root: File = directory.absoluteFile
    private val file = File(root, FILE_NAME)
    private val temp = File(root, "$FILE_NAME.tmp")
    private val lock = Any()
    private val policies = ConcurrentHashMap<String, AgentTaskExecutionPolicy>()

    @Volatile
    private var loaded = false

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        root.mkdirs()
    }

    override fun freeze(taskId: String, policy: AgentTaskExecutionPolicy): AgentTaskExecutionPolicy =
        synchronized(lock) {
            ensureLoaded()
            // Never overwrite an already-frozen task policy on an idempotent create replay.
            val existing = policies[taskId]
            if (existing != null) return existing
            policies[taskId] = policy
            trimLocked()
            persistLocked()
            policy
        }

    override fun get(taskId: String): AgentTaskExecutionPolicy? = synchronized(lock) {
        ensureLoaded()
        policies[taskId]
    }

    override fun updateSurface(
        taskId: String,
        surface: AgentExecutionSurfacePreference,
        source: AgentSurfaceSource,
        updatedAtMillis: Long
    ): AgentTaskExecutionPolicy? = synchronized(lock) {
        ensureLoaded()
        val current = policies[taskId] ?: return null
        val updated = current.copy(
            surfacePreference = surface,
            surfaceSource = source,
            frozenAtMillis = updatedAtMillis
        )
        policies[taskId] = updated
        persistLocked()
        updated
    }

    override fun remove(taskId: String): Boolean = synchronized(lock) {
        ensureLoaded()
        val removed = policies.remove(taskId) != null
        if (removed) persistLocked()
        removed
    }

    private fun trimLocked() {
        if (policies.size <= maxEntries) return
        val victims = policies.entries
            .sortedBy { it.value.frozenAtMillis }
            .take(policies.size - maxEntries)
            .map { it.key }
        victims.forEach(policies::remove)
    }

    private fun persistLocked() {
        val rows = JSONArray()
        policies.entries
            .sortedWith(compareBy({ it.value.frozenAtMillis }, { it.key }))
            .forEach { (taskId, policy) ->
                rows.put(
                    JSONObject()
                        .put("taskId", taskId)
                        .put("fastGui", policy.fastGuiEnabled)
                        .put("surface", policy.surfacePreference.name)
                        .put("source", policy.surfaceSource.name)
                        .put("frozenAt", policy.frozenAtMillis)
                )
            }
        val bytes = JSONObject()
            .put("version", VERSION)
            .put("policies", rows)
            .toString()
            .toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BYTES) return
        try {
            temp.writeBytes(bytes)
            runCatching { java.io.FileOutputStream(temp, true).use { it.fd.sync() } }
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: Exception) {
            runCatching { temp.delete() }
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        if (!file.isFile || file.length() > MAX_BYTES) return
        val parsed = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull() ?: return
        if (parsed.optInt("version", VERSION) != VERSION) return
        val rows = parsed.optJSONArray("policies") ?: return
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val taskId = row.optString("taskId").takeIf { it.isNotBlank() } ?: continue
            val surface = runCatching {
                AgentExecutionSurfacePreference.valueOf(row.optString("surface"))
            }.getOrNull() ?: continue
            val source = runCatching {
                AgentSurfaceSource.valueOf(row.optString("source"))
            }.getOrDefault(AgentSurfaceSource.LEGACY_SNAPSHOT)
            val frozenAt = row.optLong("frozenAt", -1L).takeIf { it >= 0L } ?: continue
            policies[taskId] = AgentTaskExecutionPolicy(
                fastGuiEnabled = row.optBoolean("fastGui", true),
                surfacePreference = surface,
                surfaceSource = source,
                frozenAtMillis = frozenAt
            )
        }
        trimLocked()
    }

    companion object {
        const val FILE_NAME: String = "agent-task-policies.json"
        const val MAX_ENTRIES: Int = 500
        const val MAX_BYTES: Long = 256L * 1024L
        const val VERSION: Int = 1
    }
}

internal class InMemoryAgentTaskPolicyStore : AgentTaskPolicyStore {
    private val lock = Any()
    private val policies = LinkedHashMap<String, AgentTaskExecutionPolicy>()

    override fun freeze(taskId: String, policy: AgentTaskExecutionPolicy): AgentTaskExecutionPolicy =
        synchronized(lock) {
            policies.getOrPut(taskId) { policy }
        }

    override fun get(taskId: String): AgentTaskExecutionPolicy? = synchronized(lock) { policies[taskId] }

    override fun updateSurface(
        taskId: String,
        surface: AgentExecutionSurfacePreference,
        source: AgentSurfaceSource,
        updatedAtMillis: Long
    ): AgentTaskExecutionPolicy? = synchronized(lock) {
        val current = policies[taskId] ?: return null
        val updated = current.copy(
            surfacePreference = surface,
            surfaceSource = source,
            frozenAtMillis = updatedAtMillis
        )
        policies[taskId] = updated
        updated
    }

    override fun remove(taskId: String): Boolean = synchronized(lock) { policies.remove(taskId) != null }
}
