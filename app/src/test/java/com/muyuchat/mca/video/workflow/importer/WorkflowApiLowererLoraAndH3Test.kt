package com.muyuchat.mca.video.workflow.importer

import com.muyuchat.core.video.contract.VideoImportPreview
import com.muyuchat.core.video.contract.VideoRecipe
import com.muyuchat.core.video.contract.VideoRecipeCodec
import com.muyuchat.core.video.contract.VideoRecipeLora
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkflowApiLowererLoraAndH3Test {

    @Test
    fun `chained LoraLoader and LoraLoaderModelOnly preserve metadata and stay non-runnable until paired`() {
        val json = """
            {
              "1": {"class_type": "UNETLoader", "inputs": {"unet_name": "Wan2.2-TI2V-5B-Q4_0.gguf", "weight_dtype": "default"}},
              "2": {"class_type": "CLIPLoader", "inputs": {"clip_name": "umt5-xxl-encoder-Q8_0.gguf", "type": "wan"}},
              "3": {"class_type": "VAELoader", "inputs": {"vae_name": "Wan2.2_VAE.safetensors"}},
              "20": {"class_type": "LoraLoader", "inputs": {"lora_name": "style_a.safetensors", "strength_model": 0.75, "strength_clip": 0.5, "model": ["1", 0], "clip": ["2", 0]}},
              "21": {"class_type": "LoraLoaderModelOnly", "inputs": {"lora_name": "motion_b.safetensors", "strength_model": 0.6, "model": ["20", 0]}},
              "4": {"class_type": "ModelSamplingSD3", "inputs": {"shift": 5.0, "model": ["21", 0]}},
              "5": {"class_type": "CLIPTextEncode", "inputs": {"text": "dancer", "clip": ["20", 1]}},
              "6": {"class_type": "CLIPTextEncode", "inputs": {"text": "blurry", "clip": ["20", 1]}},
              "7": {"class_type": "EmptyHunyuanLatentVideo", "inputs": {"width": 480, "height": 832, "length": 5, "batch_size": 1}},
              "8": {"class_type": "KSampler", "inputs": {"seed": 7, "steps": 4, "cfg": 1.0, "sampler_name": "euler", "scheduler": "normal", "denoise": 1, "model": ["4", 0], "positive": ["5", 0], "negative": ["6", 0], "latent_image": ["7", 0]}},
              "9": {"class_type": "VAEDecode", "inputs": {"samples": ["8", 0], "vae": ["3", 0]}},
              "10": {"class_type": "CreateVideo", "inputs": {"images": ["9", 0], "fps": 24}},
              "11": {"class_type": "SaveVideo", "inputs": {"video": ["10", 0], "format": "mp4", "codec": "h264"}}
            }
        """.trimIndent()
        val res = WorkflowApiLowerer.lower(json, "lora_chain.json", json)
        assertTrue("expected Ready, got $res", res is VideoImportPreview.Ready)
        val ready = res as VideoImportPreview.Ready
        assertFalse(ready.runnable)
        val lorasMeta = ready.document.metadata["comfy.loras"].orEmpty()
        assertTrue("expected style_a in $lorasMeta", lorasMeta.contains("style_a.safetensors:0.75:0.5"))
        assertTrue("expected motion_b in $lorasMeta", lorasMeta.contains("motion_b.safetensors:0.6:0"))
        assertTrue(ready.diagnostics.any { it.message.contains("不会静默丢弃") })
    }

    @Test
    fun `exported MiniMax-H3 recipe ComfyUI JSON lowers cleanly with H3 metadata`() {
        val recipe = VideoRecipe(
            prompt = "smiling portrait",
            negativePrompt = "blurry",
            modelFamily = "minimax_h3",
            width = 384L,
            height = 576L,
            frames = 22L,
            fps = 24L,
            steps = 6L,
            sampler = "euler",
            guidanceMilli = 1000L,
            flowShiftMilli = 12000L,
            loras = listOf(VideoRecipeLora("Dance_Choreography.safetensors", 0.75)),
        )
        val comfy = VideoRecipeCodec.exportComfyApiJson(recipe)
        val res = WorkflowApiLowerer.lower(comfy, "h3_export.json", comfy)
        assertTrue("expected Ready, got $res", res is VideoImportPreview.Ready)
        val ready = res as VideoImportPreview.Ready
        assertEquals("minimax_h3", ready.document.metadata["comfy.modelFamily"])
        assertEquals("22", ready.document.metadata["comfy.h3Frames"])
        assertTrue(ready.document.metadata["comfy.loras"].orEmpty().contains("Dance_Choreography.safetensors:0.75:1"))
    }
}
