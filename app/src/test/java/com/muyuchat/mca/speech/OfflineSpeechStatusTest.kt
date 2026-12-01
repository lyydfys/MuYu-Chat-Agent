package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelInstallResult
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置页状态投影的契约测试。
 *
 * 重点守两件事：**一个模型都没装时不得显示成离线可用**；以及**装了哪个就显示哪个的真实体积**，
 * 不允许用清单里的理论体积冒充已安装体积。
 */
class OfflineSpeechStatusTest {

    private fun resultFor(entry: SpeechModelEntry, bytes: Long = 1000L, files: Int = 2) =
        SpeechModelInstallResult(entry.id, File("/tmp/${entry.id}"), files, bytes)

    @Test
    fun withNothingInstalledBothEnginesFallBackToTheSystem() {
        val status = OfflineSpeechStatus.from(SpeechAsrTier.FAST) { null }

        assertFalse("没装模型时不得声称离线可用", status.usesOfflineAsr)
        assertFalse(status.usesOfflineTts)
        assertFalse(status.hasAnyOfflineModel)
        assertTrue(status.asrRows.all { !it.installed })
        assertTrue(status.ttsRows.all { !it.installed })
    }

    @Test
    fun installedModelsReportTheirRealOnDiskSize() {
        val sense = SpeechModelCatalog.senseVoice
        val status = OfflineSpeechStatus.from(SpeechAsrTier.FAST) { entry ->
            if (entry.id == sense.id) resultFor(entry, bytes = 237_431_441L, files = 2) else null
        }

        val row = status.asrRows.first { it.entry.id == sense.id }
        assertTrue(row.installed)
        assertEquals("显示的必须是已安装体积，不是清单理论体积", 237_431_441L, row.bytes)
        assertEquals(2, row.fileCount)
        assertEquals(sense.id, status.activeAsr?.id)
        assertTrue(status.asrTierExactMatch)
        assertTrue(status.hasAnyOfflineModel)
    }

    @Test
    fun ttsIsSelectedIndependentlyOfAsr() {
        val kokoro = SpeechModelCatalog.kokoroTts
        val status = OfflineSpeechStatus.from(SpeechAsrTier.FAST) { entry ->
            if (entry.id == kokoro.id) resultFor(entry) else null
        }

        assertEquals(kokoro.id, status.activeTts?.id)
        assertTrue(status.usesOfflineTts)
        assertNull("只装了 TTS 时 ASR 必须仍然是系统引擎", status.activeAsr)
        assertFalse(status.usesOfflineAsr)
    }

    @Test
    fun installedButUnusableTtsDoesNotClaimOfflineSpeech() {
        // 装了目录但配置不完整（缺 espeak-ng-data/dict/lexicon）时，行仍显示“已安装”，
        // 但“正在使用的引擎”必须是系统 TTS —— 界面与真实能力同源，不谎报离线可用。
        val kokoro = SpeechModelCatalog.kokoroTts
        val status = OfflineSpeechStatus.from(
            tier = SpeechAsrTier.FAST,
            installed = { entry -> if (entry.id == kokoro.id) resultFor(entry) else null },
            ttsUsable = { false }
        )

        assertTrue(status.ttsRows.first { it.entry.id == kokoro.id }.installed)
        assertNull(status.activeTts)
        assertFalse(status.usesOfflineTts)
    }

    @Test
    fun aTierMissIsVisibleAsAReducedMatch() {
        val status = OfflineSpeechStatus.from(SpeechAsrTier.ACCURATE) { entry ->
            if (entry.id == SpeechModelCatalog.senseVoice.id) resultFor(entry) else null
        }

        assertFalse("选的档位未安装时必须让 UI 知道", status.asrTierExactMatch)
        assertEquals(SpeechModelCatalog.SENSE_VOICE_ID, status.activeAsr?.id)
    }

    @Test
    fun anInstalledQnnModelIsNotClaimedAsTheActiveAsrWithoutTheQnnBackend() {
        // 2026-11-27 SP-QNN：QNN 变体装齐也只是“已安装”行；当前 AAR 没有 QNN 后端，
        // 生效 ASR 必须是系统引擎（activeAsr == null），否则界面与实际 native 能力脱节。
        val qnn = SpeechModelCatalog.qnnZipformer
        val status = OfflineSpeechStatus.from(SpeechAsrTier.FAST) { entry ->
            if (entry.id == qnn.id) resultFor(entry) else null
        }

        assertTrue("安装状态仍要如实显示", status.asrRows.first { it.entry.id == qnn.id }.installed)
        assertNull("没有 QNN 后端时不得声称离线 ASR 生效", status.activeAsr)
        assertFalse(status.usesOfflineAsr)
        assertTrue(status.hasAnyOfflineModel)
    }

    @Test
    fun anInstalledStreamingModelIsReportedAsTheActiveStreamingEngine() {
        // 流式模型接管按住路径，但不属于档位/整段识别选择：activeAsr 仍为 null，
        // 设置页必须通过 activeStreamingAsr 如实说出“正在用的是哪一份”，不能写系统语音。
        val streaming = SpeechModelCatalog.streamingZipformerCtc
        val status = OfflineSpeechStatus.from(SpeechAsrTier.FAST) { entry ->
            if (entry.id == streaming.id) resultFor(entry) else null
        }

        assertTrue(status.asrRows.first { it.entry.id == streaming.id }.installed)
        assertNull("流式条目不参与整段识别选择", status.activeAsr)
        assertEquals("流式条目要成为设置页可见的生效引擎", streaming.id, status.activeStreamingAsr?.id)
        assertTrue("流式生效也算离线语音输入可用", status.usesOfflineAsr)
    }

    @Test
    fun theProjectedActiveStreamingModelFollowsTheSameLanguagePriorityAsThePressPath() {
        // 设置页“正在使用”与按住路径共用 StreamingAsrSelection：装了中文与英文两条流式模型时，
        // zh 必须投影中文、en 必须投影英文、auto 投影体积最小的那条（当前中文 27 MB < 英文 130 MB）。
        val chinese = SpeechModelCatalog.streamingZipformerCtc
        val english = SpeechModelCatalog.streamingZipformerEn
        val installed = setOf(chinese.id, english.id)
        val installedResult = { entry: SpeechModelEntry ->
            if (entry.id in installed) resultFor(entry) else null
        }

        listOf(
            SpeechLanguage.CHINESE to chinese.id,
            SpeechLanguage.ENGLISH to english.id,
            SpeechLanguage.AUTO to chinese.id
        ).forEach { (language, expectedId) ->
            val status = OfflineSpeechStatus.from(
                tier = SpeechAsrTier.FAST,
                installed = installedResult,
                ttsUsable = null,
                language = language
            )
            assertEquals(
                "$language 的生效流式引擎必须与按键路径同源",
                expectedId,
                status.activeStreamingAsr?.id
            )
        }
    }

    @Test
    fun rowsCoverEveryCatalogModelSoNothingIsInvisible() {
        val status = OfflineSpeechStatus.from(SpeechAsrTier.FAST) { null }

        // 行必须覆盖清单里的**每一个** ASR 条目（含 SM8750/SM8850 两个 NPU 变体），
        // 否则用户装了一个能下载的包却在设置页看不到对应行。
        assertEquals(
            SpeechModelCatalog.entries
                .filter { it.kind == com.muyuchat.core.modelstore.SpeechModelKind.ASR }
                .map { it.id },
            status.asrRows.map { it.entry.id }
        )
        assertEquals(1, status.ttsRows.size)
        status.asrRows.forEach { row -> assertEquals(row.entry.id, row.entry.id) }
    }
}
