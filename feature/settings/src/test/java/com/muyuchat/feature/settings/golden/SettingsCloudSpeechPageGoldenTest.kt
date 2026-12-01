package com.muyuchat.feature.settings.golden

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.feature.settings.SettingsCloudSpeechPageActions
import com.muyuchat.feature.settings.SettingsCloudSpeechPageState
import com.muyuchat.feature.settings.SettingsCloudSpeechScreen
import com.muyuchat.feature.settings.SettingsCloudStyleOptionUiState
import com.muyuchat.feature.settings.SettingsCloudVoiceOptionUiState
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pixel baselines for the independent cloud-speech settings page (SP-CLOUD-SEP, SP-CLOUD-GEN).
 *
 * The page is a surface with editable fields, chips, switches, the「fetch voices」action and two test
 * buttons, so a layout regression (a clipped placeholder, a chip that no longer wraps, a field row
 * that loses its label at the default geometry) would otherwise be invisible until someone opened it
 * on a device.
 *
 * Two captures at the module's pinned geometry (411x891dp @ 420dpi):
 *
 * 1. `light` — configured with a fetched voice catalog, light colour scheme;
 * 2. `dark` — the same state on the dark scheme, so body copy, hints, the selected interface-style
 *    chip and the catalog sentence must stay readable without relying on a light background.
 *
 * The copy passed here mirrors the real `:app` resource text; the copy itself is covered by the
 * `:app` string pair and by `SettingsCloudSpeechScreenUiTest`, not by the golden fixture.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class SettingsCloudSpeechPageGoldenTest {

    @Test
    public fun `云端语音设置页在浅色主题下的外观`() {
        settingsGolden(name = "settings-cloud-speech-page-light", dark = false) {
            SettingsCloudSpeechScreen(
                state = pageState(),
                actions = SettingsCloudSpeechPageActions()
            )
        }
    }

    @Test
    public fun `云端语音设置页在深色主题下的外观`() {
        settingsGolden(name = "settings-cloud-speech-page-dark", dark = true) {
            SettingsCloudSpeechScreen(
                state = pageState(),
                actions = SettingsCloudSpeechPageActions()
            )
        }
    }

    private fun pageState(): SettingsCloudSpeechPageState = SettingsCloudSpeechPageState(
        title = "云端语音设置",
        subtitle = "独立于云端聊天与生图的语音通道：地址、密钥、接口风格与模型只在这里配置。",
        baseUrlLabel = "Base URL",
        baseUrlPlaceholder = "https://gateway.example.com/v1",
        baseUrl = "https://speech.example.com/v1",
        baseUrlHint = "可填任意 http(s) 绝对地址；是否带 /v1 由网关决定，空值表示未配置。",
        apiKeyLabel = "API Key",
        apiKeyPlaceholder = "已保存；输入新值可替换",
        apiKeyConfigured = true,
        apiKeyHint = "已加密保存（不回显明文）",
        clearKeyLabel = "清空密钥",
        styleLabel = "接口风格",
        styleOptions = listOf(
            SettingsCloudStyleOptionUiState("audio", "音频接口", selected = true),
            SettingsCloudStyleOptionUiState("chat", "对话接口", selected = false)
        ),
        styleHint = "音频接口走 /audio/transcriptions 与 /audio/speech；对话接口把识别与朗读都放在 /chat/completions。",
        currentStyleText = "当前接口风格：音频接口",
        asrModelLabel = "转写模型",
        asrModel = "whisper-1",
        ttsModelLabel = "朗读模型",
        ttsModel = "tts-1",
        voiceFieldLabel = "音色（可编辑）",
        ttsVoice = "channel-voice-a",
        voiceOptions = listOf(
            SettingsCloudVoiceOptionUiState("channel-voice-a", "channel-voice-a", selected = true),
            SettingsCloudVoiceOptionUiState("channel-voice-b", "channel-voice-b", selected = false),
            SettingsCloudVoiceOptionUiState("channel-voice-c", "channel-voice-c", selected = false)
        ),
        currentVoiceText = "当前音色：channel-voice-a",
        voiceNote = "音色可直接填写；点「获取音色」会依次读取渠道的 /audio/voices、/voices、/models，读不到清单时只显示默认建议。",
        fetchVoicesLabel = "获取音色",
        fetchVoicesEnabled = true,
        voiceFetchBusy = false,
        voiceCatalogText = "已从 audio/voices 读取 3 个音色",
        voiceCatalogIsError = false,
        asrSwitchLabel = "云端语音输入",
        asrEnabled = true,
        ttsSwitchLabel = "云端语音输出",
        ttsEnabled = false,
        statusText = "云端语音输入：就绪（whisper-1）\n云端语音输出：未启用",
        statusReady = false,
        testAsrLabel = "测试转写",
        testTtsLabel = "测试朗读",
        testAsrEnabled = true,
        testTtsEnabled = true,
        testBusy = false,
        testNote = "测试会发送一段极短的本地合成音频 / 一小段测试文本，只验证地址、密钥与模型是否可达；不会录音，也不会播放。",
        resetDefaultsLabel = "恢复默认（保留已保存的密钥）",
        playbackNote = "云端朗读要求网关支持 wav 返回格式；不支持时会自动回落到离线 / 系统朗读。"
    )
}
