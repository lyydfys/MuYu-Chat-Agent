package com.muyuchat.core.download

/** Code v3 is the MCA package name for the RadixArk DFlash2 Q8_0 draft. */
val QWEN4_HEXQ2K_DFLASH2: ModelScopeRecommendedModel = run {
    val primary = "Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf"
    ModelScopeRecommendedModel(
        id = "qwen4_35b_a3b_hexq2k_dflash2",
        title = "Qwen4-35B-A3B HEXQ2K + Code v3",
        repoId = "lyydfys/MCA-Qwen4-35B-A3B-HEXQ2K",
        revision = "84e11b77d56fdf61c1f08edecdd00d2f75d3278d",
        description = "完整 256 专家 MoE，适合离线聊天与代码生成。含双分片主模型和 Code v3 草稿（RadixArk DFlash2 Q8_0），文字套装共 24.87 GB，含视觉组件共 25.77 GB。四个文件均由 MCA 魔搭仓库提供。视觉投影器使用 Unsloth Qwen4 mmproj-F16（尚未真机验收），随分片下载并绑定后尝试图片理解，若视觉加载失败，需移除/解绑投影器后再按文本使用。建议至少 12 GB 内存并预留额外空间，支持 Hexagon 加速和 CPU 运行。",
        recommendedFileName = primary,
        parameterScale = "35B-A3B",
        quant = "HEXQ2K",
        minRamGb = 12,
        tags = listOf("35B-A3B", "MoE", "GGUF", "双分片", "Code v3", "DFlash2", "Hexagon", "魔搭", "图文聊天", "mmproj"),
        priority = 1,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.QUALITY_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.GGUF,
        computeBackend = RecommendedComputeBackend.CPU,
        ggufShards = listOf(
            GgufShardSpec(
                fileName = primary,
                expectedSizeBytes = 12_922_970_208L,
                sha256 = "e9e21a445df8efd4824ec5dc7c5a907cc9c84d17e48ed7760d698efbcf225089"
            ),
            GgufShardSpec(
                fileName = "Qwen4-35B-A3B-HEXQ2K-00002-of-00002.gguf",
                expectedSizeBytes = 11_520_258_240L,
                sha256 = "419b93856e79a6f2338160d98d3b6b75042c57786af92c3010405b7b808dc4b4"
            )
        ),
        dflash2Draft = DFlash2DraftSpec(
            expectedSizeBytes = 431_123_776L,
            sha256 = "e738c27675318a72ce83ff8d38b0bd73cc4c59fd3c7d331533b09c4a84827384"
        ),
        ggufShardProjector = GgufVisionProjectorSpec(
            repoId = "unsloth/Qwen4-35B-A3B-GGUF",
            revision = QWEN4_UNSLOTH_MMPROJ_REVISION,
            provider = ModelRepositoryProvider.HUGGING_FACE,
            fileName = "mmproj-F16.gguf",
            expectedSizeBytes = 899_283_200L,
            sha256 = "3805de49141d2695d7d399ec67766b9f9d9b5f7b00050c1f3e78b3793be77ac6"
        )
    )
}
