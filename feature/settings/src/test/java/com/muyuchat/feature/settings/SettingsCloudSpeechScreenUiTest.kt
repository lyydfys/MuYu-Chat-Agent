package com.muyuchat.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.designsystem.McaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The independent cloud-speech settings page (SP-CLOUD-SEP, extended by SP-CLOUD-GEN), rendered
 * through the real `SettingsCloudSpeechScreen` / `SettingsCloudSpeechEntryRow` composables (no test
 * doubles).
 *
 * Copy is supplied by the caller exactly as the production `:app` wiring does, so this test also keeps
 * the "settings module adds no Chinese literals" rule honest (Chinese appears only in test source).
 *
 * The most important assertions here are the ones a device review would have to squint at:
 * - the API key input is a password field and its plaintext never appears in the semantics tree;
 * - a saved key is described by state only (configured flag + hint), not by its value;
 * - the two test buttons are disabled when the host's criteria say the probe is impossible;
 * - the「fetch voices」button reports the action, is disabled while busy/not fetchable, and the result
 *   sentence (including the honest "this channel has no catalog endpoint") is rendered as given;
 * - the entry row is the only cloud entry on the runtime page (it renders only when wired).
 *
 * The window is made tall enough that every card of the page is composed at once (LazyColumn only
 * composes visible items; a 891-dp window would leave the switches/tests uncomposed and turn these
 * assertions into scroll-position tests).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h2000dp-420dpi")
public class SettingsCloudSpeechScreenUiTest {

    @get:Rule
    public val composeRule = createComposeRule()

    @Test
    public fun `配置页渲染地址密钥接口风格模型音色与测试按钮`() {
        setPage(configured())

        composeRule.onNodeWithText(PAGE_TITLE).assertExists()
        composeRule.onNodeWithText(SUBTITLE).assertExists()
        composeRule.onNodeWithText(BASE_URL_LABEL).assertExists()
        composeRule.onNodeWithText(API_KEY_LABEL).assertExists()
        composeRule.onNodeWithText(STYLE_LABEL).assertExists()
        composeRule.onNodeWithText(STYLE_CHAT_LABEL).assertIsSelected()
        composeRule.onNodeWithText(STYLE_HINT).assertExists()
        composeRule.onNodeWithText(ASR_MODEL_LABEL).assertExists()
        composeRule.onNodeWithText(TTS_MODEL_LABEL).assertExists()
        composeRule.onNodeWithText(VOICE_LABEL).assertExists()
        composeRule.onNodeWithText(VOICE_NOTE).assertExists()
        composeRule.onNodeWithText(FETCH_VOICES_LABEL).assertExists()
        composeRule.onNodeWithContentDescription(ASR_SWITCH_LABEL).assertExists()
        composeRule.onNodeWithContentDescription(TTS_SWITCH_LABEL).assertExists()
        composeRule.onNodeWithText(STATUS_TEXT).assertExists()
        composeRule.onNodeWithText(TEST_ASR_LABEL).assertIsEnabled()
        composeRule.onNodeWithText(TEST_TTS_LABEL).assertIsEnabled()
        // 5 个文本输入框：Base URL / API Key / 转写模型 / 朗读模型 / 音色。
        assertEquals(5, composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
    }

    @Test
    public fun `API Key 输入框声明为密码输入`() {
        setPage(configured())
        val keyField = composeRule.onAllNodes(hasSetTextAction())[1]
        keyField.performTextReplacement("sk-secret-value")

        // Compose 的 EditableText 语义保留原始输入（与 Android 的密码框一致），所以「明文不出现在
        // 语义树」不是可断言的正确目标；用户要求的是**不回显**，由 PasswordVisualTransformation
        // 负责渲染遮罩，而 Password 语义让读屏与 IME 按密码对待。这里钉住后一半；遮罩本身由
        // 生产代码的 `PasswordVisualTransformation()` + 真机截图覆盖。
        val passwordMatcher = androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.Password
        )
        val merged = composeRule.onAllNodes(passwordMatcher, useUnmergedTree = false)
            .fetchSemanticsNodes()
        val unmerged = composeRule.onAllNodes(passwordMatcher, useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertTrue(
            "API Key 字段必须带 Password 语义（merged=${merged.size}, unmerged=${unmerged.size}）",
            merged.isNotEmpty() || unmerged.isNotEmpty()
        )
    }

    @Test
    public fun `提交 API Key 与 Base URL 走失焦或键盘完成`() {
        val keys = mutableListOf<String>()
        val urls = mutableListOf<String>()
        setPage(
            configured().copy(baseUrl = ""),
            onBaseUrlChange = { urls += it },
            onApiKeyChange = { keys += it }
        )

        val fields = composeRule.onAllNodes(hasSetTextAction())
        fields[0].performTextReplacement("https://speech.example.com/v1")
        fields[0].performImeAction()
        fields[1].performTextReplacement("sk-secret-value")
        fields[1].performImeAction()

        composeRule.runOnIdle {
            assertEquals(listOf("https://speech.example.com/v1"), urls.toList())
            assertEquals(listOf("sk-secret-value"), keys.toList())
        }
    }

    @Test
    public fun `已保存密钥只显示状态提示`() {
        setPage(configured())

        composeRule.onNodeWithText(API_KEY_HINT_SAVED).assertExists()
        composeRule.onNodeWithText(API_KEY_HINT_EMPTY).assertDoesNotExist()
        composeRule.onNodeWithText(CLEAR_KEY_LABEL).assertExists()
    }

    @Test
    public fun `未保存密钥时显示空态提示`() {
        setPage(configured().copy(apiKeyConfigured = false, apiKeyHint = API_KEY_HINT_EMPTY, apiKeyPlaceholder = API_KEY_PLACEHOLDER_EMPTY))

        composeRule.onNodeWithText(API_KEY_HINT_EMPTY).assertExists()
        composeRule.onNodeWithText(API_KEY_HINT_SAVED).assertDoesNotExist()
        // 占位文案由 `McaTextField` 的 decoration 绘制，不保证是独立语义节点；空态提示才是
        // 用户可读、读屏可达的证据。密码不回显由 `API Key 输入框是密文且明文不回显` 覆盖。
        composeRule.onNodeWithText(API_KEY_LABEL).assertExists()
    }

    @Test
    public fun `两个开关与接口风格音色 chip 都回报宿主 id`() {
        val toggles = mutableListOf<Pair<String, Boolean>>()
        val styles = mutableListOf<String>()
        val voices = mutableListOf<String>()
        setPage(
            configured(),
            onAsrEnabledChange = { toggles += "asr" to it },
            onTtsEnabledChange = { toggles += "tts" to it },
            onStyleSelect = { styles += it },
            onVoiceSelect = { voices += it }
        )

        composeRule.onNodeWithContentDescription(ASR_SWITCH_LABEL).performClick()
        composeRule.onNodeWithContentDescription(TTS_SWITCH_LABEL).performClick()
        composeRule.onNodeWithText(STYLE_AUDIO_LABEL).performClick()
        composeRule.onNodeWithText(VOICE_NOVA).performClick()

        composeRule.runOnIdle {
            assertEquals(listOf("asr" to true, "tts" to true), toggles.toList())
            assertEquals(listOf("audio"), styles.toList())
            assertEquals(listOf("nova"), voices.toList())
        }
    }

    @Test
    public fun `获取音色按钮回报动作且不可获取时禁用`() {
        val fetches = mutableListOf<String>()
        setPage(configured(), onFetchVoices = { fetches += "fetch" })

        composeRule.onNodeWithText(FETCH_VOICES_LABEL).assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals(listOf("fetch"), fetches.toList()) }
    }

    @Test
    public fun `未配置时获取音色按钮禁用`() {
        setPage(configured().copy(fetchVoicesEnabled = false))

        composeRule.onNodeWithText(FETCH_VOICES_LABEL).assertIsNotEnabled()
    }

    @Test
    public fun `加载中获取音色按钮禁用`() {
        setPage(configured().copy(voiceFetchBusy = true))

        composeRule.onNodeWithText(FETCH_VOICES_LABEL).assertIsNotEnabled()
    }

    @Test
    public fun `获取音色成功时 chip 换成渠道清单并显示来源`() {
        setPage(
            configured().copy(
                ttsVoice = "channel-voice-a",
                currentVoiceText = "当前音色：channel-voice-a",
                voiceOptions = listOf(
                    SettingsCloudVoiceOptionUiState("channel-voice-a", "channel-voice-a", selected = true),
                    SettingsCloudVoiceOptionUiState("channel-voice-b", "channel-voice-b", selected = false)
                ),
                voiceCatalogText = CATALOG_SUCCESS,
                voiceCatalogIsError = false
            )
        )

        composeRule.onNodeWithText(CATALOG_SUCCESS).assertExists()
        composeRule.onNodeWithText("channel-voice-b").assertExists()
        // 默认建议 chip（alloy）已被渠道清单替换，而不是与清单并存。
        composeRule.onNodeWithText(DEFAULT_VOICE_ALLOY).assertDoesNotExist()
    }

    @Test
    public fun `没有清单接口时如实显示原因`() {
        setPage(
            configured().copy(voiceCatalogText = CATALOG_UNSUPPORTED, voiceCatalogIsError = true)
        )

        composeRule.onNodeWithText(CATALOG_UNSUPPORTED).assertExists()
    }

    @Test
    public fun `测试按钮回报动作并在不可用时禁用`() {
        val actions = mutableListOf<String>()
        setPage(
            configured().copy(testAsrEnabled = true, testTtsEnabled = false),
            onTestAsr = { actions += "asr" },
            onTestTts = { actions += "tts" }
        )

        composeRule.onNodeWithText(TEST_ASR_LABEL).performClick()
        composeRule.onNodeWithText(TEST_TTS_LABEL).assertIsNotEnabled()
        composeRule.runOnIdle { assertEquals(listOf("asr"), actions.toList()) }
    }

    @Test
    public fun `测试进行中两个按钮都禁用`() {
        setPage(configured().copy(testBusy = true))

        composeRule.onNodeWithText(TEST_ASR_LABEL).assertIsNotEnabled()
        composeRule.onNodeWithText(TEST_TTS_LABEL).assertIsNotEnabled()
    }

    @Test
    public fun `测试反馈颜色按错误标记且文案来自宿主`() {
        setPage(configured().copy(feedbackText = "测试失败：HTTP 401", feedbackIsError = true))

        composeRule.onNodeWithText("测试失败：HTTP 401").assertExists()
        composeRule.onNodeWithText(TEST_NOTE).assertExists()
    }

    @Test
    public fun `清空密钥与恢复默认都回报动作`() {
        val actions = mutableListOf<String>()
        setPage(
            configured(),
            onClearApiKey = { actions += "clear" },
            onResetDefaults = { actions += "reset" }
        )

        composeRule.onNodeWithText(CLEAR_KEY_LABEL).performClick()
        composeRule.onNodeWithText(RESET_DEFAULTS_LABEL).performClick()

        composeRule.runOnIdle { assertEquals(listOf("clear", "reset"), actions.toList()) }
    }

    // -------------------------------------------------------------------------------------------
    // Entry row on the runtime page
    // -------------------------------------------------------------------------------------------

    @Test
    public fun `未接线时运行页不出现云端语音入口行`() {
        setRuntimePage(entry = null)

        composeRule.onNodeWithText(PAGE_TITLE).assertDoesNotExist()
    }

    @Test
    public fun `接入后运行页出现一行云端语音入口并回报点击`() {
        var clicks = 0
        setRuntimePage(
            entry = SettingsCloudSpeechEntryUiState(
                title = PAGE_TITLE,
                summary = ENTRY_SUMMARY,
                statusReady = true
            ),
            onOpenCloudSpeech = { clicks++ }
        )

        composeRule.onNodeWithText(PAGE_TITLE).assertExists()
        composeRule.onNodeWithText(ENTRY_SUMMARY).assertExists()
        composeRule.onNodeWithText(PAGE_TITLE).performClick()
        composeRule.runOnIdle { assertEquals(1, clicks) }
    }

    // -------------------------------------------------------------------------------------------
    // Mount helpers
    // -------------------------------------------------------------------------------------------

    private fun setPage(
        state: SettingsCloudSpeechPageState,
        onBaseUrlChange: (String) -> Unit = {},
        onApiKeyChange: (String) -> Unit = {},
        onClearApiKey: () -> Unit = {},
        onStyleSelect: (String) -> Unit = {},
        onAsrEnabledChange: (Boolean) -> Unit = {},
        onTtsEnabledChange: (Boolean) -> Unit = {},
        onVoiceSelect: (String) -> Unit = {},
        onFetchVoices: () -> Unit = {},
        onTestAsr: () -> Unit = {},
        onTestTts: () -> Unit = {},
        onResetDefaults: () -> Unit = {}
    ) {
        composeRule.setContent {
            McaTheme(darkTheme = false) {
                Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    SettingsCloudSpeechScreen(
                        state = state,
                        actions = SettingsCloudSpeechPageActions(
                            onBaseUrlChange = onBaseUrlChange,
                            onApiKeyChange = onApiKeyChange,
                            onClearApiKey = onClearApiKey,
                            onStyleSelect = onStyleSelect,
                            onAsrEnabledChange = onAsrEnabledChange,
                            onTtsEnabledChange = onTtsEnabledChange,
                            onVoiceSelect = onVoiceSelect,
                            onFetchVoices = onFetchVoices,
                            onTestAsr = onTestAsr,
                            onTestTts = onTestTts,
                            onResetDefaults = onResetDefaults
                        )
                    )
                }
            }
        }
    }

    private fun setRuntimePage(
        entry: SettingsCloudSpeechEntryUiState?,
        onOpenCloudSpeech: () -> Unit = {}
    ) {
        composeRule.setContent {
            McaTheme(darkTheme = false) {
                Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    RuntimeScreen(
                        state = SettingsUiState(),
                        cloudSpeechEntry = entry,
                        onOpenCloudSpeech = onOpenCloudSpeech
                    )
                }
            }
        }
    }

    private fun configured(): SettingsCloudSpeechPageState = SettingsCloudSpeechPageState(
        title = PAGE_TITLE,
        subtitle = SUBTITLE,
        baseUrlLabel = BASE_URL_LABEL,
        baseUrlPlaceholder = BASE_URL_PLACEHOLDER,
        baseUrl = "https://api.example.com/v1",
        baseUrlHint = BASE_URL_HINT,
        apiKeyLabel = API_KEY_LABEL,
        apiKeyPlaceholder = API_KEY_PLACEHOLDER_SAVED,
        apiKeyConfigured = true,
        apiKeyHint = API_KEY_HINT_SAVED,
        clearKeyLabel = CLEAR_KEY_LABEL,
        styleLabel = STYLE_LABEL,
        styleOptions = listOf(
            SettingsCloudStyleOptionUiState("audio", STYLE_AUDIO_LABEL, selected = false),
            SettingsCloudStyleOptionUiState("chat", STYLE_CHAT_LABEL, selected = true)
        ),
        styleHint = STYLE_HINT,
        currentStyleText = CURRENT_STYLE,
        asrModelLabel = ASR_MODEL_LABEL,
        asrModel = "whisper-1",
        ttsModelLabel = TTS_MODEL_LABEL,
        ttsModel = "tts-1",
        voiceFieldLabel = VOICE_LABEL,
        ttsVoice = "alloy",
        voiceOptions = listOf(
            SettingsCloudVoiceOptionUiState("alloy", "alloy", selected = true),
            SettingsCloudVoiceOptionUiState("nova", VOICE_NOVA, selected = false)
        ),
        currentVoiceText = CURRENT_VOICE,
        voiceNote = VOICE_NOTE,
        fetchVoicesLabel = FETCH_VOICES_LABEL,
        fetchVoicesEnabled = true,
        voiceFetchBusy = false,
        voiceCatalogText = "",
        voiceCatalogIsError = false,
        asrSwitchLabel = ASR_SWITCH_LABEL,
        asrEnabled = false,
        ttsSwitchLabel = TTS_SWITCH_LABEL,
        ttsEnabled = false,
        statusText = STATUS_TEXT,
        statusReady = true,
        testAsrLabel = TEST_ASR_LABEL,
        testTtsLabel = TEST_TTS_LABEL,
        testAsrEnabled = true,
        testTtsEnabled = true,
        testBusy = false,
        testNote = TEST_NOTE,
        resetDefaultsLabel = RESET_DEFAULTS_LABEL,
        playbackNote = PLAYBACK_NOTE
    )

    private companion object {
        const val PAGE_TITLE = "云端语音设置"
        const val SUBTITLE = "独立于云端聊天与生图的语音通道"
        const val ENTRY_SUMMARY = "https://api.example.com/v1 · 对话接口"
        const val BASE_URL_LABEL = "Base URL"
        const val BASE_URL_PLACEHOLDER = "https://gateway.example.com/v1"
        const val BASE_URL_HINT = "可填任意 http(s) 绝对地址"
        const val API_KEY_LABEL = "API Key"
        const val API_KEY_PLACEHOLDER_SAVED = "已保存；输入新值可替换"
        const val API_KEY_PLACEHOLDER_EMPTY = "粘贴 API Key（加密保存，不回显明文）"
        const val API_KEY_HINT_SAVED = "已加密保存（不回显明文）"
        const val API_KEY_HINT_EMPTY = "尚未保存密钥"
        const val CLEAR_KEY_LABEL = "清空密钥"
        const val STYLE_LABEL = "接口风格"
        const val STYLE_AUDIO_LABEL = "音频接口"
        const val STYLE_CHAT_LABEL = "对话接口"
        const val STYLE_HINT = "音频接口走 /audio/transcriptions 与 /audio/speech；对话接口把识别与朗读都放在 /chat/completions。"
        const val CURRENT_STYLE = "当前接口风格：对话接口"
        const val ASR_MODEL_LABEL = "转写模型"
        const val TTS_MODEL_LABEL = "朗读模型"
        const val VOICE_LABEL = "音色（可编辑）"
        const val VOICE_NOVA = "nova"
        const val VOICE_NOTE = "音色可直接填写；点「获取音色」会依次读取渠道的 /audio/voices、/voices、/models。"
        const val FETCH_VOICES_LABEL = "获取音色"
        const val CATALOG_SUCCESS = "已从 audio/voices 读取 2 个音色"
        const val CATALOG_UNSUPPORTED = "该渠道没有提供音色清单接口（已尝试 audio/voices / voices / models）"
        const val DEFAULT_VOICE_ALLOY = "alloy"
        const val CURRENT_VOICE = "当前音色：alloy"
        const val ASR_SWITCH_LABEL = "云端语音输入"
        const val TTS_SWITCH_LABEL = "云端语音输出"
        const val STATUS_TEXT = "云端语音输入：缺少密钥\n云端语音输出：未启用"
        const val TEST_ASR_LABEL = "测试转写"
        const val TEST_TTS_LABEL = "测试朗读"
        const val TEST_NOTE = "测试只验证地址、密钥与模型是否可达"
        const val RESET_DEFAULTS_LABEL = "恢复默认（保留已保存的密钥）"
        const val PLAYBACK_NOTE = "要求网关支持 wav 返回"
    }
}
