package com.muyuchat.mca

import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import com.muyuchat.core.download.DownloadTaskSnapshot
import java.io.File
import kotlinx.coroutines.CancellationException

/**
 * Accelerator selection and fallback orchestration of the update flow (SP-UPDATE-ACCEL).
 *
 * The [AppUpdateOwner] keeps the check/download/install lifecycles and their state writes; this
 * class owns the accelerator-specific policy those jobs call: measure and pick a line, order the
 * attempts (direct first for the API, measured asset lines first for the APK), and downgrade a line
 * that fails during real traffic before re-measuring. The user-visible accelerator fields are
 * published here because they are the state of that selection, not of the install lifecycle.
 *
 * The single measurement authority is [GitHubAcceleratorProber]; this class never duplicates its
 * ranking or cold-list rules, it only consumes the selection functions from
 * `GitHubAcceleratorProbeResult.kt`.
 */
internal class AppUpdateAcceleratorFallback(
    private val port: AppUpdatePort,
    private val client: GitHubReleaseClient,
    private val downloader: AppUpdateDownloader,
    private val prober: GitHubAcceleratorProber,
    private val preferences: SharedPreferences
) {
    /**
     * Update check order required by SP-UPDATE-ACCEL: **direct official API first**, then the fastest
     * measured API line (cache first). A line that fails during this check is downgraded and the
     * sweep re-runs before the next attempt, bounded by
     * [GITHUB_ACCELERATOR_API_PROBE_ATTEMPTS] accelerated attempts.
     */
    internal suspend fun fetchRelease(etag: String?): GitHubReleaseFetchResult {
        var lastError: Exception? = null
        try {
            return client.fetchLatest(etag, listOf(GITHUB_RELEASE_API_URL))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            lastError = error
            Log.i(APP_UPDATE_ACCEL_LOG_TAG, "api direct failed: ${error.javaClass.simpleName}")
        }
        var ranked = prober.rankedApi()
        var acceleratedAttempts = 0
        while (acceleratedAttempts < GITHUB_ACCELERATOR_API_PROBE_ATTEMPTS) {
            // The pure order (direct first, then the fastest accepted line) is the single definition
            // of the fallback sequence; the direct entry was already attempted above, so only the
            // scheduled line is executed here.
            val line = ranked.firstOrNull { it.ok } ?: break
            val endpoint = apiEndpointOrder(GITHUB_RELEASE_API_URL, ranked)
                .getOrNull(1)
                ?: break
            acceleratedAttempts++
            try {
                val result = client.fetchLatest(etag, listOf(endpoint))
                prober.markRuntimeSuccess(line)
                Log.i(
                    APP_UPDATE_ACCEL_LOG_TAG,
                    "api line=${line.label} ok speedBps=${line.speedBytesPerSecond} " +
                        "attempt=$acceleratedAttempts"
                )
                return result
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lastError = error
                Log.i(
                    APP_UPDATE_ACCEL_LOG_TAG,
                    "api line=${line.label} failed attempt=$acceleratedAttempts " +
                        "reason=${error.javaClass.simpleName}"
                )
                prober.markRuntimeFailure(line)
                ranked = prober.rankedApi(forceRefresh = true)
            }
        }
        val noCandidate = selectionOf(ranked) as? GitHubAcceleratorSelection.NoCandidate
        throw IllegalArgumentException(
            buildString {
                append(lastError?.message ?: "GitHub 更新检查失败。")
                noCandidate?.let { append(" ").append(it.reason) }
            }
        )
    }

    /**
     * APK download order required by SP-UPDATE-ACCEL: **best measured asset line -> second line ->
     * direct**. A line that fails mid-download is downgraded ([GitHubAcceleratorProber.markRuntimeFailure])
     * and the remaining lines are re-measured before the next attempt, so the fallback never repeats
     * the line that just failed. Size / SHA-256 are re-checked inside
     * [AppUpdateDownloader.download], so a line change cannot weaken verification.
     */
    internal suspend fun downloadApk(
        candidate: AppUpdateCandidate,
        asset: GitHubReleaseAsset,
        expectedSha256: String,
        updatesDirectory: File,
        onProgress: (DownloadTaskSnapshot) -> Unit
    ): File {
        val directUrl = asset.downloadUrl
        var ranking = prober.rankedAsset(directUrl)
        var lastError: Throwable? = null
        var acceleratedAttempts = 0
        while (true) {
            val line = if (acceleratedAttempts < GITHUB_ACCELERATOR_ASSET_PROBE_ATTEMPTS) {
                ranking.firstOrNull { probe -> probe.ok }
            } else {
                null
            }
            if (line != null) acceleratedAttempts++
            publishLine(line)
            val url = line?.let { probe -> accelerate(directUrl, probe.accelerator) } ?: directUrl
            try {
                val file = downloader.download(
                    candidate = candidate,
                    expectedSha256 = expectedSha256,
                    updatesDirectory = updatesDirectory,
                    downloadUrls = listOf(url),
                    onProgress = onProgress
                )
                if (line != null) prober.markRuntimeSuccess(line)
                return file
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
                if (line == null) break
                prober.markRuntimeFailure(line)
                ranking = prober.rankedAsset(directUrl, forceRefresh = true)
            }
        }
        throw checkNotNull(lastError) { "更新 APK 下载失败。" }
    }

    /**
     * Settings -> 更新与关于 "重新测速": measures every catalog line for both channels and publishes
     * the fastest asset line. The API channel is measured too because the release-check fallback
     * consumes it; the visible line is the asset one, which is the channel a download actually uses.
     * SP-UPDATE-COLD: an explicit user request always forces DEEP -- cold lines are measured again
     * instead of being skipped behind the user's back.
     */
    internal suspend fun recheck(candidateProvider: () -> AppUpdateCandidate?) {
        port.updateUiState { state ->
            state.copy(
                appUpdate = state.appUpdate.copy(
                    acceleratorProbing = true,
                    acceleratorFailure = null
                )
            )
        }
        try {
            val now = System.currentTimeMillis()
            val assetUrl = candidateProvider()?.apkAsset?.downloadUrl
                ?: cachedLatestAssetUrl()
            prober.rankedApi(
                forceRefresh = true,
                mode = GitHubAcceleratorProbeMode.DEEP
            )
            val assetRanking = assetUrl
                ?.let { url ->
                    prober.rankedAsset(
                        url,
                        forceRefresh = true,
                        mode = GitHubAcceleratorProbeMode.DEEP
                    )
                }
                .orEmpty()
            val best = assetRanking.firstOrNull { probe -> probe.ok }
            val failure = when {
                assetUrl == null -> "没有可测速的 APK 资产，请先检查更新。"
                best == null -> acceleratorNoCandidateReason(assetRanking)
                else -> null
            }
            port.updateUiState { state ->
                state.copy(
                    appUpdate = state.appUpdate.copy(
                        acceleratorLabel = best?.label.orEmpty(),
                        acceleratorIsDirect = false,
                        acceleratorSpeedBytesPerSecond = best?.speedBytesPerSecond ?: 0L,
                        acceleratorCheckedAtMillis = now,
                        acceleratorProbing = false,
                        acceleratorFailure = failure,
                        acceleratorColdCount = prober.coldSet().size,
                        message = if (failure == null) state.appUpdate.message else "测速失败：$failure"
                    )
                )
            }
            if (failure != null) Log.w(APP_UPDATE_ACCEL_LOG_TAG, "recheck failed: $failure")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            port.updateUiState { state ->
                state.copy(
                    appUpdate = state.appUpdate.copy(
                        acceleratorProbing = false,
                        acceleratorCheckedAtMillis = System.currentTimeMillis(),
                        acceleratorFailure = error.message ?: "测速失败。",
                        acceleratorColdCount = prober.coldSet().size
                    )
                )
            }
        }
    }

    /** Publishes which line the flow is about to use; `null` means the direct connection. */
    private fun publishLine(line: GitHubAcceleratorProbeResult?) {
        val now = System.currentTimeMillis()
        port.updateUiState { state ->
            state.copy(
                appUpdate = state.appUpdate.copy(
                    acceleratorLabel = line?.label.orEmpty(),
                    acceleratorIsDirect = line == null,
                    acceleratorSpeedBytesPerSecond = line?.speedBytesPerSecond ?: 0L,
                    acceleratorCheckedAtMillis = now,
                    acceleratorProbing = false,
                    acceleratorFailure = null,
                    acceleratorColdCount = prober.coldSet().size
                )
            )
        }
    }

    /** Asset URL of the cached latest release, for measuring before a fresh check has completed. */
    private fun cachedLatestAssetUrl(): String? = runCatching {
        val raw = preferences.getString(APP_UPDATE_RELEASE_JSON_KEY, null)
            ?.takeIf(String::isNotBlank)
            ?: return null
        val release = parseGitHubReleaseJson(raw)
        selectReleaseApkAsset(release.assets, Build.SUPPORTED_ABIS.toList())?.downloadUrl
    }.getOrNull()
}
