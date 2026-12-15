package com.muyuchat.feature.settings

import com.muyuchat.core.designsystem.*

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
import com.muyuchat.feature.settings.R
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.appearance.McaAppIconVariant
import com.muyuchat.core.designsystem.appearance.McaAppearanceSection
import com.muyuchat.core.designsystem.appearance.McaAppearanceThemeChoice
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundScope
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundState
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.RuntimeStats
import com.muyuchat.core.telemetry.RuntimeMetrics
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Immutable
data class SettingsUiState(
    val params: GenerationParams = GenerationParams(),
    val stats: RuntimeStats = RuntimeStats(),
    val logs: List<RuntimeMetrics> = emptyList(),
    val agentLogs: List<String> = emptyList(),
    val apiEnabled: Boolean = false,
    val restEnabled: Boolean = false,
    val apiKey: String = "",
    val localApiAddress: String = "",
    val openApiAddress: String = "",
    val loadedModelId: String? = null,
    val nativeStatsJson: String = "{}",
    val diagnosticReport: String = "",
    val chatSessionCount: Int = 0,
    val imageAssetCount: Int = 0,
    val imageAssetBytes: Long = 0L,
    val fileAssetCount: Int = 0,
    val fileAssetBytes: Long = 0L,
    val persistentPrefixCacheEnabled: Boolean = true,
    /** Chat turns may offer the prompted local tools (device clock / arithmetic / dice). */
    val chatLocalToolsEnabled: Boolean = true,
    /** Assistant messages may render safe rich blocks (`<details>`/`<status>`/`<StatusBlock>`). */
    val richBlocksEnabled: Boolean = true,
    /** Whole-percent reuse rate across observed turns; null when nothing was observed yet. */
    val prefixCacheHitRatePercent: Int? = null,
    val prefixCacheAttempts: Long = 0L,
    val prefixCacheHits: Long = 0L,
    val prefixCacheReusedTokens: Long = 0L,
    /** Pre-formatted top miss causes, biggest first, e.g. `前缀内容变化 × 3`. */
    val prefixCacheTopMissReasons: List<String> = emptyList(),
    val persistentPrefixCacheEntryCount: Int = 0,
    val persistentPrefixCacheBytes: Long = 0L,
    val cleanupBusy: SettingsCleanupBusyUiState = SettingsCleanupBusyUiState(),
    val statusMessage: String? = null,
    val appUpdate: AppUpdateSettingsUiState = AppUpdateSettingsUiState(),
    val webSearch: WebSearchSettingsUiState = WebSearchSettingsUiState()
)

@Immutable
data class SettingsCleanupBusyUiState(
    val chatHistory: Boolean = false,
    val imageLibrary: Boolean = false,
    val fileLibrary: Boolean = false,
    val persistentPrefixCache: Boolean = false
) {
    val any: Boolean
        get() = chatHistory || imageLibrary || fileLibrary || persistentPrefixCache
}

@Immutable
data class AppUpdateSettingsUiState(
    val autoCheckEnabled: Boolean = true,
    val status: String = "IDLE",
    val currentVersionName: String = "",
    val latestVersionName: String? = null,
    val latestTitle: String? = null,
    val releaseNotes: String = "",
    val releaseUrl: String = "",
    val apkSizeText: String = "",
    val canDownload: Boolean = false,
    val downloadedBytes: Long = 0L,
    val downloadTotalBytes: Long = 0L,
    val downloadSpeedBytesPerSecond: Long = 0L,
    val downloadRemainingSeconds: Long? = null,
    val lastCheckedText: String = "",
    /**
     * SP-UPDATE-ACCEL: which accelerated line the update flow currently uses.
     *
     * [acceleratorLabel] is the host of the measured line; blank means "no measurement yet" unless
     * [acceleratorIsDirect] is true, in which case the flow is using the direct connection.
     * [acceleratorSpeedBytesPerSecond] is the measured asset throughput; [acceleratorFailure]
     * explains why a sweep produced no usable line. All four are the owner's published state --
     * this module only renders them.
     */
    val acceleratorLabel: String = "",
    val acceleratorIsDirect: Boolean = false,
    val acceleratorSpeedBytesPerSecond: Long = 0L,
    val acceleratorProbing: Boolean = false,
    val acceleratorFailure: String? = null,
    /** SP-UPDATE-COLD: catalog lines currently skipped by normal sweeps (cold list size). */
    val acceleratorColdCount: Int = 0,
    val message: String? = null
)

/**
 * Machine-readable classification of the offline translation bundle status sentence.
 *
 * The sentence shown on the runtime page is user-facing copy owned by whoever publishes the
 * translation state; the page must not read it to decide anything. The publisher classifies every
 * transition it publishes into one of these values, and the runtime card switches on the value, so
 * its error colour and its retry affordance stay correct in every display language.
 *
 * This type is the published contract, not a rendering detail: `:app` stores it next to the status
 * message it describes, and the settings screens are its only consumer.
 */
enum class OfflineTranslationStatusKind {
    /** Informational: not installed, verified, busy, paused or cancelled. */
    NEUTRAL,

    /** The published sentence reports an import or translation failure. */
    FAILED,

    /** The published sentence reports a failed bundle download; the card offers a retry. */
    DOWNLOAD_FAILED
}

@Immutable
data class WebSearchSettingsUiState(
    val enabled: Boolean = false,
    val provider: String = "SEARXNG",
    val providerLabel: String = "SearxNG",
    val endpoint: String = "",
    val apiKey: String = "",
    val maxResults: Int = 5,
    val fetchPageContent: Boolean = true,
    val triggerMode: String = "SMART",
    val triggerModeLabel: String = "智能",
    val researchMode: String = "AUTO",
    val researchModeLabel: String = "自动",
    val configured: Boolean = false,
    val realSearchConfigured: Boolean = false,
    val realSearchProviderLabel: String = "",
    val backupProviders: List<WebSearchBackupProviderUiState> = emptyList(),
    val statusMessage: String? = null,
    val operationBusy: Boolean = false,
    val diagnostics: List<WebSearchDiagnosticUiItem> = emptyList()
)

@Immutable
data class WebSearchBackupProviderUiState(
    val enabled: Boolean = false,
    val provider: String = "SEARXNG",
    val providerLabel: String = "SearxNG",
    val endpoint: String = "",
    val apiKey: String = "",
    val configured: Boolean = false
)

@Immutable
data class WebSearchDiagnosticUiItem(
    val createdAtText: String,
    val providerLabel: String,
    val triggerModeLabel: String,
    val query: String,
    val success: Boolean,
    val message: String,
    val sourceCount: Int,
    val elapsedMs: Long,
    val searchedQueries: List<String>,
    val directUrls: List<String>,
    val healthScore: Int = 0,
    val healthLabel: String = "",
    /**
     * Machine-readable health band produced by the app layer; [healthLabel] is display copy only.
     * This file and `WebSearchDiagnostics.kt` branch on the band, never on the label.
     */
    val healthBand: WebSearchHealthBand = WebSearchHealthBand.UNKNOWN,
    val healthReasons: List<String> = emptyList(),
    val qualityScore: Int,
    val qualityLabel: String,
    val qualityReasons: List<String>,
    val sourceTrustSummary: List<String> = emptyList(),
    val researchConfidenceScore: Int = 0,
    val researchConfidenceLabel: String = "",
    val researchEvidenceGroups: List<String> = emptyList(),
    val researchConflictWarnings: List<String> = emptyList(),
    val researchSynthesisGuidance: List<String> = emptyList(),
    val triggerReasons: List<String>,
    val warnings: List<String>,
    val cacheStatus: String = "",
    val closedLoopChecks: List<String> = emptyList(),
    /**
     * Machine-readable class of every [closedLoopChecks] line, aligned by index. Missing entries
     * (legacy persisted records) are treated as [WebSearchCheckKind.CLOSED_LOOP].
     */
    val checkKinds: List<WebSearchCheckKind> = emptyList(),
    /** Machine-readable diagnostic issue classes; troubleshooting advice branches on these only. */
    val issueKinds: Set<WebSearchIssueKind> = emptySet(),
    /** True when the citation audit recorded a warning; never derived from warning text. */
    val citationAuditWarning: Boolean = false,
    val topSources: List<WebSearchDiagnosticSourceUiItem>
)

data class WebSearchDiagnosticSourceUiItem(
    val title: String,
    val url: String,
    val snippet: String = "",
    val provider: String = "",
    val trustLabel: String = "",
    val hostLabel: String = ""
)

data class WebSearchSettingsDraft(
    val enabled: Boolean,
    val provider: String,
    val endpoint: String,
    val apiKey: String,
    val maxResults: Int,
    val fetchPageContent: Boolean,
    val triggerMode: String,
    val researchMode: String = "AUTO",
    val backupProviders: List<WebSearchBackupProviderDraft> = emptyList()
)

data class WebSearchBackupProviderDraft(
    val enabled: Boolean,
    val provider: String,
    val endpoint: String,
    val apiKey: String
)

/**
 * Dashboard sections in render order. Enum order *is* the user-visible order, so the sequence is a
 * contract (see SettingsAppearanceSectionContractTest).
 *
 * [APPEARANCE] sits after [SEARCH] and before [EXPERIMENTS]: choosing light/dark is a high-frequency,
 * instantly visible preference, while half-finished capabilities stay last before [ABOUT].
 *
 * `internal` rather than `private` so the contract test can assert this order on the real enum
 * instead of scraping the source text. Nothing outside this module can see it.
 *
 * This enum is the single source of truth for settings sections: the settings search index and every
 * ordering/section test must reference it. Do not create a mirrored enum in another package.
 *
 * **Naming follows user intent, not technical modules** (`MCA_SETTINGS_IA.md` section 4). The old
 * labels named implementation areas (the runtime page, the logs page, the experiments page); each card
 * title now answers the question a user actually asks, and each summary states what the page really
 * contains, so a card can no longer promise something the page does not render.
 *
 * Section 4's eight groups do not become eight cards: the interface/automation group has no settings
 * page at all (the Local API screen lives in the API tab, and section 5.7 forbids moving it), and the
 * device/peripherals group still lives inside the privacy page because splitting it means moving
 * composables between page files rather than renaming a card. Both are recorded in the IA document
 * instead of being faked with an empty card.
 *
 * Enum order is still render order and `wireName` is still the persisted identifier: renaming a title
 * is safe for stored preferences, renaming a wire name is not, so wire names are unchanged here.
 * * [wireName] is the stable ASCII identifier the search index keys on: never localised, never
 * renamed, safe to persist in a preference or write to a log.
 */
internal enum class SettingsSection(
    @StringRes val title: Int,
    @StringRes val summary: Int,
    val wireName: String
) {
    RUNTIME(
        R.string.settings_section_runtime_title,
        R.string.settings_section_runtime_summary,
        "runtime"
    ),
    LOGS(
        R.string.settings_section_logs_title,
        R.string.settings_section_logs_summary,
        "logs"
    ),
    PRIVACY(
        R.string.settings_section_privacy_title,
        R.string.settings_section_privacy_summary,
        "privacy"
    ),
    DEVICE(
        R.string.settings_section_device_title,
        R.string.settings_section_device_summary,
        "device"
    ),
    SEARCH(
        R.string.settings_section_search_title,
        R.string.settings_section_search_summary,
        "search"
    ),
    APPEARANCE(
        R.string.settings_section_appearance_title,
        R.string.settings_section_appearance_summary,
        "appearance"
    ),
    EXPERIMENTS(
        R.string.settings_section_experiments_title,
        R.string.settings_section_experiments_summary,
        "experiments"
    ),
    ABOUT(
        R.string.settings_section_about_title,
        R.string.settings_section_about_summary,
        "about"
    )
}

/**
 * The section's title as text, resolved from its resource id at the call site.
 *
 * The id lives on the enum so the dashboard, the search index and the breadcrumb all read one
 * declaration; only the resolution is composable, which is why it cannot live on the enum itself
 * (an enum constructor has no composition).
 */
@Composable
internal fun SettingsSection.titleText(): String = stringResource(title)

/** The section's summary line as text; see [titleText] for why resolution is split out. */
@Composable
internal fun SettingsSection.summaryText(): String = stringResource(summary)

private enum class SettingsSectionTone {
    ONLINE,
    INFO,
    WARNING,
    NEUTRAL
}

private data class SettingsSectionStatus(
    val label: String,
    val tone: SettingsSectionTone
)

@Composable
fun SettingsHubScreen(
    state: SettingsUiState,
    onRefreshLogs: () -> Unit,
    /**
     * 离线语音模型（ASR/TTS）的状态与动作。
     *
     * 默认 `null` + 空动作，保证未接线时（预览、金样测试、其它宿主）这一块完全不出现，
     * 现有界面对调用方零影响。宿主接上后才会在「运行」分区看到「语音模型」卡片。
     */
    speechModels: SettingsSpeechModelsUiState? = null,
    onSpeechDownload: (String) -> Unit = {},
    onSpeechDelete: (String) -> Unit = {},
    /** 档位切换（FAST/ACCURATE）的意图；id 由宿主解释并持久化，设置模块只做转发。 */
    onSpeechTierSelect: (String) -> Unit = {},
    /** 识别语言切换意图；id 由宿主解释并持久化，设置模块只做转发。 */
    onSpeechLanguageSelect: (String) -> Unit = {},
    /** 音色切换意图；id 是宿主持有的 sid 标识，设置模块不解析、不持久化。 */
    onSpeechVoiceSelect: (String) -> Unit = {},
    /** 试听当前音色（走生产朗读端口）；未接线时卡片不出现按钮。 */
    onSpeechVoicePreview: () -> Unit = {},
    /**
     * 独立「云端语音设置」页的行级入口。null = 宿主未接线：运行页不出现这一行，与接线前逐像素一致。
     *
     * 云端语音的地址/密钥/协议是**独立**的一份配置（与云端聊天/生图互不覆盖），因此它不再挤在
     * 「语音模型」卡片里，而是独占一行入口和一整页。
     */
    cloudSpeechEntry: SettingsCloudSpeechEntryUiState? = null,
    /** 独立云端语音设置页的状态；null 表示宿主尚未读回配置（入口点击无效、页面不出现）。 */
    cloudSpeechState: SettingsCloudSpeechPageState? = null,
    /** 该页的写入口与测试动作；全部由宿主实现。 */
    cloudSpeechActions: SettingsCloudSpeechPageActions = SettingsCloudSpeechPageActions(),
    onRefreshDiagnostics: () -> Unit,
    onExportDiagnostics: () -> Unit,
    onClearChatHistory: () -> Unit,
    onClearImageLibrary: () -> Unit,
    onClearFileLibrary: () -> Unit,
    onPersistentPrefixCacheEnabledChanged: (Boolean) -> Unit,
    onClearPersistentPrefixCache: () -> Unit,
    onChatLocalToolsEnabledChanged: (Boolean) -> Unit = {},
    onRichBlocksEnabledChanged: (Boolean) -> Unit = {},
    /** Stored Agent approval tier; see [AgentApprovalPresetUi] for why this side owns no storage. */
    agentApprovalPreset: AgentApprovalPresetUi = AgentApprovalPresetUi.DEFAULT,
    onAgentApprovalPresetChanged: (AgentApprovalPresetUi) -> Unit = {},
    /**
     * Offline translation bundle status as the runtime page should render it. Blank means "not
     * resolved here": the runtime screen already substitutes its own localized "not installed"
     * default for a blank value, so the copy is not duplicated in this file.
     */
    offlineTranslationStatus: String = "",
    /**
     * The publisher's classification of [offlineTranslationStatus]. The runtime card switches on
     * this value; the sentence itself is copy and is never used as a decision.
     */
    offlineTranslationStatusKind: OfflineTranslationStatusKind = OfflineTranslationStatusKind.NEUTRAL,
    offlineTranslationInstalled: Boolean = false,
    offlineTranslationInstalling: Boolean = false,
    offlineTranslationDownloading: Boolean = false,
    offlineTranslationDownloadProgress: Float? = null,
    onImportOfflineTranslation: () -> Unit = {},
    onCancelOfflineTranslationImport: () -> Unit = {},
    onDownloadOfflineTranslation: () -> Unit = {},
    onCancelOfflineTranslationDownload: () -> Unit = {},
    onSaveWebSearchSettings: (WebSearchSettingsDraft) -> Unit,
    onPreflightWebSearch: (WebSearchSettingsDraft) -> Unit,
    onTestWebSearch: (String, WebSearchSettingsDraft) -> Unit,
    onTestWebSearchTurn: (String, WebSearchSettingsDraft, Boolean) -> Unit,
    onClearWebSearchDiagnostics: () -> Unit,
    onBack: () -> Unit,
    startInWebSearch: Boolean = false,
    /**
     * Debug/verification-only deep start: open the independent cloud-speech page directly inside the
     * RUNTIME section. Defaulted to `false`, so production entry remains the single visible row on
     * the runtime page; the debug host uses it because the adb keyboard walk through a 100-voice
     * chip grid is not a reliable acceptance path.
     */
    startInCloudSpeech: Boolean = false,
    /**
     * Debug/verification-only deep start: open Settings -> 更新与关于 directly. Defaulted to `false`,
     * so the production entry stays the menu -> settings -> 更新与关于 path; the device-evidence host
     * uses it to reach the page without an unreliable adb gesture walk.
     */
    startInAbout: Boolean = false,
    modifier: Modifier = Modifier,
    onCheckUpdate: () -> Unit = {},
    /** SP-UPDATE-ACCEL: 「重新测速」; the owner runs one full measured sweep. */
    onRecheckAccelerator: () -> Unit = {},
    onDownloadUpdate: () -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    onOpenRelease: () -> Unit = {},
    onAutoCheckChanged: (Boolean) -> Unit = {},
    onOpenWebPage: (String) -> Unit = {},
    /**
     * Backup manifest actions of the logs/privacy page. Defaulted so callers that do not wire a SAF
     * launcher still compile; the page renders the honest "not wired" state through the same card.
     */
    onExportBackup: () -> Unit = {},
    onPreviewBackupRestore: () -> Unit = {},
    /**
     * Appearance selection. `:app` passes the persisted choice; the default keeps every existing
     * caller compiling while the wiring lands in two steps, and matches a fresh install.
     */
    appearanceThemeChoice: McaAppearanceThemeChoice = McaAppearanceThemeChoice.Default,
    onAppearanceThemeChoiceChange: (McaAppearanceThemeChoice) -> Unit = {},
    /**
     * The wallpaper selection as the appearance panel should render it.
     *
     * Defaulted like the rest of the appearance surface so the `:app` wiring can land in its own
     * step without breaking this signature: the default is "no wallpaper chosen", which is exactly
     * what a fresh install shows.
     */
    /** Which launcher icon variant is active, and whether switching is available at all. */
    appearanceIcon: SettingsAppearanceIconUiState = SettingsAppearanceIconUiState(),
    onSelectAppearanceIcon: (McaAppIconVariant) -> Unit = {},
    /**
     * 聊天背景（A2）：卡片和外页面都在「外观」分区里，数据由 :app 从同一份外观快照投影出来。
     *
     * 默认值是接入契约：本模块只画界面，保存与选图都属于 :app；既有调用点不必为了编译先接线。
     */
    chatBackground: SettingsChatBackgroundUiState = SettingsChatBackgroundUiState(),
    onChooseChatBackground: (McaChatBackgroundScope) -> Unit = {},
    onChatBackgroundChange: (McaChatBackgroundScope, McaChatBackgroundState?) -> Unit = { _, _ -> },
    /**
     * Replay intent only. Resetting the persisted "onboarding seen" flag stays an `:app`
     * responsibility (`OnboardingPreferences.reset()`); this module owns no onboarding state.
     */
    onReplayOnboarding: () -> Unit = {},
    /**
     * D5: opens the assistant editor, which is where the memory switch actually lives.
     *
     * Forwarded rather than implemented here because navigating into the assistant surface belongs
     * to the `:app` composition root; this module only owns the intent. Defaulted so the hub keeps
     * compiling for callers that have not wired it yet.
     */
    onOpenAssistantEditor: () -> Unit = {},
    /**
     * D6: the experiments page's read-only "联网检索" card points at the canonical SEARCH section
     * instead of restating its state a third way. Defaulted so existing callers keep compiling.
     */
    onOpenWebSearch: () -> Unit = {},
    modelStorage: SettingsModelStorageUiState? = null,
    onRelocateModelStorageToExternal: () -> Unit = {},
    onRelocateModelStorageToInternal: () -> Unit = {},
    onRequestAllFilesAccess: () -> Unit = {},
    imageSafetyFilter: SettingsImageSafetyUiState? = null,
    onImageSafetyEnabledChange: (Boolean) -> Unit = {},
    onImageSafetyThresholdChange: (Float) -> Unit = {},
    onImageSafetyActionModeChange: (Boolean) -> Unit = {},
    onImportImageSafetyModel: () -> Unit = {},
    onDownloadImageSafetyModel: () -> Unit = {}
) {
    val startSection = when {
        startInWebSearch -> SettingsSection.SEARCH
        startInCloudSpeech -> SettingsSection.RUNTIME
        startInAbout -> SettingsSection.ABOUT
        else -> null
    }
    // Null means the dashboard. A section opens as a full-height detail page with a draggable
    // header, so the old chip strip no longer has to compete with six tabs at large font scales.
    var section by rememberSaveable(startInWebSearch, startInCloudSpeech, startInAbout) {
        mutableStateOf<SettingsSection?>(startSection)
    }
    val pageStateHolder = rememberSaveableStateHolder()
    // The independent cloud-speech page is nested inside the RUNTIME section (not a new section, not
    // a block in the speech card). Opening it replaces the runtime page body while the detail header
    // stays; the back arrow and system back both close this page first.
    var cloudSpeechOpen by rememberSaveable(startInCloudSpeech) {
        mutableStateOf(startInCloudSpeech)
    }
    // The dashboard grid owns the single tactile tick for opening a section; coming back out is
    // navigation, not a selection change, so it stays silent and never double-fires.
    val navigateBackToHub = {
        cloudSpeechOpen = false
        section = null
    }
    // Search is page-local state, deliberately not a SettingsSection: it sits above the card grid
    // and must never shift the frozen section order or the card list.
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val closeSearch = {
        searchOpen = false
        searchQuery = ""
    }
    // Row-level reveal channel: the search page requests a spotId, the owning section page scrolls
    // to that row and marks it briefly. Owned here so the request survives the page transition.
    val reveal = rememberSettingsRevealState()
    val openCloudSpeech = {
        if (cloudSpeechState != null) cloudSpeechOpen = true
    }

    BackHandler(enabled = section != null || searchOpen || cloudSpeechOpen) {
        when {
            cloudSpeechOpen -> cloudSpeechOpen = false
            searchOpen -> closeSearch()
            else -> navigateBackToHub()
        }
    }

    AnimatedContent(
        targetState = section,
        transitionSpec = {
            if (initialState == null && targetState != null) {
                (fadeIn(McaMotion.fade(180)) + slideInHorizontally(animationSpec = tween(260)) { it / 10 }) togetherWith
                    fadeOut(McaMotion.fade(120))
            } else {
                fadeIn(McaMotion.fade(180)) togetherWith
                    (slideOutHorizontally(animationSpec = tween(220)) { it / 10 } + fadeOut(McaMotion.fade(140)))
            }
        },
        label = "settingsSectionContent",
        modifier = modifier.fillMaxSize()
    ) { targetSection ->
        val pageKey = targetSection?.name ?: "settings-hub"
        pageStateHolder.SaveableStateProvider(pageKey) {
            if (targetSection == null) {
                if (searchOpen) {
                    SettingsSearchPage(
                        query = searchQuery,
                        onQueryChange = { searchQuery = it },
                        onClose = closeSearch,
                        onOpenSection = { entry ->
                            closeSearch()
                            reveal.revealTo(entry.spotId)
                            section = entry.section
                        }
                    )
                } else {
                    SettingsHubContent(
                        state = state,
                        onOpenSection = { target ->
                            section = target
                        },
                        onClose = onBack,
                        onOpenSearch = { searchOpen = true }
                    )
                }
            } else {
                val detailSection = targetSection
                // 聊天背景页的展开状态活在这里：它同时决定页面内容与详情页标题是否显示，
                // 必须由两者的共同父级持有（面板自己持有会让标题永远关不掉）。
                var appearanceBackgroundPageOpen by rememberSaveable { mutableStateOf(false) }
                SettingsDetailScreen(
                    section = detailSection,
                    // Inside the RUNTIME section, a nested cloud-speech page closes back to the
                    // runtime page instead of skipping straight out of the section.
                    onNavigateUp = {
                        if (detailSection == SettingsSection.RUNTIME && cloudSpeechOpen) {
                            cloudSpeechOpen = false
                        } else {
                            navigateBackToHub()
                        }
                    },
                    onCloseSettings = onBack,
                    reveal = reveal,
                    titleOverride = if (detailSection == SettingsSection.RUNTIME && cloudSpeechOpen) {
                        cloudSpeechState?.title
                    } else {
                        null
                    },
                    hideHeader = detailSection == SettingsSection.APPEARANCE &&
                        appearanceBackgroundPageOpen
                ) {
                    when (detailSection) {
                        SettingsSection.RUNTIME -> if (cloudSpeechOpen && cloudSpeechState != null) {
                            SettingsCloudSpeechScreen(
                                state = cloudSpeechState,
                                actions = cloudSpeechActions,
                                showStandaloneTitle = false,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            RuntimeScreen(
                                state = state,
                                speechModels = speechModels,
                                onSpeechDownload = onSpeechDownload,
                                onSpeechDelete = onSpeechDelete,
                                onSpeechTierSelect = onSpeechTierSelect,
                                onSpeechLanguageSelect = onSpeechLanguageSelect,
                                onSpeechVoiceSelect = onSpeechVoiceSelect,
                                onSpeechVoicePreview = onSpeechVoicePreview,
                                cloudSpeechEntry = cloudSpeechEntry,
                                onOpenCloudSpeech = openCloudSpeech,
                                offlineTranslationStatus = offlineTranslationStatus,
                                offlineTranslationStatusKind = offlineTranslationStatusKind,
                                offlineTranslationInstalled = offlineTranslationInstalled,
                                offlineTranslationInstalling = offlineTranslationInstalling,
                                offlineTranslationDownloading = offlineTranslationDownloading,
                                offlineTranslationDownloadProgress = offlineTranslationDownloadProgress,
                                onImportOfflineTranslation = onImportOfflineTranslation,
                                onCancelOfflineTranslationImport = onCancelOfflineTranslationImport,
                                onDownloadOfflineTranslation = onDownloadOfflineTranslation,
                                onCancelOfflineTranslationDownload = onCancelOfflineTranslationDownload,
                                modelStorage = modelStorage,
                                onRelocateModelStorageToExternal = onRelocateModelStorageToExternal,
                                onRelocateModelStorageToInternal = onRelocateModelStorageToInternal,
                                onRequestAllFilesAccess = onRequestAllFilesAccess,
                                imageSafetyFilter = imageSafetyFilter,
                                onImageSafetyEnabledChange = onImageSafetyEnabledChange,
                                onImageSafetyThresholdChange = onImageSafetyThresholdChange,
                                onImageSafetyActionModeChange = onImageSafetyActionModeChange,
                                onImportImageSafetyModel = onImportImageSafetyModel,
                                onDownloadImageSafetyModel = onDownloadImageSafetyModel,
                                reveal = reveal,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        SettingsSection.LOGS -> LogsApiScreen(
                            state = state,
                            onRefreshLogs = onRefreshLogs,
                            onRefreshDiagnostics = onRefreshDiagnostics,
                            onExportDiagnostics = onExportDiagnostics,
                            modifier = Modifier.fillMaxSize(),
                            onExportBackup = onExportBackup,
                            onPreviewBackupRestore = onPreviewBackupRestore,
                            reveal = reveal,
                            showStandaloneTitle = false
                        )
                        SettingsSection.PRIVACY -> PrivacyDataScreen(
                            state = state,
                            onClearChatHistory = onClearChatHistory,
                            onClearImageLibrary = onClearImageLibrary,
                            onClearFileLibrary = onClearFileLibrary,
                            onPersistentPrefixCacheEnabledChanged = onPersistentPrefixCacheEnabledChanged,
                            onClearPersistentPrefixCache = onClearPersistentPrefixCache,
                            // D5: the memory controls live in the assistant editor, not here, so the
                            // privacy placeholder card navigates instead of pretending to own them.
                            onOpenAssistantEditor = onOpenAssistantEditor,
                            modifier = Modifier.fillMaxSize(),
                            reveal = reveal,
                            showStandaloneTitle = false
                        )
                        SettingsSection.DEVICE -> SettingsDeviceScreen(
                            modifier = Modifier.fillMaxSize(),
                            reveal = reveal,
                            showStandaloneTitle = false
                        )
                        SettingsSection.SEARCH -> SearchSettingsScreen(
                            state = state.webSearch,
                            onSave = onSaveWebSearchSettings,
                            onPreflight = onPreflightWebSearch,
                            onTest = onTestWebSearch,
                            onTestTurn = onTestWebSearchTurn,
                            onClearDiagnostics = onClearWebSearchDiagnostics,
                            onOpenWebPage = onOpenWebPage,
                            modifier = Modifier.fillMaxSize(),
                            reveal = reveal,
                            showStandaloneTitle = false
                        )
                        SettingsSection.APPEARANCE -> SettingsAppearancePanel(
                            chatBackgroundPageOpen = appearanceBackgroundPageOpen,
                            onChatBackgroundPageOpenChange = { open ->
                                appearanceBackgroundPageOpen = open
                            },
                            selected = appearanceThemeChoice,
                            onSelect = onAppearanceThemeChoiceChange,
                            icon = appearanceIcon,
                            onSelectIcon = onSelectAppearanceIcon,
                            onReplayOnboarding = onReplayOnboarding,
                            chatBackground = chatBackground,
                            onChooseChatBackground = onChooseChatBackground,
                            onChatBackgroundChange = onChatBackgroundChange,
                            modifier = Modifier.fillMaxSize(),
                            reveal = reveal
                        )
                        SettingsSection.EXPERIMENTS -> ExperimentsScreen(
                            state = state,
                            onChatLocalToolsEnabledChanged = onChatLocalToolsEnabledChanged,
                            onRichBlocksEnabledChanged = onRichBlocksEnabledChanged,
                            agentApprovalPreset = agentApprovalPreset,
                            onAgentApprovalPresetChanged = onAgentApprovalPresetChanged,
                            onOpenWebSearch = onOpenWebSearch,
                            modifier = Modifier.fillMaxSize(),
                            reveal = reveal,
                            showStandaloneTitle = false
                        )
                        SettingsSection.ABOUT -> SettingsAboutScreen(
                            state = state,
                            onCheckUpdate = onCheckUpdate,
                            onDownloadUpdate = onDownloadUpdate,
                            onInstallUpdate = onInstallUpdate,
                            onOpenRelease = onOpenRelease,
                            onOpenWebPage = onOpenWebPage,
                            onReplayOnboarding = onReplayOnboarding,
                            onAutoCheckChanged = onAutoCheckChanged,
                            onRecheckAccelerator = onRecheckAccelerator,
                            reveal = reveal,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }
    }
}

/**
 * Settings -> Appearance. The three-way control itself lives in `:core:designsystem` so the same
 * rows can be reused elsewhere; this page only supplies the detail page's scroll body and padding.
 * Back, title and close stay in [SettingsDetailScreen]'s header, so no second navigation bar is
 * drawn here.
 */
@Composable
private fun SettingsAppearanceScreen(
    selected: McaAppearanceThemeChoice,
    onSelect: (McaAppearanceThemeChoice) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            McaAppearanceSection(selected = selected, onSelect = onSelect)
        }
    }
}

@Composable
private fun SettingsHubContent(
    state: SettingsUiState,
    onOpenSection: (SettingsSection) -> Unit,
    onClose: () -> Unit,
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = rememberMcaHaptics()
    val listState = rememberLazyListState()
    Box(
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassPageCanvas()
    ) {
        McaSoftGlassPageScope(resetBackdrop = true, canvasOwned = true) {
            SettingsHubBackdrop(Modifier.matchParentSize())
            Column(Modifier.fillMaxSize()) {
                SettingsHubTopBar(onClose = onClose)
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .mcaTopScrollEdgeFade(scrolled = listState.canScrollBackward, fadeHeight = 18.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                item(key = "hero") {
                    SettingsHero(state = state)
                }
                // The dashboard's only text entry point: it sits directly above the section list so a
                // user who knows the name of a setting never has to read the cards first.
                item(key = "search") {
                    SettingsSearchEntryField(
                        onClick = {
                            haptics.tick()
                            onOpenSearch()
                        }
                    )
                }
                item(key = "sections-title") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.settings_screens_hub_sections_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = stringResource(
                                R.string.settings_screens_hub_section_count,
                                SettingsSection.entries.size
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                item(key = "sections-grid") {
                    SettingsSectionGrid(
                        state = state,
                        onSectionClick = { target ->
                            // The dashboard has no selected chip to re-tap, so this grid is the
                            // single tactile owner: one tick per opened section, and the detail
                            // page's back gesture never ticks a second time.
                            haptics.tick()
                            onOpenSection(target)
                        }
                    )
                }
                item(key = "privacy-note") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, start = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = McaIcons.Shield,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.settings_screens_hub_privacy_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun SettingsHubTopBar(
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "MCA · LOCAL CONTROL",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 1.1.sp
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.settings_screens_hub_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.settings_screens_hub_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        McaIconButton(
            // The glyph is a close X, but the action leaves settings and returns to chat; the
            // frozen accessibility contract names what the button does, not which glyph it draws.
            contentDescription = stringResource(R.string.settings_screens_hub_back_to_chat),
            onClick = onClose,
            glyphSize = McaIconSize.M
        ) {
            Icon(McaIcons.Close, contentDescription = null)
        }
    }
}

@Composable
private fun SettingsHubBackdrop(modifier: Modifier = Modifier) {
    val dark = LocalMcaDarkTheme.current
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val dotColor = MaterialTheme.colorScheme.onSurface.copy(
        alpha = if (dark) 0.12f else 0.055f
    )
    Box(
        modifier = modifier.drawWithCache {
            val topCenter = Offset(size.width * 0.96f, 0f)
            val topRadius = size.width * 0.92f
            val topBrush = Brush.radialGradient(
                colors = listOf(primary.copy(alpha = if (dark) 0.16f else 0.075f), Color.Transparent),
                center = topCenter,
                radius = topRadius
            )
            val bottomCenter = Offset(0f, size.height * 0.86f)
            val bottomRadius = size.width * 0.74f
            val bottomBrush = Brush.radialGradient(
                colors = listOf(secondary.copy(alpha = if (dark) 0.10f else 0.045f), Color.Transparent),
                center = bottomCenter,
                radius = bottomRadius
            )
            val step = 20.dp.toPx()
            val originX = size.width - 18.dp.toPx()
            val originY = 58.dp.toPx()
            val dotRadius = 1.dp.toPx()
            onDrawBehind {
                drawCircle(brush = topBrush, radius = topRadius, center = topCenter)
                drawCircle(brush = bottomBrush, radius = bottomRadius, center = bottomCenter)
                for (column in 0 until 6) {
                    for (row in 0 until 4) {
                        drawCircle(
                            color = dotColor,
                            radius = dotRadius,
                            center = Offset(originX - column * step, originY + row * step)
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun SettingsHero(
    state: SettingsUiState,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    val orbitTransition = rememberInfiniteTransition(label = "settingsHeroOrbit")
    val orbitAngle = orbitTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 28000, easing = LinearEasing)
        ),
        label = "settingsHeroOrbitAngle"
    )
    val shape = RoundedCornerShape(28.dp)
    val stats = state.stats
    val search = state.webSearch

    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 202.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF0B1424),
                        Color(0xFF0F1D33),
                        Color(0xFF0A1725)
                    )
                )
            )
            .mcaCrispHairline(primary.copy(alpha = 0.42f), shape)
    ) {
        Box(
            Modifier
                .matchParentSize()
                .drawWithCache {
                    val orbitCenter = Offset(size.width * 0.78f, size.height * 0.47f)
                    val orbitRadius = size.minDimension * 0.40f
                    val glowRadius = orbitRadius * 1.9f
                    val glowBrush = Brush.radialGradient(
                        colors = listOf(Color(0xFF4C8DFF).copy(alpha = 0.26f), Color.Transparent),
                        center = orbitCenter,
                        radius = glowRadius
                    )
                    val strokePx = 1.dp.toPx()
                    val ringStroke = Stroke(width = strokePx)
                    val satGlowRadius = 9.dp.toPx()
                    val satCoreRadius = 3.dp.toPx()
                    val innerDotRadius = 2.dp.toPx()
                    val innerOrbitRadius = orbitRadius * 0.62f
                    val lineYs = floatArrayOf(
                        size.height * 0.41f,
                        size.height * 0.58f,
                        size.height * 0.75f
                    )
                    onDrawBehind {
                        drawCircle(brush = glowBrush, radius = glowRadius, center = orbitCenter)
                        drawCircle(
                            color = Color(0xFF8AB4F8).copy(alpha = 0.25f),
                            radius = orbitRadius,
                            center = orbitCenter,
                            style = ringStroke
                        )
                        drawCircle(
                            color = Color(0xFF8AB4F8).copy(alpha = 0.11f),
                            radius = innerOrbitRadius,
                            center = orbitCenter,
                            style = ringStroke
                        )
                        for (y in lineYs) {
                            drawLine(
                                color = Color.White.copy(alpha = 0.028f),
                                start = Offset(0f, y),
                                end = Offset(size.width, y),
                                strokeWidth = strokePx
                            )
                        }
                        val radians = (orbitAngle.value * PI / 180.0)
                        val satellite = Offset(
                            x = orbitCenter.x + cos(radians).toFloat() * orbitRadius,
                            y = orbitCenter.y + sin(radians).toFloat() * orbitRadius
                        )
                        drawCircle(Color(0xFF8AB4F8).copy(alpha = 0.16f), satGlowRadius, satellite)
                        drawCircle(Color(0xFFDCEAFF), satCoreRadius, satellite)
                        val inner = Offset(
                            x = orbitCenter.x + cos(radians + PI * 0.7).toFloat() * innerOrbitRadius,
                            y = orbitCenter.y + sin(radians + PI * 0.7).toFloat() * innerOrbitRadius
                        )
                        drawCircle(Color(0xFF8AB4F8).copy(alpha = 0.82f), innerDotRadius, inner)
                    }
                }
        )
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                text = "LOCAL INTELLIGENCE",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF8AB4F8),
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.6.sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.settings_screens_hero_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFF2F6FF)
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.settings_screens_hero_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFA9BDDA)
            )
            Spacer(Modifier.height(16.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HeroStatusPill(
                    label = stringResource(
                        R.string.settings_screens_hero_status_pill,
                        stats.hubRuntimeLabel()
                    ),
                    tone = stats.hubRuntimeTone()
                )
                HeroStatusPill(
                    label = stringResource(
                        R.string.settings_screens_hero_model_pill,
                        stats.hubModelLabel()
                    ),
                    tone = if (stats.loaded) SettingsSectionTone.ONLINE else SettingsSectionTone.NEUTRAL
                )
                HeroStatusPill(
                    label = stringResource(
                        R.string.settings_screens_hero_search_pill,
                        search.hubStatusLabel()
                    ),
                    tone = search.hubStatusTone()
                )
            }
        }
    }
}

@Composable
private fun HeroStatusPill(
    label: String,
    tone: SettingsSectionTone,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(percent = 50)
    Row(
        modifier = modifier
            .widthIn(max = 240.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(0.5.dp, Color.White.copy(alpha = 0.14f), shape)
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(heroToneColor(tone))
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFFD9E6F7),
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SettingsSectionGrid(
    state: SettingsUiState,
    onSectionClick: (SettingsSection) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val columns = if (maxWidth < 350.dp || fontScale >= 1.3f) 1 else 2
        val rows = remember(columns) { SettingsSection.entries.chunked(columns) }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            rows.forEach { rowSections ->
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    rowSections.forEach { section ->
                        SettingsSectionCard(
                            section = section,
                            status = section.hubStatus(state),
                            onClick = { onSectionClick(section) },
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                    }
                    repeat(columns - rowSections.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionCard(
    section: SettingsSection,
    status: SettingsSectionStatus,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val dark = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val accent = MaterialTheme.colorScheme.primary
    val surface = if (dark) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        MaterialTheme.colorScheme.surface
    }
    val shape = RoundedCornerShape(24.dp)
    val interaction = remember { MutableInteractionSource() }
    val borderColor = accent.copy(alpha = if (dark) 0.24f else 0.14f)

    Box(
        modifier = modifier
            .heightIn(min = 188.dp)
            // Dark mode and Soft-Light Glass separate elevated cards optically without muddy
            // RenderNode interior drop shadows.
            .then(
                if (dark || softGlass) Modifier else Modifier.shadow(elevation = 2.dp, shape = shape, clip = false)
            )
            .mcaSoftGlass(shape)
            .clip(shape)
            .background(surface)
            .mcaCrispHairline(borderColor, shape)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClickLabel = stringResource(R.string.settings_section_open, section.titleText()),
                onClick = onClick
            )
            .mcaPressScale(interaction)
            .semantics(mergeDescendants = true) {
                stateDescription = status.label
            }
    ) {
        Box(
            Modifier
                .matchParentSize()
                .drawWithCache {
                    val glowCenter = Offset(size.width, 0f)
                    val glowRadius = size.width * 0.92f
                    val glowBrush = Brush.radialGradient(
                        colors = listOf(
                            accent.copy(alpha = if (dark) 0.15f else 0.075f),
                            Color.Transparent
                        ),
                        center = glowCenter,
                        radius = glowRadius
                    )
                    onDrawBehind {
                        drawCircle(brush = glowBrush, radius = glowRadius, center = glowCenter)
                    }
                }
        )
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = if (dark) 0.16f else 0.09f))
                        .border(
                            width = 0.5.dp,
                            color = accent.copy(alpha = 0.22f),
                            shape = RoundedCornerShape(12.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = section.icon(),
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Spacer(Modifier.weight(1f))
                SettingsStatusBadge(status)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = section.titleText(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = section.summaryText(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 18.sp
            )
            Spacer(Modifier.weight(1f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.settings_screens_section_enter),
                    style = MaterialTheme.typography.labelMedium,
                    color = accent,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = McaIcons.ChevronRight,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsStatusBadge(
    status: SettingsSectionStatus,
    modifier: Modifier = Modifier
) {
    val color = toneColor(status.tone)
    val shape = RoundedCornerShape(percent = 50)
    Row(
        modifier = modifier
            .clip(shape)
            .background(color.copy(alpha = 0.10f))
            .border(0.5.dp, color.copy(alpha = 0.24f), shape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(5.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = status.label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SettingsDetailScreen(
    section: SettingsSection,
    onNavigateUp: () -> Unit,
    onCloseSettings: () -> Unit,
    modifier: Modifier = Modifier,
    reveal: SettingsRevealState? = null,
    /** 展开聊天背景页时关掉详情页标题，避免双层标题与两条不同的返回路径（见 `SettingsDetailHeader`）。 */
    hideHeader: Boolean = false,
    /**
     * Nested page title (e.g. the independent cloud-speech page): replaces the big title while the
     * breadcrumb keeps naming the owning section, so the user always knows where "back" goes.
     */
    titleOverride: String? = null,
    content: @Composable () -> Unit
) {
    var dragY by remember(section) { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    val dismissThreshold = with(density) { 88.dp.toPx() }
    val flickThreshold = with(density) { 900.dp.toPx() }
    val minFlickDistance = with(density) { 24.dp.toPx() }
    val scope = rememberCoroutineScope()
    val settleAnimation = remember(section) { Animatable(0f) }
    val dragState = rememberDraggableState { delta ->
        dragY = (dragY + delta).coerceAtLeast(0f)
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .mcaSoftGlassPageCanvas()
    ) {
        McaSoftGlassPageScope(resetBackdrop = true, canvasOwned = true) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationY = dragY }
            ) {
                SettingsDetailHeader(
                    section = section,
                    titleOverride = titleOverride,
                    onNavigateUp = onNavigateUp,
                    onCloseSettings = onCloseSettings,
                    visible = !hideHeader,
                    modifier = Modifier.draggable(
                        state = dragState,
                        orientation = Orientation.Vertical,
                        onDragStarted = {
                            scope.launch { settleAnimation.stop() }
                        },
                        onDragStopped = { velocity ->
                            val flicked = velocity > flickThreshold && dragY > minFlickDistance
                            if (dragY > dismissThreshold || flicked) {
                                dragY = 0f
                                onNavigateUp()
                            } else {
                                scope.launch {
                                    settleAnimation.snapTo(dragY)
                                    settleAnimation.animateTo(
                                        targetValue = 0f,
                                        animationSpec = tween(220)
                                    ) {
                                        dragY = value
                                    }
                                }
                            }
                        }
                    )
                )
                SettingsRevealBanner(reveal = reveal)
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun SettingsDetailHeader(
    section: SettingsSection,
    onNavigateUp: () -> Unit,
    onCloseSettings: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 为 false 时整条标题栏不渲染。
     *
     * A2：聊天背景页嵌在外观分区里，但它自带「← 聊天背景」标题。两层标题同时出现时，详情页的返回
     * 箭头会跳过外观面板直接退出分区，与页面自己的返回不一致；所以展开背景页时由调用方把这里关掉，
     * 只留页面自己的标题与返回。
     */
    visible: Boolean = true,
    /**
     * Nested page title; null keeps the section title. The breadcrumb above always names the owning
     * section, so an embedded page never looks like a brand-new top-level destination.
     */
    titleOverride: String? = null
) {
    if (!visible) return
    val softGlass = LocalMcaSoftGlassTheme.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(if (softGlass) Color.Transparent else MaterialTheme.colorScheme.background)
    ) {
        // The handle is decorative; the whole header row below is the drag target so the sheet
        // can be pulled down from either the indicator or the title area.
        Box(
            modifier = Modifier.fillMaxWidth().height(22.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .width(44.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.30f))
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            McaIconButton(
                contentDescription = stringResource(R.string.settings_screens_detail_back_to_hub),
                onClick = onNavigateUp,
                glyphSize = McaIconSize.L
            ) {
                Icon(McaIcons.Back, contentDescription = null)
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = stringResource(R.string.settings_section_breadcrumb, section.titleText()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 0.4.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = titleOverride ?: section.titleText(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            McaIconButton(
                contentDescription = stringResource(R.string.settings_screens_detail_close),
                onClick = onCloseSettings
            ) {
                Icon(McaIcons.Close, contentDescription = null)
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .height(1.dp)
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        )
    }
}

private fun SettingsSection.icon(): ImageVector = when (this) {
    SettingsSection.RUNTIME -> McaIcons.Speed
    SettingsSection.LOGS -> McaIcons.Description
    SettingsSection.PRIVACY -> McaIcons.Shield
    // Storage is the closest available glyph to "what of this phone may be used"; it is not used by
    // any other section card.
    SettingsSection.DEVICE -> McaIcons.Storage
    SettingsSection.SEARCH -> McaIcons.Search
    // Tune is unoccupied in this mapping and is the same glyph the appearance page uses for its
    // "follow system" row, so the card and its content read as one control family.
    SettingsSection.APPEARANCE -> McaIcons.Tune
    SettingsSection.EXPERIMENTS -> McaIcons.Science
    SettingsSection.ABOUT -> McaIcons.Info
}

/**
 * The compact badge of one dashboard card.
 *
 * Composable on purpose: each label is a `stringResource`, and the log badge carries a positional
 * count. Both call sites (the grid and the card) are composable, so resolution stays there instead of
 * pulling a Context into the state model.
 */
@Composable
private fun SettingsSection.hubStatus(state: SettingsUiState): SettingsSectionStatus {
    val stats = state.stats
    return when (this) {
        SettingsSection.RUNTIME -> SettingsSectionStatus(
            label = stats.hubRuntimeLabel(),
            tone = stats.hubRuntimeTone()
        )
        SettingsSection.LOGS -> SettingsSectionStatus(
            label = when {
                state.logs.isEmpty() -> stringResource(R.string.settings_screens_status_unavailable)
                state.logs.size > 99 ->
                    stringResource(R.string.settings_screens_status_log_count_capped)
                else -> stringResource(R.string.settings_screens_status_log_count, state.logs.size)
            },
            tone = if (state.logs.isEmpty()) SettingsSectionTone.NEUTRAL else SettingsSectionTone.INFO
        )
        SettingsSection.PRIVACY -> SettingsSectionStatus(
            label = stringResource(R.string.settings_screens_status_on_device),
            tone = SettingsSectionTone.ONLINE
        )
        // 设备授权全部默认关闭，且没有后台状态可读，所以这里只报"默认关闭"。
        SettingsSection.DEVICE -> SettingsSectionStatus(
            label = stringResource(R.string.settings_screens_status_off_by_default),
            tone = SettingsSectionTone.NEUTRAL
        )
        SettingsSection.SEARCH -> SettingsSectionStatus(
            label = state.webSearch.hubStatusLabel(),
            tone = state.webSearch.hubStatusTone()
        )
        // Purely device-local and applied the moment it is chosen, so it has no failure or busy
        // state to report: "本机" mirrors the privacy card's device-local wording.
        SettingsSection.APPEARANCE -> SettingsSectionStatus(
            label = stringResource(R.string.settings_screens_status_on_device),
            tone = SettingsSectionTone.ONLINE
        )
        SettingsSection.EXPERIMENTS -> SettingsSectionStatus(
            label = stringResource(R.string.settings_screens_status_preview),
            tone = SettingsSectionTone.INFO
        )
        SettingsSection.ABOUT -> {
            val update = state.appUpdate
            val rawVersion = update.currentVersionName.trim()
            val versionLabel = when {
                rawVersion.isBlank() -> stringResource(R.string.settings_screens_version_fallback)
                rawVersion.startsWith("v", ignoreCase = true) -> rawVersion
                else -> "v$rawVersion"
            }
            when {
                update.status.contains("DOWNLOAD", ignoreCase = true) -> SettingsSectionStatus(
                    label = stringResource(R.string.settings_screens_status_updating),
                    tone = SettingsSectionTone.INFO
                )
                update.status.contains("READY", ignoreCase = true) ||
                    update.status.contains("DOWNLOADED", ignoreCase = true) -> SettingsSectionStatus(
                    label = stringResource(R.string.settings_screens_status_pending_install),
                    tone = SettingsSectionTone.WARNING
                )
                else -> SettingsSectionStatus(
                    label = versionLabel,
                    tone = SettingsSectionTone.INFO
                )
            }
        }
    }
}

@Composable
private fun RuntimeStats.hubRuntimeLabel(): String = when {
    loaded -> stringResource(R.string.settings_screens_runtime_online)
    !modelPath.isNullOrBlank() -> stringResource(R.string.settings_screens_runtime_loading)
    else -> stringResource(R.string.settings_screens_runtime_idle)
}

private fun RuntimeStats.hubRuntimeTone(): SettingsSectionTone = when {
    loaded -> SettingsSectionTone.ONLINE
    !modelPath.isNullOrBlank() -> SettingsSectionTone.INFO
    else -> SettingsSectionTone.NEUTRAL
}

@Composable
private fun RuntimeStats.hubModelLabel(): String {
    if (!loaded && modelPath.isNullOrBlank()) {
        return stringResource(R.string.settings_screens_model_not_loaded)
    }
    val fileName = modelPath
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.takeIf { it.isNotBlank() }
        ?: return stringResource(R.string.settings_screens_model_local)
    val base = fileName.substringBeforeLast('.', fileName).ifBlank { fileName }
    return if (base.length <= 22) base else base.take(21) + "…"
}

@Composable
private fun WebSearchSettingsUiState.hubStatusLabel(): String = when {
    !enabled -> stringResource(R.string.settings_screens_search_disabled)
    realSearchConfigured -> stringResource(R.string.settings_screens_search_configured)
    configured -> stringResource(R.string.settings_screens_search_endpoint_ready)
    else -> stringResource(R.string.settings_screens_search_pending)
}

private fun WebSearchSettingsUiState.hubStatusTone(): SettingsSectionTone = when {
    !enabled -> SettingsSectionTone.NEUTRAL
    realSearchConfigured -> SettingsSectionTone.ONLINE
    configured -> SettingsSectionTone.INFO
    else -> SettingsSectionTone.WARNING
}

@Composable
private fun toneColor(tone: SettingsSectionTone): Color {
    val dark = LocalMcaDarkTheme.current
    return when (tone) {
        SettingsSectionTone.ONLINE -> if (dark) Color(0xFF81C995) else Color(0xFF188038)
        SettingsSectionTone.INFO -> MaterialTheme.colorScheme.primary
        SettingsSectionTone.WARNING -> if (dark) Color(0xFFFDD663) else Color(0xFFB06000)
        SettingsSectionTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
}

private fun heroToneColor(tone: SettingsSectionTone): Color = when (tone) {
    SettingsSectionTone.ONLINE -> Color(0xFF81C995)
    SettingsSectionTone.INFO -> Color(0xFF8AB4F8)
    SettingsSectionTone.WARNING -> Color(0xFFFDD663)
    SettingsSectionTone.NEUTRAL -> Color(0xFF9AA0A6)
}

internal fun SettingsSection.sectionIcon(): ImageVector = icon()
