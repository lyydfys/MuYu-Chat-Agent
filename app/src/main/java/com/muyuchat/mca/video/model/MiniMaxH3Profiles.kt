package com.muyuchat.mca.video.model

import com.muyuchat.core.download.ModelRepositoryProvider
import java.io.File

enum class MiniMaxH3ComponentRole {
    DIT,
    TEXT_ENCODER,
    VIDEO_VAE,
    AUDIO_VAE,
    LORA_TURBO_4STEP_R64,
    LORA_HYPERFLOW_8STEP,
    LORA_TURBO_4STEP_V13,
    LORA_TURBO_8STEP_V12,
}

data class MiniMaxH3Component(
    val role: MiniMaxH3ComponentRole,
    val label: String,
    val relativePath: String,
    val repoId: String,
    val revision: String,
    val remotePath: String,
    val downloadUrl: String,
    val provider: ModelRepositoryProvider,
    val sizeBytes: Long,
    val sha256: String,
    val license: String,
    val required: Boolean,
)

enum class MiniMaxH3Recipe(
    val id: String,
    val steps: Int,
    val loraRole: MiniMaxH3ComponentRole,
    val customSigmas: List<Float>,
    val flowShift: Double = 12.0,
    val loraWeight: Double = 1.0,
) {
    /**
     * Latest LightX2V full-rank 4-step 768p Turbo LoRA (v1.3, 416/416 DiT tensors).
     * Empirically uses shift=12/3 at mobile <=544p resolutions and 6/3 at >=768p.
     */
    TURBO_4STEP_V13(
        id = "turbo_4step_v13",
        steps = 4,
        loraRole = MiniMaxH3ComponentRole.LORA_TURBO_4STEP_V13,
        customSigmas = emptyList(),
        flowShift = 12.0,
    ),

    /**
     * LightX2V full-rank 8-step 768p Turbo LoRA (v1.2, 624/624 matched applied, 153 adaln skipped).
     */
    TURBO_8STEP_V12(
        id = "turbo_8step_v12",
        steps = 8,
        loraRole = MiniMaxH3ComponentRole.LORA_TURBO_8STEP_V12,
        customSigmas = emptyList(),
        flowShift = 12.0,
    ),

    /**
     * Compact 4-step recipe: v1.2 resized avg rank-64 (~929 MB, verified crisp at shift=12/3).
     */
    TURBO_4STEP_R64(
        id = "turbo_4step_r64",
        steps = 4,
        loraRole = MiniMaxH3ComponentRole.LORA_TURBO_4STEP_R64,
        customSigmas = emptyList(),
        flowShift = 12.0,
    ),

    /**
     * Higher-quality 8-step Video Rebirth HyperFlow pruned LoRA with exact 9-point sigma schedule.
     */
    HYPERFLOW_8STEP(
        id = "hyperflow_8step",
        steps = 8,
        loraRole = MiniMaxH3ComponentRole.LORA_HYPERFLOW_8STEP,
        customSigmas = HYPERFLOW_8STEP_SIGMAS,
        flowShift = 0.0,
    );

    /** Resolves video flow shift by resolution: 12.0 at mobile <=544p, 6.0 at >=768p (0.0 for custom sigmas). */
    fun recommendedFlowShift(width: Int, height: Int): Double = when {
        customSigmas.isNotEmpty() -> 0.0
        maxOf(width, height) >= 960 -> 6.0
        else -> 12.0
    }

    companion object {
        fun fromId(id: String?): MiniMaxH3Recipe = when (id?.trim()?.lowercase()) {
            TURBO_4STEP_V13.id -> TURBO_4STEP_V13
            TURBO_8STEP_V12.id -> TURBO_8STEP_V12
            HYPERFLOW_8STEP.id -> HYPERFLOW_8STEP
            else -> TURBO_4STEP_R64
        }
    }
}

enum class MiniMaxH3Resolution(val width: Int, val height: Int, val label: String) {
    COMPACT_320X192(320, 192, "320×192"),
    PORTRAIT_192X320(192, 320, "192×320"),
    DEFAULT_480X288(480, 288, "480×288"),
    PORTRAIT_288X480(288, 480, "288×480"),
    WIDE_512X288(512, 288, "512×288"),
    HIGH_640X352(640, 352, "640×352"),
}

enum class MiniMaxH3StyleLora(
    val id: String,
    val label: String,
    val relativePath: String,
    val sizeBytes: Long,
    val sha256: String,
    val defaultWeight: Double,
    val triggerWords: String,
    val downloadUrl: String,
) {
    DANCE_CHOREOGRAPHY(
        id = com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds.DANCE_CHOREO,
        label = "Dance Choreography v2",
        relativePath = "loras/Dance_Choreography_minimaxh3_3394768_epoch_10.safetensors",
        sizeBytes = 310_170_096L,
        sha256 = "66313a89e1c1b60d7e36b3e136492ec71c852a3f8204b465e644a2ecf341fa03",
        defaultWeight = 0.75,
        triggerWords = "dance, choreographed dancing, dance moves, dynamic movements",
        downloadUrl = "https://huggingface.co/Alex995647/loras-minimax-h3/resolve/main/dance-choreographed-dancing-lora-for-minimax-h3/Dance_Choreography_minimaxh3_3394768_epoch_10.safetensors",
    ),
    REALISM_PEOPLE(
        id = com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds.REALISM_PEOPLE,
        label = "H3 Realism People",
        relativePath = "loras/h3-realism-people-t2v-i2v-r2v.safetensors",
        sizeBytes = 131_229_656L,
        sha256 = "acc529601d2da117fb81179e76c56e488a3beab1171659d305f04fa3655b787e",
        defaultWeight = 0.65,
        triggerWords = "r34l1sm",
        downloadUrl = "https://modelscope.cn/models/fal/MiniMax-H3-Realism-People-LoRA/resolve/master/h3-realism-people-t2v-i2v-r2v.safetensors",
    ),
    TIKTOK_AESTHETIC_V2(
        id = com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds.TIKTOK_V2,
        label = "Insta/TikTok Aesthetics v2",
        relativePath = "loras/ig_tiktok_aesthetic_h3_lora_v2_500.safetensors",
        sizeBytes = 155_110_344L,
        sha256 = "218e5e8a8ac0b28c844e32a1528c9c743bf2edbec9bbcdf827342f9faea5cc0f",
        defaultWeight = 0.55,
        triggerWords = "",
        downloadUrl = "https://modelscope.cn/models/vpakarinen/insta-tiktok-aesthetics-h3-lora/resolve/master/ig_tiktok_aesthetic_h3_lora_v2_500.safetensors",
    );

    companion object {
        fun fromId(id: String?): MiniMaxH3StyleLora? =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }
    }
}

/**
 * Exact 9-point sigma schedule published by Video Rebirth / drbaph for HyperFlow 8-step pruned.
 */
val HYPERFLOW_8STEP_SIGMAS: List<Float> = listOf(
    1.0f,
    0.9939097854f,
    0.9842874953f,
    0.9660637197f,
    0.9230769231f,
    0.8349423898f,
    0.6968520491f,
    0.4687533149f,
    0.0f,
)

/**
 * HyperFlow H3 Flash 14B 8-step schedules anchored on the checkpoint's baked 6-step
 * `hyperflow_sigmas` flow-map grid (`1.0, 0.9827, 0.9146, 0.6748, 0.3852, 0.1591, 0.0`).
 * Preserves all 6 trained low-noise nodes and subdivides the two widest video/audio gaps
 * (`0.9146 -> 0.6748` and `0.6748 -> 0.3852`) so `H3AVFlowDenoiser` audio steps never leap
 * straight from `sigma_a=0.30` to `0.0`. `SHIFT6` applies `time_shift(12 -> 6)` for `>=960p`.
 */
val FLASH14B_8STEP_SIGMAS_SHIFT12: List<Float> = listOf(
    1.0f,
    0.9826559f,
    0.9146426f,
    0.7946991f,
    0.6747557f,
    0.5299897f,
    0.3852237f,
    0.1590553f,
    0.0f,
)

val FLASH14B_8STEP_SIGMAS_SHIFT6: List<Float> = listOf(
    1.0f,
    0.9659033f,
    0.8427109f,
    0.6593367f,
    0.5091557f,
    0.3605347f,
    0.2385617f,
    0.0863988f,
    0.0f,
)

/**
 * Pinned optional MiniMax-H3 audiovisual pack for Advanced Mode.
 *
 * Kept strictly separate from [Wan22Ti2v5bProfiles] so Wan 2.2 manifests, fingerprints, and
 * Simple Mode checks never change. Zero chipset/model allowlists: universal device admission.
 */
object MiniMaxH3Profiles {
    const val MODEL_ID: String = "minimax-h3"
    const val DEFAULT_FPS: Int = 24
    const val DEFAULT_FRAMES: Int = 22
    const val LIGHT_VAE_RELATIVE_PATH: String = "vae/minimax_h3_lightvae_lite_fp16.safetensors"
    const val DIT_Q4K_RELATIVE_PATH: String = "dit/minimax_h3_fl2va_pruned-Q4_K.gguf"
    const val DIT_Q4K_SIZE_BYTES: Long = 11_420_663_904L
    const val DIT_Q4K_SHA256: String = "dd948e08ad0ba3c71bd42f368e283dd82e790f5122a63b276e22a3e0283d0c10"
    const val DIT_FLASH14B_Q4KM_RELATIVE_PATH: String = "dit/minimax_h3_fl2va_hyperflow_flash_14b-Q4_K_M.gguf"
    const val DIT_FLASH14B_Q4KM_SIZE_BYTES: Long = 9_053_456_480L
    const val DIT_FLASH14B_Q4KM_SHA256: String = "ee251661dffdebfa4a8c2555d2967b642f0efe9f2e350830a6e5c691935e23c3"
    const val DIT_FLASH14B_Q6K_RELATIVE_PATH: String = "dit/minimax_h3_fl2va_hyperflow_flash_14b-Q6_K.gguf"
    const val DIT_FLASH14B_Q6K_SIZE_BYTES: Long = 11_578_681_952L
    const val DIT_FLASH14B_Q6K_SHA256: String = "9870823daa5238e0e33a1661b82e59f8fad18ed281ae4bc19c5b5945b0556b74"
    const val UPSCALER_ESRGAN_X2PLUS_RELATIVE_PATH: String = "upscalers/RealESRGAN_x2plus.safetensors"
    const val UPSCALER_ESRGAN_X2PLUS_SIZE_BYTES: Long = 33_471_998L
    const val UPSCALER_ESRGAN_X2PLUS_SHA256: String = "321bb8901476f53950c620edb418289606cfa32b1911555dfb99721e48483809"
    const val UPSCALER_ESRGAN_X4_RELATIVE_PATH: String = "upscalers/RealESRGAN_x4.safetensors"
    const val UPSCALER_ESRGAN_X4_SIZE_BYTES: Long = 33_461_625L
    const val UPSCALER_ESRGAN_X4_SHA256: String = "8f5eee3de96f50ef1a699818cae6c484227fbb81667a3ae760fdd1a086234254"
    const val FACE_RESTORE_YUNET_RELATIVE_PATH: String = "face_restore/face_detection_yunet_2023mar.onnx"
    const val FACE_RESTORE_YUNET_SIZE_BYTES: Long = 232_589L
    const val FACE_RESTORE_YUNET_SHA256: String = "8f2383e4dd3cfbb4553ea8718107fc0423210dc964f9f4280604804ed2552fa4"
    const val FACE_RESTORE_CODEFORMER_RELATIVE_PATH: String = "face_restore/codeformer.onnx"
    const val FACE_RESTORE_CODEFORMER_SIZE_BYTES: Long = 376_951_650L
    const val FACE_RESTORE_CODEFORMER_SHA256: String = "21710e7ab61c82683576c428e9c1b6fe1ed419586b7b39e394c3449c294b550f"
    const val LIGHT_VAE_SOURCE_SHA256: String = "9af3547f4a00d358d8742df89480be61a8d834e47085428f36d82322014e59d2"
    const val MIN_REQUIRED_FREE_MARGIN_BYTES: Long = 1024L * 1024L * 1024L

    val SUPPORTED_FRAMES: List<Int> = listOf(5, 22, 39)

    val COMPONENTS: List<MiniMaxH3Component> = listOf(
        MiniMaxH3Component(
            role = MiniMaxH3ComponentRole.DIT,
            label = "DiT 扩散主干 (UD-Q2_K_XL)",
            relativePath = "dit/minimax_h3_fl2va_pruned-UD-Q2_K_XL.gguf",
            repoId = "unsloth/MiniMax-H3-GGUF",
            revision = "master",
            remotePath = "minimax_h3_fl2va_pruned-UD-Q2_K_XL.gguf",
            downloadUrl = "https://modelscope.cn/models/unsloth/MiniMax-H3-GGUF/resolve/master/minimax_h3_fl2va_pruned-UD-Q2_K_XL.gguf",
            provider = ModelRepositoryProvider.MODELSCOPE,
            sizeBytes = 8_063_029_344L,
            sha256 = "cfe0795c00ab6e6ebf8c64fe4574f45a828e8a93e0876bca704e055662a9d7b8",
            license = "MiniMax-H3 Community",
            required = true,
        ),
        MiniMaxH3Component(
            role = MiniMaxH3ComponentRole.TEXT_ENCODER,
            label = "Qwen3-VL-32B L0-49 文本编码器 (UD-IQ2_XXS)",
            relativePath = "text_encoder/Qwen3-VL-32B-Instruct-MiniMax-H3-L0-49-UD-IQ2_XXS.gguf",
            repoId = "nif0/Qwen3-VL-32B-Instruct-MiniMax-H3-GGUF",
            revision = "main",
            remotePath = "Qwen3-VL-32B-Instruct-MiniMax-H3-L0-49-UD-IQ2_XXS.gguf",
            downloadUrl = "https://hf-mirror.com/nif0/Qwen3-VL-32B-Instruct-MiniMax-H3-GGUF/resolve/main/Qwen3-VL-32B-Instruct-MiniMax-H3-L0-49-UD-IQ2_XXS.gguf",
            provider = ModelRepositoryProvider.HUGGING_FACE,
            sizeBytes = 6_914_358_080L,
            sha256 = "e71a231f5fe68f06f8a1f52ad63147ceb977cc1a2e3c4c8bc6713de2d733d93d",
            license = "Apache-2.0 (derivative)",
            required = true,
        ),
        MiniMaxH3Component(
            role = MiniMaxH3ComponentRole.VIDEO_VAE,
            label = "视频 VAE (FP16)",
            relativePath = "vae/minimax_h3_video_vae_fp16.safetensors",
            repoId = "Comfy-Org/MiniMax-H3",
            revision = "master",
            remotePath = "vae/minimax_h3_video_vae_fp16.safetensors",
            downloadUrl = "https://modelscope.cn/models/Comfy-Org/MiniMax-H3/resolve/master/vae/minimax_h3_video_vae_fp16.safetensors",
            provider = ModelRepositoryProvider.MODELSCOPE,
            sizeBytes = 5_207_808_496L,
            sha256 = "7c1f131492e7eddacaac9069a61b81bdd39de5cc96561e677c5eab1cdce5e522",
            license = "MiniMax-H3 Community",
            required = true,
        ),
        MiniMaxH3Component(
            role = MiniMaxH3ComponentRole.LORA_TURBO_4STEP_R64,
            label = "Turbo 4 步加速 LoRA (v1.2 rank-64)",
            relativePath = "loras/minimax_h3_fl2v_turbo_4step_v1.2_rank64.safetensors",
            repoId = "drbaph/MiniMax-H3-Turbo-Lora-ComfyUI",
            revision = "master",
            remotePath = "minimax_h3_fl2v_turbo_4step_v1.2_768p_comfyui_resized_avg_rank_64_bf16.safetensors",
            downloadUrl = "https://modelscope.cn/models/drbaph/MiniMax-H3-Turbo-Lora-ComfyUI/resolve/master/minimax_h3_fl2v_turbo_4step_v1.2_768p_comfyui_resized_avg_rank_64_bf16.safetensors",
            provider = ModelRepositoryProvider.MODELSCOPE,
            sizeBytes = 973_711_560L,
            sha256 = "cb56009d143305987c3db6cc089b468efa84382fd68e9d4d0ba2d3b193a8889e",
            license = "Apache-2.0",
            required = true,
        ),
        MiniMaxH3Component(
            role = MiniMaxH3ComponentRole.AUDIO_VAE,
            label = "原生音频 VAE (32 kHz 立体声)",
            relativePath = "vae/minimax_h3_audio_vae_fp32.safetensors",
            repoId = "Comfy-Org/MiniMax-H3",
            revision = "master",
            remotePath = "vae/minimax_h3_audio_vae_fp32.safetensors",
            downloadUrl = "https://modelscope.cn/models/Comfy-Org/MiniMax-H3/resolve/master/vae/minimax_h3_audio_vae_fp32.safetensors",
            provider = ModelRepositoryProvider.MODELSCOPE,
            sizeBytes = 605_254_808L,
            sha256 = "8e505d95dd1561d47abd43d4238fd40d9bb1ae9e147ed0a4cba778d76ae4db48",
            license = "MiniMax-H3 Community",
            required = false,
        ),
        MiniMaxH3Component(
            role = MiniMaxH3ComponentRole.LORA_HYPERFLOW_8STEP,
            label = "HyperFlow 8 步高质 LoRA (pruned rank-20)",
            relativePath = "loras/minimax_h3_hyperflow_8step_pruned_r20.safetensors",
            repoId = "drbaph/MiniMax-H3-Turbo-Lora-ComfyUI",
            revision = "master",
            remotePath = "minimax_h3_hyperflow_8step_v1.0_comfyui_pruned_bf16_resized_avg_rank_20_bf16.safetensors",
            downloadUrl = "https://modelscope.cn/models/drbaph/MiniMax-H3-Turbo-Lora-ComfyUI/resolve/master/minimax_h3_hyperflow_8step_v1.0_comfyui_pruned_bf16_resized_avg_rank_20_bf16.safetensors",
            provider = ModelRepositoryProvider.MODELSCOPE,
            sizeBytes = 315_905_192L,
            sha256 = "f8c307078def510312bb374509e70e8a9384e9ac963cf3da3fbf3dab0e630089",
            license = "Apache-2.0",
            required = false,
        ),
        MiniMaxH3Component(
            role = MiniMaxH3ComponentRole.LORA_TURBO_4STEP_V13,
            label = "Turbo 4 步加速 LoRA (v1.3 满秩 rank-128)",
            relativePath = "loras/minimax_h3_fl2v_turbo_4step_v1.3_768p_comfyui_bf16.safetensors",
            repoId = "lightx2v/MiniMax-H3-Turbo",
            revision = "master",
            remotePath = "minimax_h3_fl2v_turbo_4step_v1.3_768p_comfyui_bf16.safetensors",
            downloadUrl = "https://modelscope.cn/models/lightx2v/MiniMax-H3-Turbo/resolve/master/minimax_h3_fl2v_turbo_4step_v1.3_768p_comfyui_bf16.safetensors",
            provider = ModelRepositoryProvider.MODELSCOPE,
            sizeBytes = 1_956_193_000L,
            sha256 = "70103fd0d80a947ed4e7fe6f88915863d54ef22c5cab03bd5d2fd649385ffe1e",
            license = "MiniMax-H3 Community",
            required = false,
        ),
        MiniMaxH3Component(
            role = MiniMaxH3ComponentRole.LORA_TURBO_8STEP_V12,
            label = "Turbo 8 步旗舰画质 LoRA (v1.2 满秩 rank-128)",
            relativePath = "loras/minimax_h3_fl2v_turbo_8step_v1.2_768p_comfyui_bf16.safetensors",
            repoId = "lightx2v/MiniMax-H3-Turbo",
            revision = "master",
            remotePath = "minimax_h3_fl2v_turbo_8step_v1.2_768p_comfyui_bf16.safetensors",
            downloadUrl = "https://modelscope.cn/models/lightx2v/MiniMax-H3-Turbo/resolve/master/minimax_h3_fl2v_turbo_8step_v1.2_768p_comfyui_bf16.safetensors",
            provider = ModelRepositoryProvider.MODELSCOPE,
            sizeBytes = 2_115_772_012L,
            sha256 = "2d8e2235c2f24c44507ab762f7b48e6f80dcd6cca3d304b9eb80212be2d93fd2",
            license = "MiniMax-H3 Community",
            required = false,
        ),
    )

    fun resolveDitFile(root: File, ditMode: String): File {
        val q2 = File(root, component(MiniMaxH3ComponentRole.DIT).relativePath)
        val q4 = File(root, DIT_Q4K_RELATIVE_PATH)
        val flash14b = File(root, DIT_FLASH14B_Q4KM_RELATIVE_PATH)
        val flash14bQ6 = File(root, DIT_FLASH14B_Q6K_RELATIVE_PATH)
        val hasQ4 = q4.isFile && q4.length() == DIT_Q4K_SIZE_BYTES
        val hasFlash = flash14b.isFile && flash14b.length() == DIT_FLASH14B_Q4KM_SIZE_BYTES
        val hasFlashQ6 = flash14bQ6.isFile && flash14bQ6.length() == DIT_FLASH14B_Q6K_SIZE_BYTES
        val hasQ2 = q2.isFile && q2.length() > 0L
        return when (ditMode.trim().lowercase()) {
            "flash_14b_q6k" -> when {
                hasFlashQ6 -> flash14bQ6
                hasFlash -> flash14b
                hasQ4 -> q4
                else -> q2
            }
            "flash_14b" -> when {
                hasFlash -> flash14b
                hasFlashQ6 -> flash14bQ6
                hasQ4 -> q4
                else -> q2
            }
            "q4_k" -> when {
                hasQ4 -> q4
                hasFlashQ6 -> flash14bQ6
                hasFlash -> flash14b
                else -> q2
            }
            else -> when {
                hasQ2 -> q2
                hasQ4 -> q4
                hasFlashQ6 -> flash14bQ6
                else -> flash14b
            }
        }
    }

    fun isFlash14bQ6kDit(file: File): Boolean =
        file.name == DIT_FLASH14B_Q6K_RELATIVE_PATH.substringAfterLast('/')

    fun isFlash14bDit(file: File): Boolean =
        file.name == DIT_FLASH14B_Q4KM_RELATIVE_PATH.substringAfterLast('/') || isFlash14bQ6kDit(file)

    /**
     * Resolves `(steps, customSigmas)` for Flash 14B. Selecting an 8-step recipe overrides the
     * checkpoint's baked 6-step schedule with the baked-anchored 8-step flow map grid (`shift=12`
     * at mobile `<=544p`, `shift=6` at `>=960p`); otherwise uses the checkpoint default 6-step grid.
     */
    fun flash14bSchedule(requestedRecipe: String?, width: Int, height: Int): Pair<Int, List<Float>> {
        val want8 = requestedRecipe.equals(MiniMaxH3Recipe.HYPERFLOW_8STEP.id, ignoreCase = true) ||
            requestedRecipe.equals(MiniMaxH3Recipe.TURBO_8STEP_V12.id, ignoreCase = true)
        if (!want8) return 6 to emptyList()
        val sigmas = if (maxOf(width, height) >= 960) {
            FLASH14B_8STEP_SIGMAS_SHIFT6
        } else {
            FLASH14B_8STEP_SIGMAS_SHIFT12
        }
        return 8 to sigmas
    }

    fun resolveUpscalerFile(root: File, upscaleFactor: Int = 4): File? {
        if (upscaleFactor == 2) {
            val x2 = File(root, UPSCALER_ESRGAN_X2PLUS_RELATIVE_PATH)
            if (x2.isFile && x2.length() == UPSCALER_ESRGAN_X2PLUS_SIZE_BYTES) return x2
        }
        val x4 = File(root, UPSCALER_ESRGAN_X4_RELATIVE_PATH)
        return x4.takeIf { it.isFile && it.length() == UPSCALER_ESRGAN_X4_SIZE_BYTES }
    }

    fun resolveFaceRestoreFiles(root: File): Pair<File, File>? {
        val det = File(root, FACE_RESTORE_YUNET_RELATIVE_PATH)
        val cf = File(root, FACE_RESTORE_CODEFORMER_RELATIVE_PATH)
        val ok = det.isFile && det.length() == FACE_RESTORE_YUNET_SIZE_BYTES &&
            cf.isFile && cf.length() == FACE_RESTORE_CODEFORMER_SIZE_BYTES
        return if (ok) det to cf else null
    }

    fun resolveVideoVaeFile(root: File, vaeMode: String): File {
        val stock = File(root, component(MiniMaxH3ComponentRole.VIDEO_VAE).relativePath)
        val light = File(root, LIGHT_VAE_RELATIVE_PATH)
        return when (vaeMode.trim().lowercase()) {
            "lightvae_12l" -> if (light.isFile && light.length() > 0L) light else stock
            else -> if (stock.isFile && stock.length() > 0L) stock else light
        }
    }

    fun resolveStyleLoraFile(root: File, styleId: String): File? {
        val spec = MiniMaxH3StyleLora.fromId(styleId) ?: return null
        val file = File(root, spec.relativePath)
        return file.takeIf { it.isFile && it.length() == spec.sizeBytes }
    }

    fun component(role: MiniMaxH3ComponentRole): MiniMaxH3Component =
        COMPONENTS.first { it.role == role }

    fun totalBytes(): Long = COMPONENTS.sumOf { it.sizeBytes }

    fun requiredBytes(): Long = COMPONENTS.filter { it.required }.sumOf { it.sizeBytes }
}
