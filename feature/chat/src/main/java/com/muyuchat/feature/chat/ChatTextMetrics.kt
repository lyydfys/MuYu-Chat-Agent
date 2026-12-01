package com.muyuchat.feature.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearance

/**
 * 聊天正文排版的唯一来源（对标 ChatGPT / Gemini 移动端中文黄金排版比例，并全链路随字号等比缩放）。
 *
 * ## 黄金比例与字体联动契约
 *
 * 1. **段内行高比（Line-Height）**：`15sp / 22sp ≈ 1.47×`（段内行间净白 `7sp`，约 `0.47em`）。
 * 2. **正文段距（Paragraph ↔ Paragraph）**：外加净距 `paragraphGapSp = 9.sp`（**`0.60em`**），
 *    叠加上下两段自带半行距（`3.5sp + 3.5sp = 7sp`）后，视觉总段距为 **`16sp`（`1.07em`，
 *    恰好是段内行间净白的 `2.28×`）**——既清晰区分“段内换行”与“新起一段”，又保持长篇叙事的连贯呼吸感。
 * 3. **异构结构块间距（Code / Table / Quote / List ↔ 上下文）**：`blockGapSp = 11.sp`（**`0.73em`**），
 *    为代码块、表格、引用与列表留出比纯段落更明确的结构边界。
 * 4. **标题节奏（上疏下密铁律）**：段中标题上方 `headingTopSp = 14.sp`（`0.93em`），标题下方
 *    `headingBottomSp = 5.sp`（`0.33em`，上 : 下 ≈ `2.8 : 1`），首块标题顶部零冗余留白。
 * 5. **列表项间距**：`listItemGapSp = 6.sp`（`0.40em`），比段距更紧一级以便视觉聚合成组。
 * 6. **全链路字号适配**：所有纵向节奏均通过 [scaledDp] 经唯一 [scaled] 入口与 [LocalDensity] 实时换算，
 *    同时响应「设置 → 外观 → 聊天正文字号（0.85×～1.40×）」与系统无障碍字体大小。
 */
internal object ChatTextMetrics {

    /** 正文行高与字号的倍数关系，供测试与文档校验。 */
    const val BODY_LINE_HEIGHT_RATIO = 22f / 15f

    /** 正文纯段落净外加段距与正文字号的黄金比例（9 / 15 = 0.60em）。 */
    const val PARAGRAPH_GAP_EM_RATIO = 9f / 15f

    val bodyFontSize = 15.sp
    val bodyLineHeight = 22.sp

    /** 中文正文不额外加字距；M3 默认 0.25sp 会让两个渲染器不一致。 */
    val bodyLetterSpacing = 0.sp

    /** 纯正文段落之间的基准净距（0.60em = 9sp；加上自带 7sp 半行距后总视觉段距 16sp ≈ 2.28× 行白）。 */
    val paragraphGapSp = 9.sp

    /** 结构块（代码/表格/引用/列表/富文本块）之间的基准净距（0.73em = 11sp）。 */
    val blockGapSp = 11.sp

    /** 同一列表内相邻项之间的基准净距（0.40em = 6sp）。 */
    val listItemGapSp = 6.sp

    /** 列表标记（• / 1.）与其文本之间的横向基准间距。 */
    val listMarkerGapSp = 9.sp

    /** 非首块标题上方的章节停顿留白（0.93em = 14sp，上疏）。 */
    val headingTopSp = 14.sp

    /** 标题与其统领的下文之间的紧凑吸附留白（0.33em = 5sp，下密）。 */
    val headingBottomSp = 5.sp

    val headingFontSizeLarge = 16.5.sp
    val headingLineHeightLarge = 24.sp
    val headingFontSizeSmall = 15.sp
    val headingLineHeightSmall = 22.sp

    val codeFontSize = 13.sp
    val codeLineHeight = 20.sp

    val reasoningFontSize = 13.sp
    val reasoningLineHeight = 20.sp

    val tableFontSize = 13.sp
    val tableLineHeight = 19.sp
    val tableCellHorizontalPadding = 10.dp
    val tableCellVerticalPadding = 8.dp

    val quoteFontSize = 15.sp
    val quoteLineHeight = 22.sp

    /** 用户消息正文的基准字号；气泡内度量只在这里定义。 */
    val userBodyFontSize = 16.sp
    val userBodyLineHeight = 24.sp

    /** 用户可调的字号倍数（见 `McaChatTextAppearance`），默认 1.0。 */
    @Composable
    fun textScale(): Float = LocalMcaChatTextAppearance.current.normalizedScale

    /** 按当前倍数换算一个基准字号（全模块唯一的倍数乘法点）。 */
    @Composable
    fun scaled(size: TextUnit): TextUnit =
        if (textScale() == 1f) size else (size.value * textScale()).sp

    /** 将基准 `sp` 经唯一 [scaled] 入口与当前 [LocalDensity]（含系统 fontScale）实时换算为 [Dp]。 */
    @Composable
    fun scaledDp(baseSp: TextUnit): Dp =
        with(LocalDensity.current) { scaled(baseSp).toDp() }

    /** 纯段落之间的自适应段距（0.60em）。 */
    @Composable
    fun paragraphGap(): Dp = scaledDp(paragraphGapSp)

    /** 结构块（及富文本块/角色块）之间的自适应块间距（0.73em）。 */
    @Composable
    fun blockGap(): Dp = scaledDp(blockGapSp)

    /** 列表项之间的自适应间距（0.40em）。 */
    @Composable
    fun listItemGap(): Dp = scaledDp(listItemGapSp)

    /** 列表标记与正文之间的横向自适应间距。 */
    @Composable
    fun listMarkerGap(): Dp = scaledDp(listMarkerGapSp)

    /** 非首块标题上方的自适应章节间距（上疏）。 */
    @Composable
    fun headingTopPadding(): Dp = scaledDp(headingTopSp)

    /** 标题下方的自适应吸附间距（下密）。 */
    @Composable
    fun headingBottomPadding(): Dp = scaledDp(headingBottomSp)

    /**
     * Markdown 相邻顶层块之间的上下文感知黄金间距：
     * - 标题 → 下文：[headingBottomPadding]（下密，标题紧扣其统领段落）；
     * - 上文 → 标题：[headingTopPadding]（上疏，章节清晰分段）；
     * - 正文段落 ↔ 正文段落：[paragraphGap]（0.60em 连贯阅读节奏）；
     * - 其余结构块（代码/表格/列表/引用/分割线）：[blockGap]（0.73em 结构呼吸感）。
     */
    @Composable
    fun interBlockGap(previous: MarkdownBlock, current: MarkdownBlock): Dp = when {
        previous is MarkdownBlock.Heading -> headingBottomPadding()
        current is MarkdownBlock.Heading -> headingTopPadding()
        previous is MarkdownBlock.Paragraph && current is MarkdownBlock.Paragraph -> paragraphGap()
        else -> blockGap()
    }

    /** 正文颜色：用户选了自定义颜色就用它，否则跟随主题 `onSurface`。 */
    @Composable
    fun bodyColor(): Color =
        LocalMcaChatTextAppearance.current.textColorArgb?.let { Color(it) }
            ?: MaterialTheme.colorScheme.onSurface

    /** 正文（段落、列表项、富文本块文本共用同一档）。 */
    @Composable
    fun body(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = scaled(bodyFontSize),
        lineHeight = scaled(bodyLineHeight),
        letterSpacing = bodyLetterSpacing
    )

    /** 用户消息正文：16sp/24sp，同样跟随用户倍数。 */
    @Composable
    fun userBody(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = scaled(userBodyFontSize),
        lineHeight = scaled(userBodyLineHeight),
        letterSpacing = bodyLetterSpacing
    )

    /** 引用块：与正文同字号同行高，层级交给颜色与左侧竖线。 */
    @Composable
    fun quote(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = scaled(quoteFontSize),
        lineHeight = scaled(quoteLineHeight),
        letterSpacing = bodyLetterSpacing
    )

    /** 深度思考 / 推理折叠面板正文，同样随用户字号倍数等比缩放。 */
    @Composable
    fun reasoning(): TextStyle = MaterialTheme.typography.bodySmall.copy(
        fontSize = scaled(reasoningFontSize),
        lineHeight = scaled(reasoningLineHeight),
        letterSpacing = bodyLetterSpacing
    )

    /** 表格单元格（Markdown 表格与富文本表格共用）。 */
    @Composable
    fun tableCell(): TextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = scaled(tableFontSize),
        lineHeight = scaled(tableLineHeight),
        letterSpacing = bodyLetterSpacing
    )

    /** 代码块正文。 */
    @Composable
    fun code(): TextStyle = MaterialTheme.typography.bodySmall.copy(
        fontSize = scaled(codeFontSize),
        lineHeight = scaled(codeLineHeight),
        letterSpacing = bodyLetterSpacing
    )

    /** 标题；`level <= 2` 用大一档。 */
    @Composable
    fun heading(level: Int): TextStyle =
        if (level <= 2) {
            MaterialTheme.typography.titleMedium.copy(
                fontSize = scaled(headingFontSizeLarge),
                lineHeight = scaled(headingLineHeightLarge),
                letterSpacing = bodyLetterSpacing,
                fontWeight = FontWeight.Bold
            )
        } else {
            MaterialTheme.typography.titleSmall.copy(
                fontSize = scaled(headingFontSizeSmall),
                lineHeight = scaled(headingLineHeightSmall),
                letterSpacing = bodyLetterSpacing,
                fontWeight = FontWeight.SemiBold
            )
        }

    /** 富文本小节标题：字号与正文同级但加重。 */
    @Composable
    fun sectionTitle(): TextStyle = MaterialTheme.typography.titleSmall.copy(
        fontSize = scaled(headingFontSizeSmall),
        lineHeight = scaled(headingLineHeightSmall),
        letterSpacing = bodyLetterSpacing,
        fontWeight = FontWeight.Medium
    )
}
