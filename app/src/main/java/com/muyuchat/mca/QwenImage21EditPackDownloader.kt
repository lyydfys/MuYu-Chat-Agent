package com.muyuchat.mca

import com.muyuchat.core.download.ImageEngineBundleComponentSpec
import com.muyuchat.core.download.ModelRepositoryProvider
import com.muyuchat.core.download.ModelScopeClient
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Downloads and verifies the optional Qwen-Image-2.1 DMD2 edit pack (~343 MB) directly into an
 * installed bundle root. Component specs, revisions, byte sizes, and SHA-256 digests come from
 * [ModelScopeClient] (`downloadByDefault == false`), keeping one authoritative manifest.
 */
internal object QwenImage21EditPackDownloader {

    data class Progress(
        val fileIndex: Int,
        val fileCount: Int,
        val relativePath: String,
        val downloadedBytes: Long,
        val totalBytes: Long
    )

    internal fun optionalEditComponents(
        client: ModelScopeClient = ModelScopeClient()
    ): List<ImageEngineBundleComponentSpec> {
        val model = client.recommendedModels()
            .firstOrNull { it.id == QWEN_IMAGE_21_DMD2_Q4_RECOMMENDATION_ID }
            ?: error("推荐目录中未找到 Qwen-Image-2.1 DMD2 包定义。")
        val bundle = model.imageEngineBundle
            ?: error("Qwen-Image-2.1 DMD2 缺少引擎包定义。")
        val optional = bundle.components.filterNot { it.downloadByDefault }
        require(optional.isNotEmpty()) { "未找到可选编辑组件清单。" }
        optional.forEach { spec ->
            require(spec.provider == ModelRepositoryProvider.HUGGING_FACE) {
                "不支持的编辑组件来源：${spec.provider}"
            }
            require(!spec.sha256.isNullOrBlank() && spec.expectedSizeBytes != null && spec.expectedSizeBytes!! > 0L) {
                "编辑组件缺少校验和或文件大小：${spec.relativePath}"
            }
        }
        return optional
    }

    internal suspend fun downloadMissing(
        bundleRoot: File,
        components: List<ImageEngineBundleComponentSpec> = optionalEditComponents(),
        urlsFor: (ImageEngineBundleComponentSpec) -> List<String> = ::resolveUrls,
        onProgress: (Progress) -> Unit = {}
    ): Int {
        val canonicalRoot = bundleRoot.canonicalFile
        require(canonicalRoot.isDirectory) { "模型包目录不存在：$bundleRoot" }
        val has8bEncoder = File(canonicalRoot, "text_encoder/llm.mnn.weight").isFile
        val has4bEncoder = File(canonicalRoot, "text_encoder_4b/llm.mnn.weight").isFile &&
            File(canonicalRoot, "text_encoder_4b/proj_4b_to_8b.bin").isFile
        require(has8bEncoder || !has4bEncoder) {
            "当前模型包为 4B 文本编码器，官方可选编辑组件仅匹配标准 8B text_encoder/ 目录。"
        }

        val totalBytes = components.sumOf { it.expectedSizeBytes ?: 0L }.coerceAtLeast(1L)
        var completedBytes = 0L
        var downloadedCount = 0

        components.forEachIndexed { index, spec ->
            currentCoroutineContext().ensureActive()
            val expectedBytes = requireNotNull(spec.expectedSizeBytes)
            val expectedSha = requireNotNull(spec.sha256).lowercase(Locale.ROOT)
            val target = safeDescendant(canonicalRoot, spec.relativePath)
                ?: error("非法的组件相对路径：${spec.relativePath}")
            if (matchesDigestAndSize(target, expectedBytes, expectedSha)) {
                completedBytes += expectedBytes
                onProgress(
                    Progress(index + 1, components.size, spec.relativePath, completedBytes, totalBytes)
                )
                return@forEachIndexed
            }

            target.parentFile?.let { parent ->
                if (!parent.isDirectory && !parent.mkdirs()) {
                    throw IOException("无法创建编辑组件目录：${parent.name}")
                }
            }
            val tmpFile = File(target.parentFile, ".${target.name}.download.tmp")
            if (tmpFile.exists()) tmpFile.delete()
            var transferred = 0L
            try {
                val candidateUrls = urlsFor(spec).filter { it.isNotBlank() }.distinct()
                require(candidateUrls.isNotEmpty()) { "编辑组件缺少可用下载地址：${spec.relativePath}" }
                var lastError: Throwable? = null
                var succeeded = false
                for (candidateUrl in candidateUrls) {
                    currentCoroutineContext().ensureActive()
                    if (tmpFile.exists()) tmpFile.delete()
                    transferred = 0L
                    try {
                        downloadAndVerify(
                            url = candidateUrl,
                            tmpFile = tmpFile,
                            expectedBytes = expectedBytes,
                            expectedSha256 = expectedSha,
                            onBytes = { bytes ->
                                transferred = bytes
                                onProgress(
                                    Progress(
                                        fileIndex = index + 1,
                                        fileCount = components.size,
                                        relativePath = spec.relativePath,
                                        downloadedBytes = completedBytes + bytes,
                                        totalBytes = totalBytes
                                    )
                                )
                            }
                        )
                        succeeded = true
                        break
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        tmpFile.delete()
                        lastError = error
                    }
                }
                if (!succeeded) {
                    throw lastError ?: IOException("下载编辑组件失败：${spec.relativePath}")
                }
                currentCoroutineContext().ensureActive()
                moveAtomically(tmpFile, target)
                completedBytes += expectedBytes
                downloadedCount += 1
            } catch (cancelled: CancellationException) {
                tmpFile.delete()
                throw cancelled
            } catch (error: Throwable) {
                tmpFile.delete()
                throw error
            }
            if (transferred != expectedBytes) {
                throw IOException("编辑组件下载不完整：${spec.relativePath}")
            }
        }
        return downloadedCount
    }

    // Align with DEFAULT_HUGGING_FACE_ENDPOINTS in :core:download (mirror first, upstream fallback).
    private fun resolveUrls(spec: ImageEngineBundleComponentSpec): List<String> = listOf(
        "https://hf-mirror.com/${spec.repoId}/resolve/${spec.revision}/${spec.fileName}",
        "https://huggingface.co/${spec.repoId}/resolve/${spec.revision}/${spec.fileName}"
    )

    private suspend fun downloadAndVerify(
        url: String,
        tmpFile: File,
        expectedBytes: Long,
        expectedSha256: String,
        onBytes: (Long) -> Unit
    ) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            requestMethod = "GET"
            setRequestProperty("Accept", "application/octet-stream")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("下载编辑组件失败（HTTP $code）")
            }
            val contentLength = connection.contentLengthLong
            if (contentLength > 0L && contentLength != expectedBytes) {
                throw IOException("编辑组件大小不符：预期 $expectedBytes，实际 $contentLength")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            val buf = ByteArray(64 * 1024)
            connection.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > expectedBytes) {
                            throw IOException("编辑组件超出预期大小：$expectedBytes")
                        }
                        digest.update(buf, 0, read)
                        output.write(buf, 0, read)
                        onBytes(total)
                    }
                    output.fd.sync()
                }
            }
            if (total != expectedBytes) {
                throw IOException("编辑组件大小不符：预期 $expectedBytes，实际 $total")
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (actualSha != expectedSha256) {
                throw IOException("编辑组件 SHA-256 校验失败：${tmpFile.name}")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun moveAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun matchesDigestAndSize(file: File, expectedBytes: Long, expectedSha256: String): Boolean {
        if (!file.isFile || !file.canRead() || file.length() != expectedBytes) return false
        return runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(64 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    digest.update(buf, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) } == expectedSha256
        }.getOrDefault(false)
    }

    private fun safeDescendant(canonicalRoot: File, relativePath: String): File? {
        if (relativePath.isBlank() || relativePath.startsWith('/') ||
            Regex("^[A-Za-z]:").containsMatchIn(relativePath) ||
            relativePath.split('/', '\\').any { it.isBlank() || it == "." || it == ".." }
        ) return null
        val candidate = runCatching {
            File(canonicalRoot, relativePath.replace('/', File.separatorChar)).canonicalFile
        }.getOrNull() ?: return null
        return candidate.takeIf { it.path.startsWith(canonicalRoot.path + File.separator) }
    }
}
