package com.muyuchat.mca

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.muyuchat.core.designsystem.appearance.McaAppearanceThemeChoice
import com.muyuchat.feature.chat.LocalChatSpeech
import com.muyuchat.feature.settings.SettingsHubScreen
import com.muyuchat.feature.settings.WebSearchSettingsDraft
import com.muyuchat.mca.presentation.settingsUiState
import com.muyuchat.mca.presentation.toWebSearchBackupConfigs
import com.muyuchat.mca.appearance.AppearanceSettingsWiring
import com.muyuchat.mca.composition.rememberMcaCloudSpeechSettingsWiring
import com.muyuchat.mca.composition.rememberMcaSettingsChatBackgroundWiring
import com.muyuchat.mca.composition.rememberMcaSpeechModelsWiring
import com.muyuchat.mca.storage.rememberMcaModelStorageWiring
import com.muyuchat.mca.safety.rememberMcaImageSafetyWiring

/**
 * The export/import actions the settings dashboard forwards.
 *
 * Bundled into one parameter because they are all "hand this to a system picker" callbacks created
 * at the composition root; passing them one by one would make the settings tab's signature longer
 * than the screen it hosts without adding any information.
 */
internal class McaSettingsActions(
    val onExportDiagnostics: () -> Unit,
    val onExportBackup: () -> Unit,
    val onPreviewBackupRestore: () -> Unit,
    val onImportOfflineTranslation: () -> Unit
)

/**
 * The appearance and first-run callbacks the settings surface forwards.
 *
 * These are passed in rather than read inside the page because both owners live at the composition
 * root: the colour mode has to reach `McaTheme` above this node, and replaying onboarding replaces
 * this whole subtree.
 */
internal class McaAppearanceCallbacks(
    val choice: McaAppearanceThemeChoice,
    val onChange: (McaAppearanceThemeChoice) -> Unit,
    val onReplayOnboarding: () -> Unit,
    val wiring: AppearanceSettingsWiring
)

/**
 * The settings tab overlay: crossfade shell plus the dashboard screen.
 *
 * Extracted from `McaApp` to bring `MainActivity` back under its line budget (EX-001). Behaviour is
 * unchanged: the same overlay keys, the same dismiss targets, and the same dashboard arguments; only
 * the location of the code moved. The two bundles above exist so this stays a readable call site
 * instead of a forty-line argument list.
 */
@Composable
internal fun McaSettingsTab(
    visible: Boolean,
    stateHolder: SaveableStateHolder,
    state: MainUiState,
    viewModel: MainViewModel,
    actions: McaSettingsActions,
    appearance: McaAppearanceCallbacks,
    startInWebSearch: Boolean,
    onDismissStart: () -> Unit,
    onDismiss: () -> Unit,
    onOpenWebPage: (String) -> Unit
) {
    // A2: the Settings → Appearance card's chat-background data. Computed from the same snapshot the
    // chat canvas renders and written through the existing appearance commands, so the settings page
    // has no store of its own. Kept out of MainActivity (hard 800-line ceiling).
    val chatBackground = rememberMcaSettingsChatBackgroundWiring(state = state, viewModel = viewModel)
    // 离线语音模型卡片：状态投影与装/删动作都来自 composition 层，MainActivity 不新增参数
    // （它贴着 800 行硬锁，见 EX-001 / 硬锁第 8 节）。
    // 试听复用聊天朗读的同一个 ChatSpeech 端口（生产 ChatTtsSpeaker + 音频焦点/打断），
    // 不新建播放器；没有宿主端口时投影会隐藏试听按钮。
    val chatSpeech = LocalChatSpeech.current
    val voicePreviewSample = stringResource(com.muyuchat.mca.R.string.speech_models_voice_preview_sample)
    val voicePreview: (() -> Unit)? = chatSpeech?.let { speech ->
        { speech.speak(voicePreviewSample) }
    }
    val speechModelsWiring = rememberMcaSpeechModelsWiring(previewVoice = voicePreview)
    // 云端语音（SP-CLOUD-SEP）：独立的配置存储 + 独立的设置页。入口只有运行页的一行，
    // 页面状态/写入口/测试动作都由 composition 层提供，MainActivity 不新增参数。
    val cloudSpeechWiring = rememberMcaCloudSpeechSettingsWiring()
    val modelStorageWiring = rememberMcaModelStorageWiring(viewModel = viewModel)
    val imageSafetyWiring = rememberMcaImageSafetyWiring()
    CrossfadeTabPage(
        visible = visible,
        stateHolder = stateHolder,
        tabKey = AppTab.SETTINGS.name,
        label = "tab-settings",
        onDismissStart = onDismissStart,
        onDismiss = onDismiss
    ) { pageModifier, closePage ->
        SettingsHubScreen(
            state = state.settingsUiState(),
            modifier = pageModifier,
            onBack = closePage,
            onRefreshLogs = viewModel::refreshLogs,
            onRefreshDiagnostics = viewModel::refreshDiagnostics,
            onExportDiagnostics = actions.onExportDiagnostics,
            onClearChatHistory = viewModel::clearChatHistory,
            onExportBackup = actions.onExportBackup,
            onPreviewBackupRestore = actions.onPreviewBackupRestore,
            onClearImageLibrary = viewModel::clearImageLibrary,
            onClearFileLibrary = viewModel::clearFileLibrary,
            onPersistentPrefixCacheEnabledChanged = viewModel::setPersistentPrefixCacheEnabled,
            onClearPersistentPrefixCache = viewModel::clearPersistentPrefixCache,
            onChatLocalToolsEnabledChanged = viewModel::setChatLocalToolsEnabled,
            onRichBlocksEnabledChanged = { enabled -> viewModel.setRichBlocksEnabled(enabled) },
            agentApprovalPreset = viewModel.rememberAgentApprovalPreset(),
            onAgentApprovalPresetChanged = viewModel::setAgentApprovalPreset,
            offlineTranslationStatus = state.offlineTranslationStatus,
            offlineTranslationStatusKind = state.offlineTranslationStatusKind,
            offlineTranslationInstalled = state.offlineTranslationInstalled,
            offlineTranslationInstalling = state.offlineTranslationInstalling,
            offlineTranslationDownloading = state.offlineTranslationDownloading,
            offlineTranslationDownloadProgress = state.offlineTranslationDownloadProgress,
            onDownloadOfflineTranslation = viewModel::downloadOfflinePromptTranslationBundle,
            onCancelOfflineTranslationDownload = viewModel::cancelOfflinePromptTranslationDownload,
            onImportOfflineTranslation = actions.onImportOfflineTranslation,
            onCancelOfflineTranslationImport = viewModel::cancelOfflinePromptTranslationInstall,
            onSaveWebSearchSettings = { draft: WebSearchSettingsDraft ->
                viewModel.saveWebSearchConfig(
                    draft.enabled, draft.provider, draft.endpoint, draft.apiKey,
                    draft.maxResults, draft.fetchPageContent, draft.triggerMode,
                    draft.researchMode, draft.backupProviders.toWebSearchBackupConfigs()
                )
            },
            onPreflightWebSearch = { draft: WebSearchSettingsDraft ->
                viewModel.preflightWebSearchConfig(
                    draft.enabled, draft.provider, draft.endpoint, draft.apiKey,
                    draft.maxResults, draft.fetchPageContent, draft.triggerMode,
                    draft.researchMode, draft.backupProviders.toWebSearchBackupConfigs()
                )
            },
            onTestWebSearch = { query: String, draft: WebSearchSettingsDraft ->
                viewModel.testWebSearchConfig(
                    query,
                    draft.enabled, draft.provider, draft.endpoint, draft.apiKey,
                    draft.maxResults, draft.fetchPageContent, draft.triggerMode,
                    draft.researchMode, draft.backupProviders.toWebSearchBackupConfigs()
                )
            },
            onTestWebSearchTurn = { query: String, draft: WebSearchSettingsDraft, allowPublicCheckSourceForProtocolTest: Boolean ->
                viewModel.testWebSearchTurn(
                    query,
                    draft.enabled, draft.provider, draft.endpoint, draft.apiKey,
                    draft.maxResults, draft.fetchPageContent, draft.triggerMode,
                    draft.researchMode, draft.backupProviders.toWebSearchBackupConfigs(),
                    allowPublicCheckSourceForProtocolTest
                )
            },
            onClearWebSearchDiagnostics = viewModel::clearWebSearchDiagnostics,
            onCheckUpdate = viewModel::checkForAppUpdate,
            onRecheckAccelerator = viewModel::recheckUpdateAccelerators,
            onDownloadUpdate = viewModel::downloadAppUpdate,
            onInstallUpdate = viewModel::installAppUpdate,
            onOpenRelease = viewModel::openAppUpdateRelease,
            onAutoCheckChanged = viewModel::setAppUpdateAutoCheckEnabled,
            onOpenWebPage = onOpenWebPage,
            startInWebSearch = startInWebSearch,
            appearanceThemeChoice = appearance.choice,
            onAppearanceThemeChoiceChange = appearance.onChange,
            onReplayOnboarding = appearance.onReplayOnboarding,
            // The settings module only draws these rows, so without this spread they would render
            // and do nothing.
            appearanceIcon = appearance.wiring.icon,
            onSelectAppearanceIcon = appearance.wiring.onSelectIcon,
            // 聊天背景现在属于「外观」：卡片在这里渲染，页面在 settings 模块内嵌打开。
            chatBackground = chatBackground.uiState,
            onChooseChatBackground = chatBackground.onChooseImage,
            onChatBackgroundChange = chatBackground.onChange,
            // 离线语音模型（ASR/TTS）：未接线时这三个参数保持默认（null + 空动作），卡片不出现。
            speechModels = speechModelsWiring.uiState,
            onSpeechDownload = speechModelsWiring.onDownload,
            onSpeechDelete = speechModelsWiring.onDelete,
            onSpeechTierSelect = speechModelsWiring.onSelectTier,
            onSpeechLanguageSelect = speechModelsWiring.onSelectLanguage,
            onSpeechVoiceSelect = speechModelsWiring.onSelectVoice,
            onSpeechVoicePreview = speechModelsWiring.onPreviewVoice,
            // 云端语音入口与独立设置页（地址/密钥/协议/模型/音色/开关/测试）。
            cloudSpeechEntry = cloudSpeechWiring.entry,
            cloudSpeechState = cloudSpeechWiring.page,
            cloudSpeechActions = cloudSpeechWiring.actions,
            modelStorage = modelStorageWiring.uiState,
            onRelocateModelStorageToExternal = modelStorageWiring.onRelocateToExternal,
            onRelocateModelStorageToInternal = modelStorageWiring.onRelocateToInternal,
            onRequestAllFilesAccess = modelStorageWiring.onRequestAllFilesAccess,
            imageSafetyFilter = imageSafetyWiring.uiState,
            onImageSafetyEnabledChange = imageSafetyWiring.onEnabledChange,
            onImageSafetyThresholdChange = imageSafetyWiring.onThresholdChange,
            onImageSafetyActionModeChange = imageSafetyWiring.onActionModeChange,
            onImportImageSafetyModel = imageSafetyWiring.onImportModel,
            onDownloadImageSafetyModel = imageSafetyWiring.onDownloadModel
        )
    }
}
