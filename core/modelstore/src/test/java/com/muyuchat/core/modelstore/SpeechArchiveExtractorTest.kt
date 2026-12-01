package com.muyuchat.core.modelstore

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 解包与安装判定的契约测试。
 *
 * 这里用**自造的小归档**而不是真模型：要守的是边界行为（拒绝越界、拒绝链接、剥离顶层目录、
 * 只认完整的安装），而不是某个发布包的字节。真模型的端到端验证在真机上做。
 */
class SpeechArchiveExtractorTest {

    private fun tarBz2(vararg entries: Triple<String, ByteArray, Boolean>): ByteArray {
        val bytes = java.io.ByteArrayOutputStream()
        BZip2CompressorOutputStream(bytes).use { bzip ->
            TarArchiveOutputStream(bzip).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                entries.forEach { (name, content, isDir) ->
                    val entry = TarArchiveEntry(name)
                    if (isDir) {
                        entry.size = 0
                    } else {
                        entry.size = content.size.toLong()
                    }
                    tar.putArchiveEntry(entry)
                    if (!isDir) tar.write(content)
                    tar.closeArchiveEntry()
                }
            }
        }
        return bytes.toByteArray()
    }

    @Test
    fun theOuterDirectoryIsStrippedSoFilesLandFlat() {
        val archive = tarBz2(
            Triple("sherpa-onnx-sense-voice/test_wavs/zh.wav", ByteArray(8) { 1 }, false),
            Triple("sherpa-onnx-sense-voice/model.int8.onnx", "model".toByteArray(), false),
            Triple("sherpa-onnx-sense-voice/tokens.txt", "token".toByteArray(), false)
        )
        val dest = Files.createTempDirectory("sv").toFile()

        val result = SpeechArchiveExtractor().extractTarBz2(ByteArrayInputStream(archive), dest)

        assertEquals(3, result.entryCount)
        assertTrue(File(dest, "model.int8.onnx").isFile)
        assertTrue(File(dest, "tokens.txt").isFile)
        assertTrue(File(dest, "test_wavs/zh.wav").isFile)
        assertFalse(File(dest, "sherpa-onnx-sense-voice").exists())
    }

    @Test
    fun aLeadingDotSlashPrefixDoesNotDefeatTheOuterDirectoryStrip() {
        // 2026-11-28 真机回归：官方 2025-04-01 流式 CTC 包的条目是 `./<root>/model.int8.onnx`。
        // 未归一化时剥掉的是 `.` 而不是 `<root>`，文件落到 `<root>/...`，安装报“缺必需文件”。
        val archive = tarBz2(
            Triple("./sherpa-onnx-streaming-ctc/model.int8.onnx", "model".toByteArray(), false),
            Triple("./sherpa-onnx-streaming-ctc/tokens.txt", "token".toByteArray(), false)
        )
        val dest = Files.createTempDirectory("streaming").toFile()

        val result = SpeechArchiveExtractor().extractTarBz2(ByteArrayInputStream(archive), dest)

        assertEquals(2, result.entryCount)
        assertTrue(File(dest, "model.int8.onnx").isFile)
        assertTrue(File(dest, "tokens.txt").isFile)
        assertFalse(
            "带 ./ 前缀时也必须把顶层目录整个剥掉",
            File(dest, "sherpa-onnx-streaming-ctc").exists()
        )
    }

    @Test
    fun anEntryThatEscapesTheDestinationIsRejected() {
        val archive = tarBz2(Triple("root/../../evil.bin", "x".toByteArray(), false))
        val dest = Files.createTempDirectory("sv").toFile()

        val failure = runCatching {
            SpeechArchiveExtractor().extractTarBz2(ByteArrayInputStream(archive), dest)
        }.exceptionOrNull()

        assertTrue("越界条目必须被拒绝", failure is IOException)
        assertTrue("不得写出越界文件", !File(dest.parentFile, "evil.bin").exists())
    }

    @Test
    fun anArchiveWithTooManyEntriesIsRejected() {
        val archive = tarBz2(
            *Array(5) { index -> Triple("root/f$index.bin", "x".toByteArray(), false) }
        )
        val dest = Files.createTempDirectory("sv").toFile()

        val failure = runCatching {
            SpeechArchiveExtractor(SpeechArchiveLimits(maxEntryCount = 3))
                .extractTarBz2(ByteArrayInputStream(archive), dest)
        }.exceptionOrNull()

        assertTrue(failure is IOException)
    }

    @Test
    fun onlyACompleteModelCountsAsInstalled() {
        val root = Files.createTempDirectory("models").toFile()
        val entry = SpeechModelCatalog.senseVoice
        val dir = SpeechModelStorage.modelDir(root, entry)

        assertFalse("目录不存在时不算已安装", SpeechModelStorage.isInstalled(root, entry, listOf("model.int8.onnx")))

        dir.mkdirs()
        File(dir, "tokens.txt").writeText("tok")
        assertFalse(
            "缺 onnx 时不算已安装（下载中断的残包）",
            SpeechModelStorage.isInstalled(root, entry, listOf("tokens.txt", "model.int8.onnx"))
        )

        File(dir, "model.int8.onnx").writeText("model")
        assertTrue(
            "文件齐全后算已安装",
            SpeechModelStorage.isInstalled(root, entry, listOf("tokens.txt", "model.int8.onnx"))
        )

        File(dir, "model.int8.onnx").writeText("") // 空文件也不算
        assertFalse(SpeechModelStorage.isInstalled(root, entry, listOf("tokens.txt", "model.int8.onnx")))
    }

    @Test
    fun everyCatalogEntryDeclaresTheFilesItsInstalledCheckLooksFor() {
        SpeechModelCatalog.entries.forEach { entry ->
            val required = SpeechModelStorage.requiredFilesFor(entry)
            assertTrue("${entry.id} 必须声明非空文件清单", required.isNotEmpty())
            when (entry.id) {
                SpeechModelCatalog.QWEN3_ASR_ID -> assertTrue(
                    "${entry.id} 的布局必须包含三段 onnx 与 tokenizer 词表",
                    required.containsAll(
                        listOf(
                            SpeechModelStorage.QWEN3_CONV_FRONTEND_FILE,
                            SpeechModelStorage.QWEN3_ENCODER_FILE,
                            SpeechModelStorage.QWEN3_DECODER_FILE,
                            SpeechModelStorage.QWEN3_TOKENIZER_VOCAB_FILE
                        )
                    )
                )
                else -> assertTrue(
                    "${entry.id} 必须包含 tokens.txt",
                    required.any { it == "tokens.txt" }
                )
            }
        }
    }

    @Test
    fun modelDirectoriesAreUniquePerEntry() {
        val root = File("/tmp/models")
        val dirs = SpeechModelCatalog.entries.map { SpeechModelStorage.modelDir(root, it).path }
        assertEquals("不同模型的落盘目录必须互不相同", dirs.size, dirs.toSet().size)
    }
}
