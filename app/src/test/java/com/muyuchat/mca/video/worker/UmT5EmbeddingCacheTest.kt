package com.muyuchat.mca.video.worker

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UmT5EmbeddingCacheTest {

    @Test
    fun `scoped directories isolate different encoder fingerprints`() {
        val root = Files.createTempDirectory("mca-umt5-scope").toFile()
        try {
            val d1 = UmT5EmbeddingCache.scopedDirectory(root, "17cf97a5bbbc60a646d6105b832b6f65")
            val d2 = UmT5EmbeddingCache.scopedDirectory(root, "2521d4de0bf9e1cc6549866463ceae85")
            assertNotEquals(d1.name, d2.name)
            assertEquals("enc-17cf97a5bbbc60a6", d1.name)
            assertEquals("enc-2521d4de0bf9e1cc", d2.name)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `prune removes stale temps and evicts oldest entries beyond count and byte budgets`() {
        val root = Files.createTempDirectory("mca-umt5-prune").toFile()
        try {
            val dir = UmT5EmbeddingCache.scopedDirectory(root, "17cf97a5bbbc60a646d6105b832b6f65").apply { mkdirs() }
            val now = 10_000_000L
            val staleTmp = File(dir, "abc.emb.tmp.123").apply {
                writeBytes(ByteArray(10))
                setLastModified(now - 2 * 60 * 60 * 1000L)
            }
            val freshTmp = File(dir, "def.emb.tmp.456").apply {
                writeBytes(ByteArray(10))
                setLastModified(now - 1_000L)
            }
            val oldEmb = File(dir, "01.emb").apply {
                writeBytes(ByteArray(60))
                setLastModified(now - 5_000L)
            }
            val midEmb = File(dir, "02.emb").apply {
                writeBytes(ByteArray(60))
                setLastModified(now - 3_000L)
            }
            val newEmb = File(dir, "03.emb").apply {
                writeBytes(ByteArray(60))
                setLastModified(now - 1_000L)
            }

            UmT5EmbeddingCache.pruneDirectory(
                scopedDir = dir,
                maxBytes = 120L,
                maxEntries = 2,
                nowMs = now,
            )

            assertFalse(staleTmp.exists())
            assertTrue(freshTmp.exists())
            assertFalse(oldEmb.exists())
            assertTrue(midEmb.exists())
            assertTrue(newEmb.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
