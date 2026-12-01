package com.muyuchat.core.agent.runtime.run

/**
 * Bounded, thread-safe queue of user interjections for a running agent loop.
 *
 * The point is Mika's "reads it before its next step" semantics: text typed while a run is in flight
 * must not be delivered mid-tool-call. It is buffered here and only consumed at a step boundary via
 * [drainAtStepBoundary].
 *
 * Threading: writes come from the UI thread, reads from the loop coroutine. Every operation takes one
 * monitor, so an [enqueue] racing a [drainAtStepBoundary] can neither lose a message that was already
 * accepted nor resurrect one that was drained.
 *
 * Ordering: FIFO by arrival. A full queue evicts the oldest entry so the newest instruction always
 * survives (a stale instruction is worse than a dropped one).
 *
 * Retraction: every entry carries a stable [PendingInterjection.id] so the user can still withdraw or
 * edit a message the model has not taken yet. Ids are opaque and never derived from the text — a
 * text match would let a different message retract the wrong one. Retraction is bounded to undrained
 * entries: once the loop has drained a message it is part of the transcript, so [withdraw]/[edit]
 * answer with a typed reason instead of pretending to undo it.
 */
class AgentInterjectionQueue(
    private val ids: AgentIdGenerator = UuidAgentIdGenerator()
) {

    private val lock = Any()

    /** Insertion-ordered; both ends are touched, so a deque rather than a list copy per eviction. */
    private val entries = ArrayDeque<Interjection>()

    /**
     * Ids already removed by an accepted retraction, newest last. A repeated withdraw of the same id
     * must read as "already withdrawn" (idempotent success), which needs the tombstone to survive the
     * entry itself. Bounded like the queue so a long run cannot grow it without limit.
     */
    private val withdrawnIds = ArrayDeque<String>()

    /**
     * Ids the loop has already taken at a step boundary, newest last. This is the only thing that
     * separates "too late to withdraw" ([AgentInterjectionRejectionReason.ALREADY_DELIVERED]) from
     * "never existed" ([AgentInterjectionRejectionReason.UNKNOWN]).
     */
    private val deliveredIds = ArrayDeque<String>()

    /**
     * Appends [text] as an interjection observed at [atMillis].
     *
     * @return true when the text was accepted without evicting anything; false when it was rejected
     *   (blank, or longer than [MAX_CHARS]) **or** accepted only by dropping the oldest entry. Callers
     *   use the false return to show "已丢弃最早的一条插话", never to hide a rejection.
     *
     * Callers that need the stable id of the accepted entry (so the user can retract it later) use
     * [enqueueEntry] instead; this overload stays source-compatible with the existing call sites.
     */
    fun enqueue(text: String, atMillis: Long): Boolean =
        when (val result = enqueueEntry(text, atMillis)) {
            is AgentInterjectionEnqueue.Accepted -> !result.evictedOldest
            is AgentInterjectionEnqueue.Rejected -> false
        }

    /**
     * Appends [text] and reports the stable id it was stored under.
     *
     * Blank or over-long text is rejected with a typed reason rather than an exception, so the caller
     * can show the real cause. Eviction of the oldest entry is reported separately from rejection:
     * the new message is always kept, and only the caller decides whether that counts as a loss.
     */
    fun enqueueEntry(text: String, atMillis: Long): AgentInterjectionEnqueue {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return AgentInterjectionEnqueue.Rejected(AgentInterjectionRejectionReason.BLANK_TEXT)
        }
        if (trimmed.length > MAX_CHARS) {
            return AgentInterjectionEnqueue.Rejected(AgentInterjectionRejectionReason.TEXT_TOO_LONG)
        }
        val id = ids.nextId(ID_PREFIX)
        synchronized(lock) {
            var evicted = false
            while (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
                evicted = true
            }
            entries.addLast(Interjection(id, trimmed, atMillis))
            return AgentInterjectionEnqueue.Accepted(id = id, evictedOldest = evicted)
        }
    }

    /**
     * Takes every pending interjection in arrival order and clears the queue.
     *
     * Called exactly once per agent step boundary. The returned list is a snapshot: nothing that is
     * enqueued after this call can have been observed by the step that is about to start.
     *
     * The drained ids are remembered (bounded) so a later retraction of a delivered message reports
     * [AgentInterjectionRejectionReason.ALREADY_DELIVERED] instead of a bare "unknown id".
     */
    fun drainAtStepBoundary(): List<String> = synchronized(lock) {
        if (entries.isEmpty()) return emptyList()
        for (entry in entries) remember(deliveredIds, entry.id)
        val drained = entries.map { it.text }
        entries.clear()
        drained
    }

    /** Read-only snapshot for the UI ("N 条插话待送达"); does not consume anything. */
    fun pending(): List<String> = synchronized(lock) { entries.map { it.text } }

    /** Read-only snapshot with the stable ids the UI needs to retract or edit an entry. */
    fun pendingEntries(): List<PendingInterjection> = synchronized(lock) {
        entries.map { PendingInterjection(it.id, it.text, it.atMillis) }
    }

    /**
     * Removes the not-yet-drained interjection [id], or explains why it cannot be removed.
     *
     * Idempotent: withdrawing an id that was already withdrawn succeeds again, so a retried tap can
     * never turn into an error. A message the loop already drained is refused with
     * [AgentInterjectionRejectionReason.ALREADY_DELIVERED] — undoing a delivered instruction would
     * rewrite a transcript the model has already read.
     */
    fun withdraw(id: String): AgentInterjectionMutation = synchronized(lock) {
        val index = entries.indexOfFirst { it.id == id }
        if (index >= 0) {
            entries.removeAt(index)
            remember(withdrawnIds, id)
            return AgentInterjectionMutation.Withdrawn(id)
        }
        when {
            id in withdrawnIds -> AgentInterjectionMutation.Withdrawn(id)
            id in deliveredIds ->
                AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.ALREADY_DELIVERED)
            else -> AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.UNKNOWN)
        }
    }

    /**
     * Replaces the text of the not-yet-drained interjection [id], keeping its id and its place.
     *
     * Ordering is deliberately preserved: an edited instruction is the same instruction the user
     * typed, not a new one, so it must not be promoted or demoted in the queue. Editing the same id
     * with the same text again is a no-op success.
     */
    fun edit(id: String, text: String): AgentInterjectionMutation {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.BLANK_TEXT)
        }
        if (trimmed.length > MAX_CHARS) {
            return AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.TEXT_TOO_LONG)
        }
        synchronized(lock) {
            val index = entries.indexOfFirst { it.id == id }
            if (index >= 0) {
                entries[index] = entries[index].copy(text = trimmed)
                return AgentInterjectionMutation.Edited(id, trimmed)
            }
            return when {
                id in withdrawnIds ->
                    AgentInterjectionMutation.Rejected(
                        AgentInterjectionRejectionReason.ALREADY_WITHDRAWN
                    )
                id in deliveredIds ->
                    AgentInterjectionMutation.Rejected(
                        AgentInterjectionRejectionReason.ALREADY_DELIVERED
                    )
                else -> AgentInterjectionMutation.Rejected(AgentInterjectionRejectionReason.UNKNOWN)
            }
        }
    }

    /** True when nothing is waiting. */
    fun isEmpty(): Boolean = synchronized(lock) { entries.isEmpty() }

    /** One buffered message plus the monotonic time it arrived. */
    private data class Interjection(val id: String, val text: String, val atMillis: Long)

    private fun remember(ring: ArrayDeque<String>, id: String) {
        ring.addLast(id)
        while (ring.size > MAX_TRACKED_IDS) ring.removeFirst()
    }

    companion object {
        /** Bounded like the rest of the loop's user-supplied inputs. */
        const val MAX_ENTRIES: Int = 5

        /** Longer text is rejected rather than truncated, so the model never sees a half sentence. */
        const val MAX_CHARS: Int = 2_000

        /** How many retracted/delivered ids stay distinguishable; older ones fall back to unknown. */
        const val MAX_TRACKED_IDS: Int = 64

        /** Id prefix; keeps retraction ids in the runtime's `prefix-uuid` id family. */
        const val ID_PREFIX: String = "ij"
    }
}

/** One still-undelivered interjection, addressed by its stable id rather than by its text. */
data class PendingInterjection(
    val id: String,
    val text: String,
    val atMillis: Long
)

/** Typed outcome of an append; eviction is reported separately from rejection. */
sealed interface AgentInterjectionEnqueue {
    data class Accepted(val id: String, val evictedOldest: Boolean) : AgentInterjectionEnqueue

    data class Rejected(val reason: AgentInterjectionRejectionReason) : AgentInterjectionEnqueue
}

/** Typed outcome of a withdraw/edit against the buffer. */
sealed interface AgentInterjectionMutation {
    data class Withdrawn(val interjectionId: String) : AgentInterjectionMutation

    data class Edited(val interjectionId: String, val text: String) : AgentInterjectionMutation

    data class Rejected(val reason: AgentInterjectionRejectionReason) : AgentInterjectionMutation
}

/** Why a retraction could not be applied; each maps to a distinct user-facing command error. */
enum class AgentInterjectionRejectionReason {
    /** No such id was ever buffered for this run (dropped, cleared, or never existing). */
    UNKNOWN,

    /** The loop already took this message at a step boundary; it is part of the transcript. */
    ALREADY_DELIVERED,

    /** The same id was already withdrawn; an edit can no longer target it. */
    ALREADY_WITHDRAWN,

    /** Empty or whitespace-only text is never delivered to the model. */
    BLANK_TEXT,

    /** Longer than [AgentInterjectionQueue.MAX_CHARS]; rejected rather than truncated. */
    TEXT_TOO_LONG
}
