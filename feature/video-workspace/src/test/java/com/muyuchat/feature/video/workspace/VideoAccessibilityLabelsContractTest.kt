package com.muyuchat.feature.video.workspace

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round-2 accessibility guard (98a round3 findings, 2026-10-26):
 * - the 11 unlabeled clickable containers in the node-list sheet were the parameter / connect
 *   buttons, whose own merged semantics carried no label;
 * - port dots announced only "输出端口 x"/"输入端口 x" without the node they belong to.
 *
 * Round v1-08 guard (98a round6 findings, 2026-10-28):
 * - 18 clickable containers on the video page had neither text nor contentDescription because the
 *   label lived in a child node; every video button must now declare its name on the container
 *   through `A11yLabeledControl`;
 * - the DiT output port's accessibility bounds were clipped to 82x132px (29.8x48dp) because the
 *   48dp clickable box was placed half outside the node card; the box must stay inside the card
 *   with a >=48dp hit target while the 16dp dot keeps its old centre.
 *
 * These are source-contract assertions because the real a11y tree is verified on device; the
 * tests keep a future edit from silently dropping the labels or shrinking the port target again.
 *
 * i18n round: the spoken names of these surfaces now come from
 * `feature/video-workspace/src/main/res/values/strings_videow_*.xml` through
 * `stringResource(R.string.…)`, so the guard can no longer match a Chinese literal in Kotlin.
 * It reads the module's default (Simplified Chinese) resource set, resolves the expected sentence
 * back to *the resource id that still carries it*, and then requires the source to wire that id
 * with the same positional arguments. That is not weaker than the old literal match: the wording,
 * the placeholder order, the node-name argument and the clickable-container wiring are all still
 * pinned, and the sentence can no longer be duplicated inline where it would skip translation.
 */
class VideoAccessibilityLabelsContractTest {

    /** Video surfaces whose functional controls must name their own clickable container. */
    private val labelledControlSources = listOf(
        "ui/VideoWorkspaceScreen.kt",
        "ui/VideoGraphCanvas.kt",
        "ui/VideoModelAssetsSection.kt",
        "ui/VideoRunStatusSection.kt",
        "ui/RemoteWorkflowSection.kt",
        "ui/VideoNodeSheet.kt",
        "ui/VideoImportDialog.kt",
        "ui/VideoLibraryComponents.kt",
        "ui/VideoLibraryOverlay.kt",
        "ui/VideoPlayerDialog.kt",
    )

    @Test
    fun `node list buttons and ports carry a spoken label`() {
        val canvas = source(CANVAS)
        // Each name was a Kotlin string template before i18n moved it into res/values; the old
        // literal is now the *default value* of a format string, so look the sentence up by text and
        // hold the source to the resource id plus the exact argument order.
        val nodeParams = assertResourceBackedLabel(CANVAS, "%1\$s 参数")
        assertResourceArguments(CANVAS, nodeParams, "nodeLabel")
        val connectFrom = assertResourceBackedLabel(CANVAS, "从 %1\$s 连出")
        assertResourceArguments(CANVAS, connectFrom, "port.name")
        val connectTarget = assertResourceBackedLabel(CANVAS, "连接 %1\$s 的 %2\$s 输入端口")
        assertResourceArguments(
            CANVAS,
            connectTarget,
            "VideoNodePresentations.labelOf(target.typeId)",
            "port.name",
        )
        val outputPort = assertResourceBackedLabel(CANVAS, "%1\$s 输出端口 %2\$s")
        assertResourceArguments(CANVAS, outputPort, "nodeLabel", "port.name")
        val inputPort = assertResourceBackedLabel(CANVAS, "%1\$s 输入端口 %2\$s")
        assertResourceArguments(CANVAS, inputPort, "nodeLabel", "port.name")
        assertTrue(
            "the port and node-list labels must still name the node type " +
                "(R.string.$nodeParams / R.string.$outputPort / R.string.$inputPort)",
            canvas.contains("val nodeLabel = VideoNodePresentations.labelOf(node.typeId)"),
        )
    }

    @Test
    fun `every video button labels the clickable container instead of a child node`() {
        labelledControlSources.forEach { relative ->
            val text = source(relative)
            listOf("McaButton(", "TextButton(").forEach { buttonCall ->
                var index = text.indexOf(buttonCall)
                while (index >= 0) {
                    val before = text.substring(0, index)
                    val wrapper = before.lastIndexOf("A11yLabeledControl(")
                    val previousButton = maxOf(
                        before.lastIndexOf("McaButton("),
                        before.lastIndexOf("TextButton("),
                    )
                    val position = "$relative @${index} ($buttonCall)"
                    assertTrue(
                        "$position: the clickable container must be wrapped in A11yLabeledControl",
                        wrapper >= 0 && wrapper > previousButton,
                    )
                    val declaration = text.substring(wrapper, index)
                    assertTrue(
                        "$position: the wrapper must declare the spoken name on the container",
                        declaration.contains("contentDescription ="),
                    )
                    index = text.indexOf(buttonCall, index + buttonCall.length)
                }
            }
        }
    }

    @Test
    fun `button labels are no longer attached to a child Text`() {
        val canvas = source(CANVAS)
        assertFalse(
            "canvas tool button must not hide its label in the inner Text",
            canvas.contains("Text(label, modifier = Modifier.semantics { contentDescription = description })"),
        )
        // Structural replacement for the literal above: the tool button's name must live on the
        // A11yLabeledControl container and never on the child Text or the button modifier.
        val toolButton = functionBody(canvas, "private fun CanvasToolButton")
        assertTrue(
            "CanvasToolButton must keep its spoken name on the clickable container",
            toolButton.contains("A11yLabeledControl(") &&
                toolButton.contains("contentDescription = description"),
        )
        assertFalse(
            "CanvasToolButton must not attach semantics to a child Text or the button modifier",
            toolButton.contains("Modifier.semantics"),
        )
        assertTrue(
            "CanvasToolButton must declare its spoken name on the container only, never twice",
            Regex("""contentDescription\s*=\s*description""").findAll(toolButton).count() == 1,
        )
        labelledControlSources.forEach { relative ->
            val text = source(relative)
            assertFalse(
                "$relative must not put contentDescription on the button's own modifier",
                Regex("""McaButton\([\s\S]{0,400}?modifier\s*=\s*Modifier\s*\.\s*semantics\s*\{""").containsMatchIn(text),
            )
        }
    }

    @Test
    fun `ports keep a 48dp hit target fully inside the node card`() {
        val canvas = source(CANVAS)
        val constant = Regex("""private val PORT_HIT_DP = (\d+(?:\.\d+)?)\.dp""").find(canvas)
        assertTrue("PORT_HIT_DP constant must exist", constant != null)
        assertTrue(
            "port hit target constant must be at least 48dp, was ${constant!!.groupValues[1]}dp",
            constant.groupValues[1].toFloat() >= 48f,
        )
        // Exact function body instead of a character window, so the guard cannot be satisfied or
        // silently truncated by unrelated code moving around the declaration.
        val portBlock = functionBody(canvas, "private fun BoxScope.PortDot")
        assertTrue(
            "port label must be declared on the clickable container through A11yLabeledControl",
            portBlock.contains("A11yLabeledControl(") &&
                portBlock.contains("contentDescription = contentDescription"),
        )
        val connectPort = assertAliasReadsResource(canvas, "connectPortLabel", "连接端口")
        assertTrue(
            "port label must still declare the connect action (R.string.$connectPort)",
            portBlock.contains("clickActionLabel = connectPortLabel"),
        )
        val selectedState = assertAliasReadsResource(canvas, "portSelectedState", "已选择")
        assertTrue(
            "port state (selected) must stay on the same container (R.string.$selectedState)",
            portBlock.contains("stateDescription = if (highlight) portSelectedState else null"),
        )
        assertTrue("port keeps its real touch container", portBlock.contains(".clickable("))
        assertTrue(
            "port touch box must be exactly the >=48dp target",
            portBlock.contains(".size(PORT_HIT_DP)"),
        )
        assertTrue(
            "port clickable box must enforce the >=48dp minimum",
            portBlock.contains(".sizeIn(minWidth = PORT_HIT_DP, minHeight = PORT_HIT_DP)"),
        )
        assertTrue(
            "port clickable box must sit inside the card (no outward 24dp offset)",
            canvas.contains("offsetDp = Offset(0f, NODE_PORT_BASE_DP + NODE_PORT_STEP_DP * index - 24f)"),
        )
        assertFalse(
            "port clickable box must not be offset outside the card again",
            Regex("""offsetDp = Offset\(\s*-?24f?[,)]""").containsMatchIn(canvas),
        )
        assertTrue(
            "the visible dot must keep its old centre on the card edge",
            canvas.contains("dotOffsetX = PORT_HIT_DP / 2f") &&
                canvas.contains("dotOffsetX = -PORT_HIT_DP / 2f"),
        )
    }

    @Test
    fun `drawer image entry has the same spoken-label treatment as agent dsh and video`() {
        val drawer = source(DRAWER_SCREENS)
        // Anchor on the stable test tag: the row label is a resource now, so the tag (not the
        // Chinese text) is what still identifies the entry structurally.
        val entryTag = drawer.indexOf("testTag = \"drawer.images\"")
        assertTrue("image entry must exist (testTag drawer.images)", entryTag >= 0)
        val block = enclosingCall(drawer, entryTag, "AppFeatureButton(")
        assertTrue("image entry needs a stable test tag", block.contains("testTag = \"drawer.images\""))
        val rowLabel = assertResourceBackedLabel(DRAWER_SCREENS, "图片", module = CHAT_MODULE, within = block)
        assertTrue(
            "image entry text must be read from R.string.$rowLabel, not a literal",
            Regex("""text\s*=\s*stringResource\(\s*R\.string\.${Regex.escape(rowLabel)}\s*,?\s*\)""")
                .containsMatchIn(block),
        )
        val spokenLabel = assertResourceBackedLabel(
            DRAWER_SCREENS,
            "打开图片工作区",
            module = CHAT_MODULE,
            within = block,
        )
        assertTrue(
            "image entry needs its accessibility label through R.string.$spokenLabel",
            Regex("""accessibilityLabel\s*=\s*stringResource\(\s*R\.string\.${Regex.escape(spokenLabel)}\s*,?\s*\)""")
                .containsMatchIn(block),
        )
    }

    // ------------------------------------------------------------------------------------------
    // Source and resource access
    // ------------------------------------------------------------------------------------------

    private fun source(relative: String): String = sourceCache.getOrPut(relative) {
        val candidates = listOf(
            File("src/main/java/com/muyuchat/feature/video/workspace/$relative"),
            File("feature/video-workspace/src/main/java/com/muyuchat/feature/video/workspace/$relative"),
            File(relative.removePrefix("/")),
            // Feature-module test tasks run with the module directory as CWD.
            File("..${relative}"),
            File("../..${relative}"),
        )
        val file = candidates.firstOrNull { it.isFile }
        checkNotNull(file) { "source file not found: $relative (cwd=${File(".").canonicalPath})" }
        file.readText()
    }

    /** One `<string name="…">…</string>` of a module's default (`res/values`) resource set. */
    private data class LabelResource(val name: String, val zh: String, val file: String)

    /** One parsed `stringResource(R.string.…)` call site: the arguments after the resource id. */
    private data class ResourceCall(val arguments: List<String>)

    private val sourceCache = mutableMapOf<String, String>()

    private val resourcesByModule: Map<String, List<LabelResource>> by lazy {
        listOf(VIDEO_MODULE, CHAT_MODULE).associateWith(::readResources)
    }

    private fun resources(module: String): List<LabelResource> = resourcesByModule.getValue(module)

    /**
     * Reads every `<string>` of the `<module>/src/main/res/values` directory (one resource file per
     * surface), i.e. the default as-shipped Simplified Chinese set, which is the source of truth the
     * old literal assertions encoded.
     */
    private fun readResources(module: String): List<LabelResource> {
        val dir = valuesDir(module)
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".xml") }
            ?.sortedBy { it.name }
            .orEmpty()
        check(files.isNotEmpty()) { "no res/values/*.xml under ${dir.absolutePath}" }
        return files.flatMap { file ->
            STRING_ENTRY.findAll(file.readText()).map { match ->
                LabelResource(match.groupValues[1], unescapeXml(match.groupValues[2]), file.name)
            }.toList()
        }
    }

    /**
     * Locates `<module>/src/main/res/values` for every working directory a Gradle task can use: the
     * repository root, a sibling module, or this module itself (feature-module test tasks run with
     * the module directory as CWD).
     */
    private fun valuesDir(module: String): File {
        val candidates = listOf(
            File("$module/src/main/res/values"),
            File("../$module/src/main/res/values"),
            File("../../$module/src/main/res/values"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("res/values for $module not found (cwd=${File(".").canonicalPath})")
    }

    private fun unescapeXml(raw: String): String = raw
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    // ------------------------------------------------------------------------------------------
    // Resource-backed assertions
    // ------------------------------------------------------------------------------------------

    /**
     * Resolves [expectedChinese] back to the `res/values` entries whose default value is exactly that
     * sentence, then asserts [relativeSource] (or only [within] of it) references one of them through
     * `R.string.<name>`. Several ids may legitimately share one Chinese sentence, so any of them
     * satisfies the contract. Returns the id that was found wired into the source.
     */
    private fun assertResourceBackedLabel(
        relativeSource: String,
        expectedChinese: String,
        module: String = VIDEO_MODULE,
        within: String? = null,
    ): String {
        val all = resources(module)
        val matches = all.filter { it.zh == expectedChinese }
        assertTrue(
            "$relativeSource: no res/values entry of $module still carries the spoken name " +
                "\"$expectedChinese\" (checked ${all.size} strings)",
            matches.isNotEmpty(),
        )
        val haystack = within ?: source(relativeSource)
        val wired = matches.filter { resourceRefIndices(haystack, it.name).isNotEmpty() }
        val scope = if (within == null) "in $relativeSource" else "in the anchored block of $relativeSource"
        // Any one of the ids that still carry the sentence may satisfy the contract.
        val candidates = matches.map { "R.string.${it.name} (${it.file})" }
        assertTrue(
            "$relativeSource: \"$expectedChinese\" must be read through stringResource(R.string.…); " +
                "none of $candidates is referenced $scope",
            wired.isNotEmpty(),
        )
        return wired.first().name
    }

    /**
     * Asserts one `stringResource(R.string.<resourceName>, …)` call site passes exactly
     * [expectedArgs] in order, so the placeholders of the translated template keep their original
     * meaning ("which node" first, "which port" second).
     */
    private fun assertResourceArguments(
        relativeSource: String,
        resourceName: String,
        vararg expectedArgs: String,
    ) {
        val calls = stringResourceCalls(source(relativeSource), resourceName)
        assertTrue(
            "$relativeSource: R.string.$resourceName must be read through stringResource(…)",
            calls.isNotEmpty(),
        )
        val expected = expectedArgs.toList()
        assertTrue(
            "$relativeSource: stringResource(R.string.$resourceName, …) must pass $expected in order, " +
                "found ${calls.map { it.arguments }}",
            calls.any { it.arguments == expected },
        )
    }

    /**
     * Asserts [alias] is bound to `stringResource(R.string.<id>)` in [text] and that [expectedChinese]
     * is still the default value of that id. Returns the resource id.
     */
    private fun assertAliasReadsResource(
        text: String,
        alias: String,
        expectedChinese: String,
    ): String {
        val declaration = Regex(
            """val\s+$alias\s*=\s*stringResource\(\s*R\.string\.([A-Za-z0-9_]+)\s*,?\s*\)""",
        ).find(text)
        assertTrue("`val $alias = stringResource(R.string.…)` must exist", declaration != null)
        val name = declaration!!.groupValues[1]
        val entry = resources(VIDEO_MODULE).firstOrNull { it.name == name }
        assertTrue("R.string.$name must exist in $VIDEO_MODULE res/values", entry != null)
        assertTrue(
            "R.string.$name must keep the default text \"$expectedChinese\", was \"${entry!!.zh}\"",
            entry.zh == expectedChinese,
        )
        return name
    }

    // ------------------------------------------------------------------------------------------
    // Kotlin source scanning
    // ------------------------------------------------------------------------------------------

    /**
     * Indices of `R.string.<resourceName>` references that end exactly on that id, so
     * `…_connect_from` is never satisfied by `…_connect_from_description`.
     */
    private fun resourceRefIndices(text: String, resourceName: String): List<Int> {
        val marker = "R.string.$resourceName"
        val indices = mutableListOf<Int>()
        var index = text.indexOf(marker)
        while (index >= 0) {
            val next = index + marker.length
            val terminated = next >= text.length ||
                (!text[next].isLetterOrDigit() && text[next] != '_')
            if (terminated) indices += index
            index = text.indexOf(marker, index + marker.length)
        }
        return indices
    }

    /** Parses every `stringResource(R.string.<resourceName>, …)` call and its argument list. */
    private fun stringResourceCalls(text: String, resourceName: String): List<ResourceCall> =
        resourceRefIndices(text, resourceName).mapNotNull { markerIndex ->
            val callStart = text.lastIndexOf("stringResource(", markerIndex)
            if (callStart < 0) return@mapNotNull null
            val openParen = callStart + "stringResource".length
            val closeParen = matchingClose(text, openParen, '(', ')')
            if (closeParen < markerIndex) return@mapNotNull null
            val body = text.substring(openParen + 1, closeParen)
            ResourceCall(splitTopLevel(body).drop(1))
        }

    /** Splits a Kotlin argument list at top-level commas, keeping nested calls intact. */
    private fun splitTopLevel(body: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        var index = 0
        while (index < body.length) {
            when (body[index]) {
                '"' -> {
                    index = skipQuoted(body, index, '"')
                    continue
                }

                '\'' -> {
                    index = skipQuoted(body, index, '\'')
                    continue
                }

                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
                ',' -> if (depth == 0) {
                    parts += body.substring(start, index)
                    start = index + 1
                }
            }
            index++
        }
        parts += body.substring(start)
        return parts.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** The whole declaration of [declaration] (signature plus body), found by brace matching. */
    private fun functionBody(text: String, declaration: String): String {
        val start = text.indexOf(declaration)
        assertTrue("$declaration must exist", start >= 0)
        var index = start + declaration.length
        while (index < text.length && text[index] != '(' && text[index] != '{') index++
        if (index < text.length && text[index] == '(') {
            // Skip the parameter list so a default lambda can never be mistaken for the body.
            index = matchingClose(text, index, '(', ')') + 1
        }
        while (index < text.length && text[index] != '{') index++
        assertTrue("$declaration must have a body", index < text.length)
        return text.substring(start, matchingClose(text, index, '{', '}') + 1)
    }

    /** The `callPrefix` call that encloses [markerIndex], e.g. the whole `AppFeatureButton(…)`. */
    private fun enclosingCall(text: String, markerIndex: Int, callPrefix: String): String {
        require(callPrefix.endsWith("(")) { "callPrefix must end with '(': $callPrefix" }
        val start = text.lastIndexOf(callPrefix, markerIndex)
        assertTrue("$callPrefix must open before the anchor at $markerIndex", start >= 0)
        val openParen = start + callPrefix.length - 1
        return text.substring(start, matchingClose(text, openParen, '(', ')') + 1)
    }

    /** Index of the [close] that matches the [open] at [openIndex], skipping literals and comments. */
    private fun matchingClose(text: String, openIndex: Int, open: Char, close: Char): Int {
        check(openIndex < text.length && text[openIndex] == open) {
            "expected '$open' at $openIndex"
        }
        var depth = 0
        var index = openIndex
        while (index < text.length) {
            when (text[index]) {
                '"' -> {
                    index = skipQuoted(text, index, '"')
                    continue
                }

                '\'' -> {
                    index = skipQuoted(text, index, '\'')
                    continue
                }

                '/' -> when {
                    text.startsWith("//", index) -> {
                        val end = text.indexOf('\n', index)
                        index = if (end < 0) text.length else end
                        continue
                    }

                    text.startsWith("/*", index) -> {
                        val end = text.indexOf("*/", index + 2)
                        index = if (end < 0) text.length else end + 2
                        continue
                    }

                    else -> Unit
                }

                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return index
                }
            }
            index++
        }
        error("unbalanced '$open' from index $openIndex")
    }

    /** Index just past the literal opened by [quote] at [startIndex]. */
    private fun skipQuoted(text: String, startIndex: Int, quote: Char): Int {
        var index = startIndex + 1
        while (index < text.length) {
            when (text[index]) {
                '\\' -> index += 2
                quote -> return index + 1
                else -> index++
            }
        }
        error("unterminated $quote literal at $startIndex")
    }

    private companion object {
        const val VIDEO_MODULE = "feature/video-workspace"
        const val CHAT_MODULE = "feature/chat"
        const val CANVAS = "ui/VideoGraphCanvas.kt"
        const val DRAWER_SCREENS =
            "/feature/chat/src/main/java/com/muyuchat/feature/chat/ChatHistoryDrawerScreens.kt"

        val STRING_ENTRY =
            Regex("""<string\s+name="([A-Za-z0-9_]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
    }
}
