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
 * 离线模型选择策略的契约测试。
 *
 * 这里守的是**降级行为**：用户选了高精度却没装、只装了 NPU 变体、或者什么都没装时，
 * 语音入口不能因此消失。真机只能验证某一次跑通，这些分支只能靠单测。
 */
class OfflineAsrSelectionTest {

    private fun installed(vararg ids: String): (SpeechModelEntry) -> Boolean {
        val set = ids.toSet()
        return { entry -> entry.id in set }
    }

    private fun tempRoot(): File = Files.createTempDirectory("speech-selection").toFile()

    /** 按条目自己的布局伪造一个完整安装目录（含 Qwen3 的嵌套 tokenizer 子目录）。 */
    private fun fakeInstall(root: File, entry: SpeechModelEntry) {
        val dir = SpeechModelStorage.modelDir(root, entry)
        dir.mkdirs()
        SpeechModelStorage.requiredFilesFor(entry).forEach { name ->
            val file = File(dir, name)
            file.parentFile?.mkdirs()
            file.writeText("fake")
        }
    }

    @Test
    fun aCompleteQwen3ModelWinsTheAccurateTierInsteadOfFallingBackToSenseVoice() {
        // 缺陷复现场景：只装了 Qwen3（SenseVoice 缺失），用户选“高精度”。
        // 文件布局判定接入后必须精确命中 Qwen3，而不是回退到不存在的 SenseVoice
        // 或直接判为“没有可用离线模型”。
        val root = tempRoot()
        fakeInstall(root, SpeechModelCatalog.qwen3Asr)

        val decision = OfflineAsrSelection.decide(SpeechAsrTier.ACCURATE, root)

        assertEquals(SpeechModelCatalog.QWEN3_ASR_ID, decision.entry?.id)
        assertTrue("齐全的 Qwen3 必须算精确命中", decision.exactTierMatch)
        assertTrue(decision.usesOffline)
        assertEquals(1, decision.installedAsr.size)
    }

    @Test
    fun aHalfInstalledQwen3IsNotCountedAsAvailable() {
        val root = tempRoot()
        val dir = SpeechModelStorage.modelDir(root, SpeechModelCatalog.qwen3Asr)
        dir.mkdirs()
        SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.qwen3Asr).forEach { name ->
            if (name != SpeechModelStorage.QWEN3_DECODER_FILE) {
                val file = File(dir, name)
                file.parentFile?.mkdirs()
                file.writeText("fake")
            }
        }

        val decision = OfflineAsrSelection.decide(SpeechAsrTier.ACCURATE, root)

        assertNull("缺 decoder 的三段式模型不能算可用", decision.entry)
        assertTrue(decision.installedAsr.isEmpty())
    }

    @Test
    fun theSelectedTierIsUsedWhenItsCpuModelIsInstalled() {
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.FAST,
            installed = installed(SpeechModelCatalog.SENSE_VOICE_ID)
        )

        assertEquals(SpeechModelCatalog.SENSE_VOICE_ID, decision.entry?.id)
        assertTrue(decision.exactTierMatch)
        assertTrue(decision.usesOffline)
    }

    @Test
    fun anUninstalledTierFallsBackToTheOtherInstalledModel() {
        // 用户选“高精度”，但只装了 SenseVoice：应当回退而不是让功能消失。
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.ACCURATE,
            installed = installed(SpeechModelCatalog.SENSE_VOICE_ID)
        )

        assertEquals(SpeechModelCatalog.SENSE_VOICE_ID, decision.entry?.id)
        assertFalse("发生了档位回退时必须标注，设置页要据此提示", decision.exactTierMatch)
        assertEquals(1, decision.installedAsr.size)
    }

    @Test
    fun nothingInstalledMeansNoOfflineModel() {
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.FAST,
            installed = { false }
        )

        assertNull("没装任何模型时必须回落系统引擎", decision.entry)
        assertFalse(decision.usesOffline)
        assertTrue(decision.installedAsr.isEmpty())
    }

    @Test
    fun anInstalledNpuVariantIsListedButNotSelectedWithoutTheQnnBackend() {
        // 2026-11-27 勘察：随包 AAR 未编入 QNN 后端，所以 NPU 变体装齐也不能被选成生效引擎。
        // 行仍然出现在 installedAsr 里（设置页要显示“已安装”并解释原因），
        // 但 entry 必须是 null，交给调用方回落系统识别，而不是交给 native 去失败。
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.FAST,
            installed = installed(SpeechModelCatalog.QNN_ZIPFORMER_ID)
        )

        assertNull(
            "没有 QNN 后端时不得把 NPU 变体选成 activeAsr",
            decision.entry
        )
        assertFalse(decision.exactTierMatch)
        assertEquals(
            "已安装状态仍要投影给设置页，界面不能假装没装",
            listOf(SpeechModelCatalog.QNN_ZIPFORMER_ID),
            decision.installedAsr.map { it.id }
        )
        assertFalse(OfflineAsrRuntimeCapability.canLaunch(SpeechRuntimeTransport.QUALCOMM_NPU))
        assertTrue(OfflineAsrRuntimeCapability.canLaunch(SpeechRuntimeTransport.CPU))
    }

    @Test
    fun theFallbackPrefersAConfirmedCpuModelOverTheNpuVariant() {
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.ACCURATE,
            installed = installed(
                SpeechModelCatalog.SENSE_VOICE_ID,
                SpeechModelCatalog.QNN_ZIPFORMER_ID
            )
        )

        assertEquals(SpeechModelCatalog.SENSE_VOICE_ID, decision.entry?.id)
        assertEquals(SpeechRuntimeTransport.CPU, decision.entry?.transport)
        assertEquals(2, decision.installedAsr.size)
    }

    @Test
    fun englishPreferenceExcludesTheChineseOnlyQnnTierModel() {
        // QNN zipformer-ctc 是 `-zh-` 中文专用；即使用户显式装了它、后端也真的可用，
        // `en` 偏好下也不能把它选成生效引擎。没有别的模型时交给系统引擎。
        val qnn = usableQnnRuntime()
        val english = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.FAST,
            installed = installed(SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID),
            qnn = qnn,
            language = SpeechLanguage.ENGLISH
        )

        assertNull("en 下不得选中中文专用 QNN 模型", english.entry)
        assertFalse(english.usesOffline)
        assertEquals(
            "已安装状态仍要投影给设置页（界面不能假装没装）",
            listOf(SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID),
            english.installedAsr.map { it.id }
        )

        // 同一份安装、同一条后端：auto/zh 下仍是精确命中的生效引擎。
        listOf(SpeechLanguage.AUTO, SpeechLanguage.CHINESE).forEach { language ->
            val decision = OfflineAsrSelection.decide(
                tier = SpeechAsrTier.FAST,
                installed = installed(SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID),
                qnn = qnn,
                language = language
            )
            assertEquals(
                "$language 下 QNN 条目照旧可选",
                SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID,
                decision.entry?.id
            )
            assertTrue(decision.exactTierMatch)
        }
    }

    @Test
    fun japaneseKoreanAndCantoneseAlsoExcludeTheChineseOnlyQnnTierModel() {
        // 日/韩/粤与 en 走同一条判据（SpeechLanguage.acceptsScope）：QNN zipformer-ctc 是
        // `-zh-` 中文专用，即使显式装了它、后端也真的可用，这三种偏好下都不能被选成生效引擎。
        val qnn = usableQnnRuntime()
        listOf(
            SpeechLanguage.JAPANESE,
            SpeechLanguage.KOREAN,
            SpeechLanguage.CANTONESE
        ).forEach { language ->
            val onlyChinese = OfflineAsrSelection.decide(
                tier = SpeechAsrTier.FAST,
                installed = installed(SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID),
                qnn = qnn,
                language = language
            )

            assertNull("$language 下不得选中中文专用 QNN 模型", onlyChinese.entry)
            assertFalse(onlyChinese.usesOffline)
            assertEquals(
                "已安装状态仍要投影给设置页（界面不能假装没装）",
                listOf(SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID),
                onlyChinese.installedAsr.map { it.id }
            )

            // 同时装多语种的 SenseVoice：$language 下回落到它，而不是中文 QNN 模型。
            val withSenseVoice = OfflineAsrSelection.decide(
                tier = SpeechAsrTier.FAST,
                installed = installed(
                    SpeechModelCatalog.SENSE_VOICE_ID,
                    SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID
                ),
                qnn = qnn,
                language = language
            )
            assertEquals(SpeechModelCatalog.SENSE_VOICE_ID, withSenseVoice.entry?.id)
            assertEquals(SpeechRuntimeTransport.CPU, withSenseVoice.entry?.transport)
            assertTrue("SenseVoice 本身就是 FAST 档，属于精确命中", withSenseVoice.exactTierMatch)
        }
    }

    @Test
    fun englishFallsBackToAMultilingualModelInsteadOfTheChineseTierModel() {
        // 装了 QNN 中文模型与 SenseVoice：同属 FAST 档，但 en 下只有多语种的 SenseVoice 可选。
        // 不能拿中文 QNN 模型硬识别英文；SenseVoice 仍精确命中 FAST 档。
        val qnn = usableQnnRuntime()
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.FAST,
            installed = installed(
                SpeechModelCatalog.SENSE_VOICE_ID,
                SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID
            ),
            qnn = qnn,
            language = SpeechLanguage.ENGLISH
        )

        assertEquals(SpeechModelCatalog.SENSE_VOICE_ID, decision.entry?.id)
        assertEquals(SpeechRuntimeTransport.CPU, decision.entry?.transport)
        assertTrue("SenseVoice 本身就是 FAST 档，属于精确命中", decision.exactTierMatch)

        // 另一种更典型的回退：只有中文 QNN（FAST）与多语种 Qwen3（ACCURATE）。
        // en 下 QNN 被排除，FAST 档没有多语种模型，于是回退到 Qwen3 —— 此时必须标注档位不精确，
        // 设置页才能解释“为什么没按所选档位走”。
        val fallback = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.FAST,
            installed = installed(
                SpeechModelCatalog.QWEN3_ASR_ID,
                SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID
            ),
            qnn = qnn,
            language = SpeechLanguage.ENGLISH
        )
        assertEquals(SpeechModelCatalog.QWEN3_ASR_ID, fallback.entry?.id)
        assertFalse("发生了语言导致的档位回退，界面要能说明", fallback.exactTierMatch)
        assertTrue(fallback.usesOffline)
    }

    @Test
    fun englishKeepsQwen3AsTheAccurateTierModelBecauseItIsMultilingual() {
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.ACCURATE,
            installed = installed(SpeechModelCatalog.QWEN3_ASR_ID),
            language = SpeechLanguage.ENGLISH
        )

        assertEquals(SpeechModelCatalog.QWEN3_ASR_ID, decision.entry?.id)
        assertTrue(decision.exactTierMatch)
        assertTrue(decision.usesOffline)
    }

    @Test
    fun everyCpuCatalogAsrEntryIsReachableAsAFallbackOrTierModel() {
        // 清单里每个 **CPU、非流式** ASR 模型都应当能被选中（直接命中或作为回退），否则对用户
        // 就是死条目。流式条目由 `StreamingAsrRuntime` 单独选择（见 StreamingAsrLaunchPlanTest），
        // 不属于这条“松手后整段识别”的决策。
        val asrIds = SpeechModelCatalog.entries
            .filter { it.kind == com.muyuchat.core.modelstore.SpeechModelKind.ASR }
            .filter { !it.streaming }
            .filter { it.transport == SpeechRuntimeTransport.CPU }
            .map { it.id }
        asrIds.forEach { id ->
            val decision = OfflineAsrSelection.decide(
                tier = SpeechAsrTier.FAST,
                installed = installed(id)
            )
            assertTrue("$id 应当可被选中", decision.entry != null)
        }
    }

    @Test
    fun anInstalledNpuVariantBecomesTheTierModelOnceTheQnnBackendIsUsable() {
        // SP-QNN-3 之后 NPU 通道不再是编译期缺口：文件齐全 + 后端可用时它就是 FAST 档的有效模型。
        val qnn = usableQnnRuntime()
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.FAST,
            installed = installed(SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID),
            qnn = qnn
        )

        assertEquals(SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID, decision.entry?.id)
        assertTrue("NPU 条目本身就是 FAST 档，属于精确命中", decision.exactTierMatch)
        assertTrue(OfflineAsrRuntimeCapability.canLaunch(SpeechRuntimeTransport.QUALCOMM_NPU, qnn))
    }

    @Test
    fun aUsableNpuVariantIsRankedAheadOfTheCpuModelInTheSameTier() {
        // 排序（推荐）而非放行：用户显式装了 NPU 包并且后端真的可用时，同一档优先用它。
        val qnn = usableQnnRuntime()
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.FAST,
            installed = installed(
                SpeechModelCatalog.SENSE_VOICE_ID,
                SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID
            ),
            qnn = qnn
        )

        assertEquals(SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID, decision.entry?.id)
        assertEquals(2, decision.installedAsr.size)
    }

    @Test
    fun theVariantMatchingTheRecommendedHtpArchIsRankedFirstButNeverRequired() {
        val qnn = usableQnnRuntime()
        val both = installed(
            SpeechModelCatalog.QNN_ZIPFORMER_ID,
            SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID
        )

        // 推荐 V79（SM8750）→ 先试 SM8750 变体。
        val v79 = OfflineAsrSelection.decide(SpeechAsrTier.FAST, both, qnn, preferredHtpArch = 79)
        assertEquals(SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID, v79.entry?.id)

        // 推荐 V81（SM8850）→ 先试 SM8850 变体。
        val v81 = OfflineAsrSelection.decide(SpeechAsrTier.FAST, both, qnn, preferredHtpArch = 81)
        assertEquals(SpeechModelCatalog.QNN_ZIPFORMER_ID, v81.entry?.id)

        // 没有推荐（架构未知）时仍然放行，按清单顺序，不拒绝任何一个变体。
        val unknown = OfflineAsrSelection.decide(SpeechAsrTier.FAST, both, qnn, preferredHtpArch = null)
        assertEquals(SpeechModelCatalog.QNN_ZIPFORMER_ID, unknown.entry?.id)
        assertTrue(unknown.usesOffline)
    }

    @Test
    fun anNpuVariantWithABrokenNativeBackendIsExcludedEvenIfTheFilesAreComplete() {
        // 运行库在盘、native 仍带拒绝文案（被回退成官方 AAR 的真实状态）→ 不得选成生效引擎。
        val broken = QnnSpeechRuntime.detect(
            nativeLibraryDir = fakeNativeDir(withQnnBackend = false),
            stagedDir = null
        )
        val decision = OfflineAsrSelection.decide(
            tier = SpeechAsrTier.FAST,
            installed = installed(SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID),
            qnn = broken
        )

        assertNull("native 没有 QNN 后端时不得把 NPU 变体选成 activeAsr", decision.entry)
        assertEquals(1, decision.installedAsr.size)
        assertFalse(OfflineAsrRuntimeCapability.canLaunch(SpeechRuntimeTransport.QUALCOMM_NPU, broken))
    }

    /** 伪造一套“真的可用”的 QNN 后端：两个运行库 + 含 QNN 实现标识的 native 库。 */
    private fun usableQnnRuntime(): QnnSpeechRuntime = requireNotNull(
        QnnSpeechRuntime.detect(
            nativeLibraryDir = fakeNativeDir(withQnnBackend = true),
            stagedDir = null
        )
    ) { "fake native dir 应该产出 QnnSpeechRuntime" }

    private fun fakeNativeDir(withQnnBackend: Boolean): File {
        val dir = Files.createTempDirectory("qnn-native").toFile()
        File(dir, "libQnnHtp.so").writeText("fake-htp")
        File(dir, "libQnnSystem.so").writeText("fake-system")
        File(dir, "libsherpa-onnx-jni.so").writeText(
            if (withQnnBackend) {
                "offline-zipformer-ctc-model-qnn.cc"
            } else {
                SherpaQnnNativeProbe.QNN_REJECTION_MARKER
            }
        )
        return dir
    }
}
