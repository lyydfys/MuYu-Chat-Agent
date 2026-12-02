package com.muyuchat.mca.debug

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.muyuchat.core.designsystem.McaTheme
import com.muyuchat.mca.APP_UPDATE_PREFERENCES
import com.muyuchat.mca.AppUpdateCandidate
import com.muyuchat.mca.AppUpdateDownloadStats
import com.muyuchat.mca.AppUpdateDownloader
import com.muyuchat.mca.AppUpdateParallelDownloader
import com.muyuchat.mca.GITHUB_RELEASE_API_URL
import com.muyuchat.mca.GitHubAcceleratorChannel
import com.muyuchat.mca.GitHubAcceleratorProbeMode
import com.muyuchat.mca.GitHubAcceleratorProbePhase
import com.muyuchat.mca.GitHubAcceleratorProbeResult
import com.muyuchat.mca.GitHubAcceleratorProber
import com.muyuchat.mca.GitHubReleaseClient
import com.muyuchat.mca.GitHubReleaseFetchResult
import com.muyuchat.mca.SharedPreferencesGitHubAcceleratorProbeCache
import com.muyuchat.mca.apiEndpointOrder
import com.muyuchat.mca.assetDownloadLines
import com.muyuchat.mca.buildAppUpdateCandidate
import com.muyuchat.mca.isTrustedGitHubDownloadUrl
import com.muyuchat.mca.normalizeSha256OrNull
import com.muyuchat.mca.parseReleaseVersionOrNull
import com.muyuchat.mca.selectReleaseChecksumAsset
import com.muyuchat.mca.selectReleaseApkAsset
import com.muyuchat.mca.sha256File
import com.muyuchat.mca.updateNetworkCost
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * SP-FAST-UPDATE device evidence host (debug variant only).
 *
 * One explicit-component launch does all of the following with **production code paths**:
 *
 * 1. Two-phase asset probe: phase 1 (19 x 64 KB liveness) then phase 2 (up to 6 x 4 MB throughput,
 *    or 2 x 1 MB when the device is on a metered network). Every row is logged with `phase`,
 *    `ttfbMs` and `throughputBps`, so the 64 KB "fake speed" and the real throughput can be compared
 *    directly.
 * 2. Release metadata is fetched through the production [GitHubReleaseClient] using the measured
 *    API line order, so the real v0.4.4 asset and its SHA-256 digest are used, not a hard-coded copy.
 * 3. The 826 MB APK is downloaded through the **production** [AppUpdateDownloader] +
 *    [AppUpdateParallelDownloader] with the ordered line plan from the probe: cross-line sharded
 *    chunks, per-line concurrency cap, runtime line switch on chunk failure. The host logs total
 *    elapsed time, average speed, the bytes contributed by every line and the SHA-256 result, then
 *    deletes the file (it never installs anything).
 * 4. The same numbers are written to
 *    `/sdcard/Android/data/com.muyuchat.mca/files/update-download-probe.json` and the screen keeps
 *    the live progress visible for a real-device screenshot.
 *
 * Usage:
 * ```
 * adb shell am start -n com.muyuchat.mca/.debug.UpdateDownloadProbeActivity
 * adb logcat -s MCA-UPDATE-DL-DEVICE
 * adb exec-out screencap -p > artifacts/.../download-progress.png
 * adb pull /sdcard/Android/data/com.muyuchat.mca/files/update-download-probe.json <dest>
 * ```
 */
class UpdateDownloadProbeActivity : ComponentActivity() {

    private val ui = MutableStateFlow(DownloadProbeUi())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Log.i(TAG, "start device=${Build.MODEL} sdk=${Build.VERSION.SDK_INT}")
        setContent {
            McaTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val current by ui.collectAsState()
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(current.title, style = MaterialTheme.typography.titleLarge)
                        Text(current.status, style = MaterialTheme.typography.bodyMedium)
                        Text(current.detail, style = MaterialTheme.typography.bodyMedium)
                        Text(current.linesText, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        lifecycleScope.launch {
            runCatching { runDeviceDownload() }
                .onFailure { error ->
                    ui.value = ui.value.copy(
                        title = "下载取证失败",
                        status = error.javaClass.simpleName + ": " + (error.message ?: "-"),
                        detail = ""
                    )
                    Log.e(TAG, "FAILED ${error.javaClass.simpleName}: ${error.message}", error)
                }
        }
    }

    private suspend fun runDeviceDownload() = withContext(Dispatchers.IO) {
        val preferences = getSharedPreferences(APP_UPDATE_PREFERENCES, MODE_PRIVATE)
        val prober = GitHubAcceleratorProber(
            cache = SharedPreferencesGitHubAcceleratorProbeCache(preferences),
            networkCost = { updateNetworkCost(this@UpdateDownloadProbeActivity) },
            overallTimeoutMs = DEVICE_SWEEP_BUDGET_MS,
            deepTimeoutMs = DEVICE_SWEEP_BUDGET_MS,
            log = { message -> Log.i(TAG, message) }
        )
        ui.value = ui.value.copy(title = "两阶段测速中…", status = "phase1 64 KB 筛活线路")
        val apiResults = prober.probe(GitHubAcceleratorProbeMode.DEEP, GitHubAcceleratorChannel.API)
        val assetTarget = DEVICE_ASSET_URL
        val assetResults = prober.probe(
            GitHubAcceleratorProbeMode.DEEP,
            GitHubAcceleratorChannel.ASSET,
            targetUrl = assetTarget,
            assetUrl = assetTarget
        )
        val phase2 = assetResults.filter { it.phase == GitHubAcceleratorProbePhase.THROUGHPUT }
        Log.i(
            TAG,
            "probe done apiRows=${apiResults.size} assetRows=${assetResults.size} " +
                "phase2Rows=${phase2.size} best=${assetResults.firstOrNull { it.ok }?.label}"
        )
        phase2.forEach { row ->
            Log.i(
                TAG,
                "phase2 label=${row.label} ttfbMs=${row.ttfbMs} bytes=${row.bytes} " +
                    "throughputBps=${row.throughputBytesPerSecond} rawSpeedBps=${row.speedBytesPerSecond} " +
                    "range=${row.supportsRange}"
            )
        }
        // The 64 KB phase-1 rows are printed too, so the old fake value and the real phase-2
        // throughput are visible next to each other in one logcat capture.
        assetResults.filter { it.phase == GitHubAcceleratorProbePhase.LIVENESS }.forEach { row ->
            Log.i(
                TAG,
                "phase1 label=${row.label} ok=${row.ok} bytes=${row.bytes} " +
                    "speedBps=${row.speedBytesPerSecond} failure=${row.failure ?: "-"}"
            )
        }

        ui.value = ui.value.copy(title = "读取 Release 信息…", status = "")
        val client = GitHubReleaseClient()
        val endpoints = apiEndpointOrder(GITHUB_RELEASE_API_URL, prober.rankedApi())
            .let { order -> if (order.size > 1) order.drop(1) else order }
        val fetched = client.fetchLatest(endpoints = endpoints)
        val release = when (fetched) {
            is GitHubReleaseFetchResult.Fetched -> fetched.release
            is GitHubReleaseFetchResult.NotModified -> error("Release 返回 304，没有可下载的元数据。")
        }
        val apk = requireNotNull(selectReleaseApkAsset(release.assets, Build.SUPPORTED_ABIS.toList())) {
            "Release 中没有兼容当前设备的 APK。"
        }
        require(isTrustedGitHubDownloadUrl(apk.downloadUrl)) { "APK 地址不受信任。" }
        val checksumAsset = selectReleaseChecksumAsset(release.assets, apk)
        val expectedSha = normalizeSha256OrNull(apk.digest)
            ?: checksumAsset?.let { checksum ->
                parseSha256SidecarSafe(client.fetchText(checksum.downloadUrl), apk.name)
            }
            ?: error("Release 没有提供 APK SHA-256。")
        val version = parseReleaseVersionOrNull(release.tagName)
        val candidate = AppUpdateCandidate(
            release = release,
            version = version ?: error("Release 版本号无法识别。"),
            apkAsset = apk,
            checksumAsset = checksumAsset,
            expectedSha256 = expectedSha
        )
        // buildAppUpdateCandidate is exercised too (ABI/resolution policy); its "newer" gate can
        // legitimately return null on a device already running this release, so it is only logged.
        val policyCandidate = runCatching {
            buildAppUpdateCandidate(release, DEVICE_CURRENT_VERSION_FOR_POLICY, Build.SUPPORTED_ABIS.toList())
        }.getOrNull()
        Log.i(
            TAG,
            "release tag=${release.tagName} apk=${apk.name} size=${apk.sizeBytes} " +
                "digest=${expectedSha.take(12)}… policyCandidate=${policyCandidate != null}"
        )
        AssetReleaseRankingLog(assetResults, apk.downloadUrl).print()

        val lines = assetDownloadLines(apk.downloadUrl, prober.rankedAsset(apk.downloadUrl))
        Log.i(
            TAG,
            "plan lines=${lines.size} rangeLines=${lines.count { it.supportsRange }} " +
                "labels=${lines.joinToString(",") { "${it.label}:${it.supportsRange}" }}"
        )
        val directory = File(getExternalFilesDir(null) ?: filesDir, "update-download-probe")
        directory.deleteRecursively()
        directory.mkdirs()

        val downloader = AppUpdateDownloader(
            parallelDownloader = AppUpdateParallelDownloader(log = { message -> Log.i(TAG, message) })
        )
        ui.value = ui.value.copy(
            title = "下载 826 MB APK（跨线路分片）…",
            status = "已选 ${lines.count { it.supportsRange }} 条 Range 线路，分片 8，单线并发 2",
            detail = "0%"
        )
        var stats: AppUpdateDownloadStats? = null
        val startedAtNanos = System.nanoTime()
        val file = downloader.download(
            candidate = candidate,
            expectedSha256 = expectedSha,
            updatesDirectory = directory,
            lines = lines,
            onProgress = { snapshot ->
                val percent = if (snapshot.expectedLength > 0L) {
                    snapshot.downloadedBytes * 100L / snapshot.expectedLength
                } else 0L
                val mb = snapshot.downloadedBytes / (1024.0 * 1024.0)
                val speedMb = snapshot.speedBytesPerSecond / (1024.0 * 1024.0)
                ui.value = ui.value.copy(
                    title = "下载 826 MB APK（跨线路分片）…",
                    status = "进度 $percent%（${"%.1f".format(Locale.US, mb)} MB）",
                    detail = "当前速率 ${"%.2f".format(Locale.US, speedMb)} MB/s  " +
                        "剩余 ${snapshot.remainingSeconds ?: 0}s",
                    linesText = snapshot.errorMessage.orEmpty()
                )
            },
            onStats = { value -> stats = value },
            onNotice = { notice ->
                ui.value = ui.value.copy(linesText = notice)
                Log.i(TAG, "notice: $notice")
            }
        )
        val elapsedMs = ((System.nanoTime() - startedAtNanos) / 1_000_000L).coerceAtLeast(1L)
        val computedSha = sha256File(file)
        val shaVerified = computedSha.equals(expectedSha, ignoreCase = true)
        val sizeVerified = file.length() == apk.sizeBytes
        val averageBps = file.length() * 1000L / elapsedMs
        val lineBytes = stats?.perLineBytes ?: emptyMap()
        Log.i(
            TAG,
            "download done elapsedMs=$elapsedMs bytes=${file.length()} " +
                "avgBps=$averageBps avgMBps=${"%.2f".format(Locale.US, averageBps / (1024.0 * 1024.0))} " +
                "mode=${stats?.mode?.wireName} retries=${stats?.retries} " +
                "perLine=${lineBytes.entries.joinToString(",") { "${it.key}=${it.value}" }} " +
                "sha256Verified=$shaVerified sizeVerified=$sizeVerified"
        )
        Log.i(TAG, "computedSha256=$computedSha")
        Log.i(TAG, "releaseSha256=$expectedSha")
        if (!shaVerified) {
            file.delete()
            error("SHA-256 与 Release digest 不一致，已删除文件。")
        }
        val error = JSONObject()
            .put("mode", stats?.mode?.wireName ?: "unknown")
            .put("elapsedMs", elapsedMs)
            .put("totalBytes", file.length())
            .put("averageBps", averageBps)
            .put("averageMBps", "%.2f".format(Locale.US, averageBps / (1024.0 * 1024.0)))
            .put("sha256Verified", shaVerified)
            .put("sizeVerified", sizeVerified)
            .put("computedSha256", computedSha)
            .put("expectedSha256", expectedSha)
            .put("retries", stats?.retries ?: 0L)
            .put("failures", JSONArray(stats?.failures.orEmpty()))
            .put("perLineBytes", JSONObject().apply {
                lineBytes.forEach { (label, bytes) -> put(label, bytes) }
            })
        val deletedParts = file.delete()
        directory.listFiles()?.forEach { child -> child.deleteRecursively() }
        Log.i(TAG, "artifact file deleted=$deletedParts directoryCleared=true")
        val artifact = writeArtifact(
            release = release,
            apkName = apk.name,
            apkSize = apk.sizeBytes,
            expectedSha = expectedSha,
            apiResults = apiResults,
            assetResults = assetResults,
            lines = lines,
            download = error
        )
        ui.value = DownloadProbeUi(
            title = "下载取证完成",
            status = "耗时 ${elapsedMs / 1000} s，平均 ${"%.2f".format(Locale.US, averageBps / (1024.0 * 1024.0))} MB/s",
            detail = "SHA-256 与 Release digest 一致；文件已删除，未安装。",
            linesText = "artifact=${artifact.absolutePath}"
        )
    }

    private fun writeArtifact(
        release: com.muyuchat.mca.GitHubRelease,
        apkName: String,
        apkSize: Long,
        expectedSha: String,
        apiResults: List<GitHubAcceleratorProbeResult>,
        assetResults: List<GitHubAcceleratorProbeResult>,
        lines: List<com.muyuchat.mca.AppUpdateDownloadLine>,
        download: JSONObject
    ): File {
        val directory = getExternalFilesDir(null) ?: filesDir
        val file = File(directory, "update-download-probe.json")
        val root = JSONObject()
            .put("schemaVersion", 1)
            .put("probeId", "sp-fast-update-download")
            .put("generatedAtUtc", utcNow())
            .put("device", JSONObject()
                .put("model", Build.MODEL)
                .put("sdk", Build.VERSION.SDK_INT)
                .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            )
            .put("release", JSONObject()
                .put("tagName", release.tagName)
                .put("assetName", apkName)
                .put("assetSizeBytes", apkSize)
                .put("expectedSha256", expectedSha)
            )
            .put("probe", JSONObject()
                .put("apiRows", rows(apiResults))
                .put("assetRows", rows(assetResults))
            )
            .put("plan", JSONObject()
                .put("lines", JSONArray().apply {
                    lines.forEach { line ->
                        put(
                            JSONObject()
                                .put("label", line.label)
                                .put("supportsRange", line.supportsRange)
                                .put("throughputBps", line.throughputBytesPerSecond)
                        )
                    }
                })
            )
            .put("download", download)
        file.writeText(root.toString(2), Charsets.UTF_8)
        Log.i(TAG, "artifact written: ${file.absolutePath} bytes=${file.length()}")
        return file
    }

    private fun rows(results: List<GitHubAcceleratorProbeResult>): JSONArray = JSONArray().apply {
        results.forEach { result ->
            put(
                JSONObject()
                    .put("channel", result.channel.wireName)
                    .put("phase", result.phase.wireName)
                    .put("label", result.label)
                    .put("ok", result.ok)
                    .put("httpCode", result.httpCode ?: 0)
                    .put("elapsedMs", result.elapsedMs)
                    .put("ttfbMs", result.ttfbMs)
                    .put("bytes", result.bytes)
                    .put("speedBps", result.speedBytesPerSecond)
                    .put("throughputBps", result.throughputBytesPerSecond)
                    .put("supportsRange", result.supportsRange)
                    .put("failure", result.failure ?: "")
            )
        }
    }

    private fun parseSha256SidecarSafe(content: String, fileName: String): String? =
        runCatching { com.muyuchat.mca.parseSha256Sidecar(content, fileName) }.getOrNull()

    private fun utcNow(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date())

    private data class DownloadProbeUi(
        val title: String = "SP-FAST-UPDATE 下载取证",
        val status: String = "准备中…",
        val detail: String = "",
        val linesText: String = ""
    )

    internal companion object {
        internal const val TAG = "MCA-UPDATE-DL-DEVICE"
        const val DEVICE_SWEEP_BUDGET_MS = 180_000L
        const val DEVICE_ASSET_URL =
            "https://github.com/lyydfys/MuYu-Chat-Agent/releases/download/v0.4.4/MCA-v0.4.4-arm64-v8a.apk"
        const val DEVICE_CURRENT_VERSION_FOR_POLICY = "0.0.1"
    }
}

/** Keeps a compact ranking snapshot in the device log for the report. */
private class AssetReleaseRankingLog(
    private val results: List<GitHubAcceleratorProbeResult>,
    private val assetUrl: String
) {
    fun print() {
        val ranked = com.muyuchat.mca.rankAcceleratorProbes(results)
        ranked.filter { it.ok }.forEach { row ->
            Log.i(
                UpdateDownloadProbeActivity.TAG,
                "rank label=${row.label} phase=${row.phase.wireName} " +
                    "throughputBps=${row.throughputBytesPerSecond} ttfbMs=${row.ttfbMs} " +
                    "range=${row.supportsRange}"
            )
        }
        Log.i(UpdateDownloadProbeActivity.TAG, "assetTarget=${assetUrl.substringBefore("?")}")
    }
}
