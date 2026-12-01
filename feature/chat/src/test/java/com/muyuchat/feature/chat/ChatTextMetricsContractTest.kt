package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 聊天正文排版的**单一来源**契约。
 *
 * ## 防的是什么回归
 *
 * 助手回复会在两个渲染器之间切换：生成中固定走 Markdown 块
 * (`ChatMarkdownBlockRenderers`)，生成结束且命中富文本块时改走 `RichBlockView`
 * (`ChatBubbleMessageBlocks.richBlocksActive` 在 `isGenerating` 时强制关闭)。
 *
 * 修复前两者的正文度量不一致——Markdown 路径 15sp/22sp，富文本路径裸用
 * `MaterialTheme.typography.bodyMedium`，而 `McaTheme` 没有自建 `Typography`（只传
 * `colorScheme`），所以拿到的是 Material3 默认 14sp/20sp。用户看到的是：生成过程中字号行距
 * 正常，生成结束那一帧整段文字缩小并收紧。
 *
 * 该缺陷的形态是"某个文件里写死了一套数字"，所以只能用源码锚点回归（Compose 的排版结果无法在
 * 纯 JVM 断言）。这里同时钉三件事：
 *
 * 1. 度量只存在于 `ChatTextMetrics`，数值是约定的那一组；
 * 2. 两个渲染器的正文都从 `ChatTextMetrics` 取，不再出现裸 `MaterialTheme.typography.bodyMedium`；
 * 3. 块间距也走同一个常量，避免"字号一致但段距不一致"的残余跳变。
 */
class ChatTextMetricsContractTest {

    @Test
    fun `chat body metrics are the calibrated values`() {
        val metrics = source("ChatTextMetrics.kt")
        // 正文 15sp/22sp ≈ 1.47×：中文正文的稳定点（1.27× 过挤、1.53× 像段间空行）。
        assertTrue(metrics.contains("val bodyFontSize = 15.sp"))
        assertTrue(metrics.contains("val bodyLineHeight = 22.sp"))
        // 中文字距归零：M3 默认 0.25sp 会让两个渲染器一个带默认值一个不带。
        assertTrue(metrics.contains("val bodyLetterSpacing = 0.sp"))
        // 黄金比例 em/sp 基准：纯段落 0.60em (9sp)、结构块 0.73em (11sp)、列表项 0.40em (6sp)、
        // 标题上疏 0.93em (14sp) / 下密 0.33em (5sp)，并经唯一 scaledDp(baseSp) 随字号联动。
        assertTrue(metrics.contains("val paragraphGapSp = 9.sp"))
        assertTrue(metrics.contains("val blockGapSp = 11.sp"))
        assertTrue(metrics.contains("val listItemGapSp = 6.sp"))
        assertTrue(metrics.contains("val listMarkerGapSp = 9.sp"))
        assertTrue(metrics.contains("val headingTopSp = 14.sp"))
        assertTrue(metrics.contains("val headingBottomSp = 5.sp"))
        assertTrue(metrics.contains("fun scaledDp(baseSp: TextUnit): Dp"))
        assertTrue(metrics.contains("fun interBlockGap(previous: MarkdownBlock, current: MarkdownBlock): Dp"))
        assertEquals(22f / 15f, ChatTextMetrics.BODY_LINE_HEIGHT_RATIO, 0.0001f)
        assertEquals(9f / 15f, ChatTextMetrics.PARAGRAPH_GAP_EM_RATIO, 0.0001f)
    }

    @Test
    fun `markdown renderer takes every text style from the shared metrics`() {
        val renderer = source("ChatMarkdownBlockRenderers.kt")
        assertTrue(renderer.contains("ChatTextMetrics.body()"))
        assertTrue(renderer.contains("ChatTextMetrics.heading(level)"))
        assertTrue(renderer.contains("ChatTextMetrics.quote()"))
        assertTrue(renderer.contains("ChatTextMetrics.code()"))
        assertTrue(renderer.contains("ChatTextMetrics.tableCell()"))
        assertTrue(renderer.contains("ChatTextMetrics.interBlockGap(blocks[index - 1], block)"))
        assertTrue(renderer.contains("ChatTextMetrics.listItemGap()"))
        assertTrue(renderer.contains("ChatTextMetrics.listMarkerGap()"))
        // 推理折叠面板正文也必须走统一缩放入口。
        assertTrue(source("ChatReasoningPerformanceScreens.kt").contains("ChatTextMetrics.reasoning()"))
        // 正文与列表项都不许再出现写死的 15sp/22sp 组合。
        assertFalse(renderer.contains("fontSize = 15.sp, lineHeight = 22.sp"))
        assertFalse(renderer.contains("fontSize = 15.sp,"))
    }

    @Test
    fun `rich block renderer shares the markdown body metrics`() {
        val view = source("RichBlockView.kt")
        assertTrue(view.contains("style = ChatTextMetrics.body()"))
        assertTrue(view.contains("style = ChatTextMetrics.tableCell()"))
        assertTrue(view.contains("style = ChatTextMetrics.sectionTitle()"))
        assertTrue(view.contains("Arrangement.spacedBy(ChatTextMetrics.blockGap())"))
        // 回归点：裸 bodyMedium 就是当年 14sp/20sp 的来源。
        assertFalse(
            "RichBlockView 不得再裸用 MaterialTheme.typography.bodyMedium（M3 默认 14sp/20sp）",
            view.contains("MaterialTheme.typography.bodyMedium")
        )
        assertFalse(view.contains("Arrangement.spacedBy(8.dp)"))
    }

    @Test
    fun `character card text blocks use the same block gap`() {
        val renderers = source("ChatMessageTextRenderers.kt")
        assertTrue(renderers.contains("Arrangement.spacedBy(ChatTextMetrics.blockGap())"))
    }

    /** 空白不敏感的源码断言：本项目多处按字面量锚定，避免受换行/缩进差异影响。 */
    private fun source(name: String): String {
        val candidates = listOf(
            File("src/main/java/com/muyuchat/feature/chat/$name"),
            File("feature/chat/src/main/java/com/muyuchat/feature/chat/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
        checkNotNull(file) { "source not found: $name (cwd=${File(".").canonicalPath})" }
        return file.readText()
    }

    /**
     * 用户可调字号必须**只有一条乘法路径**。
     *
     * 防的回归：有人为了"让某个块单独大一点"在渲染器里再乘一次倍数，于是正文放大 1.2 倍、
     * 表格放大 1.44 倍，行高还各算各的。倍数只在 [ChatTextMetrics] 的 `scaled()` 里乘一次，
     * 所有档位共用。
     */
    @Test
    fun `the user scale is applied in exactly one place`() {
        val metrics = source("ChatTextMetrics.kt")
        assertTrue(
            "字号倍数必须来自外观偏好，否则用户在外观页调完没有效果",
            metrics.contains("LocalMcaChatTextAppearance.current.normalizedScale")
        )
        assertTrue(
            "换算必须集中在一个 scaled() 里",
            metrics.contains("fun scaled(size: TextUnit)")
        )
        // 渲染器自己不许再读倍数：读一次就会乘第二次。
        listOf("ChatMarkdownBlockRenderers.kt", "RichBlockView.kt", "ChatMessageBubbleScreens.kt")
            .forEach { file ->
                assertFalse(
                    "$file 不应直接读取字号倍数，应由 ChatTextMetrics 统一换算",
                    source(file).contains("LocalMcaChatTextAppearance.current.normalizedScale")
                )
            }
    }

    /**
     * 自定义正文颜色只能落在**正文语义**上。
     *
     * 代码块、表格、链接、引用各有自己的可读配色；把用户颜色套上去会让代码变成一片同色。
     * 所以正文取 `bodyColor()`，而引用仍是 `onSurfaceVariant`。
     */
    @Test
    fun `custom body colour is scoped to body text`() {
        val metrics = source("ChatTextMetrics.kt")
        assertTrue(metrics.contains("fun bodyColor(): Color"))
        assertTrue(
            "未设置颜色时必须回落到主题 onSurface，否则默认用户会看到黑字或透明字",
            metrics.contains("?: MaterialTheme.colorScheme.onSurface")
        )
        assertTrue(source("ChatMarkdownBlockRenderers.kt").contains("ChatTextMetrics.bodyColor()"))
        assertTrue(source("RichBlockView.kt").contains("ChatTextMetrics.bodyColor()"))
        // 引用块保持自己的语义色。
        assertTrue(source("ChatMarkdownBlockRenderers.kt").contains("onSurfaceVariant"))
    }

    /** 用户消息正文也必须走同一套度量，否则调字号只影响助手回复。 */
    @Test
    fun `the user bubble body takes its metrics from the shared source`() {
        val bubble = source("ChatMessageBubbleScreens.kt")
        assertTrue(bubble.contains("ChatTextMetrics.userBody()"))
        assertFalse(
            "用户气泡不许再写死 16sp/24sp",
            bubble.contains("fontSize = 16.sp, lineHeight = 24.sp")
        )
    }

}