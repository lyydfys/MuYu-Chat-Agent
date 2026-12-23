package com.muyuchat.core.download

import java.net.SocketTimeoutException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract tests for [MirrorSource]: mirror-first transfer resolution, its fallback to the
 * provider path, and the byte contract a mirror must not weaken.
 *
 * No test reaches the network: every request goes through an OkHttp interceptor that answers from
 * a fixture, and the fixture bytes/paths mirror the real repositories
 * (`lyydfys/mca-gemma4_12b_litertlm_gpu` and `lyydfys/mca-longcat_image_q4`).
 */
class MirrorSourceResolutionTest {
    private val modelScopeEndpoint = "https://modelscope.test"
    private val mirrorEndpoint = "https://hf-mirror.test"
    private val huggingFaceUpstreamEndpoint = "https://huggingface.test"

    private val gemmaMirrorRepo = "lyydfys/mca-gemma4_12b_litertlm_gpu"
    private val gemmaMirrorRevision = "e1037233e9eab9ae491beeb1599157225389179d"
    private val longCatMirrorRepo = "lyydfys/mca-longcat_image_q4"
    private val longCatMirrorRevision = "c07daa7b899ed78258b2425555849c982573afec"

    /**
     * The 14 catalog entries wired to their own byte-verified mirror repositories in addition to
     * the two pre-existing mirrors above. Each revision is the immutable commit the mirror was
     * uploaded and byte-checked at (mirror LFS oid == catalog SHA-256), so a hit can only change
     * where the identical bytes are transferred from.
     */
    private val newlyMirroredEntries = mapOf(
        "bitcpm4_cann_1b_tq2" to
            ("lyydfys/mca-bitcpm4_cann_1b_tq2" to "fd937cf46d84eac8b05bdc5bb27c5ac0443afa2d"),
        "bitcpm4_cann_3b_tq2" to
            ("lyydfys/mca-bitcpm4_cann_3b_tq2" to "d8bb47d25f6a53a02cd610f0f119d4972b30e235"),
        "bitcpm4_cann_8b_tq2" to
            ("lyydfys/mca-bitcpm4_cann_8b_tq2" to "5de49b9c0304e1c4774a5c32bff28e013d7e4754"),
        "flux2_klein_4b_q4" to
            ("lyydfys/mca-flux2_klein_4b_q4" to "eb3050f7d01a83d238d5541d71cfeb73e7b34a31"),
        "gemma4_12b_litertlm_cpu" to
            ("lyydfys/mca-gemma4_12b_litertlm_cpu" to "e171ab3b05c8d828a7c137249a1c6eb1597fff68"),
        "gemma4_e2b_litertlm_npu" to
            ("lyydfys/mca-gemma4_e2b_litertlm_npu" to "c0142154595e10cc108a8e6162aea626f23f1100"),
        "glm47_flash_tq1" to
            ("lyydfys/mca-glm47_flash_tq1" to "3b4561ffb1fd0c129ceea35acd1f2cd35a8258d3"),
        "google_gemma4_26b_a4b_iq2_xxs" to
            ("lyydfys/mca-google_gemma4_26b_a4b_iq2_xxs" to
                "18b13e883f7e25398348dcfd5ac5d7a464c91fd2"),
        "minicpm_v46_q4" to
            ("lyydfys/mca-minicpm_v46_q4" to "8f463e70fce1f7038dba286bcbf10d69a687ea3a"),
        "qwen35_35b_a3b_iq2_xxs" to
            ("lyydfys/mca-qwen35_35b_a3b_iq2_xxs" to "f26864085630d50c03375d4a8f797c88d4369167"),
        "qwen_image_2512_q2" to
            ("lyydfys/mca-qwen_image_2512_q2" to "3c471f4b32dfab64916023dfa1eac2cbe3c096ff"),
        "z_image_turbo_q4" to
            ("lyydfys/mca-z_image_turbo_q4" to "ac91ccab6e7d6601d175a9d9d142f61fc487234d")
    )
    private val immutableCommit = Regex("^[0-9a-f]{40}$")

    private val gemmaUpstreamRepo = "litert-community/gemma-4-12B-it-litert-lm"
    private val gemmaGpuName = "gemma-4-12B-it-gpu.litertlm"
    private val gemmaGpuSize = 6_195_740_192L
    private val gemmaGpuSha = "ee487447dccb5f24aab4f29b03f3088f08b6ad84f01420ca3d899df87e3f774b"
    private val gemmaCpuName = "gemma-4-12B-it.litertlm"
    private val gemmaCpuSize = 6_883_278_368L
    private val gemmaCpuSha = "58fd31b778ca2c21c80d634fb34fc5a89d11d563a38dfd3cbf1b40dbf252a8b6"
    private val gemmaWebName = "gemma-4-12B-it-web.litertlm"
    private val gemmaWebSize = 5_986_074_624L
    private val gemmaWebSha = "d37f9392b4f093b470b50b72624c9a752cc0b288ed549b769037cbbd04024449"
    private val gemmaE2bUpstreamRepo = "litert-community/gemma-4-E2B-it-litert-lm"
    private val gemmaE2bGpuName = "gemma-4-E2B-it-gpu.litertlm"
    private val gemmaE2bGpuSize = 2_340_870_772L
    private val gemmaE2bGpuSha = "d3cfec6ae2e027a994e51366d44dbf522ec7531a4a35fbbfcd3e9cc9b927afc1"

    private val sdTurboRepo = "AI-ModelScope/sd-turbo"
    private val sdTurboRevision = "dc8a205ed5961a45a1b99c2913a194e616bd284b"
    private val sdTurboName = "sd_turbo.safetensors"
    private val sdTurboSize = 5_214_561_328L
    private val sdTurboSha = "3f067a1b943cf162f2b8f8588f6cf5824bd5b4c7d1d88d87164b9ca123616549"

    @Test
    fun mirrorSourceMustPinAnImmutableCommit() {
        listOf("main", "master", "v1.0", "e103723").forEach { revision ->
            val failure = runCatching {
                MirrorSource(repoId = gemmaMirrorRepo, revision = revision)
            }.exceptionOrNull()
            assertTrue("$revision must be rejected", failure is IllegalArgumentException)
        }
        val source = MirrorSource(repoId = gemmaMirrorRepo, revision = gemmaMirrorRevision)
        assertEquals(MirrorSourceProvider.HUGGING_FACE, source.provider)
        assertNull(source.pathPrefix)
    }

    @Test
    fun mirrorDownloadUrlReusesTheHuggingFaceFrontDoorPolicy() {
        val source = MirrorSource(repoId = gemmaMirrorRepo, revision = gemmaMirrorRevision)

        assertEquals(
            "https://hf-mirror.com/$gemmaMirrorRepo/resolve/$gemmaMirrorRevision/$gemmaGpuName",
            mirrorSourceDownloadUrl(source, gemmaGpuName, DEFAULT_HUGGING_FACE_ENDPOINTS)
        )
        assertEquals(
            "$mirrorEndpoint/$gemmaMirrorRepo/resolve/$gemmaMirrorRevision/$gemmaGpuName",
            mirrorSourceDownloadUrl(source, gemmaGpuName, listOf(mirrorEndpoint, huggingFaceUpstreamEndpoint))
        )
        // `huggingface.co` stays inside the same policy list, never a second allowlist.
        assertEquals(
            "https://huggingface.co/$gemmaMirrorRepo/resolve/$gemmaMirrorRevision/$gemmaGpuName",
            mirrorSourceDownloadUrl(source, gemmaGpuName, listOf("https://huggingface.co"))
        )
    }

    @Test
    fun gemmaLiteRtGpuEntryPrefersItsOwnMirrorAndKeepsTheProviderIdentity() {
        val requests = mutableListOf<String>()
        val client = ModelScopeClient(
            client = listingClient { request ->
                requests += request.url.toString()
                when {
                    request.isMirrorTree(gemmaMirrorRepo) -> okResponse(
                        request,
                        huggingFaceTree(
                            ".gitattributes" to Pair(1_583L, null),
                            gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha),
                            "manifest.json" to Pair(842L, null)
                        )
                    )

                    request.isModelScopeListing(gemmaUpstreamRepo) -> okResponse(
                        request,
                        modelScopeListing(
                            gemmaCpuName to Pair(gemmaCpuSize, gemmaCpuSha),
                            gemmaWebName to Pair(gemmaWebSize, gemmaWebSha),
                            gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha)
                        )
                    )

                    else -> null
                }
            },
            endpoints = listOf(modelScopeEndpoint),
            huggingFaceEndpoints = listOf(mirrorEndpoint, huggingFaceUpstreamEndpoint)
        )
        val model = gemmaGpuModel(client)

        val files = client.listRecommendedFiles(model)
        val primary = client.recommendedFile(model)

        // The mirror tree is consulted before the provider decides the transfer source.
        assertEquals(2, requests.count { it.startsWith("$mirrorEndpoint/api/models/$gemmaMirrorRepo/tree/") })
        assertTrue(requests.first().startsWith("$mirrorEndpoint/api/models/$gemmaMirrorRepo/tree/"))
        assertTrue(requests.first().contains(gemmaMirrorRevision))
        assertEquals(3, files.size)

        assertEquals(
            "$mirrorEndpoint/$gemmaMirrorRepo/resolve/$gemmaMirrorRevision/$gemmaGpuName",
            primary.downloadUrl
        )
        assertEquals(gemmaGpuSize, primary.sizeBytes)
        assertEquals(gemmaGpuSha, primary.sha256)
        // Only the transfer origin changes: provenance, revision and identity stay on the provider.
        assertEquals(gemmaUpstreamRepo, primary.repoId)
        assertEquals("master", primary.revision)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, primary.provider)
        assertEquals(gemmaGpuName, primary.path)
        assertEquals(primary.downloadUrl, files.single { it.name == gemmaGpuName }.downloadUrl)
        // Every other file in the repository keeps its provider URL, so the list content is intact.
        assertTrue(
            files.filterNot { it.name == gemmaGpuName }
                .all { it.downloadUrl.startsWith("$modelScopeEndpoint/models/$gemmaUpstreamRepo/") }
        )
        // A mirror URL is not part of the artifact identity, so resume receipts and installed
        // packages stay compatible with an acquisition from the provider host.
        files.forEach { file ->
            assertEquals(
                file.sourceIdentity(),
                file.copy(downloadUrl = "$modelScopeEndpoint/models/$gemmaUpstreamRepo/resolve/master/${file.path}")
                    .sourceIdentity()
            )
        }
    }

    @Test
    fun gemmaLiteRtGpuEntryFallsBackToTheProviderWhenTheMirrorIsUnavailable() {
        listOf(404, 401, 503).forEach { status ->
            val requests = mutableListOf<String>()
            val client = gemmaClient(requests) { request ->
                when {
                    request.isMirrorTree(gemmaMirrorRepo) -> emptyResponse(request, status)
                    request.isModelScopeListing(gemmaUpstreamRepo) -> okResponse(
                        request,
                        modelScopeListing(gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha))
                    )

                    else -> null
                }
            }

            val primary = client.recommendedFile(gemmaGpuModel(client))

            assertTrue(
                "HTTP $status must be attempted",
                requests.any { it.startsWith("$mirrorEndpoint/api/models/") }
            )
            assertEquals(
                "$modelScopeEndpoint/models/$gemmaUpstreamRepo/resolve/master/$gemmaGpuName",
                primary.downloadUrl
            )
            assertEquals(gemmaGpuSize, primary.sizeBytes)
            assertEquals(gemmaGpuSha, primary.sha256)
        }
    }

    @Test
    fun gemmaLiteRtGpuEntryFallsBackToTheProviderWhenTheMirrorTimesOut() {
        val requests = mutableListOf<String>()
        val client = gemmaClient(requests) { request ->
            when {
                request.isMirrorTree(gemmaMirrorRepo) -> throw SocketTimeoutException("mirror read timed out")
                request.isModelScopeListing(gemmaUpstreamRepo) -> okResponse(
                    request,
                    modelScopeListing(gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha))
                )

                else -> null
            }
        }

        val primary = client.recommendedFile(gemmaGpuModel(client))

        assertTrue(requests.any { it.startsWith("$mirrorEndpoint/api/models/") })
        assertEquals(
            "$modelScopeEndpoint/models/$gemmaUpstreamRepo/resolve/master/$gemmaGpuName",
            primary.downloadUrl
        )
    }

    @Test
    fun gemmaLiteRtGpuEntryFallsBackToTheProviderWhenTheMirrorHoldsNoMatchingFile() {
        val requests = mutableListOf<String>()
        val client = gemmaClient(requests) { request ->
            when {
                // A reachable mirror missing the required artifact is a miss, not a hit.
                request.isMirrorTree(gemmaMirrorRepo) -> okResponse(
                    request,
                    huggingFaceTree(".gitattributes" to Pair(1_583L, null))
                )

                request.isModelScopeListing(gemmaUpstreamRepo) -> okResponse(
                    request,
                    modelScopeListing(gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha))
                )

                else -> null
            }
        }

        val primary = client.recommendedFile(gemmaGpuModel(client))

        assertEquals(
            "$modelScopeEndpoint/models/$gemmaUpstreamRepo/resolve/master/$gemmaGpuName",
            primary.downloadUrl
        )
    }

    @Test
    fun mirrorEntryWithoutARealSha256IsNotAUsedTransferSource() {
        val client = gemmaClient(mutableListOf()) { request ->
            when {
                // A Git blob SHA-1 or a missing digest proves nothing about the mirrored bytes,
                // so it must never replace the provider URL.
                request.isMirrorTree(gemmaMirrorRepo) -> okResponse(
                    request,
                    huggingFaceTree(gemmaGpuName to Pair(gemmaGpuSize, null))
                )

                request.isModelScopeListing(gemmaUpstreamRepo) -> okResponse(
                    request,
                    modelScopeListing(gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha))
                )

                else -> null
            }
        }

        val primary = client.recommendedFile(gemmaGpuModel(client))

        assertEquals(
            "$modelScopeEndpoint/models/$gemmaUpstreamRepo/resolve/master/$gemmaGpuName",
            primary.downloadUrl
        )
        assertEquals(gemmaGpuSha, primary.sha256)
    }

    @Test
    fun mirrorSizeThatContradictsTheCatalogFailsInsteadOfFallingBack() {
        val client = gemmaClient(mutableListOf()) { request ->
            when {
                request.isMirrorTree(gemmaMirrorRepo) -> okResponse(
                    request,
                    huggingFaceTree(gemmaGpuName to Pair(gemmaGpuSize - 1L, gemmaGpuSha))
                )
                request.isModelScopeListing(gemmaUpstreamRepo) -> okResponse(
                    request,
                    modelScopeListing(gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha))
                )

                else -> null
            }
        }
        val failure = runCatching { client.recommendedFile(gemmaGpuModel(client)) }.exceptionOrNull()

        assertNotNull(failure)
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message.orEmpty().contains("镜像"))
        assertTrue(failure.message.orEmpty().contains("大小与目录不一致"))
    }

    @Test
    fun mirrorSha256ThatContradictsTheCatalogFailsInsteadOfFallingBack() {
        val client = gemmaClient(mutableListOf()) { request ->
            when {
                request.isMirrorTree(gemmaMirrorRepo) -> okResponse(
                    request,
                    huggingFaceTree(
                        gemmaGpuName to Pair(
                            gemmaGpuSize,
                            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                        )
                    )
                )
                request.isModelScopeListing(gemmaUpstreamRepo) -> okResponse(
                    request,
                    modelScopeListing(gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha))
                )

                else -> null
            }
        }
        val failure = runCatching { client.recommendedFile(gemmaGpuModel(client)) }.exceptionOrNull()

        assertNotNull(failure)
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message.orEmpty().contains("SHA-256 与目录不一致"))
    }

    @Test
    fun longCatImageBundleDownloadsEveryComponentFromTheMirrorAndKeepsThePins() {
        val requests = mutableListOf<String>()
        val components = longCatComponentFixtures()
        val client = longCatClient(requests) { request ->
            when {
                request.isMirrorTree(longCatMirrorRepo) -> okResponse(
                    request,
                    huggingFaceTree(
                        "comfy" to Pair(0L, null),
                        "split_files" to Pair(0L, null),
                        "split_files/vae" to Pair(0L, null),
                        "manifest.json" to Pair(842L, null),
                        "Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf" to components.getValue("Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf"),
                        "comfy/LongCat-Image-Q4_0.gguf" to components.getValue("comfy/LongCat-Image-Q4_0.gguf"),
                        "split_files/vae/ae.safetensors" to components.getValue("split_files/vae/ae.safetensors")
                    )
                )

                request.isModelScopeListing("vantagewithai/LongCat-Image-GGUF") -> okResponse(
                    request,
                    modelScopeListing(
                        "comfy/LongCat-Image-Q4_0.gguf" to
                            components.getValue("comfy/LongCat-Image-Q4_0.gguf")
                    )
                )

                request.isModelScopeListing("Comfy-Org/z_image_turbo") -> okResponse(
                    request,
                    modelScopeListing(
                        "split_files/vae/ae.safetensors" to
                            components.getValue("split_files/vae/ae.safetensors")
                    )
                )

                request.isModelScopeListing("unsloth/Qwen2.5-VL-7B-Instruct-GGUF") -> okResponse(
                    request,
                    modelScopeListing(
                        "Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf" to
                            components.getValue("Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf")
                    )
                )

                else -> null
            }
        }
        val model = client.recommendedModels().single { it.id == "longcat_image_q4" }
        val bundle = requireNotNull(model.imageEngineBundle)

        val files = client.recommendedImageBundleFiles(model)

        assertTrue(requests.first().startsWith("$mirrorEndpoint/api/models/$longCatMirrorRepo/tree/"))
        assertEquals(
            listOf(
                ImageEngineBundleComponentRole.DIFFUSION,
                ImageEngineBundleComponentRole.VAE,
                ImageEngineBundleComponentRole.TEXT_ENCODER
            ),
            files.map { it.bundleRole }
        )
        assertEquals(bundle.requiredComponents.map { it.fileName }, files.map { it.path })
        assertEquals(bundle.requiredComponents.map { it.relativePath }, files.map { it.relativePath })
        assertEquals(bundle.requiredComponents.map { it.expectedSizeBytes }, files.map { it.sizeBytes })
        assertEquals(bundle.requiredComponents.map { it.sha256 }, files.map { it.sha256 })
        assertEquals(
            listOf(
                "$mirrorEndpoint/$longCatMirrorRepo/resolve/$longCatMirrorRevision/comfy/LongCat-Image-Q4_0.gguf",
                "$mirrorEndpoint/$longCatMirrorRepo/resolve/$longCatMirrorRevision/split_files/vae/ae.safetensors",
                "$mirrorEndpoint/$longCatMirrorRepo/resolve/$longCatMirrorRevision/Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf"
            ),
            files.map { it.downloadUrl }
        )
        // Component provenance is still the upstream repository the catalog pins.
        assertEquals(bundle.requiredComponents.map { it.repoId }, files.map { it.repoId })
        assertEquals(bundle.requiredComponents.map { it.revision }, files.map { it.revision })
        assertTrue(files.all { it.provider == ModelRepositoryProvider.MODELSCOPE })
        // The transfer host is not part of the artifact identity, so an installed bundle keeps
        // its identity (and the content-addressed bundle directory) when the mirror is used.
        files.forEach { file ->
            assertEquals(
                file.sourceIdentity(),
                file.copy(downloadUrl = "$modelScopeEndpoint/models/${file.repoId}/resolve/${file.revision}/${file.path}")
                    .sourceIdentity()
            )
        }
    }

    @Test
    fun longCatImageBundleFailsWhenAMirroredComponentContradictsTheCatalogPin() {
        val components = longCatComponentFixtures()
        val originalVae = components.getValue("split_files/vae/ae.safetensors")
        val tamperedVae = originalVae.first - 1L to originalVae.second
        val client = longCatClient(mutableListOf()) { request ->
            when {
                request.isMirrorTree(longCatMirrorRepo) -> okResponse(
                    request,
                    huggingFaceTree(
                        "comfy/LongCat-Image-Q4_0.gguf" to components.getValue("comfy/LongCat-Image-Q4_0.gguf"),
                        "split_files/vae/ae.safetensors" to tamperedVae,
                        "Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf" to
                            components.getValue("Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf")
                    )
                )

                request.isModelScopeListing("vantagewithai/LongCat-Image-GGUF") -> okResponse(
                    request,
                    modelScopeListing(
                        "comfy/LongCat-Image-Q4_0.gguf" to
                            components.getValue("comfy/LongCat-Image-Q4_0.gguf")
                    )
                )

                request.isModelScopeListing("Comfy-Org/z_image_turbo") -> okResponse(
                    request,
                    modelScopeListing(
                        "split_files/vae/ae.safetensors" to
                            components.getValue("split_files/vae/ae.safetensors")
                    )
                )

                request.isModelScopeListing("unsloth/Qwen2.5-VL-7B-Instruct-GGUF") -> okResponse(
                    request,
                    modelScopeListing(
                        "Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf" to
                            components.getValue("Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf")
                    )
                )

                else -> null
            }
        }
        val model = client.recommendedModels().single { it.id == "longcat_image_q4" }

        val failure = runCatching { client.recommendedImageBundleFiles(model) }.exceptionOrNull()

        assertNotNull(failure)
        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure!!.message.orEmpty().contains("镜像"))
        assertTrue(failure.message.orEmpty().contains("大小与目录不一致"))
    }

    @Test
    fun entriesWithoutMirrorSourcesKeepTheirExactProviderResolution() {
        val requests = mutableListOf<String>()
        val client = ModelScopeClient(
            client = listingClient { request ->
                requests += request.url.toString()
                when {
                    request.isModelScopeListing(sdTurboRepo) -> okResponse(
                        request,
                        modelScopeListing(sdTurboName to Pair(sdTurboSize, sdTurboSha))
                    )

                    else -> null
                }
            },
            endpoints = listOf(modelScopeEndpoint),
            huggingFaceEndpoints = listOf(mirrorEndpoint, huggingFaceUpstreamEndpoint)
        )
        val model = client.recommendedModels().single { it.id == "sd_turbo_512_experimental" }
        assertEquals(emptyList<MirrorSource>(), model.mirrorSources)

        val primary = client.recommendedFile(model)

        // Exactly the pre-existing request set: one ModelScope listing, no mirror probe.
        assertEquals(
            listOf(
                "$modelScopeEndpoint/api/v1/models/$sdTurboRepo/repo/files" +
                    "?Revision=$sdTurboRevision&Recursive=true"
            ),
            requests
        )
        assertEquals(
            "$modelScopeEndpoint/models/$sdTurboRepo/resolve/$sdTurboRevision/$sdTurboName",
            primary.downloadUrl
        )
        assertEquals(sdTurboSize, primary.sizeBytes)
        assertEquals(sdTurboSha, primary.sha256)
    }

    @Test
    fun exactlyThirteenMirroredEntriesDeclareOnlyByteVerifiedMirrorSources() {
        val models = ModelScopeClient().recommendedModels()
        val expected = newlyMirroredEntries + mapOf(
            "longcat_image_q4" to (longCatMirrorRepo to longCatMirrorRevision)
        )
        assertEquals(13, expected.size)

        val mirrored = models.filter { it.mirrorSources.isNotEmpty() }
        assertEquals(expected.keys, mirrored.map { it.id }.toSet())
        // The Gemma E2B and E4B GPU cards use newer provider commits.
        assertEquals(13, mirrored.size)
        // The other cards use their configured provider endpoints.
        // Count against the live list: the worktree may carry additional hidden
        // catalog experiments beyond the original 125-entry audit baseline.
        assertEquals(models.size - 13, models.count { it.mirrorSources.isEmpty() })

        mirrored.forEach { model ->
            val source = model.mirrorSources.single()
            val expectedSource = expected.getValue(model.id)
            assertEquals(MirrorSourceProvider.HUGGING_FACE, source.provider)
            assertEquals(expectedSource.first, source.repoId)
            assertEquals(expectedSource.second, source.revision)
            assertTrue(
                "${model.id} 的镜像仓库必须位于 mca 自建命名空间：" + source.repoId,
                source.repoId.startsWith("lyydfys/mca-")
            )
            assertTrue(
                "${model.id} 的镜像 revision 必须是 40 位小写十六进制 commit：" + source.revision,
                immutableCommit.matches(source.revision)
            )
            assertNull(source.pathPrefix)
            // Mirrors change the transfer origin only; they never become an admission rule.
            assertTrue(
                "${model.id} 的镜像不得改变下载准入",
                model.downloadEligibilityFor("", deviceIsSnapdragon = false).canDownload
            )
        }

        // The Qwen-Image-2.1 Q4_K_M archive mirror is gated: anonymous listing/download is
        // rejected, so the entry keeps an empty list and stays on the provider path.
        val gatedImage = models.single { it.id == "qwen_image_21_q4_k_m" }
        assertEquals(emptyList<MirrorSource>(), gatedImage.mirrorSources)
    }

    @Test
    fun mirrorPathPrefixIsStrippedBeforeMatchingCatalogPaths() {
        val client = gemmaClient(mutableListOf()) { request ->
            when {
                request.isMirrorTree(gemmaMirrorRepo) -> okResponse(
                    request,
                    huggingFaceTree("mca/models/$gemmaGpuName" to Pair(gemmaGpuSize, gemmaGpuSha))
                )
                request.isModelScopeListing(gemmaUpstreamRepo) -> okResponse(
                    request,
                    modelScopeListing(gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha))
                )

                else -> null
            }
        }
        val model = gemmaGpuModel(client).copy(
            mirrorSources = listOf(
                MirrorSource(
                    repoId = gemmaMirrorRepo,
                    revision = gemmaMirrorRevision,
                    pathPrefix = "mca/models"
                )
            )
        )

        val primary = client.recommendedFile(model)

        assertEquals(
            "$mirrorEndpoint/$gemmaMirrorRepo/resolve/$gemmaMirrorRevision/mca/models/$gemmaGpuName",
            primary.downloadUrl
        )
        assertEquals(gemmaGpuSize, primary.sizeBytes)
        assertEquals(gemmaGpuSha, primary.sha256)
    }

    @Test
    fun mirrorListingFallsBackToTheSecondHuggingFaceEndpoint() {
        val requests = mutableListOf<String>()
        val client = gemmaClient(requests) { request ->
            when {
                request.url.host == "hf-mirror.test" -> emptyResponse(request, 503)
                request.isMirrorTree(gemmaMirrorRepo) -> okResponse(
                    request,
                    huggingFaceTree(gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha))
                )
                request.isModelScopeListing(gemmaUpstreamRepo) -> okResponse(
                    request,
                    modelScopeListing(gemmaGpuName to Pair(gemmaGpuSize, gemmaGpuSha))
                )

                else -> null
            }
        }

        val primary = client.recommendedFile(gemmaGpuModel(client))

        // Listing may use the fallback endpoint, but the transfer still uses the preferred
        // (mirror) front door of the one shared policy list.
        assertTrue(
            requests.any {
                it.startsWith("$huggingFaceUpstreamEndpoint/api/models/$gemmaMirrorRepo/tree/")
            }
        )
        assertEquals(
            "$mirrorEndpoint/$gemmaMirrorRepo/resolve/$gemmaMirrorRevision/$gemmaGpuName",
            primary.downloadUrl
        )
    }

    @Test
    fun newlyMirroredBitCpmOneBillionEntryPrefersItsMirrorCommit() {
        assertNewlyMirroredEntryResolvesThroughItsMirror(
            entryId = "bitcpm4_cann_1b_tq2",
            mirrorRepo = "lyydfys/mca-bitcpm4_cann_1b_tq2",
            mirrorRevision = "fd937cf46d84eac8b05bdc5bb27c5ac0443afa2d",
            upstreamRepo = "OpenBMB/BitCPM-CANN-1B-gguf",
            fileName = "bitcpm4-1b-tq2_0.gguf",
            sizeBytes = 550_787_264L,
            sha256 = "2394c15cbea2181b72bfb4215d8417d8d1f2f6214069da2d01fde32ce3b13fce"
        )
    }

    @Test
    fun newlyMirroredGlm47FlashEntryPrefersItsMirrorCommit() {
        assertNewlyMirroredEntryResolvesThroughItsMirror(
            entryId = "glm47_flash_tq1",
            mirrorRepo = "lyydfys/mca-glm47_flash_tq1",
            mirrorRevision = "3b4561ffb1fd0c129ceea35acd1f2cd35a8258d3",
            upstreamRepo = "unsloth/GLM-4.7-Flash-GGUF",
            fileName = "GLM-4.7-Flash-UD-TQ1_0.gguf",
            sizeBytes = 8_331_004_256L,
            sha256 = "a68a7af6b8b7620eb3367668be8c4b2dc3988aeed409d864ce2781bc4f5844c8"
        )
    }

    @Test
    fun newlyMirroredGemma12bCpuEntryPrefersItsMirrorCommit() {
        assertNewlyMirroredEntryResolvesThroughItsMirror(
            entryId = "gemma4_12b_litertlm_cpu",
            mirrorRepo = "lyydfys/mca-gemma4_12b_litertlm_cpu",
            mirrorRevision = "e171ab3b05c8d828a7c137249a1c6eb1597fff68",
            upstreamRepo = gemmaUpstreamRepo,
            fileName = gemmaCpuName,
            sizeBytes = gemmaCpuSize,
            sha256 = gemmaCpuSha
        )
    }

    @Test
    fun newlyMirroredMiniCpmVisionBundleDownloadsBothComponentsFromTheMirrorCommit() {
        val requests = mutableListOf<String>()
        val mirrorRepo = "lyydfys/mca-minicpm_v46_q4"
        val mirrorRevision = "8f463e70fce1f7038dba286bcbf10d69a687ea3a"
        val main = "MiniCPM-V-4_6-Q4_K_M.gguf" to
            Pair(529_101_504L, "6b0c74962c44bc6bf4b655b9b02c13eda9d5a0491543ae976d1ac18e4b7892e2")
        val projector = "mmproj-model-f16.gguf" to
            Pair(1_108_746_944L, "ca931d861d0801d9003e50697cd764721a334107c0e0415a51168ee1938462de")
        val client = ModelScopeClient(
            client = listingClient { request ->
                requests += request.url.toString()
                when {
                    request.isMirrorTree(mirrorRepo) -> okResponse(
                        request,
                        huggingFaceTree(main, projector)
                    )

                    request.isModelScopeListing("OpenBMB/MiniCPM-V-4.6-gguf") -> okResponse(
                        request,
                        modelScopeListing(main, projector)
                    )

                    else -> null
                }
            },
            endpoints = listOf(modelScopeEndpoint),
            huggingFaceEndpoints = listOf(mirrorEndpoint, huggingFaceUpstreamEndpoint)
        )
        val model = client.recommendedModels().single { it.id == "minicpm_v46_q4" }

        val files = client.recommendedVisionBundleFiles(model)

        assertTrue(requests.first().startsWith("$mirrorEndpoint/api/models/$mirrorRepo/tree/"))
        assertTrue(requests.first().contains(mirrorRevision))
        assertEquals(
            listOf(
                VisionModelBundleComponentRole.MAIN_MODEL,
                VisionModelBundleComponentRole.PROJECTOR
            ),
            files.map { it.visionBundleRole }
        )
        assertEquals(
            listOf(main.first, projector.first).map {
                "$mirrorEndpoint/$mirrorRepo/resolve/$mirrorRevision/$it"
            },
            files.map { it.downloadUrl }
        )
        assertEquals(listOf(main.second.first, projector.second.first), files.map { it.sizeBytes })
        assertEquals(listOf(main.second.second, projector.second.second), files.map { it.sha256 })
        // Provenance stays on the upstream repository the catalog pins.
        assertEquals(
            listOf("OpenBMB/MiniCPM-V-4.6-gguf", "OpenBMB/MiniCPM-V-4.6-gguf"),
            files.map { it.repoId }
        )
        assertEquals(listOf("master", "master"), files.map { it.revision })
    }

    @Test
    fun newlyMirroredQwenImage2512BundleDownloadsEveryComponentFromTheMirrorCommit() {
        val requests = mutableListOf<String>()
        val mirrorRepo = "lyydfys/mca-qwen_image_2512_q2"
        val mirrorRevision = "3c471f4b32dfab64916023dfa1eac2cbe3c096ff"
        val diffusion = "qwen-image-2512-Q2_K.gguf" to
            Pair(7_737_166_368L, "2d50776a528ad3e29e01441f36fe97467652b09f2c3ddb5c342cee678ab55f34")
        val vae = "split_files/vae/qwen_image_vae.safetensors" to
            Pair(253_806_246L, "a70580f0213e67967ee9c95f05bb400e8fb08307e017a924bf3441223e023d1f")
        val textEncoder = "Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf" to
            Pair(4_683_072_384L, "d16776dcd9a28d42758c2958ed3a752aabf20a305252cd64ff2be72b4a78c503")
        val client = ModelScopeClient(
            client = listingClient { request ->
                requests += request.url.toString()
                when {
                    request.isMirrorTree(mirrorRepo) -> okResponse(
                        request,
                        huggingFaceTree(diffusion, vae, textEncoder)
                    )

                    request.isModelScopeListing("unsloth/Qwen-Image-2512-GGUF") -> okResponse(
                        request,
                        modelScopeListing(diffusion)
                    )

                    request.isModelScopeListing("Comfy-Org/Qwen-Image_ComfyUI") -> okResponse(
                        request,
                        modelScopeListing(vae)
                    )

                    request.isModelScopeListing("unsloth/Qwen2.5-VL-7B-Instruct-GGUF") -> okResponse(
                        request,
                        modelScopeListing(textEncoder)
                    )

                    else -> null
                }
            },
            endpoints = listOf(modelScopeEndpoint),
            huggingFaceEndpoints = listOf(mirrorEndpoint, huggingFaceUpstreamEndpoint)
        )
        val model = client.recommendedModels().single { it.id == "qwen_image_2512_q2" }

        val files = client.recommendedImageBundleFiles(model)

        assertTrue(requests.first().startsWith("$mirrorEndpoint/api/models/$mirrorRepo/tree/"))
        assertTrue(requests.first().contains(mirrorRevision))
        assertEquals(
            listOf(
                ImageEngineBundleComponentRole.DIFFUSION,
                ImageEngineBundleComponentRole.VAE,
                ImageEngineBundleComponentRole.TEXT_ENCODER
            ),
            files.map { it.bundleRole }
        )
        assertEquals(
            listOf(diffusion.first, vae.first, textEncoder.first).map {
                "$mirrorEndpoint/$mirrorRepo/resolve/$mirrorRevision/$it"
            },
            files.map { it.downloadUrl }
        )
        assertEquals(
            listOf(diffusion.second.first, vae.second.first, textEncoder.second.first),
            files.map { it.sizeBytes }
        )
        assertEquals(
            listOf(diffusion.second.second, vae.second.second, textEncoder.second.second),
            files.map { it.sha256 }
        )
        assertEquals(
            listOf(
                "unsloth/Qwen-Image-2512-GGUF",
                "Comfy-Org/Qwen-Image_ComfyUI",
                "unsloth/Qwen2.5-VL-7B-Instruct-GGUF"
            ),
            files.map { it.repoId }
        )
    }

    @Test
    fun newlyMirroredEntryFallsBackToTheProviderWhenTheMirrorReturns404() {
        val requests = mutableListOf<String>()
        val client = ModelScopeClient(
            client = listingClient { request ->
                requests += request.url.toString()
                when {
                    request.isMirrorTree("lyydfys/mca-gemma4_e2b_litertlm_gpu") ->
                        emptyResponse(request, 404)

                    request.isModelScopeListing(gemmaE2bUpstreamRepo) -> okResponse(
                        request,
                        modelScopeListing(gemmaE2bGpuName to Pair(gemmaE2bGpuSize, gemmaE2bGpuSha))
                    )

                    else -> null
                }
            },
            endpoints = listOf(modelScopeEndpoint),
            huggingFaceEndpoints = listOf(mirrorEndpoint, huggingFaceUpstreamEndpoint)
        )
        val model = client.recommendedModels().single { it.id == "gemma4_e2b_litertlm_gpu" }.copy(
            // This test isolates the mirror fallback policy, so keep a synthetic provider
            // repository with a synthetic mirror instead of the production MCA mirror card.
            repoId = gemmaE2bUpstreamRepo,
            provider = ModelRepositoryProvider.MODELSCOPE,
            revision = "master",
            mirrorSources = listOf(MirrorSource(repoId = "lyydfys/mca-gemma4_e2b_litertlm_gpu", revision = "653b1e81973cfe85eee0604454f65278b85b733a"))
        )
        val primary = client.recommendedFile(model)

        assertTrue(
            requests.any {
                it.startsWith("$mirrorEndpoint/api/models/lyydfys/mca-gemma4_e2b_litertlm_gpu/tree/")
            }
        )
        assertEquals(
            "$modelScopeEndpoint/models/$gemmaE2bUpstreamRepo/resolve/master/$gemmaE2bGpuName",
            primary.downloadUrl
        )
        assertEquals(gemmaE2bGpuSize, primary.sizeBytes)
        assertEquals(gemmaE2bGpuSha, primary.sha256)
    }

    /**
     * Resolves one newly wired single-file catalog entry through the same fake transport the other
     * mirror tests use: the mirror tree answers first and the provider listing second. A hit may
     * only move the transfer URL to the mirror commit; provenance and the byte contract stay on
     * the provider.
     */
    private fun assertNewlyMirroredEntryResolvesThroughItsMirror(
        entryId: String,
        mirrorRepo: String,
        mirrorRevision: String,
        upstreamRepo: String,
        fileName: String,
        sizeBytes: Long,
        sha256: String
    ) {
        val requests = mutableListOf<String>()
        val client = ModelScopeClient(
            client = listingClient { request ->
                requests += request.url.toString()
                when {
                    request.isMirrorTree(mirrorRepo) -> okResponse(
                        request,
                        huggingFaceTree(fileName to Pair(sizeBytes, sha256))
                    )

                    request.isModelScopeListing(upstreamRepo) -> okResponse(
                        request,
                        modelScopeListing(fileName to Pair(sizeBytes, sha256))
                    )

                    else -> null
                }
            },
            endpoints = listOf(modelScopeEndpoint),
            huggingFaceEndpoints = listOf(mirrorEndpoint, huggingFaceUpstreamEndpoint)
        )
        val model = client.recommendedModels().single { it.id == entryId }
        val source = model.mirrorSources.single()
        assertEquals(mirrorRepo, source.repoId)
        assertEquals(mirrorRevision, source.revision)

        val primary = client.recommendedFile(model)

        assertTrue(requests.first().startsWith("$mirrorEndpoint/api/models/$mirrorRepo/tree/"))
        assertTrue(requests.first().contains(mirrorRevision))
        assertEquals(
            "$mirrorEndpoint/$mirrorRepo/resolve/$mirrorRevision/$fileName",
            primary.downloadUrl
        )
        assertEquals(sizeBytes, primary.sizeBytes)
        assertEquals(sha256, primary.sha256)
        assertEquals(upstreamRepo, primary.repoId)
        assertEquals("master", primary.revision)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, primary.provider)
    }

    private fun gemmaGpuModel(client: ModelScopeClient): ModelScopeRecommendedModel =
        client.recommendedModels().single { it.id == "gemma4_12b_litertlm_gpu" }.copy(
            repoId = gemmaUpstreamRepo,
            provider = ModelRepositoryProvider.MODELSCOPE,
            revision = "master",
            mirrorSources = listOf(MirrorSource(repoId = gemmaMirrorRepo, revision = gemmaMirrorRevision))
        )

    private fun gemmaClient(
        requests: MutableList<String>,
        handler: (Request) -> Response?
    ): ModelScopeClient = ModelScopeClient(
        client = listingClient { request ->
            requests += request.url.toString()
            handler(request)
        },
        endpoints = listOf(modelScopeEndpoint),
        huggingFaceEndpoints = listOf(mirrorEndpoint, huggingFaceUpstreamEndpoint)
    )

    private fun longCatClient(
        requests: MutableList<String>,
        handler: (Request) -> Response?
    ): ModelScopeClient = ModelScopeClient(
        client = listingClient { request ->
            requests += request.url.toString()
            handler(request)
        },
        endpoints = listOf(modelScopeEndpoint),
        huggingFaceEndpoints = listOf(mirrorEndpoint, huggingFaceUpstreamEndpoint)
    )

    /** A fake transport: no redirects, no retries, no network. */
    private fun listingClient(handler: (Request) -> Response?): OkHttpClient =
        OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .addInterceptor { chain ->
                handler(chain.request()) ?: emptyResponse(chain.request(), 404)
            }
            .build()

    private fun Request.isMirrorTree(repoId: String): Boolean =
        url.toString().contains("/api/models/$repoId/tree/")

    private fun Request.isModelScopeListing(repoId: String): Boolean =
        url.toString().contains("/api/v1/models/$repoId/repo/files")

    private fun okResponse(request: Request, body: String, code: Int = 200): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun emptyResponse(request: Request, code: Int): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("Status $code")
            .body("".toResponseBody("application/json".toMediaType()))
            .build()

    /** Hugging Face tree response shape: LFS `oid` carries the SHA-256 of the file's bytes. */
    private fun huggingFaceTree(vararg entries: Pair<String, Pair<Long, String?>>): String =
        JSONArray().apply {
            entries.forEach { (path, sizeAndSha) ->
                val (size, sha256) = sizeAndSha
                put(
                    JSONObject()
                        .put("type", "file")
                        .put("path", path)
                        .put("size", size)
                        .apply {
                            if (sha256 != null) {
                                put("lfs", JSONObject().put("oid", sha256).put("size", size))
                            }
                        }
                )
            }
        }.toString()

    private fun modelScopeListing(vararg entries: Pair<String, Pair<Long, String?>>): String =
        JSONObject().put("Code", 200).put(
            "Data",
            JSONObject().put(
                "Files",
                JSONArray().apply {
                    entries.forEach { (path, sizeAndSha) ->
                        val (size, sha256) = sizeAndSha
                        put(
                            JSONObject()
                                .put("Path", path)
                                .put("Name", path.substringAfterLast('/'))
                                .put("Size", size)
                                .apply { if (sha256 != null) put("Sha256", sha256) }
                        )
                    }
                }
            )
        ).toString()

    private fun longCatComponentFixtures(): Map<String, Pair<Long, String?>> = mapOf(
        "comfy/LongCat-Image-Q4_0.gguf" to Pair(
            3_591_090_400L,
            "d494513ea95e82fb7069cdb914738f22dfc940fc770000fbbc8ad0a7a445f601"
        ),
        "split_files/vae/ae.safetensors" to Pair(
            335_304_388L,
            "afc8e28272cd15db3919bacdb6918ce9c1ed22e96cb12c4d5ed0fba823529e38"
        ),
        "Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf" to Pair(
            4_683_072_384L,
            "d16776dcd9a28d42758c2958ed3a752aabf20a305252cd64ff2be72b4a78c503"
        )
    )
}
