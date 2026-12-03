package com.muyuchat.core.download

internal val RECOMMENDED_MODELS_PART_3 = listOf(
    ModelScopeRecommendedModel(
        id = "qualcomm_sd21_gen5_qnn",
        title = "Qualcomm Stable Diffusion 2.1 · 骁龙 8 Elite Gen 5",
        repoId = "qualcomm/Stable-Diffusion-v2.1",
        revision = "5c79668b496a31d4570b06d5b2919ea393166b36",
        description = "通用 Stable Diffusion 2.1 文生图模型。使用 Qualcomm NPU 加速，模型包面向骁龙 8 Elite Gen 5。",
        recommendedFileName = "stable_diffusion_v2_1-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite_gen5_for_galaxy.zip",
        parameterScale = "SD2.1",
        quant = "w8a16 QAIRT 2.45",
        minRamGb = 12,
        tags = listOf("艺术风格", "通用生图", "Gen5", "QNN", "骁龙 NPU", "Qualcomm"),
        priority = 1,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        visibleInRecommendations = true,
        supportedChipsetCodes = GEN5_QNN_CHIPSETS,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadable = true,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.STANDARD,
        imageEngineBundle = gen5QnnBundle(
            id = "qualcomm_sd21_gen5_qnn_bundle",
            title = "Qualcomm Stable Diffusion 2.1 Gen5 QNN",
            repoId = "qualcomm/Stable-Diffusion-v2.1",
            fileName = "stable_diffusion_v2_1-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite_gen5_for_galaxy.zip",
            revision = "5c79668b496a31d4570b06d5b2919ea393166b36",
            useSd21Sidecars = true
        )
    ),
    ModelScopeRecommendedModel(
        id = "qualcomm_controlnet_canny_gen5_qnn",
        title = "Qualcomm ControlNet Canny · 骁龙 8 Elite Gen 5",
        repoId = "qualcomm/ControlNet-Canny",
        revision = "2e0b3bb550cad49caf0f2e135d1f67bced02e61e",
        description = "基于 Canny 边缘图引导构图的图片生成模型。需要输入控制图，模型包面向骁龙 8 Elite Gen 5 的 Qualcomm NPU。",
        recommendedFileName = "controlnet_canny-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite_gen5_for_galaxy.zip",
        parameterScale = "ControlNet",
        quant = "w8a16 QAIRT 2.45",
        minRamGb = 12,
        tags = listOf("边缘控制", "控制图生图", "Gen5", "QNN", "骁龙 NPU", "Qualcomm"),
        priority = 2,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        visibleInRecommendations = true,
        supportedChipsetCodes = GEN5_QNN_CHIPSETS,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadable = true,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.HEAVY_EXPERIMENTAL,
        imageEngineBundle = gen5QnnBundle(
            id = "qualcomm_controlnet_canny_gen5_qnn_bundle",
            title = "Qualcomm ControlNet Canny Gen5 QNN",
            repoId = "qualcomm/ControlNet-Canny",
            fileName = "controlnet_canny-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite_gen5_for_galaxy.zip",
            revision = "2e0b3bb550cad49caf0f2e135d1f67bced02e61e",
            task = ImageEngineTask.CONTROL_IMAGE
        )
    ),
    ModelScopeRecommendedModel(
        id = "sd15_mnn_512_quality",
        title = "Stable Diffusion 1.5 · MNN 512×512",
        repoId = "MNN/stable-diffusion-v1-5-mnn-opencl",
        revision = SD15_MNN_REVISION,
        description = "通用 Stable Diffusion 1.5 文生图模型，输出 512×512。支持 MNN CPU/OpenCL GPU，此模型包不支持图生图和局部重绘。",
        recommendedFileName = "unet.mnn",
        parameterScale = "SD1.5",
        quant = "MNN",
        minRamGb = 8,
        tags = listOf("本地生图", "MNN", "CPU / OpenCL GPU", "512×512", "ModelScope"),
        priority = 1,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        downloadable = true,
        localImageEngineTier = LocalImageEngineTier.HEAVY_EXPERIMENTAL,
        imageEngineBundle = ImageEngineBundleSpec(
            id = "sd15_mnn_bundle",
            title = "MNN SD1.5 512 模型包",
            components = stableDiffusion15MnnComponents(),
            recommendationId = "sd15_mnn_512_quality",
            runtime = ImageEngineBundleRuntime.MNN_DIFFUSION,
            accelerator = ImageEngineAccelerator.CPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresSmokeTest = true,
            smokeSpec = ImageEngineSmokeSpec(width = 512, height = 512, steps = 20, timeoutSeconds = 600),
            executionProfile = recommendedImageExecutionProfile("sd15_mnn_512_quality")
        )
    ),
    ModelScopeRecommendedModel(
        id = "sd_turbo_512_experimental",
        title = "Stable Diffusion Turbo · 512×512",
        repoId = "AI-ModelScope/sd-turbo",
        revision = "dc8a205ed5961a45a1b99c2913a194e616bd284b",
        description = "少步数文生图模型，适合快速生成草图。默认 512×512、4 步、CFG 1.0，使用 Euler ancestral 采样器。",
        recommendedFileName = "sd_turbo.safetensors",
        parameterScale = "SD-Turbo",
        quant = "FP16",
        minRamGb = 8,
        tags = listOf("本地生图", "Stable Diffusion Turbo", "当前 512 四步预设", "CPU", "ModelScope"),
        priority = 0,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        visibleInRecommendations = true,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadable = true,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.STANDARD,
        imageEngineBundle = ImageEngineBundleSpec(
            id = "sd_turbo_512_experimental_bundle",
            title = "Stable Diffusion Turbo 512 引擎包",
            components = listOf(
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.DIFFUSION,
                    repoId = "AI-ModelScope/sd-turbo",
                    revision = "dc8a205ed5961a45a1b99c2913a194e616bd284b",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "sd_turbo.safetensors",
                    expectedSizeBytes = 5_214_561_328L,
                    sha256 = "3f067a1b943cf162f2b8f8588f6cf5824bd5b4c7d1d88d87164b9ca123616549",
                    relativePath = "sd_turbo.safetensors"
                )
            ),
            recommendationId = "sd_turbo_512_experimental",
            runtime = ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP,
            accelerator = ImageEngineAccelerator.CPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresSmokeTest = true,
            smokeSpec = ImageEngineSmokeSpec(width = 512, height = 512, steps = 4, timeoutSeconds = 600),
            executionProfile = recommendedImageExecutionProfile("sd_turbo_512_experimental"),
            // This is a single complete checkpoint, not a split bundle
            // and not a separately verified 384×384 preset.
            modelFamily = "SD_TURBO"
        )
    ),
    ModelScopeRecommendedModel(
        id = "mnn_sana_edit_v2",
        title = "Sana Edit V2 · MNN",
        repoId = "MNN/MNN-Sana-Edit-V2",
        revision = SANA_EDIT_V2_REVISION,
        description = "偏卡通风格的图像编辑模型，需要输入原图和编辑提示词。使用 MNN 引擎，默认 512×512、10 步。",
        recommendedFileName = "transformer.mnn",
        parameterScale = "Sana Edit V2",
        quant = "MNN",
        minRamGb = 8,
        tags = listOf("本地图像编辑", "Sana", "MNN", "ModelScope", "512x512", "VAE Encoder"),
        priority = 2,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        visibleInRecommendations = true,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadable = true,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.HEAVY_EXPERIMENTAL,
        imageEngineBundle = ImageEngineBundleSpec(
            id = "mnn_sana_edit_v2_bundle",
            title = "MNN Sana Edit V2 图像编辑包",
            components = sanaEditV2MnnComponents(),
            recommendationId = "mnn_sana_edit_v2",
            task = ImageEngineTask.IMAGE_EDIT,
            runtime = ImageEngineBundleRuntime.MNN_DIFFUSION,
            accelerator = ImageEngineAccelerator.CPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresSmokeTest = true,
            smokeSpec = ImageEngineSmokeSpec(
                width = 512,
                height = 512,
                steps = 10,
                timeoutSeconds = 600,
                prompt = ""
            ),
            executionProfile = recommendedImageExecutionProfile("mnn_sana_edit_v2")
        )
    ),
    ModelScopeRecommendedModel(
        id = "z_image_turbo_q4",
        title = "Z-Image Turbo · Q2_K GGUF",
        repoId = "hf/leejet-Z-Image-Turbo-GGUF",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-z_image_turbo_q4",
                revision = "ac91ccab6e7d6601d175a9d9d142f61fc487234d"
            )
        ),
        description = "使用少步数生成图片的模型，Q2_K 量化降低存储占用。下载包含主模型、图像解码器和文本编码器，默认 8 步。",
        recommendedFileName = "z_image_turbo-Q2_K.gguf",
        parameterScale = "6B",
        quant = "Q2_K",
        minRamGb = 8,
        tags = listOf("本地生图", "Z-Image", "Turbo", "Q2_K", "ModelScope"),
        priority = 2,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        downloadable = true,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.LARGE_QUALITY,
        imageEngineBundle = ImageEngineBundleSpec(
            id = "z_image_turbo_q2_bundle",
            title = "Z-Image Turbo Q2_K 引擎包",
            recommendationId = "z_image_turbo_q4",
            runtime = ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP,
            accelerator = ImageEngineAccelerator.CPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresSmokeTest = true,
            smokeSpec = ImageEngineSmokeSpec(width = 512, height = 512, steps = 8, timeoutSeconds = 600),
            components = listOf(
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.DIFFUSION,
                    repoId = "hf/leejet-Z-Image-Turbo-GGUF",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "z_image_turbo-Q2_K.gguf",
                    expectedSizeBytes = 2_592_442_304L,
                    sha256 = "a9cf1b0368e24c2f9d542d2951c01f6f7fc85ed8c9ed39b5b37b15375508d58a"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.VAE,
                    repoId = "Comfy-Org/z_image_turbo",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "split_files/vae/ae.safetensors",
                    expectedSizeBytes = 335_304_388L,
                    sha256 = "afc8e28272cd15db3919bacdb6918ce9c1ed22e96cb12c4d5ed0fba823529e38"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.TEXT_ENCODER,
                    repoId = "unsloth/Qwen3-4B-Instruct-2507-GGUF",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
                    expectedSizeBytes = 2_497_281_120L,
                    sha256 = "3605803b982cb64aead44f6c1b2ae36e3acdb41d8e46c8a94c6533bc4c67e597"
                )
            ),
            executionProfile = recommendedImageExecutionProfile("z_image_turbo_q4"),
            modelFamily = "Z_IMAGE"
        )
    ),
    ModelScopeRecommendedModel(
        id = "flux2_klein_4b_q4",
        title = "FLUX.2 Klein 4B",
        repoId = "hf/leejet-FLUX.2-klein-4B-GGUF",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-flux2_klein_4b_q4",
                revision = "eb3050f7d01a83d238d5541d71cfeb73e7b34a31"
            )
        ),
        description = "4B 蒸馏图片生成模型，适合少步数出图。下载包含主模型、图像解码器和文本编码器，默认 1024×1024、4 步。",
        recommendedFileName = "flux-2-klein-4b-Q4_0.gguf",
        parameterScale = "4B",
        quant = "Q4_0",
        minRamGb = 8,
        tags = listOf("本地生图", "FLUX.2", "少步生成", "GGUF", "ModelScope"),
        priority = 1,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        visibleInRecommendations = true,
        downloadable = true,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.COMPACT_QUALITY,
        imageEngineBundle = ImageEngineBundleSpec(
            id = "flux2_klein_4b_q4_bundle",
            title = "FLUX.2 Klein 4B Q4 引擎包",
            recommendationId = "flux2_klein_4b_q4",
            runtime = ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP,
            accelerator = ImageEngineAccelerator.CPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresSmokeTest = true,
            smokeSpec = ImageEngineSmokeSpec(width = 1024, height = 1024, steps = 4, timeoutSeconds = 900),
            components = listOf(
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.DIFFUSION,
                    repoId = "hf/leejet-FLUX.2-klein-4B-GGUF",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "flux-2-klein-4b-Q4_0.gguf",
                    expectedSizeBytes = 2_460_378_560L,
                    sha256 = "d1023499ef3f2f82ff7c50e6778495195c1b6cc34835741778868428111f9ff4"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.VAE,
                    repoId = "Comfy-Org/flux2-klein-4B",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "split_files/vae/flux2-vae.safetensors",
                    expectedSizeBytes = 336_211_292L,
                    sha256 = "868fe7b343cc8f3a19dbcfcafbc3d5f888802be3f89bd81b65b3621a066ce8f3"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.TEXT_ENCODER,
                    repoId = "unsloth/Qwen3-4B-GGUF",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "Qwen3-4B-Q4_K_M.gguf",
                    expectedSizeBytes = 2_497_281_312L,
                    sha256 = "f6f851777709861056efcdad3af01da38b31223a3ba26e61a4f8bf3a2195813a"
                )
            ),
            executionProfile = recommendedImageExecutionProfile("flux2_klein_4b_q4")
        )
    ),
    ModelScopeRecommendedModel(
        id = "qwen_image_21_mnn_opencl",
        title = "Qwen-Image-2.1 · MNN OpenCL",
        repoId = QWEN_IMAGE_21_MNN_REPO,
        revision = QWEN_IMAGE_21_MNN_REVISION,
        description = "7B 本地文生图模型，DiT 使用 MNN OpenCL GPU，文本编码器和 VAE 使用 CPU。MNN Android 包已验证 7 种比例、Standard/Fast/Tiny 三档尺寸，默认 512×512、20 步；Standard 细节最好，Fast/Tiny 更快但细节较少。官方原始模型的 2K 示例不属于当前 Android MNN 包。建议设备内存 12 GB 以上；骁龙 8 Gen 2 实机约需 10 分钟生成一张，具体速度受设备散热和系统负载影响。图像编辑组件暂不随文生图包下载。模型权重遵循 Qwen Research License（研究用途，非商业使用限制适用），使用前请阅读许可：https://huggingface.co/Qwen/Qwen-Image-2.1/blob/main/LICENSE",
        recommendedFileName = "dit.mnn",
        parameterScale = "7B",
        quant = "MNN int4",
        minRamGb = 12,
        tags = listOf("本地生图", "Qwen-Image-2.1", "MNN", "OpenCL GPU", "7种比例", "Standard/Fast/Tiny", "Qwen Research License"),
        priority = 2,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        visibleInRecommendations = true,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        requiredAbis = setOf("arm64-v8a"),
        downloadable = true,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.HEAVY_EXPERIMENTAL,
        imageEngineBundle = ImageEngineBundleSpec(
            id = "qwen_image_21_mnn_opencl_bundle",
            title = "Qwen-Image-2.1 MNN OpenCL 引擎包",
            recommendationId = "qwen_image_21_mnn_opencl",
            components = qwenImage21MnnComponents(),
            runtime = ImageEngineBundleRuntime.MNN_DIFFUSION,
            accelerator = ImageEngineAccelerator.OPENCL_GPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresSmokeTest = true,
            smokeSpec = ImageEngineSmokeSpec(width = 512, height = 512, steps = 20, timeoutSeconds = 1_500),
            executionProfile = recommendedImageExecutionProfile("qwen_image_21_mnn_opencl")
        )
    ),
    ModelScopeRecommendedModel(
        id = "qwen_image_21_q4_k_m",
        title = "Qwen-Image-2.1 · Q4_K_M GGUF",
        repoId = "unsloth/Qwen-Image-2.1-GGUF",
        // 镜像为 gated 存档，匿名下载回退上游；本条目保持 mirrorSources 空列表。
        description = "Qwen-Image-2.1 文生图的 stable-diffusion.cpp CPU 实验路径。完整包约 10.024 GB，包含 Q4_K_M 主模型、Qwen3-VL-8B 文本编码器和 BF16 VAE；下载大小不代表运行内存需求。移动端默认 512×512、20 步、CFG 6，使用 Euler Flow 和按分辨率自动选择的 flow shift；宽高可在 256–1536 内按 32 的倍数选择，保留用户指定尺寸。仅文生图，不包含图像编辑或 mmproj。所有兼容设备均可下载试运行，实际结果由原生加载和执行决定。Qwen 图像权重遵循 Qwen Research License（研究用途，非商业使用限制适用）；文本编码器遵循 Apache-2.0，后者不改变图像权重许可。模型来源：https://modelscope.cn/models/unsloth/Qwen-Image-2.1-GGUF；使用前请阅读许可：https://huggingface.co/Qwen/Qwen-Image-2.1/blob/main/LICENSE",
        recommendedFileName = "qwen-image-2.1-Q4_K_M.gguf",
        parameterScale = "7B",
        quant = "Q4_K_M",
        minRamGb = 12,
        tags = listOf("本地生图", "Qwen-Image-2.1", "GGUF", "CPU 实验", "ModelScope", "Qwen Research License"),
        priority = 3,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadable = true,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.HEAVY_EXPERIMENTAL,
        imageEngineBundle = ImageEngineBundleSpec(
            id = "qwen_image_21_q4_k_m_bundle",
            title = "Qwen-Image-2.1 Q4_K_M GGUF 引擎包",
            recommendationId = "qwen_image_21_q4_k_m",
            runtime = ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP,
            accelerator = ImageEngineAccelerator.CPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresSmokeTest = true,
            smokeSpec = ImageEngineSmokeSpec(width = 512, height = 512, steps = 20, timeoutSeconds = 1_500),
            components = listOf(
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.DIFFUSION,
                    repoId = "unsloth/Qwen-Image-2.1-GGUF",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "qwen-image-2.1-Q4_K_M.gguf",
                    expectedSizeBytes = 4_199_565_024L,
                    sha256 = "631d532e7ca71e8d90a87c71d3699761a812039d22e3370e87498d87754660fe"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.TEXT_ENCODER,
                    repoId = "unsloth/Qwen3-VL-8B-Instruct-GGUF",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "Qwen3-VL-8B-Instruct-UD-Q4_K_XL.gguf",
                    expectedSizeBytes = 5_148_699_488L,
                    sha256 = "e3d1a6e87c5cb31e054f2c3bc0dd82ffde052f613de5eef3665b7bd33c9b703e"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.VAE,
                    repoId = "unsloth/Qwen-Image-2.1-FP8",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "vae/qwen_image_2.1_vae_bf16.safetensors",
                    expectedSizeBytes = 675_508_656L,
                    sha256 = "71879ffd5321e6d10c3c87513e2b474b1252efa7f3dec2969214a9bf06a6dd5c"
                )
            ),
            executionProfile = recommendedImageExecutionProfile("qwen_image_21_q4_k_m"),
            modelFamily = "QWEN_IMAGE"
        )
    ),
    ModelScopeRecommendedModel(
        id = "qwen_image_2512_q2",
        title = "Qwen-Image 2512 · Q2_K GGUF",
        repoId = "unsloth/Qwen-Image-2512-GGUF",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-qwen_image_2512_q2",
                revision = "3c471f4b32dfab64916023dfa1eac2cbe3c096ff"
            )
        ),
        description = "Qwen-Image 2512 图片生成模型，使用 Q2_K 量化减少存储占用。下载包含完整生成组件，默认 1024×1024、40 步。",
        recommendedFileName = "qwen-image-2512-Q2_K.gguf",
        parameterScale = "Image",
        quant = "Q2_K",
        minRamGb = 12,
        tags = listOf("本地生图", "Qwen-Image", "前沿观察", "ModelScope"),
        priority = 4,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        downloadable = true,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.HEAVY_EXPERIMENTAL,
        imageEngineBundle = ImageEngineBundleSpec(
            id = "qwen_image_2512_q2_bundle",
            title = "Qwen-Image 2512 Q2 引擎包",
            recommendationId = "qwen_image_2512_q2",
            runtime = ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP,
            accelerator = ImageEngineAccelerator.CPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresSmokeTest = true,
            smokeSpec = ImageEngineSmokeSpec(width = 1024, height = 1024, steps = 40, timeoutSeconds = 1200),
            components = listOf(
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.DIFFUSION,
                    repoId = "unsloth/Qwen-Image-2512-GGUF",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "qwen-image-2512-Q2_K.gguf",
                    expectedSizeBytes = 7_737_166_368L,
                    sha256 = "2d50776a528ad3e29e01441f36fe97467652b09f2c3ddb5c342cee678ab55f34"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.VAE,
                    repoId = "Comfy-Org/Qwen-Image_ComfyUI",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "split_files/vae/qwen_image_vae.safetensors",
                    expectedSizeBytes = 253_806_246L,
                    sha256 = "a70580f0213e67967ee9c95f05bb400e8fb08307e017a924bf3441223e023d1f"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.TEXT_ENCODER,
                    repoId = "unsloth/Qwen2.5-VL-7B-Instruct-GGUF",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf",
                    expectedSizeBytes = 4_683_072_384L,
                    sha256 = "d16776dcd9a28d42758c2958ed3a752aabf20a305252cd64ff2be72b4a78c503"
                )
            ),
            executionProfile = recommendedImageExecutionProfile("qwen_image_2512_q2"),
            modelFamily = "QWEN_IMAGE"
        )
    ),
    ModelScopeRecommendedModel(
        id = "longcat_image_q4",
        title = "LongCat-Image · Q4_0 GGUF",
        repoId = "vantagewithai/LongCat-Image-GGUF",
        // The whole three-component download (diffusion main model, VAE and Qwen2.5-VL text
        // encoder) is mirrored under one immutable commit with the upstream paths and filenames
        // preserved byte-for-byte. A mirror hit only changes where those bytes are transferred
        // from; every component still has to match the pinned size/SHA-256 below.
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-longcat_image_q4",
                revision = "c07daa7b899ed78258b2425555849c982573afec"
            )
        ),
        description = "LongCat-Image 图片生成模型，使用 Q4_0 量化。下载包含主模型、图像解码器和文本编码器，默认 1024×1024、20 步。",
        recommendedFileName = "LongCat-Image-Q4_0.gguf",
        parameterScale = "Image",
        quant = "Q4_0",
        minRamGb = 12,
        tags = listOf("本地生图", "LongCat", "前沿观察", "GGUF", "ModelScope"),
        priority = 3,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        downloadable = true,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.HEAVY_EXPERIMENTAL,
        imageEngineBundle = ImageEngineBundleSpec(
            id = "longcat_image_q4_bundle",
            title = "LongCat-Image Q4 引擎包",
            recommendationId = "longcat_image_q4",
            runtime = ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP,
            accelerator = ImageEngineAccelerator.CPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresSmokeTest = true,
            smokeSpec = ImageEngineSmokeSpec(width = 1024, height = 1024, steps = 20, timeoutSeconds = 1200),
            components = listOf(
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.DIFFUSION,
                    repoId = "vantagewithai/LongCat-Image-GGUF",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "comfy/LongCat-Image-Q4_0.gguf",
                    expectedSizeBytes = 3_591_090_400L,
                    sha256 = "d494513ea95e82fb7069cdb914738f22dfc940fc770000fbbc8ad0a7a445f601"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.VAE,
                    repoId = "Comfy-Org/z_image_turbo",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "split_files/vae/ae.safetensors",
                    expectedSizeBytes = 335_304_388L,
                    sha256 = "afc8e28272cd15db3919bacdb6918ce9c1ed22e96cb12c4d5ed0fba823529e38"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.TEXT_ENCODER,
                    repoId = "unsloth/Qwen2.5-VL-7B-Instruct-GGUF",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf",
                    expectedSizeBytes = 4_683_072_384L,
                    sha256 = "d16776dcd9a28d42758c2958ed3a752aabf20a305252cd64ff2be72b4a78c503"
                )
            ),
            executionProfile = recommendedImageExecutionProfile("longcat_image_q4"),
            modelFamily = "LONGCAT_IMAGE"
        )
    ),
    ModelScopeRecommendedModel(
        id = "anima_preview_q4",
        title = "Anima Preview · Q4_K_M GGUF",
        repoId = "Bedovyy/Anima-GGUF",
        revision = "main",
        description = "Anima Preview 文生图的 stable-diffusion.cpp CPU 实验路径（非商业许可，仅限个人非商业本地实验）。完整包约 2.87 GB：Q4_K_M 主模型、Qwen3-0.6B 文本编码器和 Qwen-Image VAE；默认 512×512、8 步、CFG 6，Euler + Flow，16 通道 DiT。宽高可在 256–1024 内按 64 的倍数选择，仅文生图。所有兼容设备均可下载试运行，实际结果由原生加载和执行决定。主模型 GGUF 来自 Bedovyy/Anima-GGUF；VAE 与文本编码器来自 circlestone-labs/Anima。模型权重遵循 circlestone-labs Anima 的非商业许可（license: other），使用前请阅读 https://huggingface.co/circlestone-labs/Anima ；本应用不随 APK 分发权重。",
        recommendedFileName = "anima-preview-Q4_K_M.gguf",
        parameterScale = "Anima Preview",
        quant = "Q4_K_M",
        minRamGb = 8,
        tags = listOf("本地生图", "Anima", "GGUF", "CPU 实验", "Hugging Face", "非商业许可", "16 通道 DiT"),
        priority = 4,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadable = true,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        downloadBlockReason = null,
        localImageEngineTier = LocalImageEngineTier.HEAVY_EXPERIMENTAL,
        imageEngineBundle = ImageEngineBundleSpec(
            id = "anima_preview_q4_bundle",
            title = "Anima Preview Q4 引擎包",
            recommendationId = "anima_preview_q4",
            runtime = ImageEngineBundleRuntime.STABLE_DIFFUSION_CPP,
            accelerator = ImageEngineAccelerator.CPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresSmokeTest = true,
            smokeSpec = ImageEngineSmokeSpec(width = 512, height = 512, steps = 8, timeoutSeconds = 1_800),
            components = listOf(
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.DIFFUSION,
                    repoId = "Bedovyy/Anima-GGUF",
                    revision = "main",
                    provider = ModelRepositoryProvider.HUGGING_FACE,
                    fileName = "anima-preview-Q4_K_M.gguf",
                    expectedSizeBytes = 1_421_648_000L,
                    sha256 = "219ff28288177b526ec3197309045ab0c11ede88ed7d6f6a27d0148033a8de00"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.VAE,
                    repoId = "circlestone-labs/Anima",
                    revision = "main",
                    provider = ModelRepositoryProvider.HUGGING_FACE,
                    fileName = "split_files/vae/qwen_image_vae.safetensors",
                    expectedSizeBytes = 253_806_246L,
                    sha256 = "a70580f0213e67967ee9c95f05bb400e8fb08307e017a924bf3441223e023d1f"
                ),
                ImageEngineBundleComponentSpec(
                    role = ImageEngineBundleComponentRole.TEXT_ENCODER,
                    repoId = "circlestone-labs/Anima",
                    revision = "main",
                    provider = ModelRepositoryProvider.HUGGING_FACE,
                    fileName = "split_files/text_encoders/qwen_3_06b_base.safetensors",
                    expectedSizeBytes = 1_192_135_096L,
                    sha256 = "cd2a512003e2f9f3cd3c32a9c3573f820bb28c940f73c57b1ddaa983d9223eba"
                )
            ),
            executionProfile = recommendedImageExecutionProfile("anima_preview_q4"),
            modelFamily = "ANIMA"
        )
    ),
    ModelScopeRecommendedModel(
        id = "mediatek_anima_npu_np9",
        title = "Anima · 天玑 NPU (NPUG + DLA)",
        repoId = "lyydfys/anima-npug-dla-mt6993-nc",
        revision = "9abfacd6606c044a786bdf85ea74b248b6744ea8",
        description = "同一 Anima 模型的 AOT 变体（按 SoC/DLA 与分辨率编译）：已验证 MT6993/NP9/L1024s4，512×512、6 步。下载时可选择固定包（Prompt 固定，约 1.8 GB，约 43 秒/张）或动态包（支持任意文本，约 3.3 GB，约 111 秒/张）；下载前需同意 CircleStone 非商业许可与 NVIDIA 声明。其他档位未验证；仅限非商业使用，商用模型/衍生物需单独授权。",
        recommendedFileName = "bundles/mca-mediatek-reference-v4-fixed.zip",
        parameterScale = "Anima",
        quant = "NPUG + DLA · w8/w16",
        minRamGb = 8,
        tags = listOf("Anima", "天玑 NPU", "MediaTek", "Neuron", "DLA", "NPUG", "v4", "变体", "已验证", "非商业"),
        priority = 1,
        kind = ModelScopeRecommendedKind.IMAGE,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LOCAL_IMAGE,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadable = true,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        downloadBlockReason = null,
        plannedImageAccelerator = ImageEngineAccelerator.MEDIATEK_NPU,
        manualImportRequired = false,
        remoteImageBundle = ImageEngineRemoteBundleSpec(
            recommendationId = "mediatek_anima_npu_np9",
            descriptorUrl = "https://modelscope.cn/models/lyydfys/anima-npug-dla-mt6993-nc/resolve/9abfacd6606c044a786bdf85ea74b248b6744ea8/download.json",
            descriptorBytes = 1_102L,
            descriptorSha256 = "8bbe8b63ff538bc4a1f30d2390669a1ed8aa3d6a504a11d97cd4e5236b48e5c8",
            license = "CircleStone-Labs-Non-Commercial-1.2",
            licenseUrl = "https://modelscope.cn/models/lyydfys/anima-npug-dla-mt6993-nc/resolve/9abfacd6606c044a786bdf85ea74b248b6744ea8/LICENSE.md",
            noticeUrl = "https://modelscope.cn/models/lyydfys/anima-npug-dla-mt6993-nc/resolve/9abfacd6606c044a786bdf85ea74b248b6744ea8/NOTICE.txt",
            defaultVariantId = "dynamic",
            variants = listOf(
                ImageEngineRemoteBundleVariant(
                    id = "fixed",
                    conditioningMode = "FIXED_CONTEXT",
                    file = "bundles/mca-mediatek-reference-v4-fixed.zip",
                    url = "https://modelscope.cn/models/lyydfys/anima-npug-dla-mt6993-nc/resolve/54c1e5607e4b86b86f9603789f87a5a4347636ac/bundles/mca-mediatek-reference-v4-fixed.zip",
                    sizeBytes = 1_830_262_377L,
                    sha256 = "438440754de27f49a395bce448dc8c2fe2df944c83f90a980b438e431fdbce9f"
                ),
                ImageEngineRemoteBundleVariant(
                    id = "dynamic",
                    conditioningMode = "DYNAMIC_TEXT",
                    file = "bundles/mca-mediatek-reference-v4-dynamic.zip",
                    url = "https://modelscope.cn/models/lyydfys/anima-npug-dla-mt6993-nc/resolve/54c1e5607e4b86b86f9603789f87a5a4347636ac/bundles/mca-mediatek-reference-v4-dynamic.zip",
                    sizeBytes = 3_292_929_429L,
                    sha256 = "e4c020640fcf567ce743c364a36a67a85a4eb29d54a166025f6db132cd7070fe"
                )
            )
        )
    )
)
