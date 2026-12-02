package com.muyuchat.mca

import com.muyuchat.core.download.DownloadTaskSnapshot
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Verifies and downloads the release APK (SP-FAST-UPDATE).
 *
 * The download input is an **ordered candidate line plan** ([AppUpdateDownloadLine]), not a list of
 * bare URLs: the plan carries the phase-2 throughput order from `GitHubAcceleratorProber` and the
 * `supportsRange` flag that decides which lines may source chunks. The actual transfer is
 * [AppUpdateParallelDownloader]'s cross-line sharding; this class owns the contract around it:
 *
 * - trusted GitHub URL only (accelerated or direct),
 * - safe asset file name inside the update directory,
 * - exact expected size,
 * - SHA-256 from the Release digest, checked after assembly; a mismatch deletes the file and
 *   refuses to complete, so a bad line can only cost time, never integrity,
 * - the existing already-downloaded-file fast path.
 *
 * The CDN resolver still applies to the direct GitHub URL (`.../releases/download/...` redirects to
 * the artifact CDN): that is the same upstream file through a different route, not an accelerator
 * line, so it replaces the direct entry only.
 */
internal class AppUpdateDownloader(
    private val cdnResolver: GitHubAssetCdnResolver = GitHubAssetCdnResolver(),
    private val parallelDownloader: AppUpdateParallelDownloader = AppUpdateParallelDownloader()
) {
    suspend fun download(
        candidate: AppUpdateCandidate,
        expectedSha256: String,
        updatesDirectory: File,
        lines: List<AppUpdateDownloadLine>,
        onProgress: (DownloadTaskSnapshot) -> Unit = {},
        onStats: (AppUpdateDownloadStats) -> Unit = {},
        onNotice: (String) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val asset = requireNotNull(candidate.apkAsset) { "当前设备没有可用的 APK 资产。" }
        require(SAFE_ASSET_NAME.matches(asset.name)) { "更新 APK 文件名不安全。" }
        require(isTrustedGitHubDownloadUrl(asset.downloadUrl)) { "更新 APK 地址不是受信任的 GitHub 地址。" }
        val sha256 = requireNotNull(normalizeSha256OrNull(expectedSha256)) { "更新 APK 缺少有效 SHA-256。" }
        require(updatesDirectory.isDirectory || updatesDirectory.mkdirs()) { "无法创建更新目录。" }
        val finalFile = File(updatesDirectory, asset.name).canonicalFile
        require(finalFile.parentFile == updatesDirectory.canonicalFile) { "更新 APK 路径越界。" }
        if (finalFile.isFile && finalFile.length() == asset.sizeBytes && sha256File(finalFile) == sha256) {
            return@withContext finalFile
        }
        val tempFile = File(updatesDirectory, ".${asset.name}.part").canonicalFile
        val requested = prepareLines(asset, lines)
        require(requested.isNotEmpty()) { "更新 APK 没有可用的下载线路。" }
        require(requested.all { isTrustedGitHubDownloadUrl(it.url) }) {
            "更新 APK 地址不是受信任的 GitHub 地址。"
        }
        try {
            parallelDownloader.download(
                lines = requested,
                expectedBytes = asset.sizeBytes,
                tempFile = tempFile,
                finalFile = finalFile,
                onProgress = onProgress,
                onStats = onStats,
                onNotice = onNotice
            )
            require(finalFile.isFile && finalFile.length() == asset.sizeBytes) {
                "更新 APK 大小不匹配：${finalFile.length()} / ${asset.sizeBytes}"
            }
            if (sha256File(finalFile) != sha256) {
                // Never leave a corrupt file on disk: the Update state must not see READY_TO_INSTALL.
                finalFile.delete()
                error("更新 APK SHA-256 校验失败。")
            }
            finalFile
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            parallelDownloader.discard(tempFile)
            tempFile.delete()
            throw error
        }
    }

    /**
     * Normalizes the caller's plan: trims URLs, drops empty/duplicate entries, and resolves the
     * direct URL to the signed artifact CDN when available. The direct entry always stays last and
     * is marked non-Range: the direct GitHub host is not probe-measured and must never be assumed
     * shard-capable.
     */
    private fun prepareLines(
        asset: GitHubReleaseAsset,
        lines: List<AppUpdateDownloadLine>
    ): List<AppUpdateDownloadLine> {        val direct = asset.downloadUrl.trim()
        val provided = lines.ifEmpty {
            listOf(
                AppUpdateDownloadLine(
                    url = direct,
                    label = APP_UPDATE_DIRECT_LABEL,
                    supportsRange = false
                )
            )
        }
        // The API -> signed CDN redirect is only worth a network round trip when the plan has no
        // Range line at all: with a sharded plan the direct entry is never used. Resolving it
        // eagerly would cost up to the resolver's 15 s timeout before any shard starts.
        val resolveDirect = provided.none { it.supportsRange }
        return provided
            .map { line ->
                if (line.label == APP_UPDATE_DIRECT_LABEL && resolveDirect) {
                    val resolved = runCatching { cdnResolver.resolve(asset) }.getOrNull()
                    line.copy(url = resolved ?: direct, supportsRange = false, accelerator = null)
                } else {
                    line.copy(url = line.url.trim())
                }
            }
            .filter { it.url.isNotEmpty() }
            .distinctBy { it.url }
            .sortedBy { line -> if (line.label == APP_UPDATE_DIRECT_LABEL) 1 else 0 }
    }
}
