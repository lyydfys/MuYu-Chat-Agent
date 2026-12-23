package com.muyuchat.core.download

/**
 * Device-verified Nanbeige4.3-3B IQ4_NL + DFlash2 Q4_0-mix bundle hosted on
 * the MCA ModelScope namespace. Replaces the unbundled official Q4_K_M card as
 * the recommended Nanbeige4.3-3B entry.
 */
val NANBEIGE_43_3B_IQ4_NL_DFLASH2: ModelScopeRecommendedModel = run {
    val primary = "Nanbeige4.3-3B-IQ4_NL.gguf"
    ModelScopeRecommendedModel(
        id = "nanbeige43_3b_iq4_nl_dflash2",
        title = "Nanbeige4.3-3B HTP 基线 + DFlash2",
        repoId = "lyydfys/MCA-Nanbeige4.3-3B-IQ4_NL",
        revision = "68031327ec2c415c45902186c3127fd9f9280c1d",
        description = "BOSS直聘南北阁 3B 中英文 Looped Transformer（22 层权重循环两遍），IQ4_NL 主模型配套 DFlash2 Q4_0-mix 草稿。正式推荐以 HTP 单步验证基线为主，中文短题优先保持逐步一致；质量安全动态调度仍处于独立验证阶段，未把不稳定的树验证模式列为正式速度承诺。SM8750P HTP0 历史纯解码约 11.12 t/s。构建未启用 Hexagon 后端时回落 CPU，不限制机型下载。",
        recommendedFileName = primary,
        parameterScale = "3B",
        quant = "IQ4_NL",
        minRamGb = 8,
        tags = listOf("Nanbeige", "3B", "IQ4_NL", "DFlash2", "Hexagon HTP", "Qualcomm NPU", "中文", "魔搭"),
        priority = 1,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.LIGHT_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.GGUF,
        computeBackend = RecommendedComputeBackend.NPU,
        ggufShards = listOf(
            GgufShardSpec(
                fileName = primary,
                expectedSizeBytes = 2_490_192_800L,
                sha256 = "b02a838ff7a6a1744c4840ee2fca91587229707e70bdbb66d562d42c46c06047"
            )
        ),
        dflash2Draft = DFlash2DraftSpec(
            expectedSizeBytes = 549_987_552L,
            sha256 = "b17eac6eb185dbdbd594b96762e74d9ac6937cafbb82a2e4e76e203444bfb3bc"
        )
    )
}
