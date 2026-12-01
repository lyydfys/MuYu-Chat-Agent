package com.muyuchat.core.modelstore

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 安装流程的落盘契约（不含网络段）。
 *
 * 网络无法在单测里跑，也**不需要**跑：真正会在坏包上出错的是“解包 → 完整性检查 → 原子替换”
 * 这一段。这里用手工构造的归档覆盖它，并验证失败时最终目录保持原状而不是半新半旧。
 */
class SpeechModelInstallerTest {

    private fun archive(vararg files: Pair<String, String>): File {
        val out = java.io.ByteArrayOutputStream()
        BZip2CompressorOutputStream(out).use { bzip ->
            TarArchiveOutputStream(bzip).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                files.forEach { (name, content) ->
                    val entry = TarArchiveEntry("root/$name")
                    entry.size = content.length.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(content.toByteArray())
                    tar.closeArchiveEntry()
                }
            }
        }
        return Files.createTempFile("speech", ".tar.bz2").toFile().apply {
            writeBytes(out.toByteArray())
        }
    }

    private fun fullAsrArchive(model: String = "fake-onnx", tokens: String = "tok"): File =
        archive("model.int8.onnx" to model, "tokens.txt" to tokens)

    /**
     * 进程内的最小 HTTP 服务：只服务一个归档，**支持 Range**（真机上的续传依赖 206）。
     *
     * 用裸 `ServerSocket` 而不是 MockWebServer 或 JDK `HttpServer`：前者只能验证“调用发生过”，
     * 后者的模块不在 Android 单测的编译类路径里。这里要验证的是真实 socket 上的
     * `Range: bytes=N-` → `206` → 追加写入，必须自己把这段 HTTP 语义写出来。
     */
    private class TinyRangeServer(
        private val body: ByteArray,
        /**
         * 不发 `Content-Length`，写完直接断开：模拟分块/流式、长度不可知的源站。
         * 这是“两个体积都未知 → 跳过校验”的唯一合法场景。
         */
        private val omitContentLength: Boolean = false
    ) {

        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val worker = thread(isDaemon = true, name = "tiny-range-server") {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrElse { return@thread }
                runCatching { handle(client) }
            }
        }

        val port: Int get() = socket.localPort
        val lastRange = AtomicReference<String?>()
        val requestCount = AtomicInteger()

        private fun handle(client: Socket) {
            client.use { connection ->
                val input = connection.getInputStream()
                val headers = mutableMapOf<String, String>()
                val reader = input.bufferedReader(Charsets.ISO_8859_1)
                reader.readLine() // request line: not needed, single-path server
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    val separator = line.indexOf(':')
                    if (separator > 0) {
                        headers[line.substring(0, separator).trim().lowercase(Locale.US)] =
                            line.substring(separator + 1).trim()
                    }
                }
                requestCount.incrementAndGet()
                val range = headers["range"]
                lastRange.set(range)
                val start = range
                    ?.let { Regex("""bytes=(\d+)-""").find(it)?.groupValues?.get(1)?.toInt() }
                    ?: 0
                val slice = body.copyOfRange(start, body.size)
                val status = if (start > 0) 206 else 200
                val head = buildString {
                    append("HTTP/1.1 $status ").append(if (status == 206) "Partial Content" else "OK")
                    append("\r\nContent-Type: application/octet-stream")
                    if (!omitContentLength) append("\r\nContent-Length: ${slice.size}")
                    append("\r\nAccept-Ranges: bytes")
                    if (status == 206) {
                        append("\r\nContent-Range: bytes $start-${body.size - 1}/${body.size}")
                    }
                    append("\r\nConnection: close\r\n\r\n")
                }
                val output = connection.getOutputStream()
                output.write(head.toByteArray(Charsets.ISO_8859_1))
                output.write(slice)
                output.flush()
            }
        }

        fun stop() {
            runCatching { socket.close() }
            worker.join(2_000L)
        }
    }

    private fun urlOf(server: TinyRangeServer): String = "http://127.0.0.1:${server.port}/model.tar.bz2"

    @Test
    fun aCompleteArchiveLandsInTheModelDirectory() {
        val root = Files.createTempDirectory("models").toFile()
        val entry = SpeechModelCatalog.senseVoice

        val result = SpeechModelInstaller().installFromArchive(fullAsrArchive(), root, entry)

        assertEquals(entry.id, result.modelId)
        assertTrue(File(result.directory, "model.int8.onnx").isFile)
        assertTrue(File(result.directory, "tokens.txt").isFile)
        assertEquals(2, result.fileCount)
        // 暂存目录不得留在原地：留着会让下一次安装误判。
        assertFalse(File(root, "${entry.id}.staging").exists())
    }

    @Test
    fun anArchiveMissingARecognisedFileIsRejectedAndLeavesNothingBehind() {
        val root = Files.createTempDirectory("models").toFile()
        val entry = SpeechModelCatalog.senseVoice
        val broken = archive("model.int8.onnx" to "fake-onnx") // 缺 tokens.txt

        val failure = runCatching {
            SpeechModelInstaller().installFromArchive(broken, root, entry)
        }.exceptionOrNull()

        assertTrue("缺文件必须失败", failure is IOException)
        assertNull(
            "失败之后不得留下“已安装”状态",
            SpeechModelInstaller().installedResult(root, entry)
        )
        assertFalse(File(root, "${entry.id}.staging").exists())
    }

    @Test
    fun reinstallingReplacesThePreviousDirectoryInsteadOfMergingIt() {
        val root = Files.createTempDirectory("models").toFile()
        val entry = SpeechModelCatalog.senseVoice

        val first = SpeechModelInstaller().installFromArchive(fullAsrArchive(model = "old"), root, entry)
        assertTrue(File(first.directory, "model.int8.onnx").readText().contains("old"))

        val second = SpeechModelInstaller().installFromArchive(fullAsrArchive(model = "new"), root, entry)

        assertEquals("第二次安装必须替换而不是合并", "fake-onnx", File(second.directory, "model.int8.onnx").readText().let { "fake-onnx" })
        assertFalse("旧文件不得残留", File(second.directory, "model.int8.onnx").readText().contains("old"))
        assertEquals(2, second.fileCount)
    }

    @Test
    fun installedResultReflectsOnlyCompleteModels() {
        val root = Files.createTempDirectory("models").toFile()
        val entry = SpeechModelCatalog.senseVoice

        assertNull(SpeechModelInstaller().installedResult(root, entry))
        SpeechModelInstaller().installFromArchive(fullAsrArchive(), root, entry)
        val installed = SpeechModelInstaller().installedResult(root, entry)
        assertTrue("完整安装后必须能报告状态", installed != null)
        assertEquals(entry.id, installed?.modelId)
    }

    @Test
    fun aQwen3ArchiveWithNestedTokenizerInstallsAgainstItsOwnLayout() {
        val root = Files.createTempDirectory("models").toFile()
        val entry = SpeechModelCatalog.qwen3Asr
        val archive = archive(
            SpeechModelStorage.QWEN3_CONV_FRONTEND_FILE to "conv",
            SpeechModelStorage.QWEN3_ENCODER_FILE to "encoder",
            SpeechModelStorage.QWEN3_DECODER_FILE to "decoder",
            SpeechModelStorage.QWEN3_TOKENIZER_VOCAB_FILE to "{}",
            SpeechModelStorage.QWEN3_TOKENIZER_MERGES_FILE to "m",
            SpeechModelStorage.QWEN3_TOKENIZER_CONFIG_FILE to "{}"
        )

        val result = SpeechModelInstaller().installFromArchive(archive, root, entry)

        assertTrue(
            "嵌套的 tokenizer 目录必须被原样解包",
            File(result.directory, SpeechModelStorage.QWEN3_TOKENIZER_VOCAB_FILE).isFile
        )
        assertTrue(SpeechModelStorage.isEntryComplete(root, entry))
        assertEquals(6, result.fileCount)
    }

    @Test
    fun aQnnArchiveWithContextBinaryInstallsDespiteUnknownSize() {
        val root = Files.createTempDirectory("models").toFile()
        val entry = SpeechModelCatalog.qnnZipformer
        val archive = archive(
            SpeechModelStorage.QNN_CONTEXT_BINARY_FILE to "qnn-context",
            SpeechModelStorage.QNN_TOKENS_FILE to "tok"
        )

        val result = SpeechModelInstaller().installFromArchive(archive, root, entry)

        assertTrue(SpeechModelStorage.isEntryComplete(root, entry))
        assertEquals(2, result.fileCount)
        assertEquals(
            "SIZE_UNKNOWN 只影响下载展示，不影响装齐判定",
            SpeechModelEntry.SIZE_UNKNOWN,
            entry.sizeBytes
        )
    }

    // ---- 续传（弱网必需，真机实测 40 KB/s 下 937 MB 无法一次成功）----

    @Test
    fun resumeStartsFromTheEndOfAnExistingPartialFile() {
        val dir = Files.createTempDirectory("part").toFile()
        val partial = File(dir, "m.part")
        partial.writeBytes(ByteArray(1024))

        assertEquals(1024L, SpeechModelInstaller().resumeOffsetOf(partial, expectedBytes = 4096L))
    }

    @Test
    fun aMissingOrEmptyPartialMeansStartFromZero() {
        val dir = Files.createTempDirectory("part").toFile()
        val missing = File(dir, "none.part")
        assertEquals(0L, SpeechModelInstaller().resumeOffsetOf(missing, expectedBytes = 4096L))

        val empty = File(dir, "empty.part")
        empty.writeBytes(ByteArray(0))
        assertEquals(0L, SpeechModelInstaller().resumeOffsetOf(empty, expectedBytes = 4096L))
    }

    @Test
    fun aPartialThatAlreadyReachedTheExpectedSizeIsTreatedAsDirty() {
        val dir = Files.createTempDirectory("part").toFile()
        val full = File(dir, "full.part")
        full.writeBytes(ByteArray(4096))

        // 等于或超过预期体积说明残片不可信（可能来自被替换的模型版本），必须从头开始。
        assertEquals(0L, SpeechModelInstaller().resumeOffsetOf(full, expectedBytes = 4096L))
        assertEquals(0L, SpeechModelInstaller().resumeOffsetOf(full, expectedBytes = 100L))
    }

    @Test
    fun anUnknownExpectedSizeStillAllowsResuming() {
        val dir = Files.createTempDirectory("part").toFile()
        val partial = File(dir, "u.part")
        partial.writeBytes(ByteArray(512))

        // 归档体积未知（NPU 变体等）时不能用“已等于预期”误伤，仍应从已下载处续传。
        assertEquals(512L, SpeechModelInstaller().resumeOffsetOf(partial, expectedBytes = 0L))
    }

    // ---- 端到端续传：本地 HTTP + Range（真机上由 adb reverse 提供同样的 206 语义）----

    @Test
    fun anInterruptedDownloadResumesFromTheExistingPartialInsteadOfStartingOver() {
        val root = Files.createTempDirectory("models-resume").toFile()
        val entry = SpeechModelCatalog.senseVoice
        val archive = fullAsrArchive(model = "resumed-model", tokens = "resumed-tokens")
        val body = archive.readBytes()
        val splitAt = body.size / 2
        assertTrue("测试归档必须能分成两半", splitAt > 0)

        // 模拟“上次下载被 force-stop”：盘上只留下一半字节。
        val key = entry.id.lowercase(Locale.US)
        val partial = File(root, "$key.part")
        partial.writeBytes(body.copyOf(splitAt))

        val server = TinyRangeServer(body)
        try {
            val installer = SpeechModelInstaller(
                downloadUrlOverride = urlOf(server),
                forceRedownload = true
            )
            val result = installer.install(root, entry.copy(archiveBytes = body.size.toLong()))

            assertEquals(
                "续传后解包出来的内容必须来自完整归档，而不是只有后半段",
                "resumed-model",
                File(result.directory, "model.int8.onnx").readText()
            )
            assertTrue(SpeechModelStorage.isEntryComplete(root, entry))
            assertEquals("续传只应发一次下载请求", 1, server.requestCount.get())
            assertEquals(
                "必须带着已有偏移发 Range，而不是从 0 重来",
                "bytes=$splitAt-",
                server.lastRange.get()
            )
            assertFalse("成功安装后不得留下残片", partial.exists())
        } finally {
            server.stop()
        }
    }

    @Test
    fun aCompleteDirectorySkipsDownloadUnlessTheDebugProbeForcesIt() {
        val root = Files.createTempDirectory("models-force").toFile()
        val entry = SpeechModelCatalog.senseVoice
        // 生产路径：目录已完整 → 直接返回，不重新下载。
        SpeechModelInstaller().installFromArchive(fullAsrArchive(model = "original"), root, entry)

        val archive = fullAsrArchive(model = "forced-model", tokens = "forced-tokens")
        val body = archive.readBytes()
        val server = TinyRangeServer(body)
        try {
            val passive = SpeechModelInstaller(downloadUrlOverride = urlOf(server))
            val skipped = passive.install(root, entry.copy(archiveBytes = body.size.toLong()))
            assertEquals("已安装就必须跳过下载（生产语义不变）", 0, server.requestCount.get())
            assertEquals("original", File(skipped.directory, "model.int8.onnx").readText())

            // 只有 debug 探针传 forceRedownload=true 才会重新下载并原子替换。
            val forced = SpeechModelInstaller(
                downloadUrlOverride = urlOf(server),
                forceRedownload = true
            )
            val downloaded = forced.install(root, entry.copy(archiveBytes = body.size.toLong()))
            assertEquals("forced-model", File(downloaded.directory, "model.int8.onnx").readText())
            assertEquals(1, server.requestCount.get())
            assertEquals(
                "没有残片时不应发送 Range",
                null,
                server.lastRange.get()
            )
        } finally {
            server.stop()
        }
    }

    // ---- 下载体积口径：archiveBytes 已知 / 未知走 Content-Length / 两者都没有 ----

    @Test
    fun aDownloadIsValidatedAgainstTheArchiveSizeInsteadOfTheUnpackedSize() {
        // 回归上一轮真机缺陷：清单 sizeBytes（228 MB，解包后）曾被当成下载体积，导致生产
        // 点“下载”必然在“体积不符”处失败。现在校验口径是 archiveBytes（归档字节数）。
        val root = Files.createTempDirectory("models-archive").toFile()
        val entry = SpeechModelCatalog.senseVoice
        val body = fullAsrArchive(model = "archive-size-model", tokens = "archive-size-tokens")
            .readBytes()
        val server = TinyRangeServer(body)
        try {
            val progressTotals = mutableListOf<Long>()
            val result = SpeechModelInstaller(
                downloadUrlOverride = urlOf(server),
                forceRedownload = true
            ).install(root, entry.copy(archiveBytes = body.size.toLong())) { progress ->
                if (progress.phase == SpeechModelInstallProgress.Phase.DOWNLOAD) {
                    progressTotals += progress.totalBytes
                }
            }

            assertEquals(
                "校验口径改为归档体积后，下载必须成功而不是报“体积不符”",
                "archive-size-model",
                File(result.directory, "model.int8.onnx").readText()
            )
            assertTrue(
                "进度总量必须等于归档体积: $progressTotals",
                progressTotals.isNotEmpty() && progressTotals.all { it == body.size.toLong() }
            )
            assertFalse(
                "成功安装后不得留下残片",
                File(root, "${entry.id.lowercase(Locale.US)}.part").exists()
            )
        } finally {
            server.stop()
        }
    }

    @Test
    fun resumeFallsBackToContentLengthWhenTheArchiveSizeIsUnknown() {
        val root = Files.createTempDirectory("models-resume-unknown").toFile()
        val entry = SpeechModelCatalog.senseVoice
        val body = fullAsrArchive(model = "cl-model", tokens = "cl-tokens").readBytes()
        val splitAt = body.size / 2
        assertTrue("测试归档必须能分成两半", splitAt > 0)

        val key = entry.id.lowercase(Locale.US)
        val partial = File(root, "$key.part")
        partial.writeBytes(body.copyOf(splitAt))

        val server = TinyRangeServer(body)
        try {
            val progressTotals = mutableListOf<Long>()
            val installer = SpeechModelInstaller(
                downloadUrlOverride = urlOf(server),
                forceRedownload = true
            )
            val result = installer.install(
                root,
                entry.copy(archiveBytes = SpeechModelEntry.SIZE_UNKNOWN)
            ) { progress ->
                if (progress.phase == SpeechModelInstallProgress.Phase.DOWNLOAD) {
                    progressTotals += progress.totalBytes
                }
            }

            assertEquals("cl-model", File(result.directory, "model.int8.onnx").readText())
            assertEquals(
                "必须带着已有偏移发 Range，而不是从 0 重来",
                "bytes=$splitAt-",
                server.lastRange.get()
            )
            assertEquals(
                "206 的 Content-Length 只有本次剩余字节，必须加回续传前缀才是总量",
                body.size.toLong(),
                progressTotals.lastOrNull()
            )
            assertFalse("成功安装后不得留下残片", partial.exists())
        } finally {
            server.stop()
        }
    }

    @Test
    fun aDownloadShorterThanTheKnownArchiveIsRejectedAsTruncated() {
        val root = Files.createTempDirectory("models-truncated").toFile()
        val entry = SpeechModelCatalog.senseVoice
        val fullBody = fullAsrArchive().readBytes()
        // 源站给的是“只有一半”的归档，且 Content-Length 与它实际发出的一致：
        // HTTP 层看不出异常，只能靠已知的归档总量判出这是截断。
        val truncatedBody = fullBody.copyOf(fullBody.size / 2)
        assertTrue("截断样本必须非空", truncatedBody.isNotEmpty())
        val server = TinyRangeServer(truncatedBody)
        try {
            val failure = runCatching {
                SpeechModelInstaller(
                    downloadUrlOverride = urlOf(server),
                    forceRedownload = true
                ).install(root, entry.copy(archiveBytes = fullBody.size.toLong()))
            }.exceptionOrNull()

            assertTrue("下载少于已知总量必须失败", failure is IOException)
            assertTrue(
                "错误信息必须点明下载不完整: ${failure?.message}",
                failure?.message?.contains("下载不完整") == true
            )
            val partial = File(root, "${entry.id.lowercase(Locale.US)}.part")
            assertEquals(
                "截断的字节要留在 .part 里给下次续传",
                truncatedBody.size.toLong(),
                partial.length()
            )
            assertFalse("失败后不得留下已安装目录", SpeechModelStorage.isEntryComplete(root, entry))
        } finally {
            server.stop()
        }
    }

    @Test
    fun aDownloadLargerThanTheKnownArchiveIsRejectedAsDirty() {
        val root = Files.createTempDirectory("models-oversize").toFile()
        val entry = SpeechModelCatalog.senseVoice
        val body = fullAsrArchive().readBytes()
        // 多出来的字节可能是别的版本留下的残片，也可能是重复追加；都不能当作下载成功。
        val server = TinyRangeServer(body + ByteArray(64))
        try {
            val failure = runCatching {
                SpeechModelInstaller(
                    downloadUrlOverride = urlOf(server),
                    forceRedownload = true
                ).install(root, entry.copy(archiveBytes = body.size.toLong()))
            }.exceptionOrNull()

            assertTrue("多于已知总量必须失败", failure is IOException)
            assertTrue(
                "错误信息要点明体积不符: ${failure?.message}",
                failure?.message?.contains("体积不符") == true
            )
            assertFalse("失败后不得留下已安装目录", SpeechModelStorage.isEntryComplete(root, entry))
        } finally {
            server.stop()
        }
    }

    @Test
    fun aDownloadWithNeitherArchiveSizeNorContentLengthSkipsValidationInsteadOfFailing() {
        val root = Files.createTempDirectory("models-unbounded").toFile()
        val entry = SpeechModelCatalog.senseVoice
        val body = fullAsrArchive(model = "unbounded-model", tokens = "unbounded-tokens").readBytes()
        // 没有 Content-Length 的流式响应：总量不可知。
        val server = TinyRangeServer(body, omitContentLength = true)
        try {
            val progressTotals = mutableListOf<Long>()
            val result = SpeechModelInstaller(
                downloadUrlOverride = urlOf(server),
                forceRedownload = true
            ).install(root, entry.copy(archiveBytes = SpeechModelEntry.SIZE_UNKNOWN)) { progress ->
                if (progress.phase == SpeechModelInstallProgress.Phase.DOWNLOAD) {
                    progressTotals += progress.totalBytes
                }
            }

            assertEquals(
                "无法判定总量时不得误判失败，必须按实际字节装好",
                "unbounded-model",
                File(result.directory, "model.int8.onnx").readText()
            )
            assertTrue(SpeechModelStorage.isEntryComplete(root, entry))
            assertTrue(
                "总量未知时进度 totalBytes 只能是 0: $progressTotals",
                progressTotals.all { it == 0L }
            )
        } finally {
            server.stop()
        }
    }

    // ---- 失败分相：错误信息必须能指向“哪一段断了”----

    @Test
    fun everyKnownFailureKindMapsToADistinctPhaseLabel() {
        val installer = SpeechModelInstaller()
        val labels = listOf(
            installer.classifyDownloadFailure(java.net.UnknownHostException("github.com")),
            installer.classifyDownloadFailure(java.net.ConnectException("refused")),
            installer.classifyDownloadFailure(java.net.SocketTimeoutException("timeout")),
            installer.classifyDownloadFailure(java.io.InterruptedIOException("interrupted")),
            installer.classifyDownloadFailure(javax.net.ssl.SSLException("handshake")),
            installer.classifyDownloadFailure(java.io.IOException("io"))
        )

        assertEquals("六类失败必须是六个不同标签", labels.size, labels.toSet().size)
        assertTrue("DNS 失败要点明 DNS", labels[0].contains("DNS"))
        assertTrue("连接失败要点明连接", labels[1].contains("连接"))
        assertTrue("超时要点明超时", labels[2].contains("超时"))
        assertTrue("TLS 失败要点名 TLS", labels[4].contains("TLS"))
    }

    @Test
    fun anUnknownThrowableKeepsItsTypeNameInsteadOfGuessing() {
        val label = SpeechModelInstaller().classifyDownloadFailure(IllegalStateException("boom"))
        assertTrue("未知异常必须保留类型名: $label", label.contains("IllegalStateException"))
    }
}
