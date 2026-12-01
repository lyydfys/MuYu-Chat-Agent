package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaActionLabels
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Prevents small decorative glyphs from shrinking the actual chat interaction bounds, pins the
 * registered touch-target exceptions (EX-01/02/03), and keeps accessible names on the control that
 * is actually clickable.
 */
class ChatTouchTargetContractTest {
    @Test
    fun `primary chat actions use forty eight dp touch targets`() {
        val status = source("ChatStatusBarHeader.kt")
        assertTrue(status.contains("Modifier.size(48.dp)"))
        assertTrue(status.contains("compactForLargeText"))
        // i18n 把应用菜单的无障碍文案搬进了 res/values：改为钉「属性 → 资源 → 默认中文」这条链，
        // 既要求文案仍是「打开应用菜单」，也要求它确实赋给了 contentDescription。
        assertLabelPropertyResolvesToText("ChatStatusBarHeader.kt", status, "contentDescription", "打开应用菜单")
        assertFalse(status.contains("Modifier.size(38.dp)"))

        // The three small icon actions must share the press-scale + bounded-ripple primitive
        // instead of mixing native IconButton, a bare clickable and a text glyph.
        assertTrue(status.contains("McaIconButton("))
        assertTrue(status.contains("ripple(bounded = true)"))
        assertTrue(status.contains(".mcaPressScale(modelCapsuleInteraction)"))
        assertFalse(status.contains("import androidx.compose.material3.IconButton"))
        assertFalse(status.contains("LocalIndication"))

        val composer = source("ChatComposerScreens.kt")
        assertTrue(composer.contains("RoundedCornerShape(36.dp)"))
        assertTrue(composer.contains(".size(40.dp)"))
        assertTrue(composer.contains("if (!sendFabEnabled) disabled()"))

        // User message actions use McaIconButton's shared 48dp default target; that default is
        // pinned by McaIconButtonContractTest after the call-site migration.
        assertTrue(source("ChatMessageBubbleScreens.kt").contains("McaIconButton("))
        assertTrue(source("ChatAssistantActionViews.kt").contains("McaIconButton("))
        assertTrue(source("ChatHistoryDrawerRows.kt").contains("Modifier.size(48.dp)"))
        // The visual plates need a 32dp content slot inside the independent 48dp target. A
        // default 20dp glyph slot would silently clamp their requested plate size.
        assertEquals(
            3,
            Regex("glyphSize = McaPlateSize\\.Medium")
                .findAll(source("ChatAssistantActionViews.kt")).count()
        )
        assertEquals(
            2,
            Regex("glyphSize = McaPlateSize\\.Medium")
                .findAll(source("ChatMessageBubbleScreens.kt")).count()
        )
    }

    @Test
    fun `visible composer controls keep their previous compact geometry`() {
        val composer = source("ChatComposerScreens.kt")
        assertTrue(composer.contains("if (!sendFabEnabled) disabled()"))
        assertTrue(composer.contains("else -> McaActionLabels.SEND"))
        assertTrue(composer.contains("containerColor = McaPrimaryBlue"))
    }

    /**
     * R08：the three controls that had a bare clickable gain a named, press-shaped interaction
     * without moving their visible geometry. The exact dp values live in
     * `ChatComposerMenuMetricsTest`; this guards the wiring itself.
     */
    @Test
    fun `r08 small controls gain names and press feedback without moving`() {
        // Research capsule: the 16dp glyph keeps its slot and the target is the larger overlay.
        val capsule = source("ChatComposerResearchModeViews.kt")
        assertTrue(capsule.contains("ComposerMenuMetrics.CAPSULE_CLOSE_GLYPH_DP.dp"))
        assertTrue(capsule.contains("ComposerMenuMetrics.CAPSULE_CLOSE_TARGET_DP.dp"))
        // 关闭目标的文案进了 res/values（`%1$s研究模式选择`），共享关闭动词作为首个格式参数注入。
        // 断言仍要求「关闭 + 研究模式选择」这句话，且资源默认文案、占位符与格式参数都没被改写。
        assertFormattedLabelResolvesTo(
            "ChatComposerResearchModeViews.kt",
            capsule,
            "contentDescription",
            "McaActionLabels.CLOSE",
            "研究模式选择"
        )

        // Composer "more": visible 40dp circle unchanged, shared press scale + role + action label.
        val composer = source("ChatComposerScreens.kt")
        assertTrue(composer.contains("ComposerMenuMetrics.COMPOSER_MORE_VISIBLE_DP.dp"))
        assertTrue(composer.contains(".mcaPressScale(moreInteraction"))
        assertTrue(composer.contains("ripple(bounded = true)"))
        assertTrue(composer.contains("onClickLabel = McaActionLabels.OPEN_MORE"))

        // User message actions: the pin carries its state-dependent name on the 48dp button, and
        // the copy confirmation is the same in-place check as the assistant actions (no Toast).
        val bubble = source("ChatMessageBubbleScreens.kt")
        // 固定 / 取消固定两种状态的文案都还在默认资源集里，且确实落在 contentDescription 上。
        assertLabelPropertyResolvesToText(
            "ChatMessageBubbleScreens.kt",
            bubble,
            "contentDescription",
            "取消固定上下文"
        )
        assertLabelPropertyResolvesToText(
            "ChatMessageBubbleScreens.kt",
            bubble,
            "contentDescription",
            "固定到上下文"
        )
        // 复制确认仍是同一个 if 表达式的两个分支：sticky 态「已复制」/ 常态「复制提示词」。
        assertConditionalResolvesToTexts(
            "ChatMessageBubbleScreens.kt",
            bubble,
            "contentDescription =",
            whenTrue = "已复制",
            whenFalse = "复制提示词"
        )
        assertFalse("user copy must not fall back to a Toast", bubble.contains("Toast.makeText"))
    }

    /**
     * Classification of the two unnamed slivers from the menu-open a11y dump
     * (`artifacts/a11y/20261020-122456-38916/ui-dump.xml`): 21x132 at [56,2440][77,2572] and
     * 10x132 at [2059,2600][2069,2732].
     *
     * Both are direct children of the assistant message card `[50,2165][2075,2754]` (the composer
     * is `[44,2832][2092,3128]`), and each owns a child button with full bounds 233x110 / 132x132.
     * The slivers are what remains of the context-source chip and the overflow button when the open
     * composer menu clips the card: Android keeps the partially visible clickable but prunes its
     * label child, so the naming audit reported an unnamed strip.
     *
     * They are not separate controls and no global a11y exclusion was added for them. The fix is to
     * keep the name on the clickable itself, which is what the assistant action row now does.
     * The context-source chip lives in `ChatBubbleMessageBlocks.kt` (owned by another workspace);
     * its visible text already names it when not clipped.
     */
    @Test
    fun `clipped message-action slivers are named buttons not separate controls`() {
        val actions = source("ChatAssistantActionViews.kt")
        // 溢出按钮的名字进了 res/values：仍要求「更多消息操作」这句默认中文，且确实赋给
        // contentDescription（名字留在可点击节点上，不依赖被裁剪掉的 label 子节点）。
        assertLabelPropertyResolvesToText(
            "ChatAssistantActionViews.kt",
            actions,
            "contentDescription",
            "更多消息操作"
        )

        // The left sliver is the context-source TextButton; it is named by its visible text.
        // 资源化后 `Text("上下文来源")` 变成 `Text(contextSourcesLabel)`：反查默认资源集，
        // 要求文案仍是「上下文来源」且确实由 Text 渲染，而不是随便在别处引用一下。
        val blocks = source("ChatBubbleMessageBlocks.kt")
        assertVisibleTextResolvesTo("ChatBubbleMessageBlocks.kt", blocks, "上下文来源")

        // No hard-coded exclusion may hide real controls from accessibility instead of naming them.
        for (file in listOf("ChatAssistantActionViews.kt", "ChatMessageBubbleScreens.kt", "ChatComposerScreens.kt")) {
            val text = source(file)
            assertFalse("$file must not hide controls with invisibleToUser", text.contains("invisibleToUser"))
            assertFalse("$file must not erase controls with clearAndSetSemantics", text.contains("clearAndSetSemantics"))
        }
    }

    /**
     * Renders the names on the button node itself, not only on the icon child. When the label child
     * is pruned (clipped by an open overlay), the clickable node must still be named; the icon is
     * decorative so the name is not announced twice.
     */
    @Test
    fun `assistant message actions own their names on the clickable`() {
        val actions = source("ChatAssistantActionViews.kt")
        // 资源化后按钮名来自 res/values：钉「属性 → 默认中文」这条链，文案仍是「重新生成」。
        assertLabelPropertyResolvesToText(
            "ChatAssistantActionViews.kt",
            actions,
            "contentDescription",
            "重新生成"
        )
        // 复制确认仍是同一个 if 表达式的两个分支：已复制 / 复制回答。
        assertConditionalResolvesToTexts(
            "ChatAssistantActionViews.kt",
            actions,
            "contentDescription =",
            whenTrue = "已复制",
            whenFalse = "复制回答"
        )
        assertLabelPropertyResolvesToText(
            "ChatAssistantActionViews.kt",
            actions,
            "contentDescription",
            "更多消息操作"
        )

        // The same copy action must not be "复制消息" in the row and "复制回答" in the menu.
        // 资源化后「文案不在源码里」不再等于「文案不存在」：负向判据必须同时覆盖默认资源集，
        // 否则把旧说法搬进 res/values 就能绕过「同一个复制动作只有一种说法」。
        assertFalse("the assistant copy action keeps one wording", actions.contains("复制消息"))
        assertNoLabelResolvesTo("ChatAssistantActionViews.kt", actions, "复制消息")
        // 按钮名与菜单行共用同一份资源文案，且仍必须由 Text 渲染出「复制回答」。
        assertVisibleTextResolvesTo("ChatAssistantActionViews.kt", actions, "复制回答")

        // Icons stay decorative: the button carries the name, so an icon description would double
        // announce and the label would vanish again whenever the icon child is pruned.
        // Icon family selection now belongs to McaIcons; retain the same semantic glyph and
        // decorative-child assertion instead of pinning the old direct Material import.
        assertTrue(
            Regex("""McaIcons\.Replay,\s*contentDescription = null""").containsMatchIn(actions)
        )
        assertTrue(
            Regex("""McaIcons\.MoreVert,\s*contentDescription = null""").containsMatchIn(actions)
        )
        assertTrue(
            Regex("""McaIcons\.(?:Check|ContentCopy),\s*contentDescription = null""")
                .containsMatchIn(actions)
        )
    }

    /**
     * EX-01 and EX-02 are registered exceptions, not oversights. Their measured targets stay where
     * the frozen 1x geometry puts them, and no layout-expanding modifier may silently grow them:
     *
     * - EX-01 composer "more" is the visible 40dp circle. A 48dp target (layout expansion) inside
     *   the frozen 40dp composer row would add 8dp to the whole input shell.
     * - EX-02 research-capsule close is 36dp at 1x and follows the measured header; the first mode
     *   pill starts 39dp below the panel top, so a fixed 48dp target would cover the top 9dp of a
     *   neighbouring selectable pill. At 2x the header drives the target past 48dp.
     */
    @Test
    fun `ex-01 and ex-02 stay measured exceptions that cannot silently grow`() {
        assertEquals(40, ComposerMenuMetrics.COMPOSER_MORE_VISIBLE_DP)
        assertTrue(
            "EX-01 is a registered exception; see ComposerMenuMetrics for the frozen-row reason",
            ComposerMenuMetrics.COMPOSER_MORE_VISIBLE_DP < 48
        )
        val composer = source("ChatComposerScreens.kt")
        assertTrue(composer.contains(".size(ComposerMenuMetrics.COMPOSER_MORE_VISIBLE_DP.dp)"))
        assertFalse(
            "a layout-expanding modifier would move the frozen composer row",
            composer.contains("minimumInteractiveComponentSize(")
        )

        assertEquals(36, ComposerMenuMetrics.CAPSULE_CLOSE_TARGET_DP)
        assertTrue(
            "EX-02 is a registered exception; the first pill bounds the target",
            ComposerMenuMetrics.CAPSULE_CLOSE_TARGET_DP < 48
        )
        val firstPillTopDp = ComposerMenuMetrics.CAPSULE_PADDING_DP +
            ComposerMenuMetrics.CAPSULE_HEADER_VERTICAL_PADDING_DP * 2 +
            ComposerMenuMetrics.CAPSULE_CLOSE_GLYPH_DP +
            ComposerMenuMetrics.CAPSULE_ITEM_SPACING_DP
        assertTrue("48dp cannot fit above the first pill", 48 > firstPillTopDp)
        assertEquals(36, researchCloseTargetHeightDp(20))
        assertTrue(
            "at 2x the header target must exceed the 1x baseline",
            researchCloseTargetHeightDp(48) >= 48
        )
        val capsule = source("ChatComposerResearchModeViews.kt")
        assertTrue(capsule.contains(".width(ComposerMenuMetrics.CAPSULE_CLOSE_TARGET_DP.dp)"))
        assertTrue(capsule.contains(".height(closeTargetHeightDp.dp)"))
        assertFalse(capsule.contains("minimumInteractiveComponentSize("))
    }

    /**
     * EX-03 (code-block copy) is registered around a 30dp minimum height that grows with the font
     * scale. The renderer is owned by the markdown workspace; this pins the registered value and
     * its accessible name so a "fix" cannot silently drop either.
     */
    @Test
    fun `ex-03 code copy keeps its registered minimum and name`() {
        val renderer = source("ChatMarkdownBlockRenderers.kt")
        assertTrue(renderer.contains("modifier = Modifier.heightIn(min = 30.dp)"))
        // 无障碍名与可见文案都进了默认资源集：分别钉 contentDescription 的 if 分支对
        // （已复制代码 / 复制代码）和可见 Text(if ...) 的分支对（已复制 / 复制）。
        assertConditionalResolvesToTexts(
            "ChatMarkdownBlockRenderers.kt",
            renderer,
            "contentDescription =",
            whenTrue = "已复制代码",
            whenFalse = "复制代码"
        )
        assertConditionalResolvesToTexts(
            "ChatMarkdownBlockRenderers.kt",
            renderer,
            "Text(",
            whenTrue = "已复制",
            whenFalse = "复制"
        )
    }

    @Test
    fun `primary and header controls expose action labels and disabled state`() {
        val composer = source("ChatComposerScreens.kt")
        assertTrue(composer.contains("ComposerPrimaryAction.Stop -> McaActionLabels.STOP"))
        assertTrue(composer.contains("else -> McaActionLabels.SEND"))
        assertTrue(composer.contains("if (!sendFabEnabled) disabled()"))
        // The transient preflight ring has no glyph name, so the FAB names that state explicitly.
        // 文案在 res/values，断言按「属性 → 资源 → 默认中文」反查 preflight 的无障碍描述。
        assertLabelPropertyResolvesToText("ChatComposerScreens.kt", composer, "contentDescription", "正在检查附件")
        // The visible "more" affordance is a bare clickable, so its action label is explicit.
        assertTrue(composer.contains("onClickLabel = McaActionLabels.OPEN_MORE"))

        val status = source("ChatStatusBarHeader.kt")
        // 头图四个点击动作的 label 都搬进了 res/values：逐个反查属性绑定的默认中文文案。
        assertLabelPropertyResolvesToText("ChatStatusBarHeader.kt", status, "onClickLabel", "切换模型")
        assertLabelPropertyResolvesToText("ChatStatusBarHeader.kt", status, "onClickLabel", "打开历史")
        assertLabelPropertyResolvesToText("ChatStatusBarHeader.kt", status, "onClickLabel", "新建聊天")
        assertLabelPropertyResolvesToText("ChatStatusBarHeader.kt", status, "onClickLabel", "打开应用菜单")

        val capsule = source("ChatComposerResearchModeViews.kt")
        assertFormattedLabelResolvesTo(
            "ChatComposerResearchModeViews.kt",
            capsule,
            "onClickLabel",
            "McaActionLabels.CLOSE",
            "研究模式选择"
        )
        assertTrue(capsule.contains("enabled = acceptsActions"))
    }

    /** One verb per action across chat and the shared design system, not drifting literals. */
    @Test
    fun `shared accessibility vocabulary keeps one verb per action`() {
        assertEquals("关闭", McaActionLabels.CLOSE)
        assertEquals("取消", McaActionLabels.CANCEL)
        assertEquals("重试", McaActionLabels.RETRY)
        assertEquals("复制", McaActionLabels.COPY)
        assertEquals("重新生成", McaActionLabels.REGENERATE)
        assertEquals("发送", McaActionLabels.SEND)
        assertEquals("停止", McaActionLabels.STOP)
        assertEquals("打开更多操作", McaActionLabels.OPEN_MORE)

        // The controlled surfaces consume the shared verbs instead of re-typing them.
        assertTrue(source("ChatComposerScreens.kt").contains("import com.muyuchat.core.designsystem.McaActionLabels"))
        // 资源化后「消费共享动词」表现为：受控表面的默认资源文案仍等于该共享常量的取值，
        // 而不是在源码里重新敲一遍中文。
        assertLabelPropertyResolvesToText(
            "ChatAssistantActionViews.kt",
            source("ChatAssistantActionViews.kt"),
            "contentDescription",
            McaActionLabels.REGENERATE
        )
        // 用户消息复制的确认文案仍是一对分支：已复制 / 复制提示词。
        assertConditionalResolvesToTexts(
            "ChatMessageBubbleScreens.kt",
            source("ChatMessageBubbleScreens.kt"),
            "contentDescription =",
            whenTrue = "已复制",
            whenFalse = "复制提示词"
        )
        assertTrue(source("ChatStatusBarHeader.kt").contains("McaIconButton("))
    }

    // ---------------------------------------------------------------------------------------------
    // i18n 反查：界面文案已从 Kotlin 字面量搬进 res/values，源码只保留 R.string 引用。
    //
    // 原断言钉的是源码里的中文字面量。改造后改为「按默认中文反查资源名，再断言源码引用了它」，
    // 并且进一步要求该资源确实被赋给断言关心的属性（contentDescription / onClickLabel）或确实由
    // Text 渲染。这样文案是否仍是那句中文、以及引用是否还在，两个条件都必须成立，比只钉字面量更强。
    // ---------------------------------------------------------------------------------------------

    private val directStringResource =
        Regex("^stringResource\\(\\s*R\\.string\\.([A-Za-z0-9_]+)\\s*\\)$")
    private val identifierExpression = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

    /**
     * 属性右侧 / `Text(...)` 参数里的一个「标签原子」：字符串字面量、`stringResource` 直调或标识符。
     *
     * 全部用非捕获组，保证外层组合正则的分组编号稳定（分组 1 永远是整个表达式 / 第一个分支）。
     */
    private val labelAtom =
        "(?:stringResource\\(\\s*R\\.string\\.[A-Za-z0-9_]+\\s*\\)" +
            "|\"(?:[^\"\\\\]|\\\\.)*\"" +
            "|[A-Za-z_][A-Za-z0-9_]*)"

    /** `if (copied) <原子> else <原子>`：状态相关的一对文案（已复制 / 未复制）。分组 1/2 是两个分支。 */
    private val conditionalLabelExpression =
        Regex("^if\\s*\\([^)]*\\)\\s*($labelAtom)\\s*else\\s*($labelAtom)$")

    /**
     * 默认（简体中文）资源集：资源名 → 字符串值。
     *
     * 只看 `res/values`（默认资源集），因为 `values-en` 是译文，不能用来判断中文文案是否还在。
     * 同一句中文可能在不同页面各有一份资源（前缀各不相同），所以反查结果是候选集合，
     * 引用其中任意一份即满足断言。
     */
    private val defaultStrings: Map<String, String> by lazy {
        val stringTag = Regex(
            "<string\\s+name=\"([^\"]+)\"[^>]*>(.*?)</string>",
            RegexOption.DOT_MATCHES_ALL
        )
        val xmlComment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
        resValuesDir().listFiles { file -> file.isFile && file.extension == "xml" }
            .orEmpty()
            .sortedBy { it.name }
            .flatMap { file ->
                // 去掉 XML 注释，避免匹配到被注释掉的旧条目而放宽断言。
                val xml = xmlComment.replace(file.readText(Charsets.UTF_8), "")
                stringTag.findAll(xml).mapNotNull { match ->
                    val value = androidStringValue(match.groupValues[2])
                    if (value.isEmpty()) null else match.groupValues[1] to value
                }
            }
            .toMap()
    }

    /** 返回默认文案恰好等于 [text] 的全部资源名；空集合说明文案被删或被改写，属于契约破坏。 */
    private fun resourceNamesWithText(text: String): Set<String> =
        defaultStrings.filterValues { value -> value == text }.keys

    /**
     * 断言 [source] 里至少有一个 `[property] = <标签>` 最终解析成「默认文案恰好是 [text]」的资源。
     *
     * 资源化后 `contentDescription = "打开应用菜单"` 变成
     * `contentDescription = openAppMenuLabel` + `val openAppMenuLabel = stringResource(R.string.xxx)`。
     * 这里同时钉住三件事：该属性确实被赋值、值来自本模块默认资源集、资源的默认中文仍是那句文案。
     * 文案被删/被改写，或属性上的标签被摘掉，都会失败。
     *
     * `if (cond) A else B` 形式的属性两个分支都会被解析，因此同一个属性上的两条状态文案可以分别
     * 断言；需要钉「两条文案必须落在同一个 if 里」时用 [assertConditionalResolvesToTexts]。
     */
    private fun assertLabelPropertyResolvesToText(
        fileName: String,
        source: String,
        property: String,
        text: String
    ) {
        val candidates = resourceNamesWithText(text)
        assertTrue(
            "\"$text\" must stay a default res/values string; deleting or rewording it is a contract break",
            candidates.isNotEmpty()
        )
        val resolved = labelExpressions(source, property)
            .flatMap { expression -> resolveLabelTexts(source, expression) }
            .toSet()
        assertTrue(
            "$fileName: no `$property = ...` resolves to the res/values entry for \"$text\"" +
                " (resolved labels: $resolved, candidate resources: $candidates)",
            text in resolved
        )
    }

    /**
     * 断言 [source] 里存在 `[anchor] if (...) A else B`，且两个分支分别解析成 [whenTrue] / [whenFalse]。
     *
     * 原文案是 `contentDescription = if (copied) "已复制" else "复制提示词"`；资源化后两个分支变成
     * 资源引用。这里仍要求同一个 if 表达式同时满足两条文案，所以判据没有变松：分支顺序、条件表达式
     * 和「两条文案落在同一个锚点上」都还在，只是取值来源从字面量换成了默认资源集。
     *
     * @param anchor 锚点原文，例如 `contentDescription =` 或 `Text(`。
     */
    private fun assertConditionalResolvesToTexts(
        fileName: String,
        source: String,
        anchor: String,
        whenTrue: String,
        whenFalse: String
    ) {
        val trueCandidates = resourceNamesWithText(whenTrue)
        val falseCandidates = resourceNamesWithText(whenFalse)
        assertTrue(
            "$fileName: \"$whenTrue\" / \"$whenFalse\" must stay default res/values strings;" +
                " deleting or rewording them is a contract break",
            trueCandidates.isNotEmpty() && falseCandidates.isNotEmpty()
        )
        val pairs = conditionalLabelPairs(source, anchor)
        assertTrue(
            "$fileName: no `$anchor if (...) ... else ...` resolves to" +
                " (\"$whenTrue\", \"$whenFalse\") (resolved pairs: $pairs," +
                " candidate resources: $trueCandidates / $falseCandidates)",
            pairs.any { pair -> pair.first == whenTrue && pair.second == whenFalse }
        )
    }

    /** 取 [source] 里全部 `<anchor> if (cond) A else B` 的分支文案对（无法静态求值的一项为 null）。 */
    private fun conditionalLabelPairs(source: String, anchor: String): List<Pair<String?, String?>> =
        Regex(
            "${Regex.escape(anchor)}\\s*if\\s*\\([^)]*\\)\\s*" +
                "($labelAtom)\\s*else\\s*($labelAtom)"
        ).findAll(source)
            .map { match ->
                resolveLabelText(source, match.groupValues[1]) to
                    resolveLabelText(source, match.groupValues[2])
            }
            .toList()

    /**
     * 断言 [source] 里至少有一个 `Text(<标签>...)` 最终渲染「默认文案恰好是 [text]」的资源。
     *
     * 资源化后 `Text("上下文来源")` 变成 `Text(contextSourcesLabel)`；除了文案仍是那句中文，
     * 这里还要求它确实作为可见文本被渲染，而不是随便在别处引用一下。
     */
    private fun assertVisibleTextResolvesTo(fileName: String, source: String, text: String) {
        val candidates = resourceNamesWithText(text)
        assertTrue(
            "\"$text\" must stay a default res/values string; deleting or rewording it is a contract break",
            candidates.isNotEmpty()
        )
        val rendered = Regex(
            "\\bText\\(\\s*($labelAtom)"
        ).findAll(source)
            .map { match -> match.groupValues[1] }
            .flatMap { expression -> resolveLabelTexts(source, expression) }
            .toSet()
        assertTrue(
            "$fileName: no `Text(...)` renders the res/values entry for \"$text\"" +
                " (rendered labels: $rendered, candidate resources: $candidates)",
            text in rendered
        )
    }

    /**
     * 断言 [source] 里至少有一个 `[property] = <标签>` 渲染出「[formatArg] + [suffix]」这句文案。
     *
     * 关闭选区这类标签原来是 `contentDescription = "${McaActionLabels.CLOSE}研究模式选择"`；资源化后
     * 变成 `val closeSelectorLabel = stringResource(R.string.xxx, McaActionLabels.CLOSE)`，资源的默认
     * 文案是 `%1$s研究模式选择`。这里同时钉住三件事，任一件缺失都会失败：
     *
     * 1. 默认资源集里仍有 `%1$s<suffix>` 这条文案（占位符本身也在判据里，不能悄悄删掉）；
     * 2. 该属性确实被赋值（值可以是同一文件里的 val 标识符）；
     * 3. 被赋值的 val 仍把 [formatArg] 作为第一个格式参数传进去，并且绑定的正是上一条资源。
     *
     * 因此比起「源码里出现过这句字面量」，判据是等价或更强：文案、占位符、格式参数与赋值关系都要成立。
     */
    private fun assertFormattedLabelResolvesTo(
        fileName: String,
        source: String,
        property: String,
        formatArg: String,
        suffix: String
    ) {
        val expected = "%1\$s$suffix"
        val candidates = resourceNamesWithText(expected)
        assertTrue(
            "$fileName: \"$expected\" must stay a default res/values string;" +
                " deleting or rewording it is a contract break",
            candidates.isNotEmpty()
        )
        val bound = labelExpressions(source, property)
            .filter { expression -> identifierExpression.matches(expression) }
            .flatMap { identifier ->
                formatArgumentBinding(source, identifier, formatArg)
                    .filter { resource -> resource in candidates }
                    .map { resource -> "$identifier -> $resource" }
            }
        assertTrue(
            "$fileName: no `$property = ...` resolves to `%1\$s` + $formatArg" +
                " + \"$suffix\" (bound: $bound, candidate resources: $candidates)",
            bound.isNotEmpty()
        )
    }

    /**
     * `val <name> = stringResource(R.string.N, <formatArg>...)` 绑定的资源名列表。
     *
     * 只保留确实把 [formatArg] 作为格式参数传进来的调用，避免「随便引用一份资源」就算通过。
     */
    private fun formatArgumentBinding(
        source: String,
        name: String,
        formatArg: String
    ): List<String> = Regex(
        "\\bval\\s+${Regex.escape(name)}\\s*(?::\\s*String\\s*)?=\\s*" +
            "stringResource\\(\\s*R\\.string\\.([A-Za-z0-9_]+)\\s*(?:,\\s*([^)]*))?\\)"
    ).findAll(source)
        .filter { match -> match.groupValues[2].contains(formatArg) }
        .map { match -> match.groupValues[1] }
        .toList()

    /**
     * 断言 [source] 里没有任何标签（`Text(...)`、`contentDescription` / `onClickLabel`）解析成 [text]。
     *
     * 与 [assertVisibleTextResolvesTo] 配对：那个证明「想说的文案还在」，这个证明「不该出现的
     * 旧说法没有从资源里复活」。两者都查默认资源集，负向判据才不会因为文案进 res/values 而失效。
     */
    private fun assertNoLabelResolvesTo(fileName: String, source: String, text: String) {
        val rendered = Regex("\\bText\\(\\s*($labelAtom)")
            .findAll(source)
            .map { match -> match.groupValues[1] }
            .flatMap { expression -> resolveLabelTexts(source, expression) }
            .toSet()
        val labelled = listOf("contentDescription", "onClickLabel")
            .flatMap { property -> labelExpressions(source, property) }
            .flatMap { expression -> resolveLabelTexts(source, expression) }
            .toSet()
        assertTrue(
            "$fileName must not render or name any control \"$text\"" +
                " (rendered labels: $rendered, property labels: $labelled)",
            text !in rendered && text !in labelled
        )
    }

    /**
     * 取 [property] 的全部 `<property> = <标签>` 右侧表达式：字面量、stringResource 直调、val 标识符，
     * 以及 `if (...) A else B` 这类状态文案对（整体返回，交给 [resolveLabelTexts] 拆分支）。
     */
    private fun labelExpressions(source: String, property: String): List<String> = Regex(
        "\\b${Regex.escape(property)}\\s*=\\s*" +
            "(if\\s*\\([^)]*\\)\\s*$labelAtom\\s*else\\s*$labelAtom|$labelAtom)"
    ).findAll(source).map { match -> match.groupValues[1] }.toList()

    /**
     * 把一个标签表达式还原成它最终呈现的默认中文文案。
     *
     * - `if (cond) A else B` 两个分支都解析（已复制 / 未复制这类状态文案各占一条）；
     * - `stringResource(R.string.x)` 直接取 `x` 的默认文案；
     * - 字符串字面量直接取值，带 `${...}` 插值的丢弃（内容无法静态求值）；
     * - 标识符按同文件里的 `val x = stringResource(R.string.y)` 反解到 `y`。
     * 其余形态（`null`、`when (...)`）返回空列表，由调用方跳过。
     */
    private fun resolveLabelTexts(source: String, expression: String): List<String> {
        conditionalLabelExpression.find(expression)?.let { match ->
            return listOfNotNull(
                resolveLabelText(source, match.groupValues[1]),
                resolveLabelText(source, match.groupValues[2])
            )
        }
        return listOfNotNull(resolveLabelText(source, expression))
    }

    /**
     * 把一个标签原子还原成它最终呈现的默认中文文案。
     *
     * - `stringResource(R.string.x)` 直接取 `x` 的默认文案；
     * - 字符串字面量直接取值，带 `${...}` 插值的返回 null（内容无法静态求值）；
     * - 标识符按同文件里的 `val x = stringResource(R.string.y)` 反解到 `y`。
     * 其余形态（`null`、带格式参数的调用、`when (...)`）返回 null，由调用方跳过。
     */
    private fun resolveLabelText(source: String, expression: String): String? {
        directStringResource.find(expression)?.let { match ->
            return defaultStrings[match.groupValues[1]]
        }
        if (expression.startsWith("\"")) {
            val body = expression.removeSurrounding("\"")
            return if (body.contains("\${")) null else body
        }
        if (!identifierExpression.matches(expression)) return null
        val resource = Regex(
            "\\bval\\s+${Regex.escape(expression)}\\s*(?::\\s*String\\s*)?=\\s*" +
                "stringResource\\(\\s*R\\.string\\.([A-Za-z0-9_]+)\\s*\\)"
        ).find(source)?.groupValues?.get(1) ?: return null
        return defaultStrings[resource]
    }

    /** `<string>` 标签内容还原成运行时字符串：去 CDATA 包裹、去首尾空白、还原常见 XML 实体。 */
    private fun androidStringValue(raw: String): String {
        val body = raw.trim()
        val text = if (body.startsWith("<![CDATA[") && body.endsWith("]]>")) {
            body.removePrefix("<![CDATA[").removeSuffix("]]>").trim()
        } else {
            body
        }
        return text
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
    }

    private fun source(name: String): String = sourceFile(name).readText(Charsets.UTF_8)

    private fun sourceFile(name: String): File {
        val candidates = listOf(
            File("src/main/java/com/muyuchat/feature/chat/$name"),
            File("feature/chat/src/main/java/com/muyuchat/feature/chat/$name")
        )
        candidates.firstOrNull { it.isFile }?.let { return it }
        // 兜底：Gradle 以模块目录为工作目录，IDE 可能以仓库根或更深处，逐级向上找。
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            val candidate = File(
                directory,
                "feature/chat/src/main/java/com/muyuchat/feature/chat/$name"
            )
            if (candidate.isFile) return candidate
            directory = directory.parentFile
        }
        error("Unable to locate $name")
    }

    /**
     * 本模块的默认资源目录。与 [sourceFile] 一样从已定位到的源码文件逐级向上找第一个含
     * `src/main/res/values` 的目录，因此 Gradle 与 IDE 两种工作目录都能工作。
     */
    private fun resValuesDir(): File {
        var directory: File? = sourceFile("ChatStatusBarHeader.kt").absoluteFile.parentFile
        while (directory != null) {
            val values = File(directory, "src/main/res/values")
            if (values.isDirectory) return values
            directory = directory.parentFile
        }
        error("cannot locate feature:chat src/main/res/values from ${File(".").absolutePath}")
    }
}
