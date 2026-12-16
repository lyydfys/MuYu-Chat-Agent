package com.muyuchat.core.dsh.runtime.service

import com.muyuchat.core.dsh.contract.startup.DshStartupEvent
import com.muyuchat.core.dsh.contract.startup.DshStartupProgress
import com.muyuchat.core.dsh.contract.startup.DshStartupStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Wire rules of the app/runtime startup progress push (`MSG_STARTUP_PROGRESS`) that must hold
 * without a Binder round-trip: only the owner's real generation timeline can be decoded (never a
 * fabricated or truncated stage), and the client accepts only a newer epoch or a forward stage.
 */
class DshStartupIpcCodecTest {

    private fun progress(
        epoch: Long,
        vararg stages: DshStartupStage
    ): DshStartupProgress = progressWithChangedAt(epoch, 2_000L, *stages)

    private fun progressWithChangedAt(
        epoch: Long,
        changedAt: Long,
        vararg stages: DshStartupStage
    ): DshStartupProgress {
        val events = stages.mapIndexed { index, stage ->
            DshStartupEvent(epoch = epoch, stage = stage, atMillis = 1_000L + index)
        }
        return DshStartupProgress(
            epoch = epoch,
            stage = stages.lastOrNull(),
            changedAtMillis = changedAt,
            events = events
        )
    }

    private fun decodeEncoded(encoded: DshStartupIpcCodec.Encoded): DshStartupProgress? =
        DshStartupIpcCodec.decode(
            epoch = encoded.epoch,
            stageName = encoded.stageName,
            changedAtMillis = encoded.changedAtMillis,
            eventEpochs = encoded.eventEpochs,
            eventStageNames = encoded.eventStageNames,
            eventAtMillis = encoded.eventAtMillis
        )

    @Test
    fun everyStageNameRoundTripsThroughTheWire() {
        DshStartupStage.entries.forEach { stage ->
            assertEquals(stage, DshStartupIpcCodec.stageFrom(stage.name))
        }
        assertNull(DshStartupIpcCodec.stageFrom(null))
        assertNull(DshStartupIpcCodec.stageFrom(""))
        assertNull(DshStartupIpcCodec.stageFrom("port_listening"))
    }

    @Test
    fun aFullTimelineRoundTripsWithoutChangingAnyField() {
        val original = progressWithChangedAt(7L, 4_321L, *DshStartupStage.entries.toTypedArray())
        val encoded = DshStartupIpcCodec.encode(original)

        assertEquals(7L, encoded.epoch)
        assertEquals("FIRST_FRAME_RENDERED", encoded.stageName)
        assertEquals(4_321L, encoded.changedAtMillis)
        assertEquals(5, encoded.eventEpochs.size)
        assertEquals(original, decodeEncoded(encoded))
    }

    @Test
    fun aFreshGenerationWithNoRecordedBoundaryIsValidOnTheWire() {
        val fresh = progressWithChangedAt(3L, 500L)
        assertNull(fresh.stage)
        val decoded = decodeEncoded(DshStartupIpcCodec.encode(fresh))
        assertNotNull(decoded)
        assertEquals(fresh, decoded)
        assertEquals(fresh, DshStartupIpcCodec.accept(DshStartupProgress(), decoded!!))
    }

    @Test
    fun a_non_positive_epoch_is_never_a_generation_timeline() {
        assertNull(DshStartupIpcCodec.decode(0L, null, 0L, longArrayOf(), emptyArray(), longArrayOf()))
        assertNull(DshStartupIpcCodec.decode(-1L, null, 0L, longArrayOf(), emptyArray(), longArrayOf()))
        assertNull(DshStartupIpcCodec.accept(DshStartupProgress(), progress(0L)))
    }

    @Test
    fun anUnknownOrInconsistentStageIsRejectedInsteadOfInvented() {
        val valid = DshStartupIpcCodec.encode(progress(1L, DshStartupStage.PORT_LISTENING))

        // Unknown stage name for the current stage or for an event.
        assertNull(
            DshStartupIpcCodec.decode(
                valid.epoch, "SOMETHING_ELSE", valid.changedAtMillis,
                valid.eventEpochs, valid.eventStageNames, valid.eventAtMillis
            )
        )
        assertNull(
            DshStartupIpcCodec.decode(
                valid.epoch, valid.stageName, valid.changedAtMillis,
                valid.eventEpochs, arrayOf("SOMETHING_ELSE"), valid.eventAtMillis
            )
        )

        // Current stage that was never recorded, or a recorded event whose stage is not current.
        assertNull(
            DshStartupIpcCodec.decode(
                valid.epoch, "PLUGINS_LOADED", valid.changedAtMillis,
                valid.eventEpochs, valid.eventStageNames, valid.eventAtMillis
            )
        )
        assertNull(
            DshStartupIpcCodec.decode(
                valid.epoch, null, valid.changedAtMillis,
                valid.eventEpochs, valid.eventStageNames, valid.eventAtMillis
            )
        )
        assertNull(
            DshStartupIpcCodec.decode(
                valid.epoch, valid.stageName, valid.changedAtMillis,
                longArrayOf(), emptyArray(), longArrayOf()
            )
        )
    }

    @Test
    fun truncatedOrForeignEventArraysAreRejected() {
        val valid = DshStartupIpcCodec.encode(
            progress(5L, DshStartupStage.NODE_PROCESS_ALIVE, DshStartupStage.PORT_LISTENING)
        )

        // Missing arrays.
        assertNull(DshStartupIpcCodec.decode(5L, valid.stageName, valid.changedAtMillis, null, null, null))
        // Mismatched lengths.
        assertNull(
            DshStartupIpcCodec.decode(
                5L, valid.stageName, valid.changedAtMillis,
                valid.eventEpochs, valid.eventStageNames, longArrayOf(1_000L)
            )
        )
        // An event from another generation.
        assertNull(
            DshStartupIpcCodec.decode(
                5L, valid.stageName, valid.changedAtMillis,
                longArrayOf(5L, 4L), valid.eventStageNames, valid.eventAtMillis
            )
        )
        // Backwards / duplicated event order.
        assertNull(
            DshStartupIpcCodec.decode(
                5L, valid.stageName, valid.changedAtMillis,
                valid.eventEpochs, arrayOf("PORT_LISTENING", "NODE_PROCESS_ALIVE"), valid.eventAtMillis
            )
        )
        assertNull(
            DshStartupIpcCodec.decode(
                5L, valid.stageName, valid.changedAtMillis,
                valid.eventEpochs, arrayOf("PORT_LISTENING", "PORT_LISTENING"), valid.eventAtMillis
            )
        )
        // A timeline longer than the ordered stage set cannot come from the recorder.
        val tooMany = DshStartupStage.entries.map { it.name }.toTypedArray() + "PORT_LISTENING"
        assertNull(
            DshStartupIpcCodec.decode(
                5L, "PORT_LISTENING", valid.changedAtMillis,
                longArrayOf(5L, 5L, 5L, 5L, 5L, 5L), tooMany,
                longArrayOf(1L, 2L, 3L, 4L, 5L, 6L)
            )
        )
    }

    @Test
    fun theClientAcceptsOnlyANewerEpochOrAForwardStage() {
        val current = progress(7L, DshStartupStage.NODE_PROCESS_ALIVE, DshStartupStage.PORT_LISTENING)

        // Same epoch: duplicate and backwards stages are dropped; a forward boundary is applied.
        assertNull(DshStartupIpcCodec.accept(current, progress(7L, DshStartupStage.NODE_PROCESS_ALIVE, DshStartupStage.PORT_LISTENING)))
        assertNull(DshStartupIpcCodec.accept(current, progress(7L, DshStartupStage.NODE_PROCESS_ALIVE)))
        assertNull(DshStartupIpcCodec.accept(current, progress(7L)))
        val forward = progress(
            7L,
            DshStartupStage.NODE_PROCESS_ALIVE,
            DshStartupStage.PORT_LISTENING,
            DshStartupStage.HTTP_AUTHENTICATED
        )
        assertEquals(forward, DshStartupIpcCodec.accept(current, forward))

        // Older epoch: stale.
        assertNull(DshStartupIpcCodec.accept(current, progress(6L, DshStartupStage.PLUGINS_LOADED)))

        // Newer epoch: replaces the timeline even when its first stage has not been recorded yet.
        val nextGeneration = progress(8L)
        assertEquals(nextGeneration, DshStartupIpcCodec.accept(current, nextGeneration))
        val nextAlive = progress(8L, DshStartupStage.NODE_PROCESS_ALIVE)
        assertEquals(nextAlive, DshStartupIpcCodec.accept(current, nextAlive))

        // A newer epoch may already be further along than the previous one; it still replaces it.
        val nextLoaded = progress(8L, DshStartupStage.PLUGINS_LOADED)
        assertEquals(nextLoaded, DshStartupIpcCodec.accept(current, nextLoaded))
    }
}
