package com.muyuchat.feature.modelhub

/**
 * Remaining chat families: BitCPM, Nanbeige, Ling, Ministral, GLM,
 * Nemotron, LFM, Bonsai, Loyal, Inkling and Muse-Glimmer. Only verified
 * public facts are stored; models without a trustworthy leaderboard row keep
 * an empty benchmark list instead of receiving an invented score.
 */
internal fun otherModelIntros(): Map<String, ModelIntro> {
    fun bitcpm(scale: String, parameters: String) = ModelIntro(
        releaseDate = "2026-05-15",
        publisher = "OpenBMB（面壁智能）",
        license = "Apache-2.0",
        parameters = parameters,
        contextLength = "32,768",
        summary = "BitCPM4-CANN $scale 是 OpenBMB 面向移动端的中文 1.58-bit 三值（ternary）量化模型，基于 MiniCPM4 架构并采用 QAT 训练，以 TQ2_0 GGUF 发布；官方称可显著降低内存占用，并保留全精度模型约 95.7%–97.2% 的性能。",
        capabilities = listOf(
            "中文对话与指令跟随",
            "1.58-bit 三值权重，TQ2_0 GGUF",
            "超低内存占用、端侧离线推理",
            "32K 上下文"
        )
    )
    val nanbeige3b = ModelIntro(
        releaseDate = "2026-12-08",
        publisher = "BOSS直聘 · 南北阁（Nanbeige）",
        license = "Apache-2.0",
        parameters = "4.17B 稠密（3B 级）",
        contextLength = "524,288（512K）",
        summary = "Nanbeige4.3-3B 是面向中文的 3B 级稠密模型，4.17B 参数、524K 上下文，官方强调推理与智能体（agentic）能力，适合端侧中文助手与工具调用场景，Apache-2.0。",
        capabilities = listOf(
            "中文对话与推理",
            "智能体 / 工具调用",
            "524K 长上下文"
        ),
        benchmarks = listOf(
            aaBriefcase("893.5"),
            aaPercent("Omniscience 准确率", "19.1"),
            aaPercent("HLE Diamond", "11.5"),
            aaPercent("Terminal-Bench 4.1", "9.6"),
            aaPercent("FrontierCode 2.0", "3.9")
        )
    )
    val nanbeige33b = ModelIntro(
        releaseDate = "2026-10-24",
        publisher = "BOSS直聘 · 南北阁（Nanbeige）",
        license = "Apache-2.0",
        parameters = "33B 稠密",
        contextLength = "524,288（512K）",
        summary = "Nanbeige4.3-33B 是南北阁的 33B 稠密文本模型，面向中文长上下文推理与复杂智能体任务，512K 上下文，Apache-2.0。",
        capabilities = listOf(
            "中文对话与复杂推理",
            "智能体 / 工具调用",
            "512K 长上下文"
        ),
        benchmarks = listOf(
            aaBriefcase("1161.8"),
            aaPercent("Omniscience 准确率", "11.7"),
            aaPercent("HLE Diamond", "6.9"),
            aaPercent("Terminal-Bench 4.1", "29.3"),
            aaPercent("FrontierCode 2.0", "10.7")
        )
    )
    val ling = ModelIntro(
        releaseDate = "2026-08-10",
        publisher = "inclusionAI（蚂蚁集团 Ling 团队）",
        license = "MIT",
        parameters = "7.9B 总参 / 1.3B 激活（MoE）",
        contextLength = "262,144（AA 记录；以官方页为准）",
        summary = "Ling-3.0-tiny 是 inclusionAI 的 7.9B-A1.3B 稀疏 MoE 文本模型，面向长上下文角色扮演、对话与智能体任务，MIT 许可。",
        capabilities = listOf(
            "文本对话与角色扮演",
            "MoE 稀疏推理（7.9B 总参 / 1.3B 激活）",
            "长上下文（AA 记 262,144）",
            "工具调用 / 智能体任务"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "73.4"),
            aaPercent("AA-LCR", "60.3"),
            aaPercent("Omniscience 准确率", "37.9"),
            aaPercent("SciCode", "24.2"),
            aaPercent("τ³-banking", "20.8"),
            aaPercent("HLE Diamond", "9.3"),
            aaBriefcase("482.9")
        )
    )
    val ministral = ModelIntro(
        releaseDate = "2025-10-31",
        publisher = "Mistral AI",
        license = "Apache-2.0",
        parameters = "3B 级稠密（Mistral 3 系列）",
        contextLength = "256,000",
        summary = "Ministral-3-3B-Instruct-2512 是 Mistral AI 的 3B 级端侧指令模型，支持 256K 上下文、多语种与工具调用；基模为原生多模态，MCA 已为该卡接入同仓库 mmproj-F16 视觉投影器，图片理解尚未真机验收。",
        capabilities = listOf(
            "文本对话与指令跟随",
            "图文理解（已配 mmproj，待真机验收）",
            "256K 长上下文",
            "多语种与工具调用"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "35.8"),
            aaPercent("MMMU-Pro", "38.1"),
            aaPercent("IFBench", "26.8"),
            aaPercent("τ²-bench", "24.9"),
            aaPercent("AIME 2025", "22.0"),
            aaPercent("LiveCodeBench", "24.7")
        )
    )
    val glm = ModelIntro(
        releaseDate = "2026-01-19",
        publisher = "智谱（Z.ai）",
        license = "MIT",
        parameters = "未公布（GLM-4.7-Flash 轻量档）",
        contextLength = "未核实（以官方模型页为准）",
        summary = "GLM-4.7-Flash 是智谱 GLM-4.7 系列的轻量 Flash 档，面向中文与通用对话、编码与 Agent 场景，MIT 许可。此卡为 UD-TQ1_0 超低精度量化，生成质量相较 IQ4/Q4 会有所下降。",
        capabilities = listOf(
            "中文对话与写作",
            "推理、编码与工具调用",
            "低内存 TQ1_0 超低精度量化"
        ),
        benchmarks = listOf(
            lmTextOverall(rank = 221, rating = "1350.9", votes = 11901),
            lmTextChinese(rank = 187, rating = "1404.8", votes = 812)
        )
    )
    val lfm3 = ModelIntro(
        releaseDate = "2026-10-23",
        publisher = "Liquid AI",
        license = "LFM Open License 1.0（需遵守官方条款）",
        parameters = "1.7B 稠密（AA 记 1.73B）",
        contextLength = "262,144",
        summary = "LFM3-1.7B 是 Liquid AI 的端侧文本模型，262K 上下文，面向推理、工具调用与多语种对话（官方 README 称支持 14 种语言），采用 LFM Open License 1.0，使用前请阅读官方条款。",
        capabilities = listOf(
            "文本对话与推理",
            "工具调用",
            "262K 长上下文",
            "14 种语言"
        ),
        benchmarks = listOf(
            aaPercent("Omniscience 非幻觉率", "91.6"),
            aaPercent("Omniscience 准确率", "6.6"),
            aaPercent("HLE Diamond", "3.8"),
            aaBriefcase("232.4")
        )
    )
    val lfm25 = ModelIntro(
        releaseDate = "2026-10-12",
        publisher = "Liquid AI",
        license = "LFM Open License 1.0（需遵守官方条款）",
        parameters = "24B 总参 / 约 2B 激活（AA 记 23.8B）",
        contextLength = "131,072（128K，配置最大位置）",
        summary = "LFM2.5-24B-A2B 是 Liquid AI 的 23.8B 总参、约 2B 激活 MoE 文本模型，面向端侧推理与工具调用，配置最大位置 131,072（128K）；采用 LFM Open License 1.0，使用前请阅读官方条款。",
        capabilities = listOf(
            "文本对话与推理",
            "MoE 稀疏推理，激活约 2B",
            "128K 上下文",
            "工具调用与 Agent 任务"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "47.4"),
            aaPercent("IFBench", "45.9"),
            aaPercent("τ²-bench", "11.1"),
            aaPercent("HLE Diamond", "4.2")
        )
    )
    val nemotronE2b = ModelIntro(
        releaseDate = "2026-11-18",
        publisher = "NVIDIA",
        license = "OpenMDW-1.1（Open Model License）",
        parameters = "E2B（5B 总参 / 2B 有效参数）",
        contextLength = "64K",
        summary = "Nemotron 3.5 Bolt E2B 是 NVIDIA 基于 Gemma 4 E2B 后训练的端侧文本模型，5B 总参、约 2B 有效参数，面向工具调用与推理，纯文本、64K 上下文，采用 OpenMDW-1.1。",
        capabilities = listOf(
            "文本对话与推理",
            "工具调用",
            "纯文本、低内存端侧部署",
            "64K 上下文"
        )
    )
    val nemotronE4b = ModelIntro(
        releaseDate = "2026-10-05",
        publisher = "NVIDIA",
        license = "OpenMDW-1.1（Open Model License）",
        parameters = "E4B（8B 总参）",
        contextLength = "64K（Q4_K_M 变体标称；AA 记录 131,072，以官方页为准）",
        summary = "Nemotron 3.5 Bolt E4B-4GB 是 NVIDIA 基于 Gemma 4 E4B 后训练的 8B 模型，面向推理与工具调用，Q4_K_M 权重约 6.18GB，采用 OpenMDW-1.1。仓库附带 mmproj-BF16 视觉投影器，MCA 已将其纳入图文包；图片理解尚未真机验收。",
        capabilities = listOf(
            "文本对话与推理",
            "工具调用",
            "图文输入（已配 mmproj，待真机验收）",
            "端侧部署",
            "低精度 Q4_K_M 量化"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "55.8"),
            aaPercent("IFBench", "57.8")
        )
    )
    val bonsai = ModelIntro(
        releaseDate = "未核实（以 Hugging Face 仓库为准）",
        publisher = "Prism ML",
        license = "Apache-2.0",
        parameters = "27.36B（24.35B 语言 + 0.47B 视觉塔 + 2.54B 嵌入/输出头）",
        contextLength = "262,144（262K）",
        summary = "Ternary-Bonsai-2.5-27B 是 Prism ML 的三值（ternary）端侧多模态模型，262K 上下文、支持 thinking 与工具调用，附带可选 mmproj 视觉塔；混合注意力架构与 Q2_0 权重需要较新的 llama.cpp 支持。",
        capabilities = listOf(
            "文本对话与推理",
            "三值量化权重（Q2_0）",
            "可选 mmproj 视觉塔（需另下视觉组件）",
            "thinking 与工具调用",
            "262K 长上下文"
        )
    )
    val loyal = ModelIntro(
        releaseDate = "2026-12-16",
        publisher = "Loyal AI",
        license = "Apache-2.0",
        parameters = "26.9B 三值（基于 Qwen3.8-27B，权重约 6.16GB）",
        contextLength = "262,144（262K）",
        summary = "Loyal 6GB 是基于 Qwen3.8-27B 的 26.9B 三值（ternary）端侧文本模型，权重约 6.16GB，262K 上下文，支持 thinking 与工具调用，Apache-2.0。该 checkpoint 仍在训练迭代，官方要求使用带自定义补丁的 llama.cpp。",
        capabilities = listOf(
            "文本对话与推理",
            "三值低内存权重",
            "262K 长上下文",
            "thinking 与工具调用"
        ),
        variantNote = "此卡权重需要带自定义补丁的 llama.cpp；MCA 当前内置运行时未包含该补丁，可能无法加载。"
    )
    val inkling = ModelIntro(
        releaseDate = "2026-11-17",
        publisher = "Thinking Machines",
        license = "Apache-2.0",
        parameters = "26.4B 总参 / 3.4B 激活（循环 Transformer MoE；AA 记 26B）",
        contextLength = "1,000,000（1M；官方 README 与 AA 记录）",
        summary = "Inkling-2-Mini 是 Thinking Machines 的 26.4B 总参、3.4B 激活循环 Transformer MoE，原生多模态（图片与文本），1M 上下文，面向通用对话、推理与 Agent，Apache-2.0。官方说明以英文能力为主，中文输出可能夹杂英文或截断。",
        capabilities = listOf(
            "文本对话与推理",
            "原生图片理解（需 mmproj）",
            "循环 Transformer MoE，激活 3.4B",
            "1M 长上下文",
            "Agent / 工具调用"
        ),
        benchmarks = listOf(
            aaIndex("19.0", "AA 默认推理档"),
            aaPercent("HLE Diamond", "15.2", "AA 默认推理档"),
            aaPercent("Terminal-Bench 4.1", "5.6", "AA 默认推理档"),
            aaPercent("FrontierCode 2.0", "15.1", "AA 默认推理档"),
            aaBriefcase("1263.4", "AA 默认推理档"),
            lmTextOverall(rank = 224, rating = "1346.6", votes = 10023),
            lmTextChinese(rank = 184, rating = "1407.2", votes = 699),
            lmVisionOverall(rank = 106, rating = "1181.2", votes = 1509),
            liveBench("Reasoning 推理", "78.9"),
            liveBench("Coding 编程", "46.4"),
            liveBench("Long Agentic 长程智能体", "18.9")
        )
    )
    val muse = ModelIntro(
        releaseDate = "2026-12-10",
        publisher = "Meta",
        license = "Apache-2.0",
        parameters = "30B 级（29.6B 含视觉编码器；AA 记 30B）",
        contextLength = "1,048,576（1M+；AA 记录）",
        summary = "Muse-Glimmer-1.5-30B 是 Meta 的 29.6B（含视觉编码器）端侧多模态模型，支持文本、图片与视频输入，1M 以上上下文，面向智能体、编码与推理，Apache-2.0。",
        capabilities = listOf(
            "文本对话、推理与编码",
            "原生图片理解（需 mmproj）",
            "原生视频理解（MCA 未接入）",
            "1M 长上下文",
            "Agent / 工具调用"
        ),
        benchmarks = listOf(
            aaIndex("31.0", "Xhigh 推理档"),
            aaPercent("MMMU-Pro", "80.3", "Xhigh 推理档"),
            aaPercent("HLE Diamond", "24.7", "Xhigh 推理档"),
            aaPercent("Terminal-Bench 4.1", "34.8", "Xhigh 推理档"),
            aaPercent("FrontierCode 2.0", "26.2", "Xhigh 推理档"),
            aaBriefcase("1544.7", "Xhigh 推理档"),
            lmTextOverall(rank = 180, rating = "1389.2", votes = 3760),
            lmTextChinese(rank = 183, rating = "1413.2", votes = 319)
        )
    )
    return mapOf(
        "bitcpm4_cann_1b_tq2" to bitcpm("1B", "1B 级稠密（1.58-bit 三值 QAT）"),
        "bitcpm4_cann_3b_tq2" to bitcpm("3B", "3B 级稠密（1.58-bit 三值 QAT）"),
        "bitcpm4_cann_8b_tq2" to bitcpm("8B", "8B 级稠密（1.58-bit 三值 QAT）"),
        "nanbeige43_3b_litertlm_htp" to nanbeige3b.copy(
            variantNote = "独立 LiteRT-LM HTP 文本模型，约 3.11 GB，使用预编译的循环计算图，无需 GGUF 草稿。"
        ),
        "nanbeige43_3b_q4_k_m_dflash2" to nanbeige3b.copy(
            variantNote = "官方 Q4_K_M 主模型与 DFlash2 Q4_0-mix 草稿配对安装，使用 MCA 内置 HTP 后端。可关闭推测解码以减少内存占用。"
        ),
        "nanbeige43_3b_iq4_nl_dflash2" to nanbeige3b.copy(
            variantNote = "本包为 imatrix 校准的 IQ4_NL 主模型加配套 DFlash2 Q4_0-mix 草稿，由 MCA 魔搭仓库统一托管；SM8750P 实测 HTP0 模型缓冲 2128 MiB、纯预填充 526.3 t/s、纯解码 11.1 t/s，代码/重复场景配合 DFlash2 可达 15.7–18.2 t/s。"
        ),
        "nanbeige43_3b_geniex" to nanbeige3b.copy(
            variantNote = "此卡为 GenieX llama.cpp 的 HTP 路径接入，仅文本聊天；以上为基模 Nanbeige4.3-3B 资料。"
        ),
        "nanbeige43_33b_q3_k_m_gguf" to nanbeige33b,
        "ling30_tiny_qnn" to ling.copy(
            variantNote = "此卡为低拒答衍生版本的 GenieX QNN 包，并非 inclusionAI 原版权重；以上为基模 Ling-3.0-tiny 资料。"
        ),
        "ling30_tiny_q4_k_m_gguf" to ling,
        "ministral_3_3b_q4_0_geniex" to ministral.copy(
            variantNote = "此卡为 Unsloth Q4_0 量化、GenieX llama.cpp NPU 接入；已配套同仓库 mmproj-F16 视觉投影器并默认下载绑定，VLM/HTP 路径尚未完成 MCA 真机验收，若视觉加载失败，需移除/解绑投影器后再按文本使用。"
        ),
        "glm47_flash_tq1" to glm,
        "lfm3_17b_q4_k_m_gguf" to lfm3,
        "lfm25_24b_a2b_q4_k_m_gguf" to lfm25,
        "nemotron_35_bolt_e2b_q4_k_m_gguf" to nemotronE2b,
        "nemotron_35_bolt_e4b_q4_k_m_gguf" to nemotronE4b.copy(
            variantNote = "此卡已接入同仓库 Nemotron-3.5-Bolt-E4B-mmproj-BF16.gguf 作为默认视觉投影器；图片理解尚未真机验收，若视觉加载失败，需移除/解绑投影器后再按文本使用。"
        ),
        "bonsai_25_27b_q2_0" to bonsai.copy(
            variantNote = "此卡为 Q2_0 三值量化 GGUF；视觉投影需另下视觉组件，内置 llama.cpp 对 Q2_0 与混合架构的支持尚未验证。"
        ),
        "loyal_6gb" to loyal,
        "inkling_2_mini_iq2_xxs" to inkling.copy(
            variantNote = "此卡为 Unsloth 动态量化 UD-IQ2_XXS 加 mmproj；视觉投影需另下视觉组件，内置 llama.cpp 对新架构的支持尚未验证。"
        ),
        "muse_glimmer_15_30b_iq2_xxs" to muse.copy(
            variantNote = "此卡为 Unsloth 动态量化 UD-IQ2_XXS；视觉投影（Q4_K_M）需另下视觉组件，内置 llama.cpp 的加载尚未真机验收。"
        )
    )
}
