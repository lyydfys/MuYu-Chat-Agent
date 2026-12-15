package com.muyuchat.mca.converter

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafeTensorsMnnConverterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `SafeTensorsReader round trips F32 F16 and BF16 tensors and rejects truncated headers`() {
        val validFile = tempFolder.newFile("roundtrip.safetensors")
        val f32Vals = floatArrayOf(1.25f, -3.5f, 0.0f, 42.125f)
        val f16Vals = floatArrayOf(0.5f, -2.0f, 1.5f, 0.25f)
        val bf16Vals = floatArrayOf(3.0f, -1.5f, 0.5f, 8.0f)

        SafeTensorsReader.writeTensors(
            outputFile = validFile,
            tensors = linkedMapOf(
                "t_f32" to SafeTensorData(SafeTensorDType.F32, listOf(2L, 2L), f32Vals),
                "t_f16" to SafeTensorData(SafeTensorDType.F16, listOf(4L), f16Vals),
                "t_bf16" to SafeTensorData(SafeTensorDType.BF16, listOf(2L, 2L), bf16Vals)
            ),
            metadata = mapOf("author" to "mca-test")
        )

        val idx = SafeTensorsReader.readIndex(validFile)
        assertEquals("mca-test", idx.metadata["author"])
        assertEquals(3, idx.tensors.size)

        val readF32 = SafeTensorsReader.readTensorAsFloatArray(validFile, idx, "t_f32")
        val readF16 = SafeTensorsReader.readTensorAsFloatArray(validFile, idx, "t_f16")
        val readBf16 = SafeTensorsReader.readTensorAsFloatArray(validFile, idx, "t_bf16")

        f32Vals.indices.forEach { i -> assertEquals(f32Vals[i], readF32[i], 1e-6f) }
        f16Vals.indices.forEach { i -> assertEquals(f16Vals[i], readF16[i], 1e-3f) }
        bf16Vals.indices.forEach { i -> assertEquals(bf16Vals[i], readBf16[i], 1e-2f) }

        val corrupt = tempFolder.newFile("corrupt.safetensors")
        val header = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(10_000_000L)
            .putLong(0L)
            .array()
        corrupt.writeBytes(header)
        try {
            SafeTensorsReader.readIndex(corrupt)
            fail("Expected corrupt SafeTensors header to fail validation")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `convertToBundle refuses fake MNN output when no valid MNN template exists`() {
        val baseFile = tempFolder.newFile("missing_tpl.safetensors")
        SafeTensorsReader.writeTensors(
            outputFile = baseFile,
            tensors = linkedMapOf(
                "model.diffusion_model.conv_in.weight" to SafeTensorData(
                    SafeTensorDType.F32,
                    listOf(2L, 2L),
                    floatArrayOf(1f, 2f, 3f, 4f)
                )
            )
        )
        val outRoot = tempFolder.newFolder("no_tpl_out")
        val target = File(outRoot, "bundle-no-tpl")
        try {
            SafeTensorsMnnConverter.convertToBundle(
                baseCheckpoint = baseFile,
                targetBundleDir = target,
                bundleDisplayName = "No Template",
                templateBundleDir = null
            )
            fail("Expected SafeTensorsMissingTemplateException when no MNN graph template exists")
        } catch (expected: SafeTensorsMissingTemplateException) {
            assertEquals(SafeTensorsArch.SD15, expected.arch)
        }
        assertFalse(target.exists())
    }

    @Test
    fun `convertToBundle fuses multiple LoRAs cleanly and forwards clipSkip and quantBits to native rewriter`() {
        val baseFile = tempFolder.newFile("base_sdxl.safetensors")
        val loraA = tempFolder.newFile("detail_lora_a.safetensors")
        val loraB = tempFolder.newFile("style_lora_b.safetensors")

        val outDim = 4
        val inDim = 6
        val rank = 4
        SafeTensorsReader.writeTensors(
            outputFile = baseFile,
            tensors = linkedMapOf(
                "model.diffusion_model.proj_in.weight" to SafeTensorData(
                    SafeTensorDType.F32,
                    listOf(outDim.toLong(), inDim.toLong()),
                    FloatArray(outDim * inDim) { 1.0f }
                ),
                "conditioner.embedders.0.transformer.weight" to SafeTensorData(
                    SafeTensorDType.F32,
                    listOf(2L, 2L),
                    FloatArray(4) { 0.5f }
                ),
                "first_stage_model.decoder.conv_out.weight" to SafeTensorData(
                    SafeTensorDType.F32,
                    listOf(2L, 2L),
                    FloatArray(4) { -0.25f }
                )
            )
        )

        val downA = FloatArray(rank * inDim) { idx -> ((idx % 5) + 1) * 0.1f }
        val upA = FloatArray(outDim * rank) { idx -> ((idx % 3) + 1) * 0.2f }
        SafeTensorsReader.writeTensors(
            outputFile = loraA,
            tensors = linkedMapOf(
                "lora_unet_proj_in.lora_down.weight" to SafeTensorData(SafeTensorDType.F32, listOf(rank.toLong(), inDim.toLong()), downA),
                "lora_unet_proj_in.lora_up.weight" to SafeTensorData(SafeTensorDType.F32, listOf(outDim.toLong(), rank.toLong()), upA),
                "lora_unet_proj_in.alpha" to SafeTensorData(SafeTensorDType.F32, emptyList(), floatArrayOf(2.0f))
            )
        )

        val downB = FloatArray(rank * inDim) { 0.05f }
        val upB = FloatArray(outDim * rank) { 0.1f }
        SafeTensorsReader.writeTensors(
            outputFile = loraB,
            tensors = linkedMapOf(
                "lora_unet_proj_in.lora_A.weight" to SafeTensorData(SafeTensorDType.F32, listOf(rank.toLong(), inDim.toLong()), downB),
                "lora_unet_proj_in.lora_B.weight" to SafeTensorData(SafeTensorDType.F32, listOf(outDim.toLong(), rank.toLong()), upB),
                "lora_unet_proj_in.alpha" to SafeTensorData(SafeTensorDType.F32, emptyList(), floatArrayOf(4.0f))
            )
        )

        val outRoot = tempFolder.newFolder("bundles")
        val targetBundle = File(outRoot, "bundle-sdxl-multi-lora")
        val templateDir = tempFolder.newFolder("template_sdxl").apply {
            File(this, "unet.mnn").writeBytes("TEMPLATE_NET".toByteArray())
            File(this, "tokenizer.txt").writeText("49408\n<|endoftext|>")
        }

        var capturedClipSkip = 0
        var capturedQuantBits = 0
        var verifiedMerged: FloatArray? = null

        val result = SafeTensorsMnnConverter.convertToBundle(
            baseCheckpoint = baseFile,
            targetBundleDir = targetBundle,
            bundleDisplayName = "My Custom SDXL",
            loras = listOf(SafeTensorsLoraSpec(loraA, 0.5f), SafeTensorsLoraSpec(loraB, 1.0f)),
            precision = SafeTensorsWeightPrecision.FP32,
            clipSkip = 2,
            quantBits = 8,
            templateBundleDir = templateDir,
            nativeRewriter = { fusedSafeTensors, tplDir, outDir, _, quantBits, clipSkip ->
                capturedQuantBits = quantBits
                capturedClipSkip = clipSkip
                val idx = SafeTensorsReader.readIndex(fusedSafeTensors)
                verifiedMerged = SafeTensorsReader.readTensorAsFloatArray(
                    fusedSafeTensors,
                    idx,
                    "model.diffusion_model.proj_in.weight"
                )
                File(tplDir, "unet.mnn").copyTo(File(outDir, "unet.mnn"), overwrite = true)
                File(outDir, "unet.mnn.weight").writeBytes(ByteArray(32) { 1 })
                File(outDir, "token_emb.bin").writeBytes(ByteArray(16) { 2 })
            }
        )

        assertEquals(SafeTensorsArch.SDXL, result.arch)
        assertEquals(2, result.fusedLoraLayerCount)
        assertEquals(2, capturedClipSkip)
        assertEquals(8, capturedQuantBits)
        assertTrue(result.manifestFile.isFile)
        assertTrue(File(targetBundle, "unet.mnn").isFile)
        assertTrue(File(targetBundle, "unet.mnn.weight").isFile)
        assertTrue(File(targetBundle, "token_emb.bin").isFile)
        assertTrue(File(targetBundle, "tokenizer.txt").isFile)

        val merged = verifiedMerged!!
        val scaleA = (2.0f / rank.toFloat()) * 0.5f
        val scaleB = (4.0f / rank.toFloat()) * 1.0f
        for (o in 0 until outDim) {
            for (i in 0 until inDim) {
                var dotA = 0f
                var dotB = 0f
                for (r in 0 until rank) {
                    dotA += upA[o * rank + r] * downA[r * inDim + i]
                    dotB += upB[o * rank + r] * downB[r * inDim + i]
                }
                val expected = 1.0f + scaleA * dotA + scaleB * dotB
                assertTrue(
                    "Multi-LoRA fusion mismatch at [$o,$i]: expected=$expected actual=${merged[o * inDim + i]}",
                    abs(expected - merged[o * inDim + i]) < 1e-4f
                )
            }
        }

        val manifestJson = JSONObject(result.manifestFile.readText())
        assertEquals("mca_mnn_converted_bundle_v1", manifestJson.getString("schema"))
        assertEquals(2, manifestJson.getInt("clipSkip"))
        assertEquals(8, manifestJson.getInt("quantBits"))
        assertEquals(2, manifestJson.getInt("fusedLoraLayerCount"))
    }

    @Test
    fun `convertToBundle cleans staging directory when cancelled mid-conversion`() {
        val baseFile = tempFolder.newFile("cancel_sd15.safetensors")
        SafeTensorsReader.writeTensors(
            outputFile = baseFile,
            tensors = linkedMapOf(
                "model.diffusion_model.conv_in.weight" to SafeTensorData(
                    SafeTensorDType.F16,
                    listOf(2L, 2L),
                    floatArrayOf(1f, 2f, 3f, 4f)
                )
            )
        )
        val tplDir = tempFolder.newFolder("cancel_tpl").apply {
            File(this, "unet.mnn").writeBytes("NET".toByteArray())
        }
        val parentDir = tempFolder.newFolder("cancel_parent")
        val targetBundle = File(parentDir, "bundle-cancelled")
        var step = 0
        try {
            SafeTensorsMnnConverter.convertToBundle(
                baseCheckpoint = baseFile,
                targetBundleDir = targetBundle,
                bundleDisplayName = "Cancelled Bundle",
                templateBundleDir = tplDir,
                checkCancelled = {
                    step += 1
                    if (step >= 3) throw CancellationException("User cancelled conversion")
                }
            )
            fail("Expected CancellationException")
        } catch (_: CancellationException) {
            // expected
        }
        assertFalse(targetBundle.exists())
        val leftoverStaging = parentDir.listFiles().orEmpty().filter { it.name.startsWith(".st-convert-") }
        assertTrue("Expected staging cleanup on cancel", leftoverStaging.isEmpty())
    }
}
