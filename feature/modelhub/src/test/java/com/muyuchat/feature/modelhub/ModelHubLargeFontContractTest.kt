package com.muyuchat.feature.modelhub

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards the large-font/state pass: segmented tabs wrap, the import label shortens, the cloud save
 * bar can grow, expanded recommendation details are not line-capped, and the status card is
 * classified with the module's structured severity signal.
 *
 * The UI copy now lives only in the default `values` resource XML files, and the source references
 * `R.string.<name>`. Where the old assertions located source code by a Chinese literal, this class
 * reverse-looks the resource name from the default (`values/`) text and then requires the source to
 * reference that resource: deleting the resource entry, rewriting its default text, or dropping the
 * reference all still fail, so the criterion is not loosened.
 */
class ModelHubLargeFontContractTest {

    @Test
    fun `segmented tabs wrap and keep a single ellipsised line`() {
        val hub = source("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/ModelHubScreen.kt")
        assertTrue(hub.contains("fontScale >= 1.5f"))
        assertTrue(hub.contains("FlowRow("))
        assertTrue(hub.contains("softWrap = false"))
    }

    @Test
    fun `import button shortens its label at large font`() {
        val local = source("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/LocalModelsSection.kt")
        assertTrue(local.contains("fontScale >= 1.5f"))
        assertTrue(
            "短标签必须由大字号分支选出，而不是常显",
            local.contains("if (compactForLargeText)")
        )
        // 「+ 导入本地模型」在大字号下替代完整引擎列表；两份文案都必须是资源，且都被源码引用。
        assertSourceReferencesAny(
            sourceText = local,
            candidates = resourceNamesWithText("+ 导入本地模型"),
            description = "导入按钮的短标签「+ 导入本地模型」"
        )
        assertSourceReferencesAny(
            sourceText = local,
            candidates = resourceNamesMatching { text -> text.startsWith("+") && text.contains("GGUF") },
            description = "导入按钮的完整标签（+ … GGUF …）"
        )
        assertTrue(local.contains("maxLines = 1"))
    }

    @Test
    fun `cloud save bar can grow and the status card uses the error classifier`() {
        val cloud = source("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/CloudModelsSection.kt")
        assertTrue(cloud.contains("heightIn(min = 48.dp)"))
        // 严重度由生产端随文案一起发布的结构化标记（CloudEditorStatusKind）决定，而不是由文案字面量猜测；
        // 并且只认与「当前」statusMessage 对应的那一句，旧句子发布的 ERROR 不得染红后来的新状态。
        assertTrue(
            "状态卡必须只呈现当前句子对应的结构化状态",
            cloud.contains(
                "val editorStatus = cloud.editorStatus?.takeIf { it.message == statusMessage }"
            )
        )
        assertTrue(
            "状态卡必须用生产端发布的结构化 kind 决定 isError",
            STATUS_CARD_REGEX.containsMatchIn(cloud)
        )
        assertTrue(
            "状态卡不得再按中文/英文字面量猜测严重度（旧 modelHubStatusMessageIsError 已随 i18n 删除）",
            !cloud.contains("modelHubStatusMessageIsError") && !cloud.contains("cloudDialogStatusMessage")
        )
    }

    @Test
    fun `expanded recommendation details are not line capped`() {
        val card = source("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/RecommendedModelCard.kt")
        assertTrue(card.contains("Int.MAX_VALUE"))
    }

    /**
     * Default-resource-set (the `values` XML files) string names whose text equals [text] exactly.
     *
     * The same sentence may exist under more than one name, so callers accept "any one is
     * referenced" instead of demanding a specific name.
     */
    private fun resourceNamesWithText(text: String): List<String> =
        resourceNamesMatching { candidate -> candidate == text }

    /** Default-resource-set string names whose decoded text satisfies [predicate]. */
    private fun resourceNamesMatching(predicate: (String) -> Boolean): List<String> {
        val valuesDirectory = File(projectRoot(), "feature/modelhub/src/main/res/values")
        val resourceFiles = valuesDirectory
            .listFiles { file -> file.isFile && file.name.endsWith(".xml") }
            .orEmpty()
            .sortedBy { file -> file.name }
        assertTrue("必须存在默认资源集 $valuesDirectory/*.xml", resourceFiles.isNotEmpty())
        return resourceFiles
            .flatMap { file ->
                STRING_ENTRY_REGEX.findAll(file.readText(Charsets.UTF_8)).mapNotNull { match ->
                    val name = match.groupValues[1]
                    if (predicate(decodedStringText(match.groupValues[2]))) name else null
                }
            }
            .distinct()
            .sorted()
    }

    /**
     * Asserts [sourceText] references at least one of [candidates] as `R.string.<name>`.
     *
     * An empty candidate set fails: it means the copy is no longer reachable from the default
     * resources, which the literal form of this contract would also have caught.
     */
    private fun assertSourceReferencesAny(
        sourceText: String,
        candidates: List<String>,
        description: String
    ) {
        assertTrue("默认资源集里找不到$description 对应的 string 条目", candidates.isNotEmpty())
        val referenced = candidates.filter { name -> sourceText.contains("R.string.$name") }
        assertTrue(
            "$description 必须从资源取，源码应引用 $candidates 中任意一份，实际一个都没引用",
            referenced.isNotEmpty()
        )
    }

    /** Reverses XML entities and Android backslash escapes so resource text compares with the copy. */
    private fun decodedStringText(rawXmlText: String): String {
        val entityDecoded = rawXmlText
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
        val decoded = StringBuilder(entityDecoded.length)
        var index = 0
        while (index < entityDecoded.length) {
            val char = entityDecoded[index]
            if (char == '\\' && index + 1 < entityDecoded.length) {
                when (val escaped = entityDecoded[index + 1]) {
                    'n' -> decoded.append('\n')
                    't' -> decoded.append('\t')
                    else -> decoded.append(escaped)
                }
                index += 2
            } else {
                decoded.append(char)
                index += 1
            }
        }
        return decoded.toString().trim()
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

    private companion object {
        val STRING_ENTRY_REGEX = Regex(
            """<string\s+name="([A-Za-z0-9_.]+)"[^>]*>(.*?)</string>""",
            RegexOption.DOT_MATCHES_ALL
        )

        /** The status card built from the published structured status, tolerant of wrapping only. */
        val STATUS_CARD_REGEX = Regex(
            """StatusMessageCard\(\s*message = editorStatus\.message,\s*""" +
                """isError = editorStatus\.kind == CloudEditorStatusKind\.ERROR\s*\)"""
        )
    }
}
