package com.muyuchat.feature.modelhub

import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载速率与 ETA 时长的格式化契约。
 *
 * i18n 资源化之后，`MarketAndDownloads.kt` 仍只有这一套实现，但 `formatDuration` 的「小时/分/秒」
 * 单位搬进了默认资源集，由 composable 顶层用 `stringResource` 解析成模板后传入纯函数；纯函数内部
 * 不许再留中文，也不许调 `stringResource`。因此本类不再凭空给出单位字面量，而是：
 *
 *  1. 按默认资源集（`src/main/res/values` 下的 XML）里模板的「单位骨架」反查资源名与默认文案，
 *     不写死资源名，所以改名也能跟上，删条目或改写单位则会先在这里失败；
 *  2. 断言 `MarketAndDownloads.kt` 确实引用了这些资源，并把解析出的模板传进每一处调用，
 *     防止「函数还在、调用点另用一套单位」；
 *  3. 用资源里的模板驱动生产函数，逐条比对原来的期望中文。
 *
 * 原来的期望文案一条都没删：资源条目被删、单位被改写、源码失去引用、调用点漏传模板、或格式化
 * 结果变化，任意一项都会让本类失败。判据只增强，不放松。
 */
class DownloadFormattingTest {
    @Test
    fun downloadRatesKeepSmallTransfersVisibleAndSwitchUnitsAtTheirBoundaries() = withRootLocale {
        assertEquals("0 B/s", format("formatDownloadRate", -1L))
        assertEquals("0 B/s", format("formatDownloadRate", 0L))
        assertEquals("1 B/s", format("formatDownloadRate", 1L))
        assertEquals("1023 B/s", format("formatDownloadRate", 1023L))
        assertEquals("1.0 KB/s", format("formatDownloadRate", 1024L))
        assertEquals("1.5 KB/s", format("formatDownloadRate", 1536L))
        assertEquals("1.00 MB/s", format("formatDownloadRate", 1024L * 1024L))
        assertEquals("1.50 MB/s", format("formatDownloadRate", 1536L * 1024L))
        assertEquals("1.00 GB/s", format("formatDownloadRate", 1024L * 1024L * 1024L))
        assertEquals("1.50 GB/s", format("formatDownloadRate", 1536L * 1024L * 1024L))
    }

    @Test
    fun largestRateDoesNotWrapToNegativeOrRenderScientificNotation() = withRootLocale {
        val rate = format("formatDownloadRate", Long.MAX_VALUE)
        assertTrue(rate.endsWith(" GB/s"))
        assertFalse(rate.startsWith("-"))
        assertFalse(rate.contains("Infinity"))
        assertFalse(rate.contains("NaN"))
        assertFalse(rate.contains("E"))
    }

    @Test
    fun etaDurationKeepsLongPrecisionAndFormatsMinuteAndHourTransitions() = withRootLocale {
        // 单位模板来自默认资源集的反查结果，而不是测试里另写一份中文；
        // 期望文案与资源化之前逐条相同。
        val templates = durationTemplates()
        assertEquals("0秒", formatDuration(templates, -1L))
        assertEquals("59秒", formatDuration(templates, 59L))
        assertEquals("1分0秒", formatDuration(templates, 60L))
        assertEquals("1分1秒", formatDuration(templates, 61L))
        assertEquals("59分59秒", formatDuration(templates, 3599L))
        assertEquals("1小时0分", formatDuration(templates, 3600L))
        assertEquals("1小时1分", formatDuration(templates, 3661L))
        assertEquals("2562047788015215小时30分", formatDuration(templates, Long.MAX_VALUE))
    }

    /**
     * 资源化后的关键接线：时长单位必须是默认资源里的模板，源码必须引用它们，
     * 且纯函数保持纯函数、每一处调用都把三个模板传进去。
     */
    @Test
    fun durationTemplatesAreDefaultResourcesWiredIntoEveryFormatterCall() {
        val templates = durationTemplates()
        val source = sourceFile()

        // 判据 1：反查出的资源必须真的被源码以 R.string.<name> 引用。
        templates.all.forEach { template ->
            assertTrue(
                "MarketAndDownloads.kt 必须引用时长单位资源 R.string.${template.name}，否则单位会退回硬编码",
                source.contains("R.string.${template.name}")
            )
        }

        // 判据 2：纯函数不能自己读资源，单位只能由调用方传入。
        val formatterBody = source
            .substringAfter("private fun formatDuration(")
            .substringBefore("@Composable")
        assertTrue("formatDuration 必须仍是接收模板的纯函数", formatterBody.isNotEmpty())
        assertFalse(
            "formatDuration 必须是纯函数，不得在内部调用 stringResource",
            formatterBody.contains("stringResource")
        )

        // 判据 3：每处 formatDuration 调用都必须传入由这些资源解析出的模板。
        val bindingAliases = resourceBindingAliases(source, templates.all.map { template -> template.name })
        templates.all.forEach { template ->
            assertTrue(
                "必须存在 `val 别名 = stringResource(R.string.${template.name})` 这样的模板绑定",
                bindingAliases[template.name].orEmpty().isNotEmpty()
            )
        }
        val invocations = invocationArguments(source, "formatDuration")
        assertTrue("生产代码必须仍调用 formatDuration", invocations.isNotEmpty())
        invocations.forEachIndexed { index, arguments ->
            templates.all.forEach { template ->
                val aliases = bindingAliases[template.name].orEmpty()
                assertTrue(
                    "第 ${index + 1} 处 formatDuration 调用必须传入来自 R.string.${template.name} 的模板" +
                        "（绑定别名 $aliases，实际实参：$arguments）",
                    aliases.any { alias -> arguments.contains(alias) } ||
                        arguments.contains("R.string.${template.name}")
                )
            }
        }
    }

    /** 英译集必须与默认集同名、同占位符，并且单位不再回退成中文。 */
    @Test
    fun englishDurationTemplatesStayInStepWithTheDefaultSet() {
        val templates = durationTemplates()
        val englishEntries = resourceEntries("values-en")
        templates.all.forEach { template ->
            val translated = englishEntries.filter { entry -> entry.name == template.name }
            assertEquals(
                "values-en 必须同名提供 ${template.name}；漏一条会让英文界面静默回退到中文",
                1,
                translated.size
            )
            val text = translated.single().text
            assertEquals(
                "${template.name} 两侧的位置占位符必须一致，否则 getString 只在一种语言下抛异常",
                placeholders(template.text),
                placeholders(text)
            )
            assertFalse(
                "values-en 的 ${template.name} 不得残留中文：$text",
                CJK.containsMatchIn(text)
            )
        }
    }

    // Exercise the production private formatters without changing their visibility
    // or creating a second implementation in the test.
    // T2B9/R7-B4: formatDownloadRate/formatDuration 迁至 MarketAndDownloads.kt，facade 随迁。
    // i18n 资源化后 formatDuration 的签名变为 (long, String, String, String)，单位模板由调用方传入；
    // 断言未变，只是把资源里的默认模板喂给它。
    private fun format(name: String, value: Long): String =
        FORMATTER_CLASS
            .getDeclaredMethod(name, java.lang.Long.TYPE)
            .apply { isAccessible = true }
            .invoke(null, value) as String

    private fun formatDuration(templates: DurationTemplates, seconds: Long): String =
        FORMATTER_CLASS
            .getDeclaredMethod(
                "formatDuration",
                java.lang.Long.TYPE,
                String::class.java,
                String::class.java,
                String::class.java
            )
            .apply { isAccessible = true }
            .invoke(
                null,
                seconds,
                templates.hoursMinutes.text,
                templates.minutesSeconds.text,
                templates.secondsOnly.text
            ) as String

    private fun withRootLocale(block: () -> Unit) = synchronized(Locale::class.java) {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ROOT)
            block()
        } finally {
            Locale.setDefault(original)
        }
    }

    private data class StringEntry(val name: String, val text: String)

    private data class DurationTemplate(val name: String, val text: String)

    private data class DurationTemplates(
        val hoursMinutes: DurationTemplate,
        val minutesSeconds: DurationTemplate,
        val secondsOnly: DurationTemplate
    ) {
        val all: List<DurationTemplate> = listOf(hoursMinutes, minutesSeconds, secondsOnly)
    }

    /**
     * 从默认资源集反查时长模板。
     *
     * 反查依据是模板的「单位骨架」（去掉位置占位符后的文字），而不是写死 `market_and_downloads_*`
     * 之类的资源名：改名字不影响本契约，但删条目、改单位、或源码失去引用都会失败。同一骨架若有多份
     * 资源，只要源码引用了其中任意一份即可 —— 与「同一句中文可能有多份资源」的既有约定一致。
     */
    private fun durationTemplates(): DurationTemplates {
        val source = sourceFile()
        val entries = resourceEntries("values")
        fun resolve(role: String, skeleton: String, placeholderCount: Int): DurationTemplate {
            val candidates = entries.filter { entry ->
                unitSkeleton(entry.text) == skeleton && placeholders(entry.text).size == placeholderCount
            }
            assertTrue(
                "默认资源集里必须存在单位骨架为「$skeleton」的时长模板（$role）",
                candidates.isNotEmpty()
            )
            val referenced = candidates.filter { candidate -> source.contains("R.string.${candidate.name}") }
            assertEquals(
                "$role：文案骨架为「$skeleton」的候选资源 ${candidates.map { it.name }} 中，" +
                    "MarketAndDownloads.kt 必须恰好引用一份（当前引用 ${referenced.map { it.name }}）",
                1,
                referenced.size
            )
            return DurationTemplate(referenced.single().name, referenced.single().text)
        }
        return DurationTemplates(
            hoursMinutes = resolve("小时+分", "小时分", placeholderCount = 2),
            minutesSeconds = resolve("分+秒", "分秒", placeholderCount = 2),
            secondsOnly = resolve("仅秒", "秒", placeholderCount = 1)
        )
    }

    /** 去掉 `%1$d` 这类位置占位符后的文字骨架，用来按文案形状识别模板。 */
    private fun unitSkeleton(text: String): String = PLACEHOLDER.replace(text, "")

    private fun placeholders(text: String): Set<String> =
        PLACEHOLDER.findAll(text).map { match -> match.value }.toSet()

    /**
     * 模块某个资源目录（`values` / `values-en`）里的全部 `name → 文案` 条目。
     *
     * 先剥掉 XML 注释，避免把注释里举例或讨论的 `<string …>` 当成真条目。
     */
    private fun resourceEntries(directoryName: String): List<StringEntry> {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (directory != null) {
            val candidate = File(directory, "feature/modelhub/src/main/res/$directoryName")
            if (candidate.isDirectory) {
                val files = candidate
                    .listFiles { file -> file.isFile && file.name.endsWith(".xml") }
                    .orEmpty()
                    .sortedBy { file -> file.name }
                assertTrue("$candidate 必须至少含一个 XML 文件", files.isNotEmpty())
                return files.flatMap { file ->
                    STRING_ENTRY
                        .findAll(XML_COMMENT.replace(file.readText(Charsets.UTF_8), ""))
                        .map { match -> StringEntry(match.groupValues[1], match.groupValues[2].trim()) }
                        .toList()
                }
            }
            directory = directory.parentFile
        }
        error("Unable to locate feature/modelhub/src/main/res/$directoryName")
    }

    /** `val 别名 = stringResource(R.string.资源名)` 这种绑定，按资源名分组取别名。 */
    private fun resourceBindingAliases(source: String, resourceNames: List<String>): Map<String, List<String>> =
        RESOURCE_BINDING
            .findAll(source)
            .filter { match -> match.groupValues[2] in resourceNames }
            .groupBy({ match -> match.groupValues[2] }, { match -> match.groupValues[1] })

    /** 取出每一次 `[callName](…)` 调用的实参文本（按括号配对切分），函数声明行不计入。 */
    private fun invocationArguments(source: String, callName: String): List<String> =
        Regex(Regex.escape(callName) + """\(""").findAll(source).mapNotNull { match ->
            val before = source.substring(maxOf(0, match.range.first - 24), match.range.first)
            if (before.contains("fun ")) return@mapNotNull null
            var depth = 1
            var index = match.range.last + 1
            val start = index
            while (index < source.length && depth > 0) {
                when (source[index]) {
                    '(' -> depth++
                    ')' -> depth--
                }
                index++
            }
            source.substring(start, maxOf(start, index - 1))
        }.toList()

    private fun sourceFile(): String =
        File(projectRoot(), "feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/MarketAndDownloads.kt")
            .readText(Charsets.UTF_8)

    private fun projectRoot(): File {
        var candidate: File? = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (candidate != null) {
            if (File(candidate, "settings.gradle.kts").isFile &&
                File(candidate, "feature/modelhub").isDirectory
            ) {
                return candidate
            }
            candidate = candidate.parentFile
        }
        error("无法定位仓库根目录")
    }

    private companion object {
        /** 同一文件里的顶层私有纯函数编译成的 facade 类。 */
        val FORMATTER_CLASS: Class<*> =
            Class.forName("com.muyuchat.feature.modelhub.MarketAndDownloadsKt")

        /** 一条 `<string name="…">…</string>`；正文允许跨行，避免长句被换行后漏检。 */
        val STRING_ENTRY = Regex(
            """<string\s+name="([A-Za-z0-9_.]+)"[^>]*>(.*?)</string>""",
            RegexOption.DOT_MATCHES_ALL
        )

        /** XML 注释，扫描前先剥掉。 */
        val XML_COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)

        /**
         * `%1$d` 形式的 Android 位置占位符。
         *
         * 用拼接写入 `$`，避免在字符串模板里被当成插值。
         */
        val PLACEHOLDER = Regex("%\\d+\\" + '$' + "[a-z]")

        /** `val 别名 = stringResource(R.string.资源名)`。 */
        val RESOURCE_BINDING = Regex(
            """val\s+([A-Za-z_][A-Za-z0-9_]*)\s*=\s*stringResource\(\s*R\.string\.([A-Za-z0-9_]+)\s*\)"""
        )

        val CJK = Regex("[\\u4e00-\\u9fff]")
    }
}
