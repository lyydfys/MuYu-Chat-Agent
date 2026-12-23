package com.muyuchat.feature.modelhub

/**
 * Editorial introduction for a recommended model: release facts, native
 * capabilities and third-party leaderboard snapshots. This is static product
 * data, not runtime evidence: `benchmarks` are public board results and never
 * mean the package was loaded or measured on an MCA device.
 */
internal data class ModelIntroBenchmark(
    val board: String,
    val metric: String,
    val score: String,
    val detail: String? = null,
    val snapshotDate: String,
    val sourceUrl: String
)

internal data class ModelIntro(
    val releaseDate: String,
    val publisher: String,
    val license: String,
    val parameters: String,
    val contextLength: String,
    val summary: String,
    val capabilities: List<String>,
    val benchmarks: List<ModelIntroBenchmark> = emptyList(),
    /**
     * Set on community derivatives or re-quantised runtimes: the facts above
     * describe the upstream base model, not this package's own release date or
     * device measurements.
     */
    val variantNote: String? = null
)

internal const val MODEL_INTRO_AA_URL = "https://artificialanalysis.ai/leaderboards/models"
internal const val MODEL_INTRO_LMARENA_TEXT_URL = "https://lmarena.ai/leaderboard/text"
internal const val MODEL_INTRO_LMARENA_VISION_URL = "https://lmarena.ai/leaderboard/vision"
internal const val MODEL_INTRO_LIVEBENCH_URL = "https://livebench.ai/"
internal const val MODEL_INTRO_AA_IMAGE_T2I_URL = "https://artificialanalysis.ai/image/leaderboard/text-to-image"
internal const val MODEL_INTRO_AA_IMAGE_EDIT_URL = "https://artificialanalysis.ai/image/leaderboard/editing"
internal const val MODEL_INTRO_GENEVAL_URL = "https://github.com/djghosh13/geneval"
internal const val MODEL_INTRO_DPGBENCH_URL = "https://github.com/TencentQQGYLab/ELLA"
internal const val MODEL_INTRO_LONGTEXT_URL = "https://huggingface.co/baidu/ERNIE-Image-Turbo"
internal const val MODEL_INTRO_HPSV3_URL = "https://github.com/MizzenAI/HPSv3"
internal const val MODEL_INTRO_AA_DATE = "2026-12-19"
internal const val MODEL_INTRO_LMARENA_TEXT_DATE = "2026-12-18"
internal const val MODEL_INTRO_LMARENA_VISION_DATE = "2026-11-25"
internal const val MODEL_INTRO_LIVEBENCH_DATE = "2026-12-16"
internal const val MODEL_INTRO_IMAGE_DATE = "2026-12-20"

internal val MODEL_INTRO_CATALOG: Map<String, ModelIntro> by lazy {
    gemmaModelIntros() + qwenModelIntros() + minicpmModelIntros() + otherModelIntros() + imageModelIntros()
}

internal fun modelIntroFor(modelId: String): ModelIntro? = MODEL_INTRO_CATALOG[modelId]

private fun aa(
    metric: String,
    score: String,
    detail: String = "Reasoning 推理档",
    board: String = "Artificial Analysis"
) = ModelIntroBenchmark(
    board = board,
    metric = metric,
    score = score,
    detail = detail,
    snapshotDate = MODEL_INTRO_AA_DATE,
    sourceUrl = MODEL_INTRO_AA_URL
)

/** Score on the 0–100 percentage single-metric AA tables. */
internal fun aaPercent(metric: String, value: String, detail: String = "Reasoning 推理档") =
    aa(metric, "$value%", detail)

internal fun aaIndex(score: String, detail: String = "Xhigh 推理档") =
    aa("Intelligence Index", score, detail)

/** AA Briefcase currency-ish scale (not a percentage). */
internal fun aaBriefcase(score: String, detail: String = "Reasoning 推理档") =
    aa("AA Briefcase", score, detail)

internal fun lmTextOverall(rank: Int, rating: String, votes: Int, total: Int = 431) =
    ModelIntroBenchmark(
        board = "LMArena Text",
        metric = "Overall 总榜",
        score = "$rating 分 · 第 $rank/$total 名",
        detail = "$votes 票 · 人类盲测偏好",
        snapshotDate = MODEL_INTRO_LMARENA_TEXT_DATE,
        sourceUrl = MODEL_INTRO_LMARENA_TEXT_URL
    )

internal fun lmTextChinese(rank: Int, rating: String, votes: Int, total: Int = 403) =
    ModelIntroBenchmark(
        board = "LMArena Text",
        metric = "Chinese 中文榜",
        score = "$rating 分 · 第 $rank/$total 名",
        detail = "$votes 票 · 人类盲测偏好",
        snapshotDate = MODEL_INTRO_LMARENA_TEXT_DATE,
        sourceUrl = MODEL_INTRO_LMARENA_TEXT_URL
    )

internal fun lmVisionOverall(rank: Int, rating: String, votes: Int, total: Int = 170) =
    ModelIntroBenchmark(
        board = "LMArena Vision",
        metric = "Overall 总榜",
        score = "$rating 分 · 第 $rank/$total 名",
        detail = "$votes 票 · 图片盲测偏好",
        snapshotDate = MODEL_INTRO_LMARENA_VISION_DATE,
        sourceUrl = MODEL_INTRO_LMARENA_VISION_URL
    )

internal fun lmVisionChinese(rank: Int, rating: String, votes: Int, total: Int = 136) =
    ModelIntroBenchmark(
        board = "LMArena Vision",
        metric = "Chinese 中文榜",
        score = "$rating 分 · 第 $rank/$total 名",
        detail = "$votes 票 · 图片盲测偏好",
        snapshotDate = MODEL_INTRO_LMARENA_VISION_DATE,
        sourceUrl = MODEL_INTRO_LMARENA_VISION_URL
    )

internal fun lmVisionCaptioning(rank: Int, rating: String, votes: Int, total: Int = 33) =
    ModelIntroBenchmark(
        board = "LMArena Vision",
        metric = "Captioning 细粒度描述",
        score = "$rating 分 · 第 $rank/$total 名",
        detail = "$votes 票 · 图片盲测偏好",
        snapshotDate = MODEL_INTRO_LMARENA_VISION_DATE,
        sourceUrl = MODEL_INTRO_LMARENA_VISION_URL
    )

internal fun liveBench(metric: String, score: String) = ModelIntroBenchmark(
    board = "LiveBench 2.0",
    metric = metric,
    score = score,
    detail = "满分 100 · 2026-12-16 快照",
    snapshotDate = MODEL_INTRO_LIVEBENCH_DATE,
    sourceUrl = MODEL_INTRO_LIVEBENCH_URL
)

internal fun aaImageT2I(elo: String, detail: String = "Artificial Analysis 文生图盲测榜 Elo") =
    ModelIntroBenchmark(
        board = "Artificial Analysis Image",
        metric = "文生图 Elo",
        score = elo,
        detail = detail,
        snapshotDate = MODEL_INTRO_IMAGE_DATE,
        sourceUrl = MODEL_INTRO_AA_IMAGE_T2I_URL
    )

internal fun aaImageEdit(elo: String, detail: String = "Artificial Analysis 图像编辑盲测榜 Elo") =
    ModelIntroBenchmark(
        board = "Artificial Analysis Image Edit",
        metric = "图像编辑 Elo",
        score = elo,
        detail = detail,
        snapshotDate = MODEL_INTRO_IMAGE_DATE,
        sourceUrl = MODEL_INTRO_AA_IMAGE_EDIT_URL
    )

internal fun genEval(score: String, detail: String = "组合与属性对齐基准（0–1）") =
    ModelIntroBenchmark(
        board = "GenEval",
        metric = "GenEval 总分",
        score = score,
        detail = detail,
        snapshotDate = MODEL_INTRO_IMAGE_DATE,
        sourceUrl = MODEL_INTRO_GENEVAL_URL
    )

internal fun dpgBench(score: String, detail: String = "稠密复杂提示词对齐基准（0–100）") =
    ModelIntroBenchmark(
        board = "DPG-Bench",
        metric = "DPG-Bench 总分",
        score = score,
        detail = detail,
        snapshotDate = MODEL_INTRO_IMAGE_DATE,
        sourceUrl = MODEL_INTRO_DPGBENCH_URL
    )

internal fun longTextBench(score: String, detail: String = "中英双语长文本排版渲染基准（0–1）") =
    ModelIntroBenchmark(
        board = "LongText-Bench",
        metric = "LongText-Bench",
        score = score,
        detail = detail,
        snapshotDate = MODEL_INTRO_IMAGE_DATE,
        sourceUrl = MODEL_INTRO_LONGTEXT_URL
    )

internal fun hpsV3(score: String, detail: String = "人类视觉审美偏好评分") =
    ModelIntroBenchmark(
        board = "HPSv3",
        metric = "HPSv3 美学分",
        score = score,
        detail = detail,
        snapshotDate = MODEL_INTRO_IMAGE_DATE,
        sourceUrl = MODEL_INTRO_HPSV3_URL
    )
