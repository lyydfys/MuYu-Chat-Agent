package com.muyuchat.core.download

import okhttp3.OkHttpClient

/**
 * Mirror-first transfer-source resolution for catalog entries that declare [MirrorSource]s.
 *
 * Contract:
 *  - An entry without mirror sources keeps the existing provider path verbatim: no extra request
 *    is issued and every returned [RemoteModelFile] is unchanged.
 *  - An entry with a mirror source has its Hugging Face tree listed first, through the same
 *    front-door endpoint list (`DEFAULT_HUGGING_FACE_ENDPOINTS`: `hf-mirror.com` then
 *    `huggingface.co`) that every other Hugging Face transfer already uses. A file matched by the
 *    catalog path (or, for a single-segment catalog path, by basename) becomes the download
 *    source: `https://hf-mirror.com/<mirrorRepo>/resolve/<mirrorRevision>/<path>`.
 *  - The mirror's reported size and SHA-256 must agree with the byte contract already resolved
 *    from the provider (for image components that contract is the catalog pin). A mirror that
 *    reports different bytes fails the resolution instead of installing them or silently
 *    installing the provider bytes.
 *  - A failed listing (HTTP 401/404/5xx or a network timeout), a missing entry, or a fragmentary
 *    entry that carries no real SHA-256 is a miss: resolution keeps the provider URL, exactly as
 *    it behaved before mirror sources existed.
 */
internal interface ModelScopeMirrorPort {
    val client: OkHttpClient
    val huggingFaceEndpoints: List<String>
}

/** One mirror source whose repository tree was successfully listed. */
internal data class MirrorSourceListing(
    val source: MirrorSource,
    val files: List<RemoteModelFile>
)

/** Mirrors may hold any artifact type the catalog can download, including MNN sidecars. */
internal val MIRROR_SOURCE_FILE_EXTENSIONS: Set<String> =
    MODEL_FILE_EXTENSIONS + MNN_MODEL_FILE_EXTENSIONS

/**
 * Lists every configured mirror in declaration order. Sources whose tree could not be listed are
 * dropped, so callers can treat an empty result as "no mirror hit" without a malformed source
 * aborting the download.
 */
internal fun mirrorSourceListingsFor(
    port: ModelScopeMirrorPort,
    sources: List<MirrorSource>
): List<MirrorSourceListing> {
    if (sources.isEmpty()) return emptyList()
    return buildList {
        for (source in sources) {
            val files = listMirrorRepositoryFilesOrNull(port, source) ?: continue
            if (files.isEmpty()) continue
            add(MirrorSourceListing(source, files))
        }
    }
}

/**
 * Rewrites the transfer URL of every resolved file that the mirror serves with the same bytes.
 * Everything that identifies the artifact ([RemoteModelFile.repoId], revision, path, name, role
 * and the size/SHA-256 contract where it exists) stays untouched, so an installed or partially
 * downloaded package keeps its identity and resume receipt.
 */
internal fun applyMirrorDownloadSources(
    port: ModelScopeMirrorPort,
    listings: List<MirrorSourceListing>,
    resolvedFiles: List<RemoteModelFile>
): List<RemoteModelFile> {
    if (listings.isEmpty() || resolvedFiles.isEmpty()) return resolvedFiles
    return resolvedFiles.map { resolved ->
        val hit = listings.firstNotNullOfOrNull { listing ->
            mirrorEntryFor(listing, resolved)?.let { entry -> listing.source to entry }
        } ?: return@map resolved
        resolved.withMirrorTransfer(port.huggingFaceEndpoints, hit.first, hit.second)
    }
}

/**
 * Transfer URL of [repositoryPath] inside a mirror repository. The canonical `huggingface.co`
 * provenance URL is rewritten by the same [preferredHuggingFaceMirrorUrl] policy used by
 * [huggingFacePreferredTransferUrl], so the mirror host can never fall outside the existing
 * Hugging Face front-door list.
 */
internal fun mirrorSourceDownloadUrl(
    source: MirrorSource,
    repositoryPath: String,
    huggingFaceEndpoints: List<String>
): String {
    val canonical = "https://huggingface.co/${source.repoId.urlEncodePath()}/resolve/" +
        "${source.revision.urlEncode()}/${repositoryPath.urlEncodePath()}"
    return preferredHuggingFaceMirrorUrl(canonical, huggingFaceEndpoints)
}

private fun listMirrorRepositoryFilesOrNull(
    port: ModelScopeMirrorPort,
    source: MirrorSource
): List<RemoteModelFile>? {
    val client = port.client
    val huggingFaceEndpoints = port.huggingFaceEndpoints
    for (endpoint in huggingFaceEndpoints) {
        val url = "${endpoint.trimEnd('/')}/api/models/${source.repoId.urlEncodePath()}/tree/" +
            "${source.revision.urlEncode()}?recursive=true"
        val listed = runCatching {
            client.newCall(modelScopeRequest(url)).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                collectGgufFiles(
                    repoId = source.repoId,
                    revision = source.revision,
                    endpoint = endpoint,
                    body = response.body?.string().orEmpty(),
                    provider = ModelRepositoryProvider.HUGGING_FACE,
                    extensions = MIRROR_SOURCE_FILE_EXTENSIONS,
                    huggingFaceEndpoints = huggingFaceEndpoints
                )
            }
        }.getOrNull() ?: continue
        // A reachable tree that contains no downloadable artifact is an authoritative miss; only
        // a transport/HTTP failure is worth retrying on the next endpoint.
        return listed
    }
    return null
}

private fun mirrorEntryFor(
    listing: MirrorSourceListing,
    resolved: RemoteModelFile
): RemoteModelFile? {
    // A mirror entry only counts when it carries the byte contract itself (a positive size and a
    // real 64-hex SHA-256). A 40-hex Git blob or a missing size proves nothing about the mirrored
    // bytes, so such an entry must not replace the provider transfer URL.
    val proofCarryingEntries = listing.files.filter { entry ->
        entry.sizeBytes?.let { it > 0L } == true && normalizedRemoteSha256OrNull(entry.sha256) != null
    }
    val catalogPath = resolved.path.trim().replace('\\', '/').trimStart('/')
    proofCarryingEntries.firstOrNull { entry ->
        listing.source.catalogPathFor(entry.path)?.equals(catalogPath, ignoreCase = true) == true
    }?.let { return it }
    if ('/' in catalogPath) return null
    // The catalog may name a single file without its repository directory (for example an MNN
    // sidecar or a top-level GGUF); in that case the mirrored basename identifies it.
    return proofCarryingEntries.firstOrNull { entry ->
        listing.source.catalogPathFor(entry.path)
            ?.substringAfterLast('/')
            ?.equals(catalogPath, ignoreCase = true) == true
    }
}

private fun RemoteModelFile.withMirrorTransfer(
    huggingFaceEndpoints: List<String>,
    source: MirrorSource,
    mirrorEntry: RemoteModelFile
): RemoteModelFile {
    val catalogSize = sizeBytes?.takeIf { it > 0L }
    val catalogSha256 = normalizedRemoteSha256OrNull(sha256)
    val mirrorSize = mirrorEntry.sizeBytes?.takeIf { it > 0L } ?: return this
    val mirrorSha256 = normalizedRemoteSha256OrNull(mirrorEntry.sha256) ?: return this
    if (catalogSize != null) {
        require(catalogSize == mirrorSize) {
            "镜像 ${source.repoId} 中的 ${mirrorEntry.path} 大小与目录不一致：目录 $catalogSize，" +
                "镜像 $mirrorSize。已拒绝使用该镜像下载。"
        }
    }
    if (catalogSha256 != null) {
        require(catalogSha256.equals(mirrorSha256, ignoreCase = true)) {
            "镜像 ${source.repoId} 中的 ${mirrorEntry.path} SHA-256 与目录不一致：目录 $catalogSha256，" +
                "镜像 $mirrorSha256。已拒绝使用该镜像下载。"
        }
    }
    return copy(
        sizeBytes = catalogSize ?: mirrorSize,
        sha256 = catalogSha256 ?: mirrorSha256,
        downloadUrl = mirrorSourceDownloadUrl(source, mirrorEntry.path, huggingFaceEndpoints)
    )
}
