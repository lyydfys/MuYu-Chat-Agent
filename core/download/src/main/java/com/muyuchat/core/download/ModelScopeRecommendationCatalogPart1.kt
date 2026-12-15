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
        description = "纯文本聊天模型，不包含视觉权重，不能识别图片。适合日常问答与写作；社区低拒答版本，INT4 量化，约 2.4 GB，32K 上下文。",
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
        title = "Gemma 4 E2B · LiteRT-LM GPU",
        // The official GPU-specialized artifact is a different file
        // from the community uncensored CPU package above. Keeping
        // the two catalog entries separate prevents the resolver from
        // silently downloading a CPU/general bundle for a GPU card.
        repoId = "litert-community/gemma-4-E2B-it-litert-lm",
        revision = "master",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-gemma4_e2b_litertlm_gpu",
                revision = "653b1e81973cfe85eee0604454f65278b85b733a"
            )
        ),
        description = "面向手机 GPU 的轻量多语种聊天模型。使用官方 LiteRT-LM GPU 模型包，INT4 量化。",
        recommendedFileName = "gemma-4-E2B-it-gpu.litertlm",
        parameterScale = "E2B",
        quant = "INT4",
        minRamGb = 8,
        tags = listOf("Gemma 4", "E2B", "LiteRT-LM", "GPU", "官方后端包"),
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
        description = "多语种文本聊天模型，适合问答与写作。社区低拒答版本，使用 CPU 运行，模型文件约 3.66 GB。",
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
        title = "Gemma 4 E4B · LiteRT-LM GPU",
        repoId = "litert-community/gemma-4-E4B-it-litert-lm",
        revision = "master",
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-gemma4_e4b_litertlm_gpu",
                revision = "46829de4e30ff08544d1a6a8811b44e045aa2175"
            )
        ),
        description = "面向手机 GPU 的多语种聊天模型。使用官方 LiteRT-LM GPU 模型包。",
        recommendedFileName = "gemma-4-E4B-it-gpu.litertlm",
        parameterScale = "E4B",
        quant = "LiteRT-LM",
        minRamGb = 12,
        tags = listOf("Gemma 4", "E4B", "LiteRT-LM", "GPU", "官方后端包"),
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
        title = "Gemma 4 12B · LiteRT-LM GPU",
        repoId = "litert-community/gemma-4-12B-it-litert-lm",
        revision = "master",
        description = "12B 多语种文本聊天模型，适合大内存设备。使用官方 LiteRT-LM GPU 模型包，文件约 5.99 GB。",
        recommendedFileName = "gemma-4-12B-it-gpu.litertlm",
        parameterScale = "12B",
        quant = "LiteRT-LM",
        minRamGb = 24,
        tags = listOf("Gemma 4", "12B", "LiteRT-LM", "GPU", "高内存"),
        priority = 12,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.QUALITY_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        // The single artifact this card downloads is mirrored under an immutable commit that was
        // byte-verified against the catalog file (6,195,740,192 B / SHA-256 ee487447…). hf-mirror
        // normally answers at ~2.2 MB/s from mainland networks while the provider host throttles
        // large anonymous downloads. A mirror hit only changes the transfer URL: the provider
        // listing still owns the size/SHA-256 contract this file must match.
        mirrorSources = listOf(
            MirrorSource(
                repoId = "lyydfys/mca-gemma4_12b_litertlm_gpu",
                revision = "e1037233e9eab9ae491beeb1599157225389179d"
            )
        ),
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
        description = "社区低拒答版本，基于 Huihui Qwen3.5 0.8B 转换，保留原来源下载。此来源的 MNN 3.5.0 视觉图无法在当前 MNN 3.6 runtime 加载；图片理解请使用标准版 MNN 3.6 完整包。",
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
            components = qwen35CommunityMnnComponents(
                tokenizerFileName = "tokenizer.mtok",
                requiresVision = true
            )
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
        visibleInRecommendations = false,
        status = RecommendedModelStatus.RECOMMENDED,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        chatRuntime = RecommendedChatRuntime.MNN,
        mnnModelBundle = MnnModelBundleSpec(
            id = "qwen35_2b_mnn_bundle",
            title = "Qwen3.5 2B MNN",
            repoId = "MNN/Qwen3.5-2B-MNN",
            revision = QWEN35_2B_MNN_REVISION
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
        description = "面向手机的轻量多语种模型。此 MNN 模型包提供文本聊天，不包含图片和音频输入功能。",
        recommendedFileName = "config.json",
        parameterScale = "E2B",
        quant = "MNN",
        minRamGb = 6,
        tags = listOf("Gemma 4", "多语种", "MNN", "ModelScope"),
        priority = 2,
        visibleInRecommendations = false,
        status = RecommendedModelStatus.RECOMMENDED,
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
        repoId = "TrevorJS/gemma-4-E2B-it-uncensored-GGUF",
        revision = GEMMA4_E2B_UNCENSORED_GGUF_REVISION,
        description = "轻量多语种文本聊天模型，使用 Q4_K_M 量化。社区低拒答版本，遵循上游 Gemma 许可条款。",
        recommendedFileName = "gemma-4-E2B-it-uncensored-Q4_K_M.gguf",
        parameterScale = "E2B",
        quant = "Q4_K_M",
        minRamGb = 6,
        tags = listOf("低拒答", "Gemma 4", "文本聊天", "GGUF", "Hugging Face"),
        priority = 2,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.GGUF
    ),
    ModelScopeRecommendedModel(
        id = "nanbeige43_3b_q4_k_m",
        title = "Nanbeige4.3-3B 智能体版 · Hexagon NPU",
        repoId = "nanbeige/Nanbeige4.3-3B-GGUF",
        revision = NANBEIGE_43_3B_GGUF_REVISION,
        description = "BOSS直聘南北阁开源的 3B 中英文文本模型，Looped Transformer 结构（22 层权重循环两遍），Q4_K_M 量化约 2.6 GiB。走 MCA 内置 llama.cpp 的 Hexagon HTP 卸载，SM8750P 实测加载 1.9s、prefill 517 t/s、decode 9.7 t/s，且与 CPU 路径逐位等价。构建未启用 Hexagon 后端时静默回落 CPU，不影响下载与运行。",
        recommendedFileName = "Nanbeige4.3-3B-Q4_K_M.gguf",
        parameterScale = "3B",
        quant = "Q4_K_M",
        minRamGb = 8,
        tags = listOf("Nanbeige", "3B", "GGUF", "Hexagon HTP", "Qualcomm NPU", "中文", "智能体", "ModelScope"),
        priority = 3,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.GGUF,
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
        visibleInRecommendations = false,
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
        visibleInRecommendations = false,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT
    ),
    ModelScopeRecommendedModel(
        id = "qwen3_vl_4b_qairt_w4a16",
        title = "Qwen3-VL-4B-Instruct",
        // GenieX QAIRT chat entries resolve through the publisher's
        // release_assets.json at this pinned revision, not through a
        // repository file. `recommendedFileName` therefore records the exact
        // geniex_qairt w4a16 asset that release_assets.json publishes for the
        // catalog's declared Snapdragon family (the Elite "-for-galaxy" build,
        // because no generic Elite key is published). The per-device asset is
        // still chosen at download time from the same pinned metadata.
        repoId = "qualcomm/Qwen3-VL-4B-Instruct",
        revision = "main",
        description = "旗舰 NPU 图文首选，同一模型直接完成聊天和图片理解。",
        recommendedFileName = "qwen3_vl_4b_instruct-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite_for_galaxy.zip",
        parameterScale = "4B",
        quant = "w4a16 QAIRT",
        minRamGb = 12,
        tags = listOf("图文聊天", "QNN", "QAIRT", "骁龙 NPU", "Qualcomm"),
        priority = 0,
        status = RecommendedModelStatus.RECOMMENDED,
        supportedChipsetCodes = QAIRT_MOBILE_CHIPSETS,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        chatRuntime = RecommendedChatRuntime.GENIEX_QAIRT
    ),
    ModelScopeRecommendedModel(
        id = "qwen3_06b_qairt_w4a16",
        title = "Qwen3-0.6B · QAIRT",
        repoId = "qualcomm/Qwen3-0.6B",
        revision = "f0864d635cfbd6f5e43f29d19ce0a01a5fa3f1e4",
        description = "Qualcomm 官方轻量 NPU 文本模型。适合较低内存设备；与 4B 模型独立提供，不支持图片输入。实际兼容性由原生加载和执行确认。",
        recommendedFileName = "qwen3_0_6b-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite_for_galaxy.zip",
        parameterScale = "0.6B",
        quant = "w4a16 QAIRT",
        minRamGb = 6,
        tags = listOf("纯文本", "低内存", "QNN", "QAIRT", "Qualcomm"),
        priority = 2,
        status = RecommendedModelStatus.EXPERIMENTAL,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        supportedChipsetCodes = QAIRT_MOBILE_CHIPSETS,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        chatRuntime = RecommendedChatRuntime.GENIEX_QAIRT
    ),
    ModelScopeRecommendedModel(
        id = "qwen3_4b_2507_qairt_w4a16",
        title = "Qwen3-4B-Instruct-2507",
        repoId = "qualcomm/Qwen3-4B-Instruct-2507",
        revision = "main",
        description = "使用 Qualcomm NPU 加速的文本聊天模型。支持中文问答与写作，不支持图片输入。",
        recommendedFileName = "qwen3_4b_instruct_2507-geniex_qairt-w4a16-qualcomm_snapdragon_8_elite_for_galaxy.zip",
        parameterScale = "4B",
        quant = "w4a16 QAIRT",
        minRamGb = 16,
        tags = listOf("纯文本", "中文", "QNN", "QAIRT", "骁龙 NPU", "Qualcomm"),
        priority = 1,
        status = RecommendedModelStatus.RECOMMENDED,
        supportedChipsetCodes = QAIRT_MOBILE_CHIPSETS,
        group = ModelScopeRecommendedGroup.MAIN_CHAT,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        chatRuntime = RecommendedChatRuntime.GENIEX_QAIRT
    ),
    ModelScopeRecommendedModel(
        id = "qwen35_4b_uncensored_mnn",
        title = "Qwen3.5-4B 低拒答版 · MNN",
        repoId = "darkmaniac7/Qwen3.5-4B-uncensored-MNN",
        revision = QWEN35_4B_UNCENSORED_MNN_REVISION,
        description = "适合中文问答与写作的社区低拒答模型。基于 Huihui Qwen3.5 4B 转换，此 MNN 模型包仅提供文本聊天。",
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
        visibleInRecommendations = false,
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
        visibleInRecommendations = false,
        kind = ModelScopeRecommendedKind.CHAT,
        status = RecommendedModelStatus.RECOMMENDED,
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
