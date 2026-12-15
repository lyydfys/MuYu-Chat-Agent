package com.muyuchat.core.modelstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ModelShardSetTest {
    @Test
    fun sumsEveryShardOfOneSplitModel() {
        val dir = Files.createTempDirectory("shard-set").toFile()
        val sizes = mapOf(
            "Qwen4-35B-A3B-UD-IQ1_S-00001-of-00002.gguf" to 10L * GB,
            "Qwen4-35B-A3B-UD-IQ1_S-00002-of-00002.gguf" to 9L * GB
        )

        val total = ModelShardSet.totalBytes(
            File(dir, "Qwen4-35B-A3B-UD-IQ1_S-00001-of-00002.gguf")
        ) { sizes[it.name] ?: MISSING }

        assertEquals(19L * GB, total)
    }

    @Test
    fun singleFileModelKeepsItsOwnSize() {
        val dir = Files.createTempDirectory("shard-single").toFile()

        val total = ModelShardSet.totalBytes(File(dir, "Qwen3.5-4B-Q4_K_M.gguf")) { 3L * GB }

        assertEquals(3L * GB, total)
    }

    @Test
    fun missingShardFallsBackToTheImportedShardInsteadOfInventingASum() {
        val dir = Files.createTempDirectory("shard-broken").toFile()
        val sizes = mapOf("Qwen4-00001-of-00002.gguf" to 10L * GB)

        val total = ModelShardSet.totalBytes(File(dir, "Qwen4-00001-of-00002.gguf")) {
            sizes[it.name] ?: MISSING
        }

        assertEquals(10L * GB, total)
    }

    @Test
    fun shardFilesListsEveryMemberAndCompletenessRequiresAllPresent() {
        val dir = Files.createTempDirectory("shard-members").toFile()
        val first = File(dir, "Qwen4-P128-00001-of-00002.gguf").apply { writeText("a") }
        val second = File(dir, "Qwen4-P128-00002-of-00002.gguf")

        assertEquals(listOf(first, second), ModelShardSet.shardFiles(first))
        assertFalse(ModelShardSet.isCompleteSet(first))

        second.writeText("b")
        assertTrue(ModelShardSet.isCompleteSet(first))
    }

    @Test
    fun singleFileIsItsOwnCompleteSet() {
        val dir = Files.createTempDirectory("shard-single-complete").toFile()
        val only = File(dir, "Qwen3.5-4B-Q4_K_M.gguf").apply { writeText("a") }

        assertEquals(listOf(only), ModelShardSet.shardFiles(only))
        assertTrue(ModelShardSet.isCompleteSet(only))
    }

    private companion object {
        const val GB = 1024L * 1024L * 1024L
        const val MISSING = -1L
    }
}
