package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelStorage
import com.muyuchat.core.modelstore.SpeechRuntimeTransport
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「这次按键该不该走离线引擎」的判定契约。
 *
 * 守的是三件在真机上很难复现、但一旦错了就很难看的事：
 * 1. 没有/半装的模型必须回落系统，而不是让 native 去读一个缺文件的目录（那是无声 abort）；
 * 2. 文件布局按条目判定：SenseVoice 单 onnx 与 Qwen3 三段式不能共用一套规则；
 * 3. 只有本模块具备配置构造能力的条目才进离线路径（Qwen3 按官方文档构造，
 *    真机加载仍未验证；QNN 在 AAR 编入 QNN 后端前始终回落，见本轮勘察证据）。
 */
class OfflineAsrLaunchPlanTest {

    private fun tempRoot(): File = Files.createTempDirectory("speech-offline").toFile()

    /** 伪造一个“已安装”的目录：只建出该条目安装判定需要的文件，不复制真实权重。 */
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

    private fun decisionFor(entry: SpeechModelEntry?): OfflineAsrSelection.Decision =
        OfflineAsrSelection.Decision(
            entry = entry,
            exactTierMatch = entry != null,
            installedAsr = listOfNotNull(entry)
        )

    @Test
    fun noInstalledModelFallsBackToTheSystemRecognizer() {
        assertNull(OfflineAsrLaunchPlan.planFor(decisionFor(null), tempRoot()))
    }

    @Test
    fun installedSenseVoiceProducesAPlanWithAbsoluteFilePaths() {
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.senseVoice)

        val plan = OfflineAsrLaunchPlan.planFor(decisionFor(SpeechModelCatalog.senseVoice), root)

        assertTrue("装了完整模型就必须走进离线路径", plan is OfflineAsrPlan.SenseVoice)
        val sense = plan as OfflineAsrPlan.SenseVoice
        val directory = SpeechModelStorage.modelDir(root, SpeechModelCatalog.senseVoice)
        assertEquals(
            File(directory, OfflineAsrLaunchPlan.MODEL_FILE).absolutePath,
            sense.modelPath
        )
        assertEquals(
            File(directory, OfflineAsrLaunchPlan.TOKENS_FILE).absolutePath,
            sense.tokensPath
        )
        // 默认偏好是 auto：不再把中文硬写成 SenseVoice 的语言参数（否则英文语音会退化）。
        assertEquals("默认语言偏好必须传给 sherpa", "auto", sense.language)
        assertTrue("ITN 打开才有数字与标点", sense.useInverseTextNormalization)
        assertEquals("SenseVoice 真机验证时用的就是 2 线程", 2, sense.threads)
        assertEquals(SpeechModelCatalog.SENSE_VOICE_ID, sense.entryId)
    }

    @Test
    fun theSenseVoiceLanguageParameterFollowsThePreference() {
        // 语言偏好 → sherpa 参数：六种偏好都必须真的落进 plan，而不是只改界面。
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.senseVoice)
        val decision = decisionFor(SpeechModelCatalog.senseVoice)

        val expected = mapOf(
            SpeechLanguage.AUTO to "auto",
            SpeechLanguage.CHINESE to "zh",
            SpeechLanguage.ENGLISH to "en",
            SpeechLanguage.JAPANESE to "ja",
            SpeechLanguage.KOREAN to "ko",
            SpeechLanguage.CANTONESE to "yue"
        )
        expected.forEach { (language, code) ->
            val plan = OfflineAsrLaunchPlan.planFor(decision, root, language = language)
            assertTrue("SenseVoice 在多语种偏好下都应产出计划: $language", plan is OfflineAsrPlan.SenseVoice)
            assertEquals("$language 必须映射到 sherpa 语言码", code, (plan as OfflineAsrPlan.SenseVoice).language)
        }
    }

    @Test
    fun japaneseKoreanAndCantoneseRefuseAChineseOnlyPlanEvenWhenTheCallerBypassesSelection() {
        // 与 en 同一条规则：日/韩/粤下中文专用 QNN 模型也不得产出 plan（计划层兜底，防止绕过选择）。
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.qnnZipformerSm8750)
        val qnn = fakeQnnRuntime()!!

        listOf(
            SpeechLanguage.JAPANESE,
            SpeechLanguage.KOREAN,
            SpeechLanguage.CANTONESE
        ).forEach { language ->
            assertNull(
                "$language 偏好下中文专用 QNN 模型不得产出计划",
                OfflineAsrLaunchPlan.planFor(
                    decisionFor(SpeechModelCatalog.qnnZipformerSm8750),
                    root,
                    qnn,
                    language
                )
            )
        }
        // 同一份文件在 auto/zh 下照旧产出计划（排除只由语言触发）。
        assertTrue(
            OfflineAsrLaunchPlan.planFor(
                decisionFor(SpeechModelCatalog.qnnZipformerSm8750),
                root,
                qnn,
                SpeechLanguage.AUTO
            ) is OfflineAsrPlan.QnnZipformerCtc
        )
        assertTrue(
            OfflineAsrLaunchPlan.planFor(
                decisionFor(SpeechModelCatalog.qnnZipformerSm8750),
                root,
                qnn,
                SpeechLanguage.CHINESE
            ) is OfflineAsrPlan.QnnZipformerCtc
        )
    }

    @Test
    fun englishPreferenceRefusesAChineseOnlyPlanEvenWhenTheCallerBypassesSelection() {
        // 防御：选择层已经排除中文专用条目，但计划层也要拒绝，避免绕过选择直接构造 plan
        // 把英文音频交给中文模型。
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.qnnZipformerSm8750)
        val qnn = fakeQnnRuntime()!!

        assertNull(
            "en 偏好下中文专用 QNN 模型不得产出计划",
            OfflineAsrLaunchPlan.planFor(
                decisionFor(SpeechModelCatalog.qnnZipformerSm8750),
                root,
                qnn,
                SpeechLanguage.ENGLISH
            )
        )
        // 同一份文件在 auto/zh 下照旧产出计划（排除只由语言触发）。
        assertTrue(
            OfflineAsrLaunchPlan.planFor(
                decisionFor(SpeechModelCatalog.qnnZipformerSm8750),
                root,
                qnn,
                SpeechLanguage.AUTO
            ) is OfflineAsrPlan.QnnZipformerCtc
        )
    }

    @Test
    fun qwen3HasNoLanguageHintSoEnglishStillUsesItAndThePlanIsUnchanged() {
        // Qwen3-ASR 的官方 Kotlin 配置与随包 native 都没有 language 字段：偏好不会传给它，
        // 它自行判定语种。因此 en 下仍可选中它，且 plan 不因语言偏好而改变任何字段——
        // 界面据此显示“自动判定（该模型没有语言提示入口）”，不伪造 English 已生效。
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.qwen3Asr)
        val decision = decisionFor(SpeechModelCatalog.qwen3Asr)

        val autoPlan = OfflineAsrLaunchPlan.planFor(decision, root, language = SpeechLanguage.AUTO)
        val englishPlan = OfflineAsrLaunchPlan.planFor(decision, root, language = SpeechLanguage.ENGLISH)

        assertTrue(autoPlan is OfflineAsrPlan.Qwen3Asr)
        assertTrue("Qwen3 不是中文专用模型，en 下仍应可用", englishPlan is OfflineAsrPlan.Qwen3Asr)
        assertEquals("语言偏好不得改变 Qwen3 的配置字段", autoPlan, englishPlan)
    }

    @Test
    fun installedQwen3ProducesAPlanMatchingTheOfficialLayout() {
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.qwen3Asr)

        val plan = OfflineAsrLaunchPlan.planFor(decisionFor(SpeechModelCatalog.qwen3Asr), root)

        assertTrue("齐全的 Qwen3 必须产出启动计划", plan is OfflineAsrPlan.Qwen3Asr)
        val qwen = plan as OfflineAsrPlan.Qwen3Asr
        val directory = SpeechModelStorage.modelDir(root, SpeechModelCatalog.qwen3Asr)
        assertEquals(
            File(directory, SpeechModelStorage.QWEN3_CONV_FRONTEND_FILE).absolutePath,
            qwen.convFrontendPath
        )
        assertEquals(
            File(directory, SpeechModelStorage.QWEN3_ENCODER_FILE).absolutePath,
            qwen.encoderPath
        )
        assertEquals(
            File(directory, SpeechModelStorage.QWEN3_DECODER_FILE).absolutePath,
            qwen.decoderPath
        )
        assertEquals(
            "tokenizer 参数是目录而不是单个 tokenizer.json",
            File(directory, SpeechModelStorage.QWEN3_TOKENIZER_DIR).absolutePath,
            qwen.tokenizerDir
        )
        assertEquals(2, qwen.threads)
        assertEquals(SpeechModelCatalog.QWEN3_ASR_ID, qwen.entryId)
    }

    @Test
    fun missingQwen3DecoderFallsBackInsteadOfStartingANativeLoad() {
        val root = tempRoot()
        fakeInstallWithout(root, SpeechModelCatalog.qwen3Asr, SpeechModelStorage.QWEN3_DECODER_FILE)

        assertNull(OfflineAsrLaunchPlan.planFor(decisionFor(SpeechModelCatalog.qwen3Asr), root))
    }

    @Test
    fun missingQwen3TokenizerFileFallsBackInsteadOfStartingANativeLoad() {
        val root = tempRoot()
        fakeInstallWithout(
            root,
            SpeechModelCatalog.qwen3Asr,
            SpeechModelStorage.QWEN3_TOKENIZER_CONFIG_FILE
        )

        assertNull(OfflineAsrLaunchPlan.planFor(decisionFor(SpeechModelCatalog.qwen3Asr), root))
    }

    @Test
    fun missingTokensFileFallsBackInsteadOfStartingANativeLoad() {
        val root = tempRoot()
        val directory = SpeechModelStorage.modelDir(root, SpeechModelCatalog.senseVoice)
        directory.mkdirs()
        File(directory, OfflineAsrLaunchPlan.MODEL_FILE).writeText("fake")

        assertNull(OfflineAsrLaunchPlan.planFor(decisionFor(SpeechModelCatalog.senseVoice), root))
    }

    @Test
    fun emptyModelFileFallsBackInsteadOfStartingANativeLoad() {
        val root = tempRoot()
        val directory = SpeechModelStorage.modelDir(root, SpeechModelCatalog.senseVoice)
        directory.mkdirs()
        File(directory, OfflineAsrLaunchPlan.MODEL_FILE).writeText("")
        File(directory, OfflineAsrLaunchPlan.TOKENS_FILE).writeText("fake")

        assertNull(OfflineAsrLaunchPlan.planFor(decisionFor(SpeechModelCatalog.senseVoice), root))
    }

    @Test
    fun qnnZipformerFallsBackWhenNoQnnRuntimeIsAvailable() {
        // 没有可用的 QNN/HTP 后端（运行库缺失或 native 未编入 QNN）时，即使
        // model.bin + tokens.txt 装齐，也不能构造一个 native 根本执行不了的 plan，
        // 必须显式回落系统 ASR —— 这正是“静默回落却宣称支持”要避免的那条路。
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.qnnZipformer)

        assertNull(OfflineAsrLaunchPlan.planFor(decisionFor(SpeechModelCatalog.qnnZipformer), root))
        assertNull(
            "后端为 null 时 NPU 通道不可启动",
            OfflineAsrLaunchPlan.planFor(decisionFor(SpeechModelCatalog.qnnZipformer), root, null)
        )
        assertFalse(OfflineAsrRuntimeCapability.canLaunch(SpeechRuntimeTransport.QUALCOMM_NPU))
    }

    @Test
    fun qnnZipformerProducesAQnnPlanWhenTheBackendIsReallyUsable() {
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.qnnZipformerSm8750)
        val qnn = fakeQnnRuntime()!!

        val plan = OfflineAsrLaunchPlan.planFor(
            decisionFor(SpeechModelCatalog.qnnZipformerSm8750),
            root,
            qnn
        )

        assertTrue("文件齐全 + 后端可用时必须产出 QNN plan", plan is OfflineAsrPlan.QnnZipformerCtc)
        val qnnPlan = plan as OfflineAsrPlan.QnnZipformerCtc
        val directory = SpeechModelStorage.modelDir(root, SpeechModelCatalog.qnnZipformerSm8750)
        assertEquals(
            File(directory, SpeechModelStorage.QNN_CONTEXT_BINARY_FILE).absolutePath,
            qnnPlan.contextBinaryPath
        )
        assertEquals(
            File(directory, SpeechModelStorage.QNN_TOKENS_FILE).absolutePath,
            qnnPlan.tokensPath
        )
        assertEquals(qnn.backendLibPath, qnnPlan.backendLibPath)
        assertEquals(qnn.systemLibPath, qnnPlan.systemLibPath)
        assertEquals("provider=qnn 的 htpPerfMode 打开（失败只记日志，不致命）", true, qnnPlan.htpPerfMode)
        assertEquals(2, qnnPlan.threads)
        assertEquals(
            "entryId 必须是变体自己的 id，不能回落到常量",
            SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID,
            qnnPlan.entryId
        )
        assertTrue(OfflineAsrRuntimeCapability.canLaunch(SpeechRuntimeTransport.QUALCOMM_NPU, qnn))
    }

    @Test
    fun qnnZipformerDoesNotProduceAPlanWhenTheNativeBinaryStillHasTheRejectionBranch() {
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.qnnZipformerSm8750)
        // 运行库看起来都在，但 native 里仍编着 -DSHERPA_ONNX_ENABLE_QNN=ON 的拒绝文案：
        // 这正是“被回退成官方 AAR 之后”的真实状态，必须判为不可用。
        val qnn = fakeQnnRuntime(hasNativeQnn = false)!!

        assertNull(OfflineAsrLaunchPlan.planFor(
            decisionFor(SpeechModelCatalog.qnnZipformerSm8750),
            root,
            qnn
        ))
        assertFalse(OfflineAsrRuntimeCapability.canLaunch(SpeechRuntimeTransport.QUALCOMM_NPU, qnn))
    }

    @Test
    fun qnnZipformerFallsBackWhenTheContextBinaryIsMissing() {
        val root = tempRoot()
        fakeInstallWithout(
            root,
            SpeechModelCatalog.qnnZipformerSm8750,
            SpeechModelStorage.QNN_CONTEXT_BINARY_FILE
        )
        val qnn = fakeQnnRuntime()!!

        assertNull(OfflineAsrLaunchPlan.planFor(
            decisionFor(SpeechModelCatalog.qnnZipformerSm8750),
            root,
            qnn
        ))
    }

    /** 伪造一套“真的可用”的 QNN 后端：两个运行库 + 含/不含 QNN 实现标识的 native 库。 */
    private fun fakeQnnRuntime(hasNativeQnn: Boolean = true): QnnSpeechRuntime? {
        val nativeDir = Files.createTempDirectory("qnn-native").toFile()
        File(nativeDir, "libQnnHtp.so").writeText("fake-htp")
        File(nativeDir, "libQnnSystem.so").writeText("fake-system")
        File(nativeDir, "libsherpa-onnx-jni.so").writeText(
            if (hasNativeQnn) {
                "binary text offline-zipformer-ctc-model-qnn.cc more text"
            } else {
                SherpaQnnNativeProbe.QNN_REJECTION_MARKER
            }
        )
        return QnnSpeechRuntime.detect(nativeLibraryDir = nativeDir, stagedDir = null)
    }

    @Test
    fun planFileNamesMatchTheStorageContract() {
        val required = SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.senseVoice)
        assertTrue(
            "plan 的路径常量必须出现在安装判定的必需文件里，否则选了“已装”的目录却读不到文件",
            required.containsAll(
                listOf(OfflineAsrLaunchPlan.MODEL_FILE, OfflineAsrLaunchPlan.TOKENS_FILE)
            )
        )
    }

    @Test
    fun runtimeUsesTheInstalledDecisionSoARemovedModelStopsUsingOffline() {
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.senseVoice)
        val runtime = OfflineAsrRuntime(root, tier = { SpeechAsrTier.FAST })

        assertTrue(runtime.hasUsableModel())
        assertTrue(runtime.planForThisPress() != null)

        SpeechModelStorage.modelDir(root, SpeechModelCatalog.senseVoice).deleteRecursively()

        assertFalse("删掉模型后下一次按键必须回落系统", runtime.hasUsableModel())
        assertNull(runtime.planForThisPress())
    }

    @Test
    fun runtimeUsesQwen3ForTheAccurateTierWhenSenseVoiceIsMissing() {
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.qwen3Asr)
        val runtime = OfflineAsrRuntime(root, tier = { SpeechAsrTier.ACCURATE })

        assertTrue("下了 Qwen3 却仍判不可用就是这次要修的缺陷", runtime.hasUsableModel())
        assertTrue(runtime.planForThisPress() is OfflineAsrPlan.Qwen3Asr)
    }

    @Test
    fun emptySamplesAreTreatedAsNoSpeech() {
        assertFalse(OfflineVoiceSignal.hasAudibleSpeech(FloatArray(0)))
    }

    @Test
    fun digitalSilenceIsNotSentToTheModel() {
        assertFalse(OfflineVoiceSignal.hasAudibleSpeech(FloatArray(OfflineAsrDecoder.SAMPLE_RATE)))
    }

    @Test
    fun aTooShortClipIsNoSpeechEvenIfItIsLoud() {
        val short = FloatArray(OfflineVoiceSignal.MIN_SAMPLES - 1) { 0.5f }
        assertFalse(OfflineVoiceSignal.hasAudibleSpeech(short))
    }

    @Test
    fun normalSpeechLevelIsAudible() {
        val speech = FloatArray(OfflineAsrDecoder.SAMPLE_RATE) { 0.1f }
        assertTrue(OfflineVoiceSignal.hasAudibleSpeech(speech))
    }

    @Test
    fun quietNoiseBelowTheThresholdIsNotMistakenForSpeech() {
        val noise = FloatArray(OfflineAsrDecoder.SAMPLE_RATE) { 0.0005f }
        assertFalse(OfflineVoiceSignal.hasAudibleSpeech(noise))
    }
}
