package com.muyuchat.mca.safety

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.feature.settings.SettingsImageSafetyUiState
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ImageSafetySettingsWiring(
    val uiState: SettingsImageSafetyUiState,
    val onEnabledChange: (Boolean) -> Unit,
    val onThresholdChange: (Float) -> Unit,
    val onActionModeChange: (blur: Boolean) -> Unit,
    val onImportModel: () -> Unit,
    val onDownloadModel: () -> Unit
)

@Composable
internal fun rememberMcaImageSafetyWiring(): ImageSafetySettingsWiring {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val prefs = remember(appContext) { ImageSafetyFilterPreferences(appContext) }

    fun snapshot(
        downloading: Boolean = false,
        downloadProgress: Float? = null,
        statusMessage: String? = null
    ): SettingsImageSafetyUiState {
        val cfg = prefs.load()
        val file = File(cfg.modelPath)
        return SettingsImageSafetyUiState(
            enabled = cfg.enabled,
            threshold = cfg.threshold,
            blurAction = cfg.action == SafetyFilterAction.BLUR,
            modelInstalled = file.isFile && file.canRead() && file.length() > 0L,
            modelPath = cfg.modelPath,
            downloading = downloading,
            downloadProgress = downloadProgress,
            statusMessage = statusMessage
        )
    }

    var uiState by remember(prefs) { mutableStateOf(snapshot()) }

    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null || uiState.downloading) return@rememberLauncherForActivityResult
        scope.launch {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    val dst = File(prefs.defaultModelPath())
                    dst.parentFile?.mkdirs()
                    val tmp = File(dst.parentFile, "${dst.name}.tmp")
                    appContext.contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(tmp).use { out -> input.copyTo(out, 128 * 1024) }
                    } ?: error("Unable to open selected OpenNSFW2 model file.")
                    require(tmp.length() > 0L) { "Selected model file is empty." }
                    if (dst.exists()) dst.delete()
                    check(tmp.renameTo(dst)) { "Failed to commit OpenNSFW2 model file." }
                    prefs.setModelPath(dst.absolutePath)
                    dst
                }
            }
            uiState = outcome.fold(
                onSuccess = { snapshot(statusMessage = "已导入 OpenNSFW2 MNN 模型：${it.name}") },
                onFailure = { snapshot(statusMessage = "导入失败：${it.message ?: it.javaClass.simpleName}") }
            )
        }
    }

    fun startOneTapDownload() {
        if (uiState.downloading) return
        uiState = snapshot(downloading = true, downloadProgress = 0f, statusMessage = null)
        scope.launch {
            val outcome = runCatching {
                val dst = File(prefs.defaultModelPath())
                OpenNsfw2ModelInstaller.downloadTo(dst) { fraction ->
                    uiState = snapshot(
                        downloading = true,
                        downloadProgress = fraction,
                        statusMessage = null
                    )
                }.also { downloaded ->
                    prefs.setModelPath(downloaded.absolutePath)
                }
            }
            uiState = outcome.fold(
                onSuccess = { snapshot(statusMessage = "已下载并验证 OpenNSFW2 安全模型（11.4 MB）") },
                onFailure = { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    snapshot(statusMessage = "下载失败：${err.message ?: err.javaClass.simpleName}")
                }
            )
        }
    }

    return ImageSafetySettingsWiring(
        uiState = uiState,
        onEnabledChange = { enabled ->
            prefs.setEnabled(enabled)
            uiState = snapshot(downloading = uiState.downloading, downloadProgress = uiState.downloadProgress)
        },
        onThresholdChange = { threshold ->
            prefs.setThreshold(threshold)
            uiState = snapshot(downloading = uiState.downloading, downloadProgress = uiState.downloadProgress)
        },
        onActionModeChange = { blur ->
            prefs.setAction(if (blur) SafetyFilterAction.BLUR else SafetyFilterAction.BLOCK_PLACEHOLDER)
            uiState = snapshot(downloading = uiState.downloading, downloadProgress = uiState.downloadProgress)
        },
        onImportModel = { modelPicker.launch(arrayOf("*/*")) },
        onDownloadModel = ::startOneTapDownload
    )
}
