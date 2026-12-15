package com.muyuchat.core.download

/** Keep the two target shards and the code-calibrated draft on one release. */
val QWEN4_HEXQ2K_DFLASH2: ModelScopeRecommendedModel = run {
    val primary = "Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf"
    ModelScopeRecommendedModel(
        id = "qwen4_35b_a3b_hexq2k_dflash2",
        title = "Qwen4-35B-A3B HEXQ2K + DFlash2",
        repoId = "lyydfys/MCA-Qwen4-35B-A3B-HEXQ2K",
        revision = "57896eadedcdfef41698d67f5793aef0a80122f0",
        description = "完整 256 专家 MoE，适合聊天与代码生成。一次下载两片主模型和 MCA DFlash2 Code v2 草稿，共 24.78 GB。建议至少 12 GB 内存，并预留安装空间。支持 Hexagon 加速，也可使用 CPU。",
        recommendedFileName = primary,
        parameterScale = "35B-A3B",
        quant = "HEXQ2K",
        minRamGb = 12,
        tags = listOf("35B-A3B", "MoE", "GGUF", "双分片", "DFlash2", "Hexagon", "魔搭"),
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
            expectedSizeBytes = 335_442_144L,
            sha256 = "bd4bf359b94162a51afc369074a8707f099ec5fbfb8876dc8f1eed5b2c71b8e2"
        )
    )
}
