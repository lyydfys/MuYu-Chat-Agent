package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.runtime.run.InterjectionStatus
import com.muyuchat.core.agent.runtime.run.PersistedInterjectionRecord
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileAgentInterjectionStoreTest {

    private fun record(
        id: String,
        runId: String = "run-1",
        status: InterjectionStatus = InterjectionStatus.QUEUED,
        version: Long = 1L,
        createdAt: Long = 1_000L,
        updatedAt: Long = createdAt,
        text: String = "note-$id"
    ) = PersistedInterjectionRecord(
        commandId = "cmd-$id-v$version",
        interjectionId = id,
        version = version,
        chatSessionId = "chat-1",
        taskId = "task-1",
        runId = runId,
        revision = 1L,
        text = text,
        status = status,
        createdAtMillis = createdAt,
        updatedAtMillis = updatedAt
    )

    @Test
    fun persistsAndReloadsUnappliedAcrossRuns() {
        val dir = Files.createTempDirectory("mca-interj-test-").toFile()
        try {
            val store = FileAgentInterjectionStore(dir)
            store.save(record("i-1", runId = "run-a", createdAt = 10L))
            store.save(record("i-2", runId = "run-b", status = InterjectionStatus.CLAIMED, createdAt = 20L))
            store.save(record("i-3", runId = "run-a", status = InterjectionStatus.INCLUDED, createdAt = 5L))

            val reloaded = FileAgentInterjectionStore(dir)
            assertEquals(listOf("i-1", "i-2"), reloaded.listAllUnapplied().map { it.interjectionId })
            assertEquals(listOf("i-1"), reloaded.listUnappliedForRun("run-a").map { it.interjectionId })
            assertEquals(listOf("i-2"), reloaded.listUnappliedForRun("run-b").map { it.interjectionId })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun monotonicGuardPreventsStatusRegressionAndStaleEditOverwrite() {
        val dir = Files.createTempDirectory("mca-interj-mono-").toFile()
        try {
            val store = FileAgentInterjectionStore(dir)
            store.save(record("i-1", version = 2L, text = "v2"))
            store.save(record("i-1", version = 1L, text = "stale-v1"))
            assertEquals("v2", store.findById("i-1")?.text)

            store.save(record("i-1", version = 3L, status = InterjectionStatus.INCLUDED, text = "v3"))
            store.save(record("i-1", version = 4L, status = InterjectionStatus.QUEUED, text = "regress"))
            assertEquals(InterjectionStatus.INCLUDED, store.findById("i-1")?.status)
            assertEquals("v3", store.findById("i-1")?.text)

            store.save(record("i-2", status = InterjectionStatus.REJECTED, text = "rej"))
            store.save(record("i-2", version = 2L, status = InterjectionStatus.QUEUED, text = "revive"))
            assertEquals(InterjectionStatus.REJECTED, store.findById("i-2")?.status)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun trimEvictsTerminalFirstAndRefusesToEvictUnappliedWhenFull() {
        val dir = Files.createTempDirectory("mca-interj-trim-").toFile()
        try {
            val store = FileAgentInterjectionStore(dir, maxRecords = 2)
            store.save(record("t-1", status = InterjectionStatus.INCLUDED, createdAt = 1L))
            store.save(record("u-1", status = InterjectionStatus.QUEUED, createdAt = 2L))
            store.save(record("u-2", status = InterjectionStatus.QUEUED, createdAt = 3L))
            // Terminal record t-1 must be evicted while both unapplied records survive.
            assertNull(store.findById("t-1"))
            assertNotNull(store.findById("u-1"))
            assertNotNull(store.findById("u-2"))

            val failed = store.saveResult(record("u-3", status = InterjectionStatus.QUEUED, createdAt = 4L))
            assertTrue(failed.isFailure)
            assertTrue(failed.exceptionOrNull() is IOException)
            assertTrue(!store.saveChecked(record("u-4", status = InterjectionStatus.QUEUED, createdAt = 5L)))
            assertNotNull(store.lastPersistError)
            assertNull(store.findById("u-3"))
            assertEquals(2, store.listAllUnapplied().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writeFailureRollsBackInMemoryStateAndReportsError() {
        val dir = Files.createTempDirectory("mca-interj-io-").toFile()
        try {
            val store = FileAgentInterjectionStore(dir)
            // Replace target file path with a directory so atomic/replace move fails loudly.
            val target = File(dir, FileAgentInterjectionStore.FILE_NAME)
            assertTrue(target.mkdir())

            val result = store.saveResult(record("i-fail"))
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is IOException)
            assertTrue(!store.saveChecked(record("i-fail-2")))
            assertNotNull(store.lastPersistError)
            assertNull(store.findById("i-fail"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
