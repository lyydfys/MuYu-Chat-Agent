package com.muyuchat.mca

import android.content.Context
import com.muyuchat.core.download.*
import com.muyuchat.core.modelstore.ModelManifest
import com.muyuchat.core.modelstore.ModelShardSet
import com.muyuchat.core.modelstore.ModelStoreRepository
import com.muyuchat.core.deviceprofile.DeviceProfile
import com.muyuchat.core.deviceprofile.DeviceProfileReader
import com.muyuchat.core.deviceprofile.DeviceAccelerationAnalyzer
import com.muyuchat.core.deviceprofile.QnnRuntimeProfileSelector
import com.muyuchat.core.nativebridge.NativeQnnBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipInputStream
import org.json.JSONObject

/**
 * T2B22-T4（b 工位）拆片：downloadRecommendedQairtChatBundle / downloadRecommendedMnnBundle
 * 以 ManagedModelDownloadInstaller 扩展承载；自 ManagedModelDownloadInstaller.kt 逐字节平移，
 * 仅登记声明行改写（private suspend fun -> internal suspend fun <接收者>.）。
 */

internal suspend fun ManagedModelDownloadInstaller.downloadRecommendedQairtChatBundle(model: ModelScopeRecommendedModel): ModelManifest {
        return run {
                val remote = modelScopeClient.recommendedQairtChatFile(
                    model = model,
                    preferredChipsets = preferredQairtChipsets(device)
                )
                val bundleId = "qairt-" + remote.sourceIdentity()
                val bundleDir = modelStore.managedBundleDirFor(bundleId)
                val archiveDir = File(bundleDir.parentFile, ".${bundleDir.name}.archive").also { it.mkdirs() }
                val finalZip = File(archiveDir, remote.name)
                val candidateDir = File(bundleDir.parentFile, ".${bundleDir.name}.candidate")
                val tempFile = File(finalZip.parentFile, ".${managedRemoteIdentity(remote)}.part")
                downloadVerifiedOrResume(remote, tempFile, finalZip) { snapshot ->
                    _uiState.update {
                        it.copy(
                            phase = com.muyuchat.feature.modelhub.ModelHubDownloadPhase.DOWNLOADING,
                            downloadFileName = snapshot.fileName,
                            downloadedBytes = snapshot.downloadedBytes,
                            downloadTotalBytes = snapshot.expectedLength,
                            downloadSpeedBytesPerSecond = snapshot.speedBytesPerSecond,
                            downloadRemainingSeconds = snapshot.remainingSeconds,
                            downloadStatus = if (snapshot.status == DownloadStatus.DONE) DownloadStatus.RUNNING else snapshot.status,
                            statusMessage = "正在下载 QNN 聊天引擎：${snapshot.fileName}"
                        )
                    }
                }
                busy("下载完成，正在解压并校验 QNN 模型…")
                integrityPassed("QNN 聊天引擎压缩包已通过大小和 SHA-256 校验。")
                extractResumableModelZip(finalZip, candidateDir)
                modelStore.resolveQairtBundleRoot(candidateDir)
                val registered = modelStore.withCatalogTransaction {
                    publishDownloadedBundleCandidate(candidateDir, bundleDir, ::logCommittedCleanupFailure) {
                        val qairtBundleRoot = modelStore.resolveQairtBundleRoot(bundleDir)
                        modelStore.registerDownloadedQairtBundle(
                            displayName = model.title, bundleDir = qairtBundleRoot,
                            repoId = model.repoId, revision = model.revision,
                            source = remote.provider.toModelSource(), quant = model.quant,
                            architecture = recommendedQairtArchitecture(model))
                    }
                }
                cleanupCommittedDownloadArtifact(finalZip)
                registered
        }
    }

internal suspend fun ManagedModelDownloadInstaller.downloadRecommendedGgufShardSet(model: ModelScopeRecommendedModel): ModelManifest {
        return run {
                val components = modelScopeClient.recommendedGgufShardFiles(model)
                val projector = components.firstOrNull {
                    it.visionBundleRole == VisionModelBundleComponentRole.PROJECTOR
                }
                val coreComponents = components.filterNot {
                    it.visionBundleRole == VisionModelBundleComponentRole.PROJECTOR
                }
                val shardCount = model.ggufShards.size
                val hasDraft = model.dflash2Draft != null
                val draftLabel = if (model.id == MINICPM5_LCO_DSPARK.id) "DSpark" else "DFlash2"
                val minShards = if (hasDraft) 1 else 2
                require(shardCount >= minShards && coreComponents.size == shardCount + (if (hasDraft) 1 else 0)) {
                    "GGUF 模型包组件不完整。"
                }
                val primary = components.first()
                val bundleDir = modelStore.managedBundleDirFor(modelBundleSourceIdentity(components, "gguf-shards"))
                val installer = ModelBundleInstaller(
                    BundleComponentDownloader { remote, tempFile, stagedFile, onProgress ->
                        downloader.download(remote, tempFile, stagedFile, onProgress)
                    }
                )
                val plan = installer.plan(bundleDir, components)
                val knownTotalBytes = knownManagedBundleDownloadSize(components)
                val downloadedBytesByPath = mutableMapOf<String, Long>()
                val installed = installer.install(bundleRoot = bundleDir, components = components) { snapshot ->
                    val targetIndex = plan.targets.indexOfFirst { target ->
                        target.finalFile.canonicalFile == snapshot.finalFile.canonicalFile
                    }
                    val target = plan.targets.getOrNull(targetIndex)
                    val progressPath = target?.relativePath ?: snapshot.fileName
                    downloadedBytesByPath[progressPath] = snapshot.downloadedBytes
                    _uiState.update {
                        it.copy(
                            phase = com.muyuchat.feature.modelhub.ModelHubDownloadPhase.DOWNLOADING,
                            downloadFileName = progressPath,
                            downloadedBytes = downloadedBytesByPath.values.sum(),
                            downloadTotalBytes = knownTotalBytes.takeIf { total -> total > 0L } ?: snapshot.expectedLength,
                            downloadSpeedBytesPerSecond = snapshot.speedBytesPerSecond,
                            downloadRemainingSeconds = estimateDownloadRemainingSeconds(
                                knownTotalBytes, downloadedBytesByPath.values.sum(), snapshot.speedBytesPerSecond
                            ),
                            downloadStatus = if (snapshot.status == DownloadStatus.DONE) DownloadStatus.RUNNING else snapshot.status,
                            statusMessage = when {
                                snapshot.status == DownloadStatus.FAILED && !snapshot.errorMessage.isNullOrBlank() ->
                                    "$progressPath · ${snapshot.errorMessage}"
                                projector != null && progressPath == projector.relativePath ->
                                    "正在下载视觉投影器：$progressPath"
                                hasDraft && progressPath == DFlash2DraftSpec.FILE_NAME ->
                                    "正在下载 $draftLabel 草稿模型：$progressPath"
                                shardCount == 1 ->
                                    "正在下载主模型：$progressPath"
                                else ->
                                    "正在下载分片 ${(targetIndex + 1).coerceAtLeast(1)}/$shardCount：$progressPath"
                            }
                        )
                    }
                }
                busy("下载完成，正在校验分片组并自动导入本地模型…")
                require(installer.verifyInstalledBundle(installed.bundleRoot).isVerified) {
                    "GGUF 分片组安装后的组件校验失败，请重新下载。"
                }
                val primaryFile = File(installed.bundleRoot, primary.relativePath)
                require(ModelShardSet.isCompleteSet(primaryFile)) {
                    "GGUF 分片组不完整，缺少必需分片：${primary.relativePath}"
                }
                val verified = when {
                    projector != null && hasDraft && shardCount == 1 -> "主模型、$draftLabel 草稿及视觉投影器"
                    projector != null && hasDraft -> "全部分片、DFlash2 草稿及视觉投影器"
                    projector != null -> "全部分片及视觉投影器"
                    hasDraft && shardCount == 1 -> "主模型及 $draftLabel 草稿"
                    hasDraft -> "全部分片及 DFlash2 草稿"
                    else -> "全部分片"
                }
                integrityPassed("${verified}已完成大小、SHA-256 和安装审计校验。")
                modelStore.withCatalogTransaction {
                    val registered = modelStore.registerDownloadedModel(
                        file = primaryFile,
                        repoId = model.repoId,
                        revision = model.revision,
                        license = primary.license,
                        source = primary.provider.toModelSource(),
                        displayName = model.title
                    )
                    if (projector != null) {
                        val projectorFile = File(installed.bundleRoot, projector.relativePath)
                        require(projectorFile.isFile && projectorFile.length() > 0L) {
                            "GGUF 分片组安装后缺少视觉投影器：${projector.relativePath}"
                        }
                        modelStore.attachVisionProjectorFile(registered.id, projectorFile, projector.name)
                    } else {
                        registered
                    }
                }
        }
}

internal suspend fun ManagedModelDownloadInstaller.downloadRecommendedMnnBundle(model: ModelScopeRecommendedModel): ModelManifest {
        return run {
                val bundle = requireNotNull(model.mnnModelBundle)
                val components = modelScopeClient.recommendedMnnBundleFiles(model)
                val config = components.firstOrNull {
                    it.mnnBundleRole == MnnModelBundleComponentRole.CONFIG
                } ?: error("MNN 模型包缺少 config.json。")
                val bundleDir = modelStore.managedBundleDirFor(modelBundleSourceIdentity(components, "mnn:" + bundle.installProfile.name))
                val installer = ModelBundleInstaller(
                    BundleComponentDownloader { remote, tempFile, stagedFile, onProgress ->
                        downloader.download(remote, tempFile, stagedFile, onProgress)
                    }
                )
                val plan = installer.plan(bundleDir, components)
                val knownTotalBytes = knownManagedBundleDownloadSize(components)
                val downloadedBytesByPath = mutableMapOf<String, Long>()
                val installed = installer.install(
                    bundleRoot = bundleDir,
                    components = components,
                    stagedTransformer = bundle.installProfile.stagedTransformer()
                ) { snapshot ->
                    val targetIndex = plan.targets.indexOfFirst { target ->
                        target.finalFile.canonicalFile == snapshot.finalFile.canonicalFile
                    }
                    val target = plan.targets.getOrNull(targetIndex)
                    val progressPath = target?.relativePath ?: snapshot.fileName
                    downloadedBytesByPath[progressPath] = snapshot.downloadedBytes
                    _uiState.update {
                        it.copy(
                            phase = com.muyuchat.feature.modelhub.ModelHubDownloadPhase.DOWNLOADING,
                            downloadFileName = progressPath,
                            downloadedBytes = downloadedBytesByPath.values.sum(),
                            downloadTotalBytes = knownTotalBytes,
                            downloadSpeedBytesPerSecond = snapshot.speedBytesPerSecond,
                            downloadRemainingSeconds = estimateDownloadRemainingSeconds(
                                knownTotalBytes, downloadedBytesByPath.values.sum(), snapshot.speedBytesPerSecond
                            ),
                            downloadStatus = if (snapshot.status == DownloadStatus.DONE) DownloadStatus.RUNNING else snapshot.status,
                            statusMessage = "正在下载 MNN 组件 ${(targetIndex + 1).coerceAtLeast(1)}/${plan.targets.size}：${target?.remote?.kindLabel() ?: "组件"} · $progressPath"
                        )
                    }
                }
                busy("下载完成，正在校验并自动导入本地模型…")
                require(installer.verifyInstalledBundle(installed.bundleRoot).isVerified) {
                    "MNN 模型包安装后的组件校验失败，请重新下载。"
                }
                integrityPassed("MNN 全部组件已完成大小、SHA-256 和安装审计校验。")
                modelStore.registerDownloadedMnnBundle(
                    displayName = model.title,
                    bundleDir = installed.bundleRoot,
                    repoId = bundle.repoId,
                    revision = bundle.revision,
                    license = config.license,
                    source = bundle.provider.toModelSource(),
                    quant = model.quant,
                    architecture = model.title.substringBefore(' ').lowercase().takeIf { it.isNotBlank() },
                    requiredFiles = bundle.requiredComponents.map { it.relativePath }
                )
        }
    }
