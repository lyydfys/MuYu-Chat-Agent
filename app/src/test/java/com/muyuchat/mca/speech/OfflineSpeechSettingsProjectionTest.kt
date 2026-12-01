package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelInstallResult
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页投影的契约测试。
 *
 * 守的是“界面会不会骗人”：没装模型时说没装、已装模型报真实体积、档位没生效必须告警。
 * 这类问题在真机上极难察觉（界面看起来都正常），只能靠单测钉住。
 */
class OfflineSpeechSettingsProjectionTest {

    private val copy = OfflineSpeechSettingsProjection.Copy(
        systemEngine = "系统语音",
        offlineAsrPrefix = "离线输入",
        offlineTtsPrefix = "离线朗读",
        offlineBothPrefix = "离线输入/朗读",
        installedPrefix = "已安装",
        tierFallbackWarning = "所选档位未安装，当前使用",
        npuUnavailableNote = "该 NPU 模型当前无法启用：安装包内的 sherpa-onnx 未编入 QNN 后端，语音输入将回落系统引擎。",
        unknownSize = "体积未知",
        cardTitle = "语音模型",
        emptyHint = "尚未安装任何离线模型，正在使用系统语音。",
        downloadLabel = "下载",
        deleteLabel = "删除",
        busyLabel = "下载中"
    )

    private fun statusWith(
        vararg installedIds: String,
        tier: SpeechAsrTier = SpeechAsrTier.FAST,
        language: SpeechLanguage = SpeechLanguage.AUTO
    ): OfflineSpeechStatus {
        val ids = installedIds.toSet()
        return OfflineSpeechStatus.from(
            tier = tier,
            installed = { entry: SpeechModelEntry ->
                if (entry.id in ids) {
                    SpeechModelInstallResult(entry.id, File("/tmp/${entry.id}"), 2, entry.sizeBytes)
                } else {
                    null
                }
            },
            ttsUsable = null,
            language = language
        )
    }

    private val languageLabels = OfflineSpeechSettingsProjection.LanguageLabels(
        title = "识别语言",
        auto = "自动",
        chinese = "中文",
        english = "English",
        japanese = "日本語",
        korean = "한국어",
        cantonese = "粵語",
        // Kotlin 字符串里 `$` 是模板起始符：这里要的是 Android 资源里的占位符 %1$s。
        currentFormat = "当前语言：%1\$s",
        followSystem = "跟随系统",
        autoDetected = "自动判定（该模型没有语言提示入口）"
    )

    @Test
    fun withNothingInstalledTheCardSaysItIsUsingTheSystemEngine() {
        val ui = OfflineSpeechSettingsProjection.project(statusWith(), copy)

        assertEquals("系统语音", ui.activeEngineText)
        assertNull("没装模型时不该出现档位告警", ui.tierWarningText)
        assertTrue(ui.rows.isNotEmpty())
        assertTrue("未安装的行必须全部为未安装态", ui.rows.none { it.installed })
    }

    @Test
    fun anInstalledRowShowsTheRealOnDiskSize() {
        val sense = SpeechModelCatalog.senseVoice
        val ui = OfflineSpeechSettingsProjection.project(statusWith(sense.id), copy)

        val row = ui.rows.first { it.id == sense.id }
        assertTrue(row.installed)
        assertTrue(
            "已安装行必须带“已安装”前缀并显示真实体积，实际=${row.sizeText}",
            row.sizeText.startsWith(copy.installedPrefix)
        )
        assertTrue(row.sizeText.contains("228 MB") || row.sizeText.contains("226"))
    }

    @Test
    fun anUninstalledRowShowsTheDownloadSizeSoTheUserKnowsWhatItCosts() {
        val ui = OfflineSpeechSettingsProjection.project(statusWith(), copy)
        val qwen = ui.rows.first { it.id == SpeechModelCatalog.QWEN3_ASR_ID }

        assertTrue("未安装行应显示清单体积: ${qwen.sizeText}", qwen.sizeText.contains("937"))
        assertTrue(qwen.sizeText.contains("MB"))
    }

    @Test
    fun aTierFallbackRaisesAVisibleWarningNamingTheModelActuallyUsed() {
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(SpeechModelCatalog.SENSE_VOICE_ID, tier = SpeechAsrTier.ACCURATE),
            copy
        )

        val warning = ui.tierWarningText
        assertTrue("档位回退必须告警", warning != null && warning.startsWith(copy.tierFallbackWarning))
        assertTrue("告警应点名实际模型", warning!!.contains(SpeechModelCatalog.senseVoice.displayName))
    }

    @Test
    fun theEngineTextDistinguishesAsrOnlyTtsOnlyAndBoth() {
        val asrOnly = OfflineSpeechSettingsProjection.project(
            statusWith(SpeechModelCatalog.SENSE_VOICE_ID), copy
        )
        assertEquals(
            copy.offlineAsrPrefix + " " + SpeechModelCatalog.senseVoice.displayName,
            asrOnly.activeEngineText
        )

        val ttsOnly = OfflineSpeechSettingsProjection.project(
            statusWith(SpeechModelCatalog.KOKORO_TTS_ID), copy
        )
        assertEquals(
            copy.offlineTtsPrefix + " " + SpeechModelCatalog.kokoroTts.displayName,
            ttsOnly.activeEngineText
        )

        val both = OfflineSpeechSettingsProjection.project(
            statusWith(SpeechModelCatalog.SENSE_VOICE_ID, SpeechModelCatalog.KOKORO_TTS_ID), copy
        )
        assertTrue(both.activeEngineText.startsWith(copy.offlineBothPrefix))
    }

    @Test
    fun anInstalledQnnModelIsNotClaimedAsTheActiveEngineAndTheReasonIsVisible() {
        // 2026-11-27 SP-QNN：装齐 QNN 包也只是“已安装”；当前安装包没有 QNN 后端，
        // 生效引擎必须是系统语音，并且同一张卡片要说明原因，不能让用户只看到“没生效”。
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(SpeechModelCatalog.QNN_ZIPFORMER_ID),
            copy
        )

        assertTrue("QNN 行仍显示已安装", ui.rows.first { it.id == SpeechModelCatalog.QNN_ZIPFORMER_ID }.installed)
        assertEquals("没有 QNN 后端时不能声称离线 ASR 生效", copy.systemEngine, ui.activeEngineText)
        assertTrue(
            "必须显示未编入 QNN 后端的原因，实际=${ui.tierWarningText}",
            ui.tierWarningText?.contains(copy.npuUnavailableNote) == true
        )
    }

    @Test
    fun anInstalledQnnModelDoesNotHideAnInstalledCpuModel() {
        // 同时装了 SenseVoice 与 QNN 时：CPU 模型照常生效，QNN 的原因仍要可见。
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(SpeechModelCatalog.SENSE_VOICE_ID, SpeechModelCatalog.QNN_ZIPFORMER_ID),
            copy
        )

        assertEquals(
            copy.offlineAsrPrefix + " " + SpeechModelCatalog.senseVoice.displayName,
            ui.activeEngineText
        )
        assertTrue(
            "QNN 的不可用原因不能因为 CPU 模型可用而消失，实际=${ui.tierWarningText}",
            ui.tierWarningText?.contains(copy.npuUnavailableNote) == true
        )
    }

    @Test
    fun anInstalledStreamingModelIsNamedAsTheActiveEngine() {
        // 流式优先接管按住路径：卡片必须说“离线输入 <流式模型>”，而不是系统语音。
        val streaming = SpeechModelCatalog.streamingZipformerCtc
        val ui = OfflineSpeechSettingsProjection.project(statusWith(streaming.id), copy)

        assertEquals(
            copy.offlineAsrPrefix + " " + streaming.displayName,
            ui.activeEngineText
        )
        assertTrue(ui.rows.first { it.id == streaming.id }.installed)
    }

    @Test
    fun anActiveStreamingModelSuppressesTheOfflineTierFallbackWarning() {
        // 流式模型接管按住路径时，再写“所选档位未安装，当前使用 Qwen3”会与生效引擎文案矛盾：
        // 档位回退描述的是整段识别，而此刻真正在用的是流式模型。
        val streaming = SpeechModelCatalog.streamingZipformerCtc
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(
                streaming.id,
                SpeechModelCatalog.QWEN3_ASR_ID,
                tier = SpeechAsrTier.FAST
            ),
            copy
        )

        assertEquals(
            copy.offlineAsrPrefix + " " + streaming.displayName,
            ui.activeEngineText
        )
        assertNull("流式生效时不再报整段识别的档位回退", ui.tierWarningText)
    }

    @Test
    fun anUninstalledQnnModelAddsNoWarning() {
        // 没装 QNN 时不要凭空制造一条“无法启用”的噪音。
        val ui = OfflineSpeechSettingsProjection.project(statusWith(), copy)

        assertNull(ui.tierWarningText)
    }

    @Test
    fun theBusyModelIsPassedThroughSoOnlyThatRowChanges() {
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(),
            copy,
            busyModelId = SpeechModelCatalog.QWEN3_ASR_ID
        )
        assertEquals(SpeechModelCatalog.QWEN3_ASR_ID, ui.busyModelId)
    }

    @Test
    fun tierOptionsCarryTheirLabelsAndTheSelectionComesFromThePersistedTier() {
        val labels = OfflineSpeechSettingsProjection.TierLabels(fast = "快速", accurate = "高精度")
        val ui = OfflineSpeechSettingsProjection.project(statusWith(), copy, tierLabels = labels)

        assertEquals("fast", ui.selectedTier)
        assertEquals(listOf("fast", "accurate"), ui.tierOptions.map { it.id })
        assertEquals(listOf("快速", "高精度"), ui.tierOptions.map { it.label })
        assertEquals(listOf(true, false), ui.tierOptions.map { it.selected })

        val accurateUi = OfflineSpeechSettingsProjection.project(
            statusWith(tier = SpeechAsrTier.ACCURATE),
            copy,
            tierLabels = labels
        )
        assertEquals("accurate", accurateUi.selectedTier)
        assertTrue(accurateUi.tierOptions.first { it.id == "accurate" }.selected)
        assertTrue(!accurateUi.tierOptions.first { it.id == "fast" }.selected)
    }

    @Test
    fun withoutTierLabelsTheCardKeepsItsPreWiringShape() {
        val ui = OfflineSpeechSettingsProjection.project(statusWith(), copy)

        assertEquals("fast", ui.selectedTier)
        assertTrue("未接线时不应凭空出现档位控件", ui.tierOptions.isEmpty())
    }

    @Test
    fun languageChipsAppearWithTheirLabelsAndThePersistedSelection() {
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(SpeechModelCatalog.SENSE_VOICE_ID),
            copy,
            languageLabels = languageLabels
        )

        assertEquals("识别语言", ui.languageTitle)
        assertEquals(listOf("auto", "zh", "en", "ja", "ko", "yue"), ui.languageOptions.map { it.id })
        assertEquals(
            listOf("自动", "中文", "English", "日本語", "한국어", "粵語"),
            ui.languageOptions.map { it.label }
        )
        assertEquals("默认偏好是 auto", listOf(true, false, false, false, false, false), ui.languageOptions.map { it.selected })
        assertEquals("当前语言：自动", ui.currentLanguageText)
        // 生效引擎文案必须点名真正在用的模型，与语言标签不矛盾。
        assertEquals(
            copy.offlineAsrPrefix + " " + SpeechModelCatalog.senseVoice.displayName,
            ui.activeEngineText
        )
    }

    @Test
    fun japaneseSelectionShowsTheJapaneseChipSelectedAndTheCurrentLanguageSentence() {
        // 新语言（ja）的选中态必须由持久化偏好投影，而不是只把标签加进列表：
        // 六个 chip 里只有 日本語 选中，卡片句子写「当前语言：日本語」。
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(SpeechModelCatalog.SENSE_VOICE_ID, language = SpeechLanguage.JAPANESE),
            copy,
            languageLabels = languageLabels
        )

        assertEquals(listOf("auto", "zh", "en", "ja", "ko", "yue"), ui.languageOptions.map { it.id })
        assertEquals(
            listOf("自动", "中文", "English", "日本語", "한국어", "粵語"),
            ui.languageOptions.map { it.label }
        )
        assertEquals(
            listOf(false, false, false, true, false, false),
            ui.languageOptions.map { it.selected }
        )
        assertEquals("当前语言：日本語", ui.currentLanguageText)
        // ja 下 SenseVoice 是多语种模型，照常生效，语言与引擎不矛盾。
        assertEquals(
            copy.offlineAsrPrefix + " " + SpeechModelCatalog.senseVoice.displayName,
            ui.activeEngineText
        )
        // 持久化标识就是 wireName，设置页回报它即可写回。
        assertEquals("ja", ui.selectedLanguage)
    }

    @Test
    fun koreanAndCantoneseSelectionsMapToTheirOwnChipAndSentence() {
        listOf(
            SpeechLanguage.KOREAN to "한국어",
            SpeechLanguage.CANTONESE to "粵語"
        ).forEach { (language, label) ->
            val ui = OfflineSpeechSettingsProjection.project(
                statusWith(SpeechModelCatalog.SENSE_VOICE_ID, language = language),
                copy,
                languageLabels = languageLabels
            )
            assertEquals(language.wireName, ui.selectedLanguage)
            assertEquals("当前语言：$label", ui.currentLanguageText)
            assertEquals(1, ui.languageOptions.count { it.selected })
            assertEquals(label, ui.languageOptions.first { it.selected }.label)
        }
    }

    @Test
    fun japaneseWithOnlyAChineseStreamingModelSaysFollowSystem() {
        // 流式 zipformer 是中文专用：ja 下它既不能生效，也不能被语言文案点名。
        // 只装它时真实路径是系统语音，卡片必须两边一致地说“跟随系统”。
        val streaming = SpeechModelCatalog.streamingZipformerCtc
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(streaming.id, language = SpeechLanguage.JAPANESE),
            copy,
            languageLabels = languageLabels
        )

        assertEquals("系统语音", ui.activeEngineText)
        assertEquals("当前语言：跟随系统", ui.currentLanguageText)
        assertEquals(
            listOf(false, false, false, true, false, false),
            ui.languageOptions.map { it.selected }
        )
        assertTrue("流式模型仍是已安装行", ui.rows.first { it.id == streaming.id }.installed)
    }

    @Test
    fun withoutAnyOfflineModelTheLanguageBlockIsNotShown() {
        // 未安装任何离线模型时语音输入跟随系统；让用户选语言等于空承诺。
        val ui = OfflineSpeechSettingsProjection.project(statusWith(), copy, languageLabels = languageLabels)

        assertTrue("没有离线模型时不出现语言 chip", ui.languageOptions.isEmpty())
        assertEquals("", ui.languageTitle)
        assertEquals("", ui.currentLanguageText)
    }

    @Test
    fun withoutLanguageLabelsTheCardKeepsItsPreWiringShape() {
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(SpeechModelCatalog.SENSE_VOICE_ID),
            copy
        )

        assertTrue("宿主未接线时不凭空出现语言控件", ui.languageOptions.isEmpty())
        assertEquals("", ui.currentLanguageText)
    }

    @Test
    fun englishWithOnlyAChineseStreamingModelSaysFollowSystemAndNeverClaimsThatModel() {
        // en + 设备上只有中文流式模型：流式被排除、也没有整段模型 → 真实路径是系统语音。
        // 卡片必须同时做到：引擎文案不写流式模型、语言文案写“跟随系统”，
        // 而不是一侧说“流式中文模型生效”、另一侧说“English”。
        val streaming = SpeechModelCatalog.streamingZipformerCtc
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(streaming.id, language = SpeechLanguage.ENGLISH),
            copy,
            languageLabels = languageLabels
        )

        assertEquals("系统语音", ui.activeEngineText)
        assertEquals("当前语言：跟随系统", ui.currentLanguageText)
        assertEquals(listOf(false, false, true, false, false, false), ui.languageOptions.map { it.selected })
        assertTrue("流式模型仍是已安装行", ui.rows.first { it.id == streaming.id }.installed)
    }

    @Test
    fun englishWithAMultilingualModelNamesEnglishAndTheSameModelInTheEngineText() {
        // en + 装了 SenseVoice（多语种）：整段模型承接语音输入，语言文案与引擎文案必须指向
        // 同一个模型/同一个语言，不能出现“English”却写着中文流式模型生效。
        val streaming = SpeechModelCatalog.streamingZipformerCtc
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(
                SpeechModelCatalog.SENSE_VOICE_ID,
                streaming.id,
                language = SpeechLanguage.ENGLISH
            ),
            copy,
            languageLabels = languageLabels
        )

        assertEquals(
            copy.offlineAsrPrefix + " " + SpeechModelCatalog.senseVoice.displayName,
            ui.activeEngineText
        )
        assertEquals("当前语言：English", ui.currentLanguageText)
        assertEquals(listOf(false, false, true, false, false, false), ui.languageOptions.map { it.selected })
    }

    @Test
    fun anActiveQwen3ModelReportsAutoDetectionInsteadOfPretendingThePreferenceApplies() {
        // Qwen3-ASR 没有语言提示入口：偏好 zh/en 时它仍然自动判定语种。
        // 卡片必须如实说“自动判定（该模型没有语言提示入口）”，不能假装 English 已生效。
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(
                SpeechModelCatalog.QWEN3_ASR_ID,
                tier = SpeechAsrTier.ACCURATE,
                language = SpeechLanguage.ENGLISH
            ),
            copy,
            languageLabels = languageLabels
        )

        assertEquals(
            copy.offlineAsrPrefix + " " + SpeechModelCatalog.qwen3Asr.displayName,
            ui.activeEngineText
        )
        assertEquals(
            "当前语言：" + languageLabels.autoDetected,
            ui.currentLanguageText
        )
        assertEquals(listOf(false, false, true, false, false, false), ui.languageOptions.map { it.selected })
    }

    @Test
    fun englishStreamingModelIsNamedAsTheActiveEngineForEnglish() {
        // en 下装了英文专用流式模型：设置页“正在使用”必须点名它，而不是说英文流式不可用。
        val english = SpeechModelCatalog.streamingZipformerEn
        val ui = OfflineSpeechSettingsProjection.project(
            statusWith(english.id, language = SpeechLanguage.ENGLISH),
            copy,
            languageLabels = languageLabels
        )

        assertEquals(
            copy.offlineAsrPrefix + " " + english.displayName,
            ui.activeEngineText
        )
        assertEquals("当前语言：English", ui.currentLanguageText)
        assertTrue("英文流式模型仍应显示为已安装行", ui.rows.first { it.id == english.id }.installed)
    }

    @Test
    fun anActiveStreamingModelUsesThePreferredLanguageInTheSameSentence() {
        // auto/中文下流式模型接管按住路径：语言文案点名的语言必须与生效引擎一致。
        val streaming = SpeechModelCatalog.streamingZipformerCtc
        listOf(SpeechLanguage.AUTO to "当前语言：自动", SpeechLanguage.CHINESE to "当前语言：中文")
            .forEach { (language, expectedText) ->
                val ui = OfflineSpeechSettingsProjection.project(
                    statusWith(streaming.id, language = language),
                    copy,
                    languageLabels = languageLabels
                )
                assertEquals(
                    copy.offlineAsrPrefix + " " + streaming.displayName,
                    ui.activeEngineText
                )
                assertEquals(expectedText, ui.currentLanguageText)
            }
    }
}
