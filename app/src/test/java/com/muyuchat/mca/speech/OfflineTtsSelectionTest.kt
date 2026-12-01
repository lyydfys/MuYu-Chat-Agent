package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelKind
import com.muyuchat.core.modelstore.SpeechModelStorage
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 离线朗读选择策略的契约测试。
 *
 * 守的是“没装/半装/未验证就**原样**回落系统 TTS”这条线：真机只能证明某一次出声，
 * 而这些分支恰恰是最容易在接线后变成“静默无声”或“进程直接消失”的地方。
 */
class OfflineTtsSelectionTest {

    private fun tempRoot(): File = Files.createTempDirectory("speech-tts").toFile()

    private fun installedOnDisk(root: File): (SpeechModelEntry) -> Boolean = { entry ->
        // 与生产同源：安装判定只看必需文件；配置是否可用由 plan 再验一次。
        SpeechModelStorage.isInstalled(root, entry, SpeechModelStorage.requiredFilesFor(entry))
    }

    /** 伪造一个官方布局的 Kokoro 目录（只建文件，不复制权重）。 */
    private fun fakeKokoroInstall(root: File): File {
        val entry = SpeechModelCatalog.kokoroTts
        val dir = SpeechModelStorage.modelDir(root, entry)
        dir.mkdirs()
        SpeechModelStorage.requiredFilesFor(entry).forEach { name ->
            File(dir, name).writeText("fake")
        }
        // 语言由 lexicon 决定；espeak-ng-data 在 v2.0.3 已被忽略，不再要求存在。
        File(dir, OfflineTtsLaunchPlan.DICT_DIR).mkdirs()
        OfflineTtsLaunchPlan.LEXICON_FILES.forEach { name -> File(dir, name).writeText("fake") }
        return dir
    }

    private fun fakeTtsEntry(id: String): SpeechModelEntry = SpeechModelEntry(
        id = id,
        kind = SpeechModelKind.TTS,
        displayName = "未验证的 TTS 条目",
        sizeBytes = 1L,
        downloadUrl = "https://example.invalid/$id",
        licenseId = "Apache-2.0"
    )

    @Test
    fun nothingInstalledFallsBackToTheSystemSpeaker() {
        val root = tempRoot()
        val decision = OfflineTtsSelection.decide(installedOnDisk(root))

        assertNull("没装任何模型时必须回落系统 TTS", decision.entry)
        assertFalse(decision.usesOffline)
        assertTrue(decision.installedTts.isEmpty())
        assertNull(OfflineTtsLaunchPlan.planFor(decision, root))
    }

    @Test
    fun aCompleteKokoroDirectoryIsSelectedAndProducesAPlan() {
        val root = tempRoot()
        fakeKokoroInstall(root)
        val decision = OfflineTtsSelection.decide(installedOnDisk(root))

        assertEquals(SpeechModelCatalog.KOKORO_TTS_ID, decision.entry?.id)
        assertTrue(decision.usesOffline)

        val plan = OfflineTtsLaunchPlan.planFor(decision, root)
        assertNotNull("完整目录 + 已验证配置必须能产出计划", plan)
        val dir = SpeechModelStorage.modelDir(root, SpeechModelCatalog.kokoroTts)
        assertEquals(File(dir, OfflineTtsLaunchPlan.MODEL_FILE).absolutePath, plan!!.modelPath)
        assertEquals(File(dir, OfflineTtsLaunchPlan.VOICES_FILE).absolutePath, plan.voicesPath)
        assertEquals(File(dir, OfflineTtsLaunchPlan.TOKENS_FILE).absolutePath, plan.tokensPath)
        assertEquals(File(dir, OfflineTtsLaunchPlan.DICT_DIR).absolutePath, plan!!.dictDirPath)
        assertEquals(OfflineTtsLaunchPlan.LEXICON_FILES.size, plan.lexiconPaths.size)
        // 语言由 lexicon 决定（v2.0.3 已忽略 --kokoro-lang / --kokoro-data-dir，见验证文档 §14），
        // 计划不再携带 lang / espeak-ng-data：这两个值已从类型里删除，改它们不会影响语言。
        assertTrue(
            "每个 lexicon 路径都必须指向真实存在的官方 lexicon 文件",
            plan.lexiconPaths.all { File(it).isFile && File(it).length() > 0 }
        )
        assertEquals(
            "默认音色必须是官方映射里的中文女声 zf_001（sid 3），不是旧的 speaker 0",
            KokoroVoices.DEFAULT_SPEAKER_ID,
            plan.speakerId
        )
        assertTrue(
            "默认音色必须落在官方中文区间，否则中文朗读还是英语音色",
            KokoroVoices.isChinese(plan.speakerId)
        )
        assertTrue(plan.threads > 0)
    }

    @Test
    fun theSpeakerIdIsConfigurableAndInvalidValuesFallBackToTheDocumentedDefault() {
        val root = tempRoot()
        fakeKokoroInstall(root)
        val entry = SpeechModelCatalog.kokoroTts

        // 宿主可显式选中文男声（官方 sid 58，zm_009）。
        val male = OfflineTtsLaunchPlan.planFor(entry, root, speakerId = 58)
        assertNotNull("可配置音色必须进入计划", male)
        assertEquals(58, male!!.speakerId)
        assertTrue(KokoroVoices.isChinese(male.speakerId))

        // 英文音色在模型里合法（0..2），允许显式选择，但不属于中文音色。
        val english = OfflineTtsLaunchPlan.planFor(entry, root, speakerId = 2)
        assertEquals(2, english!!.speakerId)
        assertFalse(KokoroVoices.isChinese(english.speakerId))

        // 越界 id 不能交给 native：统一回落默认中文女声。
        listOf(103, -1, Int.MAX_VALUE).forEach { invalid ->
            val plan = OfflineTtsLaunchPlan.planFor(entry, root, speakerId = invalid)
            assertEquals(
                "越界 speakerId=$invalid 必须归一化为默认音色",
                KokoroVoices.DEFAULT_SPEAKER_ID,
                plan!!.speakerId
            )
        }
    }

    @Test
    fun missingVoicesFileFallsBackInsteadOfStartingANativeLoad() {
        val root = tempRoot()
        val dir = fakeKokoroInstall(root)
        File(dir, OfflineTtsLaunchPlan.VOICES_FILE).delete()

        assertNull(
            "缺 voices.bin 连“已安装”都不成立，绝不能把半套文件交给 native",
            OfflineTtsSelection.decide(installedOnDisk(root)).entry
        )
        assertNull(OfflineTtsLaunchPlan.planFor(SpeechModelCatalog.kokoroTts, root))
    }

    @Test
    fun emptyModelFileFallsBackInsteadOfStartingANativeLoad() {
        val root = tempRoot()
        val dir = fakeKokoroInstall(root)
        File(dir, OfflineTtsLaunchPlan.MODEL_FILE).writeText("")

        assertNull(OfflineTtsSelection.decide(installedOnDisk(root)).entry)
        assertNull(OfflineTtsLaunchPlan.planFor(SpeechModelCatalog.kokoroTts, root))
    }

    @Test
    fun aHalfInstalledDirectoryIsVisibleAsInstalledButNeverUsedForSpeech() {
        // 只拷了三个必需文件 + espeak-ng-data：安装判定会通过，但 sherpa 配置还需要
        // dict 与 lexicon（语言由 lexicon 决定；espeak-ng-data 在 v2.0.3 已被忽略，
        // 见验证文档 §14）。此时必须“状态可行、运行时不可用”而不是硬加载。
        val root = tempRoot()
        val entry = SpeechModelCatalog.kokoroTts
        val dir = SpeechModelStorage.modelDir(root, entry)
        dir.mkdirs()
        SpeechModelStorage.requiredFilesFor(entry).forEach { name -> File(dir, name).writeText("fake") }
        File(dir, "espeak-ng-data").mkdirs()

        assertEquals(
            "安装判定只看必需文件，所以这里仍算“已安装”",
            SpeechModelCatalog.KOKORO_TTS_ID,
            OfflineTtsSelection.decide(installedOnDisk(root)).entry?.id
        )
        assertNull(
            "缺 dict/lexicon 时必须回落系统 TTS，不得赌 native 不 abort",
            OfflineTtsLaunchPlan.planFor(entry, root)
        )
    }

    @Test
    fun anUnverifiedTtsEntryIsNeverSelectedEvenIfItsFilesExist() {
        // 清单里出现未验证的新 TTS：即便磁盘上“装了”，也不猜它的 sherpa 配置。
        val root = tempRoot()
        val fake = fakeTtsEntry("kokoro-unverified-fake")
        val decision = OfflineTtsSelection.decide(
            installed = { true },
            entries = listOf(fake)
        )

        assertNull(decision.entry)
        assertFalse(decision.usesOffline)
        assertEquals(1, decision.installedTts.size)
        assertNull(OfflineTtsLaunchPlan.planFor(fake, root))
    }

    @Test
    fun anAsrEntryIsNotSelectedAsTts() {
        val decision = OfflineTtsSelection.decide(
            installed = { true },
            entries = listOf(SpeechModelCatalog.senseVoice)
        )

        assertNull("ASR 条目不得被选成朗读模型", decision.entry)
        assertTrue(decision.installedTts.isEmpty())
    }

    @Test
    fun planFileNamesMatchTheStorageContract() {
        val required = SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.kokoroTts)
        assertTrue(
            "计划里的文件名必须同时是安装判定的必需文件，否则选了“已装”目录却读不到文件",
            required.containsAll(
                listOf(
                    OfflineTtsLaunchPlan.MODEL_FILE,
                    OfflineTtsLaunchPlan.VOICES_FILE,
                    OfflineTtsLaunchPlan.TOKENS_FILE
                )
            )
        )
    }
}
