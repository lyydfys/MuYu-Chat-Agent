package com.muyuchat.mca

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

/**
 * Small atomic JSON store for [WorldBookActivationPersistence]. The file is private to the app and
 * only carries sticky/cooldown counters, never chat content. Corrupt or unreadable files degrade to
 * an empty state; activation is a hint, not a correctness requirement.
 */
internal class WorldBookActivationFilePersistence(
    private val file: File
) : WorldBookActivationPersistence {

    override fun load(): Map<String, PersistedWorldBookActivationSession> {
        if (!file.isFile) return emptyMap()
        val root = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull()
            ?: return emptyMap()
        val sessions = root.optJSONObject("sessions") ?: return emptyMap()
        val result = linkedMapOf<String, PersistedWorldBookActivationSession>()
        sessions.keys().forEach { sessionId ->
            val item = sessions.optJSONObject(sessionId) ?: return@forEach
            val entries = mutableListOf<PersistedWorldBookActivationEntry>()
            val array = item.optJSONArray("entries")
            if (array != null) {
                for (index in 0 until array.length()) {
                    val entry = array.optJSONObject(index) ?: continue
                    val bookId = entry.optString("bookId")
                    val entryId = entry.optString("entryId")
                    if (bookId.isBlank() || entryId.isBlank()) continue
                    entries += PersistedWorldBookActivationEntry(
                        bookId = bookId,
                        entryId = entryId,
                        stickyRemaining = entry.optInt("stickyRemaining", 0).coerceAtLeast(0),
                        cooldownUntil = entry.optInt("cooldownUntil", Int.MIN_VALUE)
                    )
                }
            }
            result[sessionId] = PersistedWorldBookActivationSession(
                turnIndex = item.optInt("turnIndex", 0).coerceAtLeast(0),
                lastTurnKey = item.optString("lastTurnKey").takeIf { it.isNotBlank() },
                entries = entries
            )
        }
        return result
    }

    override fun save(sessions: Map<String, PersistedWorldBookActivationSession>) {
        val root = JSONObject().put("schema", SCHEMA)
        val sessionObject = JSONObject()
        sessions.forEach { (sessionId, session) ->
            val entries = JSONArray()
            session.entries.forEach { entry ->
                entries.put(
                    JSONObject()
                        .put("bookId", entry.bookId)
                        .put("entryId", entry.entryId)
                        .put("stickyRemaining", entry.stickyRemaining)
                        .put("cooldownUntil", entry.cooldownUntil)
                )
            }
            sessionObject.put(
                sessionId,
                JSONObject()
                    .put("turnIndex", session.turnIndex)
                    .put("lastTurnKey", session.lastTurnKey ?: "")
                    .put("entries", entries)
            )
        }
        root.put("sessions", sessionObject)

        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(root.toString(), Charsets.UTF_8)
        runCatching {
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }.onFailure {
            // A rename can fail on some file systems even when the write succeeded; fall back to
            // replacing the content in place so the next turn still sees the state.
            file.writeText(root.toString(), Charsets.UTF_8)
            temp.delete()
        }
    }

    private companion object {
        const val SCHEMA = 1
    }
}
