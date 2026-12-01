package com.muyuchat.feature.video.workspace

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the production retry entry that V1 requires (cancel / retry / re-run from the page).
 *
 * The owner has always exposed `VideoWorkflowPort.retry`, but before this guard no screen called
 * it, so a terminal run could only be re-run by editing and re-submitting the whole draft. These
 * assertions bind the visible action to the owner call and keep the action limited to terminal
 * states (the owner itself refuses non-terminal retries).
 *
 * i18n 改造把「重新运行」「重试」等标签从 Kotlin 字面量搬进了 `res/values`，所以本类不再钉字面量，而是
 * **反查资源**：扫描本模块 `src/main/res/values` 下全部 `*.xml`，按「默认文案恰好等于期望中文」反查出
 * 资源名，再断言 `VideoRunStatusSection.kt` 里出现 `R.string.<该资源名>`。这比原来只钉字面量更强——
 * 既要求那句中文仍然存在（资源没被删、没被改写），又要求它确实由运行状态卡片引用。
 *
 * 同一句中文可能有多份资源（「重试」在库覆盖层、播放器弹窗里各有一份），因此反查结果是候选集合，
 * 断言只要求引用了其中任意一份。
 *
 * 「重试只对终态开放」也从「源码里出现过四个状态名」升级成结构判据：`RETRYABLE_STATES` 集合内容必须
 * 恰好是四个终态，且 `video.run_retry_action` 按钮必须落在这个集合的分支里。
 */
class VideoRetryActionContractTest {

    @Test
    fun `run card exposes retry and rerun actions backed by the owner`() {
        val section = source("ui/VideoRunStatusSection.kt")
        assertTrue(
            "terminal run card must render a retry action",
            section.contains("testTag(\"video.run_retry_action\")"),
        )

        // 反查默认资源集：文案仍然必须是「重新运行」/「重试」，且必须由本卡片引用。
        // 反查不到直接失败——文案被搬走、被删或被改写都算契约破坏，不能静默通过。
        val restartNames = resourceNames { text -> text == "重新运行" }
        assertTrue(
            "no default res/values string is exactly \"重新运行\": the re-run label must live in resources",
            restartNames.isNotEmpty(),
        )
        assertTrue(
            "completed runs are re-run with the same frozen snapshot",
            restartNames.any { name -> references(section, name) },
        )

        val retryNames = resourceNames { text -> text == "重试" }
        assertTrue(
            "no default res/values string is exactly \"重试\": the retry label must live in resources",
            retryNames.isNotEmpty(),
        )
        assertTrue(
            "failed/cancelled/interrupted runs say retry",
            retryNames.any { name -> references(section, name) },
        )

        // 两个标签必须由 run.state 决定（COMPLETED → 重新运行，其余终态 → 重试），而不是写死一个。
        // 锚点从「字面量出现在文件任意位置」收紧为「标签声明处同时引用两条资源」。
        val labelRegion = retryActionLabelRegion(section)
        assertTrue(
            "the retry label must still branch on the completed state",
            labelRegion.contains("VideoRunState.COMPLETED"),
        )
        assertTrue(
            "completed runs keep the re-run label",
            restartNames.any { name -> references(labelRegion, name) },
        )
        assertTrue(
            "other terminal runs keep the retry label",
            retryNames.any { name -> references(labelRegion, name) },
        )

        assertTrue(
            "retry stays limited to terminal states",
            section.contains("VideoRunState.COMPLETED") &&
                section.contains("VideoRunState.FAILED") &&
                section.contains("VideoRunState.CANCELLED") &&
                section.contains("VideoRunState.INTERRUPTED"),
        )
        // 比「四个状态名出现过」更强：门控集合的内容必须恰好是这四个终态，多一个少一个都失败。
        assertEquals(
            "retry stays limited to the four terminal states",
            setOf("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED"),
            retryableStates(section),
        )
        assertTrue(
            "the retry action must be gated by `run.state in RETRYABLE_STATES`",
            retryActionGuard(section).contains("run.state in RETRYABLE_STATES"),
        )
        val retryBlock = retryActionBlock(section)
        assertTrue(
            "the retry action must live inside the terminal-state branch",
            retryBlock.contains("testTag(\"video.run_retry_action\")"),
        )
        assertTrue(
            "the retry action must render the state-dependent label",
            retryBlock.contains("Text(retryActionLabel)"),
        )
        assertTrue(
            "the retry action must call the owner-backed retry callback",
            retryBlock.contains("onClick = onRetry"),
        )

        val viewModel = source("VideoWorkspaceViewModel.kt")
        val retryBody = functionBody(viewModel, "fun retry(")
        assertTrue(
            "the page must forward retry to the process owner instead of faking a new draft",
            retryBody.contains("target.retry(runId)"),
        )
        assertTrue(
            "retry rejection is surfaced verbatim",
            retryBody.contains("_retryNotice.value =") &&
                retryBody.contains("is VideoSubmitResult.Rejected") &&
                retryRejectionCopy(retryBody),
        )
    }

    /**
     * 引用到的重试/重跑资源必须同时存在于英文资源集。
     *
     * Android 在缺条目时静默回退到默认资源，所以漏译不会让构建失败，只有比对两个资源集才抓得到。
     */
    @Test
    fun `retry and restart labels are translated and referenced`() {
        val section = source("ui/VideoRunStatusSection.kt")
        val referenced = (resourceNames { text -> text == "重新运行" } +
            resourceNames { text -> text == "重试" })
            .filter { name -> references(section, name) }
        assertTrue(
            "the run card must reference at least one retry/restart resource",
            referenced.isNotEmpty(),
        )
        val english = textsOf("values-en").keys
        val missing = referenced.filter { name -> name !in english }
        assertTrue(
            "referenced retry/restart strings must also exist in values-en: $missing",
            missing.isEmpty(),
        )
    }

    /** `R.string.<name>` 必须按整词匹配，避免短名命中更长资源名。 */
    private fun references(block: CharSequence, name: String): Boolean =
        Regex("\\bR\\.string\\.${Regex.escape(name)}\\b").containsMatchIn(block)

    /** 反查默认（简体中文）资源集：默认文案满足 [predicate] 的全部资源名。 */
    private fun resourceNames(predicate: (String) -> Boolean): List<String> =
        textsOf("values").entries
            .filter { entry -> predicate(entry.value) }
            .map { entry -> entry.key }
            .sorted()

    /** 解析一个 `values*` 目录下所有 XML 的 `名字 → 文案`；注释掉的旧条目不算数。 */
    private fun textsOf(resourceSet: String): Map<String, String> =
        textsBySet.getOrPut(resourceSet) {
            val dir = File(moduleRoot(), "src/main/res/$resourceSet")
            check(dir.isDirectory) { "resource directory not found: ${dir.path}" }
            val stringTag = Regex(
                "<string\\s+name=\"([^\"]+)\"[^>]*>(.*?)</string>",
                RegexOption.DOT_MATCHES_ALL,
            )
            val xmlComment = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
            val found = linkedMapOf<String, String>()
            dir.listFiles().orEmpty()
                .filter { file -> file.isFile && file.extension == "xml" }
                .sortedBy { file -> file.name }
                .forEach { file ->
                    // 去掉注释，避免匹配到被注释掉的旧条目而放宽断言。
                    val xml = xmlComment.replace(file.readText(Charsets.UTF_8), "")
                    stringTag.findAll(xml).forEach { match ->
                        found.putIfAbsent(match.groupValues[1], stringValue(match.groupValues[2]))
                    }
                }
            found
        }

    private fun stringValue(raw: String): String {
        val body = raw.trim()
        return if (body.startsWith("<![CDATA[") && body.endsWith("]]>")) {
            body.removePrefix("<![CDATA[").removeSuffix("]]>").trim()
        } else {
            body
        }
    }

    /**
     * 状态相关标签的声明区间：从 `val retryActionLabel` 到紧随其后的 `val retryActionDescription`。
     *
     * 「按钮文案由 run.state 决定」原来靠字面量锚定，现在用这一段结构定位；区间内必须同时出现
     * `VideoRunState.COMPLETED` 与两条资源引用，写死一个标签会直接失败。
     */
    private fun retryActionLabelRegion(source: String): String {
        val start = source.indexOf("val retryActionLabel")
        check(start >= 0) { "`val retryActionLabel` not found: the run card must pick its label from the state" }
        val end = source.indexOf("val retryActionDescription", start)
        check(end > start) { "retry label region is not bounded by `val retryActionDescription`" }
        return source.substring(start, end)
    }

    /** `RETRYABLE_STATES` 集合里的状态名。 */
    private fun retryableStates(source: String): Set<String> {
        val declaration = Regex(
            "RETRYABLE_STATES\\s*=\\s*setOf\\s*\\(([^)]*)\\)",
            RegexOption.DOT_MATCHES_ALL,
        ).find(source) ?: error("RETRYABLE_STATES set declaration not found")
        return Regex("VideoRunState\\.([A-Z_]+)")
            .findAll(declaration.groupValues[1])
            .map { match -> match.groupValues[1] }
            .toSet()
    }

    /** `if (run.state in RETRYABLE_STATES)` 这段门控条件文本。 */
    private fun retryActionGuard(source: String): String {
        val tag = source.indexOf("testTag(\"video.run_retry_action\")")
        check(tag >= 0) { "video.run_retry_action test tag not found" }
        val guard = source.lastIndexOf("RETRYABLE_STATES", tag)
        check(guard >= 0) { "the retry action is not inside a RETRYABLE_STATES branch" }
        val condition = source.lastIndexOf("if", guard)
        check(condition >= 0) { "no `if` guards RETRYABLE_STATES" }
        return source.substring(condition, source.indexOf('{', guard))
    }

    /** `video.run_retry_action` 按钮所在的最内层状态分支块。 */
    private fun retryActionBlock(source: String): String = bracedBlock(source, retryBlockStart(source))

    private fun retryBlockStart(source: String): Int {
        val tag = source.indexOf("testTag(\"video.run_retry_action\")")
        check(tag >= 0) { "video.run_retry_action test tag not found" }
        val guard = source.lastIndexOf("RETRYABLE_STATES", tag)
        check(guard >= 0) { "the retry action is not inside a RETRYABLE_STATES branch" }
        return source.indexOf('{', guard)
    }

    /** 从 [openIndex] 处的 `{` 起返回配对的大括号块（含两端）。 */
    private fun bracedBlock(source: String, openIndex: Int): String {
        check(openIndex >= 0 && source[openIndex] == '{') { "no block starts at index $openIndex" }
        var depth = 0
        for (index in openIndex until source.length) {
            when (source[index]) {
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth == 0) return source.substring(openIndex, index + 1)
                }
            }
        }
        error("unbalanced braces starting at index $openIndex")
    }

    /** `fun <marker>` 的函数体（含两端大括号）。 */
    private fun functionBody(source: String, marker: String): String {
        val start = source.indexOf(marker)
        check(start >= 0) { "not found: $marker" }
        return bracedBlock(source, source.indexOf('{', start))
    }

    /**
     * 拒绝提示的文案：既接受尚未迁移的中文字面量，也接受已迁移后由资源承载的同一句话。
     * 两者都要求默认文案以「重试被拒绝」开头，所以判据没有放宽。
     */
    private fun retryRejectionCopy(body: String): Boolean =
        body.contains("\"重试被拒绝") ||
            resourceNames { text -> text.startsWith("重试被拒绝") }
                .any { name -> references(body, name) }

    private fun source(relative: String): String {
        val candidates = listOf(
            File("src/main/java/com/muyuchat/feature/video/workspace/$relative"),
            File("feature/video-workspace/src/main/java/com/muyuchat/feature/video/workspace/$relative"),
        )
        val file = candidates.firstOrNull { it.isFile }
        checkNotNull(file) { "source file not found: $relative (cwd=${File(".").absolutePath})" }
        return file.readText()
    }

    /**
     * 本模块根目录。Gradle 以模块目录为工作目录，IDE 可能以仓库根，所以从已定位到的源码文件逐级向上找
     * 第一个含 `src/main/res` 的目录。
     */
    private fun moduleRoot(): File {
        val start = listOf(
            "src/main/java/com/muyuchat/feature/video/workspace/ui/VideoRunStatusSection.kt",
            "feature/video-workspace/src/main/java/com/muyuchat/feature/video/workspace/ui/VideoRunStatusSection.kt",
        ).map { path -> File(path) }
            .firstOrNull { file -> file.isFile }
            ?.absoluteFile
            ?.parentFile
            ?: error("cannot locate VideoRunStatusSection.kt from ${File(".").absolutePath}")
        var dir: File? = start
        while (dir != null) {
            if (File(dir, "src/main/res").isDirectory) return dir
            dir = dir.parentFile
        }
        error("cannot locate feature:video-workspace/src/main/res from ${File(".").absolutePath}")
    }

    /** 每个资源集的 `名字 → 文案`，按需解析一次。 */
    private val textsBySet = mutableMapOf<String, Map<String, String>>()
}
