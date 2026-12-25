package com.muyuchat.core.modelstore

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

class ManagedGgufRecoveryTest {
    @Test
    fun changingDirectoryDefersMigrationWithoutPublishingAnUnstableMapping() {
        var attempts = 0
        val original = listOf(manifest(path = File("original.gguf")))
        val deferred = reconcileStableSnapshot({ attempts++; null }, { original })
        assertEquals(3, attempts)
        assertEquals(original, deferred.models)
        assertTrue(deferred.idMapping.isEmpty())
        assertTrue(deferred.diagnostics.isNotEmpty())
        val stable = ModelIdentityReconciliation(original, mapOf("old" to "new"), emptyList())
        assertEquals(stable, reconcileStableSnapshot({ stable }, { error("must not fall back") }))
    }

    @Test
    fun recoveredFingerprintOnlyMatchesItsOwnUnchangedManagedFiles() {
        val root = Files.createTempDirectory("recovered-preflight").toFile()
        val file = writeGguf(File(root, "target.gguf"))
        val fingerprint = fastManagedRecoveryFingerprint(root, listOf(file))
        assertTrue(matchesRecoveredGguf(root, file, fingerprint))
        assertTrue(!matchesRecoveredGguf(root, file, "a".repeat(64)))
        assertTrue(!matchesRecoveredGguf(root, writeGguf(File(root, "other.gguf")), fingerprint))
        file.appendBytes(byteArrayOf(1))
        assertTrue(!matchesRecoveredGguf(root, file, fingerprint))
    }

    @Test
    fun nestedGgufIsRecoveredWhileRegisteredTopLevelModelIsNotDuplicated() {
        val root = Files.createTempDirectory("managed-gguf-recovery").toFile()
        val registered = writeGguf(File(root, "registered.gguf"))
        val nested = writeGguf(
            File(File(root, "qwen35_4b_geniex_q4").apply { mkdirs() }, "Qwen3.5-4B-Q4_0.gguf")
        )
        val existing = manifest(path = registered)

        val recovered = findRecoverableManagedGgufFiles(root, listOf(existing))

        assertEquals(listOf(nested.canonicalPath), recovered.map { it.file.canonicalPath })
        assertEquals("qwen3", recovered.single().metadata.architecture)
        assertEquals("Q4_0", recovered.single().metadata.quant)
    }

    @Test
    fun recoveryIgnoresProjectorsStagingArtifactsInvalidFilesAndNonPrimaryShards() {
        val root = Files.createTempDirectory("managed-gguf-filter").toFile()
        val projector = writeGguf(File(root, "mmproj-model-f16.gguf"), architecture = "clip")
        File(root, "broken.gguf").writeText("not a GGUF")
        val staging = File(root, ".importing-00000000-0000-0000-0000-000000000001").apply { mkdirs() }
        writeGguf(File(staging, "unfinished.gguf"))
        val firstShard = writeGguf(File(root, "Qwen3.5-00001-of-00002.gguf"))
        writeGguf(File(root, "Qwen3.5-00002-of-00002.gguf"))
        val boundProjector = manifest(path = File(root, "missing-main.gguf")).copy(
            visionProjectorPath = projector.absolutePath
        )

        val recovered = findRecoverableManagedGgufFiles(root, listOf(boundProjector))

        assertEquals(listOf(firstShard.canonicalPath), recovered.map { it.file.canonicalPath })
    }

    @Test
    fun oneMalformedManifestEntryDoesNotEmptyTheValidCatalog() {
        val valid = manifest(File("model.gguf"))
        val persisted = JSONArray()
            .put(valid.toJson())
            .put("not an object")
            .put(JSONObject())

        val parsed = parsePersistedModelManifest(persisted.toString())

        assertEquals(valid, parsed.first())
        assertEquals(3, parsed.size)
        assertTrue(parsed.drop(1).all { it.integrityState == ModelIntegrityState.DAMAGED })
        assertTrue(parsed.drop(1).all { !it.diagnostic.isNullOrBlank() })
    }

    @Test
    fun passiveRecoveryFingerprintHashesMetadataButDoesNotReadWeightContents() {
        val root = Files.createTempDirectory("managed-fast-fingerprint").toFile()
        val bundle = File(root, "qwen35_4b_mnn_bundle").apply { mkdirs() }
        val weight = File(bundle, "llm.mnn.weight").apply { writeText("AAAA") }
        val config = File(bundle, "config.json").apply { writeText("{\"v\":1}") }
        val stableTime = System.currentTimeMillis() - 60_000L
        assertTrue(weight.setLastModified(stableTime))
        assertTrue(config.setLastModified(stableTime))
        val weightTime = weight.lastModified()
        val configTime = config.lastModified()

        val initial = fastManagedRecoveryFingerprint(root, listOf(weight, config))
        weight.writeText("BBBB")
        assertTrue(weight.setLastModified(weightTime))
        val weightContentChanged = fastManagedRecoveryFingerprint(root, listOf(weight, config))
        config.writeText("{\"v\":2}")
        assertTrue(config.setLastModified(configTime))
        val metadataContentChanged = fastManagedRecoveryFingerprint(root, listOf(weight, config))

        assertTrue(isFastRecoveryFingerprint(initial))
        assertEquals(64, initial.length)
        assertEquals(initial, weightContentChanged)
        assertTrue(metadataContentChanged != weightContentChanged)
    }

    @Test
    fun sameMainDigestWithDifferentProjectorsRemainsDistinct() {
        val plain = manifest(File("plain.gguf")).copy(
            sha256 = "a".repeat(64),
            sizeBytes = 42L,
            createdAt = 20L
        )
        val bound = manifest(File("bound-copy.gguf")).copy(
            sha256 = "a".repeat(64),
            sizeBytes = 42L,
            createdAt = 10L,
            visionProjectorPath = File("mmproj-model-f16.gguf").absolutePath,
            visionProjectorFileName = "mmproj-model-f16.gguf",
            visionProjectorSizeBytes = 9L,
            visionProjectorSha256 = "b".repeat(64)
        )

        val merged = deduplicateEquivalentModelRecordsForCatalog(listOf(plain, bound))

        assertEquals(2, merged.size)
        assertTrue(merged.any { it.id == plain.id && !it.hasVisionProjector })
        assertTrue(merged.any { it.id == bound.id && it.visionProjectorPath == bound.visionProjectorPath })
    }

    @Test
    fun differentDigestsAreNeverCollapsedByDisplayNameOrSize() {
        val first = manifest(File("same-name.gguf")).copy(sha256 = "a".repeat(64), sizeBytes = 42L)
        val second = manifest(File("same-name-copy.gguf")).copy(sha256 = "b".repeat(64), sizeBytes = 42L)

        val merged = deduplicateEquivalentModelRecordsForCatalog(listOf(first, second))

        assertEquals(2, merged.size)
    }

    @Test
    fun sameCanonicalPathDoesNotStealOlderProjector() {
        val modelPath = File("same-model.gguf").absoluteFile
        val newerPlain = manifest(modelPath).copy(
            id = "newer-plain",
            sha256 = "a".repeat(64),
            sizeBytes = 42L,
            createdAt = 20L
        )
        val olderBound = manifest(File(modelPath.parentFile, ".\\same-model.gguf")).copy(
            id = "older-bound",
            sha256 = "a".repeat(64),
            sizeBytes = 42L,
            createdAt = 10L,
            visionProjectorPath = File("mmproj-model-f16.gguf").absolutePath,
            visionProjectorFileName = "mmproj-model-f16.gguf",
            visionProjectorSizeBytes = 9L,
            visionProjectorSha256 = "b".repeat(64)
        )

        val merged = deduplicateModelRecordsByCanonicalPath(listOf(newerPlain, olderBound))

        assertEquals(2, merged.size)
        assertTrue(merged.any { it.id == "newer-plain" && !it.hasVisionProjector })
        assertTrue(merged.any { it.id == "older-bound" && it.visionProjectorPath == olderBound.visionProjectorPath })
    }

    @Test
    fun differentPathsWithSameDisplayNameAreNotCollapsedByPathDeduplication() {
        val first = manifest(File("one\\same-name.gguf")).copy(displayName = "same-name")
        val second = manifest(File("two\\same-name.gguf")).copy(displayName = "same-name")

        val merged = deduplicateModelRecordsByCanonicalPath(listOf(first, second))

        assertEquals(2, merged.size)
    }

    @Test
    fun incompleteSplitSetIsNotRecoveredButCompleteSetIs() {
        val root = Files.createTempDirectory("managed-split-complete").toFile()
        val first = writeGguf(File(root, "Qwen4-P128-00001-of-00002.gguf"))

        assertEquals(
            emptyList<String>(),
            findRecoverableManagedGgufFiles(root, emptyList()).map { it.file.canonicalPath }
        )

        writeGguf(File(root, "Qwen4-P128-00002-of-00002.gguf"))
        val recovered = findRecoverableManagedGgufFiles(root, emptyList())
        assertEquals(listOf(first.canonicalPath), recovered.map { it.file.canonicalPath })
    }

    @Test
    fun expertCountsSurviveManifestJsonRoundTrip() {
        val pruned = manifest(File("pruned.gguf")).copy(expertCount = 128, expertUsedCount = 8)
        val parsed = ModelManifest.fromJson(pruned.toJson())
        assertEquals(128, parsed.expertCount)
        assertEquals(8, parsed.expertUsedCount)

        val legacy = ModelManifest.fromJson(manifest(File("legacy.gguf")).toJson())
        assertEquals(null, legacy.expertCount)
        assertEquals(null, legacy.expertUsedCount)
    }

    @Test
    fun recoveryFingerprintCoversEveryShardOfASet() {
        val root = Files.createTempDirectory("managed-split-fingerprint").toFile()
        val first = writeGguf(File(root, "Qwen4-P128-00001-of-00002.gguf"))
        val second = writeGguf(File(root, "Qwen4-P128-00002-of-00002.gguf"))

        val setFingerprint = fastManagedRecoveryFingerprint(root, ModelShardSet.shardFiles(first))
        val singleFingerprint = fastManagedRecoveryFingerprint(root, listOf(first))
        assertTrue(setFingerprint != singleFingerprint)

        second.writeText("changed")
        assertTrue(fastManagedRecoveryFingerprint(root, ModelShardSet.shardFiles(first)) != setFingerprint)
    }

    @Test
    fun legacyGgufRecordGainsExpertMetadataWithoutRereadingKnownOnes() {
        val root = Files.createTempDirectory("gguf-expert-backfill").toFile()
        val prunedFile = writeGguf(File(root, "pruned.gguf"), architecture = "qwen4exp", expertCount = 128)
        val legacy = manifest(prunedFile)
        val alreadyKnown = manifest(File(root, "full.gguf")).copy(expertCount = 256, expertUsedCount = 8)
        var reads = 0

        val backfilled = backfillGgufExpertMetadata(listOf(legacy, alreadyKnown)) {
            reads++
            GgufMetadataReader.read(it)
        }

        assertEquals(128, backfilled[0].expertCount)
        assertEquals(8, backfilled[0].expertUsedCount)
        assertEquals(256, backfilled[1].expertCount)
        assertEquals(1, reads)
    }

    @Test
    fun backfillIgnoresMissingFilesDenseGgufsAndNonLlamaRuntimes() {
        val root = Files.createTempDirectory("gguf-expert-skip").toFile()
        val dense = manifest(writeGguf(File(root, "dense.gguf"), architecture = "qwen3"))
        val mnn = manifest(File(root, "bundle")).copy(runtime = ChatModelRuntime.MNN)

        val backfilled = backfillGgufExpertMetadata(
            listOf(manifest(File(root, "missing.gguf")), dense, mnn)
        )

        assertTrue(backfilled.all { it.expertCount == null })
    }

    private fun manifest(path: File): ModelManifest = ModelManifest(
        id = "model-${path.name}",
        displayName = path.nameWithoutExtension,
        path = path.absolutePath,
        runtime = ChatModelRuntime.LLAMA_CPP,
        source = ModelSource.LOCAL,
        fileName = path.name,
        sizeBytes = path.length(),
        sha256 = "0".repeat(64),
        createdAt = 123L
    )

    private fun writeGguf(
        file: File,
        architecture: String = "qwen3",
        fileType: Int = 2,
        expertCount: Int? = null,
        expertUsedCount: Int = 8
    ): File = file.apply {
        parentFile?.mkdirs()
        writeBytes(ByteArrayOutputStream().apply {
            write("GGUF".toByteArray(Charsets.US_ASCII))
            writeU32(3)
            writeU64(0)
            writeU64(if (expertCount == null) 2L else 4L)
            writeString("general.architecture")
            writeU32(8)
            writeString(architecture)
            writeString("general.file_type")
            writeU32(4)
            writeU32(fileType)
            if (expertCount != null) {
                writeString("$architecture.expert_count")
                writeU32(4)
                writeU32(expertCount)
                writeString("$architecture.expert_used_count")
                writeU32(4)
                writeU32(expertUsedCount)
            }
        }.toByteArray())
    }

    private fun ByteArrayOutputStream.writeString(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeU64(bytes.size.toLong())
        write(bytes)
    }

    private fun ByteArrayOutputStream.writeU32(value: Int) {
        repeat(4) { shift -> write((value shr (shift * 8)) and 0xff) }
    }

    private fun ByteArrayOutputStream.writeU64(value: Long) {
        repeat(8) { shift -> write(((value shr (shift * 8)) and 0xff).toInt()) }
    }
}
