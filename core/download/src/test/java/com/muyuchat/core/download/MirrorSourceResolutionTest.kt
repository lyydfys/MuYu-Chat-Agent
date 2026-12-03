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
        val model = client.recommendedModels().single { it.id == "gemma4_12b_litertlm_gpu" }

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
                    request.isModelScopeListing(gemmaUpstreamRepo) -> okResponse(
                        request,
                        modelScopeListing(gemmaCpuName to Pair(gemmaCpuSize, gemmaCpuSha))
                    )

                    else -> null
                }
            },
            endpoints = listOf(modelScopeEndpoint),
            huggingFaceEndpoints = listOf(mirrorEndpoint, huggingFaceUpstreamEndpoint)
        )
        val model = client.recommendedModels().single { it.id == "gemma4_12b_litertlm_cpu" }
        assertEquals(emptyList<MirrorSource>(), model.mirrorSources)

        val primary = client.recommendedFile(model)

        // Exactly the pre-existing request set: one ModelScope listing, no mirror probe.
        assertEquals(
            listOf(
                "$modelScopeEndpoint/api/v1/models/$gemmaUpstreamRepo/repo/files?Revision=master&Recursive=true"
            ),
            requests
        )
        assertEquals(
            "$modelScopeEndpoint/models/$gemmaUpstreamRepo/resolve/master/$gemmaCpuName",
            primary.downloadUrl
        )
        assertEquals(gemmaCpuSize, primary.sizeBytes)
        assertEquals(gemmaCpuSha, primary.sha256)
    }

    @Test
    fun onlyTheTwoMirroredEntriesDeclareMirrorSources() {
        val models = ModelScopeClient().recommendedModels()
        val expected = mapOf(
            "gemma4_12b_litertlm_gpu" to (gemmaMirrorRepo to gemmaMirrorRevision),
            "longcat_image_q4" to (longCatMirrorRepo to longCatMirrorRevision)
        )

        assertEquals(expected.keys, models.filter { it.mirrorSources.isNotEmpty() }.map { it.id }.toSet())
        expected.forEach { (id, repoAndRevision) ->
            val source = models.single { it.id == id }.mirrorSources.single()
            assertEquals(MirrorSourceProvider.HUGGING_FACE, source.provider)
            assertEquals(repoAndRevision.first, source.repoId)
            assertEquals(repoAndRevision.second, source.revision)
            assertNull(source.pathPrefix)
        }
        assertEquals(53, models.count { it.mirrorSources.isEmpty() })
        // Mirrors change the transfer origin only; they never become an admission rule.
        expected.keys.forEach { id ->
            assertTrue(
                models.single { it.id == id }.downloadEligibilityFor("", deviceIsSnapdragon = false).canDownload
            )
        }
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

    private fun gemmaGpuModel(client: ModelScopeClient): ModelScopeRecommendedModel =
        client.recommendedModels().single { it.id == "gemma4_12b_litertlm_gpu" }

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
