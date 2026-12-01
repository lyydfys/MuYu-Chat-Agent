package com.muyuchat.feature.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the feedback/motion pass: the reasoning panel animates size and rotates one arrow, the
 * error details can be copied, and menu/background rows share the press feedback.
 */
class ChatFeedbackMotionContractTest {

    @Test
    fun `reasoning panel animates growth and rotates a single arrow`() {
        val reasoning = source("feature/chat/src/main/java/com/muyuchat/feature/chat/ChatReasoningPerformanceScreens.kt")
        assertTrue(reasoning.contains("animateContentSize(animationSpec = McaMotion.sizeChangePx)"))
        assertTrue(reasoning.contains("rotationZ = arrowRotation.value"))
        assertFalse(reasoning.contains("Icons.Rounded.KeyboardArrowUp"))
    }

    @Test
    fun `error details can be copied with the shared clipboard path`() {
        val guidance = source("feature/chat/src/main/java/com/muyuchat/feature/chat/UserGuidance.kt")
        assertReferencesDefaultText(
            source = guidance,
            expectedText = "复制详情",
            label = "the copy-details action",
            fileName = "strings_chat_user_guidance.xml"
        )
        assertTrue(guidance.contains("ClipEntry(ClipData.newPlainText(\"MCA\", message))"))
        assertPassesToCall(
            source = guidance,
            call = "detailsFeedback.post",
            expectedText = "已复制详情",
            label = "the copied-details toast",
            fileName = "strings_chat_user_guidance.xml"
        )
        assertTrue(guidance.contains("McaFeedbackPopup(detailsFeedback)"))
    }

    @Test
    fun `search disclosure is keyed by stable message rather than progress`() {
        val search = source("feature/chat/src/main/java/com/muyuchat/feature/chat/ChatWebSearchMessageViews.kt")
        assertTrue(search.contains("messageIdentity = ChatMessageIdentity(sessionId, messageId)"))
        assertTrue(search.contains("rememberSaveable(messageIdentity)"))
        assertFalse(search.contains("rememberSaveable(trace.query"))
    }

    @Test
    fun `streaming animation preserves annotated text and reads time only when drawing`() {
        val blocks = source("feature/chat/src/main/java/com/muyuchat/feature/chat/ChatMarkdownBlockRenderers.kt")
        val fade = source("feature/chat/src/main/java/com/muyuchat/feature/chat/ChatStreamingTail.kt")
        assertTrue(blocks.contains("text = inlineText"))
        assertTrue(blocks.contains("onTextLayout = { layout.value = it }"))
        assertTrue(blocks.contains(".streamingTailFade("))
        assertTrue(fade.contains("return drawWithCache"))
        assertTrue(fade.contains("if (!streaming) return this"))
        assertTrue(fade.contains("MotionDurationScale"))
        assertTrue(fade.contains("canvas.saveLayer(path.getBounds(), paint)"))
        assertFalse(fade.contains("addStyle("))
        assertFalse(fade.contains("rememberInfiniteTransition"))
    }

    @Test
    fun `image generation parameter feedback belongs to its modal`() {
        val preview = source("feature/chat/src/main/java/com/muyuchat/feature/chat/ImageAssetPreviewOverlay.kt")
        val details = preview.substringAfter("if (showGenerationDetails) {")
            .substringBefore("if (showParameterReuse)")
        assertTrue(details.contains("rememberMcaFeedbackState()"))
        assertTrue(details.contains("McaFeedbackPopup(detailsFeedback)"))
        assertPassesToCall(
            source = details,
            call = "detailsFeedback.post",
            expectedText = "生成参数已复制",
            label = "the generation-parameters toast",
            fileName = "strings_chat_image_asset_preview_overlay.xml"
        )
        assertPassesToCall(
            source = details,
            call = "detailsFeedback.post",
            expectedText = "Base64 参数已复制",
            label = "the Base64 toast",
            fileName = "strings_chat_image_asset_preview_overlay.xml"
        )
        assertFalse(details.contains("notify("))
    }

    @Test
    fun `only a refused tag suggestion triggers the rejection haptic`() {
        val assist = source("feature/chat/src/main/java/com/muyuchat/feature/chat/ImagePromptTagAssistPanel.kt")
        val rejection = assist.substringAfter("if (!session.activateSuggestion(suggestion)) {")
            .substringBefore("onEdit(TextFieldValue(edit.text")
        assertTrue(rejection.contains("haptics.reject()"))
        assertEquals(1, Regex("haptics\\.reject\\(\\)").findAll(assist).count())
    }

    @Test
    fun `menu rows and background rows share press feedback`() {
        val menu = source("feature/chat/src/main/java/com/muyuchat/feature/chat/AppMenuCards.kt")
        assertTrue(menu.contains("mcaPressScale("))
        assertTrue(menu.contains("CompositionLocalProvider("))

        // A2 moved the background settings page to :core:designsystem, so the shared icon button it
        // uses is asserted on the moved file; the rows that stayed in the chat module keep the press
        // feedback assertions here.
        val background = source("feature/chat/src/main/java/com/muyuchat/feature/chat/ChatBackgroundScreens.kt")
        assertTrue(background.contains("mcaPressScale("))

        val settingsPage =
            source("core/designsystem/src/main/java/com/muyuchat/core/designsystem/appearance/McaChatBackgroundSettingsPage.kt")
        assertTrue(settingsPage.contains("McaIconButton("))
    }

    @Test
    fun `image previews use the three-state loader and reset on retry`() {
        val loader = source("feature/chat/src/main/java/com/muyuchat/feature/chat/ImageAssetIoSupport.kt")
        assertTrue(loader.contains("value = ChatImageLoadState.Loading"))

        val composer = source("feature/chat/src/main/java/com/muyuchat/feature/chat/ChatComposerScreens.kt")
        // 资源化后输入框的无障碍名不再是源码里的中文，改为从资源侧反查：
        // 默认文案必须仍是「消息输入框」，并且它确实绑在这个输入框的 contentDescription 上。
        assertUsedAsContentDescription(
            source = composer,
            expectedText = "消息输入框",
            label = "the composer input name"
        )
        assertFalse(
            "the composer input name must not be re-inlined as a raw literal",
            composer.contains("contentDescription = \"消息输入框\"")
        )

        val views = source("feature/chat/src/main/java/com/muyuchat/feature/chat/ChatGeneratedImageViews.kt")
        assertTrue(views.contains("rememberChatImageLoadState("))
        assertTrue(views.contains("ChatImageLoadState.Failed"))
        assertTrue(views.contains("imageRetryEpoch++"))
    }

    private fun source(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found")
    }

    /** 一条默认（中文）字符串资源：资源名、文案、所在文件名。 */
    private data class DefaultString(val name: String, val text: String, val file: String)

    /** feature:chat 模块 `res/values` 下的全部默认字符串资源。 */
    private val chatDefaultStrings: List<DefaultString> by lazy {
        val valuesDir = File(projectRoot(), "feature/chat/src/main/res/values")
        check(valuesDir.isDirectory) { "cannot locate chat default values dir: $valuesDir" }
        val entry = Regex("""<string\b[^>]*\bname="([^"]+)"[^>]*>([^<]*)</string>""")
        valuesDir.listFiles { file -> file.isFile && file.extension == "xml" }
            .orEmpty()
            .sortedBy(File::getName)
            .flatMap { file ->
                entry.findAll(file.readText(Charsets.UTF_8)).map { match ->
                    DefaultString(
                        name = match.groupValues[1],
                        text = match.groupValues[2],
                        file = file.name
                    )
                }.toList()
            }
    }

    /**
     * 按「默认文案等于期望中文」反查资源名。
     *
     * 资源化后源码不再含中文字面量，因此文案契约改成从资源侧反查：先确认某条资源的默认
     * 文案仍然是那句中文，再确认源码引用了它。同一句中文可能在不同页面各有一份资源，
     * 所以返回全部候选，命中任意一份即算通过；传 [fileName] 时额外要求资源落在那个 XML。
     */
    private fun defaultStringNamesWithText(expectedText: String, fileName: String? = null): Set<String> =
        chatDefaultStrings
            .filter { it.text == expectedText && (fileName == null || it.file == fileName) }
            .map { it.name }
            .toSet()

    /**
     * 文案契约的共同前提：默认资源里确实还留着那句中文。
     *
     * 先排除"资源被删/被改文案"，后面的引用检查才有意义，返回候选资源名。
     */
    private fun assertDefaultTextExists(
        expectedText: String,
        label: String,
        fileName: String?
    ): Set<String> {
        val candidates = defaultStringNamesWithText(expectedText, fileName)
        assertTrue(
            "$label: no default string resource carries the text \"$expectedText\"" +
                (fileName?.let { " in $it" } ?: ""),
            candidates.isNotEmpty()
        )
        return candidates
    }

    /** 断言 [source] 引用了任意一条「默认文案等于 [expectedText]」的字符串资源。 */
    private fun assertReferencesDefaultText(
        source: String,
        expectedText: String,
        label: String,
        fileName: String? = null
    ) {
        val candidates = assertDefaultTextExists(expectedText, label, fileName)
        assertTrue(
            "$label: source must reference one of $candidates (default text \"$expectedText\")",
            candidates.any { source.contains("R.string.$it") }
        )
    }

    /** `val v = stringResource(R.string.<resourceName>)` 的绑定名。 */
    private fun valueNamesBoundTo(source: String, resourceName: String): Set<String> =
        Regex(
            """val\s+(\w+)\s*=\s*stringResource\(\s*R\.string\.""" +
                Regex.escape(resourceName) + """\s*\)"""
        ).findAll(source).map { it.groupValues[1] }.toSet()

    /**
     * 断言 [source] 把「默认文案等于 [expectedText]」的资源交给了 [call]（如 `detailsFeedback.post`）。
     *
     * 资源化之后实参通常是一个先在 composable 顶层解析好的 `val`（回调不在 composition
     * 作用域，不能直接调 `stringResource`），所以这里同时接受「内联 `stringResource(R.string.x)`」、
     * 「`val = stringResource(R.string.x)` 后传入」以及「`getString(R.string.x)`」三种写法。
     * 这比原来只匹配 `post("中文")` 的字面量更强：既钉住文案，又钉住调用点。
     */
    private fun assertPassesToCall(
        source: String,
        call: String,
        expectedText: String,
        label: String,
        fileName: String? = null
    ) {
        val candidates = assertDefaultTextExists(expectedText, label, fileName)
        val callPrefix = Regex.escape(call) + """\(\s*"""
        val matched = candidates.any { name ->
            val escapedName = Regex.escape(name)
            val inline = Regex(callPrefix + """stringResource\(\s*R\.string\.$escapedName\s*\)\s*\)""")
                .containsMatchIn(source)
            val viaValue = valueNamesBoundTo(source, name).any { value ->
                Regex(callPrefix + Regex.escape(value) + """\s*\)""").containsMatchIn(source)
            }
            val viaGetString =
                Regex(callPrefix + """(?:[\w.]+\.)*getString\(\s*R\.string\.$escapedName\s*\)\s*\)""")
                    .containsMatchIn(source)
            inline || viaValue || viaGetString
        }
        assertTrue(
            "$label: $call(...) must receive the resource whose default text is " +
                "\"$expectedText\"; candidates=$candidates",
            matched
        )
    }

    /**
     * 断言 [source] 把「默认文案等于 [expectedText]」的资源用作 accessibility `contentDescription`。
     *
     * 同样接受内联与「先绑到 val 再赋值」两种写法；只要求资源在文件里出现是不够的
     * ——那无法证明它仍是那个输入框的无障碍名字。
     */
    private fun assertUsedAsContentDescription(
        source: String,
        expectedText: String,
        label: String
    ) {
        val candidates = assertDefaultTextExists(expectedText, label, null)
        val matched = candidates.any { name ->
            val inline = Regex(
                """contentDescription\s*=\s*stringResource\(\s*R\.string\.""" +
                    Regex.escape(name) + """\s*\)"""
            ).containsMatchIn(source)
            val viaValue = valueNamesBoundTo(source, name).any { value ->
                Regex("""contentDescription\s*=\s*""" + Regex.escape(value) + """(?![\w.])""")
                    .containsMatchIn(source)
            }
            inline || viaValue
        }
        assertTrue(
            "$label: no contentDescription is wired to the resource whose default text is " +
                "\"$expectedText\"; candidates=$candidates",
            matched
        )
    }
}
