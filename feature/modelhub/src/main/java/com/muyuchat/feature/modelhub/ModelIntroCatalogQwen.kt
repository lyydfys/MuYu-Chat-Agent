package com.muyuchat.feature.modelhub

/**
 * Qwen family introductions (Alibaba Qwen, Apache-2.0). Qwen3.5 and Qwen3.8
 * native capabilities come from the official model cards; AA/LMArena rows are
 * the 2026-12 snapshots and are not device measurements.
 */
internal fun qwenModelIntros(): Map<String, ModelIntro> {
    val q08 = ModelIntro(
        releaseDate = "2026-02-28",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "0.8B（0.873B）",
        contextLength = "262,144（可扩展至 1,010,000）",
        summary = "Qwen3.5 的 0.8B 超轻量档，面向手机与低功耗端侧；官方定位为原生图文多模态模型，支持长上下文、thinking 推理与多语言对话。",
        capabilities = listOf(
            "文本对话与推理",
            "原生图片理解（需配套视觉组件）",
            "262K 长上下文、多语言",
            "thinking / non-thinking 推理模式"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "11.1"),
            aaPercent("MMMU-Pro", "25.8"),
            aaPercent("IFBench", "21.5"),
            aaPercent("τ²-bench", "47.7"),
            aaPercent("AA-LCR", "9.0")
        )
    )
    val q2 = ModelIntro(
        releaseDate = "2026-02-28",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "2B（2.27B）",
        contextLength = "262,144（可扩展至 1,010,000）",
        summary = "Qwen3.5 的 2B 轻量档，约 2.27B 参数；官方定位为原生图文多模态模型，支持 262K 长上下文、推理、编码、Agent 与多语言。",
        capabilities = listOf(
            "文本对话与推理",
            "原生图片理解（需配套视觉组件）",
            "262K 长上下文、多语言",
            "thinking / non-thinking 推理模式"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "45.6"),
            aaPercent("MMMU-Pro", "43.0"),
            aaPercent("IFBench", "31.5"),
            aaPercent("τ²-bench", "69.0"),
            aaPercent("AA-LCR", "21.0")
        )
    )
    val q4 = ModelIntro(
        releaseDate = "2026-02-27",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "4B（4.66B）",
        contextLength = "262,144（可扩展至 1,010,000）",
        summary = "Qwen3.5 的 4B 主力端侧档，约 4.66B 参数；官方强调其原生图文多模态能力，以及推理、编程、Agent 和多语言表现，支持 262K 上下文。",
        capabilities = listOf(
            "文本对话、推理与编程",
            "原生图片理解（需配套视觉组件）",
            "262K 长上下文、多语言",
            "thinking / non-thinking 推理模式"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "77.1"),
            aaPercent("MMMU-Pro", "65.4"),
            aaPercent("IFBench", "52.0"),
            aaPercent("τ²-bench", "92.1"),
            aaPercent("AA-LCR", "63.0")
        )
    )
    val q9 = ModelIntro(
        releaseDate = "2026-02-27",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "9B（9.65B）",
        contextLength = "262,144（可扩展至 1,010,000）",
        summary = "Qwen3.5 的 9B 高质量档，约 9.65B 参数；官方定位为原生图文多模态模型，面向复杂推理、编程、Agent 与多语言任务，支持 262K 上下文。",
        capabilities = listOf(
            "文本对话、复杂推理与编程",
            "原生图片理解（需配套视觉组件）",
            "262K 长上下文、多语言",
            "thinking / non-thinking 推理模式"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "80.6"),
            aaPercent("MMMU-Pro", "69.2"),
            aaPercent("IFBench", "66.7"),
            aaPercent("τ²-bench", "86.8"),
            aaPercent("AA-LCR", "70.0"),
            aaPercent("SciCode", "29.5")
        )
    )
    val qwen4 = ModelIntro(
        releaseDate = "2026-12-03",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "35B 总参 / 3B 激活（256 专家 MoE）",
        contextLength = "1,048,576（官方 README）",
        summary = "Qwen4 的 35B-A3B 稀疏 MoE 旗舰端侧档，256 专家每 token 选 8，支持 MTP 多 token 预测；官方定位为面向复杂推理、编码与智能体任务的高质量模型，原生上下文约 100 万 token。当前 MCA 已为两条 Qwen4 卡接入视觉投影器（UD 使用同仓库 mmproj；HEXQ2K 使用 unsloth mmproj 的跨仓库组合），图片理解尚未真机验收。",
        capabilities = listOf(
            "文本对话、复杂推理与编码",
            "原生图片理解（已配套 mmproj，待真机验收）",
            "约 100 万 token 长上下文",
            "Agent / 工具调用、MTP 多 token 预测"
        ),
        benchmarks = listOf(
            aaIndex("23.9", "Xhigh 推理档"),
            aaPercent("MMMU-Pro", "76.3", "Xhigh 推理档"),
            aaPercent("HLE Diamond", "11.1", "Xhigh 推理档"),
            aaPercent("Terminal-Bench 4.1", "21.2", "Xhigh 推理档"),
            aaPercent("FrontierCode 2.0", "16.1", "Xhigh 推理档"),
            aaBriefcase("1487.6", "Xhigh 推理档"),
            liveBench("Reasoning 推理", "75.8"),
            liveBench("Coding 编程", "53.1"),
            liveBench("Long Agentic 长程智能体", "24.7")
        )
    )
    val qwen38 = ModelIntro(
        releaseDate = "2026-08-05",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "27B 稠密",
        contextLength = "262,144（原生，可扩展至 1,000,000）",
        summary = "Qwen3.8 的 27B 稠密档，官方 README 定位为原生视觉-语言模型，支持图片与视频输入、262,144 原生上下文（可扩至 100 万）、thinking 开关与推理强度调节，面向编码、专业工作与长程 Agent。",
        capabilities = listOf(
            "文本对话、复杂推理与编码",
            "原生图片与视频理解（MCA 仅接入图片）",
            "262K 原生上下文，可扩展至 1M",
            "thinking 开关、推理强度调节、长程 Agent"
        ),
        benchmarks = listOf(
            lmTextOverall(rank = 89, rating = "1437.8", votes = 41080),
            lmTextChinese(rank = 74, rating = "1491.3", votes = 3006),
            lmVisionOverall(rank = 42, rating = "1273.6", votes = 11516),
            lmVisionChinese(rank = 42, rating = "1326.2", votes = 624)
        )
    )
    val qwen3Vl = ModelIntro(
        releaseDate = "2025-10-11",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "4B 稠密（Qwen3-VL）",
        contextLength = "256K（Qwen3-VL 系列规格，以官方页为准）",
        summary = "Qwen3-VL 系列的 4B 稠密多模态模型，面向手机与边缘设备的视觉理解；官方强调 OCR、视觉定位、长视频理解、3D 空间判断与 Agent 操作能力，并支持 thinking 模式。",
        capabilities = listOf(
            "文本对话与指令跟随",
            "原生图片与视频理解",
            "OCR、文档解析与视觉定位",
            "Agent 操作、thinking 模式"
        )
    )
    val qwen3_06b = ModelIntro(
        releaseDate = "2025-04-27",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "0.6B 稠密",
        contextLength = "32,768（YaRN 可扩展至 131,072）",
        summary = "Qwen3 系列的 0.6B 超轻量文本模型，支持 thinking 与 non-thinking 双模式，面向低内存设备上的基础问答、摘要与翻译；不包含视觉能力。",
        capabilities = listOf(
            "文本对话与基础推理",
            "thinking / non-thinking 双模式",
            "100 多种语言与翻译",
            "低内存端侧部署"
        )
    )
    val qwen3_4b = ModelIntro(
        releaseDate = "2025-08-05",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "4B 稠密（Instruct 2507）",
        contextLength = "262,144（原生）",
        summary = "Qwen3-4B-Instruct-2507 是 Qwen3 4B 的指令增强更新版，仅保留 non-thinking 模式，强化指令跟随、推理、编码、工具调用与长上下文能力，支持 100 多种语言。",
        capabilities = listOf(
            "文本对话与指令跟随",
            "推理、编码与工具调用",
            "262K 长上下文",
            "100 多种语言"
        )
    )
    val qwen3_8b = ModelIntro(
        releaseDate = "2025-04-27",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "8B 稠密",
        contextLength = "32,768（YaRN 可扩展至 131,072）",
        summary = "Qwen3 系列的 8B 稠密文本模型，支持 thinking 与 non-thinking 双模式，推理、编码与多语言能力均衡，适合较高质量的中文文本对话；不包含视觉能力。",
        capabilities = listOf(
            "文本对话、推理与编码",
            "thinking / non-thinking 双模式",
            "100 多种语言",
            "工具调用与 Agent 场景"
        )
    )
    val qwen25Vl = ModelIntro(
        releaseDate = "2025-01-26",
        publisher = "Alibaba Qwen（通义千问）",
        license = "Apache-2.0",
        parameters = "7B 稠密（Qwen2.5-VL）",
        contextLength = "128K（Qwen2.5-VL 系列规格，以官方页为准）",
        summary = "Qwen2.5-VL 系列的 7B 多模态模型，具备强大的文档解析、图表理解、视觉定位与长视频理解能力，同时保持 Qwen2.5 的语言与工具调用表现。",
        capabilities = listOf(
            "文本对话与指令跟随",
            "图片与长视频理解",
            "文档解析、图表问答与视觉定位",
            "工具调用与 Agent 操作"
        )
    )
    val uncensoredNote = "此卡为社区低拒答衍生版本，并非 Alibaba Qwen 原版权重；发布日期沿用基模，量化与微调效果以仓库为准。"
    val uncensoredTextOnlyNote = "此卡为社区低拒答衍生版本的 MNN 文本包，仅文本聊天（未配套视觉组件），图片理解请使用同系列标准 MNN 完整包或对应的 qwen35_*_abliterated_gguf（GGUF+mmproj）；并非 Alibaba Qwen 原版权重。"
    val geniexNote = "此卡为 Unsloth Q4_0 量化、GenieX llama.cpp NPU 接入；已配套同仓库 mmproj-F16 视觉投影器并默认下载绑定，VLM/HTP 路径尚未完成 MCA 真机验收，若视觉加载失败，需移除/解绑投影器后再按文本使用。"
    fun ModelIntro.textOnly(note: String): ModelIntro = copy(
        capabilities = capabilities.filterNot { it.contains("原生图片理解") },
        variantNote = note
    )
    return mapOf(
        "qwen35_08b_mnn36" to q08.copy(variantNote = "此卡为 MNN 3.6 的 4bit 量化包，基模为 Qwen3.5-0.8B；加载与速度尚未在 MCA 真机验收。"),
        "qwen35_08b_uncensored_mnn" to q08.textOnly(
            "此卡为社区低拒答衍生版本的 MNN 文本包，仅文本聊天；原 MNN 3.5.0 视觉图与当前 MNN 3.6 runtime 不兼容，图片理解请使用标准版 MNN 3.6 完整包或 qwen35_08b_abliterated_gguf（GGUF+mmproj）。"
        ),
        "qwen35_08b_abliterated_gguf" to q08.copy(
            variantNote = "此卡为 Huihui abliterated 低拒答 GGUF（Q4_K_M）加 f16 mmproj 的图文包，Apache-2.0 社区衍生；上方为 Qwen3.5-0.8B 基模资料，图片理解尚未真机验收。"
        ),
        "qwen35_2b_q4" to q2,
        "qwen35_2b_abliterated_gguf" to q2.copy(variantNote = uncensoredNote),
        "qwen35_2b_q4_0_geniex" to q2.copy(variantNote = geniexNote),
        "qwen35_4b_mnn" to q4.copy(variantNote = "此卡为 MNN 4bit 量化包（含文本与视觉组件）；内置 MNN 3.6.1 的加载与速度尚未在 MCA 真机验收。"),
        "qwen35_4b_uncensored_mnn" to q4.textOnly(uncensoredTextOnlyNote),
        "qwen35_4b_abliterated_gguf" to q4.copy(
            variantNote = "此卡为 Huihui abliterated 低拒答 GGUF（Q4_K_M）加 f16 mmproj 的图文包，Apache-2.0 社区衍生；上方为 Qwen3.5-4B 基模资料，图片理解尚未真机验收。"
        ),
        "qwen35_4b_q4_0_geniex" to q4.copy(variantNote = geniexNote),
        "qwen35_9b_mnn" to q9.copy(variantNote = "此卡为 MNN 4bit 量化包（含 bf16 embedding 与视觉组件）；内置 MNN 3.6.1 的加载与速度尚未在 MCA 真机验收。"),
        "qwen35_9b_uncensored_mnn" to q9.textOnly(uncensoredTextOnlyNote),
        "qwen35_9b_abliterated_gguf" to q9.copy(
            variantNote = "此卡为 Huihui abliterated 低拒答 GGUF（Q4_K_M）加 f16 mmproj 的图文包，Apache-2.0 社区衍生；上方为 Qwen3.5-9B 基模资料，图片理解尚未真机验收。"
        ),
        "qwen35_9b_q4_0_geniex" to q9.copy(variantNote = geniexNote),
        "qwen4_35b_a3b_ud_iq1_s" to qwen4.copy(
            variantNote = "此卡为 UD-IQ1_S 双分片量化包，随分片附同仓库 mmproj-F16 视觉投影器；图片理解尚未真机验收。以上为基模资料与公开榜单成绩，不代表该量化包的端侧实测。"
        ),
        "qwen4_35b_a3b_hexq2k_dflash2" to qwen4.copy(
            variantNote = "本包包含 HEXQ2K 双分片主模型和 Code v3 草稿（RadixArk DFlash2 Q8_0），视觉投影器使用 unsloth 官方 Qwen4 mmproj-F16（跨仓库组合，尚未真机验收）。以上为基模资料与公开榜单成绩，端侧表现取决于设备和任务。"
        ),
        "qwen38_27b_ud_iq2_xxs" to qwen38.copy(
            variantNote = "此卡为 Unsloth 动态量化 UD-IQ2_XXS 加 mmproj 视觉投影；Qwen3.8 的 GGUF 架构在 MCA 内置 llama.cpp 上的加载尚未验证。"
        ),
        "qwen3_vl_4b_qairt_w4a16" to qwen3Vl.copy(
            variantNote = "此卡为 Qualcomm GenieX QAIRT w4a16 NPU 包，视觉组件随包；量化与编译后的效果及图片 turn 以真机实际加载与执行为准。"
        ),
        "qwen3_06b_qairt_w4a16" to qwen3_06b.copy(
            variantNote = "此卡为 Qualcomm GenieX QAIRT w4a16 NPU 包，仅文本接入。"
        ),
        "qwen3_4b_2507_qairt_w4a16" to qwen3_4b.copy(
            variantNote = "此卡为 Qualcomm GenieX QAIRT w4a16 NPU 包，仅文本接入。"
        ),
        "qwen3_8b_qairt_w4a16" to qwen3_8b.copy(
            variantNote = "此卡为 Qualcomm GenieX QAIRT w4a16 NPU 包，仅文本接入。"
        ),
        "qwen25_vl_7b_qairt_w4a16" to qwen25Vl.copy(
            variantNote = "此卡为 Qualcomm GenieX QAIRT w4a16 NPU 包，视觉组件随包；量化与编译后的效果及图片 turn 以真机实际加载与执行为准。"
        )
    )
}
