package com.muyuchat.mca

/**
 * Persisted form of one chat's sticky/cooldown state. Kept deliberately small: only entries with a
 * live sticky window or a future cooldown need to survive a process restart.
 */
internal data class PersistedWorldBookActivationEntry(
    val bookId: String,
    val entryId: String,
    val stickyRemaining: Int,
    val cooldownUntil: Int
)

internal data class PersistedWorldBookActivationSession(
    val turnIndex: Int,
    val lastTurnKey: String?,
    val entries: List<PersistedWorldBookActivationEntry>
)

internal interface WorldBookActivationPersistence {
    fun load(): Map<String, PersistedWorldBookActivationSession>
    fun save(sessions: Map<String, PersistedWorldBookActivationSession>)
}

/**
 * Per-chat sticky/cooldown bookkeeping for Tavern world-book entries.
 *
 * Tavern's `sticky` keeps an entry active for N further messages after its keyword matched,
 * `cooldown` suppresses it for N messages after the sticky window, and `delay` suppresses it until
 * N messages have been exchanged.
 *
 * A turn is identified by [turnKey] (the newest user message's createdAt + content hash). The
 * composer is called more than once per user turn (preflight and the real request), so the store
 * caches the selection for the same key instead of advancing the state or re-rolling probability
 * twice.
 */
internal data class WorldBookEntryKey(val bookId: String, val entryId: String)

class WorldBookActivation internal constructor(
    val turnIndex: Int,
    private val states: MutableMap<WorldBookEntryKey, EntryState>
) {
    internal data class EntryState(
        var stickyRemaining: Int = 0,
        var cooldownUntil: Int = Int.MIN_VALUE
    )

    fun stickyRemaining(bookId: String, entryId: String): Int =
        states[WorldBookEntryKey(bookId, entryId)]?.stickyRemaining ?: 0

    fun cooldownUntil(bookId: String, entryId: String): Int =
        states[WorldBookEntryKey(bookId, entryId)]?.cooldownUntil ?: Int.MIN_VALUE

    fun activate(bookId: String, entryId: String, sticky: Int, cooldown: Int) {
        val stickyTurns = sticky.coerceAtLeast(0)
        val cooldownTurns = cooldown.coerceAtLeast(0)
        states[WorldBookEntryKey(bookId, entryId)] = EntryState(
            // The activation turn itself already carries the entry; sticky=N keeps it for the
            // following N turns, so store one extra tick to be consumed at the next turn.
            stickyRemaining = stickyTurns + 1,
            cooldownUntil = turnIndex + stickyTurns + cooldownTurns + 1
        )
    }
}

class WorldBookActivationStore internal constructor(
    private val maxSessions: Int = 32,
    private val persistence: WorldBookActivationPersistence? = null
) {
    private class SessionState(
        var turnIndex: Int = 0,
        var lastTurnKey: String? = null,
        var cachedSelection: WorldBookSelection? = null,
        val entries: MutableMap<WorldBookEntryKey, WorldBookActivation.EntryState> = mutableMapOf()
    )

    private val sessions = object : LinkedHashMap<String, SessionState>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SessionState>?): Boolean =
            size > maxSessions
    }

    init {
        restore()
    }

    @Synchronized
    fun select(
        sessionId: String?,
        turnKey: String?,
        block: (WorldBookActivation) -> WorldBookSelection
    ): WorldBookSelection {
        if (sessionId.isNullOrBlank() || turnKey.isNullOrBlank()) {
            return block(WorldBookActivation(0, mutableMapOf()))
        }
        val session = sessions.getOrPut(sessionId) { SessionState() }
        val newTurn = session.lastTurnKey != turnKey
        if (newTurn) {
            session.turnIndex += 1
            session.lastTurnKey = turnKey
            session.cachedSelection = null
            session.entries.values.forEach { state ->
                state.stickyRemaining = (state.stickyRemaining - 1).coerceAtLeast(0)
            }
        }
        session.cachedSelection?.let { return it }
        val selection = block(WorldBookActivation(session.turnIndex, session.entries))
        session.cachedSelection = selection
        persist()
        return selection
    }

    @Synchronized
    fun clear(sessionId: String) {
        sessions.remove(sessionId)
        persist()
    }

    @Synchronized
    fun clearAll() {
        sessions.clear()
        persist()
    }

    private fun restore() {
        val persisted = runCatching { persistence?.load() }.getOrNull() ?: return
        persisted.forEach { (sessionId, saved) ->
            sessions[sessionId] = SessionState(
                turnIndex = saved.turnIndex,
                lastTurnKey = saved.lastTurnKey,
                entries = saved.entries.associate { entry ->
                    WorldBookEntryKey(entry.bookId, entry.entryId) to
                        WorldBookActivation.EntryState(entry.stickyRemaining, entry.cooldownUntil)
                }.toMutableMap()
            )
        }
    }

    private fun persist() {
        val persistence = persistence ?: return
        runCatching {
            persistence.save(
                sessions.mapValues { (_, session) ->
                    PersistedWorldBookActivationSession(
                        turnIndex = session.turnIndex,
                        lastTurnKey = session.lastTurnKey,
                        entries = session.entries.map { (key, state) ->
                            PersistedWorldBookActivationEntry(
                                bookId = key.bookId,
                                entryId = key.entryId,
                                stickyRemaining = state.stickyRemaining,
                                cooldownUntil = state.cooldownUntil
                            )
                        }
                    )
                }
            )
        }
    }
}

/** Process-wide state used by the real composer; tests construct isolated stores. */
internal object WorldBookActivationStores {
    @Volatile
    private var current = WorldBookActivationStore()

    val shared: WorldBookActivationStore
        get() = current

    fun initialize(application: android.app.Application) {
        val file = java.io.File(application.filesDir, "world_book_activation.json")
        current = WorldBookActivationStore(
            persistence = WorldBookActivationFilePersistence(file)
        )
    }
}
