package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelStorage
import com.muyuchat.core.modelstore.StreamingAsrArchitecture
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 流式识别「这次按键走不走流式」的判定契约。
 *
 * 守的是本次任务的硬约束：**没装流式模型时必须完全等价于现状**（整段离线/系统识别），
 * 装了但目录残缺时也不能交给 native 去无声 abort。用真实临时目录而不是 mock，
 * 因为判据本身就是“文件在不在”。
 */
class StreamingAsrLaunchPlanTest {

    private fun tempRoot(): File = Files.createTempDirectory("speech-streaming").toFile()

    private fun fakeInstall(root: File, entry: SpeechModelEntry) {
        val dir = SpeechModelStorage.modelDir(root, entry)
        dir.mkdirs()
        SpeechModelStorage.requiredFilesFor(entry).forEach { name ->
            val file = File(dir, name)
            file.parentFile?.mkdirs()
            file.writeText("fake")
        }
    }

    private fun fakeInstallWithout(root: File, entry: SpeechModelEntry, missing: String) {
        val dir = SpeechModelStorage.modelDir(root, entry)
        dir.mkdirs()
        SpeechModelStorage.requiredFilesFor(entry).forEach { name ->
            if (name != missing) {
                val file = File(dir, name)
                file.parentFile?.mkdirs()
                file.writeText("fake")
            }
        }
    }

    @Test
    fun withoutTheStreamingModelThePressKeepsTheExistingBehaviour() {
        val root = tempRoot()
        val runtime = StreamingAsrRuntime(root)

        assertNull("没装流式模型时不得产出流式计划", runtime.planForThisPress())
        assertFalse(runtime.hasUsableModel())

        // 装了整段模型、没装流式模型：整段离线选择照旧，不因为清单里多了一条流式条目而变化。
        fakeInstall(root, SpeechModelCatalog.senseVoice)
        assertNull(StreamingAsrRuntime(root).planForThisPress())
        assertEquals(
            SpeechModelCatalog.SENSE_VOICE_ID,
            OfflineAsrSelection.decide(SpeechAsrTier.FAST, root).entry?.id
        )
    }

    @Test
    fun aHalfInstalledStreamingModelFallsBackInsteadOfStartingANativeLoad() {
        val root = tempRoot()
        val entry = SpeechModelCatalog.streamingZipformerCtc

        fakeInstallWithout(root, entry, StreamingAsrLaunchPlan.MODEL_FILE)
        assertNull(
            "缺 model.int8.onnx 时必须回落",
            StreamingAsrLaunchPlan.planFor(entry, root)
        )
        assertNull(StreamingAsrRuntime(root).planForThisPress())

        val root2 = tempRoot()
        val dir = SpeechModelStorage.modelDir(root2, entry)
        dir.mkdirs()
        File(dir, StreamingAsrLaunchPlan.MODEL_FILE).writeText("fake")
        File(dir, StreamingAsrLaunchPlan.TOKENS_FILE).writeText("")
        assertNull(
            "0 字节 tokens.txt 是残缺包，交给 native 必失败",
            StreamingAsrLaunchPlan.planFor(entry, root2)
        )
    }

    @Test
    fun aCompleteStreamingModelProducesAPlanWithAbsolutePaths() {
        val root = tempRoot()
        val entry = SpeechModelCatalog.streamingZipformerCtc
        fakeInstall(root, entry)

        val plan = requireNotNull(StreamingAsrLaunchPlan.planFor(entry, root))
        val directory = SpeechModelStorage.modelDir(root, entry)

        assertEquals(entry.id, plan.entryId)
        assertEquals(
            File(directory, StreamingAsrLaunchPlan.MODEL_FILE).absolutePath,
            plan.modelPath
        )
        assertEquals(
            File(directory, StreamingAsrLaunchPlan.TOKENS_FILE).absolutePath,
            plan.tokensPath
        )
        assertEquals(2, plan.threads)
    }

    @Test
    fun runtimeReReadsTheDiskSoARemovedModelStopsStreamingImmediately() {
        val root = tempRoot()
        val entry = SpeechModelCatalog.streamingZipformerCtc
        fakeInstall(root, entry)

        val runtime = StreamingAsrRuntime(root)
        assertEquals(entry.id, runtime.planForThisPress()?.entryId)
        assertTrue(runtime.hasUsableModel())

        SpeechModelStorage.modelDir(root, entry).deleteRecursively()

        assertNull("删掉模型后下一次按键必须回落", runtime.planForThisPress())
        assertFalse(runtime.hasUsableModel())
    }

    @Test
    fun offlineSelectionNeverReturnsTheStreamingEntry() {
        val root = tempRoot()
        val entry = SpeechModelCatalog.streamingZipformerCtc
        fakeInstall(root, entry)

        val decision = OfflineAsrSelection.decide(SpeechAsrTier.FAST, root)

        assertNull("流式条目不能成为松手后整段识别的模型", decision.entry)
        assertTrue("流式条目不进整段选择的已安装列表", decision.installedAsr.isEmpty())
        assertEquals(
            "档位默认模型仍然是 SenseVoice",
            SpeechModelCatalog.SENSE_VOICE_ID,
            SpeechModelCatalog.entryForTier(SpeechAsrTier.FAST)?.id
        )
        assertFalse(SpeechModelCatalog.entryForTier(SpeechAsrTier.FAST)?.streaming == true)
    }

    @Test
    fun englishExcludesTheChineseOnlyStreamingModelWhileAutoAndChineseKeepIt() {
        // 流式 zipformer-ctc 是 `-zh-` 中文专用：English 偏好下交给它只会输出垃圾。
        // 这是「语言真的生效」的核心判据，必须在选择阶段就生效（不是事后清洗结果）。
        val root = tempRoot()
        val streaming = SpeechModelCatalog.streamingZipformerCtc
        fakeInstall(root, streaming)
        // 同时装一个多语种整段模型：en 时端口应当回落它，而不是中文流式模型。
        fakeInstall(root, SpeechModelCatalog.senseVoice)

        assertNull(
            "English 偏好下 StreamAsrLaunchPlan 不得为中文专用流式模型产出计划",
            StreamingAsrLaunchPlan.planFor(streaming, root, SpeechLanguage.ENGLISH)
        )
        val englishRuntime = StreamingAsrRuntime(root, language = { SpeechLanguage.ENGLISH })
        assertNull(englishRuntime.planForThisPress())
        assertFalse(englishRuntime.hasUsableModel())

        // auto / 中文仍然选流式（模型本身支持中文，auto 也让中文模型判定中文）。
        listOf(SpeechLanguage.AUTO, SpeechLanguage.CHINESE).forEach { language ->
            val runtime = StreamingAsrRuntime(root, language = { language })
            assertEquals(
                "$language 下流式模型必须照旧可用",
                streaming.id,
                runtime.planForThisPress()?.entryId
            )
        }

        // 生产端口的第 2 步：en 下整段离线必须选中多语种模型，且 SenseVoice 的语言参数是 en。
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.FAST,
            root = root,
            language = SpeechLanguage.ENGLISH
        )
        assertEquals(SpeechModelCatalog.SENSE_VOICE_ID, decision.entry?.id)
        val offlinePlan = OfflineAsrLaunchPlan.planFor(
            decision = decision,
            root = root,
            language = SpeechLanguage.ENGLISH
        )
        assertTrue(offlinePlan is OfflineAsrPlan.SenseVoice)
        assertEquals("en", (offlinePlan as OfflineAsrPlan.SenseVoice).language)
    }

    @Test
    fun japaneseKoreanAndCantoneseExcludeTheChineseOnlyStreamingModelAndFallBackToWholeSegment() {
        // 流式 zipformer 是 `-zh-` 中文专用：日/韩/粤与 en 用同一条判据排除它。
        // 装了流式中文模型 + 语言=ja 时，流式 plan 必须为 null（端口回落整段识别），
        // 而不是把日语音频喂给中文 CTC。
        val root = tempRoot()
        val streaming = SpeechModelCatalog.streamingZipformerCtc
        fakeInstall(root, streaming)
        // 同时装一个多语种整段模型：回落路径应选中它，并把 ja/ko/yue 真的传给 SenseVoice。
        fakeInstall(root, SpeechModelCatalog.senseVoice)

        listOf(
            SpeechLanguage.JAPANESE to "ja",
            SpeechLanguage.KOREAN to "ko",
            SpeechLanguage.CANTONESE to "yue"
        ).forEach { (language, code) ->
            assertNull(
                "$language 偏好下不得为中文专用流式模型产出计划",
                StreamingAsrLaunchPlan.planFor(streaming, root, language)
            )
            val runtime = StreamingAsrRuntime(root, language = { language })
            assertNull("$language 下按住路径必须回落整段/系统", runtime.planForThisPress())
            assertFalse(runtime.hasUsableModel())

            // 回落整段：多语种的 SenseVoice 被选中，且 sherpa 语言码逐字就是 ja/ko/yue。
            val decision = OfflineAsrSelection.decide(
                tier = SpeechAsrTier.FAST,
                root = root,
                language = language
            )
            assertEquals(SpeechModelCatalog.SENSE_VOICE_ID, decision.entry?.id)
            val plan = OfflineAsrLaunchPlan.planFor(decision, root, language = language)
            assertTrue("$language 下必须产出整段 SenseVoice 计划", plan is OfflineAsrPlan.SenseVoice)
            assertEquals(code, (plan as OfflineAsrPlan.SenseVoice).language)
        }
    }

    @Test
    fun englishWithOnlyAChineseStreamingModelFallsBackToSystemInsteadOfGarbage() {
        // 只装了中文流式模型时，en 下既不能选流式，也没有整段模型可用：
        // 生产端口必须回落系统识别（第 3 步），而不是把英文音频喂给中文 CTC。
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.streamingZipformerCtc)

        assertNull(StreamingAsrRuntime(root, language = { SpeechLanguage.ENGLISH }).planForThisPress())
        assertNull(
            "只装中文流式模型时 en 的整段选择必须为空（交给系统引擎）",
            OfflineAsrSelection.decide(
                tier = SpeechAsrTier.FAST,
                root = root,
                language = SpeechLanguage.ENGLISH
            ).entry
        )

        // 同一台设备切回 auto：流式路径立刻恢复（偏好真的决定路径，而不是永久失效）。
        assertEquals(
            SpeechModelCatalog.STREAMING_ZIPFORMER_CTC_ID,
            StreamingAsrRuntime(root, language = { SpeechLanguage.AUTO }).planForThisPress()?.entryId
        )
    }

    @Test
    fun englishStreamingModelProducesATransducerPlanWithFourImagePaths() {
        val root = tempRoot()
        val entry = SpeechModelCatalog.streamingZipformerEn
        fakeInstall(root, entry)

        val plan = requireNotNull(
            StreamingAsrLaunchPlan.planFor(entry, root, SpeechLanguage.ENGLISH)
        )
        val directory = SpeechModelStorage.modelDir(root, entry)

        assertEquals(entry.id, plan.entryId)
        assertEquals(StreamingAsrArchitecture.ZIPFORMER_TRANSDUCER, plan.architecture)
        assertEquals("", plan.modelPath)
        assertEquals(
            File(directory, StreamingAsrLaunchPlan.TRANSDUCER_ENCODER_FILE).absolutePath,
            plan.encoderPath
        )
        assertEquals(
            File(directory, StreamingAsrLaunchPlan.TRANSDUCER_DECODER_FILE).absolutePath,
            plan.decoderPath
        )
        assertEquals(
            File(directory, StreamingAsrLaunchPlan.TRANSDUCER_JOINER_FILE).absolutePath,
            plan.joinerPath
        )
        assertEquals(
            File(directory, StreamingAsrLaunchPlan.TRANSDUCER_TOKENS_FILE).absolutePath,
            plan.tokensPath
        )
        assertEquals(2, plan.threads)
    }

    @Test
    fun installedChineseAndEnglishStreamingModelsAreSelectedByLanguageAndThenSize() {
        // SP-STREAM-EN 的选择优先级契约：具名语言先选精确匹配，auto 固定选体积最小的
        // 已可用条目（中文 27 MB < 英文 130 MB），同优先级再按体积、最后按清单顺序稳定排序。
        val root = tempRoot()
        val chinese = SpeechModelCatalog.streamingZipformerCtc
        val english = SpeechModelCatalog.streamingZipformerEn
        fakeInstall(root, chinese)
        fakeInstall(root, english)

        listOf(
            SpeechLanguage.CHINESE to chinese.id,
            SpeechLanguage.ENGLISH to english.id,
            // auto 不猜语种：固定规则 = 体积最小的可用条目；当前中文模型更小。
            SpeechLanguage.AUTO to chinese.id
        ).forEach { (language, expectedId) ->
            val runtime = StreamingAsrRuntime(root, language = { language })
            assertEquals(
                "$language 必须按“精确匹配 > auto 体积最小”选条目",
                expectedId,
                runtime.planForThisPress()?.entryId
            )
        }
    }

    @Test
    fun streamingFallbackReasonAndHintMatchTheRealSelectionOutcome() {
        // 提示文案的三/四种组合都由同一个选择结果驱动，UI 不另判一次：
        // 1) 未装流式 + en  → 未安装；
        // 2) 未装流式 + auto → 未安装；
        // 3) 装了匹配的英文流式 → 无提示（空串）；
        // 4) 只装中文流式 + en → 语言不匹配。
        val notInstalledText = "未安装流式模型，本次使用整段识别。"
        val mismatchText = "当前语言没有匹配的流式模型，本次使用整段识别。"

        fun decision(root: File, language: SpeechLanguage) =
            StreamingAsrRuntime(root, language = { language }).decideForThisPress()

        fun hint(root: File, language: SpeechLanguage): String =
            StreamingFallbackHint.text(
                reason = decision(root, language).fallback,
                notInstalledText = notInstalledText,
                languageMismatchText = mismatchText
            )

        // 1) 未装任何流式模型 + en：整段模型可用，提示“未安装”。
        val senseOnly = tempRoot()
        fakeInstall(senseOnly, SpeechModelCatalog.senseVoice)
        assertEquals(
            StreamingAsrFallback.NOT_INSTALLED,
            decision(senseOnly, SpeechLanguage.ENGLISH).fallback
        )
        assertEquals(notInstalledText, hint(senseOnly, SpeechLanguage.ENGLISH))

        // 2) 未装任何流式模型 + auto：同一条“未安装”提示。
        assertEquals(
            StreamingAsrFallback.NOT_INSTALLED,
            decision(senseOnly, SpeechLanguage.AUTO).fallback
        )
        assertEquals(notInstalledText, hint(senseOnly, SpeechLanguage.AUTO))

        // 3) 装了匹配语言的英文流式模型：真的走流式，不显示任何提示。
        val englishReady = tempRoot()
        fakeInstall(englishReady, SpeechModelCatalog.senseVoice)
        fakeInstall(englishReady, SpeechModelCatalog.streamingZipformerEn)
        val englishDecision = decision(englishReady, SpeechLanguage.ENGLISH)
        assertTrue("装了英文流式后必须产出计划而不是回落", englishDecision.plan != null)
        assertNull(englishDecision.fallback)
        assertEquals("", hint(englishReady, SpeechLanguage.ENGLISH))

        // 4) 只装中文流式 + en：语言不匹配，不能把英文音频交给中文模型。
        val chineseOnly = tempRoot()
        fakeInstall(chineseOnly, SpeechModelCatalog.senseVoice)
        fakeInstall(chineseOnly, SpeechModelCatalog.streamingZipformerCtc)
        assertNull(decision(chineseOnly, SpeechLanguage.ENGLISH).plan)
        assertEquals(
            StreamingAsrFallback.LANGUAGE_MISMATCH,
            decision(chineseOnly, SpeechLanguage.ENGLISH).fallback
        )
        assertEquals(mismatchText, hint(chineseOnly, SpeechLanguage.ENGLISH))
    }

    @Test
    fun planFileNamesMatchTheStorageContract() {
        val required = SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.streamingZipformerCtc)
        assertTrue(
            "plan 读取的两个文件名必须出现在安装判定的必需文件里",
            required.containsAll(
                listOf(StreamingAsrLaunchPlan.MODEL_FILE, StreamingAsrLaunchPlan.TOKENS_FILE)
            )
        )
    }

    @Test
    fun partialGateSuppressesBlankAndUnchangedText() {
        assertNull("空 partial 不刷新 UI", StreamingPartialGate.next("", ""))
        assertNull("只有空白也不刷新 UI", StreamingPartialGate.next("", "   "))
        assertNull("与上次相同不刷新 UI", StreamingPartialGate.next("你好", " 你好 "))

        assertEquals("增长的内容要刷新", "你好世界", StreamingPartialGate.next("你好", " 你好世界 "))
        assertEquals("被模型改写的 partial 同样要刷新", "重新识别", StreamingPartialGate.next("你好", "重新识别"))
    }
}
