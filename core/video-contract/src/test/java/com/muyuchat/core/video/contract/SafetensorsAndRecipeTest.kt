package com.muyuchat.core.video.contract

import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetensorsAndRecipeTest {

    private fun buildSafetensorsBytes(headerJson: String, payloadBytes: Int = 16): ByteArray {
        val header = headerJson.toByteArray(Charsets.UTF_8)
        val out = ByteBuffer.allocate(8 + header.size + payloadBytes).order(ByteOrder.LITTLE_ENDIAN)
        out.putLong(header.size.toLong())
        out.put(header)
        return out.array()
    }

    @Test
    fun `sniffer detects MiniMax-H3 LoRA with adaln_proj and trigger words`() {
        val header = """{"__metadata__":{"ss_trigger_words":"dance, smooth"},"double_blocks.0.adaln_proj.lora_A.weight":{"dtype":"BF16","shape":[16,128],"data_offsets":[0,8]}}"""
        val bytes = buildSafetensorsBytes(header)
        val res = SafetensorsHeaderSniffer.sniff(ByteArrayInputStream(bytes), bytes.size.toLong())
        assertTrue(res is SafetensorsSniffResult.Valid)
        val info = (res as SafetensorsSniffResult.Valid).info
        assertEquals(VideoLoraFamily.MINIMAX_H3, info.suggestedFamily)
        assertTrue(info.hasLoraAB)
        assertTrue(info.hasAdalnProj)
        assertEquals(1, info.tensorCount)
        assertEquals("dance, smooth", info.metadataTriggerWords)
    }

    @Test
    fun `sniffer detects Wan22 LoRA keys`() {
        val header = """{"diffusion_model.blocks.0.self_attn.q.lora_down.weight":{"dtype":"BF16","shape":[8,64],"data_offsets":[0,8]}}"""
        val bytes = buildSafetensorsBytes(header)
        val res = SafetensorsHeaderSniffer.sniff(ByteArrayInputStream(bytes), bytes.size.toLong())
        assertTrue(res is SafetensorsSniffResult.Valid)
        val info = (res as SafetensorsSniffResult.Valid).info
        assertEquals(VideoLoraFamily.WAN22, info.suggestedFamily)
        assertTrue(info.hasLoraAB)
    }

    @Test
    fun `sniffer rejects truncated and malformed files`() {
        val header = """{"a.weight":{"dtype":"F16","shape":[2],"data_offsets":[0,4]}}"""
        val full = buildSafetensorsBytes(header)
        val truncated = full.copyOf(12)
        assertTrue(SafetensorsHeaderSniffer.sniff(ByteArrayInputStream(truncated), full.size.toLong()) is SafetensorsSniffResult.Invalid)
        assertTrue(SafetensorsHeaderSniffer.sniff(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3L) is SafetensorsSniffResult.Invalid)
    }

    @Test
    fun `selection codec round-trips escaped ids and weights`() {
        val items = listOf(
            VideoLoraSelection("custom|a~b%c", weight = 0.85, enabled = true),
            VideoLoraSelection("builtin_h3_dance", weight = 0.5, enabled = false),
        )
        val encoded = VideoLoraSelectionCodec.encode(items)
        val decoded = VideoLoraSelectionCodec.decode(encoded)
        assertEquals(items, decoded)
    }

    @Test
    fun `recipe codec round-trips and exports ComfyUI API JSON`() {
        val recipe = VideoRecipe(
            prompt = "sunset ocean \"waves\"\nslow zoom",
            negativePrompt = "blurry",
            modelFamily = "minimax_h3",
            ditMode = "flash_14b_q6k",
            width = 384L,
            height = 576L,
            frames = 22L,
            steps = 6L,
            sampler = "euler",
            guidanceMilli = 1000L,
            flowShiftMilli = 12000L,
            seed = 42L,
            audioEnabled = true,
            faceRestoreEnabled = true,
            upscaleMode = "esrgan_2x",
            rifeFactor = 2,
            loras = listOf(VideoRecipeLora("my_dance.safetensors", 0.75)),
        )
        val json = VideoRecipeCodec.encodeRecipeJson(recipe)
        val decoded = VideoRecipeCodec.decodeRecipeJson(json)
        assertEquals(recipe, decoded)
        val comfy = VideoRecipeCodec.exportComfyApiJson(recipe)
        assertTrue(comfy.contains("\"LoraLoader\""))
        assertTrue(comfy.contains("minimax_h3_fl2va_hyperflow_flash_14b-Q6_K.gguf"))
        assertTrue(comfy.contains("my_dance.safetensors"))
    }
}
