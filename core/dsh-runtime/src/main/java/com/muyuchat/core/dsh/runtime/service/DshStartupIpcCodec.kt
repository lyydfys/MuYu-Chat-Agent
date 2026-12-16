package com.muyuchat.core.dsh.runtime.service

import com.muyuchat.core.dsh.contract.startup.DshStartupEvent
import com.muyuchat.core.dsh.contract.startup.DshStartupProgress
import com.muyuchat.core.dsh.contract.startup.DshStartupStage

/**
 * Pure wire rules of the startup timeline push ([DshRuntimeIpc.MSG_STARTUP_PROGRESS]).
 *
 * Kept free of `android.os.Bundle` so the acceptance and malformed-input rules are JVM-testable.
 * The wire carries only the generation epoch, stage names, clock values and the event list; no
 * path, token, URL or page content ever enters this protocol.
 *
 * The runtime owner's recorder remains the single writer of the timeline. The app-process client
 * only re-applies the same epoch/monotonicity rules so a reordered, duplicated or stale Binder push
 * can neither regress a stage nor write an older generation into a newer one.
 */
internal object DshStartupIpcCodec {

    /** Non-null wire form of one timeline; each field maps one-to-one onto a Bundle key. */
    class Encoded(
        val epoch: Long,
        val stageName: String?,
        val changedAtMillis: Long,
        val eventEpochs: LongArray,
        val eventStageNames: Array<String>,
        val eventAtMillis: LongArray
    )

    fun stageFrom(wire: String?): DshStartupStage? =
        wire?.let { name -> DshStartupStage.entries.firstOrNull { it.name == name } }

    /**
     * Encodes one timeline. Only real generations (epoch > 0) are put on the wire; the default
     * "no generation yet" value is represented by the client's own default and is never pushed.
     */
    fun encode(progress: DshStartupProgress): Encoded = Encoded(
        epoch = progress.epoch,
        stageName = progress.stage?.name,
        changedAtMillis = progress.changedAtMillis,
        eventEpochs = LongArray(progress.events.size) { progress.events[it].epoch },
        eventStageNames = Array(progress.events.size) { progress.events[it].stage.name },
        eventAtMillis = LongArray(progress.events.size) { progress.events[it].atMillis }
    )

    /**
     * Rebuilds one timeline from its wire fields. Returns null when the wire data cannot represent
     * a timeline the owner's recorder actually produces: a non-positive epoch, an unknown stage
     * name, missing/mismatched event arrays, an event from another generation, a backwards or
     * duplicated event order, or a current stage that is not the last recorded event.
     *
     * Null means "ignore this push"; the caller must never substitute a fabricated stage.
     */
    fun decode(
        epoch: Long,
        stageName: String?,
        changedAtMillis: Long,
        eventEpochs: LongArray?,
        eventStageNames: Array<String>?,
        eventAtMillis: LongArray?
    ): DshStartupProgress? {
        if (epoch <= 0L) return null
        if (eventEpochs == null || eventStageNames == null || eventAtMillis == null) return null
        if (eventEpochs.size != eventStageNames.size || eventEpochs.size != eventAtMillis.size) return null
        // One generation records each boundary at most once; a longer list is not an owner timeline.
        if (eventEpochs.size > DshStartupStage.entries.size) return null
        val events = ArrayList<DshStartupEvent>(eventEpochs.size)
        var previousOrdinal = -1
        for (index in eventEpochs.indices) {
            if (eventEpochs[index] != epoch) return null
            val eventStage = stageFrom(eventStageNames[index]) ?: return null
            if (eventStage.ordinal <= previousOrdinal) return null
            previousOrdinal = eventStage.ordinal
            events += DshStartupEvent(epoch = epoch, stage = eventStage, atMillis = eventAtMillis[index])
        }
        val currentStage = if (stageName == null) null else stageFrom(stageName) ?: return null
        // A named stage exists only because that boundary was recorded, and the latest boundary is
        // the current stage. An empty event list with a named stage (or the reverse) is truncated.
        if (currentStage != events.lastOrNull()?.stage) return null
        return DshStartupProgress(
            epoch = epoch,
            stage = currentStage,
            changedAtMillis = changedAtMillis,
            events = events
        )
    }

    /**
     * Applies one decoded push to the client's current timeline.
     *
     * - a newer epoch replaces the whole timeline (a new generation started);
     * - the same epoch is accepted only when the stage advances, never on a duplicate or a
     *   backwards stage;
     * - an older epoch is ignored.
     *
     * Returns the progress to publish, or null when the push must be dropped.
     */
    fun accept(current: DshStartupProgress, incoming: DshStartupProgress): DshStartupProgress? {
        if (incoming.epoch <= 0L) return null
        if (incoming.epoch < current.epoch) return null
        if (incoming.epoch > current.epoch) return incoming
        val currentStage = current.stage ?: return incoming.stage?.let { incoming }
        val incomingStage = incoming.stage ?: return null
        return if (incomingStage.ordinal > currentStage.ordinal) incoming else null
    }
}
