package com.muyuchat.feature.modelhub

/**
 * Curated ModelIntro entries for all image generation & editing models.
 * Only verified upstream release metadata and real public leaderboard/paper
 * metrics observed from Artificial Analysis Image / official model reports are
 * stored here; models without trustworthy rows keep an empty benchmark list.
 */
internal fun imageModelIntros(): Map<String, ModelIntro> {
    val qwenImage21Std = ModelIntro(
        releaseDate = "2026-09-14",
        publisher = "Qwen（阿里通义千问）",
        license = "Qwen Research License",
        parameters = "7B DiT（+ Qwen3-VL-8B）",
        contextLength = "512 tokens · 默认 1024×1024（32 的倍数，256–1536）",
        summary = "Qwen-Image 2.1（非蒸馏 20 步版本），基于 Qwen3-VL-8B 视觉语言理解底座，支持精细中英文排版、多图参考编辑以及透明通道等高端创作任务。",
        capabilities = listOf(
            "高质量文生图与图像编辑",
            "多图参考编辑与人物/主体一致性",
            "中英文复杂长文本与海报排版",
            "支持 CFG、负向提示词与可选 ConvRot 权重"
        ),
        benchmarks = listOf(
            aaImageT2I("1045.34", "Artificial Analysis Image 文生图总榜 · Qwen-Image-2.1"),
            aaImageEdit("1083.88", "Artificial Analysis Image Edit 榜 · Qwen-Image-2.1")
        ),
        variantNote = "卡片提供 FP8 / Q4_K_M / MNN OpenCL 等端侧量化分发形态；榜单成绩对应官方原版推理。"
    )

    fun dmd2(quant: String) = qwenImage21Std.copy(
        contextLength = "图像宽高需为 32 的倍数",
        summary = "Qwen-Image 2.1 的 DMD2 两步蒸馏版，使用 $quant 权重逐层加载 DiT，适合在手机上快速尝试文生图。",
        capabilities = listOf("两步文生图", "OpenCL / Vulkan 流式推理", "TAEQI2.1 微型解码器"),
        benchmarks = emptyList(),
        variantNote = "发布日期与发布方指基础模型。此处为 $quant 流式版本，权重仅供非商业研究使用。"
    )

    val qwenImage21TurboIntro = ModelIntro(
        releaseDate = "2026-09-14",
        publisher = "Qwen（阿里通义千问）",
        license = "Qwen Research License",
        parameters = "7B DiT Turbo（+ Qwen3-VL-8B）",
        contextLength = "512 tokens · 默认 1024×1024（8 步蒸馏）",
        summary = "Qwen-Image 2.1 的 8 步蒸馏高速版，兼顾极高成图质量与移动端推理效率，保留多图参考编辑和复杂中英文文本渲染能力。",
        capabilities = listOf(
            "8 步极速文生图（CFG 1.0）",
            "多图参考指令编辑",
            "复杂中文/英文文字渲染",
            "支持可选 ConvRot W4A4 NPU 加速"
        ),
        benchmarks = listOf(
            aaImageT2I("1025.73", "Artificial Analysis Image 文生图总榜 · Qwen-Image-2.1 Turbo"),
            aaImageEdit("1059.12", "Artificial Analysis Image Edit 榜 · Qwen-Image-2.1 Turbo")
        ),
        variantNote = "榜单为官方原版 Turbo 推理成绩；端侧按 FP8 / INT4 ConvRot 运行。"
    )

    val qwenImage2512Intro = ModelIntro(
        releaseDate = "2025-12-30",
        publisher = "Qwen（阿里通义千问）",
        license = "Apache-2.0",
        parameters = "20B MMDiT（+ Qwen2.5-VL-7B）",
        contextLength = "512 tokens · 默认 1024×1024（64 的倍数）",
        summary = "Qwen-Image 2512 是阿里通义千问 20B 文生图架构 2025 年底升级版（Apache-2.0），着重强化人像肤质真实感、自然细节与多语言复杂版面文字。",
        capabilities = listOf(
            "高写实人像与自然纹理生成",
            "中英文多行字体与海报排版",
            "Apache-2.0 商用友好开源许可",
            "支持完整 CFG 与负向提示词"
        ),
        benchmarks = listOf(
            aaImageT2I("910.98", "Artificial Analysis 文生图榜（Qwen Image 基础序列）"),
            genEval("0.8683", "ERNIE-Image 技术报告同台对比（Qwen-Image-2512）"),
            dpgBench("88.32", "Qwen-Image 技术报告基准成绩"),
            longTextBench("0.9604 Avg", "EN 0.9561 · ZH 0.9647（ERNIE-Image 报告对比）"),
            hpsV3("9.94", "HiDream-O1 报告同台美学对比（Qwen-Image）")
        ),
        variantNote = "本包采用 Q2_K GGUF 压缩以降低内存占用，实际画质与原精度存在量化折中。"
    )

    val qwenImageEdit2511Intro = ModelIntro(
        releaseDate = "2025-12-17",
        publisher = "Qwen（阿里通义千问）",
        license = "Apache-2.0",
        parameters = "20B MMDiT（+ Qwen2.5-VL-7B）",
        contextLength = "512 tokens · 默认 1024×1024（支持多参考图）",
        summary = "Qwen-Image-Edit 2511 专精指令式图像编辑（Apache-2.0），通过增强条件 zero-cond-t 机制显著降低多轮修改与多人合成时的人物漂移。",
        capabilities = listOf(
            "单图指令编辑与局部内容修改",
            "多图参考融合、换装与跨图角色保持",
            "图像内文字增改与字体/材质延续",
            "启用 --qwen-image-zero-cond-t"
        ),
        variantNote = "基于 stable-diffusion.cpp 原生 Q2_K GGUF 适配，可在本地无需云端直跑多图编辑。"
    )

    val ernieTurboIntro = ModelIntro(
        releaseDate = "2026-04-02",
        publisher = "Baidu（百度）",
        license = "Apache-2.0",
        parameters = "8B DiT（+ Ministral-3-3B + FLUX.2 VAE）",
        contextLength = "512 tokens · 默认 1024×1024（8 步蒸馏）",
        summary = "百度 2026 年 4 月开源的 8B 文生图架构 ERNIE-Image Turbo 版本，将推理压缩至 8 步，仍在中英文长文本渲染和 GenEval 组合控制中名列开源前茅（Apache-2.0）。",
        capabilities = listOf(
            "8 步极速 Flow Matching 生成（CFG 1.0）",
            "顶尖中英双语长文本排版与标识渲染",
            "复杂多主体计数、空间布局与属性绑定",
            "Apache-2.0 完全商用开源"
        ),
        benchmarks = listOf(
            genEval("0.8667", "ERNIE-Image 技术报告（w/o PE）"),
            longTextBench("0.9639 Avg", "EN 0.9602 · ZH 0.9675（w/o PE）")
        ),
        variantNote = "本地包使用 unsloth Q3_K_M GGUF（3.91 GB）搭配 Ministral-3-3B Q4_K_M。"
    )

    val ernieFullIntro = ModelIntro(
        releaseDate = "2026-04-07",
        publisher = "Baidu（百度）",
        license = "Apache-2.0",
        parameters = "8B DiT（+ Ministral-3-3B + FLUX.2 VAE）",
        contextLength = "512 tokens · 默认 1024×1024（28–50 步 CFG 5.0）",
        summary = "百度 ERNIE-Image 8B 非蒸馏完整版（Apache-2.0），完整保留 CFG 指导与负向提示词调节空间，适用于对文字准确率、光影层次要求极高的海报及插画生成。",
        capabilities = listOf(
            "非蒸馏完整分布建模，支持 CFG 与负向提示词",
            "LongText-Bench 中英长文渲染 0.97+ 水准",
            "GenEval 0.88+ 高精度组合语义对齐",
            "Apache-2.0 完全商用开源"
        ),
        benchmarks = listOf(
            genEval("0.8856", "ERNIE-Image 技术报告（w/o PE）"),
            longTextBench("0.9733 Avg", "EN 0.9804 · ZH 0.9661（w/ PE）")
        ),
        variantNote = "本地包使用 unsloth Q3_K_M GGUF；默认 28 步兼顾移动端速度与画质。"
    )

    val hidreamO1Intro = ModelIntro(
        releaseDate = "2026-05-08",
        publisher = "HiDream-ai（智象未来）",
        license = "MIT",
        parameters = "Pixel-level Unified Transformer（Pixel UiT）",
        contextLength = "512 tokens · 原生最高 2048×2048（默认 1024×1024）",
        summary = "智象未来于 2026 年 5 月发布的像素级统一多模态生成模型，摒弃外置 VAE 与分离文本编码器，单文件完成理解、文生图与图像编辑，MIT 开源许可。",
        capabilities = listOf(
            "无外置 VAE/编码器，单文件 GGUF 即装即用",
            "像素级原生语义理解 + 文生图 + 多图参考编辑",
            "GenEval 0.90、DPG-Bench 89.83、HPSv3 10.37 开源顶尖表现",
            "MIT 宽松商业开源许可"
        ),
        benchmarks = listOf(
            aaImageT2I("979.02", "Artificial Analysis Image 文生图总榜 · HiDream-O1-Image"),
            genEval("0.90", "HiDream-O1-Image 官方评测表"),
            dpgBench("89.83", "HiDream-O1-Image 官方评测表"),
            longTextBench("EN 0.979 · ZH 0.978", "HiDream-O1-Image 官方双语长文本测试"),
            hpsV3("10.37", "HiDream-O1-Image 官方美学评测")
        ),
        variantNote = "本包为 moonbox-dev 发布的 Q4_K_M 单文件 GGUF（5.53 GB），默认 50 步 CFG 5.0。"
    )

    val ovisImageIntro = ModelIntro(
        releaseDate = "2025-11-28",
        publisher = "AIDC-AI（阿里国际数字商业）",
        license = "Apache-2.0",
        parameters = "7B DiT（+ Ovis 2.5 编码器 + FLUX VAE）",
        contextLength = "512 tokens · 默认 1024×1024",
        summary = "AIDC-AI 开源的 7B 专精文字渲染文生图模型，采用 Ovis 2.5 多模态主干增强文本语义编码，在海报设计、长短标题与中文文字保真上表现出色（Apache-2.0）。",
        capabilities = listOf(
            "高精度中英文文本与海报排版渲染",
            "仅 7B 骨干兼顾显存与细节控制",
            "完整支持 CFG 与负向提示词",
            "Apache-2.0 商用开源"
        ),
        benchmarks = listOf(
            genEval("0.84", "Ovis-Image-7B 官方技术报告"),
            dpgBench("86.59", "Ovis-Image-7B 官方技术报告"),
            longTextBench("EN 0.922 · ZH 0.964", "Ovis-Image-7B 官方 LongText-Bench")
        ),
        variantNote = "基于 leejet Ovis-Image-7B Q4_0 GGUF 搭配 Ovis 2.5 文本编码器。"
    )

    val flux2Klein4bIntro = ModelIntro(
        releaseDate = "2026-01-14",
        publisher = "Black Forest Labs",
        license = "Apache-2.0",
        parameters = "4B DiT（+ Qwen3-4B + FLUX.2 VAE）",
        contextLength = "512 tokens · 默认 1024×1024（4 步蒸馏）",
        summary = "Black Forest Labs 开源的 4B 轻量极速 FLUX.2 成员（Apache-2.0），仅需 4 步即可生成清晰图像并原生支持多参考图编辑，是端侧综合速度与画质的最佳入门旗舰之一。",
        capabilities = listOf(
            "4 步极速亚秒/数秒级推理与指令编辑",
            "支持多图参考组合编辑",
            "4B 紧凑规模 + Apache-2.0 商用开源",
            "8 GB 内存即可顺畅加载运行"
        ),
        benchmarks = listOf(
            aaImageT2I("835.46", "Artificial Analysis Image 文生图榜 · FLUX.2 [klein] 4B"),
            aaImageEdit("934.19", "Artificial Analysis Image Edit 榜 · FLUX.2 [klein] 4B")
        )
    )

    val flux2Klein9bIntro = ModelIntro(
        releaseDate = "2026-01-14",
        publisher = "Black Forest Labs",
        license = "FLUX.2 [klein] 9B 非商业许可",
        parameters = "9B DiT（+ Qwen3-8B + FLUX.2 VAE）",
        contextLength = "512 tokens · 默认 1024×1024（4 步蒸馏）",
        summary = "Black Forest Labs 的 9B 高画质 FLUX.2 Klein 成员，同样采用 4 步流匹配蒸馏，显著增强光影立体感与多图编辑精确度。",
        capabilities = listOf(
            "9B 参数带来的更强光影纹理与人体结构稳定性",
            "4 步快速文生图及多图参考编辑",
            "支持可选 ConvRot W4A4 NPU 权重"
        ),
        benchmarks = listOf(
            aaImageT2I("929.08", "Artificial Analysis Image 文生图榜 · FLUX.2 [klein] 9B"),
            aaImageEdit("1009.35", "Artificial Analysis Image Edit 榜 · FLUX.2 [klein] 9B"),
            genEval("0.8481", "ERNIE-Image 技术报告同台对比（w/o PE）"),
            longTextBench("0.5413 Avg", "EN 0.8642 · ZH 0.2183（以英文渲染为主）")
        )
    )

    val flux3KleinIntro = ModelIntro(
        releaseDate = "2026-10-16",
        publisher = "Black Forest Labs",
        license = "参见仓库模型许可（非商业/研究约束）",
        parameters = "DiT 蒸馏家族（+ Qwen3.5-VL-4B）",
        contextLength = "512 tokens · 默认 1024×1024（4 步蒸馏）",
        summary = "新一代 FLUX 3 Klein 架构，Text Encoder 升级为 Qwen3.5-VL-4B 并提供视觉投影，仅需 4 步即达到开源第一梯队的编辑与文生图盲测水准。",
        capabilities = listOf(
            "4 步极速高保真文生图与图像编辑",
            "Qwen3.5-VL 深度语义对齐与多图参考引导",
            "可选 ConvRot INT4 NPU 加速权重"
        ),
        benchmarks = listOf(
            aaImageT2I("1038.03", "Artificial Analysis Image 文生图榜 · FLUX 3 Image Klein"),
            aaImageEdit("1063.04", "Artificial Analysis Image Edit 榜 · FLUX 3 Image Klein")
        )
    )

    val krea2TurboIntro = ModelIntro(
        releaseDate = "2026-06-25",
        publisher = "Krea",
        license = "参见模型仓库许可",
        parameters = "MoE DiT Turbo（+ Qwen3-VL-4B + Wan VAE）",
        contextLength = "512 tokens · 默认 1024×1024（4 步蒸馏）",
        summary = "Krea 2 Medium Turbo 4 步蒸馏版本，采用 Qwen3-VL-4B 与 Wan 2.1 VAE，主打自然摄影光影、无塑料感的写实审美以及极低步数编辑能力。",
        capabilities = listOf(
            "4 步极速生成自然写实摄影审美",
            "支持 VLM 多图参考指令编辑",
            "MoE / MXFP4 架构优化吞吐，可选 INT4 ConvRot 权重"
        ),
        benchmarks = listOf(
            aaImageT2I("1018.32", "Artificial Analysis Image 文生图榜 · Krea 2 Medium Turbo")
        )
    )

    val zImageTurboIntro = ModelIntro(
        releaseDate = "2025-11-25",
        publisher = "Tongyi-MAI（阿里通义）",
        license = "Apache-2.0",
        parameters = "6B 单流 S3-DiT（+ Qwen3-4B + FLUX VAE）",
        contextLength = "512 tokens · 默认 512–1024（8 步蒸馏）",
        summary = "阿里通义造相 6B 蒸馏极速版（Apache-2.0），8 步内即可稳定生成中英双语画面、写实场景和自然文字，在端侧设备上表现极佳。",
        capabilities = listOf(
            "8 步高效文生图与快速参考编辑",
            "均衡的中英文语意理解与自然人像光影",
            "6B 轻巧骨干，Q2_K 仅 2.59 GB 即可部署"
        ),
        benchmarks = listOf(
            aaImageT2I("934.91", "Artificial Analysis Image 文生图榜 · Z-Image Turbo"),
            genEval("0.8233", "ERNIE-Image 技术报告对比（0.82 梯队）"),
            longTextBench("0.9215 Avg", "EN 0.9170 · ZH 0.9260"),
            hpsV3("8.35", "HiDream-O1 技术报告美学对比")
        )
    )

    val zImageBaseIntro = ModelIntro(
        releaseDate = "2026-01-23",
        publisher = "Tongyi-MAI（阿里通义）",
        license = "Apache-2.0",
        parameters = "6B 单流 S3-DiT Base（+ Qwen3-4B + FLUX VAE）",
        contextLength = "512 tokens · 默认 1024×1024（30 步 CFG 4.0）",
        summary = "阿里通义造相 Z-Image 6B 完整未蒸馏基座模型（Apache-2.0），保留完整的 CFG 分支与负向提示词控制，构图多样性、细节细腻度及 LoRA 微调泛化能力优于 Turbo 版。",
        capabilities = listOf(
            "非蒸馏完整分布控制，支持负向提示词和更大风格自由度",
            "中英文提示词准确响应与细腻肌理表现",
            "Apache-2.0 完全商用开源，Q4_K_M 均衡量化"
        ),
        benchmarks = listOf(
            genEval("0.8400", "ERNIE-Image 技术报告对比（Z-Image Base）"),
            longTextBench("0.9355 Avg", "EN 0.9350 · ZH 0.9360")
        )
    )

    val longCatImageIntro = ModelIntro(
        releaseDate = "2025-12-04",
        publisher = "Meituan LongCat（美团）",
        license = "Apache-2.0",
        parameters = "6B DiT（+ Qwen2.5-VL-7B + FLUX VAE）",
        contextLength = "512 tokens · 默认 1024×1024（20 步 CFG 5.0）",
        summary = "美团开源的高质中文多模态文生图模型 LongCat-Image，兼具 6B 高推理性价比与顶级图文对齐、中英文复杂文字与海报布局能力（Apache-2.0）。",
        capabilities = listOf(
            "中英双语复杂排版与海报文本渲染",
            "高组合对齐、多物体计数与属性绑定",
            "Apache-2.0 商用开源，支持多图编辑拓展"
        ),
        benchmarks = listOf(
            genEval("0.87", "LongCat-Image 技术报告（arXiv:2512.07584）"),
            dpgBench("86.80", "LongCat-Image 技术报告（arXiv:2512.07584）")
        )
    )

    val chroma1HdIntro = ModelIntro(
        releaseDate = "2025-08-08",
        publisher = "Lodestones",
        license = "Apache-2.0",
        parameters = "8.9B DiT（+ T5-XXL + FLUX VAE）",
        contextLength = "512 tokens · 默认 1024×1024（28 步 CFG 4.0）",
        summary = "Lodestones 基于 FLUX.1-schnell 去蒸馏重建的 8.9B 彻底开源基座（Apache-2.0），恢复了真正的 CFG 与负向提示词机制，擅长艺术写实、光影解剖与丰富风格化输出。",
        capabilities = listOf(
            "完全开源去蒸馏重构，真实可用 CFG 与负向提示词",
            "艺术插画、二次元及写实光影覆盖面极广",
            "自动启用 --chroma-disable-dit-mask 以兼容 FlashAttention"
        )
    )

    val chroma1RadianceIntro = ModelIntro(
        releaseDate = "2025-08-22",
        publisher = "Lodestones",
        license = "Apache-2.0",
        parameters = "8.9B Pixel-Space DiT（+ T5-XXL，无外置 VAE）",
        contextLength = "512 tokens · 默认 1024×1024（28 步像素直出）",
        summary = "Chroma1-Radiance 以 NeRF 风格像素解码器替代潜在空间 VAE，直接在像素域完成流匹配去噪（Apache-2.0），免去 VAE 文件且规避高频细节失真。",
        capabilities = listOf(
            "零外置 VAE，直接像素空间生成高锐度图像",
            "完整支持 CFG 与负向提示词",
            "Apache-2.0 完全商用开源"
        )
    )

    val flux1SchnellIntro = ModelIntro(
        releaseDate = "2024-07-31",
        publisher = "Black Forest Labs",
        license = "Apache-2.0",
        parameters = "12B MMDiT（+ CLIP-L + T5-XXL + AE）",
        contextLength = "512 tokens · 默认 1024×1024（4 步蒸馏）",
        summary = "FLUX.1 系列经典 4 步极速商用开源模型（Apache-2.0），以 12B MMDiT 架构在 4 步采样内输出结构严谨的高清图像，兼容丰富社区 LoRA。",
        capabilities = listOf(
            "4 步极速出图，Apache-2.0 可商用",
            "CLIP-L + T5-XXL 双文本编码器，英文长段理解强",
            "兼容大量 FLUX.1 风格 LoRA"
        ),
        benchmarks = listOf(
            aaImageT2I("742.69", "Artificial Analysis Image 文生图榜 · FLUX.1 [schnell]")
        )
    )

    val flux1DevIntro = ModelIntro(
        releaseDate = "2024-07-31",
        publisher = "Black Forest Labs",
        license = "FLUX.1 [dev] Non-Commercial License",
        parameters = "12B MMDiT（+ CLIP-L + T5-XXL + AE）",
        contextLength = "512 tokens · 默认 1024×1024（20 步 Guidance 3.5）",
        summary = "FLUX.1 开源旗舰 12B 基础模型，支持 Guidance Distillation 与极其庞大的社区 LoRA/ControlNet 微调生态，是开源高质量审美生态的基石型号之一。",
        capabilities = listOf(
            "海量社区人物、艺术与写实 LoRA 兼容",
            "Guidance Distillation 单分支高效引导（默认 CFG 1.0 + Distilled 3.5）",
            "CLIP-L + T5-XXL 精确英文提示词响应"
        ),
        benchmarks = listOf(
            aaImageT2I("811.8", "Artificial Analysis Image 文生图榜 · FLUX.1 [dev]"),
            genEval("0.66", "LongCat / HiDream 技术报告开源基线对比"),
            dpgBench("83.84", "LongCat 技术报告开源基线对比")
        )
    )

    val flux1KreaIntro = ModelIntro(
        releaseDate = "2025-07-07",
        publisher = "Black Forest Labs × Krea",
        license = "FLUX.1 [dev] Non-Commercial License",
        parameters = "12B MMDiT（+ CLIP-L + T5-XXL + AE）",
        contextLength = "512 tokens · 默认 1024×1024（28 步）",
        summary = "Black Forest Labs 与 Krea 团队联合审美微调的 FLUX.1 [dev] 衍生版，专门改善“AI 塑料肌理、过饱和散景”，提供极具胶片与真实摄影质感的默认输出。",
        capabilities = listOf(
            "显著降低 AI 油腻/塑料感，接近真实相机成像质感",
            "保留 FLUX.1 [dev] 主体架构与英文长描述遵循力",
            "适用于写实人像、环境摄影与艺术美学"
        )
    )

    val flux1KontextIntro = ModelIntro(
        releaseDate = "2025-05-28",
        publisher = "Black Forest Labs",
        license = "FLUX.1 [dev] Non-Commercial License",
        parameters = "12B 流匹配上下文编辑模型（+ CLIP-L + T5-XXL + AE）",
        contextLength = "512 tokens · 默认 1024×1024（指令图像编辑）",
        summary = "Black Forest Labs 官方专精上下文修图型号 FLUX.1 Kontext [dev]，允许用户通过自然语言指令精准编辑画面物体、替换文字、迁移风格并保持无关背景高度不变。",
        capabilities = listOf(
            "原生指令式修图（In-context Reference Editing）",
            "局部物体增删、文字更改与角色风格迁移",
            "支持文生图与图像编辑双入口"
        )
    )

    val sd35MediumIntro = ModelIntro(
        releaseDate = "2024-10-29",
        publisher = "Stability AI",
        license = "Stability AI Community License",
        parameters = "2.5B MMDiT-X（+ CLIP-L + CLIP-G + T5-XXL + SD3.5 VAE）",
        contextLength = "512 tokens · 默认 1024×1024（28 步 CFG 4.5）",
        summary = "Stability AI 面向端侧与轻量硬件优化的 2.5B MMDiT-X 模型，采用改良多尺度注意力结构，仅 8GB 内存设备即可跑出 1024×1024 精美细节与清晰英文文字。",
        capabilities = listOf(
            "2.5B 极低内存占用高质 MMDiT-X 主干",
            "三文本编码器融合（CLIP-L / CLIP-G / T5-XXL）",
            "支持完整 CFG、负向提示词与图生图/重绘"
        )
    )

    val sd35LargeTurboIntro = ModelIntro(
        releaseDate = "2024-10-22",
        publisher = "Stability AI",
        license = "Stability AI Community License",
        parameters = "8.1B MMDiT Turbo（+ CLIP-L + CLIP-G + T5-XXL + SD3.5 VAE）",
        contextLength = "512 tokens · 默认 1024×1024（4 步极速）",
        summary = "Stability AI 8.1B SD 3.5 Large 的 4 步 ADD 对抗扩散蒸馏版本，继承 8.1B 主体美感与文字渲染能力，将推理耗时大幅压缩至 4 步。",
        capabilities = listOf(
            "4 步极速出图，大幅缩短移动端等待时间",
            "8.1B 大体量复杂场景构图与三编码器理解",
            "支持英文提示词高效排版渲染"
        ),
        benchmarks = listOf(
            genEval("0.71", "SD 3.5 Large 上游基础型号 GenEval 对照（原版非 4 步蒸馏）")
        ),
        variantNote = "评测成绩源自上游非蒸馏 SD 3.5 Large，本包为 4 步 Q4_0 Turbo 蒸馏量化版。"
    )

    val animaSdcppIntro = ModelIntro(
        releaseDate = "2026-01-29",
        publisher = "CircleStone Labs（Bedovyy GGUF）",
        license = "CircleStone Labs Non-Commercial 1.2",
        parameters = "~2B 16-Channel DiT（+ Qwen3-0.6B + Qwen VAE）",
        contextLength = "512 tokens · 默认 512×512（8 步 Euler Flow）",
        summary = "面向二次元与插画风格的轻量 16 通道 Flow DiT 实验模型，整套包约 2.87 GB，8 步即可获得精致日系插画成图。",
        capabilities = listOf(
            "轻量 2.87 GB 全包，适配 8GB 内存",
            "专为动漫/插画构图与标签优化",
            "支持 CFG 与 Danbooru 风格标签"
        )
    )

    val animaMediaTekIntro = ModelIntro(
        releaseDate = "2026-01-29",
        publisher = "CircleStone Labs（MCA 天玑 NPU 编译包）",
        license = "CircleStone Labs Non-Commercial 1.2",
        parameters = "~2B DiT（MediaTek Neuron DLA w8/w16）",
        contextLength = "512×512 固定画幅 · 6 步天玑 NPU",
        summary = "将 Anima DiT 针对 MediaTek 天玑旗舰 Neuron DLA NPU 编译为离线 AOT 计算图，分为动态文本编码与极速固定 Prompt 两种变体。",
        capabilities = listOf(
            "天玑旗舰 APU/NPU 硬件直跑",
            "可选动态文本编码（支持英文 / Hy-MT3 翻译 / 权重）或 1.8 GB 极速固定包"
        )
    )

    val sanaEditIntro = ModelIntro(
        releaseDate = "2025-03-21",
        publisher = "MNN / Efficient-Large-Model（Sana Edit V2）",
        license = "Apache-2.0（MNN 端侧分发）",
        parameters = "1.6B 线性 DiT（MNN OpenCL / CPU）",
        contextLength = "256 tokens · 512×512 图像编辑",
        summary = "针对移动设备极端内存与耗时预算裁剪的 Sana Edit V2 MNN 端侧图像编辑管线，10 步内即可根据文本指令直接修改输入图像。",
        capabilities = listOf(
            "端侧超轻量化指令图像编辑（MNN 引擎）",
            "仅约 10 步完成局部编辑与风格转换",
            "支持英文提示与 CFG"
        )
    )

    val sdTurboIntro = ModelIntro(
        releaseDate = "2023-11-27",
        publisher = "Stability AI",
        license = "Stability AI Non-Commercial Research Community",
        parameters = "860M UNet Turbo",
        contextLength = "77 CLIP tokens · 默认 512×512（1–4 步）",
        summary = "Stability AI 首代基于对抗扩散蒸馏（ADD）的超高速 SD-Turbo，1–4 步即可快速草图预览。",
        capabilities = listOf(
            "1–4 步极速草图生成",
            "极低存储与内存门槛，兼容 TI / LoRA"
        )
    )

    fun qnnSd15Intro(name: String, styleSummary: String) = ModelIntro(
        releaseDate = "2022-10-20",
        publisher = "RunwayML / 社区微调（QNN 2.28 HTP 编译）",
        license = "CreativeML Open RAIL-M",
        parameters = "860M UNet（QNN w8a16 HTP + MNN CLIP）",
        contextLength = "77 CLIP tokens · 512×512 NPU（UltraFix 扩至 2048）",
        summary = "$name 基于 Stable Diffusion 1.5 架构微调并编译为高通 Hexagon NPU QNN 上下文二进制，端侧文生图仅数秒，且支持图生图、局部重绘与 UltraFix 高清分块修复。$styleSummary",
        capabilities = listOf(
            "高通 Hexagon NPU 极速硬件加速",
            "文生图、图生图、蒙版局部重绘与 UltraFix 超清精修",
            "支持 Textual Inversion（.safetensors）与权重提示词"
        ),
        benchmarks = listOf(
            dpgBench("63.18", "SD 1.5 基础架构公开基准对照（LongCat 报告引用）")
        ),
        variantNote = "DPG-Bench 为原始 SD 1.5 基座指标，社区微调审美及 QNN INT8 量化效果以实机为准。"
    )

    fun qnnSdxlIntro(name: String, styleSummary: String, stepsNote: String = "30 步 · 1024×1024 NPU") = ModelIntro(
        releaseDate = "2023-07-25",
        publisher = "Stability AI / 社区微调（QNN 2.28 8Gen3 HTP）",
        license = "CreativeML Open RAIL++-M",
        parameters = "2.6B UNet（双段进程 NPU + 双 CLIP）",
        contextLength = "77×2 双 CLIP · $stepsNote（UltraFix 扩至 2048）",
        summary = "$name 采用 SDXL 双 CLIP（CLIP-L + OpenCLIP-G）1024×1024 NPU 推理管线。$styleSummary",
        capabilities = listOf(
            "原生 1024×1024 高分辨率 Hexagon NPU 推理",
            "双进程 UNet/VAE 隔离降低峰值内存（12 GB 稳跑）",
            "支持图生图、局部重绘、UltraFix 与 TI"
        ),
        benchmarks = listOf(
            dpgBench("74.65", "SDXL Base 1.0 公开基准对照（LongCat 报告 Table 3）")
        ),
        variantNote = "DPG-Bench 为原版 SDXL Base 参考分数；本包为端侧微调 QNN 量化编译产物。"
    )

    val qnnSd15Gen5Intro = ModelIntro(
        releaseDate = "2022-10-20",
        publisher = "Qualcomm AI Hub（QAIRT 2.45 HTP v81）",
        license = "CreativeML Open RAIL-M",
        parameters = "860M UNet（全链路 w8a16 QNN）",
        contextLength = "77 CLIP tokens · 512×512 全 NPU 直跑",
        summary = "高通 AI Hub 官方面向 QAIRT 2.45（HTP V81）预编译的 Stable Diffusion 1.5 原生管线，Text Encoder/UNet/VAE 全链路驻留 NPU 极速执行。",
        capabilities = listOf(
            "全链路 Text Encoder + UNet + VAE 均跑在 NPU",
            "极致延迟与极低功耗"
        ),
        benchmarks = listOf(
            dpgBench("63.18", "SD 1.5 基础架构公开基准对照")
        )
    )

    val qnnSd21Gen5Intro = ModelIntro(
        releaseDate = "2022-12-07",
        publisher = "Qualcomm AI Hub（QAIRT 2.45 HTP v81）",
        license = "CreativeML Open RAIL++-M",
        parameters = "865M UNet v-pred（全链路 w8a16 QNN）",
        contextLength = "77 OpenCLIP-H tokens · 512×512 全 NPU 直跑",
        summary = "高通 AI Hub 官方 QAIRT 2.45 编译的 Stable Diffusion 2.1（v-prediction + OpenCLIP-H）全 NPU 管线，适合作为高速通用基线体验。",
        capabilities = listOf(
            "全链路 NPU 执行（w8a16 v-prediction）",
            "极速出图与超低功耗"
        )
    )

    val qnnControlNetGen5Intro = ModelIntro(
        releaseDate = "2023-02-10",
        publisher = "Qualcomm AI Hub（QAIRT 2.45 HTP v81）",
        license = "CreativeML Open RAIL-M / Apache-2.0",
        parameters = "SD 1.5 UNet + ControlNet Canny（w8a16 QNN）",
        contextLength = "77 CLIP tokens · 512×512 边缘控制线稿生成",
        summary = "高通 AI Hub 编译的 NPU 原生 ControlNet Canny 管线，可读取 Canny 线稿控制图并在 Hexagon NPU 上严格遵循构图线条生成新图像。",
        capabilities = listOf(
            "Hexagon NPU 原生 ControlNet 边缘引导构图",
            "支持控制强度、CFG 与全 NPU 低功耗运行"
        )
    )

    val sd15MnnIntro = ModelIntro(
        releaseDate = "2022-10-20",
        publisher = "MNN（Alibaba） / RunwayML",
        license = "CreativeML Open RAIL-M",
        parameters = "860M UNet（MNN OpenCL / CPU）",
        contextLength = "77 CLIP tokens · 512×512",
        summary = "阿里巴巴 MNN 团队官方发布的 Stable Diffusion 1.5 跨平台推理包，不依赖特定 NPU，在各类 ARM64 设备通过 OpenCL GPU 或 CPU 即可直接生成 512×512 图像。",
        capabilities = listOf(
            "通用 CPU / OpenCL GPU 执行，跨平台高兼容性",
            "支持负面提示词与多采样器（DPM++ 2M/SDE/Euler/PNDM）"
        ),
        benchmarks = listOf(
            dpgBench("63.18", "SD 1.5 基础架构公开基准对照")
        )
    )

    return mapOf(
        // New 14 models
        "ernie_image_turbo_q3" to ernieTurboIntro,
        "ernie_image_q3" to ernieFullIntro,
        "hidream_o1_image_q4" to hidreamO1Intro,
        "ovis_image_7b_q4" to ovisImageIntro,
        "chroma1_hd_q4" to chroma1HdIntro,
        "chroma1_radiance_q4" to chroma1RadianceIntro,
        "z_image_base_q4" to zImageBaseIntro,
        "qwen_image_edit_2511_q2" to qwenImageEdit2511Intro,
        "flux1_schnell_q4" to flux1SchnellIntro,
        "flux1_dev_q4" to flux1DevIntro,
        "flux1_krea_dev_q4" to flux1KreaIntro,
        "flux1_kontext_dev_q4" to flux1KontextIntro,
        "sd35_medium_q4" to sd35MediumIntro,
        "sd35_large_turbo_q4" to sd35LargeTurboIntro,
        // Existing 27 models
        "qwen_image_21_fp8" to qwenImage21Std,
        "qwen_image_21_q4_k_m" to qwenImage21Std,
        "qwen_image_21_dmd2_2step_q4" to dmd2("Q4"),
        "qwen_image_21_dmd2_2step_q8" to dmd2("Q8"),
        "qwen_image_21_mnn_opencl" to qwenImage21Std,
        "qwen_image_21_turbo" to qwenImage21TurboIntro,
        "qwen_image_2512_q2" to qwenImage2512Intro,
        "flux2_klein_4b_q4" to flux2Klein4bIntro,
        "flux2_klein_9b_q4" to flux2Klein9bIntro,
        "flux3_klein" to flux3KleinIntro,
        "krea2_turbo" to krea2TurboIntro,
        "z_image_turbo_q4" to zImageTurboIntro,
        "z_image_turbo_fp8" to zImageTurboIntro.copy(
            contextLength = "512 tokens · 默认 1024×1024（8 步蒸馏）",
            variantNote = "本包采用 Kijai FP8 Scaled（6.16 GB）完整保留原生精度，并提供可选 JoaoZaokk W4A4 ConvRot 权重复用 NPU 加速。"
        ),
        "longcat_image_q4" to longCatImageIntro,
        "anima_preview_q4" to animaSdcppIntro,
        "mediatek_anima_npu_np9" to animaMediaTekIntro,
        "mnn_sana_edit_v2" to sanaEditIntro,
        "sd_turbo_512_experimental" to sdTurboIntro,
        "sd15_mnn_512_quality" to sd15MnnIntro,
        "anythingv5_mnn" to sd15MnnIntro.copy(
            publisher = "Anything V5.0（xororz MNN 全平台包）",
            summary = "经典日系二次元角色微调模型 Anything V5.0 的 MNN FP16 全平台版，无需高通 NPU 即可在 CPU / OpenCL GPU 直接生图。"
        ),
        "qteamix_mnn" to sd15MnnIntro.copy(
            publisher = "QteaMix（xororz MNN 全平台包）",
            summary = "软萌 Q 版、清新二次元画风微调模型 QteaMix 的 MNN FP16 全平台版。"
        ),
        "absolutereality_mnn" to sd15MnnIntro.copy(
            publisher = "Absolute Reality（xororz MNN 全平台包）",
            summary = "经典 2.5D/写实摄影微调模型 Absolute Reality 的 MNN FP16 全平台版。"
        ),
        "cuteyukimix_mnn" to sd15MnnIntro.copy(
            publisher = "CuteYukiMix（xororz MNN 全平台包）",
            summary = "华丽可爱厚涂二次元微调模型 CuteYukiMix 的 MNN FP16 全平台版。"
        ),
        "chilloutmix_mnn" to sd15MnnIntro.copy(
            publisher = "ChilloutMix（xororz MNN 全平台包）",
            summary = "经典亚洲写实人像微调模型 ChilloutMix 的 MNN FP16 全平台版。"
        ),
        "cyberrealistic_sd15_qnn228" to qnnSd15Intro(
            "CyberRealistic SD1.5",
            "主打写实电影光影与人物皮肤质感。"
        ),
        "dreamshaper_sd15_qnn228" to qnnSd15Intro(
            "DreamShaper v8 SD1.5",
            "万金油级幻想插画与写实通吃微调版本。"
        ),
        "realisticvisionhyper_sd15_qnn228" to qnnSd15Intro(
            "RealisticVision Hyper SD1.5",
            "融合 Hyper 8 步加速，大幅缩短写实照片 NPU 出图耗时。"
        ),
        "meinamix_sd15_qnn228" to qnnSd15Intro(
            "MeinaMix SD1.5",
            "经典二次元赛璐璐插画微调，支持 FP32 embedding 流式精确转码。"
        ),
        "anythingv5_qnn228" to qnnSd15Intro(
            "Anything V5.0（免 Token）",
            "经典日系二次元角色微调（来自 xororz/sd-qnn 公开包，无需 HF Token）。"
        ),
        "qteamix_qnn228" to qnnSd15Intro(
            "QteaMix（免 Token）",
            "软萌 Q 版、清新二次元插画微调（来自 xororz/sd-qnn 公开包）。"
        ),
        "absolutereality_qnn228" to qnnSd15Intro(
            "Absolute Reality（免 Token）",
            "经典 2.5D/写实摄影微调（来自 xororz/sd-qnn 公开包）。"
        ),
        "cuteyukimix_qnn228" to qnnSd15Intro(
            "CuteYukiMix（免 Token）",
            "可爱厚涂二次元角色微调（来自 xororz/sd-qnn 公开包）。"
        ),
        "chilloutmix_qnn228" to qnnSd15Intro(
            "ChilloutMix（免 Token）",
            "经典亚洲写实人像微调（来自 xororz/sd-qnn 公开包）。"
        ),
        "sdxl_base_qnn228" to qnnSdxlIntro(
            "SDXL Base 1.0",
            "作为 SDXL 生态通用标准底座。"
        ),
        "animagine_xl_v4_qnn228" to qnnSdxlIntro(
            "Animagine XL v4 Opt",
            "当前端侧 NPU 最强的二次元动漫微调大模型，原生支持角色与构图标签。",
            "28 步 · CFG 5.0 · 1024×1024 NPU"
        ),
        "cyberrealisticxl_qnn228" to qnnSdxlIntro(
            "CyberRealisticXL",
            "专精高质感写实摄影、人像肌理与电影级布光。",
            "20 步 · CFG 7.0 · 1024×1024 NPU"
        ),
        "cyberrealisticxl_dmd2_qnn228" to qnnSdxlIntro(
            "CyberRealistic v10 DMD2",
            "CyberRealistic XL v10 集成 DMD2 8 步蒸馏（LCM 采样），在 NPU 上快速出 1024×1024 写实大片。",
            "8 步极速 · LCM · CFG 1.0 · 1024×1024 NPU"
        ),
        "illustrious_v16_qnn228" to qnnSdxlIntro(
            "Illustrious v16",
            "主流二次元动漫生态基座，精细支持 Danbooru 标签组合与复杂多人构图。",
            "30 步 · CFG 7.0 · 1024×1024 NPU"
        ),
        "illustrious_v16_dmd2_qnn228" to qnnSdxlIntro(
            "Illustrious v16 DMD2",
            "Illustrious XL v1.6 集成 DMD2 8 步蒸馏（LCM 采样），兼顾动漫细节与 NPU 极速出图。",
            "8 步极速 · LCM · CFG 1.0 · 1024×1024 NPU"
        ),
        "realismsdxl_dmd2_alt_qnn228" to qnnSdxlIntro(
            "RealismSDXL DMD2 ALT",
            "集成 DMD2 4 步蒸馏，仅 4 步即出 1024×1024 写实图片。",
            "4 步极速 · CFG 1.0 · 1024×1024 NPU"
        ),
        "qualcomm_sd15_gen5_qnn" to qnnSd15Gen5Intro,
        "qualcomm_sd21_gen5_qnn" to qnnSd21Gen5Intro,
        "qualcomm_controlnet_canny_gen5_qnn" to qnnControlNetGen5Intro
    )
}
