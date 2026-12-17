package com.muyuchat.core.download

/**
 * MiniCPM5-15B-A2.5B MCA-calibrated K4 card.
 *
 * K4 is the device-validated quantization of MiniCPM5-15B-A2.5B: one pass from
 * the official BF16 GGUF with the pinned imatrix (all 334 two-dimensional
 * matrices Q4_K, 84 F32 vectors), 8.44 GB single file. It passed the 3-round +
 * heat formal run and the 10/10 visual review on a 12 GB Snapdragon 8 Elite
 * device, so the catalogue points at the published MCA mirror instead of the
 * larger official Q4_K_M. No draft companion is attached because the upstream
 * DSpark draft measured slower than it saves on the current HTP cache path.
 */
val MINICPM5_15B_A2_5B_K4: ModelScopeRecommendedModel = run {
    val primary = "MiniCPM5-15B-A2.5B-K4.gguf"
    ModelScopeRecommendedModel(
        id = "minicpm5_15b_a2_5b_k4",
        title = "MiniCPM5-15B-A2.5B K4",
        repoId = "lyydfys/MCA-MiniCPM5-15B-A2.5B-K4",
        revision = "6943c3f02d9b8ffb96411a5389fd2db6faeddae8",
        description = "完整 160 专家稀疏 MoE 文本模型（15B 总参数、约 2.5B 激活），MCA 校准 K4 量化（官方 BF16 重定量，Q4_K 单文件 8.44 GB）。12 GB 设备已验证（6.44 t/s，视觉复核 10/10），无草稿；适合 12 GB 及以上内存，支持 Hexagon 加速。",
        recommendedFileName = primary,
        parameterScale = "15B-A2.5B",
        quant = "K4",
        minRamGb = 12,
        tags = listOf("15B-A2.5B", "MoE", "GGUF", "K4", "Hexagon", "魔搭"),
        priority = 1,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.QUALITY_CHAT,
        provider = ModelRepositoryProvider.MODELSCOPE,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        chatRuntime = RecommendedChatRuntime.GGUF,
        computeBackend = RecommendedComputeBackend.CPU
    )
}
