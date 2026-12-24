package com.muyuchat.core.video.contract

/**
 * Portable, platform-free `.mca-recipe.json` and ComfyUI API JSON exporter/importer.
 *
 * Zero `org.json` / Android dependencies so `:core:video-contract` remains pure Kotlin (Rule 18).
 */
data class VideoRecipeLora(
    val nameOrId: String,
    val weight: Double = 0.75,
)

data class VideoRecipe(
    val version: Int = 1,
    val prompt: String = "",
    val negativePrompt: String = "",
    val modelFamily: String = "wan22",
    val ditMode: String = "q2_k_xl",
    val recipeId: String = "turbo_4step_r64",
    val width: Long = 480L,
    val height: Long = 832L,
    val frames: Long = 5L,
    val fps: Long = 24L,
    val steps: Long = 4L,
    val sampler: String = "lcm",
    val guidanceMilli: Long = 1000L,
    val flowShiftMilli: Long = 5000L,
    val seed: Long = 0L,
    val audioEnabled: Boolean = true,
    val faceRestoreEnabled: Boolean = false,
    val upscaleMode: String = "off",
    val rifeFactor: Int = 1,
    val loras: List<VideoRecipeLora> = emptyList(),
)

object VideoRecipeCodec {
    const val FILE_EXTENSION = ".mca-recipe.json"

    fun encodeRecipeJson(recipe: VideoRecipe): String = buildString {
        append("{\n")
        append("  \"format\": \"mca-video-recipe\",\n")
        append("  \"version\": ").append(recipe.version).append(",\n")
        append("  \"prompt\": ").append(jsonString(recipe.prompt)).append(",\n")
        append("  \"negativePrompt\": ").append(jsonString(recipe.negativePrompt)).append(",\n")
        append("  \"modelFamily\": ").append(jsonString(recipe.modelFamily)).append(",\n")
        append("  \"ditMode\": ").append(jsonString(recipe.ditMode)).append(",\n")
        append("  \"recipeId\": ").append(jsonString(recipe.recipeId)).append(",\n")
        append("  \"width\": ").append(recipe.width).append(",\n")
        append("  \"height\": ").append(recipe.height).append(",\n")
        append("  \"frames\": ").append(recipe.frames).append(",\n")
        append("  \"fps\": ").append(recipe.fps).append(",\n")
        append("  \"steps\": ").append(recipe.steps).append(",\n")
        append("  \"sampler\": ").append(jsonString(recipe.sampler)).append(",\n")
        append("  \"guidanceMilli\": ").append(recipe.guidanceMilli).append(",\n")
        append("  \"flowShiftMilli\": ").append(recipe.flowShiftMilli).append(",\n")
        append("  \"seed\": ").append(recipe.seed).append(",\n")
        append("  \"audioEnabled\": ").append(recipe.audioEnabled).append(",\n")
        append("  \"faceRestoreEnabled\": ").append(recipe.faceRestoreEnabled).append(",\n")
        append("  \"upscaleMode\": ").append(jsonString(recipe.upscaleMode)).append(",\n")
        append("  \"rifeFactor\": ").append(recipe.rifeFactor).append(",\n")
        append("  \"loras\": [")
        recipe.loras.forEachIndexed { idx, lora ->
            if (idx > 0) append(", ")
            append("{\"name\": ").append(jsonString(lora.nameOrId))
                .append(", \"weight\": ").append(lora.weight).append('}')
        }
        append("]\n")
        append('}')
    }

    fun decodeRecipeJson(json: String): VideoRecipe? {
        if (!json.contains("\"mca-video-recipe\"")) return null
        fun str(key: String, fallback: String): String {
            val regex = Regex(""""$key"\s*:\s*"((?:\\.|[^"\\])*)"""")
            val match = regex.find(json) ?: return fallback
            return unescapeJsonString(match.groupValues[1])
        }
        fun num(key: String, fallback: Long): Long {
            val regex = Regex(""""$key"\s*:\s*(-?\d+)""")
            return regex.find(json)?.groupValues?.get(1)?.toLongOrNull() ?: fallback
        }
        fun bool(key: String, fallback: Boolean): Boolean {
            val regex = Regex(""""$key"\s*:\s*(true|false)""")
            return regex.find(json)?.groupValues?.get(1)?.toBooleanStrictOrNull() ?: fallback
        }
        val lorasBlock = Regex(""""loras"\s*:\s*\[(.*?)]""", setOf(RegexOption.DOT_MATCHES_ALL))
            .find(json)?.groupValues?.get(1).orEmpty()
        val loraItemRegex = Regex("""\{\s*"name"\s*:\s*"((?:\\.|[^"\\])*)"\s*,\s*"weight"\s*:\s*(-?\d+(?:\.\d+)?)\s*}""")
        val loras = loraItemRegex.findAll(lorasBlock).mapNotNull { m ->
            val name = unescapeJsonString(m.groupValues[1]).takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val w = m.groupValues[2].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
            VideoRecipeLora(nameOrId = name, weight = w)
        }.toList()
        return VideoRecipe(
            version = num("version", 1L).toInt(),
            prompt = str("prompt", ""),
            negativePrompt = str("negativePrompt", ""),
            modelFamily = str("modelFamily", "wan22"),
            ditMode = str("ditMode", "q2_k_xl"),
            recipeId = str("recipeId", "turbo_4step_r64"),
            width = num("width", 480L),
            height = num("height", 832L),
            frames = num("frames", 5L),
            fps = num("fps", 24L),
            steps = num("steps", 4L),
            sampler = str("sampler", "lcm"),
            guidanceMilli = num("guidanceMilli", 1000L),
            flowShiftMilli = num("flowShiftMilli", 5000L),
            seed = num("seed", 0L),
            audioEnabled = bool("audioEnabled", true),
            faceRestoreEnabled = bool("faceRestoreEnabled", false),
            upscaleMode = str("upscaleMode", "off"),
            rifeFactor = num("rifeFactor", 1L).toInt(),
            loras = loras,
        )
    }

    /** Exports the recipe as standard ComfyUI API JSON (round-trips through WorkflowApiLowerer). */
    fun exportComfyApiJson(recipe: VideoRecipe): String {
        val isH3 = recipe.modelFamily.equals("minimax_h3", ignoreCase = true)
        val unet = if (isH3) "minimax_h3_fl2va_hyperflow_flash_14b-Q6_K.gguf" else "wan2.2_ti2v_5B_Q4_0.gguf"
        val clip = if (isH3) "Qwen3-VL-32B-Instruct-MiniMax-H3-L0-49-UD-IQ2_XXS.gguf" else "umt5_xxl_fp8_e4m3fn_scaled.safetensors"
        val clipType = if (isH3) "minimax_h3" else "wan"
        val vae = if (isH3) "minimax_h3_video_vae_fp16.safetensors" else "wan2.2_vae.safetensors"
        val cfg = recipe.guidanceMilli.toDouble() / 1000.0
        val shift = recipe.flowShiftMilli.toDouble() / 1000.0
        return buildString {
            append("{\n")
            append("  \"1\": {\"class_type\": \"UNETLoader\", \"inputs\": {\"unet_name\": ").append(jsonString(unet)).append(", \"weight_dtype\": \"default\"}},\n")
            append("  \"2\": {\"class_type\": \"CLIPLoader\", \"inputs\": {\"clip_name\": ").append(jsonString(clip)).append(", \"type\": ").append(jsonString(clipType)).append("}},\n")
            append("  \"3\": {\"class_type\": \"VAELoader\", \"inputs\": {\"vae_name\": ").append(jsonString(vae)).append("}},\n")
            var modelRef = "1"
            var clipRef = "2"
            var clipPort = 0
            var nextId = 20
            recipe.loras.forEach { lora ->
                val id = (nextId++).toString()
                append("  \"").append(id).append("\": {\"class_type\": \"LoraLoader\", \"inputs\": {")
                    .append("\"lora_name\": ").append(jsonString(lora.nameOrId))
                    .append(", \"strength_model\": ").append(lora.weight)
                    .append(", \"strength_clip\": 1.0")
                    .append(", \"model\": [\"").append(modelRef).append("\", 0]")
                    .append(", \"clip\": [\"").append(clipRef).append("\", $clipPort]}},\n")
                modelRef = id
                clipRef = id
                clipPort = 1 // LoraLoader emits MODEL on 0 and CLIP on 1.
            }
            append("  \"4\": {\"class_type\": \"ModelSamplingSD3\", \"inputs\": {\"shift\": ").append(shift).append(", \"model\": [\"").append(modelRef).append("\", 0]}},\n")
            append("  \"5\": {\"class_type\": \"CLIPTextEncode\", \"inputs\": {\"text\": ").append(jsonString(recipe.prompt)).append(", \"clip\": [\"").append(clipRef).append("\", $clipPort]}},\n")
            append("  \"6\": {\"class_type\": \"CLIPTextEncode\", \"inputs\": {\"text\": ").append(jsonString(recipe.negativePrompt)).append(", \"clip\": [\"").append(clipRef).append("\", $clipPort]}},\n")
            append("  \"7\": {\"class_type\": \"EmptyHunyuanLatentVideo\", \"inputs\": {\"width\": ").append(recipe.width).append(", \"height\": ").append(recipe.height).append(", \"length\": ").append(recipe.frames).append(", \"batch_size\": 1}},\n")
            append("  \"8\": {\"class_type\": \"KSampler\", \"inputs\": {\"seed\": ").append(recipe.seed).append(", \"steps\": ").append(recipe.steps).append(", \"cfg\": ").append(cfg).append(", \"sampler_name\": ").append(jsonString(recipe.sampler)).append(", \"scheduler\": \"normal\", \"denoise\": 1, \"model\": [\"4\", 0], \"positive\": [\"5\", 0], \"negative\": [\"6\", 0], \"latent_image\": [\"7\", 0]}},\n")
            append("  \"9\": {\"class_type\": \"VAEDecode\", \"inputs\": {\"samples\": [\"8\", 0], \"vae\": [\"3\", 0]}},\n")
            append("  \"10\": {\"class_type\": \"CreateVideo\", \"inputs\": {\"images\": [\"9\", 0], \"fps\": ").append(recipe.fps).append("}},\n")
            append("  \"11\": {\"class_type\": \"SaveVideo\", \"inputs\": {\"video\": [\"10\", 0], \"format\": \"mp4\", \"codec\": \"h264\", \"filename_prefix\": \"mca_video\"}}\n")
            append('}')
        }
    }

    private fun jsonString(raw: String): String = buildString(raw.length + 2) {
        append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
        append('"')
    }

    private fun unescapeJsonString(raw: String): String = buildString(raw.length) {
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '\\' && i + 1 < raw.length) {
                when (val esc = raw[i + 1]) {
                    '"', '\\', '/' -> append(esc)
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    else -> append('\\').append(esc)
                }
                i += 2
            } else {
                append(raw[i])
                i += 1
            }
        }
    }
}
