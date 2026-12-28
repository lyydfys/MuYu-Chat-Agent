package com.muyuchat.mca

import com.muyuchat.core.download.ModelRepositoryProvider
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class QwenImage21WeightReuseTest {

    @Test
    fun catalogDerivesVerifiedConvRotAndBaseQ40Specs() {
        val specs = QwenImage21WeightCatalog.allSpecs().associateBy { it.id }
        assertEquals(
            setOf("turbo_convrot", "base_convrot", "base_q4_0"),
            specs.keys
        )

        val turbo = specs.getValue("turbo_convrot")
        assertEquals(3_666_512_176L, turbo.expectedSizeBytes)
        assertEquals("1ea2e40d3cdac4eb06a05bcd0dbeaf67f131ba01d3ed0519708ca61a6efed29e", turbo.sha256)
        assertTrue(turbo.isConvRot)
        assertEquals(8, turbo.defaultSteps)
        assertEquals(1.0, turbo.defaultCfgScale, 1e-9)

        val baseConvRot = specs.getValue("base_convrot")
        assertEquals(3_666_512_184L, baseConvRot.expectedSizeBytes)
        assertEquals("437dd6f82bf156a0fda04e527ed0cb6dbe98d3b1dbbd1c555939e8fddb9c3c40", baseConvRot.sha256)
        assertTrue(baseConvRot.isConvRot)
        assertEquals(20, baseConvRot.defaultSteps)
        assertEquals(4.0, baseConvRot.defaultCfgScale, 1e-9)

        val baseQ40 = specs.getValue("base_q4_0")
        assertEquals(ModelRepositoryProvider.MODELSCOPE, baseQ40.provider)
        assertEquals(4_197_494_816L, baseQ40.expectedSizeBytes)
        assertEquals("8d992dc95dcbf13196a4aca893697fb56a5c9263e19e7b40c898be2cf29e9147", baseQ40.sha256)
        assertEquals(false, baseQ40.isConvRot)
        assertEquals(
            listOf("https://modelscope.cn/models/leejet/Qwen-Image-2.1-GGUF/resolve/master/qwen_image_2.1-Q4_0.gguf"),
            QwenImage21WeightDownloader.resolveCandidateUrls(baseQ40)
        )
        assertEquals(
            listOf(
                "https://hf-mirror.com/${turbo.repoId}/resolve/${turbo.revision}/${turbo.remoteFileName}",
                "https://huggingface.co/${turbo.repoId}/resolve/${turbo.revision}/${turbo.remoteFileName}"
            ),
            QwenImage21WeightDownloader.resolveCandidateUrls(turbo)
        )
    }

    @Test
    fun reuseComponentVerifiesShaAndSurvivesSourceDeletion() {
        val tempRoot = createTempDirectory("qwen-reuse-test").toFile()
        try {
            val bundleA = File(tempRoot, "bundleA").apply { mkdirs() }
            val bundleB = File(tempRoot, "bundleB").apply { mkdirs() }
            val payload = "verified-qwen21-shared-companion".toByteArray(Charsets.UTF_8)
            val sha = sha256Hex(payload)

            val sourceFile = File(bundleA, "qwen_image_2.1_vae_bf16.safetensors")
            sourceFile.writeBytes(payload)

            val wrongTarget = File(bundleB, "wrong.safetensors")
            assertNull(
                ManagedImageComponentReuse.tryReuseComponent(
                    bundleRoots = listOf(bundleA),
                    expectedSizeBytes = payload.size.toLong(),
                    expectedSha256 = "0".repeat(64),
                    targetFile = wrongTarget
                )
            )
            assertTrue(!wrongTarget.exists())

            val validTarget = File(bundleB, "qwen_image_2.1_vae_bf16.safetensors")
            val reusedBytes = ManagedImageComponentReuse.tryReuseComponent(
                bundleRoots = listOf(bundleA),
                expectedSizeBytes = payload.size.toLong(),
                expectedSha256 = sha,
                targetFile = validTarget
            )
            assertEquals(payload.size.toLong(), reusedBytes)
            assertTrue(validTarget.isFile)
            assertTrue(!Files.isSymbolicLink(validTarget.toPath()))

            // Hard link (or copy fallback) keeps target intact after deleting source bundle.
            assertTrue(sourceFile.delete())
            assertEquals(sha, sha256Hex(validTarget.readBytes()))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun optionsRoundTripAndRejectUnknownQwenWeightVariant() {
        val original = LocalImageGenerationOptions(
            qwenWeightVariant = "base_q4_0",
            steps = 20,
            cfgScale = 4.0
        )
        val parsed = LocalImageGenerationOptions.fromJson(original.toJson())
        assertEquals("base_q4_0", parsed.qwenWeightVariant)
        assertEquals("base_q4_0", original.inputAuditJson().optString("qwenWeightVariant"))
        assertEquals("base_q4_0", original.putProductInputNativeParams(JSONObject()).optString("qwenWeightVariant"))

        try {
            LocalImageGenerationOptions.fromJson(JSONObject().put("qwenWeightVariant", "invalid_variant"))
            fail("Expected unknown qwenWeightVariant to be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }

    @Test
    fun legacyConvRotAliasMatchesOnlyExactVariantLength() {
        val turbo = requireNotNull(QwenImage21WeightCatalog.findById("turbo_convrot"))
        val base = requireNotNull(QwenImage21WeightCatalog.findById("base_convrot"))
        val q40 = requireNotNull(QwenImage21WeightCatalog.findById("base_q4_0"))
        assertTrue(QwenImage21WeightCatalog.matchesCandidateFile("dit-convrot.safetensors", turbo.expectedSizeBytes, turbo))
        assertTrue(!QwenImage21WeightCatalog.matchesCandidateFile("dit-convrot.safetensors", turbo.expectedSizeBytes, base))
        assertTrue(QwenImage21WeightCatalog.matchesCandidateFile("dit-convrot.safetensors", base.expectedSizeBytes, base))
        assertTrue(!QwenImage21WeightCatalog.matchesCandidateFile("dit-convrot.safetensors", base.expectedSizeBytes, turbo))
        assertTrue(!QwenImage21WeightCatalog.matchesCandidateFile("dit-convrot.safetensors", q40.expectedSizeBytes, q40))
        assertTrue(QwenImage21WeightCatalog.matchesCandidateFile("dit-base-q4_0.gguf", q40.expectedSizeBytes, q40))
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
