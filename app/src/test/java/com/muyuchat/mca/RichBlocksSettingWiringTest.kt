package com.muyuchat.mca

import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.mca.presentation.settingsUiState
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 富文本块开关的端到端接线合同（设置 → MainUiState → 字段权威 → SettingsUiState / ChatUiState）。
 *
 * 纯 JVM：状态投影与字段权威可在离线断言；Compose 设置卡与开关只做源码锚点，真机视觉另行验证。
 */
class RichBlocksSettingWiringTest {

    @Test
    fun `the display flag defaults on in state`() {
        assertTrue(MainUiState().richBlocksEnabled)
        assertTrue(MainUiState().toChatToolSettingsFields().richBlocksEnabled)
    }

    @Test
    fun `the fields authority writes and merges only the display flag`() {
        val off = MainUiState(richBlocksEnabled = false)
        val fields = off.toChatToolSettingsFields()

        assertFalse(fields.richBlocksEnabled)
        val merged = fields.mergeInto(off.copy(richBlocksEnabled = true))
        assertFalse(merged.richBlocksEnabled)
        // 未授权字段保持快照值，不会被 fields 对象意外改写。
        assertTrue(merged.chatLocalToolsEnabled)
    }

    @Test
    fun `chat projection forwards the switch into ChatUiState`() {
        assertFalse(projectChat(MainUiState(richBlocksEnabled = false)).richBlocksEnabled)
        assertTrue(projectChat(MainUiState(richBlocksEnabled = true)).richBlocksEnabled)
    }

    @Test
    fun `settings projection forwards the switch into SettingsUiState`() {
        assertFalse(MainUiState(richBlocksEnabled = false).settingsUiState().richBlocksEnabled)
        assertTrue(MainUiState(richBlocksEnabled = true).settingsUiState().richBlocksEnabled)
    }

    @Test
    fun `the settings card and its callback chain are wired`() {
        val card = repoFile(
            "feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsLogsPrivacyScreens.kt"
        ).readText()
        // 卡片必须真的接上开关状态与回调，而不只是「这里有个函数被调用」。
        assertTrue(card.contains("RichBlocksCard("))
        assertTrue("卡片必须把显示开关接到 state.richBlocksEnabled", card.contains("enabled = state.richBlocksEnabled"))
        assertTrue(
            "卡片必须把开关回调接到 onRichBlocksEnabledChanged",
            card.contains("onEnabledChanged = onRichBlocksEnabledChanged")
        )

        // 文案已资源化：中文搬进 `res/values` 下的 xml，代码里只剩 stringResource(R.string.xxx)。
        // 只钉 id 会放过文案被改写，只钉中文会逼文案回到源码 —— 两个都断言才守住这条合同。
        assertStringBackedReference(card, expectedText = "富文本块显示", resDir = SETTINGS_VALUES)
        assertStringBackedReference(card, expectedText = "脚本与样式永不执行", resDir = SETTINGS_VALUES)
        assertStringBackedReference(card, expectedText = "查看原文", resDir = SETTINGS_VALUES)

        val hub = repoFile("feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsScreens.kt").readText()
        assertTrue(hub.contains("onRichBlocksEnabledChanged: (Boolean) -> Unit"))
        assertTrue(hub.contains("onRichBlocksEnabledChanged = onRichBlocksEnabledChanged"))

        // The settings-tab call moved to its own composable under EX-001.
        val activity = repoFile("app/src/main/java/com/muyuchat/mca/McaSettingsTab.kt").readText()
        assertTrue(
            activity.contains(
                "onRichBlocksEnabledChanged = { enabled -> viewModel.setRichBlocksEnabled(enabled) }"
            )
        )
    }

    @Test
    fun `the view model delegate persists and writes through the reviewed authority`() {
        val delegate = repoFile("app/src/main/java/com/muyuchat/mca/MainViewModelChatDisplayDelegates.kt").readText()
        assertTrue(delegate.contains("fun MainViewModel.setRichBlocksEnabled(enabled: Boolean)"))
        assertTrue(delegate.contains("uiStateStore.current.richBlocksEnabled == enabled"))
        assertTrue(delegate.contains("GenerationPreferences.persistRichBlocksEnabled(getApplication(), enabled)"))
        assertTrue(delegate.contains("chatToolSettingsWriter.update"))
        assertTrue(delegate.contains("richBlocksEnabled = enabled"))

        val fields = repoFile("app/src/main/java/com/muyuchat/mca/ChatToolSettingsFields.kt").readText()
        assertTrue(fields.contains("val richBlocksEnabled: Boolean = snapshot.richBlocksEnabled"))
        assertTrue(fields.contains("richBlocksEnabled = richBlocksEnabled"))
    }

    @Test
    fun `bootstrap reads the persisted preference instead of a hard coded value`() {
        val bootstrap = repoFile("app/src/main/java/com/muyuchat/mca/MainUiBootstrapFactory.kt").readText()
        assertTrue(bootstrap.contains("GenerationPreferences.loadRichBlocksEnabled(application)"))
        assertTrue(bootstrap.contains("richBlocksEnabled = initialRichBlocksEnabled"))
    }

    private fun projectChat(state: MainUiState) = buildChatUiState(
        state = state,
        sessionPresentations = emptyMap(),
        timestampLocale = java.util.Locale.US,
        imageGenerationHistoryById = emptyMap(),
        assistantImageToolPermission = ChatImageToolPermissionUiState(
            available = false,
            unavailableReason = "",
            autoApproval = false,
            canChange = false
        ),        preparedImageUi = emptyMap(),
        generationParamsForChatModel = { GenerationParams() }
    )

    private fun repoFile(relative: String): File {
        var root: File? = File(System.getProperty("user.dir")).absoluteFile
        while (root != null) {
            val candidate = File(root, relative)
            if (candidate.isFile) return candidate
            root = root.parentFile
        }
        error("repo file not found: $relative from ${System.getProperty("user.dir")}")
    }

    private fun repoDir(relative: String): File {
        var root: File? = File(System.getProperty("user.dir")).absoluteFile
        while (root != null) {
            val candidate = File(root, relative)
            if (candidate.isDirectory) return candidate
            root = root.parentFile
        }
        error("repo dir not found: $relative from ${System.getProperty("user.dir")}")
    }

    /**
     * 断言「这句话仍由资源承载，而且这份源码确实引用了承载它的资源」。
     *
     * i18n 改造把界面文案搬进了 `res/values` 下的 xml，源码里只剩 `stringResource(R.string.xxx)`。
     * 只钉 `R.string.xxx` 会允许文案被改写；只钉中文又会要求字面量留在源码里。这里先在
     * [resDir] 下按中文反查出全部候选资源名（同一句文案可能在不同页面各有一份，按文本反查
     * 不依赖 `sett_` / `chat_` 之类的命名前缀），再要求 [sourceText] 引用了其中任意一份 ——
     * 两者同时成立才等价于旧的「源码里出现这句中文」，而且比它更强。
     */
    private fun assertStringBackedReference(sourceText: String, expectedText: String, resDir: String) {
        val candidates = localizedStrings(resDir)
            .filterValues { text -> text.contains(expectedText) }
            .keys
        assertTrue(
            "$resDir 下没有任何字符串资源的正文含「$expectedText」：文案可能被改写，或资源被删/被挪走",
            candidates.isNotEmpty()
        )
        assertTrue(
            "「$expectedText」由 ${candidates.joinToString()} 承载，但这份源码没有引用其中任何一份 R.string.<name>",
            candidates.any { name -> sourceText.contains("R.string.$name") }
        )
    }

    /**
     * 读出 [resDir] 下所有 `values` 目录内 xml 文件的 `<string name="…">正文</string>`。
     *
     * 正文保留 XML 实体与转义原样，够用于「含某段中文」的判断。用 `<string\s+name=` 而不是
     * `<string name=` 的宽松匹配，是为了不把 `<string-array>` / `<plurals>` 误当普通字符串。
     */
    private fun localizedStrings(resDir: String): Map<String, String> {
        val dir = repoDir(resDir)
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".xml", ignoreCase = true) }
            ?.sortedBy { it.name }
        require(!files.isNullOrEmpty()) { "$resDir 下没有任何 .xml 文件；资源目录可能被移动或改名" }
        val entries = linkedMapOf<String, String>()
        for (file in files) {
            for (match in STRING_ENTRY.findAll(file.readText())) {
                entries[match.groupValues[1]] = match.groupValues[2]
            }
        }
        return entries
    }

    private companion object {
        /** 设置页卡片所在模块的默认（中文）资源目录。 */
        const val SETTINGS_VALUES = "feature/settings/src/main/res/values"

        val STRING_ENTRY = Regex(
            """<string\s+name="([^"]+)"[^>]*>(.*?)</string>""",
            RegexOption.DOT_MATCHES_ALL
        )
    }
}
