package com.muyuchat.feature.modelhub

import com.muyuchat.core.download.DownloadStatus
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelHubStatusAccessibilityContractTest {

    @Test
    fun downloadFileNameDoesNotHideTemporaryStatus() {
        val state = completedState("后续状态：已切换到新模型")
        val presentation = modelHubHeaderPresentation(state)

        assertNotNull("完成摘要应继续可见", presentation.downloadSummary)
        assertEquals("后续状态：已切换到新模型", presentation.statusMessage)
        assertNull(
            "下载摘要不得继续借用临时 status，否则后续状态会被误当成下载明细",
            presentation.downloadSummary?.statusMessage
        )
        assertEquals("后续状态：已切换到新模型", state.statusMessage)
        assertEquals(DownloadStatus.DONE, state.downloadStatus)
    }

    @Test
    fun completedSummaryCanBeDismissedWithoutClearingAuthoritativeDownloadState() {
        val state = completedState("模型已保存")
        val presentation = modelHubHeaderPresentation(
            state = state,
            dismissedCompletedDownloadKey = "task-1"
        )

        assertNull("仅当前完成任务的摘要应被页面局部收起", presentation.downloadSummary)
        assertEquals("模型已保存", presentation.statusMessage)
        assertEquals("task-1", state.downloadTaskId)
        assertEquals("model.gguf", state.downloadFileName)
        assertEquals(DownloadStatus.DONE, state.downloadStatus)
        assertEquals(ModelHubDownloadPhase.COMPLETED, state.downloadPhase)
        assertEquals(10L, state.downloadedBytes)
    }

    @Test
    fun failedSummaryStaysVisibleAndFollowUpStatusUsesItsOwnSeverity() {
        val state = completedState("已删除云端模型：Alpha").copy(
            downloadStatus = DownloadStatus.FAILED,
            downloadPhase = ModelHubDownloadPhase.EXECUTION_CHECK
        )
        val presentation = modelHubHeaderPresentation(
            state = state,
            dismissedCompletedDownloadKey = "task-1"
        )

        assertNotNull("失败摘要不能被完成态 dismiss 隐藏", presentation.downloadSummary)
        assertFalse(presentation.canDismissDownloadSummary)
        assertEquals("已删除云端模型：Alpha", presentation.statusMessage)
        assertFalse("后续成功状态不能被旧下载失败染红", presentation.statusIsError)
        assertTrue(
            "错误态必须来自发布端的结构化标记",
            modelHubStatusPresentation(
                message = "本机执行检查失败：缺少组件",
                publishedStatus = ModelHubStatus(
                    kind = ModelHubStatusKind.ERROR,
                    message = "本机执行检查失败：缺少组件"
                )
            ).kind == ModelHubStatusKind.ERROR
        )
    }

    @Test
    fun statusSeverityComesFromThePublishedKindNotFromTheCopy() {
        val chineseFailure = "本机执行检查失败：缺少组件"
        val englishFailure = "Local execution check failed: missing components"

        // 同一份结构化标记在两种语言下都必须判为错误态：判据不能是文案本身。
        assertTrue(
            "中文失败文案",
            modelHubStatusPresentation(
                message = chineseFailure,
                publishedStatus = ModelHubStatus(ModelHubStatusKind.ERROR, chineseFailure)
            ).kind == ModelHubStatusKind.ERROR
        )
        assertTrue(
            "英文失败文案同样按结构化标记判定",
            modelHubStatusPresentation(
                message = englishFailure,
                publishedStatus = ModelHubStatus(ModelHubStatusKind.ERROR, englishFailure)
            ).kind == ModelHubStatusKind.ERROR
        )
        // 文案里带错误词但发布端没有标记：不得再按字面猜测。
        assertFalse(
            "没有结构化标记时不得从文案反推错误态",
            modelHubStatusPresentation(message = chineseFailure).kind == ModelHubStatusKind.ERROR
        )
        // 旧句子发布的严重度不得继承给后来的新句子。
        assertFalse(
            "发布标记必须与当前句子对应",
            modelHubStatusPresentation(
                message = "已保存并加载云端推理模型：Alpha",
                publishedStatus = ModelHubStatus(ModelHubStatusKind.ERROR, chineseFailure)
            ).kind == ModelHubStatusKind.ERROR
        )
        // 成功态也来自标记，而不是从"已保存"这类词面推断。
        assertTrue(
            "成功标记独立于文案",
            modelHubStatusPresentation(
                message = "Saved and loaded cloud model: Alpha",
                publishedStatus = ModelHubStatus(ModelHubStatusKind.SUCCESS, "Saved and loaded cloud model: Alpha")
            ).kind == ModelHubStatusKind.SUCCESS
        )
    }

    @Test
    fun deleteActionNamesIncludeTheCloudTargetName() {
        val model = CloudModelUiItem(
            id = "cloud-1",
            kind = "CHAT",
            displayName = "Alpha 云端推理",
            providerName = "OpenAI-compatible",
            protocolLabel = "OpenAI",
            modelName = "alpha-model",
            baseUrl = "https://example.test/v1"
        )

        assertTrue(cloudModelDeleteActionLabel(model).contains("Alpha 云端推理"))
    }

    @Test
    fun deleteActionNamesIncludeLocalTargetNames() {
        // 纯函数只暴露未本地化的目标名（稳定信号）；动作短语在 composable 边缘用资源拼装，
        // 所以这里钉住“目标名原样传递 + 空名归一”，而不是钉住某一种语言的整句文案。
        assertEquals("Local Alpha", localModelDeleteActionLabel("  Local Alpha  "))
        assertEquals("Image Alpha", localImageModelDeleteActionLabel("Image Alpha"))
        assertEquals("", localModelDeleteActionLabel("   "))
        assertEquals("", localImageModelDeleteActionLabel("\t\n"))
    }

    @Test
    fun deleteActionPhrasesKeepTheTargetNameInBothLanguages() {
        // 名称必须念出目标名：两侧资源的短语都要带 %1$s 占位符，英文集漏了就只剩动作词。
        listOf(
            "feature/modelhub/src/main/res/values/strings_modelh_local_models_section.xml",
            "feature/modelhub/src/main/res/values-en/strings_modelh_local_models_section.xml"
        ).forEach { path ->
            val copy = resourceSource(path)
            listOf(
                "local_models_section_delete_model_action",
                "local_models_section_delete_image_action"
            ).forEach { name ->
                val phrase = copy
                    .substringAfter("<string name=\"$name\">")
                    .substringBefore("</string>")
                assertTrue(
                    "$path 的 $name 必须保留 $targetNamePlaceholder 目标名占位符",
                    phrase.contains(targetNamePlaceholder)
                )
            }
        }
    }

    @Test
    fun touchedSourcesUseTargetAwareDeleteNamesAndKeepDecorativeIconsSilent() {
        val cloud = sourceFile("CloudModelsSection.kt")
        val local = sourceFile("LocalModelsSection.kt")

        // The button owns the normal tint so its disabled tint can reach the decorative glyph.
        // Keep the same 18dp optical size and target-aware names while preventing tint bypasses.
        // 资源化后动作短语进 res/values、目标名仍是纯函数返回值，两者在 composable 边缘拼装；
        // 判据由「源码含中文」升级为「资源反查到短语 + 源码按同一短语拼装 + 按钮引用该拼装结果」。
        val cloudDeletePhrase = "删除云端模型：" + targetNamePlaceholder
        val cloudDeletePhraseResources = resourceNamesWithDefaultText(cloudDeletePhrase)
        assertTrue(
            "默认资源集里必须存在文案为「$cloudDeletePhrase」的删除动作资源",
            cloudDeletePhraseResources.isNotEmpty()
        )
        val cloudDeletePhraseAlternatives = cloudDeletePhraseResources.joinToString("|") { Regex.escape(it) }
        assertTrue(
            "云端删除动作名称必须由「资源短语 + cloudModelDeleteActionLabel(model) 目标名」拼装",
            Regex(
                """val deleteActionDescription = stringResource\(\s*R\.string\.(?:$cloudDeletePhraseAlternatives)\s*,\s*cloudModelDeleteActionLabel\(model\)"""
            ).containsMatchIn(cloud)
        )
        assertDeleteActionInheritsButtonTint(cloud, "deleteActionDescription")
        assertTrue(
            "删除按钮必须引用上面的拼装结果，而不是另写一条字面量",
            cloud.contains("contentDescription = deleteActionDescription,")
        )
        assertTrue(cloud.contains("Icon(McaIcons.Edit, contentDescription = null"))
        assertFalse(cloud.contains("contentDescription = \"删除云端模型\""))

        assertTrue(local.contains("McaIcons.Delete,"))
        // 删除按钮的无障碍名称必须由「目标种类 + 运行时目标名 + 资源短语」拼装：
        // 钉住调用式与三个短语资源，英文界面下不会退回中文名。
        assertTrue(
            local.contains(
                "contentDescription = localDeleteActionDescription(LocalDeleteActionTarget.CHAT_MODEL, model.displayName)"
            )
        )
        assertTrue(local.contains("R.string.local_models_section_delete_model_action"))
        assertTrue(local.contains("R.string.local_models_section_delete_image_action"))
        assertTrue(local.contains("R.string.local_models_section_unnamed_model"))
        assertDeleteActionInheritsButtonTint(
            local,
            "localDeleteActionDescription(LocalDeleteActionTarget.CHAT_MODEL, model.displayName)"
        )
        assertDeleteActionInheritsButtonTint(
            local,
            "localDeleteActionDescription(LocalDeleteActionTarget.IMAGE_MODEL, model.displayName)"
        )
        assertTrue(local.contains("Icon(McaIcons.CheckCircle, contentDescription = null"))
        assertFalse(local.contains("contentDescription = \"删除本地模型\""))
        assertFalse(local.contains("contentDescription = \"删除本地图像生成引擎\""))
        // 反向核对两条本地短语资源的默认语言文案，确保上面的资源名不是空壳引用。
        listOf(
            "删除本地模型：" + targetNamePlaceholder,
            "删除本地图像生成引擎：" + targetNamePlaceholder
        ).forEach { phrase ->
            val resources = resourceNamesWithDefaultText(phrase)
            assertTrue("默认资源集里必须存在文案为「$phrase」的资源", resources.isNotEmpty())
            assertTrue(
                "LocalModelsSection.kt 必须引用文案为「$phrase」的资源之一",
                resources.any { name -> local.contains("R.string.$name") }
            )
        }
        // 收口整个写集：contentDescription 不得再等于任何中文字面量（比逐句点名的反例更强）。
        listOf(cloud to "CloudModelsSection.kt", local to "LocalModelsSection.kt").forEach { (source, name) ->
            assertFalse(
                "$name 的 contentDescription 不得再使用中文字面量",
                Regex("""contentDescription\s*=\s*"[^"]*[\u4e00-\u9fff]""").containsMatchIn(source)
            )
        }
    }

    @Test
    fun cloudModelSwitchesExposeTheirVisibleActionName() {
        val cloud = sourceFile("CloudModelsSection.kt")
        // 文案已搬进 res/values：判据从「源码含这句中文」换成「源码引用了文案等于这句的资源」，
        // 由默认资源反查驱动，两边必须同时成立，比原来的字面量包含更严。
        listOf("启用云端模型", "支持工具调用", "推理模型", "流式输出", "支持图片输入").forEach { name ->
            assertContentDescriptionUsesDefaultTextResource(cloud, "CloudModelsSection.kt", name)
        }
        // 覆盖新增开关：文件里每个 McaSwitch 都必须在自己的实参内带上非空 contentDescription。
        val switchArguments = callArgumentTexts(cloud, "McaSwitch")
        assertTrue("CloudModelsSection.kt 必须至少有一个云端开关", switchArguments.isNotEmpty())
        switchArguments.forEachIndexed { index, arguments ->
            assertTrue(
                "第 ${index + 1} 个云端开关必须通过资源提供可见动作名",
                Regex("""contentDescription\s*=\s*stringResource\(\s*R\.string\.[A-Za-z0-9_]+""")
                    .containsMatchIn(arguments)
            )
        }
    }

    @Test
    fun touchedSourcesDoNotIntroduceEmptyClickHandlers() {
        val screen = sourceFile("ModelHubScreen.kt")
        val sources = listOf(
            screen,
            sourceFile("CloudModelsSection.kt"),
            sourceFile("LocalModelsSection.kt"),
            sourceFile("MarketAndDownloads.kt")
        )
        val emptyClick = Regex("""onClick\s*=\s*\{\s*\}""")

        sources.forEach { source ->
            assertFalse("受控写集内不得新增空点击", emptyClick.containsMatchIn(source))
        }
        assertTrue(screen.contains("dismissedCompletedDownloadKey = it"))
        assertTrue(screen.contains("presentation.statusMessage?.let"))
        assertFalse(
            Regex("""if\s*\(\s*state\.downloadFileName\s*==\s*null\s*\)\s*\{""")
                .containsMatchIn(screen)
        )
        assertTrue(screen.contains("StatusMessageCard(message = message, isError = presentation.statusIsError)"))
    }

    @Test
    fun marketTagsUseStaticLabelsWithoutReplacingRealActions() {
        val source = sourceFile("MarketAndDownloads.kt")

        assertFalse("Market tags must not use a clickable AssistChip", source.contains("AssistChip"))
        assertTrue(source.contains("tags.forEach { tag -> StaticStatusTag(tag.substringAfter(':')) }"))

        val tagBody = source
            .substringAfter("private fun StaticStatusTag")
            .substringBefore("@Composable")
        assertFalse("StaticStatusTag must not accept an onClick", tagBody.contains("onClick"))
        assertFalse("StaticStatusTag must not add a card layer", tagBody.contains("Card("))
        assertFalse("StaticStatusTag must not add a shadow", tagBody.contains("shadowElevation"))
        assertFalse("StaticStatusTag must not introduce an accent color", tagBody.contains("primary"))
        assertFalse("StaticStatusTag must not introduce an accent color", tagBody.contains("secondary"))
        assertTrue(tagBody.contains("MaterialTheme.colorScheme.surfaceVariant"))
        assertTrue(tagBody.contains("heightIn(min = 32.dp)"))
        assertTrue(tagBody.contains("padding(horizontal = 16.dp"))
        assertFalse(tagBody.contains("heightIn(min = 48.dp)"))
        assertTrue(tagBody.contains("MaterialTheme.typography.labelLarge"))

        // RecommendedModelCard owns the real actions after the earlier file split. Keep the tag
        // checks on MarketAndDownloads and inspect its delegated card for actions. The detail and
        // compact views now share one action row, so `canDownload` reaches it through the shared
        // card state; that state itself must still come from the real download-access decision.
        val actions = sourceFile("RecommendedModelCard.kt")
        assertTrue(actions.contains("McaButton(style = McaButtonStyle.Outlined, onClick = onShowFiles"))
        assertTrue(actions.contains("enabled = enabled && state.canDownload"))
        assertTrue(
            "主操作的可下载性必须来自真实下载准入，而不是在 UI 层另算",
            actions.contains("recommendationDownloadAccess(")
        )
        assertTrue(actions.contains("canDownload = downloadAccess.canDownload"))
        // 「打开页面」仍是真实动作：名称经局部变量从默认资源取（文案反查确认仍是这句），
        // 回调仍是 onOpenPage；判据落在结构位置上，不依赖源码里是否还留着中文。
        val openPageLabelResources = resourceNamesWithDefaultText("打开页面")
        assertTrue("默认资源集里必须存在文案为「打开页面」的资源", openPageLabelResources.isNotEmpty())
        assertTrue(
            "“打开页面”按钮必须从文案等于「打开页面」的资源取名称，并保留真实回调",
            openPageLabelResources.any { name ->
                Regex("""val openPageLabel = stringResource\(R\.string\.${Regex.escape(name)}\)""")
                    .containsMatchIn(actions) &&
                    Regex(
                        """McaIconButton\(\s*contentDescription = openPageLabel,\s*onClick = onOpenPage"""
                    ).containsMatchIn(actions)
            }
        )
        assertTrue(
            Regex("""McaButton\(style = McaButtonStyle\.Primary,\s*onClick = onDownload,\s*enabled = enabled && state\.canDownload""")
                .containsMatchIn(actions)
        )
    }

    private fun assertDeleteActionInheritsButtonTint(source: String, actionLabel: String) {
        val action = source.substringAfter("contentDescription = $actionLabel,")
        val header = action.substringBefore(") {")
        assertTrue(header.contains("glyphSize = McaIconSize.S"))
        assertTrue(header.contains("tint = MaterialTheme.colorScheme.onSurfaceVariant"))
        val glyph = requireNotNull(
            Regex("""Icon\(([\s\S]*?)\n\s*\)""").find(action.substringAfter(") {"))
        ).groupValues[1]
        assertTrue(glyph.contains("McaIcons.Delete,"))
        assertTrue(glyph.contains("contentDescription = null"))
        assertTrue(glyph.contains("modifier = Modifier.size(McaIconSize.S)"))
        assertFalse("delete glyph must inherit the button's disabled tint", glyph.contains("tint ="))
    }

    private fun completedState(statusMessage: String): ModelHubUiState = ModelHubUiState(
        downloadTaskId = "task-1",
        downloadFileName = "model.gguf",
        downloadedBytes = 10L,
        downloadTotalBytes = 10L,
        downloadStatus = DownloadStatus.DONE,
        downloadPhase = ModelHubDownloadPhase.COMPLETED,
        statusMessage = statusMessage
    )

    /** 「%1$s」占位符：拆开拼装，避免写进字符串模板时被当成插值。 */
    private val targetNamePlaceholder: String = "%1" + '$' + "s"

    /** 一条 `<string name="…">…</string>`；正文允许跨行，避免长句被换行后漏检。 */
    private val stringEntryPattern = Regex(
        """<string\s+name="([A-Za-z0-9_]+)"[^>]*>(.*?)</string>""",
        RegexOption.DOT_MATCHES_ALL
    )

    private fun sourceFile(fileName: String): String =
        resourceSource("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/$fileName")

    /**
     * 模块默认资源集（`src/main/res/values` 下的 XML 文件）里的全部 `name → 默认语言文案` 条目。
     *
     * 资源化之后中文只活在这里，所以「界面念得出这句话」必须先由资源反查，再回源码找引用。
     */
    private fun defaultResourceEntries(): List<Pair<String, String>> {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (directory != null) {
            val candidate = File(directory, "feature/modelhub/src/main/res/values")
            if (candidate.isDirectory) {
                val files = candidate
                    .listFiles { file -> file.isFile && file.name.endsWith(".xml") }
                    .orEmpty()
                    .sortedBy { it.name }
                assertTrue("modelhub 默认资源集必须至少含一个 XML 文件", files.isNotEmpty())
                return files.flatMap { file ->
                    stringEntryPattern.findAll(file.readText(Charsets.UTF_8))
                        .map { match -> match.groupValues[1] to match.groupValues[2] }
                        .toList()
                }
            }
            directory = directory.parentFile
        }
        error("Unable to locate feature/modelhub/src/main/res/values")
    }

    /** 按默认语言原文反查资源名；同一句文案可能有多份资源，因此返回全部候选。 */
    private fun resourceNamesWithDefaultText(text: String): List<String> =
        defaultResourceEntries()
            .filter { (_, value) -> value == text }
            .map { (name, _) -> name }
            .distinct()

    /**
     * 断言 [source] 的 `contentDescription` 由「文案等于 [expectedText] 的默认资源」提供。
     *
     * 同时钉住两件事：资源条目本身仍是这句文案（英文集漏翻/改名会先在这里暴露），源码的
     * contentDescription 位置确实引用了其中任意一份（允许同句多资源）。
     */
    private fun assertContentDescriptionUsesDefaultTextResource(
        source: String,
        sourceName: String,
        expectedText: String
    ) {
        val names = resourceNamesWithDefaultText(expectedText)
        assertTrue(
            "$sourceName：默认资源集里找不到文案为「$expectedText」的 string 资源",
            names.isNotEmpty()
        )
        val alternatives = names.joinToString("|") { Regex.escape(it) }
        assertTrue(
            "$sourceName：文案为「$expectedText」的资源（${names.joinToString()}）必须被 contentDescription 引用",
            Regex("""contentDescription\s*=\s*stringResource\(\s*R\.string\.(?:$alternatives)\s*[,)]""")
                .containsMatchIn(source)
        )
    }

    /** 取出源码里每个 `[callName](…)` 调用的实参文本，按括号配对切分以容忍嵌套调用。 */
    private fun callArgumentTexts(source: String, callName: String): List<String> {
        val opener = Regex(Regex.escape(callName) + """\(""")
        return opener.findAll(source).map { match ->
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
    }

    private fun resourceSource(relativePath: String): String {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (directory != null) {
            val candidate = File(directory, relativePath)
            if (candidate.isFile) return candidate.readText(Charsets.UTF_8)
            directory = directory.parentFile
        }
        error("Unable to locate file: $relativePath")
    }
}
