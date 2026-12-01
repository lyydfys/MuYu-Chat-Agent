package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The projection of the independent cloud-speech surfaces (SP-CLOUD-SEP / SP-CLOUD-GEN):
 *
 * 1. the single entry row on「模型与运行」([CloudSpeechSettingsProjection.projectEntry]);
 * 2. the dedicated settings page ([CloudSpeechSettingsProjection.projectPage]).
 *
 * Five rules that are hard to verify on a device:
 * - the status line names the concrete reason (missing address / missing key / invalid field / ready);
 * - the API key is projected as a boolean only — the plaintext key can never reach the UI state;
 * - the interface style chips are the two generic styles, and the current sentence states which one
 *   is used without naming a vendor;
 * - the voice chips are the discovered channel catalog when there is one, otherwise the editable
 *   default suggestions; the fetch button is gated by the same address+key criterion as a request;
 * - the two test buttons are gated by the same criteria a real request uses (minus the switch, so a
 *   user can test before enabling), and the probe result/credential error is a machine-readable flag.
 */
class CloudSpeechSettingsProjectionTest {

    private val entryCopy = CloudSpeechSettingsProjection.EntryCopy(
        title = "云端语音设置",
        summaryReadyFormat = "%1\$s · %2\$s",
        summaryMissingAddress = "尚未配置地址",
        summaryMissingKey = "缺少 API Key",
        styleAudioLabel = "音频接口",
        styleChatLabel = "对话接口",
        statusLineFormat = "%1\$s：%2\$s"
    )

    private val pageCopy = CloudSpeechSettingsProjection.PageCopy(
        title = "云端语音设置",
        subtitle = "独立于云端聊天与生图",
        baseUrlLabel = "Base URL",
        baseUrlPlaceholder = "https://gateway.example.com/v1",
        baseUrlHint = "任意 http(s) 地址",
        baseUrlHintEmpty = "还没有填写地址",
        apiKeyLabel = "API Key",
        apiKeyPlaceholderEmpty = "粘贴 API Key",
        apiKeyPlaceholderSaved = "已保存；输入新值可替换",
        apiKeyHintEmpty = "尚未保存密钥",
        apiKeyHintSaved = "已加密保存",
        clearKeyLabel = "清空密钥",
        styleLabel = "接口风格",
        styleAudioLabel = "音频接口",
        styleChatLabel = "对话接口",
        styleHint = "音频接口走 /audio/transcriptions 与 /audio/speech",
        currentStyleFormat = "当前接口风格：%1\$s",
        asrModelLabel = "转写模型",
        ttsModelLabel = "朗读模型",
        voiceFieldLabel = "音色（可编辑）",
        currentVoiceFormat = "当前音色：%1\$s",
        voiceNote = "音色可手动填写，也可从渠道获取",
        fetchVoicesLabel = "获取音色",
        asrSwitchLabel = "云端语音输入",
        ttsSwitchLabel = "云端语音输出",
        statusLineFormat = "%1\$s：%2\$s",
        stateReadyFormat = "就绪（%1\$s）",
        stateDisabled = "未启用",
        stateMissingBaseUrl = "缺少地址",
        stateMissingApiKey = "缺少密钥",
        stateInvalidModel = "模型名非法，不会启用",
        stateInvalidVoice = "音色非法，不会启用",
        testAsrLabel = "测试转写",
        testTtsLabel = "测试朗读",
        testNote = "只验证可达性",
        resetDefaultsLabel = "恢复默认",
        playbackNote = "要求 wav 返回"
    )

    private val configured = CloudSpeechConfig(
        baseUrl = "https://api.example.com/v1",
        apiKey = "sk-speech-only",
        asrEnabled = true,
        asrModel = "whisper-1",
        ttsEnabled = true,
        ttsModel = "tts-1",
        ttsVoice = "alloy"
    )

    // -------------------------------------------------------------------------------------------
    // Entry row
    // -------------------------------------------------------------------------------------------

    @Test
    fun `入口行在缺地址时说明缺地址`() {
        val entry = CloudSpeechSettingsProjection.projectEntry(configured.copy(baseUrl = ""), entryCopy)

        assertEquals(entryCopy.title, entry.title)
        assertEquals(entryCopy.summaryMissingAddress, entry.summary)
        assertFalse(entry.statusReady)
    }

    @Test
    fun `入口行在缺密钥时说明缺密钥`() {
        val entry = CloudSpeechSettingsProjection.projectEntry(configured.copy(apiKey = "  "), entryCopy)

        assertEquals(entryCopy.summaryMissingKey, entry.summary)
        assertFalse(entry.statusReady)
    }

    @Test
    fun `入口行在配置完成时给出地址与接口风格`() {
        val entry = CloudSpeechSettingsProjection.projectEntry(configured, entryCopy)

        assertEquals("https://api.example.com/v1 · 音频接口", entry.summary)
        assertTrue(entry.statusReady)
    }

    @Test
    fun `入口行按用户选择的风格显示`() {
        val entry = CloudSpeechSettingsProjection.projectEntry(
            configured.copy(
                stylePreference = CloudSpeechStylePreference.CHAT,
                interfaceStyle = CloudSpeechStyle.CHAT
            ),
            entryCopy
        )

        assertEquals("https://api.example.com/v1 · 对话接口", entry.summary)
    }

    // -------------------------------------------------------------------------------------------
    // Page: status
    // -------------------------------------------------------------------------------------------

    @Test
    fun `就绪时状态行点名模型且两路都就绪`() {
        val state = CloudSpeechSettingsProjection.projectPage(configured, pageCopy)

        assertEquals(
            "云端语音输入：就绪（whisper-1）\n云端语音输出：就绪（tts-1）",
            state.statusText
        )
        assertTrue(state.statusReady)
        assertFalse(state.statusIsError)
    }

    @Test
    fun `缺地址与缺密钥分别给出不同原因`() {
        val missingAddress = CloudSpeechSettingsProjection.projectPage(
            configured.copy(baseUrl = ""),
            pageCopy
        )
        assertTrue(missingAddress.statusText.contains("缺少地址"))
        assertFalse(missingAddress.statusText.contains("缺少密钥"))
        assertFalse(missingAddress.statusReady)

        val missingKey = CloudSpeechSettingsProjection.projectPage(
            configured.copy(apiKey = ""),
            pageCopy
        )
        assertTrue(missingKey.statusText.contains("缺少密钥"))
        assertFalse(missingKey.statusReady)
    }

    @Test
    fun `开启但字段非法时状态是错误的且说明原因`() {
        val invalidModel = CloudSpeechSettingsProjection.projectPage(
            configured.copy(asrModel = "   "),
            pageCopy
        )
        assertTrue(invalidModel.statusText.contains("模型名非法"))
        assertTrue("开关开着但配置不可用时必须标成错误", invalidModel.statusIsError)

        val invalidVoice = CloudSpeechSettingsProjection.projectPage(
            configured.copy(ttsVoice = ""),
            pageCopy
        )
        assertTrue(invalidVoice.statusText.contains("音色非法"))
        assertTrue(invalidVoice.statusIsError)
    }

    @Test
    fun `两路关闭时状态写未启用且不算错误`() {
        val state = CloudSpeechSettingsProjection.projectPage(
            configured.copy(asrEnabled = false, ttsEnabled = false),
            pageCopy
        )
        assertTrue(state.statusText.contains("未启用"))
        assertFalse("用户主动关闭不是错误", state.statusIsError)
        assertFalse(state.statusReady)
        // 配置完整时两路开关都必须可投影（这是配置页，不是“未配置就不给开关”的卡片）。
        assertFalse(state.asrEnabled)
        assertFalse(state.ttsEnabled)
    }

    // -------------------------------------------------------------------------------------------
    // Page: credential
    // -------------------------------------------------------------------------------------------

    @Test
    fun `密钥只投影为已配置布尔值绝不投影明文`() {
        val state = CloudSpeechSettingsProjection.projectPage(configured, pageCopy)

        assertTrue(state.apiKeyConfigured)
        assertEquals(pageCopy.apiKeyHintSaved, state.apiKeyHint)
        assertEquals(pageCopy.apiKeyPlaceholderSaved, state.apiKeyPlaceholder)
        // 页面状态里没有任何字段可以携带密钥：用一个简单的结构检查守住“不回显明文”。
        val serialized = state.toString()
        assertFalse("UI 状态不能包含明文密钥", serialized.contains("sk-speech-only"))
        assertNull("PageState 不应有 apiKey 字段", pageStateMemberNamedApiKey())
    }

    @Test
    fun `未保存密钥时提示为空并给出粘贴占位`() {
        val state = CloudSpeechSettingsProjection.projectPage(configured.copy(apiKey = ""), pageCopy)

        assertFalse(state.apiKeyConfigured)
        assertEquals(pageCopy.apiKeyHintEmpty, state.apiKeyHint)
        assertEquals(pageCopy.apiKeyPlaceholderEmpty, state.apiKeyPlaceholder)
        assertEquals(pageCopy.clearKeyLabel, state.clearKeyLabel)
    }

    // -------------------------------------------------------------------------------------------
    // Page: interface style
    // -------------------------------------------------------------------------------------------

    @Test
    fun `接口风格只有音频与对话两档且默认选中音频`() {
        val state = CloudSpeechSettingsProjection.projectPage(configured, pageCopy)

        assertEquals(listOf("audio", "chat"), state.styleOptions.map { it.id })
        assertEquals(listOf("audio"), state.styleOptions.filter { it.selected }.map { it.id })
        assertEquals(
            listOf("音频接口", "对话接口"),
            state.styleOptions.map { it.label }
        )
        assertEquals("当前接口风格：音频接口", state.currentStyleText)
        assertEquals(pageCopy.styleLabel, state.styleLabel)
        assertEquals(pageCopy.styleHint, state.styleHint)
    }

    @Test
    fun `选择对话接口后投影对应用户的选择`() {
        val state = CloudSpeechSettingsProjection.projectPage(
            configured.copy(
                stylePreference = CloudSpeechStylePreference.CHAT,
                interfaceStyle = CloudSpeechStyle.CHAT,
                ttsVoice = "voice-a"
            ),
            pageCopy
        )

        assertEquals(listOf("chat"), state.styleOptions.filter { it.selected }.map { it.id })
        assertEquals("当前接口风格：对话接口", state.currentStyleText)
        assertEquals("当前音色：voice-a", state.currentVoiceText)
    }

    // -------------------------------------------------------------------------------------------
    // Page: voices and the fetch action
    // -------------------------------------------------------------------------------------------

    @Test
    fun `未获取音色时 chip 是默认建议且可编辑`() {
        val state = CloudSpeechSettingsProjection.projectPage(configured, pageCopy)

        assertEquals(CloudSpeechStyles.DEFAULT_VOICES, state.voiceOptions.map { it.id })
        assertEquals(6, state.voiceOptions.size)
        assertEquals(listOf("alloy"), state.voiceOptions.filter { it.selected }.map { it.id })
        assertEquals(pageCopy.voiceNote, state.voiceNote)
        assertEquals(pageCopy.fetchVoicesLabel, state.fetchVoicesLabel)
        assertEquals("", state.voiceCatalogText)
        assertFalse(state.voiceCatalogIsError)
    }

    @Test
    fun `获取成功后 chip 换成渠道清单并选中当前音色`() {
        val state = CloudSpeechSettingsProjection.projectPage(
            configured.copy(ttsVoice = "channel-voice-a"),
            pageCopy,
            voiceCatalog = CloudVoiceCatalogUi(
                voices = listOf("channel-voice-a", "channel-voice-b"),
                text = "已从 audio/voices 读取 2 个音色"
            )
        )

        assertEquals(
            listOf("channel-voice-a", "channel-voice-b"),
            state.voiceOptions.map { it.id }
        )
        assertEquals(
            listOf("channel-voice-a"),
            state.voiceOptions.filter { it.selected }.map { it.id }
        )
        assertEquals("已从 audio/voices 读取 2 个音色", state.voiceCatalogText)
        assertFalse(state.voiceCatalogIsError)
    }

    @Test
    fun `渠道清单里没有当前音色时不伪造选中`() {
        val state = CloudSpeechSettingsProjection.projectPage(
            configured.copy(ttsVoice = "custom-voice-9"),
            pageCopy,
            voiceCatalog = CloudVoiceCatalogUi(voices = listOf("channel-voice-a"))
        )

        assertTrue(state.voiceOptions.none { it.selected })
        assertEquals("当前音色：custom-voice-9", state.currentVoiceText)
        assertEquals("custom-voice-9", state.ttsVoice)
    }

    @Test
    fun `没有清单接口时如实显示原因且不伪造清单`() {
        val state = CloudSpeechSettingsProjection.projectPage(
            configured,
            pageCopy,
            voiceCatalog = CloudVoiceCatalogUi(
                text = "该渠道没有提供音色清单接口（已尝试 audio/voices / voices / models）",
                isError = true
            )
        )

        // 没有成功清单 → chip 仍是默认建议（可编辑），而不是一个编造的“渠道清单”。
        assertEquals(CloudSpeechStyles.DEFAULT_VOICES, state.voiceOptions.map { it.id })
        assertEquals(
            "该渠道没有提供音色清单接口（已尝试 audio/voices / voices / models）",
            state.voiceCatalogText
        )
        assertTrue(state.voiceCatalogIsError)
    }

    @Test
    fun `获取音色按钮按地址密钥门槛与 busy 状态投影`() {
        assertTrue(
            "地址与密钥都在时可以获取",
            CloudSpeechSettingsProjection.projectPage(configured, pageCopy).fetchVoicesEnabled
        )
        assertFalse(
            CloudSpeechSettingsProjection.projectPage(configured.copy(baseUrl = ""), pageCopy)
                .fetchVoicesEnabled
        )
        assertFalse(
            CloudSpeechSettingsProjection.projectPage(configured.copy(apiKey = ""), pageCopy)
                .fetchVoicesEnabled
        )
        // 与真实请求同一门槛：缺模型名不影响获取音色（清单只依赖地址/密钥）。
        assertTrue(
            CloudSpeechSettingsProjection.projectPage(configured.copy(ttsModel = "  "), pageCopy)
                .fetchVoicesEnabled
        )

        val busy = CloudSpeechSettingsProjection.projectPage(
            configured,
            pageCopy,
            voiceCatalog = CloudVoiceCatalogUi(busy = true)
        )
        assertTrue(busy.voiceFetchBusy)
        // 连通性测试进行中时也不允许再排一个清单请求：宿主会拒绝并发请求，按钮必须同步禁用。
        assertFalse(
            CloudSpeechSettingsProjection.projectPage(
                configured,
                pageCopy,
                CloudSpeechPageFeedback(busy = true)
            ).fetchVoicesEnabled
        )
    }

    // -------------------------------------------------------------------------------------------
    // Page: tests / undo
    // -------------------------------------------------------------------------------------------

    @Test
    fun `测试按钮在配置就绪时可用且带出两条动作`() {
        val state = CloudSpeechSettingsProjection.projectPage(
            configured.copy(asrEnabled = false, ttsEnabled = false),
            pageCopy
        )

        assertTrue("测试不要求先打开开关", state.testAsrEnabled)
        assertTrue(state.testTtsEnabled)
        assertEquals(pageCopy.testAsrLabel, state.testAsrLabel)
        assertEquals(pageCopy.testTtsLabel, state.testTtsLabel)
        assertEquals(pageCopy.testNote, state.testNote)
    }

    @Test
    fun `缺地址或缺字段时测试按钮不可用`() {
        assertFalse(
            CloudSpeechSettingsProjection.projectPage(configured.copy(baseUrl = ""), pageCopy).testAsrEnabled
        )
        assertFalse(
            CloudSpeechSettingsProjection.projectPage(configured.copy(apiKey = ""), pageCopy).testTtsEnabled
        )
        assertFalse(
            CloudSpeechSettingsProjection.projectPage(configured.copy(asrModel = ""), pageCopy).testAsrEnabled
        )
        assertFalse(
            CloudSpeechSettingsProjection.projectPage(configured.copy(ttsVoice = "\u0000"), pageCopy).testTtsEnabled
        )
    }

    @Test
    fun `测试反馈由宿主传入且如实保留错误标记`() {
        val busy = CloudSpeechSettingsProjection.projectPage(
            configured,
            pageCopy,
            CloudSpeechPageFeedback(busy = true)
        )
        assertTrue(busy.testBusy)
        assertEquals("", busy.feedbackText)

        val failed = CloudSpeechSettingsProjection.projectPage(
            configured,
            pageCopy,
            CloudSpeechPageFeedback(text = "测试失败：HTTP 401", isError = true)
        )
        assertEquals("测试失败：HTTP 401", failed.feedbackText)
        assertTrue(failed.feedbackIsError)
    }

    @Test
    fun `未配置时仍投影输入框占位与恢复默认入口`() {
        val state = CloudSpeechSettingsProjection.projectPage(
            configured.copy(baseUrl = "", apiKey = ""),
            pageCopy
        )

        assertEquals(pageCopy.baseUrlHintEmpty, state.baseUrlHint)
        assertEquals(pageCopy.resetDefaultsLabel, state.resetDefaultsLabel)
        assertEquals(pageCopy.clearKeyLabel, state.clearKeyLabel)
        assertEquals(pageCopy.playbackNote, state.playbackNote)
    }

    /** Structural guard: the page state type must not declare an `apiKey` member. */
    private fun pageStateMemberNamedApiKey(): String? =
        com.muyuchat.feature.settings.SettingsCloudSpeechPageState::class.java
            .declaredFields
            .firstOrNull { it.name == "apiKey" || it.name == "apiKeyValue" }
            ?.name
}
