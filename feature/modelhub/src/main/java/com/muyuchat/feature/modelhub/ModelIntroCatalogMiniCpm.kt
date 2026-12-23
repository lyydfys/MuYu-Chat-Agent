package com.muyuchat.feature.modelhub

/**
 * OpenBMB MiniCPM5 / MiniCPM-V introductions. Release dates are the official
 * Hugging Face repository creation dates; leaderboard rows are 2026-12 snapshots.
 */
internal fun minicpmModelIntros(): Map<String, ModelIntro> {
    val m5_2b = ModelIntro(
        releaseDate = "2026-09-06",
        publisher = "OpenBMB（面壁智能）",
        license = "Apache-2.0",
        parameters = "2B 级（约 2.5B 稠密，AA 记 2.6B）",
        contextLength = "131,072（128K）",
        summary = "MiniCPM5 系列的 2B 级稠密文本模型，面向端侧与资源受限场景；官方强调推理、工具调用、代码 Agent 与长上下文能力，支持 128K 上下文，Apache-2.0。",
        capabilities = listOf(
            "文本对话与推理",
            "工具调用与代码 Agent",
            "128K 长上下文",
            "中英等多语言"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "70.2"),
            aaPercent("AA-LCR", "59.3"),
            aaPercent("SciCode", "26.3"),
            aaPercent("τ³-banking", "20.8"),
            aaPercent("HLE Diamond", "3.8"),
            aaBriefcase("431.8")
        )
    )
    val m5_1b = ModelIntro(
        releaseDate = "2026-05-21",
        publisher = "OpenBMB（面壁智能）",
        license = "Apache-2.0",
        parameters = "1B 级（约 1.08B 稠密，AA 记 1B）",
        contextLength = "131,072（128K；AA 记 128,000）",
        summary = "MiniCPM5 系列的 1B 级端侧文本模型，官方强调在低内存设备上提供本地助手、工具调用与推理能力，支持 128K 上下文，Apache-2.0。",
        capabilities = listOf(
            "文本对话与轻量推理",
            "工具调用与结构化输出",
            "128K 长上下文",
            "超低内存端侧部署"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "27.8"),
            aaPercent("IFBench", "49.3"),
            aaPercent("τ²-bench", "81.0"),
            aaPercent("AA-LCR", "6.0")
        )
    )
    val m5_15b = ModelIntro(
        releaseDate = "2026-11-18",
        publisher = "OpenBMB（面壁智能）",
        license = "Apache-2.0",
        parameters = "15B 总参 / 2.5B 激活（160 专家稀疏 MoE）",
        contextLength = "524,288（512K）",
        summary = "MiniCPM5 系列的 15B-A2.5B 稀疏 MoE 文本模型，160 专家、每 token 约 2.5B 激活；面向长上下文、工具调用与复杂推理，支持 512K 上下文，Apache-2.0。",
        capabilities = listOf(
            "文本对话与复杂推理",
            "160 专家稀疏 MoE，激活参数约 2.5B",
            "512K 长上下文",
            "工具调用与 Agent 任务"
        ),
        benchmarks = listOf(
            aaBriefcase("792.0"),
            aaPercent("Omniscience 准确率", "22.9"),
            aaPercent("HLE Diamond", "8.2"),
            aaPercent("MLCR-AA", "6.1"),
            aaPercent("FrontierCode 2.0", "2.8"),
            aaPercent("CritPt v2 Hard", "1.5")
        )
    )
    val v46 = ModelIntro(
        releaseDate = "2026-04-13",
        publisher = "OpenBMB（面壁智能）",
        license = "Apache-2.0",
        parameters = "1.3B 级（SigLIP2-400M 视觉编码器 + Qwen3.5-0.8B 语言底座，AA 记 1.3B）",
        contextLength = "262,000（AA 记录，以官方页为准）",
        summary = "MiniCPM-V 4.6 是面向端侧的高效多模态模型，支持单图、多图与视频理解，采用 4x/16x 混合视觉 token 压缩以降低视觉推理开销；Apache-2.0。",
        capabilities = listOf(
            "文本对话与指令跟随",
            "图片、多图与视频理解（MCA 仅接入图片）",
            "高效视觉 token 压缩",
            "中英文 OCR 与文档理解"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "30.5"),
            aaPercent("MMMU-Pro", "37.9")
        )
    )
    val v47_1b = ModelIntro(
        releaseDate = "2026-10-06",
        publisher = "OpenBMB（面壁智能）",
        license = "Apache-2.0",
        parameters = "1B 级（MiniCPM-V 4.7 端侧档）",
        contextLength = "未核实（以官方模型页为准）",
        summary = "MiniCPM-V 4.7 的 1B 级端侧档，支持单图、多图与视频理解；MNN 导出说明其采用 16x 视觉压缩、最多 9 张图切片，并使用混合视觉 token 压缩降低推理成本，Apache-2.0。",
        capabilities = listOf(
            "单图、多图与视频理解（MCA 仅接入图片）",
            "端侧高效视觉推理",
            "中英文 OCR 与文档理解"
        )
    )
    val v47_35b = ModelIntro(
        releaseDate = "2026-10-06",
        publisher = "OpenBMB（面壁智能）",
        license = "Apache-2.0",
        parameters = "35B 总参 / 约 3B 激活（MiniCPM-V 首个 MoE）",
        contextLength = "未核实（以官方模型页为准）",
        summary = "MiniCPM-V 4.7-35B-A3B 是 MiniCPM-V 系列首个 MoE 多模态模型，35B 总参、约 3B 激活，官方定位为支持单图、多图与视频理解的高质量端侧视觉语言模型，Apache-2.0。",
        capabilities = listOf(
            "单图、多图与视频理解（MCA 仅接入图片）",
            "MoE 稀疏推理，激活参数约 3B",
            "中英文 OCR 与文档理解",
            "端侧高质量视觉问答"
        )
    )
    return mapOf(
        "minicpm5_2b_mnn" to m5_2b.copy(
            variantNote = "此卡为 MNN 4bit 文本量化包（含 int4 embedding 侧车）；内置 MNN 3.6.1 的加载与速度尚未在 MCA 真机验收。"
        ),
        "minicpm5_2b_gguf" to m5_2b.copy(variantNote = "此卡为官方 Q4_K_M 量化包；纯文本接入，尚未在 MCA 真机验收。"),
        "minicpm5_1b_mnn" to m5_1b.copy(
            variantNote = "此卡为 MNN 4bit 文本量化包；MNN 仓库说明已验证 MNN 3.6.2（提交 4756b19）并依赖 PR #5155，内置 MNN 3.6.1 可能无法正确加载。"
        ),
        "minicpm5_1b_gguf" to m5_1b.copy(variantNote = "此卡为官方 Q4_K_M 量化包；纯文本接入，尚未在 MCA 真机验收。"),
        "minicpm5_15b_a2_5b_k4" to m5_15b.copy(
            variantNote = "此卡为 MCA 自校准 K4 单文件量化包（官方 BF16 重定量）；以上为基模资料与公开榜单成绩。"
        ),
        "minicpm5_lco_hybrid" to m5_15b.copy(
            variantNote = "均衡版使用 OpenBMB 原版 Q3_gud-LCO。兼容设备可用 GPU 计算路由专家，NPU 处理注意力、KV 和共享专家，无需草稿。12 GB 骁龙 8 至尊版一次离线短测从点击至 160 token 约 11.26 token/s。数据不含加载，持续速度与代码质量因任务而异。"
        ),
        "minicpm5_lco_npu_dspark" to m5_15b.copy(
            variantNote = "极速版包含同一主模型与 DSpark Q8_0 草稿。16K 上下文加载主干后约需 8.1 GiB 可用内存才能全驻留。16 GB 骁龙 8 至尊版 Gen 5 一次离线短测从点击至 165 token 约 23.63 token/s。数据不含加载，实际常驻层数和速度取决于可用内存与运行环境。"
        ),
        "minicpm5_15b_q3_gud_lco" to m5_15b.copy(
            variantNote = "此卡为 gud-LCO 特殊量化 GGUF；内置 llama.cpp 的兼容性与真机效果尚未验证。"
        ),
        "minicpm_v46_q4" to v46.copy(
            variantNote = "此卡为 Q4_K_M 主模型加 f16 mmproj 视觉组件；视频输入未接入 MCA。"
        ),
        "minicpm_v47_1b_mnn" to v47_1b.copy(
            variantNote = "此卡为 MNN 4bit 量化包；MNN 仓库说明当前 3.6.1 基线早于 MiniCPM-V 4.7 适配，需要包含适配（快照 584f2fe）的运行时，内置运行时可能无法加载。"
        ),
        "minicpm_v47_1b_gguf" to v47_1b.copy(
            variantNote = "此卡为官方 Q4_K_M GGUF 加 f16 mmproj 视觉投影；视频输入未接入 MCA。"
        ),
        "minicpm_v47_35b_a3b_iq3_m" to v47_35b.copy(
            variantNote = "此卡为官方 IQ3_M GGUF 加 f16 mmproj；视频输入未接入 MCA，视觉投影需另下视觉组件。"
        )
    )
}
