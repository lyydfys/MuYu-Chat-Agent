package com.muyuchat.mca.storage

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImageModelStorageRelocatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `relocate moves model bundles bidirectionally updates catalog and excludes native so files`() {
        val internalRoot = tempFolder.newFolder("internal_image_models")
        val externalRoot = tempFolder.newFolder("external_download_mca_models")
        val store = ModelStorageLocationStore(
            appContext = null,
            prefsOverride = null,
            internalRootOverride = internalRoot,
            externalRootOverride = externalRoot,
            permissionChecker = { true }
        )

        val bundleDir = File(internalRoot, "bundle-sd15").apply { mkdirs() }
        val unetFile = File(bundleDir, "unet.mnn").apply { writeBytes(ByteArray(4096) { (it * 7).toByte() }) }
        val clipFile = File(bundleDir, "clip.mnn").apply { writeBytes("clip-weights-payload".toByteArray()) }
        val nativeLibDir = File(internalRoot, "lib/arm64-v8a").apply { mkdirs() }
        val excludedSo = File(nativeLibDir, "libmca_mnn_native.so").apply { writeBytes("ELF-NATIVE".toByteArray()) }
        val topLevelSo = File(internalRoot, "libqnn_helper.so").apply { writeBytes("ELF-TOP".toByteArray()) }

        var committedFrom: File? = null
        var committedTo: File? = null
        val relocator = ImageModelStorageRelocator(store)

        val moveExternal = relocator.relocate(
            targetMode = ModelStorageMode.EXTERNAL_DOWNLOADS,
            onCommitCatalogRewrite = { from, to ->
                committedFrom = from
                committedTo = to
                1
            }
        )

        assertEquals(2, moveExternal.movedFileCount)
        assertEquals(1, moveExternal.updatedCatalogRecords)
        assertEquals(ModelStorageMode.EXTERNAL_DOWNLOADS, store.currentMode())
        assertEquals(externalRoot.canonicalPath, store.activeImageModelsDir().canonicalPath)
        assertEquals(internalRoot.canonicalPath, committedFrom?.canonicalPath)
        assertEquals(externalRoot.canonicalPath, committedTo?.canonicalPath)

        val relocatedUnet = File(externalRoot, "bundle-sd15/unet.mnn")
        val relocatedClip = File(externalRoot, "bundle-sd15/clip.mnn")
        assertTrue(relocatedUnet.isFile)
        assertTrue(relocatedClip.isFile)
        assertEquals(4096L, relocatedUnet.length())
        assertFalse("Old model file must be cleaned up after verified commit", unetFile.exists())
        assertFalse("Old clip file must be cleaned up after verified commit", clipFile.exists())
        assertFalse(
            "Moving journal must be removed after commit",
            File(externalRoot, ImageModelStorageRelocator.JOURNAL_FILE_NAME).exists()
        )
        assertFalse(
            "Staging folder must be removed after commit",
            File(externalRoot, ImageModelStorageRelocator.STAGING_DIR_NAME).exists()
        )

        // Native binaries must stay strictly in internal storage and never migrate to public Downloads.
        assertTrue(excludedSo.isFile)
        assertTrue(topLevelSo.isFile)
        assertFalse(File(externalRoot, "lib/arm64-v8a/libmca_mnn_native.so").exists())
        assertFalse(File(externalRoot, "libqnn_helper.so").exists())

        // Migrate back to app-private internal storage.
        val moveInternal = relocator.relocate(
            targetMode = ModelStorageMode.INTERNAL_APP_PRIVATE,
            onCommitCatalogRewrite = { _, _ -> 1 }
        )
        assertEquals(2, moveInternal.movedFileCount)
        assertEquals(ModelStorageMode.INTERNAL_APP_PRIVATE, store.currentMode())
        assertEquals(internalRoot.canonicalPath, store.activeImageModelsDir().canonicalPath)
        assertTrue(File(internalRoot, "bundle-sd15/unet.mnn").isFile)
        assertTrue(File(internalRoot, "bundle-sd15/clip.mnn").isFile)
        assertFalse(relocatedUnet.exists())
    }

    @Test
    fun `relocate failure before commit preserves source files and rolls back staging`() {
        val internalRoot = tempFolder.newFolder("internal_fail")
        val externalRoot = tempFolder.newFolder("external_fail")
        val store = ModelStorageLocationStore(
            appContext = null,
            prefsOverride = null,
            internalRootOverride = internalRoot,
            externalRootOverride = externalRoot,
            permissionChecker = { true }
        )

        val modelFile = File(internalRoot, "model-safeguard.gguf").apply {
            writeBytes("important-weights".toByteArray())
        }
        val relocator = ImageModelStorageRelocator(store)

        try {
            relocator.relocate(
                targetMode = ModelStorageMode.EXTERNAL_DOWNLOADS,
                onCommitCatalogRewrite = { _, _ ->
                    throw IllegalStateException("Simulated catalog write failure")
                }
            )
            fail("Expected simulated catalog failure to throw")
        } catch (_: IllegalStateException) {
            // expected
        }

        // Source file must remain completely untouched, and mode must remain INTERNAL_APP_PRIVATE.
        assertTrue(modelFile.isFile)
        assertEquals("important-weights", modelFile.readText())
        assertEquals(ModelStorageMode.INTERNAL_APP_PRIVATE, store.currentMode())
        assertFalse(File(externalRoot, ImageModelStorageRelocator.JOURNAL_FILE_NAME).exists())
        assertFalse(File(externalRoot, ImageModelStorageRelocator.STAGING_DIR_NAME).exists())
    }

    @Test
    fun `recoverInterruptedRelocation cleans leftover journal and staging without deleting intact models`() {
        val root = tempFolder.newFolder("crash_recovery")
        val intactModel = File(root, "bundle-a/unet.mnn").apply {
            parentFile?.mkdirs()
            writeBytes("intact".toByteArray())
        }
        val stagingFile = File(root, "${ImageModelStorageRelocator.STAGING_DIR_NAME}/bundle-a/partial.tmp").apply {
            parentFile?.mkdirs()
            writeBytes("partial".toByteArray())
        }
        val journal = File(root, ImageModelStorageRelocator.JOURNAL_FILE_NAME).apply {
            writeText("{}")
        }

        val cleaned = ImageModelStorageRelocator.recoverInterruptedRelocation(root)

        assertEquals(2, cleaned)
        assertFalse(stagingFile.exists())
        assertFalse(journal.exists())
        assertTrue(intactModel.isFile)
    }

    @Test
    fun `relocate to external fails fast when storage access permission is absent`() {
        val internalRoot = tempFolder.newFolder("no_perm_internal")
        val externalRoot = tempFolder.newFolder("no_perm_external")
        val store = ModelStorageLocationStore(
            appContext = null,
            prefsOverride = null,
            internalRootOverride = internalRoot,
            externalRootOverride = externalRoot,
            permissionChecker = { false }
        )
        val relocator = ImageModelStorageRelocator(store)
        try {
            relocator.relocate(
                targetMode = ModelStorageMode.EXTERNAL_DOWNLOADS,
                onCommitCatalogRewrite = { _, _ -> 0 }
            )
            fail("Expected IllegalStateException without permission")
        } catch (_: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun `relocate migrates companion lora upscaler and TI categories creates nomedia and rewrites TI manifest`() {
        val internalRoot = tempFolder.newFolder("cmp_internal")
        val externalRoot = tempFolder.newFolder("cmp_external")
        val store = ModelStorageLocationStore(
            appContext = null,
            prefsOverride = null,
            internalRootOverride = internalRoot,
            externalRootOverride = externalRoot,
            permissionChecker = { true }
        )

        File(internalRoot, "sd15/model.qnn").apply {
            parentFile?.mkdirs()
            writeBytes("qnn-weights".toByteArray())
        }
        val tiInternal = store.internalCategoryDir(ModelStorageCategory.IMAGE_TEXTUAL_INVERSIONS).apply { mkdirs() }
        val tiArtifact = File(tiInternal, "abc-ti.safetensors").apply { writeBytes("ti-bytes".toByteArray()) }
        File(tiInternal, ".store.lock").writeText("lock")
        File(tiInternal, "records.json").writeText(
            JSONObject()
                .put("version", 2)
                .put(
                    "records",
                    org.json.JSONArray().put(
                        JSONObject()
                            .put("id", "11111111-1111-1111-1111-111111111111")
                            .put("trigger", "hero")
                            .put("fileName", tiArtifact.name)
                            .put("path", tiArtifact.canonicalPath)
                            .put("sha256", "0".repeat(64))
                            .put("sizeBytes", tiArtifact.length())
                    )
                )
                .toString()
        )
        val loraInternal = store.internalCategoryDir(ModelStorageCategory.IMAGE_LORAS).apply { mkdirs() }
        File(loraInternal, "lora-1.safetensors").writeBytes("lora-data".toByteArray())
        val upscalerInternal = store.internalCategoryDir(ModelStorageCategory.IMAGE_UPSCALERS).apply { mkdirs() }
        File(upscalerInternal, "up-1.pth").writeBytes("upscaler-data".toByteArray())

        val relocator = ImageModelStorageRelocator(store)
        val result = relocator.relocate(
            targetMode = ModelStorageMode.EXTERNAL_DOWNLOADS,
            onCommitCatalogRewrite = { _, _ -> 1 }
        )

        assertEquals(5, result.movedFileCount)
        assertTrue(File(externalRoot, ImageModelStorageRelocator.NOMEDIA_FILE_NAME).isFile)
        val loraExt = store.externalCategoryDir(ModelStorageCategory.IMAGE_LORAS)
        val upExt = store.externalCategoryDir(ModelStorageCategory.IMAGE_UPSCALERS)
        val tiExt = store.externalCategoryDir(ModelStorageCategory.IMAGE_TEXTUAL_INVERSIONS)
        assertTrue(File(loraExt, "lora-1.safetensors").isFile)
        assertTrue(File(upExt, "up-1.pth").isFile)
        assertTrue(File(tiExt, "abc-ti.safetensors").isFile)
        assertTrue(File(tiInternal, ".store.lock").isFile)
        assertFalse(File(tiExt, ".store.lock").exists())

        val movedManifest = JSONObject(File(tiExt, "records.json").readText())
        val movedTiPath = movedManifest.getJSONArray("records").getJSONObject(0).getString("path")
        assertEquals(File(tiExt, "abc-ti.safetensors").canonicalPath, movedTiPath)
    }

    @Test
    fun `relocate rejects insufficient free space with 256MB margin and rejects case collisions`() {
        val internalRoot = tempFolder.newFolder("guard_internal")
        val externalRoot = tempFolder.newFolder("guard_external")
        val store = ModelStorageLocationStore(
            appContext = null,
            prefsOverride = null,
            internalRootOverride = internalRoot,
            externalRootOverride = externalRoot,
            permissionChecker = { true }
        )

        val payload = File(internalRoot, "large.gguf").apply { writeBytes("0123456789".toByteArray()) }
        val insufficientRelocator = ImageModelStorageRelocator(
            locationStore = store,
            minFreeMarginBytes = 256L * 1024L * 1024L,
            usableSpaceProvider = { 100L * 1024L * 1024L }
        )
        try {
            insufficientRelocator.relocate(
                targetMode = ModelStorageMode.EXTERNAL_DOWNLOADS,
                onCommitCatalogRewrite = { _, _ -> 0 }
            )
            fail("Expected free space guard to reject move")
        } catch (err: IllegalStateException) {
            assertTrue(err.message.orEmpty().contains("Insufficient free space"))
        }
        assertTrue(payload.isFile)

        try {
            ImageModelStorageRelocator.validateNoCaseInsensitiveCollisions(
                category = ModelStorageCategory.IMAGE_MODELS,
                relativePaths = listOf("sdxl/Model.safetensors", "sdxl/model.safetensors")
            )
            fail("Expected case-insensitive collision failure")
        } catch (err: IllegalStateException) {
            assertTrue(err.message.orEmpty().contains("collision"))
        }
    }

    @Test
    fun `relocate resumes from crash staging without recopying verified staged files`() {
        val internalRoot = tempFolder.newFolder("resume_internal")
        val externalRoot = tempFolder.newFolder("resume_external")
        val store = ModelStorageLocationStore(
            appContext = null,
            prefsOverride = null,
            internalRootOverride = internalRoot,
            externalRootOverride = externalRoot,
            permissionChecker = { true }
        )
        val firstPayload = "first-chunk-already-staged".toByteArray()
        File(internalRoot, "first.bin").writeBytes(firstPayload)
        File(internalRoot, "second.bin").writeBytes("second-chunk-remaining".toByteArray())

        // Simulate crash leftover: valid .moving.json + verified first.bin in .staging/
        val staging = File(externalRoot, ImageModelStorageRelocator.STAGING_DIR_NAME).apply { mkdirs() }
        File(staging, "first.bin").writeBytes(firstPayload)
        File(externalRoot, ImageModelStorageRelocator.JOURNAL_FILE_NAME).writeText(
            JSONObject()
                .put("version", 2)
                .put("sourceRoot", internalRoot.canonicalPath)
                .put("targetRoot", externalRoot.canonicalPath)
                .put("targetMode", ModelStorageMode.EXTERNAL_DOWNLOADS.wireName)
                .put("entries", org.json.JSONArray())
                .toString()
        )

        val relocator = ImageModelStorageRelocator(store)
        assertEquals(ModelStorageMode.EXTERNAL_DOWNLOADS, relocator.inspectPendingRelocationMode())
        val resumed = relocator.resumePendingRelocationIfAny(
            onCommitCatalogRewrite = { _, _ -> 2 }
        )!!
        assertEquals(2, resumed.movedFileCount)
        assertEquals(1, resumed.reusedExistingCount)
        assertTrue(File(externalRoot, "first.bin").isFile)
        assertTrue(File(externalRoot, "second.bin").isFile)
        assertFalse(File(internalRoot, "first.bin").exists())
        assertFalse(File(internalRoot, "second.bin").exists())
    }
}
