package com.muyuchat.mca.debug

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.muyuchat.core.designsystem.McaTheme
import com.muyuchat.feature.chat.LocalChatSpeech
import com.muyuchat.feature.settings.SettingsHubScreen
import com.muyuchat.feature.settings.SettingsUiState
import com.muyuchat.feature.settings.WebSearchSettingsDraft
import com.muyuchat.mca.ChatSpeechHost
import com.muyuchat.mca.R
import com.muyuchat.mca.composition.rememberMcaCloudSpeechSettingsWiring
import com.muyuchat.mca.composition.rememberMcaSpeechModelsWiring

/**
 * 真机取证专用：在**正式** `SettingsHubScreen` 里渲染「运行」分区，从而看到「语音模型」卡片。
 *
 * 为什么必须存在：应用菜单抽屉在本机的 adb 注入下打不开（`input swipe` 与 TAB+DPAD 都进不去，
 * 见 `docs/verification/offline-speech-phase-2-2026-11-27.md` §8），所以没有从桌面点到设置页的
 * 可注入路径。这里直接把同一个 `SettingsHubScreen` 挂到一个 debug Activity 上：导航仍然是设置页
 * 自己的「首页 → 运行」目录（不是临时卡片），卡片数据也走正式接线
 * [rememberMcaSpeechModelsWiring]（真实 `OfflineSpeechModelCoordinator` + `SpeechTierStore`），
 * 所以截到的像素就是产品路径上的同一棵树。
 *
 * 约束：
 * - 必须是 [ComponentActivity] + `setContent {}`：`ComposeView.setContentView` 在普通 Activity 里
 *   没有可用的 lifecycle owner，界面不渲染（第 14/15 轮踩过）。
 * - 只存在于 `src/debug`，登记在 `app/src/debug/AndroidManifest.xml`，发布变体不含本页。
 *
 * 用法（设备 98a37aa7）：
 * ```
 * adb shell am start -n com.muyuchat.mca/.debug.SettingsHubDebugActivity
 * adb shell input keyevent 61   # TAB：顶栏关闭 → 搜索入口 → 第一张分区卡（「运行」）
 * adb shell input keyevent 61
 * adb shell input keyevent 61
 * adb shell input keyevent 23   # DPAD_CENTER：打开「运行」分区
 * ```
 *
 * 独立云端语音设置页（SP-CLOUD-SEP）取证：加 `--ez start_cloud_speech true` 直接落在新页，
 * 绕开「运行」页里 100 多个音色 chip 的键盘走位；不带该 extra 时仍是正常的运行页 +
 * 「云端语音设置」入口行。
 */
class SettingsHubDebugActivity : ComponentActivity() {

    /** `adb shell am start ... --ez start_cloud_speech true` 直接进入独立云端语音设置页。 */
    private val startInCloudSpeech: Boolean
        get() = intent?.getBooleanExtra(EXTRA_START_IN_CLOUD_SPEECH, false) == true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            McaTheme {
                // 与正式接线同一个宿主：这里包裹 ChatSpeechHost，让「试听」按钮走生产朗读端口
                // （同一个 ChatTtsSpeaker、音频焦点与打断逻辑），而不是另写一套播放。
                ChatSpeechHost {
                    val chatSpeech = LocalChatSpeech.current
                    val previewSample = stringResource(R.string.speech_models_voice_preview_sample)
                    val voicePreview: (() -> Unit)? = chatSpeech?.let { speech ->
                        { speech.speak(previewSample) }
                    }
                    // 与正式接线同一个 Composable owner：状态读盘、下载、删除、音色都走真实链路。
                    val speechModels = rememberMcaSpeechModelsWiring(previewVoice = voicePreview)
                    // 独立云端语音设置页：同一个 store/wiring，方便真机从这里进入新屏取证。
                    val cloudSpeech = rememberMcaCloudSpeechSettingsWiring()
                    Log.i(
                        TAG,
                        "cloud speech entry=${cloudSpeech.entry?.summary ?: "<null>"} " +
                            "style=${cloudSpeech.page?.currentStyleText ?: "<null>"} " +
                            "asr=${cloudSpeech.page?.asrModel ?: "<null>"} " +
                            "tts=${cloudSpeech.page?.ttsModel ?: "<null>"} " +
                            "voice=${cloudSpeech.page?.ttsVoice ?: "<null>"} " +
                            "fetchVoices=${cloudSpeech.page?.fetchVoicesLabel ?: "<null>"} " +
                            "status=${cloudSpeech.page?.statusText?.replace('\n', '|') ?: "<null>"}"
                    )
                    Log.i(
                        TAG,
                        "hub speechModels rows=${speechModels.uiState?.rows?.size ?: -1} " +
                            "active=${speechModels.uiState?.activeEngineText ?: "<null>"} " +
                            "installed=${speechModels.uiState?.rows?.count { it.installed } ?: -1} " +
                            "voiceGroups=${speechModels.uiState?.voiceGroups?.size ?: -1} " +
                            "currentVoice=${speechModels.uiState?.currentVoiceText ?: "<null>"} " +
                            "previewEnabled=${speechModels.uiState?.voicePreviewEnabled ?: false} " +
                            "languageOptions=${speechModels.uiState?.languageOptions?.map { it.id to it.selected } ?: "<null>"} " +
                            "selectedLanguage=${speechModels.uiState?.selectedLanguage ?: "<null>"} " +
                            "currentLanguage=${speechModels.uiState?.currentLanguageText ?: "<null>"}"
                    )
                    Surface(modifier = Modifier.fillMaxSize()) {
                        SettingsHubScreen(
                            // 正式 App 里这一份状态来自 MainUiState；debug 宿主刻意用默认值：
                            // 本轮只验证语音卡片，其他分区保持它们自己的空态，不伪造设备数据。
                            state = SettingsUiState(),
                            onRefreshLogs = {},
                            onRefreshDiagnostics = {},
                            onExportDiagnostics = {},
                            onClearChatHistory = {},
                            onClearImageLibrary = {},
                            onClearFileLibrary = {},
                            onPersistentPrefixCacheEnabledChanged = {},
                            onClearPersistentPrefixCache = {},
                            onSaveWebSearchSettings = { _: WebSearchSettingsDraft -> },
                            onPreflightWebSearch = { _: WebSearchSettingsDraft -> },
                            onTestWebSearch = { _: String, _: WebSearchSettingsDraft -> },
                            onTestWebSearchTurn = { _: String, _: WebSearchSettingsDraft, _: Boolean -> },
                            onClearWebSearchDiagnostics = {},
                            onBack = { finish() },
                            speechModels = speechModels.uiState,
                            onSpeechDownload = speechModels.onDownload,
                            onSpeechDelete = speechModels.onDelete,
                            onSpeechTierSelect = speechModels.onSelectTier,
                            onSpeechLanguageSelect = speechModels.onSelectLanguage,
                            onSpeechVoiceSelect = speechModels.onSelectVoice,
                            onSpeechVoicePreview = speechModels.onPreviewVoice,
                            cloudSpeechEntry = cloudSpeech.entry,
                            cloudSpeechState = cloudSpeech.page,
                            cloudSpeechActions = cloudSpeech.actions,
                            // 真机取证可直接落在独立云端语音页（默认 false，正式入口仍是运行页那一行）。
                            startInCloudSpeech = startInCloudSpeech
                        )
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "MCA-SETTINGS-HUB-DEBUG"
        const val EXTRA_START_IN_CLOUD_SPEECH = "start_cloud_speech"
    }
}
