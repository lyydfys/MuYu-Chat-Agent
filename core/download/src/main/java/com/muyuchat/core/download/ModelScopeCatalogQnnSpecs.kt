package com.muyuchat.core.download

internal fun qnnZipComponent(
    repoId: String,
    fileName: String,
    revision: String = "main",
    expectedSizeBytes: Long? = null,
    sha256: String? = null
): List<ImageEngineBundleComponentSpec> = listOf(
    ImageEngineBundleComponentSpec(
        role = ImageEngineBundleComponentRole.DIFFUSION,
        repoId = repoId,
        revision = revision,
        provider = ModelRepositoryProvider.HUGGING_FACE,
        fileName = fileName,
        expectedSizeBytes = expectedSizeBytes,
        sha256 = sha256
    )
)

internal data class QnnContextIdentity(
    val sizeBytes: Long,
    val sha256: String
)

internal val QNN_SD15_VAE_ENCODER_IDENTITIES = mapOf(
    "cyberrealistic_sd15_qnn228" to QnnContextIdentity(
        sizeBytes = 41_438_176L,
        sha256 = "18e3c15d0a5ee3a66a5831ee7201e3bbb90ce5aedc71a396db3042ff0871de97"
    ),
    "realisticvisionhyper_sd15_qnn228" to QnnContextIdentity(
        sizeBytes = 58_866_672L,
        sha256 = "daea7ad9561c6eee914d832a3a5317f6298a19944450bd99fc2a6da9a77c1469"
    ),
    "dreamshaper_sd15_qnn228" to QnnContextIdentity(
        sizeBytes = 58_809_328L,
        sha256 = "2d42203ed412be2669d3665e873450591de540170a32c0672329044b9e97985f"
    ),
    "meinamix_sd15_qnn228" to QnnContextIdentity(
        sizeBytes = 41_438_176L,
        sha256 = "f4835b45e2e937569b63b191e48b3a31f38ed0810b1e0c9ee7d4ff8442db02df"
    ),
    "anythingv5_qnn228" to QnnContextIdentity(
        sizeBytes = 58_862_576L,
        sha256 = "423592eec6591f5a5b36942bad2ddadff4913090b1d5fc01e4fa0eb7da355001"
    ),
    "qteamix_qnn228" to QnnContextIdentity(
        sizeBytes = 58_870_768L,
        sha256 = "02068217ebd78a4b5180ad289a374e6c1a66d996f36fef85c31c8a936786bcfe"
    ),
    "absolutereality_qnn228" to QnnContextIdentity(
        sizeBytes = 58_866_672L,
        sha256 = "de8bb60225d97c1a81b4194590a625874f89a94066cd49c9d4abcaf0482e0713"
    ),
    "cuteyukimix_qnn228" to QnnContextIdentity(
        sizeBytes = 58_862_576L,
        sha256 = "85f69617a14796f6de42dbf424e6bc2376c3de36564fe8e6e59ea8b6b98a9987"
    ),
    "chilloutmix_qnn228" to QnnContextIdentity(
        sizeBytes = 58_866_672L,
        sha256 = "2fa2cf3367262b93011b8c38599a5df8be1559a6d579f537029cc505f469ec99"
    )
)

internal fun sd15QnnSmokeSpecs(
    recommendationId: String
): List<ImageEngineQnnSmokeSpec> {
    val encoderIdentity = requireNotNull(
        QNN_SD15_VAE_ENCODER_IDENTITIES[recommendationId]
    ) { "Missing pinned SD1.5 VAE encoder identity for $recommendationId." }
    return listOf(
        ImageEngineQnnSmokeSpec(
            graphName = "model",
            contextBinary = "unet.bin",
            width = 512,
            height = 512,
            steps = 1,
            timeoutSeconds = 180,
            prompt = "a small ceramic cup on a bright wooden desk",
            inputs = listOf(
                ImageEngineQnnSmokeTensorSpec("sample", "uint16", listOf(1, 4, 64, 64)),
                ImageEngineQnnSmokeTensorSpec("timestamp", "int32", listOf(1)),
                ImageEngineQnnSmokeTensorSpec("text_embedding", "uint16", listOf(1, 77, 768))
            ),
            outputs = listOf(
                ImageEngineQnnSmokeTensorSpec("output", "uint16", listOf(1, 4, 64, 64), role = "output")
            )
        ),
        ImageEngineQnnSmokeSpec(
            graphName = "model",
            contextBinary = "vae_decoder.bin",
            width = 512,
            height = 512,
            steps = 1,
            timeoutSeconds = 180,
            prompt = "vae decoder smoke",
            inputs = listOf(
                ImageEngineQnnSmokeTensorSpec("input", "uint16", listOf(1, 4, 64, 64))
            ),
            outputs = listOf(
                ImageEngineQnnSmokeTensorSpec("output", "uint16", listOf(1, 3, 512, 512), role = "output")
            )
        ),
        ImageEngineQnnSmokeSpec(
            graphName = "model",
            contextBinary = "vae_encoder.bin",
            expectedContextSizeBytes = encoderIdentity.sizeBytes,
            expectedContextSha256 = encoderIdentity.sha256,
            width = 512,
            height = 512,
            steps = 1,
            timeoutSeconds = 180,
            prompt = "vae encoder smoke",
            inputs = listOf(
                ImageEngineQnnSmokeTensorSpec("input", "uint16", listOf(1, 3, 512, 512))
            ),
            outputs = listOf(
                ImageEngineQnnSmokeTensorSpec("mean", "uint16", listOf(1, 4, 64, 64), role = "output"),
                ImageEngineQnnSmokeTensorSpec("std", "uint16", listOf(1, 4, 64, 64), role = "output")
            )
        )
    )
}

internal fun sdxlQnnSmokeSpecs(): List<ImageEngineQnnSmokeSpec> = listOf(
    ImageEngineQnnSmokeSpec(
        graphName = "model",
        contextBinary = "unet.bin",
        width = 1024,
        height = 1024,
        steps = 1,
        timeoutSeconds = 300,
        prompt = "a clean product photo of a ceramic cup on a wooden desk",
        inputs = listOf(
            ImageEngineQnnSmokeTensorSpec("sample", "float32", listOf(1, 4, 128, 128)),
            ImageEngineQnnSmokeTensorSpec("encoder_hidden_states", "float32", listOf(1, 77, 2048)),
            ImageEngineQnnSmokeTensorSpec("timestamp", "int32", listOf(1)),
            ImageEngineQnnSmokeTensorSpec("time_ids", "float32", listOf(1, 6)),
            ImageEngineQnnSmokeTensorSpec("text_embeds", "float32", listOf(1, 1280))
        ),
        outputs = listOf(
            ImageEngineQnnSmokeTensorSpec("output", "float32", listOf(1, 4, 128, 128), role = "output")
        )
    ),
    ImageEngineQnnSmokeSpec(
        graphName = "model",
        contextBinary = "vae_decoder.bin",
        // Published SDXL packages carry a 512 decoder graph. The
        // production SDXL path decodes a 128x128 latent through
        // overlapping 64x64 tiles and merges the 512x512 outputs.
        width = 512,
        height = 512,
        steps = 1,
        timeoutSeconds = 300,
        prompt = "sdxl vae decoder smoke",
        inputs = listOf(
            ImageEngineQnnSmokeTensorSpec("input", "float32", listOf(1, 4, 64, 64))
        ),
        outputs = listOf(
            ImageEngineQnnSmokeTensorSpec("output", "float32", listOf(1, 3, 512, 512), role = "output")
        )
    ),
    ImageEngineQnnSmokeSpec(
        graphName = "model",
        contextBinary = "vae_encoder.bin",
        width = 1024,
        height = 1024,
        steps = 1,
        timeoutSeconds = 300,
        prompt = "sdxl vae encoder smoke",
        inputs = listOf(
            ImageEngineQnnSmokeTensorSpec("input", "float32", listOf(1, 3, 1024, 1024))
        ),
        outputs = listOf(
            ImageEngineQnnSmokeTensorSpec("mean", "float32", listOf(1, 4, 128, 128), role = "output"),
            ImageEngineQnnSmokeTensorSpec("std", "float32", listOf(1, 4, 128, 128), role = "output")
        )
    )
)

internal fun sd15QnnBundle(
    id: String,
    title: String,
    repoId: String,
    fileName: String,
    revision: String = "main",
    expectedSizeBytes: Long? = null,
    sha256: String? = null,
    completeBundleRuntime: Boolean = true,
    minDeviceTier: ImageEngineMinDeviceTier = ImageEngineMinDeviceTier.SNAPDRAGON_8_GEN1,
    htpArch: Int = 68
): ImageEngineBundleSpec {
    val profile = recommendedImageExecutionProfile(id)
    return ImageEngineBundleSpec(
        id = id,
        title = title,
        components = qnnZipComponent(repoId, fileName, revision, expectedSizeBytes, sha256),
        recommendationId = id,
        runtime = ImageEngineBundleRuntime.QNN_HTP,
        accelerator = ImageEngineAccelerator.QNN_HTP,
        minDeviceTier = minDeviceTier,
        requiresQnnRuntime = true,
        requiresSmokeTest = true,
        smokeSpec = ImageEngineSmokeSpec(
            width = profile.defaults.width,
            height = profile.defaults.height,
            steps = profile.defaults.steps,
            timeoutSeconds = 240
        ),
        qnnSmokeSpecs = sd15QnnSmokeSpecs(id),
        requiredRuntimeProfile = ImageEngineQnnRuntimeProfileSpec(
            qnnSdk = "2.28",
            // The `min` context targets the publisher's broadest hardware
            // baseline. A self-contained archive may also carry several
            // physical-device transports; installation resolves the exact
            // local HTP profile instead of treating this fallback as a
            // device-admission rule.
            htpArch = htpArch,
            completeBundleRuntime = completeBundleRuntime
        ),
        executionProfile = profile
    )
}

internal fun sdxlQnnBundle(
    id: String,
    title: String,
    repoId: String,
    fileName: String,
    revision: String = "main",
    expectedSizeBytes: Long? = null,
    sha256: String? = null,
    completeBundleRuntime: Boolean = false
): ImageEngineBundleSpec {
    val recommendationId = id.removeSuffix("_bundle")
    val profile = recommendedImageExecutionProfile(recommendationId)
    return ImageEngineBundleSpec(
        id = id,
        title = title,
        components = qnnZipComponent(repoId, fileName, revision, expectedSizeBytes, sha256),
        recommendationId = recommendationId,
        runtime = ImageEngineBundleRuntime.QNN_HTP,
        accelerator = ImageEngineAccelerator.QNN_HTP,
        minDeviceTier = ImageEngineMinDeviceTier.SNAPDRAGON_8_GEN3,
        requiresQnnRuntime = true,
        requiresSmokeTest = true,
        smokeSpec = ImageEngineSmokeSpec(
            width = profile.defaults.width,
            height = profile.defaults.height,
            steps = profile.defaults.steps,
            timeoutSeconds = 360
        ),
        qnnSmokeSpecs = sdxlQnnSmokeSpecs(),
        // These archives were exported with QNN 2.28 for the SM8650/
        // HTP V75 class. The runtime contract is advisory at install
        // time; a V79 device may still download and try the package,
        // but the card and preflight must call it experimental.
        requiredRuntimeProfile = ImageEngineQnnRuntimeProfileSpec(
            qnnSdk = "2.28",
            htpArch = 75,
            completeBundleRuntime = completeBundleRuntime
        ),
        executionProfile = profile
    )
}

internal fun gen5QnnBundle(
    id: String,
    title: String,
    repoId: String,
    fileName: String,
    revision: String,
    useSd21Sidecars: Boolean = false,
    task: ImageEngineTask = ImageEngineTask.TEXT_TO_IMAGE
): ImageEngineBundleSpec {
    val recommendationId = id.removeSuffix("_bundle")
    val profile = recommendedImageExecutionProfile(recommendationId)
    return ImageEngineBundleSpec(
        id = id,
        title = title,
        components = qnnZipComponent(
            repoId = repoId,
            fileName = fileName,
            revision = revision,
            expectedSizeBytes = QAIRT_IMAGE_RELEASE_ASSET_SIZE_BYTES[recommendationId]
                ?: error("Missing pinned Gen5 QNN archive size for $recommendationId."),
            sha256 = QAIRT_IMAGE_RELEASE_ASSET_SHA256[recommendationId]
                ?: error("Missing pinned Gen5 QNN archive SHA-256 for $recommendationId.")
        ) + gen5TokenizerSidecars(useSd21Sidecars),
        recommendationId = recommendationId,
        task = task,
        runtime = ImageEngineBundleRuntime.QNN_HTP,
        accelerator = ImageEngineAccelerator.QNN_HTP,
        minDeviceTier = ImageEngineMinDeviceTier.SNAPDRAGON_8_ELITE,
        requiresQnnRuntime = true,
        requiresSmokeTest = true,
        smokeSpec = ImageEngineSmokeSpec(
            width = profile.defaults.width,
            height = profile.defaults.height,
            steps = profile.defaults.steps,
            timeoutSeconds = 300
        ),
        requiredRuntimeProfile = ImageEngineQnnRuntimeProfileSpec(
            qnnSdk = "2.45.0.260326154327",
            htpArch = 81,
            completeBundleRuntime = false
        ),
        executionProfile = profile
    )
}

internal fun gen5TokenizerSidecars(useSd21: Boolean): List<ImageEngineBundleComponentSpec> {
    val repoId = if (useSd21) {
        "sd2-community/stable-diffusion-2-1"
    } else {
        "stable-diffusion-v1-5/stable-diffusion-v1-5"
    }
    val revision = if (useSd21) {
        "bb2154823665391b4fb29b0b9cf82a198964ee05"
    } else {
        "451f4fe16113bff5a5d2269ed5ad43b0592e9a14"
    }
    val metadata = if (useSd21) {
        listOf(
            Triple("scheduler/scheduler_config.json", 345L, "4cd9b9597ca64549df35016ca02bd3450ecbac70ccd8b0465b018be4ba54fe4b"),
            Triple("tokenizer/merges.txt", 524_619L, "9fd691f7c8039210e0fced15865466c65820d09b63988b0174bfe25de299051a"),
            Triple("tokenizer/special_tokens_map.json", 460L, "f118ab3a983206e4f32583448de6bd6aae4ee21869135cef1f5848a753cdaab6"),
            Triple("tokenizer/tokenizer_config.json", 824L, "87a3154f0990fd992fd59f9d42c39520155b3d77cd543efe3f2bf011726f379d"),
            Triple("tokenizer/vocab.json", 1_059_962L, "e089ad92ba36837a0d31433e555c8f45fe601ab5c221d4f607ded32d9f7a4349")
        )
    } else {
        listOf(
            Triple("scheduler/scheduler_config.json", 308L, "699cce92eb7c122e2eb7dfdea78e6187fda76a5ed4a8e42319b85610e620e091"),
            Triple("tokenizer/merges.txt", 524_619L, "9fd691f7c8039210e0fced15865466c65820d09b63988b0174bfe25de299051a"),
            Triple("tokenizer/special_tokens_map.json", 472L, "c4864a9376a8401918425bed71fc14fc0e81f9b59ec45c1cf96cccb2df508eac"),
            Triple("tokenizer/tokenizer_config.json", 806L, "00439066fcba73de57644cf41e4e3b9f2dbb09d7f3fc2005898ba52399045882"),
            Triple("tokenizer/vocab.json", 1_059_962L, "e089ad92ba36837a0d31433e555c8f45fe601ab5c221d4f607ded32d9f7a4349")
        )
    }
    val repositorySidecars = metadata.map { (path, size, sha) ->
        ImageEngineBundleComponentSpec(
            role = if (path.startsWith("tokenizer/")) {
                ImageEngineBundleComponentRole.TOKENIZER
            } else {
                ImageEngineBundleComponentRole.CONFIG
            },
            repoId = repoId,
            revision = revision,
            provider = ModelRepositoryProvider.HUGGING_FACE,
            fileName = path,
            expectedSizeBytes = size,
            sha256 = sha,
            relativePath = path
        )
    }
    // The publisher repositories expose the legacy vocab/merges pair but not a
    // complete tokenizer.json. Pin the canonical CLIP tokenizer contract so
    // Android can execute normalization, pre-tokenization, BPE and post-processing
    // through the standard tokenizer backend instead of a handwritten approximation.
    return repositorySidecars + ImageEngineBundleComponentSpec(
        role = ImageEngineBundleComponentRole.TOKENIZER,
        repoId = "openai/clip-vit-large-patch14",
        revision = "32bd64288804d66eefd0ccbe215aa642df71cc41",
        provider = ModelRepositoryProvider.HUGGING_FACE,
        fileName = "tokenizer.json",
        expectedSizeBytes = 2_224_003L,
        sha256 = "a83e0809aa4c3af7208b2df632a7a69668c6d48775b3c3fe4e1b1199d1f8b8f4",
        relativePath = "tokenizer/tokenizer.json"
    )
}
