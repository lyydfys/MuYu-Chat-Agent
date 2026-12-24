package com.muyuchat.core.download

import okhttp3.OkHttpClient
import org.json.JSONObject

/**
 * Recommended-model catalog operations for ModelScopeClient (P6/M5), moved verbatim from its class
 * body: recommended file/bundle resolution for chat, MNN, vision, LiteRT and QAIRT catalog entries.
 * Instance state arrives through the read-only ModelScopeRecommendedCatalogPort (client,
 * huggingFaceEndpoints, listModelFiles/listGgufFiles, pinned integrity); the class keeps thin
 * delegates with the original public signatures, and pinnedQairtImageReleaseAssetIntegrity stays a
 * class member because tests call it on the instance.
 */

internal interface ModelScopeRecommendedCatalogPort {
    val client: OkHttpClient
    val huggingFaceEndpoints: List<String>

    fun listModelFiles(
        input: String,
        revision: String,
        provider: ModelRepositoryProvider,
        extensions: Set<String>
    ): List<RemoteModelFile>

    fun listGgufFiles(
        input: String,
        revision: String,
        provider: ModelRepositoryProvider
    ): List<RemoteModelFile>

    fun pinnedQairtImageReleaseAssetIntegrity(
        modelId: String,
        resolvedName: String,
        recommendedName: String
    ): Pair<Long?, String?>
}

private fun requireDownloadableRecommendation(model: ModelScopeRecommendedModel) {
    require(model.downloadable) {
        model.downloadBlockReason ?: "该推荐模型暂未接入可验证的一键下载链路。"
    }
}

internal fun listRecommendedFilesVia(
    port: ModelScopeRecommendedCatalogPort,
    model: ModelScopeRecommendedModel,
    preferredQairtChipsets: List<String>
): List<RemoteModelFile> {
    requireDownloadableRecommendation(model)
    if (model.id == MINICPM5_LCO_HYBRID.id) {
        val file = port.listGgufFiles(model.repoId, model.revision, model.provider)
            .single { it.path == model.recommendedFileName && it.name == model.recommendedFileName }
        require(file.sizeBytes == null || file.sizeBytes == MINICPM5_LCO_BYTES) { "均衡版主模型大小不匹配" }
        require(file.sha256.isNullOrBlank() || file.sha256.equals(MINICPM5_LCO_SHA256, true)) {
            "均衡版主模型 SHA-256 不匹配"
        }
        return listOf(file.copy(sizeBytes = MINICPM5_LCO_BYTES, sha256 = MINICPM5_LCO_SHA256))
    }
    if (model.ggufShards.isNotEmpty()) return recommendedGgufShardFilesVia(port, model)
    model.mnnModelBundle?.let { return recommendedMnnBundleFilesVia(port, model) }
    model.visionModelBundle?.let { return recommendedVisionBundleFilesVia(port, model) }
    model.imageEngineBundle?.let {
        return recommendedImageBundleFilesVia(port, model, preferredQairtChipsets)
    }
    if (model.chatRuntime == RecommendedChatRuntime.GENIEX_QAIRT) {
        return listOf(recommendedQairtChatFileVia(port, model, preferredQairtChipsets))
    }
    if (model.chatRuntime == RecommendedChatRuntime.LITERT_LM) {
        return port.listModelFiles(
            input = model.repoId,
            revision = model.revision,
            provider = model.provider,
            extensions = setOf("litertlm")
        ).sortedWith(
            compareByDescending<RemoteModelFile> {
                it.name.equals(model.recommendedFileName, ignoreCase = true)
            }.thenBy {
                it.sizeBytes ?: Long.MAX_VALUE
            }
        )
    }
    return port.listGgufFiles(model.repoId, model.revision, model.provider).sortedWith(
        compareByDescending<RemoteModelFile> {
            it.name.equals(model.recommendedFileName, ignoreCase = true)
        }.thenByDescending {
            if (model.kind == ModelScopeRecommendedKind.IMAGE) {
                it.isImageModelCandidate()
            } else {
                it.isChatModelCandidate()
            }
        }.thenByDescending {
            it.name.contains(model.quant, ignoreCase = true)
        }.thenBy {
            it.sizeBytes ?: Long.MAX_VALUE
        }
    )
}

internal fun recommendedFileVia(
    port: ModelScopeRecommendedCatalogPort,
    model: ModelScopeRecommendedModel,
    preferredQairtChipsets: List<String>
): RemoteModelFile {
    requireDownloadableRecommendation(model)
    model.mnnModelBundle?.let { bundle ->
        return recommendedMnnBundleFilesVia(port, model).firstOrNull {
            it.mnnBundleRole == MnnModelBundleComponentRole.CONFIG
        } ?: error("推荐 MNN 包 ${bundle.title} 没有配置 config.json。")
    }
    model.visionModelBundle?.let { bundle ->
        return recommendedVisionBundleFilesVia(port, model).firstOrNull {
            it.visionBundleRole == VisionModelBundleComponentRole.MAIN_MODEL
        } ?: error("推荐多模态模型包 ${bundle.title} 没有配置主模型。")
    }
    model.imageEngineBundle?.let { bundle ->
        return recommendedImageBundleFilesVia(port, model, preferredQairtChipsets)
            .firstOrNull { it.bundleRole == ImageEngineBundleComponentRole.DIFFUSION }
            ?: error("推荐生图引擎 ${bundle.title} 没有配置 diffusion 主模型。")
    }
    if (model.chatRuntime == RecommendedChatRuntime.GENIEX_QAIRT) {
        return recommendedQairtChatFileVia(port, model, preferredQairtChipsets)
    }
    if (model.ggufShards.isNotEmpty()) {
        return recommendedGgufShardFilesVia(port, model).first()
    }
    val files = listRecommendedFilesVia(port, model, preferredQairtChipsets)
    return selectRecommendedModelFile(model, files)
}

/**
 * Resolve pinned repository snapshots, primary first, optional companion last.
 * Keep catalog pins even if the server omits metadata from the file listing.
 */
internal fun recommendedGgufShardFilesVia(
    port: ModelScopeRecommendedCatalogPort,
    model: ModelScopeRecommendedModel
): List<RemoteModelFile> {
    val shards = model.ggufShards
    require(shards.isNotEmpty()) { "${model.title} 不是多分片 GGUF 推荐。" }
    val files = port.listGgufFiles(model.repoId, model.revision, model.provider)
    fun resolve(path: String, size: Long?, sha: String?, label: String,
                source: List<RemoteModelFile> = files, repo: String = model.repoId): RemoteModelFile {
        val expectedPath = path.trim().replace('\\', '/')
        val expectedName = expectedPath.substringAfterLast('/')
        val match = if (model.dflash2Draft != null) {
            source.singleOrNull { it.path == expectedPath && it.name == expectedName }
        } else {
            source.firstOrNull { it.path.equals(expectedPath, ignoreCase = true) }
                ?: source.firstOrNull { it.name.equals(expectedName, ignoreCase = true) }
        } ?: error("推荐${label}缺失或不唯一：$repo / $expectedPath")
        if (size != null && match.sizeBytes != null) {
            require(match.sizeBytes == size) {
                "推荐${label}大小不匹配：$expectedName，期望 $size，实际 ${match.sizeBytes}"
            }
        }
        if (sha != null && !match.sha256.isNullOrBlank()) {
            require(normalizedRemoteSha256OrNull(match.sha256).equals(sha, ignoreCase = true)) {
                "推荐${label} SHA-256 不匹配：$expectedName"
            }
        }
        return match.copy(relativePath = expectedName, sizeBytes = size ?: match.sizeBytes, sha256 = sha ?: match.sha256)
    }
    return buildList {
        shards.forEach { add(resolve(it.fileName, it.expectedSizeBytes, it.sha256, "分片")) }
        model.dflash2Draft?.let {
            val origin = it.repository
            val drafts = origin?.let { repo ->
                port.listGgufFiles(repo.repoId, repo.revision, model.provider)
            } ?: files
            add(resolve(DFlash2DraftSpec.FILE_NAME, it.expectedSizeBytes, it.sha256,
                " DFlash2 草稿", drafts, origin?.repoId ?: model.repoId))
        }
        model.ggufShardProjector?.let { projector ->
            val projectorFiles = port.listGgufFiles(projector.repoId, projector.revision, projector.provider)
            val expectedName = projector.fileName.substringAfterLast('/')
            val match = projectorFiles.firstOrNull { it.path.equals(projector.fileName, ignoreCase = true) }
                ?: projectorFiles.firstOrNull { it.name.equals(expectedName, ignoreCase = true) }
                ?: error("推荐视觉投影器缺失：${projector.repoId} / ${projector.fileName}")
            projector.expectedSizeBytes?.let { expected ->
                require(match.sizeBytes == expected) {
                    "视觉投影器大小与目录不一致：${projector.fileName} 期望 $expected，实际 ${match.sizeBytes}"
                }
            }
            projector.sha256?.let { expected ->
                require(match.sha256.equals(expected, ignoreCase = true)) {
                    "视觉投影器 SHA-256 与目录不一致：${projector.fileName}"
                }
            }
            add(match.copy(
                visionBundleRole = VisionModelBundleComponentRole.PROJECTOR,
                relativePath = projector.relativePath ?: expectedName
            ))
        }
    }
}

internal fun recommendedMnnBundleFilesVia(
    port: ModelScopeRecommendedCatalogPort,
    model: ModelScopeRecommendedModel
): List<RemoteModelFile> {
    val bundle = model.mnnModelBundle ?: error("${model.title} 没有配置 MNN 模型包。")
    val files = port.listModelFiles(
        input = bundle.repoId,
        revision = bundle.revision,
        provider = bundle.provider,
        extensions = MNN_MODEL_FILE_EXTENSIONS
    )
    return bundle.components.map { component ->
        val match = files.firstOrNull { it.path.equals(component.fileName, ignoreCase = true) } ?:
            files.firstOrNull { it.name.equals(component.fileName.substringAfterLast('/'), ignoreCase = true) }
        if (match == null && component.required) {
            error("MNN 模型包缺少组件：${component.role.label} / ${component.fileName}")
        }
        match?.copy(
            mnnBundleRole = component.role,
            relativePath = component.relativePath
        )
    }.filterNotNull()
}

internal fun recommendedImageBundleFilesVia(
    port: ModelScopeRecommendedCatalogPort,
    model: ModelScopeRecommendedModel,
    preferredQairtChipsets: List<String>
): List<RemoteModelFile> {
    requireDownloadableRecommendation(model)
    val bundle = model.imageEngineBundle ?: error("${model.title} 没有配置图像生成引擎包。")
    if (model.id in QAIRT_IMAGE_RELEASE_ASSET_MODEL_IDS) {
        return listOf(recommendedQairtImageFile(port, model, preferredQairtChipsets)) +
            resolveImageBundleComponents(port, bundle.components.filterNot {
                it.role == ImageEngineBundleComponentRole.DIFFUSION
            })
    }
    return resolveImageBundleComponents(port, bundle.components.filter { it.downloadByDefault })
}

private fun resolveImageBundleComponents(
    port: ModelScopeRecommendedCatalogPort,
    components: List<ImageEngineBundleComponentSpec>
): List<RemoteModelFile> {
    val fileListCache = mutableMapOf<String, List<RemoteModelFile>>()
    return components.map { component ->
        val cacheKey = "${component.provider.name}:${component.repoId}:${component.revision}"
        val files = fileListCache.getOrPut(cacheKey) {
            port.listModelFiles(
                input = component.repoId,
                revision = component.revision,
                provider = component.provider,
                extensions = MODEL_FILE_EXTENSIONS + MNN_MODEL_FILE_EXTENSIONS
            )
        }
        val match = files.firstOrNull { it.path.equals(component.fileName, ignoreCase = true) } ?:
            files.firstOrNull {
                '/' !in component.fileName &&
                    it.name.equals(component.fileName, ignoreCase = true)
            }
        if (match == null && component.required) {
            error("图像生成引擎包缺少组件：${component.role.label} / ${component.fileName}")
        }
        match?.let { remote ->
            component.expectedSizeBytes?.let { expected ->
                remote.sizeBytes?.let { actual ->
                    require(actual == expected) {
                        "图像生成引擎组件大小不匹配：${component.fileName}，期望 $expected，实际 $actual"
                    }
                }
            }
            // Hugging Face returns a 40-character Git blob SHA-1 for
            // ordinary (non-LFS) files.  It is not comparable with the
            // repository-owned SHA-256 contract below.  Only accept a
            // real 64-hex publisher digest as remote SHA-256; otherwise
            // retain the pinned component SHA-256 as the install check.
            val remoteSha256 = normalizedRemoteSha256OrNull(remote.sha256)
            component.sha256?.let { expected ->
                remoteSha256?.let { actual ->
                    require(actual.equals(expected, ignoreCase = true)) {
                        "图像生成引擎组件 SHA-256 不匹配：${component.fileName}，期望 $expected，实际 $actual"
                    }
                }
            }
            remote.copy(
                sizeBytes = remote.sizeBytes ?: component.expectedSizeBytes,
                sha256 = remoteSha256 ?: component.sha256,
                bundleRole = component.role,
                relativePath = component.relativePath
            )
        }
    }.filterNotNull()
}

private fun recommendedQairtImageFile(
    port: ModelScopeRecommendedCatalogPort,
    model: ModelScopeRecommendedModel,
    preferredChipsets: List<String>
): RemoteModelFile {
    val huggingFaceEndpoints = port.huggingFaceEndpoints
    val client = port.client
    val safeRevision = model.revision.ifBlank { "main" }
    val errors = mutableListOf<String>()
    for (endpoint in huggingFaceEndpoints) {
        val url = "$endpoint/${model.repoId.urlEncodePath()}/resolve/${safeRevision.urlEncode()}/release_assets.json"
        val file = runCatching {
            client.newCall(modelScopeRequest(url)).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val root = JSONObject(response.body?.string().orEmpty())
                val asset = root.selectQnnContextAsset(
                    preferredChipsets = preferredChipsets,
                    catalogTargetChipset = QAIRT_GEN5_IMAGE_RELEASE_ASSET_CHIPSET
                )
                val downloadUrl = preferredHuggingFaceMirrorUrl(asset.downloadUrl, huggingFaceEndpoints)
                val name = downloadUrl.substringBefore('?').substringAfterLast('/').ifBlank {
                    model.recommendedFileName.ifBlank { "${model.id}.zip" }
                }
                val pinnedIntegrity = port.pinnedQairtImageReleaseAssetIntegrity(
                    modelId = model.id,
                    resolvedName = name,
                    recommendedName = model.recommendedFileName
                )
                RemoteModelFile(
                    repoId = model.repoId,
                    revision = safeRevision,
                    path = name,
                    name = name,
                    // The pinned size belongs to the catalog's exact named
                    // archive. A generic/vendor variant of the same target
                    // can differ in length, so do not attach a false size.
                    sizeBytes = pinnedIntegrity.first,
                    sha256 = pinnedIntegrity.second,
                    downloadUrl = downloadUrl,
                    provider = ModelRepositoryProvider.HUGGING_FACE,
                    bundleRole = ImageEngineBundleComponentRole.DIFFUSION,
                    relativePath = name
                )
            }
        }.onFailure { error ->
            errors += "${endpoint.removePrefix("https://")}: ${error.message}"
        }.getOrNull()
        if (file != null) return file
    }
    error("Qualcomm QNN 生图 release assets 读取失败：${model.repoId}。详情：${errors.joinToString("；")}")
}

internal fun recommendedVisionBundleFilesVia(
    port: ModelScopeRecommendedCatalogPort,
    model: ModelScopeRecommendedModel
): List<RemoteModelFile> {
    val bundle = model.visionModelBundle ?: error("${model.title} 没有配置多模态模型包。")
    val fileListCache = mutableMapOf<String, List<RemoteModelFile>>()
    return bundle.components.map { component ->
        val cacheKey = "${component.provider.name}:${component.repoId}:${component.revision}"
        val files = fileListCache.getOrPut(cacheKey) {
            port.listModelFiles(
                input = component.repoId,
                revision = component.revision,
                provider = component.provider,
                extensions = MODEL_FILE_EXTENSIONS
            )
        }
        val match = files.firstOrNull { it.path.equals(component.fileName, ignoreCase = true) } ?:
            files.firstOrNull { it.name.equals(component.fileName.substringAfterLast('/'), ignoreCase = true) }
        if (match == null && component.required) {
            error("多模态模型包缺少组件：${component.role.label} / ${component.fileName}")
        }
        match?.copy(
            visionBundleRole = component.role,
            relativePath = component.relativePath
        )
    }.filterNotNull()
}

internal fun recommendedQairtChatFileVia(
    port: ModelScopeRecommendedCatalogPort,
    model: ModelScopeRecommendedModel,
    preferredChipsets: List<String>
): RemoteModelFile {
    val huggingFaceEndpoints = port.huggingFaceEndpoints
    val client = port.client
    require(model.chatRuntime == RecommendedChatRuntime.GENIEX_QAIRT) {
        "${model.title} 不是 GenieX QAIRT 聊天引擎推荐。"
    }
    val safeRevision = model.revision.ifBlank { "main" }
    if (model.provider == ModelRepositoryProvider.MODELSCOPE) {
        // Qualcomm's official ModelScope publisher repositories carry the same
        // release_assets.json contract, pinned to an immutable repository
        // revision. Resolve the metadata through ModelScope's own file listing
        // so no Hugging Face endpoint or token is involved on this path.
        val releaseFile = port.listModelFiles(
            input = model.repoId,
            revision = safeRevision,
            provider = model.provider,
            extensions = setOf("json")
        ).firstOrNull {
            it.path.equals("release_assets.json", ignoreCase = true) ||
                it.name.equals("release_assets.json", ignoreCase = true)
        } ?: error("ModelScope 发布页 ${model.repoId}@$safeRevision 缺少 release_assets.json。")
        return runCatching {
            client.newCall(modelScopeRequest(releaseFile.downloadUrl)).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val root = JSONObject(response.body?.string().orEmpty())
                val asset = root.selectGenieXQairtAsset(preferredChipsets)
                val downloadUrl = asset.downloadUrl
                val name = downloadUrl.substringBefore('?').substringAfterLast('/').ifBlank {
                    model.recommendedFileName.ifBlank { "${model.id}.zip" }
                }
                RemoteModelFile(
                    repoId = model.repoId,
                    revision = safeRevision,
                    path = name,
                    name = name,
                    sizeBytes = null,
                    sha256 = null,
                    downloadUrl = downloadUrl,
                    provider = ModelRepositoryProvider.MODELSCOPE
                )
            }
        }.getOrElse { error ->
            error("Qualcomm QAIRT release assets 读取失败：${model.repoId}。详情：${error.message}")
        }
    }
    val errors = mutableListOf<String>()
    for (endpoint in huggingFaceEndpoints) {
        val url = "$endpoint/${model.repoId.urlEncodePath()}/resolve/${safeRevision.urlEncode()}/release_assets.json"
        val file = runCatching {
            client.newCall(modelScopeRequest(url)).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val root = JSONObject(response.body?.string().orEmpty())
                val asset = root.selectGenieXQairtAsset(preferredChipsets)
                val downloadUrl = preferredHuggingFaceMirrorUrl(asset.downloadUrl, huggingFaceEndpoints)
                val name = downloadUrl.substringBefore('?').substringAfterLast('/').ifBlank {
                    model.recommendedFileName.ifBlank { "${model.id}.zip" }
                }
                RemoteModelFile(
                    repoId = model.repoId,
                    revision = safeRevision,
                    path = name,
                    name = name,
                    sizeBytes = null,
                    sha256 = null,
                    downloadUrl = downloadUrl,
                    provider = ModelRepositoryProvider.HUGGING_FACE
                )
            }
        }.onFailure { error ->
            errors += "${endpoint.removePrefix("https://")}: ${error.message}"
        }.getOrNull()
        if (file != null) return file
    }
    error("Qualcomm QAIRT release assets 读取失败：${model.repoId}。详情：${errors.joinToString("；")}")
}
