package com.muyuchat.feature.modelhub

/**
 * Gemma 4 family introductions. Publication dates are the official Hugging
 * Face repository creation dates (UTC), benchmarks the 2026-12 snapshots.
 */
internal fun gemmaModelIntros(): Map<String, ModelIntro> {
    val e2b = ModelIntro(
        releaseDate = "2026-03-02",
        publisher = "Google DeepMind",
        license = "Gemma 4 许可（Hugging Face 标注 Apache-2.0）",
        parameters = "E2B（约 5.1B 总参 / 2B 有效参数）",
        contextLength = "128K（128,000）",
        summary = "Gemma 4 系列的轻量端侧型号，面向手机与低功耗设备；官方定位为统一多模态模型，支持文本、图片、音频与视频理解，以及 140 多种语言。",
        capabilities = listOf(
            "文本对话、推理与写作",
            "原生图片理解（需配套视觉组件）",
            "原生音频与视频理解（MCA 当前未接入）",
            "140 多种语言、thinking 推理档"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "43.3"),
            aaPercent("MMMU-Pro", "44.6"),
            aaPercent("IFBench", "38.0"),
            aaPercent("τ²-bench", "20.8"),
            aaPercent("AA-LCR", "16.3")
        )
    )
    val e4b = ModelIntro(
        releaseDate = "2026-03-02",
        publisher = "Google DeepMind",
        license = "Gemma 4 许可（Hugging Face 标注 Apache-2.0）",
        parameters = "E4B（约 8B 总参 / 4B 有效参数）",
        contextLength = "128K（128,000）",
        summary = "Gemma 4 系列的中端端侧型号，总参约 8B、每 token 激活约 4B；官方定位为统一多模态模型，支持文本、图片、音频与视频理解，以及 140 多种语言。",
        capabilities = listOf(
            "文本对话、推理与写作",
            "原生图片理解（需配套视觉组件）",
            "原生音频与视频理解（MCA 当前未接入）",
            "140 多种语言、thinking 推理档"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "57.6"),
            aaPercent("MMMU-Pro", "51.4"),
            aaPercent("IFBench", "44.2"),
            aaPercent("τ²-bench", "20.8"),
            aaPercent("AA-LCR", "32.0")
        )
    )
    val g12b = ModelIntro(
        releaseDate = "2026-05-23",
        publisher = "Google DeepMind",
        license = "Gemma 4 许可（Hugging Face 标注 Apache-2.0）",
        parameters = "12B 稠密",
        contextLength = "262,144（256K）",
        summary = "Gemma 4 的 12B 档统一多模态模型，官方说明可处理文本、图片、音频与视频输入，支持 140 多种语言和 thinking 推理档，适合手机与平板的高质量图文对话。",
        capabilities = listOf(
            "文本对话、推理与编程",
            "原生图片理解（需配套视觉组件）",
            "原生音频与视频理解（MCA 当前未接入）",
            "140 多种语言、thinking 推理档"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "75.3"),
            aaPercent("MMMU-Pro", "69.7"),
            aaPercent("IFBench", "73.5"),
            aaPercent("Terminal-Bench 2.1", "27.3"),
            aaPercent("AA-LCR", "63.7"),
            aaPercent("τ²-bench", "36.3")
        )
    )
    val g26b = ModelIntro(
        releaseDate = "2026-03-11",
        publisher = "Google DeepMind",
        license = "Gemma 4 许可（Hugging Face 标注 Apache-2.0）",
        parameters = "26B 总参 / 约 4B 激活（AA 记 25.2B）",
        contextLength = "256,000",
        summary = "Gemma 4 的稀疏 MoE 旗舰档：26B 总参、每 token 约 4B 激活，官方定位为多模态推理模型，支持文本、图片、音频与视频，以及 140 多种语言。",
        capabilities = listOf(
            "文本对话、推理与编程",
            "原生图片理解（需配套视觉组件）",
            "原生音频与视频理解（MCA 当前未接入）",
            "140 多种语言、thinking 推理档"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "79.2"),
            aaPercent("MMMU-Pro", "69.2"),
            aaPercent("IFBench", "72.4"),
            aaPercent("Terminal-Bench 2.1", "39.0"),
            aaPercent("AA-LCR", "65.7"),
            aaPercent("τ²-bench", "43.6"),
            aaBriefcase("326.5"),
            lmTextOverall(rank = 97, rating = "1434.6", votes = 6047),
            lmTextChinese(rank = 66, rating = "1496.2", votes = 522),
            lmVisionOverall(rank = 56, rating = "1259.1", votes = 23662),
            lmVisionChinese(rank = 49, rating = "1312.1", votes = 1594),
            lmVisionCaptioning(rank = 4, rating = "1287.4", votes = 61)
        )
    )
    val g31b = ModelIntro(
        releaseDate = "2026-03-11",
        publisher = "Google DeepMind",
        license = "Gemma 4 许可（Hugging Face 标注 Apache-2.0）",
        parameters = "31B 稠密（AA 记 30.7B）",
        contextLength = "256,000",
        summary = "Gemma 4 的 31B 稠密旗舰，官方定位为面向复杂推理与智能体的多模态模型，支持文本、图片、音频与视频，以及 140 多种语言；是 Gemma 4 系列中公开评测最强的一档。",
        capabilities = listOf(
            "文本对话、复杂推理与编程",
            "原生图片理解（需配套视觉组件）",
            "原生音频与视频理解（MCA 当前未接入）",
            "140 多种语言、thinking 推理档"
        ),
        benchmarks = listOf(
            aaPercent("GPQA Diamond", "85.7"),
            aaPercent("MMMU-Pro", "73.4"),
            aaPercent("IFBench", "75.6"),
            aaPercent("Terminal-Bench 2.1", "43.4"),
            aaPercent("AA-LCR", "69.7"),
            aaPercent("τ²-bench", "59.9"),
            aaBriefcase("378.1"),
            lmTextOverall(rank = 76, rating = "1443.2", votes = 6094),
            lmTextChinese(rank = 87, rating = "1476.5", votes = 518),
            lmVisionOverall(rank = 37, rating = "1279.2", votes = 42173),
            lmVisionChinese(rank = 41, rating = "1327.5", votes = 2812),
            lmVisionCaptioning(rank = 19, rating = "1209.5", votes = 102)
        )
    )
    val communityE2b = "此卡为社区低拒答衍生版，并非 Google 原版权重；发布日期沿用基模 Gemma 4 E2B，量化与微调效果以仓库为准。"
    val communityE4b = "此卡为社区低拒答衍生版，并非 Google 原版权重；发布日期沿用基模 Gemma 4 E4B，量化与微调效果以仓库为准。"
    val community26b = "此卡为社区低拒答衍生版，并非 Google 原版权重；发布日期沿用基模 Gemma 4 26B-A4B，量化与微调效果以仓库为准。"
    fun ModelIntro.textOnly(note: String): ModelIntro = copy(
        capabilities = capabilities.filterNot { it.contains("原生图片理解") },
        variantNote = note
    )
    return mapOf(
        "gemma4_e2b_iq4" to e2b.textOnly("此卡为 MNN 文本量化包，仅文本聊天；Gemma 4 E2B 的原生图片与音频能力未接入此包。需要图文聊天请使用 gemma4_e2b_qat_q4_0_gguf（官方 QAT GGUF+mmproj）。"),
        "gemma4_e2b_qat_q4_0_geniex" to e2b.copy(
            variantNote = "此卡为官方 QAT q4_0 权重的 GenieX NPU 接入，已配套同仓库 mmproj 视觉投影器并默认下载绑定；GenieX VLM/HTP 路径尚未真机验收，若视觉加载失败，需移除/解绑投影器后再按文本使用。"
        ),
        "gemma4_e2b_litertlm_cpu" to e2b.textOnly(
            "此卡是社区低拒答 LiteRT-LM 包（PeppX/gemma-4-e2b-uncensored-litertlm，INT4 约 2.4GB，32K 上下文，纯文本），并非 Google 原版权重；需要图片理解请使用低拒答版 gemma4_e2b_uncensored_gguf（Huihui GGUF+mmproj）或标准版 gemma4_e2b_qat_q4_0_gguf / gemma4_e2b_litertlm_gpu。以上日期与能力为基模 Gemma 4 E2B 资料。"
        ),
        "gemma4_e2b_litertlm_gpu" to e2b.textOnly(
            "此卡为官方 LiteRT-LM GPU 包，包内含视觉组件与运行时图像路径，但 MCA 尚未完成真机图片 turn 验收，当前按文本聊天口径；包内内置 MTP 草稿，聊天时批量验证候选 token，实际提速随设备、任务和接受率变化。"
        ),
        "gemma4_e2b_litertlm_npu" to e2b.textOnly(
            "此卡为官方 LiteRT-LM Qualcomm NPU（QCS8275 编译目标）包，包内含视觉标记，但 MCA 尚未完成真机图片 turn 验收，当前按文本聊天口径；实际兼容性由原生加载与执行确认。"
        ),
        "gemma4_e2b_uncensored_gguf" to e2b.copy(
            variantNote = "$communityE2b 此卡为 Huihui abliterated 的 QAT q4_0 未量化权重再量化 Q4_K 加同仓库 mmproj-model-bf16 视觉包（Apache-2.0 社区衍生）；图片理解尚未真机验收。"
        ),
        "gemma4_e2b_qat_q4_0_gguf" to e2b.copy(
            variantNote = "此卡为 Google 官方 QAT q4_0 GGUF 加同仓库 gemma-4-E2B-it-mmproj.gguf 的标准版图文包；图片理解尚未真机验收。"
        ),
        "gemma4_e4b_iq4" to e4b.textOnly("此卡为 MNN 文本量化包，仅文本聊天；Gemma 4 E4B 的原生图片与音频能力未接入此包。"),
        "gemma4_e4b_qat_q4_0_geniex" to e4b.copy(
            variantNote = "此卡为官方 QAT q4_0 权重的 GenieX NPU 接入，已配套同仓库 mmproj 视觉投影器并默认下载绑定；GenieX VLM/HTP 路径尚未真机验收，若视觉加载失败，需移除/解绑投影器后再按文本使用。"
        ),
        "gemma4_e4b_litertlm_cpu" to e4b.textOnly(
            "此卡是社区低拒答 LiteRT-LM 包（olekk/gemma-4-E4B-it-abliterated-litert-lm，约 3.66GB），并非 Google 原版权重；包内虽有视觉标记，但 MCA 当前按文本聊天口径且未做图片 turn 验收。需要已接入的图文包请使用低拒答版 gemma4_e4b_uncensored_gguf（Huihui GGUF+mmproj）或官方 gemma4_e4b_qat_q4_0_gguf。以上日期与能力为基模 Gemma 4 E4B 资料。"
        ),
        "gemma4_e4b_litertlm_gpu" to e4b.textOnly(
            "此卡为官方 LiteRT-LM GPU 包，包内含视觉组件与运行时图像路径，但 MCA 尚未完成真机图片 turn 验收，当前按文本聊天口径；包内内置 MTP 草稿，聊天时批量验证候选 token，实际提速随设备、任务和接受率变化。"
        ),
        "gemma4_e4b_litertlm_npu" to e4b.textOnly(
            "官方尚未发布 E4B 的 NPU 专版文件，此卡仅作占位展示，当前按文本聊天口径；以上日期与能力为基模 Gemma 4 E4B 资料。"
        ),
        "gemma4_e4b_uncensored_gguf" to e4b.copy(
            variantNote = "$communityE4b 此卡为 Huihui abliterated 的 QAT q4_0 未量化权重再量化 Q4_K 加同仓库 mmproj-model-bf16 视觉包（Apache-2.0 社区衍生）；图片理解尚未真机验收。"
        ),
        "gemma4_e4b_qat_q4_0_gguf" to e4b.copy(
            variantNote = "此卡为 Google 官方 QAT q4_0 GGUF 加同仓库 gemma-4-E4B-it-mmproj.gguf 的标准版图文包；图片理解尚未真机验收。"
        ),
        "gemma4_12b_litertlm_cpu" to g12b.textOnly("此卡为 LiteRT-LM CPU 包，包内含视觉组件；MCA 尚未完成真机图片 turn 验收，当前按文本聊天口径。"),
        "gemma4_12b_litertlm_gpu" to g12b.textOnly("此卡为官方 LiteRT-LM GPU 包，包内含视觉组件；MCA 尚未完成真机图片 turn 验收，当前按文本聊天口径；包内内置 MTP 草稿，建议内存充足的设备使用。"),
        "gemma4_12b_litertlm_npu" to g12b.textOnly(
            "官方尚未发布 12B 的 NPU 专版文件，此卡仅作占位展示，当前按文本聊天口径；以上为基模 Gemma 4 12B 资料。"
        ),
        "gemma4_12b_qat_q4_0_gguf" to g12b.copy(
            variantNote = "此卡为官方 QAT q4_0 GGUF 权重加 mmproj 视觉投影；音频与视频输入未接入 MCA。"
        ),
        "gemma4_26b_a4b_mnn" to g26b.copy(
            variantNote = "此卡为 MNN 4bit 量化包（含 tokenizer.mtok 与视觉塔），MNN 仓库说明需要包含提交 7337404 的较新运行时；当前内置 MNN 3.6.1 可能无法加载。"
        ),
        "gemma4_26b_a4b_litertlm_gpu" to g26b.textOnly(
            "此卡为官方 LiteRT-LM GPU 包，尚未完成包内视觉组件静态核验与真机图片 turn，当前按文本聊天口径；包内内置 MTP 草稿，高内存设备可以尝试，实际速度以设备和任务为准。"
        ),
        "gemma4_26b_a4b_qat_q4_0_gguf" to g26b.copy(
            variantNote = "此卡为官方 QAT q4_0 GGUF 权重；视觉投影需另下视觉组件，音频与视频输入未接入 MCA。"
        ),
        "gemma4_26b_a4b_qat_q4_0_geniex" to g26b.copy(
            variantNote = "此卡为官方 QAT q4_0 权重的 GenieX NPU 接入，已配套同仓库 mmproj 视觉投影器并默认下载绑定；GenieX VLM/HTP 路径尚未真机验收，若视觉加载失败，需移除/解绑投影器后再按文本使用。"
        ),
        "google_gemma4_26b_a4b_iq2_xxs" to g26b.copy(
            variantNote = "此卡为 bartowski IQ2_XXS 量化 GGUF；视觉投影需另下视觉组件，内置 llama.cpp 的加载尚未真机验证。"
        ),
        "gemma4_26b_a4b_abliterated_gguf" to g26b.copy(variantNote = community26b),
        "gemma4_31b_litertlm_gpu" to g31b.textOnly(
            "此卡为官方 LiteRT-LM GPU 包，尚未完成包内视觉组件静态核验与真机图片 turn，当前按文本聊天口径；包内内置 MTP 草稿，高内存设备可以尝试，实际速度以设备和任务为准。"
        ),
        "gemma4_31b_qat_q4_0_gguf" to g31b.copy(
            variantNote = "此卡为官方 QAT q4_0 GGUF 权重；视觉投影需另下视觉组件，音频与视频输入未接入 MCA。"
        )
    )
}
