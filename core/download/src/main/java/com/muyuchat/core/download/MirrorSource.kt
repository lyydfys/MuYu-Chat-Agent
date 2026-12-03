package com.muyuchat.core.download

/**
 * A byte-identical mirror of the artifacts a catalog entry downloads.
 *
 * A mirror only changes the HTTP origin that transfers the bytes: the catalog entry keeps its
 * provider, `repoId`, `revision`, size and SHA-256 pins, and [RemoteModelFile.sourceIdentity] is
 * therefore unchanged for an already installed package. Only `downloadUrl` is replaced with
 * `https://hf-mirror.com/<mirrorRepo>/resolve/<mirrorRevision>/<path>`.
 *
 * [revision] must be an immutable commit. A branch name would let the mirrored bytes drift away
 * from the catalog pins between two downloads, so a floating revision is rejected at construction
 * time instead of being accepted as a slow-moving corruption source.
 *
 * [pathPrefix] is the optional repository-relative directory that holds the mirrored copies. It is
 * stripped before a mirrored file is matched against the catalog's own path, so a mirror repository
 * may keep the upstream layout under a prefix without renaming any file.
 */
enum class MirrorSourceProvider {
    HUGGING_FACE
}

data class MirrorSource(
    val provider: MirrorSourceProvider = MirrorSourceProvider.HUGGING_FACE,
    val repoId: String,
    val revision: String,
    val pathPrefix: String? = null
) {
    init {
        require(repoId.trim().split('/').count { it.isNotBlank() } == 2) {
            "镜像源必须是 owner/name 形式的 Hugging Face 仓库：$repoId"
        }
        require(COMMIT_REVISION.matches(revision)) {
            "镜像源 revision 必须钉到不可变 commit（40 位小写十六进制），不能使用分支名或标签：$revision"
        }
    }

    /** Repository-relative directory holding the mirrored copies, or null when they sit at the root. */
    internal val normalizedPathPrefix: String? = pathPrefix
        ?.trim()
        ?.replace('\\', '/')
        ?.trim('/')
        ?.takeIf { it.isNotBlank() }

    /**
     * Catalog-relative path of [repositoryPath], or null when the file lives outside [pathPrefix]
     * and therefore cannot represent a catalog artifact.
     */
    internal fun catalogPathFor(repositoryPath: String): String? {
        val normalized = repositoryPath.trim().replace('\\', '/').trimStart('/')
        val prefix = normalizedPathPrefix ?: return normalized
        return when {
            normalized.equals(prefix, ignoreCase = true) -> null
            normalized.startsWith("$prefix/", ignoreCase = true) -> normalized.substring(prefix.length + 1)
            else -> null
        }
    }

    private companion object {
        val COMMIT_REVISION = Regex("^[0-9a-f]{40}$")
    }
}
