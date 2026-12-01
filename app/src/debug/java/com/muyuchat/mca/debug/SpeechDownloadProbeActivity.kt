package com.muyuchat.mca.debug

import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelInstallProgress
import com.muyuchat.core.modelstore.SpeechModelInstaller
import com.muyuchat.core.modelstore.SpeechModelStorage
import com.muyuchat.mca.speech.OfflineSpeechModelCoordinator
import com.muyuchat.mca.speech.OfflineSpeechSettingsProjection
import com.muyuchat.mca.speech.QnnSpeechRuntime
import com.muyuchat.mca.speech.SPEECH_MODELS_DIR
import com.muyuchat.mca.speech.recommendedQnnHtpArch
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

/**
 * 真机下载/续传/进度链路探针（仅 debug 源集）。
 *
 * 为什么需要它：设备到 GitHub Release 的下载实测 `speed_download=0`，生产 URL 又**不允许**
 * 改。这里用宿主机本地 HTTP 服务 + `adb reverse`，只把**本次探针调用**的下载地址指向
 * `127.0.0.1:<port>`（`SpeechModelInstaller(downloadUrlOverride = …)`）；生产组装不传，
 * 用户点“下载”仍然走清单里的官方地址。
 *
 * 走的仍是生产 `SpeechModelInstaller.install()`：续传判定、Range 请求、体积校验、解包、
 * 必需文件检查、原子替换、进度回调全部原样。唯一额外的是 `forceRedownload = true`
 * （目录已完整时也真下载一次，否则安装过就直接返回，什么都证明不了）。
 *
 * ## 证据怎么读（logcat，tag MCA-SP-DL-PROBE）
 *
 * - `stage=part-before bytes=N`：本次安装开始前盘上的残片字节数；N>0 就是续传起点。
 * - `stage=download first downloaded=… total=… resumedFrom=N`：第一次进度回调里写入位置。
 *   续传成立时 `downloaded > N`，且服务器访问日志会出现 `Range: bytes=N-` 与 `206`。
 * - `stage=install OK dir=… files=… bytes=… elapsedMs=…`：最终落盘结果。
 * - `stage=isInstalled true`：与设置页同源的 [SpeechModelStorage.isEntryComplete]。
 * - `stage=projection row=… sizeText=已安装 …`：设置页投影的真实文本（不是另拼的字符串）。
 *
 * ## 用法
 *
 * ```
 * adb reverse tcp:8899 tcp:8899
 * adb shell am start -n com.muyuchat.mca/.debug.SpeechDownloadProbeActivity \
 *   --es url http://127.0.0.1:8899/sensevoice.tar.bz2 \
 *   --es entry sense-voice-int8-2025-09-09
 * adb logcat -s MCA-SP-DL-PROBE:I
 * ```
 *
 * **默认不传 `--el bytes`**：下载体积校验直接用清单的 `archiveBytes`（与官方产物核对过的
 * 归档字节数），这正是生产点击“下载”时走的同一口径。`sizeBytes`（228 MB）是解包后占用，
 * 与下载无关。`--el bytes` 只在本地服务提供的文件确实不是官方归档时才传，作为兜底覆盖。
 *
 * 中途打断：下载到一部分时 `adb shell am force-stop com.muyuchat.mca`，再启动一次本探针。
 */
class SpeechDownloadProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)?.takeIf { it.isNotBlank() } ?: DEFAULT_URL
        val entryId = intent.getStringExtra(EXTRA_ENTRY)?.takeIf { it.isNotBlank() }
            ?: SpeechModelCatalog.SENSE_VOICE_ID
        val servedBytes = intent.getLongExtra(EXTRA_BYTES, 0L)
        Log.i(TAG, "stage=start entry=$entryId url=$url servedBytesOverride=$servedBytes")

        thread(name = "speech-download-probe") {
            runCatching { runProbe(url, entryId, servedBytes) }.fold(
                onSuccess = { Log.i(TAG, "stage=done") },
                onFailure = { error ->
                    Log.e(TAG, "stage=abort ${error.javaClass.simpleName}: ${error.message}", error)
                }
            )
            runOnUiThread { finish() }
        }
    }

    private fun runProbe(url: String, entryId: String, servedBytesOverride: Long) {
        val entry = SpeechModelCatalog.entryById(entryId)
            ?: throw IllegalArgumentException("unknown catalog entry: $entryId")
        val root = File(filesDir, SPEECH_MODELS_DIR)
        val key = entry.id.lowercase(Locale.US)
        val partial = File(root, "$key.part")
        val partBefore = if (partial.isFile) partial.length() else 0L
        // 生产口径：下载校验用清单的 archiveBytes。探针默认不改任何字段（--el bytes 只是
        // 本地服务文件与官方归档不同时的显式覆盖，本轮复验**不传**）。
        val expectedArchive = servedBytesOverride.takeIf { it > 0 } ?: entry.archiveBytes
        val probeEntry = if (servedBytesOverride > 0) {
            entry.copy(archiveBytes = servedBytesOverride)
        } else {
            entry
        }

        Log.i(
            TAG,
            "stage=probe root=${root.absolutePath} catalogBytes=${entry.sizeBytes} " +
                "catalogArchiveBytes=${entry.archiveBytes} expectedArchiveBytes=$expectedArchive"
        )
        Log.i(TAG, "stage=part-before file=${partial.absolutePath} bytes=$partBefore")

        var firstDownload = true
        var lastLoggedMiB = -1L
        var maxDownloaded = partBefore
        var downloadCallbacks = 0
        val startedAt = SystemClock.elapsedRealtime()
        val installer = SpeechModelInstaller(
            downloadUrlOverride = url,
            forceRedownload = true
        )

        val result = installer.install(root, probeEntry) { progress ->
            when (progress.phase) {
                SpeechModelInstallProgress.Phase.DOWNLOAD -> {
                    downloadCallbacks++
                    maxDownloaded = maxOf(maxDownloaded, progress.downloadedBytes)
                    val percent = if (progress.totalBytes > 0) {
                        100L * progress.downloadedBytes / progress.totalBytes
                    } else {
                        -1L
                    }
                    if (firstDownload) {
                        firstDownload = false
                        Log.i(
                            TAG,
                            "stage=download first downloaded=${progress.downloadedBytes} " +
                                "total=${progress.totalBytes} percent=$percent resumedFrom=$partBefore"
                        )
                    }
                    val miB = progress.downloadedBytes / (1024L * 1024L)
                    if (miB - lastLoggedMiB >= 16L) {
                        lastLoggedMiB = miB
                        Log.i(
                            TAG,
                            "stage=download downloaded=${progress.downloadedBytes} " +
                                "total=${progress.totalBytes} percent=$percent miB=$miB"
                        )
                    }
                }
                SpeechModelInstallProgress.Phase.EXTRACT ->
                    Log.i(TAG, "stage=extract archiveBytes=${progress.downloadedBytes}")
                SpeechModelInstallProgress.Phase.DONE -> Log.i(TAG, "stage=install progress=DONE")
            }
        }

        val elapsedMs = SystemClock.elapsedRealtime() - startedAt
        Log.i(
            TAG,
            "stage=install OK modelId=${result.modelId} dir=${result.directory.absolutePath} " +
                "files=${result.fileCount} bytes=${result.bytes} elapsedMs=$elapsedMs " +
                "downloadedThisRun=${maxDownloaded - partBefore} rangeCallbacks=$downloadCallbacks"
        )

        val required = SpeechModelStorage.requiredFilesFor(entry)
        required.forEach { name ->
            val file = File(result.directory, name)
            Log.i(TAG, "stage=file name=$name exists=${file.isFile} bytes=${file.length()}")
        }
        Log.i(
            TAG,
            "stage=isInstalled ${SpeechModelStorage.isEntryComplete(root, entry)} " +
                "partStillExists=${partial.exists()} stagingStillExists=" +
                File(root, "$key.staging").exists()
        )

        // 设置页投影：与正式卡片同源（coordinator → OfflineSpeechStatus → projection），
        // 打印出来的就是用户会看到的那一行，而不是探针另拼的字符串。
        val preferredHtpArch = recommendedQnnHtpArch()
        val qnn = QnnSpeechRuntime.detect(this, preferredHtpArch)
        Log.i(TAG, "stage=qnn ${qnn?.describe() ?: "none"}")
        val status = OfflineSpeechModelCoordinator(
            root = root,
            qnn = qnn,
            preferredHtpArch = recommendedQnnHtpArch()
        ).status(SpeechAsrTier.FAST)
        val ui = OfflineSpeechSettingsProjection.project(
            status = status,
            copy = DebugSpeechModelCopy.settingsCard,
            qnn = qnn
        )
        ui.rows.forEach { row ->
            Log.i(
                TAG,
                "stage=projection row id=${row.id} installed=${row.installed} sizeText=${row.sizeText}"
            )
        }
        Log.i(TAG, "stage=projection activeEngine=${ui.activeEngineText} tierWarning=${ui.tierWarningText}")
    }

    private companion object {
        const val TAG = "MCA-SP-DL-PROBE"
        const val DEFAULT_URL = "http://127.0.0.1:8899/sensevoice.tar.bz2"
        const val EXTRA_URL = "url"
        const val EXTRA_ENTRY = "entry"
        const val EXTRA_BYTES = "bytes"
    }
}
