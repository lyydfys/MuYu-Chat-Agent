package com.muyuchat.core.modelstore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语音模型清单的契约测试。
 *
 * 这里守的是“清单本身不自相矛盾”，而不是某次调研的数字：重复 id、空许可、把 NPU 变体
 * 混进默认档位、或者给未知体积伪造一个数字，都会让设置页在真机上显示错误信息。
 */
class SpeechModelCatalogTest {

    @Test
    fun everyEntryHasAUniqueIdAndTheDeclaredKind() {
        val ids = SpeechModelCatalog.entries.map { it.id }
        assertEquals("id 必须唯一", ids.size, ids.toSet().size)

        SpeechModelCatalog.entries.forEach { entry ->
            assertTrue("id 不能为空: $entry", entry.id.isNotBlank())
            assertTrue("显示名不能为空: $entry", entry.displayName.isNotBlank())
            assertTrue("下载地址必须是 https: $entry", entry.downloadUrl.startsWith("https://"))
            assertNotNull("许可不能为空: $entry", entry.licenseId.takeIf { it.isNotBlank() })
        }
    }

    @Test
    fun theCatalogDeclaresBothAsrTiersAndExactlyOneTtsEntry() {
        val asr = SpeechModelCatalog.entries.filter { it.isAsr }
        val tts = SpeechModelCatalog.entries.filter { it.isTts }

        assertTrue("至少要有两个 ASR 条目", asr.size >= 2)
        assertEquals("TTS 目前只有 Kokoro 一条", 1, tts.size)
        assertEquals(SpeechModelCatalog.KOKORO_TTS_ID, tts.single().id)

        SpeechAsrTier.entries.forEach { tier ->
            val entry = SpeechModelCatalog.entryForTier(tier)
            assertNotNull("每一档都必须有 CPU 模型: $tier", entry)
            assertEquals(tier, entry?.asrTier)
        }
    }

    @Test
    fun theNpuVariantNeverBecomeTheDefaultForATier() {
        SpeechModelCatalog.entryForTier(SpeechAsrTier.FAST)?.let { fast ->
            assertEquals(
                "默认档位必须是 CPU 通道，不能是 NPU 变体",
                SpeechRuntimeTransport.CPU,
                fast.transport
            )
            assertEquals(SpeechModelCatalog.SENSE_VOICE_ID, fast.id)
        }
        SpeechModelCatalog.entryForTier(SpeechAsrTier.ACCURATE)?.let { accurate ->
            assertEquals(SpeechModelCatalog.QWEN3_ASR_ID, accurate.id)
            assertEquals(SpeechRuntimeTransport.CPU, accurate.transport)
        }
        // NPU 条目仍然在清单里（用户要求四档都要），只是不占默认档位。
        // SM8850(V81) 与 SM8750(V79) 是同一份 2025-12-22 模型的两种预编译变体：
        // 两者都可下载/安装，由真实加载结果决定哪一个能跑（不以芯片放行/拒绝）。
        assertEquals(
            listOf(
                SpeechModelCatalog.QNN_ZIPFORMER_ID,
                SpeechModelCatalog.QNN_ZIPFORMER_SM8750_ID
            ),
            SpeechModelCatalog.entriesForTransport(SpeechRuntimeTransport.QUALCOMM_NPU).map { it.id }
        )
    }

    @Test
    fun theQnnVariantsDeclareTheirHtpArchitectureAsARecommendationOnly() {
        // qnnHtpArch 只用于把匹配的变体排前面（推荐排序）；它是数据，不是放行门槛。
        assertEquals(81, SpeechModelCatalog.qnnZipformer.qnnHtpArch)
        assertEquals(79, SpeechModelCatalog.qnnZipformerSm8750.qnnHtpArch)
        SpeechModelCatalog.entries.filter { it.transport == SpeechRuntimeTransport.CPU }.forEach {
            assertNull("CPU 条目不该声明 NPU 架构: $it", it.qnnHtpArch)
        }
        // 两个变体的下载地址都必须在官方 asr-models-qnn-binary 上，且互不相同。
        val urls = SpeechModelCatalog.entriesForTransport(SpeechRuntimeTransport.QUALCOMM_NPU)
            .map { it.downloadUrl }
        assertEquals(urls.size, urls.toSet().size)
        urls.forEach { assertTrue(it.contains("/asr-models-qnn-binary/")) }
        assertTrue(SpeechModelCatalog.qnnZipformerSm8750.downloadUrl.contains("SM8750"))
        assertTrue(SpeechModelCatalog.qnnZipformer.downloadUrl.contains("SM8850"))
    }

    @Test
    fun archiveBytesSeparateTheDownloadSizeFromTheUnpackedSize() {
        // 回归上一轮真机缺陷：sizeBytes（228 MB，解包后占用）被当成下载体积，导致生产点
        // “下载”必然在“体积不符”处失败。archiveBytes 是官方 tar.bz2 的真实字节数
        // （2026-11-27 用 GitHub API 资产 size 与 HEAD Content-Length 双源核对）。
        assertEquals("SenseVoice 官方归档", 165_783_878L, SpeechModelCatalog.senseVoice.archiveBytes)
        assertEquals("Qwen3-ASR 官方归档", 878_702_423L, SpeechModelCatalog.qwen3Asr.archiveBytes)
        assertEquals("Kokoro 官方归档", 364_855_331L, SpeechModelCatalog.kokoroTts.archiveBytes)
        assertEquals("QNN zipformer 官方归档", 265_804_999L, SpeechModelCatalog.qnnZipformer.archiveBytes)
        // SM8750 变体：本工作区已下载并逐字节核对（265,006,848 B）。
        assertEquals(
            "QNN zipformer SM8750 变体官方归档",
            265_006_848L,
            SpeechModelCatalog.qnnZipformerSm8750.archiveBytes
        )

        assertTrue(
            "归档体积必须小于解包占用（SenseVoice 165.8 MB < 228 MB）",
            SpeechModelCatalog.senseVoice.archiveBytes < SpeechModelCatalog.senseVoice.sizeBytes
        )
    }

    @Test
    fun everyArchiveSizeIsEitherVerifiedOrExplicitlyUnknown() {
        SpeechModelCatalog.entries.forEach { entry ->
            assertTrue(
                "archiveBytes 只能是正数或 SIZE_UNKNOWN: $entry",
                entry.archiveBytes == SpeechModelEntry.SIZE_UNKNOWN || entry.archiveBytes > 0L
            )
            if (entry.sizeBytes != SpeechModelEntry.SIZE_UNKNOWN &&
                entry.archiveBytes != SpeechModelEntry.SIZE_UNKNOWN
            ) {
                assertNotEquals(
                    "不能把解包占用冒充下载体积: $entry",
                    entry.sizeBytes,
                    entry.archiveBytes
                )
            }
        }
        // 解包体积仍未知的 NPU 变体，归档体积可以且应当已知（downloadUrl 是固定资产）。
        assertEquals(
            SpeechModelEntry.SIZE_UNKNOWN,
            SpeechModelCatalog.qnnZipformer.sizeBytes
        )
        assertTrue(
            "QNN 只允许解包体积未知，不允许归档体积也未知（它指向固定资产）",
            SpeechModelCatalog.qnnZipformer.archiveBytes > 0L
        )
    }

    @Test
    fun theStreamingEntryIsCataloguedAsAStreamingCpuModelWithVerifiedArchiveBytes() {
        val streaming = SpeechModelCatalog.streamingZipformerCtc

        assertEquals(SpeechModelCatalog.STREAMING_ZIPFORMER_CTC_ID, streaming.id)
        assertTrue("必须是流式条目", streaming.streaming)
        assertTrue(streaming.isAsr)
        assertEquals("CPU 通道是所有设备可用的通用路径", SpeechRuntimeTransport.CPU, streaming.transport)
        assertNull("流式条目不进两档默认模型", streaming.asrTier)

        // 真实官方产物：GitHub API 资产 size 与本工作区下载逐字节一致（21,264,113 B）。
        assertEquals(21_264_113L, streaming.archiveBytes)
        // 解包后目录合计：model.int8.onnx + tokens.txt + bbpe.model + 官方 test_wavs。
        assertEquals(27_027_942L, streaming.sizeBytes)
        assertTrue(
            "归档体积必须小于解包占用",
            streaming.archiveBytes < streaming.sizeBytes
        )
        assertTrue(
            "下载地址必须是官方 release 的 2025-04-01 产物",
            streaming.downloadUrl.endsWith(
                "asr-models/sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01.tar.bz2"
            )
        )
        assertEquals("25.8 MB", SpeechModelCatalog.formatSize(streaming.sizeBytes))
        assertTrue("清单必须包含这个条目", SpeechModelCatalog.entries.contains(streaming))
    }

    @Test
    fun theEnglishStreamingEntryIsRealAndDeclaredAsEnglishOnly() {
        val english = SpeechModelCatalog.streamingZipformerEn

        assertEquals(SpeechModelCatalog.STREAMING_ZIPFORMER_EN_ID, english.id)
        assertTrue("必须是流式条目", english.streaming)
        assertTrue(english.isAsr)
        assertEquals("CPU 通道是所有设备可用的通用路径", SpeechRuntimeTransport.CPU, english.transport)
        assertNull("流式条目不进两档默认模型", english.asrTier)
        // transducer 是 encoder/decoder/joiner 三段，不是 model.int8.onnx 单文件 CTC。
        assertEquals(
            StreamingAsrArchitecture.ZIPFORMER_TRANSDUCER,
            english.streamingArchitecture
        )

        // 官方 GitHub Release 资产 size 与本工作区下载逐字节一致（127,887,156 B）。
        assertEquals(127_887_156L, english.archiveBytes)
        // 官方 tar.bz2 解包后目录合计（含 test_wavs 与 fp32/int8 两套权重）。
        assertEquals(136_398_588L, english.sizeBytes)
        assertTrue("归档体积必须小于解包占用", english.archiveBytes < english.sizeBytes)
        assertTrue(
            "下载地址必须是官方 release 的 2023-02-17 产物",
            english.downloadUrl.endsWith(
                "asr-models/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17.tar.bz2"
            )
        )
        assertEquals("130 MB", SpeechModelCatalog.formatSize(english.sizeBytes))
        assertEquals(
            "LibriSpeech 只含英文：必须显式 ENGLISH_ONLY，不能写成多语种",
            SpeechModelLanguageScope.ENGLISH_ONLY,
            english.languageScope
        )
        assertTrue("清单必须包含这个条目", SpeechModelCatalog.entries.contains(english))
    }

    @Test
    fun anUnknownSizeIsReportedAsUnknownInsteadOfZero() {
        val npu = SpeechModelCatalog.qnnZipformer
        assertEquals(SpeechModelEntry.SIZE_UNKNOWN, npu.sizeBytes)
        assertNull("未知体积不能渲染成 '0 MB'", SpeechModelCatalog.formatSize(npu.sizeBytes))
        assertNotNull(
            "已知体积必须能渲染",
            SpeechModelCatalog.formatSize(SpeechModelCatalog.senseVoice.sizeBytes)
        )
    }

    @Test
    fun qnnDownloadPointsAtTheOfficialBinaryReleaseTag() {
        // QNN context binary 包发布在 asr-models-qnn-binary，不在普通 asr-models；
        // 写错 tag 会让设置页的下载 404，而 UI 却显示“体积未知”无从察觉。
        assertTrue(
            SpeechModelCatalog.qnnZipformer.downloadUrl.contains("/asr-models-qnn-binary/")
        )
    }

    @Test
    fun sizesStayInTheRangeTheResearchRecorded() {
        // 与 docs/plan 的调研记录对齐：SenseVoice 228 MB 级，Qwen3-ASR 937 MB 级。
        val senseVoiceMb = SpeechModelCatalog.senseVoice.sizeBytes / (1024L * 1024L)
        val qwenMb = SpeechModelCatalog.qwen3Asr.sizeBytes / (1024L * 1024L)
        assertTrue("SenseVoice 应在 200–260 MB: $senseVoiceMb", senseVoiceMb in 200..260)
        assertTrue("Qwen3-ASR 应在 900–1000 MB: $qwenMb", qwenMb in 900..1000)
    }

    @Test
    fun formattingIsStableForKnownSizes() {
        assertEquals("228 MB", SpeechModelCatalog.formatSize(SpeechModelCatalog.senseVoice.sizeBytes))
        assertEquals("937 MB", SpeechModelCatalog.formatSize(SpeechModelCatalog.qwen3Asr.sizeBytes))
        assertEquals("360 MB", SpeechModelCatalog.formatSize(SpeechModelCatalog.kokoroTts.sizeBytes))
        assertEquals(null, SpeechModelCatalog.formatSize(0L))
        assertEquals(null, SpeechModelCatalog.formatSize(SpeechModelEntry.SIZE_UNKNOWN))
    }

    @Test
    fun chineseOnlyEntriesAreDeclaredSoALanguagePreferenceCanExcludeThem() {
        // 中文专用模型必须显式标注，否则 `SpeechLanguage.ENGLISH` 无法在选定模型**之前**
        // 把它们排除掉，只能把英文音频交给中文模型并输出垃圾。
        assertEquals(
            SpeechModelLanguageScope.CHINESE_ONLY,
            SpeechModelCatalog.streamingZipformerCtc.languageScope
        )
        assertEquals(
            SpeechModelLanguageScope.CHINESE_ONLY,
            SpeechModelCatalog.qnnZipformer.languageScope
        )
        assertEquals(
            SpeechModelLanguageScope.CHINESE_ONLY,
            SpeechModelCatalog.qnnZipformerSm8750.languageScope
        )
        // 英文专用同样必须显式标注：否则 zh 偏好会把它选成生效引擎，中文语音同样变垃圾。
        assertEquals(
            SpeechModelLanguageScope.ENGLISH_ONLY,
            SpeechModelCatalog.streamingZipformerEn.languageScope
        )

        // 多语种条目不标注 CHINESE_ONLY：SenseVoice 官方是 zh/en/ja/ko/yue，
        // Qwen3-ASR 官方是 30+ 语言并自行判定语种。
        assertEquals(
            SpeechModelLanguageScope.MULTILINGUAL,
            SpeechModelCatalog.senseVoice.languageScope
        )
        assertEquals(
            SpeechModelLanguageScope.MULTILINGUAL,
            SpeechModelCatalog.qwen3Asr.languageScope
        )

        // 语种范围默认是多语种：新增条目若忘了标注，不会悄悄被 en 排除；
        // 反过来“中文专用”要求显式声明，是刻意的保守方向。
        assertEquals(
            SpeechModelLanguageScope.MULTILINGUAL,
            SpeechModelEntry(
                id = "probe-default-scope",
                kind = SpeechModelKind.ASR,
                displayName = "probe",
                sizeBytes = 1L,
                downloadUrl = "https://example.com/probe.tar.bz2",
                licenseId = "MIT"
            ).languageScope
        )

        // 标注不得改变下载/安装语义：中文专用条目依然是普通 CPU/NPU 条目。
        assertTrue(SpeechModelCatalog.streamingZipformerCtc.isAsr)
        assertEquals(SpeechRuntimeTransport.CPU, SpeechModelCatalog.streamingZipformerCtc.transport)
        assertEquals(
            SpeechRuntimeTransport.QUALCOMM_NPU,
            SpeechModelCatalog.qnnZipformerSm8750.transport
        )
    }

    @Test
    fun everyAsrEntryLooksUpById() {
        SpeechModelCatalog.entries.filter { it.isAsr }.forEach { entry ->
            assertEquals(entry, SpeechModelCatalog.entryById(entry.id))
        }
        assertNull(SpeechModelCatalog.entryById("no-such-model"))
    }
}
