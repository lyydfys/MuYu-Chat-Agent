package com.muyuchat.mca

import android.app.Application
import android.net.Uri
import com.muyuchat.feature.chat.ImageAdapterNoticeKind
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Result of settling the active local image model selection against installed models.
 */
data class LocalImageSelection(
    val models: List<LocalImageModelRecord>,
    val selectedId: String?,
    val selectedBackend: ImageBackend,
    val qnnVerificationCurrentByModelId: Map<String, Boolean>
)

private fun LocalImageModelRecord.isReadyForManagedSelection(
    qnnVerificationCurrentByModelId: Map<String, Boolean>
): Boolean = localImageReadinessForUi(qnnVerificationCurrentByModelId[id]) == null

/**
 * Coordinates local image model management (import, verification, catalog settlement, removal),
 * image and file asset insertion/clearing, LoRAs, Textual Inversions, upscalers, and image asset deletion.
 */
internal class LocalImageLibraryAndModelCoordinator(
    private val store: UiStateWriter<ImageWorkspaceFields>,
    private val attachmentStore: UiStateWriter<ChatAttachmentFields>,
    private val modelSelectionStore: UiStateWriter<ImageModelSelectionFields>,
    private val modelCatalogStore: UiStateWriter<ModelCatalogFields>,
    private val adapterStore: UiStateWriter<LocalImageAdapterFields>,
    private val localImageAdapterPort: LocalImageAdapterPort,
    private val localImageUpscalerPort: LocalImageUpscalerPort,
    private val scope: CoroutineScope,
    private val application: Application,
    private val chatSessionStore: ChatSessionStore,
    private val localImageModelStore: LocalImageModelStore,
    private val localImageWorkerClient: LocalImageWorkerClient,
    private val localImageLoraStore: LocalImageLoraStore,
    private val managedRuntimeReadinessRefreshGate: ManagedRuntimeReadinessRefreshGate,
    private val launchModelOperation: (String, suspend CoroutineScope.() -> Unit) -> Unit,
    private val tryAcquireObservedImageGenerationLease: (String) -> LocalImageGenerationCoordinator.Lease?,
    private val releaseObservedImageGenerationLease: (LocalImageGenerationCoordinator.Lease) -> Boolean,
    private val showStatus: (String?) -> Unit,
    private val busy: (String) -> Unit,
    private val fail: (String) -> Unit,
    private val persistFiles: (List<FileAssetRecord>) -> Unit,
    private val activeImageGenerationModelId: () -> String?,
    private val activeLocalApiImageModelId: () -> String?
) {
    fun useImageAsset(imageId: String) {
        val image = store.state.value.images.firstOrNull { it.id == imageId } ?: return
        store.update { state ->
            val alreadyAttached = imageAttachmentRegex.findAll(state.input).any { match ->
                match.groupValues.getOrNull(2)?.trim() == image.uriString.trim()
            }
            if (alreadyAttached) {
                return@update state.copy(statusMessage = "这张图片已在当前消息中：${image.name}")
            }
            val separator = if (state.input.isBlank()) "" else "\n\n"
            state.copy(
                input = state.input + separator + image.toInputAttachment(),
                statusMessage = "已插入图片：${image.name}"
            )
        }
    }

    fun useFileAsset(fileId: String) {
        val file = store.state.value.files.firstOrNull { it.id == fileId } ?: return
        store.update { state ->
            val separator = if (state.input.isBlank()) "" else "\n\n"
            state.copy(
                input = state.input + separator + file.toInputAttachment(),
                statusMessage = "已插入文件：${file.name}"
            )
        }
    }

    fun deleteFileAsset(fileId: String) {
        deleteFileAssetFor(
            store = attachmentStore,
            persistFiles = persistFiles,
            fileId = fileId
        )
    }

    fun clearFileLibrary(): Job? {
        return clearFileLibraryFor(
            store = attachmentStore,
            scope = scope,
            showStatus = showStatus,
            persistFiles = { files ->
                persistFilesFor(chatSessionStore, store, scope, files).await()
            }
        )
    }

    fun importLocalImageLora(uriString: String) =
        importLocalImageLoraAdapter(localImageAdapterPort, scope, uriString)

    fun deleteLocalImageLora(id: String) =
        deleteLocalImageLoraAdapter(localImageAdapterPort, scope, id)

    fun importLocalImageTextualInversion(uriString: String, trigger: String) =
        importLocalImageTextualInversionArtifact(localImageAdapterPort, scope, uriString, trigger)

    fun deleteLocalImageTextualInversion(id: String) =
        deleteLocalImageTextualInversionArtifact(localImageAdapterPort, scope, id)

    fun downloadOfficialViggleLora() =
        downloadOfficialViggleLoraFor(adapterStore, scope, localImageLoraStore)

    fun downloadOfficialLightX2vLora(variantId: String) =
        downloadOfficialLightX2vLoraFor(adapterStore, scope, localImageLoraStore, variantId)

    private val qwenEditPackDownloading = AtomicBoolean(false)

    fun downloadQwenImage21EditPack(modelIdOrChoiceId: String) {
        if (!qwenEditPackDownloading.compareAndSet(false, true)) {
            showStatus("编辑组件正在下载中，请稍候…")
            return
        }
        val cleanId = modelIdOrChoiceId.removePrefix(MainViewModel.LOCAL_IMAGE_MODEL_CHOICE_PREFIX)
        showStatus("正在准备下载 Qwen-Image-2.1 可选编辑组件（约 343 MB）…")
        scope.launch(Dispatchers.IO) {
            try {
                val model = localImageModelStore.loadModels()
                    .firstOrNull { it.matchesCatalogId(cleanId) }
                    ?: error("未找到对应的本地 Qwen-Image-2.1 模型记录。")
                require(model.isQwenImage21Dmd2Model()) {
                    "当前所选模型不是 Qwen-Image-2.1 DMD2 模型。"
                }
                val bundleRoot = model.bundleRoot
                    ?.takeIf(String::isNotBlank)
                    ?.let(::File)
                    ?.takeIf(File::isDirectory)
                    ?: File(model.path).parentFile?.takeIf(File::isDirectory)
                    ?: error("未找到 Qwen-Image-2.1 模型目录。")
                var lastPct = -1
                val downloaded = QwenImage21EditPackDownloader.downloadMissing(
                    bundleRoot = bundleRoot,
                    onProgress = { progress ->
                        val pct = ((progress.downloadedBytes * 100L) / progress.totalBytes).toInt().coerceIn(0, 100)
                        if (pct != lastPct) {
                            lastPct = pct
                            showStatus(
                                "正在下载编辑组件 ${progress.fileIndex}/${progress.fileCount}（$pct%）"
                            )
                        }
                    }
                )
                localImageModelStore.updateModel(model.copy(updatedAt = System.currentTimeMillis()))
                settleAndApplyLocalImageModelCatalogUpdate(
                    store = modelSelectionStore,
                    localImageModelStore = localImageModelStore,
                    context = application,
                    managedRuntimeReadinessRefreshGate = managedRuntimeReadinessRefreshGate,
                    statusMessage = if (downloaded > 0) {
                        "编辑组件下载并校验完成（共补齐 $downloaded 个文件），已解锁 AI 换装/编辑。"
                    } else {
                        "编辑组件已完整且通过 SHA-256 校验，可直接使用 AI 换装/编辑。"
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                showStatus("编辑组件下载失败：${error.message ?: "网络或校验错误"}")
            } finally {
                qwenEditPackDownloading.set(false)
            }
        }
    }

    private val qwenWeightDownloading = AtomicBoolean(false)

    fun downloadQwenImage21WeightVariant(modelIdOrChoiceId: String, variantId: String) {
        val spec = QwenImage21WeightCatalog.findById(variantId)
        if (spec == null) {
            showStatus("未知的 Qwen-Image-2.1 权重版本：$variantId")
            return
        }
        if (!qwenWeightDownloading.compareAndSet(false, true)) {
            showStatus("权重正在下载中，请稍候…")
            return
        }
        val cleanId = modelIdOrChoiceId.removePrefix(MainViewModel.LOCAL_IMAGE_MODEL_CHOICE_PREFIX)
        val sizeGb = "%.2f".format(spec.expectedSizeBytes / 1_000_000_000.0)
        showStatus("正在准备下载单文件权重「${spec.shortLabel}」（约 $sizeGb GB，免重下 VAE/文本编码器）…")
        scope.launch(Dispatchers.IO) {
            try {
                val allModels = localImageModelStore.loadModels()
                val model = allModels.firstOrNull { it.matchesCatalogId(cleanId) }
                    ?: error("未找到对应的本地 Qwen-Image-2.1 模型记录。")
                require(model.runtime == LocalImageRuntime.STABLE_DIFFUSION_CPP &&
                    model.family == LocalImageModelFamily.QWEN_IMAGE
                ) {
                    "单文件 DiT 权重切换仅支持 Qwen-Image-2.1 stable-diffusion.cpp 模型包。"
                }
                val bundleRoot = model.bundleRoot
                    ?.takeIf(String::isNotBlank)
                    ?.let(::File)
                    ?.takeIf(File::isDirectory)
                    ?: File(model.path).parentFile?.takeIf(File::isDirectory)
                    ?: error("未找到 Qwen-Image-2.1 模型包目录。")
                val reuseRoots = ManagedImageComponentReuse.collectCandidateBundleRoots(
                    models = allModels,
                    excludeRoots = setOf(bundleRoot)
                )
                var lastPct = -1
                val result = QwenImage21WeightDownloader.ensureInstalled(
                    bundleRoot = bundleRoot,
                    spec = spec,
                    reuseCandidateRoots = reuseRoots,
                    onProgress = { progress ->
                        val pct = ((progress.downloadedBytes * 100L) / progress.totalBytes.coerceAtLeast(1L))
                            .toInt().coerceIn(0, 100)
                        if (pct != lastPct || progress.downloadedBytes == progress.totalBytes) {
                            lastPct = pct
                            showStatus("${progress.statusMessage}（$pct%）")
                        }
                    }
                )
                localImageModelStore.updateModel(model.copy(updatedAt = System.currentTimeMillis()))
                settleAndApplyLocalImageModelCatalogUpdate(
                    store = modelSelectionStore,
                    localImageModelStore = localImageModelStore,
                    context = application,
                    managedRuntimeReadinessRefreshGate = managedRuntimeReadinessRefreshGate,
                    statusMessage = when {
                        result.reusedFromLocal ->
                            "已通过硬链接秒级复用「${spec.shortLabel}」（零额外占用空间），现在可直接切换使用。"
                        result.alreadyInstalled ->
                            "「${spec.shortLabel}」已安装并通过 SHA-256 校验，可直接切换使用。"
                        else ->
                            "「${spec.shortLabel}」下载并校验完成（免重下 VAE/文本编码器），现在可直接切换使用。"
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                showStatus("权重下载失败：${error.message ?: "网络或校验错误"}")
            } finally {
                qwenWeightDownloading.set(false)
            }
        }
    }

    fun reportMissingLocalImageTextualInversionSelection() {
        store.update {
            it.copy(
                localImageTextualInversionMessage =
                    "所选 Textual Inversion 已删除，请重新选择。",
                localImageTextualInversionMessageKind = ImageAdapterNoticeKind.ERROR,
                statusMessage = "所选 Textual Inversion 已删除，请重新选择。"
            )
        }
    }

    fun importLocalImageUpscaler(uriString: String) =
        importLocalImageUpscalerModel(localImageUpscalerPort, scope, uriString)

    fun selectLocalImageUpscaler(id: String) =
        selectLocalImageUpscalerModel(localImageUpscalerPort, id)

    fun deleteLocalImageUpscaler(id: String) =
        deleteLocalImageUpscalerModel(localImageUpscalerPort, scope, id)


    fun importLocalImageModel(uri: Uri) {
        launchModelOperation("模型操作未完成") {
            busy("正在导入本地图像生成引擎...")
            runCatching {
                localImageModelStore.importFromUri(uri)
            }
                .onSuccess { model ->
                    val selection = settleLocalImageSelection(model)
                    val readiness = model.localImageReadinessForUi(
                        selection.qnnVerificationCurrentByModelId[model.id]
                    )
                    val diagnostic = model.localImageVerificationDiagnosticMessage()
                    managedRuntimeReadinessRefreshGate.invalidate()
                    store.update {
                        it.copy(
                            localImageModels = selection.models,
                            qnnImageVerificationCurrentByModelId = selection.qnnVerificationCurrentByModelId,
                            selectedLocalImageModelId = selection.selectedId,
                            selectedImageBackend = selection.selectedBackend,
                            busy = false,
                            statusMessage = if (readiness != null) {
                                "已导入 ${model.displayName}，但暂不能生成：$readiness"
                            } else if (diagnostic != null) {
                                "已导入本地图像生成引擎：${model.displayName}；$diagnostic"
                            } else {
                                "已导入本地图像生成引擎：${model.displayName}"
                            }
                        )
                    }
                }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    fail(error.message ?: "本地图像生成引擎导入失败")
                }
        }
    }

    fun verifyLocalImageModel(modelId: String) {
        verifyLocalImageModelFor(
            store = modelCatalogStore,
            scope = scope,
            application = application,
            localImageModelStore = localImageModelStore,
            localImageWorkerClient = localImageWorkerClient,
            tryAcquireObservedImageGenerationLease = tryAcquireObservedImageGenerationLease,
            releaseObservedImageGenerationLease = releaseObservedImageGenerationLease,
            managedRuntimeReadinessRefreshGate = managedRuntimeReadinessRefreshGate,
            showStatus = showStatus,
            busy = busy,
            modelId = modelId
        )
    }

    fun removeLocalImageModelRecord(modelId: String) {
        launchModelOperation("模型记录操作未完成") {
            if (activeImageGenerationModelId() == modelId || activeLocalApiImageModelId() == modelId) {
                showStatus("当前图片任务正在使用该模型，请结束后再移除记录。")
                return@launchModelOperation
            }
            val removed = store.state.value.localImageModels.firstOrNull { it.matchesCatalogId(modelId) }
            val success = localImageModelStore.removeModelRecord(modelId)
            settleAndApplyLocalImageModelCatalogUpdate(
                store = modelSelectionStore,
                localImageModelStore = localImageModelStore,
                context = application,
                managedRuntimeReadinessRefreshGate = managedRuntimeReadinessRefreshGate,
                statusMessage = if (success) "已移除目录记录：${removed?.displayName ?: "模型"}；文件仍保留。"
                    else "未找到本地图像模型记录。"
            )
        }
    }

    /** Must be called from an IO coroutine. */
    fun settleLocalImageSelection(
        preferred: LocalImageModelRecord
    ): LocalImageSelection {
        val models = localImageModelStore.loadModels()
        val preferredModel = models.firstOrNull { it.matchesCatalogId(preferred.id) } ?: preferred
        val qnnVerificationCurrentByModelId = currentQnnImageVerificationByModelId(application, models)
        val currentSelectedId = localImageModelStore.loadSelectedModelId()
        val currentBackend = localImageModelStore.loadSelectedBackend()
        val currentReadyId = currentSelectedId?.takeIf { id ->
            models.any {
                it.id == id && it.isReadyForManagedSelection(qnnVerificationCurrentByModelId)
            }
        }
        val preferredReady = preferredModel.isReadyForManagedSelection(qnnVerificationCurrentByModelId)
        val selectedId = when {
            preferredReady -> preferredModel.id
            currentReadyId != null -> currentReadyId
            else -> models.firstOrNull {
                it.isReadyForManagedSelection(qnnVerificationCurrentByModelId)
            }?.id
        }
        localImageModelStore.saveSelectedModelId(selectedId)
        val selectedBackend = when {
            preferredReady -> ImageBackend.LOCAL
            selectedId == null && currentBackend == ImageBackend.LOCAL -> ImageBackend.CLOUD
            else -> currentBackend
        }
        localImageModelStore.saveSelectedBackend(selectedBackend)
        return LocalImageSelection(
            models = models,
            selectedId = selectedId,
            selectedBackend = selectedBackend,
            qnnVerificationCurrentByModelId = qnnVerificationCurrentByModelId
        )
    }
}
