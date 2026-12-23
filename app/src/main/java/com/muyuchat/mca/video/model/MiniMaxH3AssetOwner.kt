package com.muyuchat.mca.video.model

import com.muyuchat.core.download.RemoteModelFile
import com.muyuchat.core.download.ResumableDownloader
import com.muyuchat.core.video.contract.MiniMaxH3AssetPhase
import com.muyuchat.core.video.contract.MiniMaxH3AssetPort
import com.muyuchat.core.video.contract.MiniMaxH3AssetState
import com.muyuchat.core.video.contract.MiniMaxH3ComponentState
import java.io.File
import java.util.Locale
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
 * Process-scoped acquisition owner for the optional MiniMax-H3 audiovisual pack.
 *
 * Writes under `files/video_models/minimax-h3/`, verifies exact byte sizes and pinned SHA-256
 * hashes, supports HTTP range resume via [ResumableDownloader], and never restricts availability
 * by chipset, model name, or validation profile.
 */
class MiniMaxH3AssetOwner(
    private val root: File,
    private val scope: CoroutineScope,
    private val downloader: VideoModelAssetDownloader = VideoModelAssetDownloader { remote, temp, final, onProgress ->
        ResumableDownloader().download(remote, temp, final, onProgress)
    },
    private val availableSpaceBytes: () -> Long? = {
        runCatching {
            val probe = if (root.exists()) root else (root.parentFile ?: root)
            probe.usableSpace.takeIf { it > 0L }
        }.getOrNull()
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MiniMaxH3AssetPort {

    private val components = MiniMaxH3Profiles.COMPONENTS
    private val totalBytes = MiniMaxH3Profiles.totalBytes()
    private val state = MutableStateFlow(initialState())
    private var job: Job? = null

    override fun observe(): Flow<MiniMaxH3AssetState> = state.asStateFlow()

    @Synchronized
    override fun refresh() {
        if (job?.isActive == true) return
        job = scope.launch(ioDispatcher) {
            try {
                state.value = inspect()
            } catch (cancelled: CancellationException) {
                state.value = cancelledState()
                throw cancelled
            } catch (failure: Throwable) {
                state.value = failedState(failure)
            } finally {
                synchronized(this@MiniMaxH3AssetOwner) { job = null }
            }
        }
    }

    @Synchronized
    override fun download() {
        if (job?.isActive == true) return
        job = scope.launch(ioDispatcher) {
            try {
                downloadInternal()
            } catch (cancelled: CancellationException) {
                state.value = cancelledState()
                throw cancelled
            } catch (failure: Throwable) {
                state.value = failedState(failure)
            } finally {
                synchronized(this@MiniMaxH3AssetOwner) { job = null }
            }
        }
    }

    @Synchronized
    override fun cancel() {
        job?.takeIf { it.isActive }?.cancel()
    }

    override fun installedLoraPath(recipeId: String): String? {
        val role = MiniMaxH3Recipe.fromId(recipeId).loraRole
        return File(root, MiniMaxH3Profiles.component(role).relativePath)
            .takeIf { it.isFile }?.absolutePath
    }

    override fun installedStyleLoraPath(styleId: String): String? =
        MiniMaxH3Profiles.resolveStyleLoraFile(root, styleId)?.absolutePath

    override fun deleteOptionalComponent(componentId: String): Boolean {
        val component = components.firstOrNull { it.role.name == componentId && !it.required } ?: return false
        val target = File(root, component.relativePath)
        val marker = shaMarkerFile(target)
        val part = partialFileFor(component)
        var removed = false
        if (target.isFile && target.delete()) removed = true
        if (marker.isFile) marker.delete()
        if (part.isFile) part.delete()
        if (removed) refresh()
        return removed
    }

    private suspend fun inspect(): MiniMaxH3AssetState {
        state.value = state.value.copy(
            phase = MiniMaxH3AssetPhase.CHECKING,
            message = "正在检查 MiniMax-H3 组件完整性…",
        )
        val rows = components.map { component ->
            currentCoroutineContext().ensureActive()
            val file = File(root, component.relativePath)
            val present = file.isFile
            val sizeOk = present && file.length() == component.sizeBytes
            // Fast check for refresh: size match proves readiness only after SHA marker or download.
            val marker = shaMarkerFile(file)
            val markerMatches = sizeOk && marker.isFile &&
                runCatching { marker.readText(Charsets.UTF_8).trim() }.getOrNull()
                    .equals(component.sha256, ignoreCase = true)
            val verified = if (markerMatches) {
                true
            } else if (sizeOk) {
                val ok = VideoModelAssetVerifier.sha256Of(file).equals(component.sha256, ignoreCase = true)
                if (ok) runCatching { marker.writeText(component.sha256, Charsets.UTF_8) }
                ok
            } else {
                false
            }
            val detail = when {
                verified -> "已校验"
                present -> "大小或校验不符（${formatBytes(file.length())}）"
                else -> "缺失（${formatBytes(component.sizeBytes)}）"
            }
            MiniMaxH3ComponentState(
                id = component.role.name,
                label = component.label,
                relativePath = component.relativePath,
                expectedBytes = component.sizeBytes,
                required = component.required,
                present = present,
                verified = verified,
                detail = detail,
            )
        }
        val verifiedBytes = rows.filter { it.verified }.sumOf { it.expectedBytes }
        val allPresentVerified = rows.all { it.verified }
        val requiredReady = rows.filter { it.required }.all { it.verified }
        val phase = if (requiredReady) MiniMaxH3AssetPhase.READY else MiniMaxH3AssetPhase.MISSING
        val message = when {
            allPresentVerified -> "全部 MiniMax-H3 组件（含音频与 HyperFlow 8 步）已校验就绪。"
            requiredReady -> "核心组件与 Turbo 4 步 rank-64 已就绪，可选组件仍可补全。"
            else -> "尚有 ${rows.count { !it.verified }} 个组件缺失或待校验。"
        }
        return MiniMaxH3AssetState(
            phase = phase,
            components = rows,
            downloadedBytes = verifiedBytes,
            totalBytes = totalBytes,
            message = message,
        )
    }

    private suspend fun downloadInternal() {
        val current = inspect()
        val verifiedPaths = current.components.filter { it.verified }.mapTo(mutableSetOf()) { it.relativePath }
        val needed = components.filter { it.relativePath !in verifiedPaths }
        if (needed.isEmpty()) {
            state.value = current
            return
        }
        val requiredBytes = needed.sumOf { component ->
            val partial = partialFileFor(component)
            val existing = partial.takeIf { it.isFile }?.length() ?: 0L
            (component.sizeBytes - existing).coerceAtLeast(0L)
        }
        availableSpaceBytes()?.let { free ->
            val margin = MiniMaxH3Profiles.MIN_REQUIRED_FREE_MARGIN_BYTES
            if (free < requiredBytes + margin) {
                state.value = failedState(
                    IllegalStateException("存储空间不足，仍需约 ${formatBytes(requiredBytes + margin - free)}。"),
                    code = "DISK_FULL",
                )
                return
            }
        }
        var completedBytes = current.components.filter { it.verified }.sumOf { it.expectedBytes }
        val mutableRows = current.components.toMutableList()
        for (component in needed) {
            currentCoroutineContext().ensureActive()
            val remote = remoteFor(component)
            val finalFile = File(root, component.relativePath)
            finalFile.parentFile?.mkdirs()
            val tempFile = partialFileFor(component)
            state.value = MiniMaxH3AssetState(
                phase = MiniMaxH3AssetPhase.DOWNLOADING,
                components = mutableRows.toList(),
                downloadedBytes = completedBytes,
                totalBytes = totalBytes,
                message = "正在下载 ${component.label}…",
            )
            downloader.download(remote, tempFile, finalFile) { snapshot ->
                val sum = (completedBytes + snapshot.downloadedBytes).coerceIn(0L, totalBytes)
                state.update {
                    it.copy(
                        phase = MiniMaxH3AssetPhase.DOWNLOADING,
                        downloadedBytes = sum,
                        message = "正在下载 ${component.label}…",
                    )
                }
            }
            currentCoroutineContext().ensureActive()
            state.update {
                it.copy(
                    phase = MiniMaxH3AssetPhase.VERIFYING,
                    message = "正在校验 ${component.label} SHA-256…",
                )
            }
            if (!finalFile.isFile || finalFile.length() != component.sizeBytes ||
                !VideoModelAssetVerifier.sha256Of(finalFile).equals(component.sha256, ignoreCase = true)
            ) {
                finalFile.delete()
                shaMarkerFile(finalFile).delete()
                state.value = failedState(
                    IllegalStateException("${component.label} 校验未通过，请重试。"),
                    code = "MODEL_CHECKSUM_MISMATCH",
                )
                return
            }
            runCatching { shaMarkerFile(finalFile).writeText(component.sha256, Charsets.UTF_8) }
            completedBytes += component.sizeBytes
            val idx = mutableRows.indexOfFirst { it.relativePath == component.relativePath }
            if (idx >= 0) {
                mutableRows[idx] = mutableRows[idx].copy(present = true, verified = true, detail = "已校验")
            }
        }
        state.value = MiniMaxH3AssetState(
            phase = MiniMaxH3AssetPhase.READY,
            components = mutableRows.toList(),
            downloadedBytes = completedBytes,
            totalBytes = totalBytes,
            message = "全部 MiniMax-H3 组件已下载并通过 SHA-256 校验。",
        )
    }

    private fun remoteFor(component: MiniMaxH3Component): RemoteModelFile = RemoteModelFile(
        repoId = component.repoId,
        revision = component.revision,
        path = component.remotePath,
        name = component.relativePath.substringAfterLast('/'),
        sizeBytes = component.sizeBytes,
        sha256 = component.sha256,
        license = component.license,
        downloadUrl = component.downloadUrl,
        provider = component.provider,
        relativePath = component.relativePath,
    )

    private fun partialFileFor(component: MiniMaxH3Component): File {
        val target = File(root, component.relativePath)
        return File(target.parentFile, ".${target.name}.part")
    }

    private fun shaMarkerFile(target: File): File =
        File(target.parentFile, ".${target.name}.sha256")

    private fun initialState(): MiniMaxH3AssetState = MiniMaxH3AssetState(
        phase = MiniMaxH3AssetPhase.UNKNOWN,
        components = components.map {
            MiniMaxH3ComponentState(
                id = it.role.name,
                label = it.label,
                relativePath = it.relativePath,
                expectedBytes = it.sizeBytes,
                required = it.required,
            )
        },
        totalBytes = totalBytes,
    )

    private fun cancelledState(): MiniMaxH3AssetState = state.value.copy(
        phase = MiniMaxH3AssetPhase.CANCELLED,
        message = "已取消 MiniMax-H3 下载；已下载的分片会保留供下次续传。",
        errorCode = null,
    )

    private fun failedState(failure: Throwable, code: String? = null): MiniMaxH3AssetState = state.value.copy(
        phase = MiniMaxH3AssetPhase.FAILED,
        message = failure.message ?: failure.javaClass.simpleName,
        errorCode = code ?: "DOWNLOAD_FAILED",
    )

    private fun formatBytes(bytes: Long): String {
        val gib = bytes / (1024.0 * 1024.0 * 1024.0)
        return if (gib >= 1.0) String.format(Locale.US, "%.2f GB", gib)
        else String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
    }
}
