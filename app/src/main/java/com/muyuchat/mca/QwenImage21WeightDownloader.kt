package com.muyuchat.mca

import com.muyuchat.core.download.DownloadStatus
import com.muyuchat.core.download.ImageEngineBundleComponentRole
import com.muyuchat.core.download.ModelRepositoryProvider
import com.muyuchat.core.download.RemoteModelFile
import com.muyuchat.core.download.ResumableDownloader
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Downloads (or hard-link reuses from another installed bundle) one swappable Qwen-Image-2.1 DiT
 * weight file directly into an existing bundle root without touching `manifest.json` or re-fetching
 * the ~6.62 GB VAE + Qwen3-VL-8B + mmproj companions.
 */
internal object QwenImage21WeightDownloader {

    data class Result(
        val targetFile: File,
        val reusedFromLocal: Boolean,
        val alreadyInstalled: Boolean
    )

    data class Progress(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val statusMessage: String
    )

    internal suspend fun ensureInstalled(
        bundleRoot: File,
        spec: QwenImage21WeightSpec,
        reuseCandidateRoots: List<File> = emptyList(),
        downloader: ResumableDownloader = ResumableDownloader(),
        onProgress: (Progress) -> Unit = {}
    ): Result {
        val canonicalRoot = bundleRoot.canonicalFile
        require(canonicalRoot.isDirectory) { "模型包目录不存在：$bundleRoot" }
        val targetFile = File(canonicalRoot, spec.targetFileName).canonicalFile
        require(targetFile.path.startsWith(canonicalRoot.path + File.separator)) {
            "非法的权重目标路径：${spec.targetFileName}"
        }

        // 1. Check whether this bundle already has the exact verified weight file.
        QwenImage21WeightCatalog.resolveInstalledWeightFile(canonicalRoot, spec)?.let { existing ->
            if (ManagedImageComponentReuse.isVerifiedRegularFile(
                    existing,
                    spec.expectedSizeBytes,
                    spec.sha256
                )
            ) {
                onProgress(Progress(spec.expectedSizeBytes, spec.expectedSizeBytes, "权重已就绪，无需重复下载"))
                return Result(existing, reusedFromLocal = false, alreadyInstalled = true)
            }
        }

        // 2. Check other installed bundles for identical SHA-256 bytes (hard link = 0 extra bytes).
        if (reuseCandidateRoots.isNotEmpty()) {
            onProgress(Progress(0L, spec.expectedSizeBytes, "正在检查本地已有权重以便直接复用…"))
            val reused = ManagedImageComponentReuse.tryReuseComponent(
                bundleRoots = reuseCandidateRoots,
                expectedSizeBytes = spec.expectedSizeBytes,
                expectedSha256 = spec.sha256,
                targetFile = targetFile
            )
            if (reused != null) {
                onProgress(Progress(reused, spec.expectedSizeBytes, "已通过硬链接复用本地同名权重（零额外空间）"))
                return Result(targetFile, reusedFromLocal = true, alreadyInstalled = false)
            }
        }

        // 3. Download single DiT weight with HTTP Range resume and mirror fallback.
        val tempFile = File(canonicalRoot, ".${spec.targetFileName}.part")
        val stagingFile = File(canonicalRoot, ".${spec.targetFileName}.staging")
        val candidates = resolveCandidateUrls(spec)
        require(candidates.isNotEmpty()) { "权重缺少可用下载地址：${spec.label}" }
        var lastError: Throwable? = null
        for ((index, url) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val remote = RemoteModelFile(
                repoId = spec.repoId,
                revision = spec.revision,
                path = spec.remoteFileName,
                name = spec.remoteFileName.substringAfterLast('/'),
                sizeBytes = spec.expectedSizeBytes,
                sha256 = spec.sha256,
                downloadUrl = url,
                provider = spec.provider,
                bundleRole = ImageEngineBundleComponentRole.DIFFUSION,
                relativePath = spec.targetFileName
            )
            try {
                downloader.download(remote, tempFile, stagingFile) { snapshot ->
                    val msg = if (snapshot.status == DownloadStatus.DONE) {
                        "正在校验 SHA-256…"
                    } else {
                        "正在下载 ${spec.shortLabel}"
                    }
                    onProgress(
                        Progress(
                            downloadedBytes = snapshot.downloadedBytes,
                            totalBytes = spec.expectedSizeBytes,
                            statusMessage = msg
                        )
                    )
                }
                currentCoroutineContext().ensureActive()
                if (!ManagedImageComponentReuse.isVerifiedRegularFile(
                        stagingFile,
                        spec.expectedSizeBytes,
                        spec.sha256
                    )
                ) {
                    stagingFile.delete()
                    throw IOException("权重校验失败（大小或 SHA-256 不符）：${spec.shortLabel}")
                }
                moveAtomically(stagingFile, targetFile)
                tempFile.delete()
                onProgress(Progress(spec.expectedSizeBytes, spec.expectedSizeBytes, "${spec.shortLabel} 下载并校验完成"))
                return Result(targetFile, reusedFromLocal = false, alreadyInstalled = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                stagingFile.delete()
                lastError = error
                if (index < candidates.lastIndex) {
                    // Only clear partial file when switching endpoints, because mirror/upstream
                    // ranges can differ in ETag or redirect semantics.
                    tempFile.delete()
                }
            }
        }
        throw lastError ?: IOException("下载权重失败：${spec.label}")
    }

    internal fun resolveCandidateUrls(spec: QwenImage21WeightSpec): List<String> = when (spec.provider) {
        ModelRepositoryProvider.MODELSCOPE -> listOf(
            "https://modelscope.cn/models/${spec.repoId}/resolve/${spec.revision}/${spec.remoteFileName}"
        )
        ModelRepositoryProvider.HUGGING_FACE -> listOf(
            "https://hf-mirror.com/${spec.repoId}/resolve/${spec.revision}/${spec.remoteFileName}",
            "https://huggingface.co/${spec.repoId}/resolve/${spec.revision}/${spec.remoteFileName}"
        )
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
}
