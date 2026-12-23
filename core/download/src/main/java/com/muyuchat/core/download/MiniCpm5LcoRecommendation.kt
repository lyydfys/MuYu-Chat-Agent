package com.muyuchat.core.download

const val MINICPM5_LCO_SHA256 = "eaf2ebe86871055a18785b2dc2ab57879db6da36bf6d01bf0a5742aef5870e17"
const val MINICPM5_LCO_BYTES = 6_819_610_624L

val MINICPM5_LCO_HYBRID = miniCpmLco(false)
val MINICPM5_LCO_DSPARK = miniCpmLco(true)

private fun miniCpmLco(draft: Boolean): ModelScopeRecommendedModel {
    val name = "MiniCPM5-15B-A2.5B"
    val primary = "$name-Q3_gud-LCO-" + if (draft) "NPU.gguf" else "Hybrid.gguf"
    return ModelScopeRecommendedModel(
        id = if (draft) "minicpm5_lco_npu_dspark" else "minicpm5_lco_hybrid",
        title = if (draft) "$name 极速版 · NPU + DSpark" else "$name 均衡版 · GPU + NPU",
        repoId = "lyydfys/MCA-$name-" + if (draft) "DSpark" else "Hybrid",
        revision = if (draft) "106913471a2d95cfb1e98ea447bb50926d3df5a2" else "dc3f1bd9e5595da94f112e13ff9696cdc0657545",
        description = if (draft) {
            "主模型与 DSpark Q8_0 草稿共 7.28 GB。建议 16 GB 内存，空间充足时 27 层专家全部常驻，内存不足时减少常驻层数或按需加载。"
        } else {
            "单文件 6.82 GB，无需草稿。GPU 处理路由专家，NPU 处理注意力与共享专家，减少固定缓存需求。建议 12 GB 内存。"
        },
        recommendedFileName = primary,
        parameterScale = "15B-A2.5B",
        quant = "Q3_gud-LCO",
        minRamGb = if (draft) 16 else 12,
        tags = listOf("MiniCPM5", "MoE", "GGUF", "Hexagon", if (draft) "DSpark" else "OpenCL", "魔搭"),
        priority = 1,
        status = RecommendedModelStatus.EXPERIMENTAL,
        group = ModelScopeRecommendedGroup.QUALITY_CHAT,
        downloadPolicy = RecommendedModelDownloadPolicy.ALL_DEVICES,
        computeBackend = RecommendedComputeBackend.NPU,
        ggufShards = if (draft) listOf(GgufShardSpec(primary, MINICPM5_LCO_BYTES, MINICPM5_LCO_SHA256)) else emptyList(),
        dflash2Draft = if (draft) DFlash2DraftSpec(
            460_627_904L, "9195a6fbfdd1665da7c9f7c62e655fc49a00b7b548b29d7af19fffd02fd4c5f4"
        ) else null
    )
}
