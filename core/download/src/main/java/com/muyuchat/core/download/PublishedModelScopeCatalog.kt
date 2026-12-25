package com.muyuchat.core.download

/**
 * Serve complete, pinned recommendations without an upstream listing or a remote mirror lookup.
 * The original coordinates are part of the install directory and resume identity. Only the
 * transport changes. The regular resolvers still check component roles, sizes and catalog pins.
 */
internal object PublishedModelScopeCatalog {
    private val byModel by lazy {
        publishedArtifactRows.groupBy({ it.substringBefore('|') }, ::parse)
    }

    val modelIds: Set<String> get() = byModel.keys

    fun portFor(
        model: ModelScopeRecommendedModel,
        upstream: ModelScopeRecommendedCatalogPort
    ): ModelScopeRecommendedCatalogPort? {
        val files = byModel[model.id] ?: return null
        if (DEFAULT_RECOMMENDED_MODELS.none { it == model }) return null
        return object : ModelScopeRecommendedCatalogPort by upstream {
            override fun listModelFiles(
                input: String,
                revision: String,
                provider: ModelRepositoryProvider,
                extensions: Set<String>
            ): List<RemoteModelFile> = files.filter {
                it.repoId == input && it.revision == revision && it.provider == provider &&
                    it.name.substringAfterLast('.').lowercase() in extensions
            }

            override fun listGgufFiles(
                input: String,
                revision: String,
                provider: ModelRepositoryProvider
            ) = listModelFiles(input, revision, provider, setOf("gguf"))
        }
    }

    private val repositoryPattern = Regex("lyydfys/[A-Za-z0-9._-]+")
    private val commitPattern = Regex("[0-9a-f]{40}")

    private fun parse(row: String): RemoteModelFile {
        val fields = row.split('|')
        require(fields.size == 11)
        val repo = fields[7]
        val commit = fields[8]
        val path = fields[9]
        require(repo.matches(repositoryPattern) && commit.matches(commitPattern))
        require(path.split('/').none { it.isBlank() || it == "." || it == ".." })
        return RemoteModelFile(
            provider = ModelRepositoryProvider.valueOf(fields[1]),
            repoId = fields[2],
            revision = fields[3],
            path = fields[4],
            name = fields[4].substringAfterLast('/'),
            sizeBytes = fields[5].toLong().also { require(it > 0) },
            sha256 = requireNotNull(normalizedRemoteSha256OrNull(fields[6])),
            license = fields[10].ifBlank { null },
            downloadUrl = "https://modelscope.cn/models/$repo/resolve/$commit/${path.urlEncodePath()}"
        )
    }
}
