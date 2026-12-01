package com.muyuchat.core.modelstore

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语音模型“每种条目各自文件布局”的契约测试。
 *
 * 背景缺陷：曾用一套 `tokens.txt + model.int8.onnx` 通用规则判定所有 ASR 条目，
 * Qwen3-ASR 的官方产物是三段式（conv/encoder/decoder + tokenizer 目录），因此
 * 用户即使下满 937 MB，`OfflineAsrSelection` 也永远看不到它，只能回退 SenseVoice。
 *
 * 这里用真实文件系统逐条验证：缺任一必需文件不可用、齐全可用；SenseVoice 的旧布局
 * 必须逐字保持，避免修复 Qwen3 时把已验证路径改坏。
 */
class SpeechModelStorageLayoutTest {

    private fun tempRoot(): File = Files.createTempDirectory("speech-layout").toFile()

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
    fun senseVoiceKeepsTheDeviceVerifiedLayout() {
        assertEquals(
            "SenseVoice 是唯一真机验证过的路径，文件名不能顺手改",
            listOf(
                SpeechModelStorage.SENSE_VOICE_TOKENS_FILE,
                SpeechModelStorage.SENSE_VOICE_MODEL_FILE
            ),
            SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.senseVoice)
        )
    }

    @Test
    fun qwen3UsesTheOfficialThreeSegmentOnnxAndTokenizerDirectory() {
        assertEquals(
            listOf(
                SpeechModelStorage.QWEN3_CONV_FRONTEND_FILE,
                SpeechModelStorage.QWEN3_ENCODER_FILE,
                SpeechModelStorage.QWEN3_DECODER_FILE,
                SpeechModelStorage.QWEN3_TOKENIZER_VOCAB_FILE,
                SpeechModelStorage.QWEN3_TOKENIZER_MERGES_FILE,
                SpeechModelStorage.QWEN3_TOKENIZER_CONFIG_FILE
            ),
            SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.qwen3Asr)
        )
        assertFalse(
            "Qwen3 不是 SenseVoice 那种单 onnx 布局",
            SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.qwen3Asr)
                .contains(SpeechModelStorage.SENSE_VOICE_MODEL_FILE)
        )
    }

    @Test
    fun streamingZipformerCtcUsesTheOfficialOnlineCtcLayout() {
        // 官方在线 CTC 示例只传 model.int8.onnx + tokens.txt；bbpe.model 不参与推理，
        // 因此不能把它写进必需清单（否则“下满了却判未安装”的旧缺陷会重演）。
        assertEquals(
            listOf(
                SpeechModelStorage.STREAMING_CTC_MODEL_FILE,
                SpeechModelStorage.STREAMING_CTC_TOKENS_FILE
            ),
            SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.streamingZipformerCtc)
        )
        // 文件名 model.int8.onnx 与 SenseVoice 恰好同名，这是两个家族的独立产物；
        // 这里守的是“不要把 Qwen3 的三段式文件塞进流式 CTC 的必需清单”。
        assertFalse(
            "流式 CTC 不应要求 Qwen3 的 conv_frontend",
            SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.streamingZipformerCtc)
                .contains(SpeechModelStorage.QWEN3_CONV_FRONTEND_FILE)
        )
    }

    @Test
    fun englishStreamingEntryUsesTheOfficialInt8TransducerLayout() {
        // 官方文档 `streaming-zipformer-en-20M-2023-02-17` 的 int8 解码命令用四份文件：
        // encoder.int8 + fp32 decoder + joiner.int8 + tokens；归档里另有同名 fp32 权重，
        // 它们不参与推理，不能写进必需清单（否则“下满却判未安装”的旧缺陷会重演）。
        assertEquals(
            listOf(
                SpeechModelStorage.STREAMING_TRANSDUCER_ENCODER_FILE,
                SpeechModelStorage.STREAMING_TRANSDUCER_DECODER_FILE,
                SpeechModelStorage.STREAMING_TRANSDUCER_JOINER_FILE,
                SpeechModelStorage.STREAMING_TRANSDUCER_TOKENS_FILE
            ),
            SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.streamingZipformerEn)
        )
        assertFalse(
            "英文 transducer 不是单文件 CTC 布局",
            SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.streamingZipformerEn)
                .contains(SpeechModelStorage.STREAMING_CTC_MODEL_FILE)
        )
    }

    @Test
    fun qnnZipformerUsesTheBinaryContextArtifactAndKeepsUnknownSize() {
        assertEquals(
            listOf(
                SpeechModelStorage.QNN_CONTEXT_BINARY_FILE,
                SpeechModelStorage.QNN_TOKENS_FILE
            ),
            SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.qnnZipformer)
        )
        assertEquals(
            "体积未知是下载展示语义，不能被布局判定顺手改成 0",
            SpeechModelEntry.SIZE_UNKNOWN,
            SpeechModelCatalog.qnnZipformer.sizeBytes
        )
    }

    @Test
    fun ttsLayoutStaysUnchanged() {
        assertEquals(
            listOf("model.onnx", "voices.bin", "tokens.txt"),
            SpeechModelStorage.requiredFilesFor(SpeechModelCatalog.kokoroTts)
        )
    }

    @Test
    fun everyAsrEntryIsCompleteOnlyWhenItsWholeLayoutExists() {
        SpeechModelCatalog.entries.filter { it.isAsr }.forEach { entry ->
            val root = tempRoot()
            val required = SpeechModelStorage.requiredFilesFor(entry)

            // 缺第一个必需文件：目录存在也不算完整（模拟下载中断留下的残包）。
            fakeInstallWithout(root, entry, required.first())
            assertFalse(
                "${entry.id} 缺 ${required.first()} 时必须判为未安装",
                SpeechModelStorage.isEntryComplete(root, entry)
            )

            fakeInstall(root, entry)
            assertTrue(
                "${entry.id} 文件齐全后必须判为可用",
                SpeechModelStorage.isEntryComplete(root, entry)
            )
        }
    }

    @Test
    fun everyRequiredFileIsMandatoryForItsEntry() {
        SpeechModelCatalog.entries.filter { it.isAsr }.forEach { entry ->
            SpeechModelStorage.requiredFilesFor(entry).forEach { missing ->
                val root = tempRoot()
                fakeInstallWithout(root, entry, missing)
                assertFalse(
                    "${entry.id} 缺 $missing 时不得判为已安装",
                    SpeechModelStorage.isEntryComplete(root, entry)
                )
            }
        }
    }

    @Test
    fun anEmptyRequiredFileIsNotComplete() {
        val root = tempRoot()
        val entry = SpeechModelCatalog.qwen3Asr
        val dir = SpeechModelStorage.modelDir(root, entry)
        dir.mkdirs()
        SpeechModelStorage.requiredFilesFor(entry).forEach { name ->
            val file = File(dir, name)
            file.parentFile?.mkdirs()
            file.writeText(if (name == SpeechModelStorage.QWEN3_DECODER_FILE) "" else "fake")
        }

        assertFalse(
            "空 onnx 是残缺包，交给 native 必失败",
            SpeechModelStorage.isEntryComplete(root, entry)
        )
    }
}
