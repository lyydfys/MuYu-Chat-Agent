package com.muyuchat.mca.speech

/**
 * Kokoro multi-lang v1.1（103 音色）里「哪些 speaker id 是中文音色」的纯数据与归一化规则。
 *
 * ## 依据（官方文档，不是猜测）
 *
 * sherpa-onnx 官方文档 `kokoro-multi-lang-v1_1` 的「Meaning of speaker prefix」表：
 *
 * | 前缀 | 含义 | sid 范围 | 数量 |
 * | --- | --- | --- | --- |
 * | `af` | American female | 0 – 1 | 2 |
 * | `bf` | British female | 2 | 1 |
 * | `zf` | Chinese female | 3 – 57 | 55 |
 * | `zm` | Chinese male | 58 – 102 | 45 |
 *
 * 合计 103，与文档「Number of speakers = 103」及本机 `voices.bin` 的实测尺寸一致
 * （53,790,720 bytes = 103 × 130,560 float32，每音色 [510, 1, 256] embedding）。
 *
 * 来源：<https://k2-fsa.github.io/sherpa/onnx/tts/all/Chinese-English/kokoro-multi-lang-v1_1.html>
 * （模型包内 `README.md` 也指向 `hexgrad/Kokoro-82M-v1.1-zh`）。
 *
 * ## 默认音色
 *
 * [DEFAULT_SPEAKER_ID] = 3，即官方映射里的第一个中文女声 `zf_001`。
 * 旧实现固定 `speaker 0` = `af_maple`（美式英语女声）：中文文本虽然能出声，但不是中文训练的音色。
 * 本切片把默认值换成有文档依据的中文音色，并把它变成可配置参数。
 *
 * **听感仍未验证**：本任务环境没有设备（98a37aa7 不在 adb），无法试听 `zf_001` 的中文效果，
 * 因此「默认音色的中文听感」记为 NOT_RUN；这里的依据只有官方音色表与文件布局证据。
 *
 * 这个对象只做「编号是否合法 / 是否落在中文区间」判定，不持有用户偏好；具体选哪个音色由宿主传入。
 */
object KokoroVoices {

    /**
     * 音色选择 UI 的语言分组。
     *
     * 官方映射里没有英文男声（`af`/`bf` 都是女声），`其它` 当前也没有条目；保留这两个枚举值
     * 是为了以后模型扩展时**分类先于数据存在**——设置页只显示非空分组，不会渲染空标题。
     */
    enum class Group {
        CHINESE_FEMALE,
        CHINESE_MALE,
        ENGLISH_FEMALE,
        ENGLISH_MALE,
        OTHER
    }

    /** 官方声明的音色总数；超出 0..102 的 id 绝不能交给 native。 */
    const val TOTAL_SPEAKERS: Int = 103

    /** 官方 `zf_001`..`zf_099`，sid 3–57（55 个中文女声）。 */
    val CHINESE_FEMALE: IntRange = 3..57

    /** 官方 `zm_009`..`zm_100`，sid 58–102（45 个中文男声）。 */
    val CHINESE_MALE: IntRange = 58..102

    /** 英文音色 sid 0–2（`af_maple` / `af_sol` / `bf_vale`），全部是女声。 */
    val ENGLISH: IntRange = 0..2

    /** 官方 `zf_001`：第一个中文女声，作为默认值有明确的文档依据。 */
    const val DEFAULT_SPEAKER_ID: Int = 3

    /** 该 id 是否属于官方声明的 103 个音色之一。 */
    fun isValid(speakerId: Int): Boolean = speakerId in 0 until TOTAL_SPEAKERS

    /** 该 id 是否是中文音色（`zf`/`zm` 区间）。 */
    fun isChinese(speakerId: Int): Boolean =
        speakerId in CHINESE_FEMALE || speakerId in CHINESE_MALE

    /**
     * 该 id 属于哪个展示分组；无效 id 返回 `null`（调用方不得把它画成可选项）。
     *
     * 分组只影响**展示**，不参与“是否允许朗读”的判定：合法 id 一律可用，未知/越界一律回落默认。
     */
    fun groupOf(speakerId: Int): Group? = when {
        !isValid(speakerId) -> null
        speakerId in CHINESE_FEMALE -> Group.CHINESE_FEMALE
        speakerId in CHINESE_MALE -> Group.CHINESE_MALE
        speakerId in ENGLISH -> Group.ENGLISH_FEMALE
        else -> Group.OTHER
    }

    /**
     * 官方 sid → 音色名（`zf_001` / `zm_009` / `af_maple` …），见官方文档的
     * 「speaker ID to speaker name」表；无效 id 返回 `null`。
     *
     * 这里保存的是**完整 103 条官方对照**而不是只存区间：设置页要显示“当前是哪个音色”，
     * 只显示 sid 数字对用户没有意义，而自己按区间推导名字会与官方命名（`zf_017` 直接跳到
     * `zf_018`，不是连续编号）不一致。
     */
    fun name(speakerId: Int): String? = NAMES.getOrNull(speakerId)

    /**
     * 把外部配置传来的音色 id 归一化成模型一定支持的 id。
     *
     * `null` 或越界（负数、>102）一律回落 [DEFAULT_SPEAKER_ID]：无效 id 交给 native 不是“猜”，
     * 是拿进程去赌；而默认值本身有官方文档依据。
     */
    fun resolve(requested: Int?): Int = requested?.takeIf(::isValid) ?: DEFAULT_SPEAKER_ID

    // 官方表格逐条抄录。顺序必须与 sid 严格对齐（0..102），单测守着总数与两端。
    private val ENGLISH_NAMES: List<String> = listOf(
        "af_maple", "af_sol", "bf_vale"
    )

    private val CHINESE_FEMALE_NAMES: List<String> = listOf(
        "zf_001", "zf_002", "zf_003", "zf_004", "zf_005", "zf_006", "zf_007", "zf_008",
        "zf_017", "zf_018", "zf_019", "zf_021", "zf_022", "zf_023", "zf_024", "zf_026",
        "zf_027", "zf_028", "zf_032", "zf_036", "zf_038", "zf_039", "zf_040", "zf_042",
        "zf_043", "zf_044", "zf_046", "zf_047", "zf_048", "zf_049", "zf_051", "zf_059",
        "zf_060", "zf_067", "zf_070", "zf_071", "zf_072", "zf_073", "zf_074", "zf_075",
        "zf_076", "zf_077", "zf_078", "zf_079", "zf_083", "zf_084", "zf_085", "zf_086",
        "zf_087", "zf_088", "zf_090", "zf_092", "zf_093", "zf_094", "zf_099"
    )

    private val CHINESE_MALE_NAMES: List<String> = listOf(
        "zm_009", "zm_010", "zm_011", "zm_012", "zm_013", "zm_014", "zm_015", "zm_016",
        "zm_020", "zm_025", "zm_029", "zm_030", "zm_031", "zm_033", "zm_034", "zm_035",
        "zm_037", "zm_041", "zm_045", "zm_050", "zm_052", "zm_053", "zm_054", "zm_055",
        "zm_056", "zm_057", "zm_058", "zm_061", "zm_062", "zm_063", "zm_064", "zm_065",
        "zm_066", "zm_068", "zm_069", "zm_080", "zm_081", "zm_082", "zm_089", "zm_091",
        "zm_095", "zm_096", "zm_097", "zm_098", "zm_100"
    )

    private val NAMES: List<String> =
        ENGLISH_NAMES + CHINESE_FEMALE_NAMES + CHINESE_MALE_NAMES
}
