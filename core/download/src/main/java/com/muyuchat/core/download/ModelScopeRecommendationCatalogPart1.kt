package com.muyuchat.core.download

internal val RECOMMENDED_MODELS_PART_1 = listOf(
    // Gemma 4 LiteRT-LM matrix: keep the three model sizes and the
    // three execution transports visible together. Hardware labels
    // are recommendation hints; every card remains downloadable.
    ModelScopeRecommendedModel(
        id = "gemma4_e2b_litertlm_cpu",
        title = "Gemma 4 E2B 无审查 · LiteRT-LM CPU",
        repoId = "PeppX/gemma-4-e2b-uncensored-litertlm",
        revision = "0adcc4e5497d0bd4202a7a6f2c72c00d1a0d4be9",
        description = "纯文本聊天模型，不包含视觉权重，不能识别图片。适合日常问答与写作；社区低拒答版本，INT4 量化，约 2.4 GB，32K 上下文。需要图文聊天请使用 gemma4_e2b_qat_q4_0_gguf（官方 QAT GGUF+mmproj）或低拒答版 gemma4_e2b_uncensored_gguf（Huihui GGUF+mmproj）。",
        recommendedFileName = "gemma-4-E2B-it-Uncensored-MAX.litertlm",
        parameterScale = "E2B",
        quant = "INT4",
        minRamGb = 8,
        tags = listOf("Gemma 4", "E2B", "LiteRT-LM", "CPU", "纯文本", "无审查"),
        priority = 5,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.CPU
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_e2b_litertlm_gpu",
        title = "Gemma 4 E2B · GPU + MTP",
        repoId = "lyydfys/MCA-Gemma-4-E2B-GPU-MTP",
        revision = "5b68b79ac9744c1eed5a60270b3b443f484eaf39",
        description = "Google 官方 LiteRT-LM GPU 包，内置 MTP 投机解码，约 2.39 GB。优先追求生成速度。Google 在 Galaxy S26 Ultra 的任务基准为 66.5～91.7 token/s，实际速度随设备和任务变化。",
        recommendedFileName = "gemma-4-E2B-it-gpu.litertlm",
        parameterScale = "E2B",
        quant = "INT4",
        minRamGb = 8,
        tags = listOf("Gemma 4", "E2B", "LiteRT-LM", "GPU", "MTP"),
        priority = 6,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.GPU
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_e2b_litertlm_npu",
        title = "Gemma 4 E2B · LiteRT-LM Qualcomm NPU",
        // The repository publishes exactly one Qualcomm NPU LiteRT-LM
        // container (a QCS8275 compile target). There is no SM8750-named
        // file, so the catalog must not advertise one. The chipset codes
        // below stay advisory ranking hints: every device keeps the
        // download, and the real native load decides compatibility.
        repoId = "litert-community/gemma-4-E2B-it-litert-lm",
        revision = "master",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-gemma4_e2b_litertlm_npu",
                revision = "c0142154595e10cc108a8e6162aea626f23f1100"
            )
        ),
        description = "使用 Qualcomm NPU 加速的轻量文本聊天模型。官方 LiteRT-LM 仓库只发布 Qualcomm QCS8275 编译目标，没有 SM8750 命名的专版文件；骁龙设备可下载，实际兼容性由原生加载与执行确认。",
        recommendedFileName = "gemma-4-E2B-it_Qualcomm_QCS8275.litertlm",
        parameterScale = "E2B",
        quant = "Qualcomm",
        minRamGb = 8,
        tags = listOf("Gemma 4", "E2B", "LiteRT-LM", "Qualcomm NPU", "QCS8275 编译目标"),
        priority = 7,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ANY_SNAPDRAGON,
        supportedChipsetCodes = setOf("SM8750", "SM8750P"),
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.NPU
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_e4b_litertlm_cpu",
        title = "Gemma 4 E4B 无审查 · LiteRT-LM CPU",
        repoId = "olekk/gemma-4-E4B-it-abliterated-litert-lm",
        revision = "a4eecccd3b0ba1777660180cda60a396eedcb8aa",
        description = "多语种聊天模型，适合问答与写作。社区低拒答版本，使用 CPU 运行，模型文件约 3.66 GB；包内含视觉标记，但 MCA 当前按文本口径且未做图片 turn 验收，需要已接入的官方图文包请用 gemma4_e4b_qat_q4_0_gguf。",
        recommendedFileName = "gemma-4-E4B-it-abliterated.litertlm",
        parameterScale = "E4B",
        quant = "LiteRT-LM",
        minRamGb = 12,
        tags = listOf("Gemma 4", "E4B", "LiteRT-LM", "CPU", "Abliterated", "无审查"),
        priority = 8,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.CPU
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_e4b_litertlm_gpu",
        title = "Gemma 4 E4B · GPU + MTP",
        repoId = "lyydfys/MCA-Gemma-4-E4B-GPU-MTP",
        revision = "525e50e0995a168c49178f965964945fba7db61d",
        description = "Google 官方 LiteRT-LM GPU 包，内置 MTP 投机解码，约 3.36 GB。兼顾模型能力与速度。Google 在 Galaxy S26 Ultra 的任务基准为 36.7～49.4 token/s，实际速度随设备和任务变化。",
        recommendedFileName = "gemma-4-E4B-it-gpu.litertlm",
        parameterScale = "E4B",
        quant = "LiteRT-LM",
        minRamGb = 12,
        tags = listOf("Gemma 4", "E4B", "LiteRT-LM", "GPU", "MTP"),
        priority = 9,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.GPU
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_e4b_litertlm_npu",
        title = "Gemma 4 E4B · LiteRT-LM Qualcomm NPU（暂无专版）",
        // DarrenJiaImbue's similarly named bundle is a bouncer
        // classifier for a forked runtime, not a Qualcomm LiteRT-LM
        // model. Do not advertise it as an NPU backend. Keep a visible
        // card so the matrix explains the gap and links to the
        // official Qualcomm release page, but make the absent artifact
        // an explicit, concrete download block.
        repoId = "qualcomm/Gemma-4-E4B-it",
        revision = "main",
        description = "Gemma 4 E4B 的 Qualcomm NPU 类别。当前仓库未提供对应的 LiteRT-LM 文件，可选择同系列 CPU 或 GPU 版本。",
        recommendedFileName = "",
        parameterScale = "E4B",
        quant = "暂无 LiteRT-LM 专版",
        minRamGb = 16,
        tags = listOf("Gemma 4", "E4B", "LiteRT-LM", "Qualcomm NPU", "暂无专版"),
        priority = 10,
        status = RecommendedModelStatus.PENDING_INTEGRATION,
        // No same-model Qualcomm LiteRT-LM container is published. Keep the
        // explanation addressable in the catalog without showing an
        // unavailable download card in the user-facing recommendation list.
        visibleInRecommendations = false,
        group = ModelScopeRecommendedGroup.QUALITY_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadable = false,
        downloadBlockReason = "当前仓库没有可确认的 E4B LiteRT-LM Qualcomm 专版：qualcomm/Gemma-4-E4B-it 只有 README、LICENSE 和 release_assets.json，其中 release_assets.json 仅列出 q4_0 通用 geniex_llamacpp GGUF，没有 w4a16 芯片包或 .litertlm 文件；请使用 CPU/GPU 官方包或单独接入 GenieX QAIRT。",
        downloadPolicy = RecommendedModelDownloadPolicy.ANY_SNAPDRAGON,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.NPU
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_12b_litertlm_cpu",
        title = "Gemma 4 12B · LiteRT-LM CPU",
        repoId = "litert-community/gemma-4-12B-it-litert-lm",
        // ModelScope exposes this repository on `master`; `main`
        // responds with HTTP 200 but an empty Files list.
        revision = "master",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-gemma4_12b_litertlm_cpu",
                revision = "e171ab3b05c8d828a7c137249a1c6eb1597fff68"
            )
        ),
        description = "12B 多语种文本聊天模型，适合大内存设备。使用 CPU 运行，模型文件约 6.5 GB。",
        recommendedFileName = "gemma-4-12B-it.litertlm",
        parameterScale = "12B",
        quant = "LiteRT-LM",
        minRamGb = 24,
        tags = listOf("Gemma 4", "12B", "LiteRT-LM", "CPU", "高内存"),
        priority = 11,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.QUALITY_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.CPU
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_12b_litertlm_gpu",
        title = "Gemma 4 12B · GPU + MTP",
        repoId = "lyydfys/MCA-Gemma-4-12B-GPU-MTP",
        revision = "7944e438807818be572fdff497fb23f29469d305",
        description = "Google 官方 LiteRT-LM GPU 包，内置 MTP 投机解码，约 6.41 GB。建议有 24 GB 内存的设备，实际表现以真机运行结果为准。",
        recommendedFileName = "gemma-4-12B-it-gpu.litertlm",
        parameterScale = "12B",
        quant = "LiteRT-LM",
        minRamGb = 24,
        tags = listOf("Gemma 4", "12B", "LiteRT-LM", "GPU", "MTP", "高内存"),
        priority = 12,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.QUALITY_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.GPU
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_26b_a4b_litertlm_gpu",
        title = "Gemma 4 26B-A4B · GPU + MTP",
        repoId = "lyydfys/MCA-Gemma-4-26B-A4B-GPU-MTP",
        revision = "044103d18f7b4861325736c57cf6082f9696b4e9",
        description = "Google 官方 LiteRT-LM GPU 包，支持 MTP 投机解码，约 16.66 GB。建议 24 GB 或以上内存，性能与兼容性以实际运行结果为准。",
        recommendedFileName = "gemma-4-26B-A4B-it-gpu.litertlm",
        parameterScale = "26B-A4B",
        quant = "LiteRT-LM",
        minRamGb = 24,
        tags = listOf("Gemma 4", "26B-A4B", "LiteRT-LM", "GPU", "MTP", "高内存"),
        priority = 210,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.QUALITY_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.GPU
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_31b_litertlm_gpu",
        title = "Gemma 4 31B · GPU + MTP",
        repoId = "lyydfys/MCA-Gemma-4-31B-GPU-MTP",
        revision = "c9a3d38320875a0a2e0d762846bd858a42a1b0de",
        description = "Google 官方 LiteRT-LM GPU 包，支持 MTP 投机解码，约 20.13 GB。建议 32 GB 或以上内存，性能与兼容性以实际运行结果为准。",
        recommendedFileName = "gemma-4-31B-it-gpu.litertlm",
        parameterScale = "31B",
        quant = "LiteRT-LM",
        minRamGb = 32,
        tags = listOf("Gemma 4", "31B", "LiteRT-LM", "GPU", "MTP", "高内存"),
        priority = 211,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.QUALITY_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.GPU
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_12b_litertlm_npu",
        title = "Gemma 4 12B · LiteRT-LM Qualcomm NPU（暂无专版）",
        repoId = "litert-community/gemma-4-12B-it-litert-lm",
        revision = "master",
        description = "Gemma 4 12B 的 Qualcomm NPU 类别。当前官方仓库只发布一张 Intel NPU（PTL）容器，没有 Qualcomm LiteRT-LM 文件；可选择同系列 CPU 或 GPU 版本。",
        recommendedFileName = "",
        parameterScale = "12B",
        quant = "暂无 LiteRT-LM 专版",
        minRamGb = 24,
        tags = listOf("Gemma 4", "12B", "LiteRT-LM", "Qualcomm NPU", "暂无专版"),
        priority = 13,
        status = RecommendedModelStatus.PENDING_INTEGRATION,
        // Official 12B repository ships only an Intel PTL NPU container; no
        // Qualcomm LiteRT-LM NPU artifact exists. Hide the placeholder from
        // recommendations instead of advertising an unavailable card.
        visibleInRecommendations = false,
        group = ModelScopeRecommendedGroup.QUALITY_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadable = false,
        downloadBlockReason = "当前官方 12B 仓库只有 gemma4-12B-it-Intel_PTL_NPU.litertlm（Intel NPU），没有可确认的 Qualcomm LiteRT-LM .litertlm 专版；请使用 CPU/GPU 文件。",
        downloadPolicy = RecommendedModelDownloadPolicy.ANY_SNAPDRAGON,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.NPU
    ),
    ModelScopeRecommendedModel(
        id = "qwen35_08b_mnn36",
        title = "Qwen3.5-0.8B 标准版 · MNN 3.6",
        repoId = "cix/Qwen3.5-0.8B-mnn",
        revision = QWEN35_08B_MNN36_REVISION,
        description = "轻量中文图文聊天模型。社区 cix 使用 MNN 3.6.1 导出的 Qwen3.5 0.8B 标准版，完整包包含聊天权重、分词器和图片理解组件。",
        recommendedFileName = "config.json",
        parameterScale = "0.8B",
        quant = "MNN",
        minRamGb = 4,
        tags = listOf("标准版", "低内存", "图文聊天", "Qwen3.5", "MNN", "ModelScope"),
        priority = 0,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.MNN,
        mnnModelBundle = MnnModelBundleSpec(
            id = "qwen35_08b_mnn36_bundle",
            title = "Qwen3.5 0.8B 标准版 MNN 3.6",
            repoId = "cix/Qwen3.5-0.8B-mnn",
            revision = QWEN35_08B_MNN36_REVISION,
            provider = ModelRepositoryProvider.MODELSCOPE,
            installProfile = MnnModelBundleInstallProfile.STANDARD,
            components = qwen35CommunityMnnComponents(
                tokenizerFileName = "tokenizer.mtok",
                requiresEmbeddingFile = false,
                requiresVision = true
            )
        )
    ),
    ModelScopeRecommendedModel(
        id = "qwen35_08b_uncensored_mnn",
        title = "Qwen3.5-0.8B 低拒答版 · MNN",
        repoId = "darkmaniac7/Qwen3.5-0.8B-uncensored-MNN",
        revision = QWEN35_08B_UNCENSORED_MNN_REVISION,
        description = "社区低拒答文本版，基于 Huihui Qwen3.5 0.8B 转换，保留原来源下载。此来源的 MNN 3.5.0 视觉图无法在当前 MNN 3.6 runtime 加载，因此仅提供文本聊天；图片理解请使用标准版 MNN 3.6 完整包或 qwen35_08b_abliterated_gguf（GGUF+mmproj）。",
        recommendedFileName = "config.json",
        parameterScale = "0.8B",
        quant = "MNN",
        minRamGb = 4,
        tags = listOf("低拒答", "低内存", "Qwen3.5", "MNN", "Hugging Face"),
        priority = 10,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.MNN,
        mnnModelBundle = MnnModelBundleSpec(
            id = "qwen35_08b_uncensored_mnn_bundle",
            title = "Qwen3.5 0.8B 低拒答 MNN",
            repoId = "darkmaniac7/Qwen3.5-0.8B-uncensored-MNN",
            revision = QWEN35_08B_UNCENSORED_MNN_REVISION,
            provider = ModelRepositoryProvider.HUGGING_FACE,
            installProfile = MnnModelBundleInstallProfile.TEXT_ONLY,
            components = qwen35CommunityMnnComponents(
                tokenizerFileName = "tokenizer.mtok",
                requiresVision = false
            )
        )
    ),
    ModelScopeRecommendedModel(
        id = "qwen35_08b_abliterated_gguf",
        title = "Qwen3.5-0.8B 低拒答版 · GGUF + mmproj",
        repoId = "mradermacher/Huihui-Qwen3.5-0.8B-abliterated-GGUF",
        revision = QWEN35_08B_ABLITERATED_GGUF_REVISION,
        description = "Qwen3.5-0.8B 的 Huihui abliterated 社区低拒答版本，Q4_K_M 主模型约 0.53GB 加 f16 mmproj 约 0.20GB，提供图文聊天；Apache-2.0，社区衍生，未真机验收。用于补充只能文本的 MNN 低拒答变体。",
        recommendedFileName = "Huihui-Qwen3.5-0.8B-abliterated.Q4_K_M.gguf",
        parameterScale = "0.8B",
        quant = "Q4_K_M",
        minRamGb = 4,
        tags = listOf("低拒答", "图文聊天", "Qwen3.5", "GGUF", "mmproj", "Hugging Face"),
        priority = 2,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.GGUF,
        computeBackend = RecommendedComputeBackend.CPU,
        visionModelBundle = communityLowRefusalGgufVisionBundle(
            id = "qwen35_08b_abliterated_gguf_vision_bundle",
            title = "Qwen3.5 0.8B 低拒答图文包",
            repoId = "mradermacher/Huihui-Qwen3.5-0.8B-abliterated-GGUF",
            revision = QWEN35_08B_ABLITERATED_GGUF_REVISION,
            mainFileName = "Huihui-Qwen3.5-0.8B-abliterated.Q4_K_M.gguf",
            projectorFileName = "Huihui-Qwen3.5-0.8B-abliterated.mmproj-f16.gguf"
        )
    ),
    ModelScopeRecommendedModel(
        id = "qwen35_2b_q4",
        title = "Qwen3.5-2B MNN",
        repoId = "MNN/Qwen3.5-2B-MNN",
        revision = QWEN35_2B_MNN_REVISION,
        description = "轻量中文多模态模型，支持日常聊天与图片理解。下载包含文本和视觉组件的完整 MNN 模型包。",
        recommendedFileName = "config.json",
        parameterScale = "2B",
        quant = "MNN",
        minRamGb = 6,
        tags = listOf("轻量", "图文聊天", "Qwen3.5", "MNN", "ModelScope"),
        priority = 1,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        chatRuntime = RecommendedChatRuntime.MNN,
        mnnModelBundle = MnnModelBundleSpec(
            id = "qwen35_2b_mnn_bundle",
            title = "Qwen3.5 2B MNN",
            repoId = "MNN/Qwen3.5-2B-MNN",
            revision = QWEN35_2B_MNN_REVISION,
            components = qwen35CommunityMnnComponents(
                tokenizerFileName = "tokenizer.txt",
                requiresVision = true
            )
        )
    ),
    ModelScopeRecommendedModel(
        id = "qwen35_2b_abliterated_gguf",
        title = "Qwen3.5-2B 低拒答版 · GGUF + mmproj",
        repoId = "mradermacher/Huihui-Qwen3.5-2B-abliterated-GGUF",
        revision = QWEN35_2B_ABLITERATED_GGUF_REVISION,
        description = "支持文本聊天与图片理解的社区低拒答模型。下载包含 Q4_K_M 主模型与匹配的视觉组件。",
        recommendedFileName = "Huihui-Qwen3.5-2B-abliterated.Q4_K_M.gguf",
        parameterScale = "2B",
        quant = "Q4_K_M",
        minRamGb = 6,
        tags = listOf("低拒答", "图文聊天", "Qwen3.5", "GGUF", "Hugging Face"),
        priority = 1,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.GGUF,
        visionModelBundle = communityLowRefusalGgufVisionBundle(
            id = "qwen35_2b_abliterated_gguf_vision_bundle",
            title = "Qwen3.5 2B 低拒答图文包",
            repoId = "mradermacher/Huihui-Qwen3.5-2B-abliterated-GGUF",
            revision = QWEN35_2B_ABLITERATED_GGUF_REVISION,
            mainFileName = "Huihui-Qwen3.5-2B-abliterated.Q4_K_M.gguf",
            projectorFileName = "Huihui-Qwen3.5-2B-abliterated.mmproj-f16.gguf"
        )
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_e2b_iq4",
        title = "Gemma 4 E2B IT MNN",
        repoId = "MNN/gemma-4-E2B-it-MNN",
        revision = GEMMA4_E2B_MNN_REVISION,
        description = "面向手机的轻量多语种模型。此 MNN 模型包提供文本聊天，不包含图片和音频输入功能；需要图文聊天请使用 gemma4_e2b_qat_q4_0_gguf（官方 QAT GGUF+mmproj）。",
        recommendedFileName = "config.json",
        parameterScale = "E2B",
        quant = "MNN",
        minRamGb = 6,
        tags = listOf("Gemma 4", "多语种", "MNN", "ModelScope"),
        priority = 2,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        chatRuntime = RecommendedChatRuntime.MNN,
        mnnModelBundle = MnnModelBundleSpec(
            id = "gemma4_e2b_mnn_bundle",
            title = "Gemma 4 E2B it MNN",
            repoId = "MNN/gemma-4-E2B-it-MNN",
            revision = GEMMA4_E2B_MNN_REVISION,
            installProfile = MnnModelBundleInstallProfile.TEXT_ONLY,
            components = gemmaTextOnlyMnnComponents()
        )
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_e2b_uncensored_gguf",
        title = "Gemma 4 E2B IT 低拒答版 · GGUF",
        repoId = "huihui-ai/Huihui-gemma-4-E2B-it-qat-q4_0-unquantized-abliterated-GGUF",
        revision = GEMMA4_E2B_UNCENSORED_GGUF_REVISION,
        description = "Gemma 4 E2B 的社区低拒答 GGUF 版本（Huihui abliterated，基于 QAT q4_0 未量化权重再量化 Q4_K；仓库标注 Apache-2.0，遵循上游 Gemma 许可条款）。已接入同仓库 mmproj-model-bf16 视觉投影器并默认下载绑定；图片理解尚未真机验收，若视觉加载失败，需移除/解绑投影器后再按文本使用。",
        recommendedFileName = "Huihui-gemma-4-E2B-it-qat-q4_0-unquantized-abliterated-Q4_K.gguf",
        parameterScale = "E2B",
        quant = "Q4_K",
        minRamGb = 6,
        tags = listOf("低拒答", "Gemma 4", "GGUF", "图文聊天", "Hugging Face", "mmproj"),
        priority = 2,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.GGUF,
        visionModelBundle = communityLowRefusalGgufVisionBundle(
            id = "gemma4_e2b_uncensored_gguf_vision_bundle",
            title = "Gemma 4 E2B 低拒答图文包",
            repoId = "huihui-ai/Huihui-gemma-4-E2B-it-qat-q4_0-unquantized-abliterated-GGUF",
            revision = GEMMA4_E2B_UNCENSORED_GGUF_REVISION,
            mainFileName = "Huihui-gemma-4-E2B-it-qat-q4_0-unquantized-abliterated-Q4_K.gguf",
            projectorFileName = "mmproj-model-bf16.gguf"
        )
    ),
    ModelScopeRecommendedModel(
        id = "gemma4_e2b_qat_q4_0_gguf",
        title = "Gemma 4 E2B IT QAT · GGUF + mmproj",
        repoId = "google/gemma-4-E2B-it-qat-q4_0-gguf",
        revision = "675cff42a74c774d6cb76f76d8eacb49b48c9b93",
        description = "Google Gemma 4 E2B 的官方 QAT q4_0 权重，约 3.35GB，配套 gemma-4-E2B-it-mmproj.gguf（约 0.99GB，默认一并下载）；标准版多模态图文包，图片理解尚未真机验收。",
        recommendedFileName = "gemma-4-E2B_q4_0-it.gguf",
        parameterScale = "E2B",
        quant = "Q4_0 (QAT)",
        minRamGb = 8,
        tags = listOf("多语种", "Gemma 4", "QAT", "Q4_0", "图文聊天", "GGUF", "Hugging Face", "mmproj"),
        priority = 5,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.GGUF,
        computeBackend = RecommendedComputeBackend.CPU,
        visionModelBundle = hfGgufVisionBundle(
            id = "gemma4_e2b_qat_q4_0_gguf_vision_bundle",
            title = "Gemma 4 E2B QAT 图文包",
            repoId = "google/gemma-4-E2B-it-qat-q4_0-gguf",
            revision = "675cff42a74c774d6cb76f76d8eacb49b48c9b93",
            mainFileName = "gemma-4-E2B_q4_0-it.gguf",
            projectorFileName = "gemma-4-E2B-it-mmproj.gguf"
        )
    ),
    NANBEIGE_43_3B_Q4_K_M_DFLASH2,
    NANBEIGE_43_3B_IQ4_NL_DFLASH2,
    ModelScopeRecommendedModel(
        id = "nanbeige43_3b_litertlm_htp",
        title = "Nanbeige4.3-3B · LiteRT-LM HTP",
        repoId = "lyydfys/MCA-Nanbeige4.3-3B-LiteRT-LM",
        revision = "a0563982d6bec1b1916aba822ff23460f932bdab",
        description = "Nanbeige4.3-3B 的独立 LiteRT-LM Qualcomm HTP 包，约 3.11 GB。使用 MCA LiteRT-LM 运行时和 NPU/HTP 路径，和 GGUF + DFlash2 版本分开安装。该包已完成本地结构检查与文本生成检查，实际设备兼容性仍由原生加载和执行确认。",
        recommendedFileName = "Nanbeige4.3-3B-SM8750.litertlm",
        parameterScale = "3B",
        quant = "LiteRT-LM",
        minRamGb = 8,
        tags = listOf("Nanbeige", "3B", "LiteRT-LM", "HTP", "Qualcomm NPU", "低功耗", "魔搭"),
        priority = 2,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.LITERT_LM,
        computeBackend = RecommendedComputeBackend.NPU
    ),
    ModelScopeRecommendedModel(
        id = "bitcpm4_cann_3b_tq2",
        title = "BitCPM4-CANN 3B TQ2",
        repoId = "OpenBMB/BitCPM-CANN-3B-gguf",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-bitcpm4_cann_3b_tq2",
                revision = "d8bb47d25f6a53a02cd610f0f119d4972b30e235"
            )
        ),
        description = "面向移动端的中文聊天模型。使用 TQ2_0 量化降低模型存储与运行内存需求。",
        recommendedFileName = "bitcpm4-3b-tq2_0.gguf",
        parameterScale = "3B",
        quant = "TQ2_0",
        minRamGb = 6,
        tags = listOf("中文", "侧端", "OpenBMB", "ModelScope"),
        priority = 2,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT
    ),
    ModelScopeRecommendedModel(
        id = "bitcpm4_cann_1b_tq2",
        title = "BitCPM4-CANN 1B TQ2",
        repoId = "OpenBMB/BitCPM-CANN-1B-gguf",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-bitcpm4_cann_1b_tq2",
                revision = "fd937cf46d84eac8b05bdc5bb27c5ac0443afa2d"
            )
        ),
        description = "小体积中文聊天模型，适合内存较少的设备。使用 TQ2_0 量化。",
        recommendedFileName = "bitcpm4-1b-tq2_0.gguf",
        parameterScale = "1B",
        quant = "TQ2_0",
        minRamGb = 4,
        tags = listOf("低内存", "中文", "OpenBMB", "ModelScope"),
        priority = 3,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT
    ),
    ModelScopeRecommendedModel(
        id = "qwen3_vl_4b_qairt_w4a16",
        title = "Qwen3-VL-4B-Instruct",
        // GenieX QAIRT chat entries resolve through the publisher's
        // release_assets.json at this pinned revision, not through a
        // repository file. `recommendedFileName` therefore records the exact
        // geniex_qairt w4a16 asset that release_assets.json publishes for the
        // catalog's declared Snapdragon family on Qualcomm's official
        // ModelScope publisher repository. The per-device asset is still
        // chosen at download time from the same pinned metadata.
        repoId = "Qualcomm-AI-Hub/Qwen3-VL-4B-Instruct",
        revision = "f4bbf7528aaeb6bb021fb919ca4eee9c31fc0aa6",
        description = "旗舰 NPU 图文模型，同一模型直接完成聊天和图片理解。经 Qualcomm 官方魔搭发布页固定版本解析，使用 QAIRT 2.45 w4a16 芯片包；尚未完成本机真机验收。",
        recommendedFileName = "qwen3_vl_4b_instruct-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite.zip",
        parameterScale = "4B",
        quant = "w4a16 QAIRT",
        minRamGb = 12,
        tags = listOf("图文聊天", "QNN", "QAIRT", "骁龙 NPU", "Qualcomm"),
        priority = 0,
        status = RecommendedModelStatus.EXPERIMENTAL,
        supportedChipsetCodes = QAIRT_MOBILE_CHIPSETS,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        chatRuntime = RecommendedChatRuntime.GENIEX_QAIRT
    ),
    ModelScopeRecommendedModel(
        id = "qwen3_06b_qairt_w4a16",
        title = "Qwen3-0.6B · QAIRT",
        repoId = "Qualcomm-AI-Hub/Qwen3-0.6B",
        revision = "8d882209706fc4da72c08097611377ad1752a70c",
        description = "Qualcomm 官方轻量 NPU 文本模型。适合较低内存设备；与 4B 模型独立提供，不支持图片输入。经 Qualcomm 官方魔搭发布页固定版本解析，使用 QAIRT 2.45 w4a16；实际兼容性由原生加载和执行确认。",
        recommendedFileName = "qwen3_0_6b-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite.zip",
        parameterScale = "0.6B",
        quant = "w4a16 QAIRT",
        minRamGb = 6,
        tags = listOf("纯文本", "低内存", "QNN", "QAIRT", "Qualcomm"),
        priority = 2,
        status = RecommendedModelStatus.EXPERIMENTAL,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        supportedChipsetCodes = QAIRT_MOBILE_CHIPSETS,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        chatRuntime = RecommendedChatRuntime.GENIEX_QAIRT
    ),
    ModelScopeRecommendedModel(
        id = "qwen3_4b_2507_qairt_w4a16",
        title = "Qwen3-4B-Instruct-2507",
        repoId = "Qualcomm-AI-Hub/Qwen3-4B-Instruct-2507",
        revision = "4a7c5020fc3e279f4bf3bb79bded90c53ba22ad2",
        description = "使用 Qualcomm NPU 加速的文本聊天模型。支持中文问答与写作，不支持图片输入。经 Qualcomm 官方魔搭发布页固定版本解析，使用 QAIRT 2.45 w4a16；尚未完成本机真机验收。",
        recommendedFileName = "qwen3_4b_instruct_2507-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite.zip",
        parameterScale = "4B",
        quant = "w4a16 QAIRT",
        minRamGb = 16,
        tags = listOf("纯文本", "中文", "QNN", "QAIRT", "骁龙 NPU", "Qualcomm"),
        priority = 1,
        status = RecommendedModelStatus.EXPERIMENTAL,
        supportedChipsetCodes = QAIRT_MOBILE_CHIPSETS,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        chatRuntime = RecommendedChatRuntime.GENIEX_QAIRT
    ),
    ModelScopeRecommendedModel(
        id = "qwen35_4b_uncensored_mnn",
        title = "Qwen3.5-4B 低拒答版 · MNN",
        repoId = "darkmaniac7/Qwen3.5-4B-uncensored-MNN",
        revision = QWEN35_4B_UNCENSORED_MNN_REVISION,
        description = "适合中文问答与写作的社区低拒答模型。基于 Huihui Qwen3.5 4B 转换，此 MNN 模型包仅提供文本聊天；需要图片理解请使用 qwen35_4b_abliterated_gguf（GGUF+mmproj）。",
        recommendedFileName = "config.json",
        parameterScale = "4B",
        quant = "MNN",
        minRamGb = 8,
        tags = listOf("低拒答", "Qwen3.5", "MNN", "Hugging Face"),
        priority = 0,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.MNN,
        mnnModelBundle = MnnModelBundleSpec(
            id = "qwen35_4b_uncensored_mnn_bundle",
            title = "Qwen3.5 4B 低拒答 MNN",
            repoId = "darkmaniac7/Qwen3.5-4B-uncensored-MNN",
            revision = QWEN35_4B_UNCENSORED_MNN_REVISION,
            provider = ModelRepositoryProvider.HUGGING_FACE,
            installProfile = MnnModelBundleInstallProfile.TEXT_ONLY,
            components = qwen35CommunityMnnComponents(tokenizerFileName = "tokenizer.txt")
        )
    ),
    ModelScopeRecommendedModel(
        id = "qwen35_4b_abliterated_gguf",
        title = "Qwen3.5-4B 低拒答版 · GGUF + mmproj",
        repoId = "mradermacher/Huihui-Qwen3.5-4B-abliterated-GGUF",
        revision = QWEN35_4B_ABLITERATED_GGUF_REVISION,
        description = "Qwen3.5-4B 的 Huihui abliterated 社区低拒答版本，Q4_K_M 主模型约 2.71GB 加 f16 mmproj 约 0.67GB，提供图文聊天；Apache-2.0，社区衍生，未真机验收。用于补充只能文本的 MNN 低拒答变体。",
        recommendedFileName = "Huihui-Qwen3.5-4B-abliterated.Q4_K_M.gguf",
        parameterScale = "4B",
        quant = "Q4_K_M",
        minRamGb = 8,
        tags = listOf("低拒答", "图文聊天", "Qwen3.5", "GGUF", "mmproj", "Hugging Face"),
        priority = 1,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.GGUF,
        computeBackend = RecommendedComputeBackend.CPU,
        visionModelBundle = communityLowRefusalGgufVisionBundle(
            id = "qwen35_4b_abliterated_gguf_vision_bundle",
            title = "Qwen3.5 4B 低拒答图文包",
            repoId = "mradermacher/Huihui-Qwen3.5-4B-abliterated-GGUF",
            revision = QWEN35_4B_ABLITERATED_GGUF_REVISION,
            mainFileName = "Huihui-Qwen3.5-4B-abliterated.Q4_K_M.gguf",
            projectorFileName = "Huihui-Qwen3.5-4B-abliterated.mmproj-f16.gguf"
        )
    ),
    ModelScopeRecommendedModel(
        id = "bitcpm4_cann_8b_tq2",
        title = "BitCPM4-CANN 8B TQ2",
        repoId = "OpenBMB/BitCPM-CANN-8B-gguf",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-bitcpm4_cann_8b_tq2",
                revision = "5de49b9c0304e1c4774a5c32bff28e013d7e4754"
            )
        ),
        description = "面向移动端的中文聊天模型。8B 规模、TQ2_0 量化，适合内存较充裕的设备。",
        recommendedFileName = "bitcpm4-8b-tq2_0.gguf",
        parameterScale = "8B",
        quant = "TQ2_0",
        minRamGb = 8,
        tags = listOf("中文", "侧端", "OpenBMB", "ModelScope"),
        priority = 1,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.MAIN_CHAT
    ),
    ModelScopeRecommendedModel(
        id = "minicpm_v46_q4",
        title = "MiniCPM-V 4.6 Q4_K_M + mmproj",
        repoId = "OpenBMB/MiniCPM-V-4.6-gguf",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-minicpm_v46_q4",
                revision = "8f463e70fce1f7038dba286bcbf10d69a687ea3a"
            )
        ),
        description = "支持文本聊天与图片理解的多模态模型。下载包含主模型和视觉组件，可在聊天页发送图片提问。",
        recommendedFileName = "MiniCPM-V-4_6-Q4_K_M.gguf",
        parameterScale = "V-4.6",
        quant = "Q4_K_M",
        minRamGb = 8,
        tags = listOf("多模态聊天", "图片输入", "中文", "OpenBMB", "ModelScope"),
        priority = 1,
        kind = ModelScopeRecommendedKind.CHAT,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        visionModelBundle = VisionModelBundleSpec(
            id = "minicpm_v46_q4_vision_bundle",
            title = "MiniCPM-V 4.6 Q4 多模态聊天包",
            runtime = VisionModelBundleRuntime.GGUF_MMPROJ,
            accelerator = VisionModelAccelerator.CPU,
            minDeviceTier = ImageEngineMinDeviceTier.ANY,
            requiresQnnRuntime = false,
            requiresSmokeTest = true,
            smokeSpec = VisionModelSmokeSpec(
                imageWidth = 448,
                imageHeight = 448,
                prompt = "请用中文描述这张图片",
                timeoutSeconds = 120
            ),
            components = listOf(
                VisionModelBundleComponentSpec(
                    role = VisionModelBundleComponentRole.MAIN_MODEL,
                    repoId = "OpenBMB/MiniCPM-V-4.6-gguf",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "MiniCPM-V-4_6-Q4_K_M.gguf"
                ),
                VisionModelBundleComponentSpec(
                    role = VisionModelBundleComponentRole.PROJECTOR,
                    repoId = "OpenBMB/MiniCPM-V-4.6-gguf",
                    revision = "master",
                    provider = ModelRepositoryProvider.MODELSCOPE,
                    fileName = "mmproj-model-f16.gguf"
                )
            )
        )
    ),
)
