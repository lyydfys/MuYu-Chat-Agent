package com.muyuchat.mca.video.model

import com.muyuchat.core.download.ModelRepositoryProvider
import com.muyuchat.core.download.RemoteModelFile
import com.muyuchat.core.download.ResumableDownloader
import com.muyuchat.core.download.huggingFacePreferredTransferUrl
import com.muyuchat.core.video.contract.VideoRifeAssetPhase
import com.muyuchat.core.video.contract.VideoRifeAssetPort
import com.muyuchat.core.video.contract.VideoRifeAssetState
import com.muyuchat.mca.video.codec.VideoFrameInterpolationMath
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Process-scoped downloader for the optional MIT Practical-RIFE v4.22 lite FP16 ONNX model
 * (`9,834,707` B). Routes Hugging Face resolution through the app-wide
 * [huggingFacePreferredTransferUrl] (`hf-mirror.com`), supports HTTP range resume via
 * [ResumableDownloader], and verifies both exact byte length and pinned SHA-256 before moving the
 * file into place.
 */
class VideoRifeAssetOwner(
    private val modelRoot: File,
    private val scope: CoroutineScope,
    private val downloader: VideoModelAssetDownloader = VideoModelAssetDownloader { remote, temp, final, onProgress ->
        ResumableDownloader().download(remote, temp, final, onProgress)
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : VideoRifeAssetPort {

    private val expectedBytes = VideoFrameInterpolationMath.MODEL_EXPECTED_BYTES
    private val expectedSha256 = VideoFrameInterpolationMath.MODEL_SHA256
    private val state = MutableStateFlow(
        VideoRifeAssetState(
            phase = VideoRifeAssetPhase.UNKNOWN,
            totalBytes = expectedBytes,
        ),
    )
    private var job: Job? = null

    override fun observe(): Flow<VideoRifeAssetState> = state.asStateFlow()

    @Synchronized
    override fun refresh() {
        if (job?.isActive == true) return
        val target = VideoFrameInterpolationMath.modelFileUnder(modelRoot)
        state.value = if (target.isFile && target.length() == expectedBytes) {
            VideoRifeAssetState(
                phase = VideoRifeAssetPhase.READY,
                downloadedBytes = expectedBytes,
                totalBytes = expectedBytes,
            )
        } else {
            VideoRifeAssetState(
                phase = VideoRifeAssetPhase.MISSING,
                downloadedBytes = 0L,
                totalBytes = expectedBytes,
            )
        }
    }

    @Synchronized
    override fun download() {
        if (job?.isActive == true) return
        job = scope.launch(ioDispatcher) {
            try {
                downloadInternal()
            } catch (cancelled: CancellationException) {
                refresh()
                throw cancelled
            } catch (failure: Throwable) {
                state.value = VideoRifeAssetState(
                    phase = VideoRifeAssetPhase.FAILED,
                    downloadedBytes = 0L,
                    totalBytes = expectedBytes,
                    message = failure.message ?: failure.javaClass.simpleName,
                )
            } finally {
                synchronized(this@VideoRifeAssetOwner) { job = null }
            }
        }
    }

    private suspend fun downloadInternal() {
        val target = VideoFrameInterpolationMath.modelFileUnder(modelRoot)
        if (target.isFile && target.length() == expectedBytes &&
            VideoModelAssetVerifier.sha256Of(target).equals(expectedSha256, ignoreCase = true)
        ) {
            state.value = VideoRifeAssetState(
                phase = VideoRifeAssetPhase.READY,
                downloadedBytes = expectedBytes,
                totalBytes = expectedBytes,
            )
            return
        }
        target.parentFile?.mkdirs()
        val tempFile = File(target.parentFile, ".rife422lite_fp16.onnx.part")
        val remote = remoteFile()
        state.value = VideoRifeAssetState(
            phase = VideoRifeAssetPhase.DOWNLOADING,
            downloadedBytes = tempFile.takeIf { it.isFile }?.length()?.coerceIn(0L, expectedBytes) ?: 0L,
            totalBytes = expectedBytes,
        )
        downloader.download(remote, tempFile, target) { snapshot ->
            state.update {
                it.copy(
                    phase = VideoRifeAssetPhase.DOWNLOADING,
                    downloadedBytes = snapshot.downloadedBytes.coerceIn(0L, expectedBytes),
                )
            }
        }
        currentCoroutineContext().ensureActive()
        state.value = VideoRifeAssetState(
            phase = VideoRifeAssetPhase.VERIFYING,
            downloadedBytes = expectedBytes,
            totalBytes = expectedBytes,
        )
        if (!target.isFile || target.length() != expectedBytes ||
            !VideoModelAssetVerifier.sha256Of(target).equals(expectedSha256, ignoreCase = true)
        ) {
            target.delete()
            state.value = VideoRifeAssetState(
                phase = VideoRifeAssetPhase.FAILED,
                downloadedBytes = 0L,
                totalBytes = expectedBytes,
                message = "补帧权重 SHA-256 校验未通过",
            )
            return
        }
        state.value = VideoRifeAssetState(
            phase = VideoRifeAssetPhase.READY,
            downloadedBytes = expectedBytes,
            totalBytes = expectedBytes,
        )
    }

    internal fun remoteFile(): RemoteModelFile {
        val source = VideoFrameInterpolationMath.MODEL_SOURCE_URL
        val rest = source.substringAfter("huggingface.co/")
        val revision = rest.substringAfter("/resolve/").substringBefore('/')
        val path = rest.substringAfter("/resolve/").substringAfter('/')
        return RemoteModelFile(
            repoId = rest.substringBefore("/resolve/"),
            revision = revision,
            path = path,
            name = path.substringAfterLast('/'),
            sizeBytes = expectedBytes,
            sha256 = expectedSha256,
            license = "MIT (Practical-RIFE v4.22 lite)",
            downloadUrl = huggingFacePreferredTransferUrl(source),
            provider = ModelRepositoryProvider.HUGGING_FACE,
            relativePath = VideoFrameInterpolationMath.MODEL_RELATIVE_PATH,
        )
    }
}
