package com.muyuchat.mca.debug

import android.os.Build
import android.os.Bundle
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.muyuchat.core.designsystem.McaTheme
import com.muyuchat.feature.settings.AppUpdateSettingsUiState
import com.muyuchat.feature.settings.SettingsHubScreen
import com.muyuchat.feature.settings.SettingsUiState
import com.muyuchat.feature.settings.WebSearchSettingsDraft
import com.muyuchat.mca.APP_UPDATE_PREFERENCES
import com.muyuchat.mca.BuildConfig
import com.muyuchat.mca.GITHUB_ACCELERATORS
import com.muyuchat.mca.GITHUB_RELEASE_API_URL
import com.muyuchat.mca.GitHubAccelerator
import com.muyuchat.mca.GitHubAcceleratorChannel
import com.muyuchat.mca.GitHubAcceleratorPoolSelection
import com.muyuchat.mca.GitHubAcceleratorProbeMode
import com.muyuchat.mca.GitHubAcceleratorProbePhase
import com.muyuchat.mca.GitHubAcceleratorProbeResult
import com.muyuchat.mca.GitHubAcceleratorProber
import com.muyuchat.mca.SharedPreferencesGitHubAcceleratorProbeCache
import com.muyuchat.mca.GitHubReleaseClient
import com.muyuchat.mca.GitHubReleaseFetchResult
import com.muyuchat.mca.apiEndpointOrder
import com.muyuchat.mca.rankAcceleratorProbes
import com.muyuchat.mca.updateNetworkCost
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * SP-UPDATE-ACCEL device evidence host (debug variant only).
 *
 * Two jobs in one explicit-component launch:
 *
 * 1. Run the **production** [GitHubAcceleratorProber] against all 19 catalog lines for both
 *    channels, using the published v0.4.4 asset URL, and print one log line per measurement
 *    (`MCA-ACCEL-PROBE phase=… label=… ttfbMs=… throughputBps=…`). SP-FAST-UPDATE: the asset
 *    channel is two-phase (64 KB liveness filter, then 6 x 4 MB throughput), so the log carries
 *    both the phase-1 raw speed and the phase-2 TTFB-corrected throughput. The same sweep is written
 *    to a JSON artifact under the app's external files directory so it can be pulled off the device
 *    without `run-as`. The prober also writes its normal 6 h cache into `mca_app_updates_v1`, so the
 *    production About page reads the very same measurement afterwards.
 * 2. Render the production `SettingsHubScreen` deep-started at Settings -> 更新与关于 with the
 *    measured best asset line, so the "加速线路：xxx · N MB/s" row can be captured on the device.
 *
 * The production selection stays bounded by its 15 s budget; this host deliberately passes a larger
 * overall budget so the *report* can contain all 19 rows instead of only the lines that won the
 * first wave. Nothing else is overridden.
 *
 * Usage (device 98a37aa7):
 * ```
 * # QUICK: normal budget, cold lines are skipped with 「跳过（冷）」 log lines.
 * adb shell am start -n com.muyuchat.mca/.debug.UpdateAcceleratorProbeActivity --es mode quick
 * # DEEP: all 19 lines, including cold ones.
 * adb shell am start -n com.muyuchat.mca/.debug.UpdateAcceleratorProbeActivity --es mode deep
 * adb logcat -s MCA-ACCEL-PROBE-DEVICE
 * adb pull /sdcard/Android/data/com.muyuchat.mca/files/update-accelerator-probe-quick.json <dest>
 * ```
 *
 * The activity's own budget is enlarged for the report; mode semantics (cold-skip, deep-all) are
 * exactly the production ones.
 */
class UpdateAcceleratorProbeActivity : ComponentActivity() {

    private var report by mutableStateOf<DeviceProbeReport?>(null)

    /**
     * 最近一次测速得到的 API 通道排名：供「检查更新」用生产客户端的真实回退顺序。
     *
     * 这个探针页此前把 `onCheckUpdate` 留空，所以点「检查」什么都不发生 —— 那不是按钮坏了，
     * 是宿主没接线。这里补上，让真机上的「检查」走生产 [GitHubReleaseClient]
     * 与 [apiEndpointOrder]（直连优先，随后才是最快的加速线路）。
     */
    private var apiRanked: List<GitHubAcceleratorProbeResult> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = requestedMode()
        Log.i(
            TAG,
            "start device=${Build.MODEL} sdk=${Build.VERSION.SDK_INT} " +
                "abis=${Build.SUPPORTED_ABIS.joinToString(",")} mode=${mode.name}"
        )
        setContent {
            McaTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val current = report
                    if (current == null) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text("加速线路真机测速中…", style = MaterialTheme.typography.titleLarge)
                            Text(
                                "正在对 19 条线路做两阶段测速：64 KB 只筛活线路，随后 6 条 × 4 MB " +
                                    "测真实吞吐；结果看 logcat MCA-ACCEL-PROBE-DEVICE，结束后自动进入「更新与关于」。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        SettingsHubScreen(
                            state = current.aboutState,
                            onRefreshLogs = {},
                            onRefreshDiagnostics = {},
                            onExportDiagnostics = {},
                            onClearChatHistory = {},
                            onClearImageLibrary = {},
                            onClearFileLibrary = {},
                            onPersistentPrefixCacheEnabledChanged = {},
                            onClearPersistentPrefixCache = {},
                            onSaveWebSearchSettings = { _: WebSearchSettingsDraft -> },
                            onPreflightWebSearch = { _: WebSearchSettingsDraft -> },
                            onTestWebSearch = { _: String, _: WebSearchSettingsDraft -> },
                            onTestWebSearchTurn = { _: String, _: WebSearchSettingsDraft, _: Boolean -> },
                            onClearWebSearchDiagnostics = {},
                            onBack = { finish() },
                            startInAbout = true,
                            onCheckUpdate = { checkUpdateThroughProductionClient() },
                            onRecheckAccelerator = {}
                        )
                    }
                }
            }
        }

        lifecycleScope.launch {
            val probed = runDeviceProbe(mode)
            report = probed
            Log.i(
                TAG,
                "done mode=${probed.mode.name} artifact=${probed.artifactPath} " +
                    "planLines=${probed.plannedLines}/${GITHUB_ACCELERATORS.size} " +
                    "apiResults=${probed.apiResults} assetResults=${probed.assetResults} " +
                    "bestAsset=${probed.bestAssetLabel ?: "<none>"} " +
                    "bestAssetSpeedBps=${probed.bestAssetSpeed ?: 0L} " +
                    "bestAssetThroughputBps=${probed.bestAssetThroughput ?: 0L} " +
                    "deepFallback=${probed.deepFallback} coldAfter=${probed.coldAfter}"
            )
        }
    }

    /**
     * 真机「检查更新」：走**生产**客户端与生产端点顺序（直连 → 最快加速线路）。
     *
     * 只读操作：不写偏好、不改状态；结果打进 logcat，用来证明设备上确实能发现 v0.4.4。
     */
    private fun checkUpdateThroughProductionClient() {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val endpoints = apiEndpointOrder(GITHUB_RELEASE_API_URL, apiRanked)
                Log.i(TAG, "release check endpoints=${endpoints.joinToString(" | ")}")
                runCatching {
                    GitHubReleaseClient().fetchLatest(endpoints = endpoints)
                }.onSuccess { result ->
                    when (result) {
                        is GitHubReleaseFetchResult.Fetched -> {
                            val release = result.release
                            Log.i(
                                TAG,
                                "release check OK tag=${release.tagName} name=${release.name} " +
                                    "assets=${release.assets.joinToString(";") { a -> "${a.name}:${a.sizeBytes}" }}"
                            )
                        }
                        is GitHubReleaseFetchResult.NotModified ->
                            Log.i(TAG, "release check NOT_MODIFIED etag=${result.etag}")
                    }
                }.onFailure { error ->
                    Log.e(TAG, "release check FAILED ${error.javaClass.simpleName}: ${error.message}")
                }
            }
        }
    }
    private fun requestedMode(): GitHubAcceleratorProbeMode =
        if (intent?.getStringExtra(EXTRA_MODE)?.trim()?.equals("deep", ignoreCase = true) == true) {
            GitHubAcceleratorProbeMode.DEEP
        } else {
            GitHubAcceleratorProbeMode.QUICK
        }

    private suspend fun runDeviceProbe(mode: GitHubAcceleratorProbeMode): DeviceProbeReport =
        withContext(Dispatchers.IO) {
            val preferences = getSharedPreferences(APP_UPDATE_PREFERENCES, MODE_PRIVATE)
            val prober = GitHubAcceleratorProber(
                cache = SharedPreferencesGitHubAcceleratorProbeCache(preferences),
                networkCost = { updateNetworkCost(this@UpdateAcceleratorProbeActivity) },
                clock = { System.currentTimeMillis() },
                overallTimeoutMs = DEVICE_SWEEP_BUDGET_MS,
                deepTimeoutMs = DEVICE_SWEEP_BUDGET_MS,
                log = { message -> Log.i(TAG, message) }
            )
            val plan = prober.plan(mode)
            Log.i(
                TAG,
                "plan mode=${mode.name} lines=${plan.probeLines.size}/${GITHUB_ACCELERATORS.size} " +
                    "cold=${plan.cold.size} revived=${plan.revived.size} " +
                    "coldHosts=${plan.cold.joinToString(",")}"
            )
            // Two channels are measured in sequence, not in parallel: 19 x 2 real requests at four
            // concurrent probes is already the production shape, and sequencing keeps the device
            // radio from measuring two sweeps against each other.
            val apiResults = prober.probe(mode, GitHubAcceleratorChannel.API)
            val assetResults = prober.probe(
                mode,
                GitHubAcceleratorChannel.ASSET,
                targetUrl = DEVICE_ASSET_URL,
                assetUrl = DEVICE_ASSET_URL
            )
            val coldAfter = prober.coldSet()
            val deepFallback = apiResults.size != plan.probeLines.size ||
                assetResults.size != plan.probeLines.size
            Log.i(
                TAG,
                "sweep done mode=${mode.name} apiRequests=${apiResults.size} " +
                    "assetRequests=${assetResults.size} deepFallback=$deepFallback " +
                    "coldAfter=${coldAfter.size} coldHostsAfter=${coldAfter.joinToString(",")}"
            )
            apiRanked = rankAcceleratorProbes(apiResults)
            val rankedAsset = rankAcceleratorProbes(assetResults)
            val bestAsset = rankedAsset.firstOrNull { it.ok }
            val artifact = writeArtifact(mode, plan, coldAfter, deepFallback, apiResults, assetResults)
            DeviceProbeReport(
                mode = mode,
                plannedLines = plan.probeLines.size,
                apiResults = apiResults.size,
                assetResults = assetResults.size,
                deepFallback = deepFallback,
                coldAfter = coldAfter.size,
                bestAssetLabel = bestAsset?.label,
                bestAssetSpeed = bestAsset?.speedBytesPerSecond,
                bestAssetThroughput = bestAsset?.throughputBytesPerSecond,
                artifactPath = artifact.absolutePath,
                aboutState = SettingsUiState(
                    appUpdate = AppUpdateSettingsUiState(
                        status = "UP_TO_DATE",
                        currentVersionName = BuildConfig.VERSION_NAME,
                        latestVersionName = BuildConfig.VERSION_NAME,
                        acceleratorLabel = bestAsset?.label.orEmpty(),
                        acceleratorSpeedBytesPerSecond = bestAsset?.throughputBytesPerSecond ?: 0L,
                        acceleratorProbing = false,
                        acceleratorColdCount = coldAfter.size
                    )
                )
            )
        }

    private fun writeArtifact(
        mode: GitHubAcceleratorProbeMode,
        plan: GitHubAcceleratorPoolSelection,
        coldAfter: List<GitHubAccelerator>,
        deepFallback: Boolean,
        apiResults: List<GitHubAcceleratorProbeResult>,
        assetResults: List<GitHubAcceleratorProbeResult>
    ): File {
        val directory = getExternalFilesDir(null) ?: filesDir
        val file = File(directory, artifactName(mode))
        val root = JSONObject()
            .put("schemaVersion", 3)
            .put("probeId", "sp-fast-update")
            .put("mode", mode.name)
            .put("generatedAtUtc", utcNow())
            .put("device", JSONObject()
                .put("model", Build.MODEL)
                .put("sdk", Build.VERSION.SDK_INT)
                .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            )
            .put("apiTarget", GITHUB_RELEASE_API_URL)
            .put("assetTarget", DEVICE_ASSET_URL)
            .put("plan", JSONObject()
                .put("requestedLines", plan.probeLines.size)
                .put("catalogLines", GITHUB_ACCELERATORS.size)
                .put("cold", plan.cold.size)
                .put("revived", plan.revived.size)
                .put("coldHosts", JSONArray(plan.cold.map { it.host }))
                .put("revivedHosts", JSONArray(plan.revived.map { it.host }))
            )
            .put("deepFallback", deepFallback)
            .put("coldAfter", coldAfter.size)
            .put("coldHostsAfter", JSONArray(coldAfter.map { it.host }))
            .put("phases", JSONObject()
                .put("livenessRows", assetResults.count { it.phase == GitHubAcceleratorProbePhase.LIVENESS })
                .put("throughputRows", assetResults.count { it.phase == GitHubAcceleratorProbePhase.THROUGHPUT })
            )
            .put("channels", JSONObject()
                .put("api", rows(apiResults))
                .put("asset", rows(assetResults))
            )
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
                    .put("speedBytesPerSecond", result.speedBytesPerSecond)
                    .put("throughputBytesPerSecond", result.throughputBytesPerSecond)
                    .put("supportsRange", result.supportsRange)
                    .put("failure", result.failure ?: "")
            )
        }
    }

    private fun utcNow(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date())

    private data class DeviceProbeReport(
        val mode: GitHubAcceleratorProbeMode,
        val plannedLines: Int,
        val apiResults: Int,
        val assetResults: Int,
        val deepFallback: Boolean,
        val coldAfter: Int,
        val bestAssetLabel: String?,
        val bestAssetSpeed: Long?,
        val bestAssetThroughput: Long?,
        val artifactPath: String,
        val aboutState: SettingsUiState
    )

    private companion object {
        const val TAG = "MCA-ACCEL-PROBE-DEVICE"

        /** `--es mode deep` selects the explicit all-19 sweep; anything else is QUICK. */
        const val EXTRA_MODE = "mode"

        /** The published release the task measured; kept explicit so the report is reproducible. */
        const val DEVICE_ASSET_URL =
            "https://github.com/lyydfys/MuYu-Chat-Agent/releases/download/v0.4.4/MCA-v0.4.4-arm64-v8a.apk"

        /** Debug sweep only: the production prober keeps its 15 s / 20 s bounds. */
        const val DEVICE_SWEEP_BUDGET_MS = 120_000L

        fun artifactName(mode: GitHubAcceleratorProbeMode): String =
            "update-accelerator-probe-" + mode.name.lowercase(Locale.US) + ".json"
    }
}
