package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelStorage
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模型管理入口的行为契约。
 *
 * 这里只用真实文件系统（临时目录），不打桩：要守的是「装了就是装了、删了就真的不再参与选择」，
 * 这类判断用 mock 反而证明不了。
 */
class OfflineSpeechModelCoordinatorTest {

    private fun coordinator(root: File) = OfflineSpeechModelCoordinator(root)

    /** 伪造一个“已安装”的模型目录：只建出安装判定需要的文件，不复制真实权重。 */
    private fun fakeInstall(root: File, entry: com.muyuchat.core.modelstore.SpeechModelEntry) {
        val dir = SpeechModelStorage.modelDir(root, entry)
        dir.mkdirs()
        SpeechModelStorage.requiredFilesFor(entry).forEach { name ->
            val file = File(dir, name)
            file.parentFile?.mkdirs()
            file.writeText("fake")
        }
    }

    @Test
    fun deletingAnUninstalledModelIsANoOp() {
        val root = Files.createTempDirectory("speech").toFile()
        val entry = SpeechModelCatalog.senseVoice

        assertFalse(coordinator(root).delete(entry))
    }

    @Test
    fun deletingAnInstalledModelRemovesItFromSelection() {
        val root = Files.createTempDirectory("speech").toFile()
        val entry = SpeechModelCatalog.senseVoice
        fakeInstall(root, entry)

        val before = coordinator(root).status(SpeechAsrTier.FAST)
        assertEquals(entry.id, before.activeAsr?.id)

        assertTrue(coordinator(root).delete(entry))

        val after = coordinator(root).status(SpeechAsrTier.FAST)
        assertTrue("删除后不得再被选中", after.activeAsr == null)
        assertTrue("删除后不得再显示为已安装", after.asrRows.none { it.entry.id == entry.id && it.installed })
        assertFalse(File(root, entry.id).exists())
    }

    @Test
    fun deleteAlsoRemovesDownloadResidueAndStaging() {
        // 真实设备上确实出现过“删了模型、盘里还留 226 MB .part”的情况（第 16 轮截图发现）。
        val root = Files.createTempDirectory("speech").toFile()
        val entry = SpeechModelCatalog.senseVoice
        val key = entry.id
        File(root, "$key.part").writeText("half-downloaded")
        File(root, "$key.staging").mkdirs()
        File(root, "$key.staging/dummy").writeText("x")

        val deleted = coordinator(root).delete(entry)

        assertFalse("本来就没装，所以返回 false", deleted)
        assertFalse("残片必须被清掉", File(root, "$key.part").exists())
        assertFalse("暂存目录必须被清掉", File(root, "$key.staging").exists())
    }

    @Test
    fun installedAsrListsOnlyTheModelsThatExistOnDisk() {
        val root = Files.createTempDirectory("speech").toFile()
        fakeInstall(root, SpeechModelCatalog.senseVoice)

        val installed = coordinator(root).installedAsr()

        assertEquals(listOf(SpeechModelCatalog.SENSE_VOICE_ID), installed.map { it.id })
        // TTS 不在 ASR 列表里：两个引擎的可用性是独立判断的。
        assertFalse(installed.any { it.id == SpeechModelCatalog.KOKORO_TTS_ID })
    }

    @Test
    fun statusSeesAnInstalledQwen3AsTheAccurateTierModel() {
        // 生产状态投影也走 installer → requiredFilesFor；Qwen3 三段式装齐后
        // 必须显示为已安装，并在“高精度”档精确命中，而不是回落 SenseVoice。
        val root = Files.createTempDirectory("speech-qwen3").toFile()
        fakeInstall(root, SpeechModelCatalog.qwen3Asr)

        val status = coordinator(root).status(SpeechAsrTier.ACCURATE)

        assertEquals(SpeechModelCatalog.QWEN3_ASR_ID, status.activeAsr?.id)
        assertTrue("Qwen3 装齐后应精确命中高精度档", status.asrTierExactMatch)
        val qwenRow = status.asrRows.first { it.entry.id == SpeechModelCatalog.QWEN3_ASR_ID }
        assertTrue(qwenRow.installed)
        assertFalse(
            "只装了 Qwen3 时 SenseVoice 行不得谎报已安装",
            status.asrRows.first { it.entry.id == SpeechModelCatalog.SENSE_VOICE_ID }.installed
        )
    }

    @Test
    fun statusSeesAnInstalledStreamingModelAsTheActiveStreamingEngine() {
        // 生产状态投影必须和端口同源：流式模型装齐后是设置页可见的生效引擎，
        // 但它不改变整段识别的档位选择（activeAsr 仍然为 null，因为没有整段模型）。
        val root = Files.createTempDirectory("speech-streaming").toFile()
        fakeInstall(root, SpeechModelCatalog.streamingZipformerCtc)

        val status = coordinator(root).status(SpeechAsrTier.FAST)

        assertEquals(
            SpeechModelCatalog.STREAMING_ZIPFORMER_CTC_ID,
            status.activeStreamingAsr?.id
        )
        assertNull(status.activeAsr)
        assertTrue(status.usesOfflineAsr)
        assertTrue(
            status.asrRows.first {
                it.entry.id == SpeechModelCatalog.STREAMING_ZIPFORMER_CTC_ID
            }.installed
        )
    }

    @Test
    fun statusStaysConsistentForAnEmptyRoot() {
        val empty = Files.createTempDirectory("speech-empty").toFile()
        val status = coordinator(empty).status(SpeechAsrTier.FAST)

        assertFalse(status.usesOfflineAsr)
        assertFalse(status.usesOfflineTts)
        assertFalse(status.hasAnyOfflineModel)
    }

    @Test
    fun statusSelectsKokoroOnlyWhenItsVerifiedConfigIsComplete() {
        // 生产状态投影必须和朗读运行时用同一条判据：装齐了 = 离线朗读可用。
        val root = Files.createTempDirectory("speech-kokoro").toFile()
        val entry = SpeechModelCatalog.kokoroTts
        val dir = SpeechModelStorage.modelDir(root, entry)
        dir.mkdirs()
        SpeechModelStorage.requiredFilesFor(entry).forEach { name -> File(dir, name).writeText("fake") }
        File(dir, OfflineTtsLaunchPlan.DICT_DIR).mkdirs()
        OfflineTtsLaunchPlan.LEXICON_FILES.forEach { name -> File(dir, name).writeText("fake") }

        val status = coordinator(root).status(SpeechAsrTier.FAST)
        assertEquals(entry.id, status.activeTts?.id)
        assertTrue(status.usesOfflineTts)
        assertNull("只装 TTS 时 ASR 仍回落系统", status.activeAsr)

        dir.deleteRecursively()
        val afterDelete = coordinator(root).status(SpeechAsrTier.FAST)
        assertNull("删掉模型后必须立刻回落系统 TTS", afterDelete.activeTts)
        assertFalse(afterDelete.usesOfflineTts)
    }
}
