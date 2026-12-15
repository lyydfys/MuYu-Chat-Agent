package com.muyuchat.mca.converter

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.core.download.RemoteModelFile
import com.muyuchat.feature.modelhub.LocalModelHubImageRename
import com.muyuchat.feature.modelhub.LocalModelHubSafeTensorsConverter
import com.muyuchat.feature.modelhub.ModelHubSafeTensorsConverterPort
import com.muyuchat.feature.modelhub.SafeTensorsConverterUiState
import com.muyuchat.feature.modelhub.SafeTensorsLoraUiEntry
import com.muyuchat.mca.LocalImageModelStore
import com.muyuchat.mca.LocalImageRuntime
import com.muyuchat.mca.managedBundleDirFor
import com.muyuchat.mca.registerDownloadedBundle
import com.muyuchat.mca.renameModel
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ModelHubSafeTensorsConverterHost(
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val scope = rememberCoroutineScope()
    val modelStore = remember(appContext) { LocalImageModelStore(appContext) }

    var uiState by remember { mutableStateOf(SafeTensorsConverterUiState()) }
    var activeJob by remember { mutableStateOf<Job?>(null) }

    fun displayNameForUri(uri: Uri): String {
        runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) return cursor.getString(idx)
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
            ?.ifBlank { "checkpoint.safetensors" } ?: "checkpoint.safetensors"
    }

    val basePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            uiState = uiState.copy(
                baseCheckpointName = displayNameForUri(uri),
                baseCheckpointUri = uri.toString(),
                statusMessage = null,
                statusIsError = false,
                missingTemplateDetected = false
            )
        }
    }

    val loraPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val next = uiState.selectedLoras + SafeTensorsLoraUiEntry(
                uri = uri.toString(),
                name = displayNameForUri(uri),
                strength = 0.8f
            )
            uiState = uiState.copy(
                loraCheckpointName = next.first().name,
                loraCheckpointUri = next.first().uri,
                selectedLoras = next,
                statusMessage = null,
                statusIsError = false,
                missingTemplateDetected = false
            )
        }
    }

    val port = remember(uiState, modelStore) {
        ModelHubSafeTensorsConverterPort(
            state = uiState,
            onPickBaseCheckpoint = { basePicker.launch(arrayOf("*/*")) },
            onPickLoraCheckpoint = { loraPicker.launch(arrayOf("*/*")) },
            onClearLoraCheckpoint = {
                uiState = uiState.copy(
                    loraCheckpointName = "",
                    loraCheckpointUri = null,
                    selectedLoras = emptyList()
                )
            },
            onLoraStrengthChange = { index, strength ->
                val updated = uiState.selectedLoras.mapIndexed { idx, entry ->
                    if (idx == index) entry.copy(strength = strength) else entry
                }
                uiState = uiState.copy(selectedLoras = updated)
            },
            onRemoveLoraAt = { index ->
                val updated = uiState.selectedLoras.filterIndexed { idx, _ -> idx != index }
                uiState = uiState.copy(
                    selectedLoras = updated,
                    loraCheckpointName = updated.firstOrNull()?.name.orEmpty(),
                    loraCheckpointUri = updated.firstOrNull()?.uri
                )
            },
            onCancelConversion = {
                activeJob?.cancel()
                activeJob = null
                uiState = uiState.copy(
                    converting = false,
                    progressFraction = null,
                    progressDetail = "",
                    statusMessage = "已取消 SafeTensors 转换。",
                    statusIsError = false
                )
            },
            onImportDirectSdNative = {
                val baseUriRaw = uiState.baseCheckpointUri ?: return@ModelHubSafeTensorsConverterPort
                if (uiState.converting) return@ModelHubSafeTensorsConverterPort
                val baseName = uiState.baseCheckpointName.ifBlank { "checkpoint.safetensors" }
                val job = scope.launch {
                    uiState = uiState.copy(
                        converting = true,
                        progressFraction = null,
                        progressDetail = "正在以 sd-native 原生检查点导入…",
                        statusMessage = null,
                        statusIsError = false
                    )
                    val outcome = runCatching {
                        withContext(Dispatchers.IO) {
                            val dir = modelStore.managedBundleDirFor(
                                "sdcpp-${baseName.lowercase().replace(Regex("[^a-z0-9._-]"), "_")}-${System.currentTimeMillis()}"
                            ).apply { mkdirs() }
                            val dst = File(dir, baseName.substringAfterLast('/').ifBlank { "model.safetensors" })
                            copyUriToTempFile(appContext, Uri.parse(baseUriRaw), dst) { ensureActive() }
                            val display = baseName.substringBeforeLast('.', baseName).ifBlank { "SafeTensors Checkpoint" }
                            modelStore.registerDownloadedBundle(
                                displayName = display,
                                bundleDir = dir,
                                primaryFile = dst,
                                primaryRemote = RemoteModelFile(
                                    repoId = "local/safetensors-direct",
                                    revision = "local",
                                    path = dst.name,
                                    name = dst.name,
                                    sizeBytes = dst.length(),
                                    sha256 = null,
                                    downloadUrl = dir.toURI().toString()
                                ),
                                componentCount = 1,
                                runtimeOverride = LocalImageRuntime.STABLE_DIFFUSION_CPP
                            )
                            display
                        }
                    }
                    outcome.fold(
                        onSuccess = { name ->
                            uiState = uiState.copy(
                                converting = false,
                                progressDetail = "",
                                missingTemplateDetected = false,
                                statusMessage = "已作为 sd-native 原生模型导入「$name」（支持直接运行与动态 LoRA）。",
                                statusIsError = false
                            )
                        },
                        onFailure = { err ->
                            if (err is CancellationException) throw err
                            uiState = uiState.copy(
                                converting = false,
                                progressDetail = "",
                                statusMessage = "原生导入失败：${err.message ?: err.javaClass.simpleName}",
                                statusIsError = true
                            )
                        }
                    )
                }
                activeJob = job
            },
            onStartConversion = { bundleName, loraStrength, fp16, clipSkip, quantBits, templatePath ->
                val baseUriRaw = uiState.baseCheckpointUri ?: return@ModelHubSafeTensorsConverterPort
                if (uiState.converting) return@ModelHubSafeTensorsConverterPort
                val selectedLoras = uiState.selectedLoras.ifEmpty {
                    uiState.loraCheckpointUri?.let {
                        listOf(SafeTensorsLoraUiEntry(it, uiState.loraCheckpointName, loraStrength))
                    }.orEmpty()
                }
                val job = scope.launch {
                    val tempRoot = File(appContext.cacheDir, "st-inputs-${UUID.randomUUID()}")
                    uiState = uiState.copy(
                        converting = true,
                        progressFraction = 0f,
                        progressDetail = "正在读取检查点…",
                        statusMessage = null,
                        statusIsError = false,
                        missingTemplateDetected = false
                    )
                    val outcome = runCatching {
                        withContext(Dispatchers.IO) {
                            tempRoot.mkdirs()
                            val baseLocal = copyUriToTempFile(
                                appContext,
                                Uri.parse(baseUriRaw),
                                File(tempRoot, "base.safetensors")
                            ) { ensureActive() }
                            val loraSpecs = selectedLoras.mapIndexed { idx, entry ->
                                val f = copyUriToTempFile(
                                    appContext,
                                    Uri.parse(entry.uri),
                                    File(tempRoot, "lora_$idx.safetensors")
                                ) { ensureActive() }
                                SafeTensorsLoraSpec(file = f, strength = entry.strength)
                            }
                            val targetBundleDir = modelStore.managedBundleDirFor(
                                "st-${bundleName.lowercase().replace(Regex("[^a-z0-9._-]"), "_")}-${System.currentTimeMillis()}"
                            )
                            val templateDir = templatePath.takeIf { it.isNotBlank() }?.let(::File)
                            val installedMnnTemplates = modelStore.loadModels(discover = false)
                                .filter { it.runtime == LocalImageRuntime.MNN_DIFFUSION }
                                .mapNotNull { rec ->
                                    rec.bundleRoot?.let(::File) ?: File(rec.path).parentFile
                                }
                            val res = SafeTensorsMnnConverter.convertToBundle(
                                baseCheckpoint = baseLocal,
                                targetBundleDir = targetBundleDir,
                                bundleDisplayName = bundleName,
                                loras = loraSpecs,
                                precision = if (fp16) SafeTensorsWeightPrecision.FP16 else SafeTensorsWeightPrecision.FP32,
                                clipSkip = clipSkip,
                                quantBits = quantBits,
                                templateBundleDir = templateDir,
                                autoTemplateCandidates = installedMnnTemplates,
                                onProgress = { progress ->
                                    val frac = progress.completedSteps.toFloat() / progress.totalSteps.coerceAtLeast(1)
                                    uiState = uiState.copy(
                                        converting = true,
                                        progressFraction = frac,
                                        progressDetail = "${progress.phase}: ${progress.detail}"
                                    )
                                },
                                checkCancelled = { ensureActive() }
                            )
                            val primary = File(res.bundleDir, "unet.mnn")
                            check(primary.isFile) { "Converted MNN bundle is missing runnable unet.mnn." }
                            modelStore.registerDownloadedBundle(
                                displayName = bundleName,
                                bundleDir = res.bundleDir,
                                primaryFile = primary,
                                primaryRemote = RemoteModelFile(
                                    repoId = "local/safetensors-converter",
                                    revision = "local",
                                    path = primary.name,
                                    name = primary.name,
                                    sizeBytes = res.bundleDir.walkTopDown().filter(File::isFile).sumOf(File::length),
                                    sha256 = null,
                                    downloadUrl = res.bundleDir.toURI().toString()
                                ),
                                componentCount = res.weightFiles.size,
                                runtimeOverride = LocalImageRuntime.MNN_DIFFUSION
                            )
                            res
                        }
                    }
                    runCatching { tempRoot.deleteRecursively() }
                    outcome.fold(
                        onSuccess = { result ->
                            uiState = uiState.copy(
                                converting = false,
                                progressFraction = null,
                                progressDetail = "",
                                missingTemplateDetected = false,
                                statusMessage = "转换完成：${result.arch.wireName.uppercase()} · CLIP Skip ${result.clipSkip} · INT${result.quantBits} · 融合 ${result.fusedLoraLayerCount} 个 LoRA 层并已加入本地模型列表",
                                statusIsError = false
                            )
                        },
                        onFailure = { failure ->
                            if (failure is CancellationException) throw failure
                            uiState = uiState.copy(
                                converting = false,
                                progressFraction = null,
                                progressDetail = "",
                                missingTemplateDetected = failure is SafeTensorsMissingTemplateException,
                                statusMessage = "转换失败：${failure.message ?: failure.javaClass.simpleName}",
                                statusIsError = true
                            )
                        }
                    )
                }
                activeJob = job
            }
        )
    }

    val renameHandler: (String, String) -> Boolean = remember(modelStore) {
        { id, newName -> runCatching { modelStore.renameModel(id, newName) != null }.getOrDefault(false) }
    }

    CompositionLocalProvider(
        LocalModelHubSafeTensorsConverter provides port,
        LocalModelHubImageRename provides renameHandler
    ) {
        content()
    }
}

private fun copyUriToTempFile(
    context: Context,
    uri: Uri,
    dst: File,
    checkCancelled: () -> Unit
): File {
    context.contentResolver.openInputStream(uri)?.use { input ->
        FileOutputStream(dst).use { out ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                checkCancelled()
                val n = input.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
        }
    } ?: error("Unable to open SafeTensors URI: $uri")
    return dst
}
