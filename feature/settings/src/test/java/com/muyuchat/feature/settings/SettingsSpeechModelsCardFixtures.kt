package com.muyuchat.feature.settings

import androidx.compose.runtime.Composable

/**
 * Fixed card states and caller-supplied copy for `SettingsSpeechModelsCard`'s render tests.
 *
 * The card deliberately owns no Chinese copy: every label is a parameter so `:app` can resolve it
 * from `strings_app_speech_models.xml`. That contract is why these fixtures can be written here
 * without touching `settings-surface.golden.txt`: the golden sweep scans the module's **main**
 * sources and `res/values`, while these constants live in the test source set only. The wording is
 * copied from the production resources so a capture shows what a user actually sees.
 *
 * The fixtures also mirror what `OfflineSpeechSettingsProjection` would hand the card, so the tests
 * exercise the real visibility rule (voice section only when the Kokoro row is installed) instead
 * of inventing a state the app can never produce:
 *  * [kokoroInstalled] -- ASR + Kokoro rows installed, voice groups and language chips present;
 *  * [kokoroMissing] -- the Kokoro row exists but is **not installed**, so the host projects an
 *    empty voice section while the ASR language chips stay visible;
 *  * [kokoroInstalledEnglish] -- same card, language preference changed to English;
 *  * [kokoroInstalledSixLanguages] -- the extended production projection: six recognition-language
 *    chips (自动 / 中文 / English / 日本語 / 한국어 / 粵語);
 *  * [kokoroInstalledJapanese] -- the six-chip card with 日本語 selected and the matching sentence.
 *
 * The first three fixtures deliberately still carry **three** chips: their committed baselines are
 * a pixel-freeze from the pre-extension card, and extending those fixtures would rewrite pixels
 * that must not change. The two six-chip fixtures are used by the new dark / large-font / Japanese
 * baselines instead.
 */
internal object SpeechCardFixture {

    const val CARD_TITLE: String = "语音模型"
    const val EMPTY_HINT: String = "尚未安装任何离线模型，正在使用系统语音。"
    const val DOWNLOAD_LABEL: String = "下载"
    const val DELETE_LABEL: String = "删除"
    const val BUSY_LABEL: String = "下载中"

    const val ASR_MODEL_ID: String = "qwen3-asr-0.6b-int8-2026-03-25"
    const val KOKORO_MODEL_ID: String = "kokoro-multi-lang-v1_1"
    const val ASR_ROW_TITLE: String = "Qwen3-ASR-0.6B int8（2026-03-25）"
    const val KOKORO_ROW_TITLE: String = "Kokoro multi-lang v1.1（103 音色）"

    const val VOICE_TITLE: String = "音色"
    const val VOICE_PREVIEW_LABEL: String = "试听"
    const val LANGUAGE_TITLE: String = "识别语言"

    /** The whole sentence the host formats for the current voice (`speech_models_voice_current`). */
    const val CURRENT_VOICE_TEXT: String = "当前音色：中文女声 zf_001"

    /** Stable ids the projection emits: Kokoro `sid` strings and the `SpeechLanguage` wire names. */
    const val SID_ZF_001: String = "3"
    const val SID_ZF_002: String = "4"
    const val SID_ZM_009: String = "58"
    const val SID_AF_MAPLE: String = "0"

    const val LANGUAGE_AUTO: String = "auto"
    const val LANGUAGE_CHINESE: String = "zh"
    const val LANGUAGE_ENGLISH: String = "en"
    const val LANGUAGE_JAPANESE: String = "ja"
    const val LANGUAGE_KOREAN: String = "ko"
    const val LANGUAGE_CANTONESE: String = "yue"

    fun kokoroInstalled(): SettingsSpeechModelsUiState = SettingsSpeechModelsUiState(
        rows = listOf(
            SettingsSpeechModelRowState(
                id = ASR_MODEL_ID,
                title = ASR_ROW_TITLE,
                sizeText = "已安装 42 MB",
                installed = true
            ),
            SettingsSpeechModelRowState(
                id = KOKORO_MODEL_ID,
                title = KOKORO_ROW_TITLE,
                sizeText = "已安装 280 MB",
                installed = true
            )
        ),
        activeEngineText = "离线输入 / 朗读 Qwen3-ASR / Kokoro",
        selectedTier = "fast",
        tierOptions = listOf(
            SettingsSpeechTierOptionUiState(id = "fast", label = "快速", selected = true),
            SettingsSpeechTierOptionUiState(id = "accurate", label = "高精度", selected = false)
        ),
        voiceTitle = VOICE_TITLE,
        currentVoiceText = CURRENT_VOICE_TEXT,
        voicePreviewLabel = VOICE_PREVIEW_LABEL,
        voicePreviewEnabled = true,
        voiceGroups = listOf(
            SettingsSpeechVoiceGroupUiState(
                label = "中文女声",
                voices = listOf(
                    SettingsSpeechVoiceOptionUiState(
                        id = SID_ZF_001,
                        label = "zf_001",
                        selected = true
                    ),
                    SettingsSpeechVoiceOptionUiState(
                        id = SID_ZF_002,
                        label = "zf_002",
                        selected = false
                    )
                )
            ),
            SettingsSpeechVoiceGroupUiState(
                label = "中文男声",
                voices = listOf(
                    SettingsSpeechVoiceOptionUiState(
                        id = SID_ZM_009,
                        label = "zm_009",
                        selected = false
                    )
                )
            ),
            SettingsSpeechVoiceGroupUiState(
                label = "英文女声",
                voices = listOf(
                    SettingsSpeechVoiceOptionUiState(
                        id = SID_AF_MAPLE,
                        label = "af_maple",
                        selected = false
                    )
                )
            )
        ),
        languageTitle = LANGUAGE_TITLE,
        selectedLanguage = LANGUAGE_AUTO,
        languageOptions = languageOptions(selected = LANGUAGE_AUTO),
        currentLanguageText = "当前语言：自动"
    )

    /**
     * Kokoro is **not** installed: the row is still listed (so the user can download it), but the
     * host projects no voice title, no current-voice sentence, no preview button and no groups.
     * The ASR row is installed, so the language chips must still be there.
     */
    fun kokoroMissing(): SettingsSpeechModelsUiState = kokoroInstalled().copy(
        rows = listOf(
            SettingsSpeechModelRowState(
                id = ASR_MODEL_ID,
                title = ASR_ROW_TITLE,
                sizeText = "已安装 42 MB",
                installed = true
            ),
            SettingsSpeechModelRowState(
                id = KOKORO_MODEL_ID,
                title = KOKORO_ROW_TITLE,
                sizeText = "265 MB",
                installed = false
            )
        ),
        activeEngineText = "离线输入 Qwen3-ASR",
        voiceTitle = "",
        currentVoiceText = "",
        voicePreviewLabel = "",
        voicePreviewEnabled = false,
        voiceGroups = emptyList()
    )

    /** Identical card content, but the persisted language preference has moved to English. */
    fun kokoroInstalledEnglish(): SettingsSpeechModelsUiState = kokoroInstalled().copy(
        selectedLanguage = LANGUAGE_ENGLISH,
        languageOptions = languageOptions(selected = LANGUAGE_ENGLISH),
        currentLanguageText = "当前语言：English"
    )

    private fun languageOptions(selected: String): List<SettingsSpeechLanguageOptionUiState> = listOf(
        SettingsSpeechLanguageOptionUiState(
            id = LANGUAGE_AUTO,
            label = "自动",
            selected = selected == LANGUAGE_AUTO
        ),
        SettingsSpeechLanguageOptionUiState(
            id = LANGUAGE_CHINESE,
            label = "中文",
            selected = selected == LANGUAGE_CHINESE
        ),
        SettingsSpeechLanguageOptionUiState(
            id = LANGUAGE_ENGLISH,
            label = "English",
            selected = selected == LANGUAGE_ENGLISH
        )
    )

    /**
     * The production shape after the language extension: six language chips
     * (自动 / 中文 / English / 日本語 / 한국어 / 粵語).
     *
     * Kept separate from [languageOptions] on purpose: the three older baselines freeze the
     * pre-extension three-chip card, and adding chips to those fixtures would change their pixels.
     * The new dark / large-font / Japanese baselines use this six-chip state instead.
     */
    fun kokoroInstalledSixLanguages(): SettingsSpeechModelsUiState = kokoroInstalled().copy(
        languageOptions = sixLanguageOptions(selected = LANGUAGE_AUTO)
    )

    /** Same six chips, but the persisted language is Japanese (new selection state). */
    fun kokoroInstalledJapanese(): SettingsSpeechModelsUiState = kokoroInstalled().copy(
        selectedLanguage = LANGUAGE_JAPANESE,
        languageOptions = sixLanguageOptions(selected = LANGUAGE_JAPANESE),
        currentLanguageText = "当前语言：日本語"
    )

    /**
     * Large multi-group voice catalog (> [VOICE_CATALOG_AUTO_COLLAPSE_THRESHOLD]) mirroring
     * Kokoro's 100+ voices so tests can verify the auto-collapse drawer behaviour.
     */
    fun kokoroInstalledLargeCatalog(): SettingsSpeechModelsUiState = kokoroInstalled().copy(
        voiceGroups = listOf(
            SettingsSpeechVoiceGroupUiState(
                label = "中文女声",
                voices = (1..10).map { index ->
                    val label = "zf_%03d".format(index)
                    SettingsSpeechVoiceOptionUiState(
                        id = index.toString(),
                        label = label,
                        selected = index == 1
                    )
                }
            ),
            SettingsSpeechVoiceGroupUiState(
                label = "中文男声",
                voices = (1..8).map { index ->
                    val sid = 50 + index
                    val label = "zm_%03d".format(index)
                    SettingsSpeechVoiceOptionUiState(
                        id = sid.toString(),
                        label = label,
                        selected = false
                    )
                }
            )
        )
    )

    private fun sixLanguageOptions(selected: String): List<SettingsSpeechLanguageOptionUiState> =
        listOf(
            SettingsSpeechLanguageOptionUiState(
                id = LANGUAGE_AUTO,
                label = "自动",
                selected = selected == LANGUAGE_AUTO
            ),
            SettingsSpeechLanguageOptionUiState(
                id = LANGUAGE_CHINESE,
                label = "中文",
                selected = selected == LANGUAGE_CHINESE
            ),
            SettingsSpeechLanguageOptionUiState(
                id = LANGUAGE_ENGLISH,
                label = "English",
                selected = selected == LANGUAGE_ENGLISH
            ),
            SettingsSpeechLanguageOptionUiState(
                id = LANGUAGE_JAPANESE,
                label = "日本語",
                selected = selected == LANGUAGE_JAPANESE
            ),
            SettingsSpeechLanguageOptionUiState(
                id = LANGUAGE_KOREAN,
                label = "한국어",
                selected = selected == LANGUAGE_KOREAN
            ),
            SettingsSpeechLanguageOptionUiState(
                id = LANGUAGE_CANTONESE,
                label = "粵語",
                selected = selected == LANGUAGE_CANTONESE
            )
        )
}

/**
 * Renders the card under test with the fixed parameter copy.
 *
 * Kept in the test source set: a test-only wrapper instead of a `src/debug` preview, because the
 * production preview (`SettingsSpeechModelsPreviewCard`) must keep rendering the host's real copy.
 */
@Composable
internal fun TestSpeechModelsCard(
    state: SettingsSpeechModelsUiState,
    onSelectVoice: (String) -> Unit = {},
    onSelectLanguage: (String) -> Unit = {},
    onPreviewVoice: () -> Unit = {}
) {
    SettingsSpeechModelsCard(
        state = state,
        title = SpeechCardFixture.CARD_TITLE,
        emptyHint = SpeechCardFixture.EMPTY_HINT,
        downloadLabel = SpeechCardFixture.DOWNLOAD_LABEL,
        deleteLabel = SpeechCardFixture.DELETE_LABEL,
        busyLabel = SpeechCardFixture.BUSY_LABEL,
        onDownload = {},
        onDelete = {},
        onSelectVoice = onSelectVoice,
        onSelectLanguage = onSelectLanguage,
        onPreviewVoice = onPreviewVoice
    )
}
