package com.muyuchat.core.download

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Nanbeige43RecommendationTest {
    private val model = ModelScopeClient().userFacingRecommendedModels()
        .single { it.id == "nanbeige43_3b_iq4_nl_dflash2" }
    private val names = listOf("Nanbeige4.3-3B-IQ4_NL.gguf", "dflash2.gguf")
    private val sizes = listOf(2_490_192_800L, 549_987_552L)
    private val hashes = listOf(
        "b02a838ff7a6a1744c4840ee2fca91587229707e70bdbb66d562d42c46c06047",
        "b17eac6eb185dbdbd594b96762e74d9ac6937cafbb82a2e4e76e203444bfb3bc"
    )

    @Test
    fun cardBindsSingleTargetAndDraftToPinnedModelScopeRelease() {
        assertEquals("lyydfys/MCA-Nanbeige4.3-3B-IQ4_NL", model.repoId)
        assertEquals("68031327ec2c415c45902186c3127fd9f9280c1d", model.revision)
        assertEquals("Nanbeige4.3-3B HTP 基线 + DFlash2", model.title)
        assertEquals(ModelRepositoryProvider.MODELSCOPE, model.provider)
        assertEquals(ModelScopeRecommendedGroup.LIGHT_CHAT, model.group)
        assertEquals(RecommendedModelSection.NPU_CHAT, model.section)
        assertEquals(RecommendedChatRuntime.GGUF, model.chatRuntime)
        assertEquals(RecommendedComputeBackend.NPU, model.computeBackend)
        assertEquals(RecommendedModelDownloadPolicy.ALL_DEVICES, model.downloadPolicy)
        assertTrue(model.downloadEligibilityFor("unknown").canDownload)
        assertEquals(1, model.priority)
        assertEquals(listOf(names.first()), model.ggufShards.map { it.fileName })
        assertEquals(names.first(), model.recommendedFileName)

        val client = client(names.reversed().map(::entry) + entry("other.gguf"))
        val files = client.recommendedGgufShardFiles(model)
        assertEquals(names, files.map { it.relativePath })
        assertEquals(sizes, files.map { it.sizeBytes })
        assertEquals(3_040_180_352L, files.sumOf { requireNotNull(it.sizeBytes) })
        assertEquals(hashes, files.map { it.sha256 })
        assertEquals(RemoteModelFileKind.SPECULATIVE, files.last().fileKind())
        assertFalse(files.last().isChatModelCandidate())
        assertEquals(files, client.listRecommendedFiles(model))
        assertEquals(files.first(), client.recommendedFile(model))
        files.forEach {
            assertEquals(
                "https://www.modelscope.cn/models/${model.repoId}/resolve/${model.revision}/${it.name}",
                it.downloadUrl
            )
        }
    }

    @Test
    fun q4UsesOfficialTargetAndSeparatePinnedDraft() {
        val q4 = NANBEIGE_43_3B_Q4_K_M_DFLASH2
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val source = if (request.url.encodedPath.contains("/nanbeige/")) q4 else model
            assertEquals("/api/v1/models/${source.repoId}/repo/files", request.url.encodedPath)
            assertEquals(source.revision, request.url.queryParameter("Revision"))
            val item = if (source == q4) entry(q4.recommendedFileName)
                .put("Size", 2_793_675_360L) else entry("dflash2.gguf").put("Sha256", hashes.last())
            val body = JSONObject().put("Data", JSONObject().put("Files", JSONArray().put(item)))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toString().toResponseBody()).build()
        }.build()
        val files = ModelScopeClient(http, listOf("https://www.modelscope.cn")).recommendedGgufShardFiles(q4)
        assertEquals(listOf(q4.repoId, model.repoId), files.map { it.repoId })
        assertEquals(listOf(q4.revision, model.revision), files.map { it.revision })
        assertEquals(listOf("Nanbeige4.3-3B-Q4_K_M.gguf", "dflash2.gguf"), files.map { it.relativePath })
        assertEquals(3_343_662_912L, files.sumOf { requireNotNull(it.sizeBytes) })
    }

    @Test
    fun singleTargetWithoutDraftIsStillRejectedAsAShardSet() {
        assertTrue(runCatching { model.copy(dflash2Draft = null) }.isFailure)
    }

    @Test
    fun mismatchedDraftOrMissingTargetCannotInstall() {
        val complete = names.indices.map { i -> entry(names[i]).put("Size", sizes[i]).put("Sha256", hashes[i]) }
        assertEquals(names, client(complete).recommendedGgufShardFiles(model).map { it.name })
        names.indices.forEach { index ->
            val rest = complete.filterIndexed { i, _ -> index != i }
            listOf(
                rest,
                rest + entry(names[index]).put("Size", sizes[index] - 1),
                rest + entry(names[index]).put("Sha256", "0".repeat(64))
            ).forEach { bad ->
                val error = runCatching { client(bad).recommendedFile(model) }.exceptionOrNull()
                assertTrue(
                    "Expected component failure for ${names[index]}, got $error",
                    error?.message.orEmpty().contains(names[index])
                )
            }
        }
    }

    @Test
    fun cancellingDraftPreservesAtomicityAndRetryInstallsVerifiedPair() = runBlocking {
        val parent = Files.createTempDirectory("mca-nanbeige-pair").toFile()
        try {
            val root = File(parent, "pair")
            val files = client(names.map(::entry)).recommendedGgufShardFiles(model).map { file ->
                file.copy(sizeBytes = file.name.length.toLong(), sha256 = sha256(file.name))
            }
            var cancelDraft = true
            val installer = ModelBundleInstaller(BundleComponentDownloader { remote, temp, staged, progress ->
                if (cancelDraft && remote.name == names.last()) throw CancellationException("draft interrupted")
                staged.writeText(remote.name)
                DownloadTaskSnapshot(
                    repoId = remote.repoId, revision = remote.revision, fileName = remote.name,
                    url = remote.downloadUrl, expectedLength = staged.length(), downloadedBytes = staged.length(),
                    tempFile = temp, finalFile = staged, status = DownloadStatus.DONE
                ).also(progress)
            })
            assertTrue(runCatching { installer.install(root, files) }.exceptionOrNull() is CancellationException)
            assertFalse(root.exists())
            cancelDraft = false
            val result = installer.install(root, files)
            assertEquals(names, result.files.map { it.relativePath })
            assertTrue(installer.verifyInstalledBundle(root).isVerified)
        } finally {
            parent.deleteRecursively()
        }
    }

    private fun entry(path: String) = JSONObject().put("Path", path)

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun client(entries: List<JSONObject>): ModelScopeClient {
        val body = JSONObject().put("Data", JSONObject().put("Files", JSONArray(entries))).toString()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/api/v1/models/${model.repoId}/repo/files", request.url.encodedPath)
            assertEquals(model.revision, request.url.queryParameter("Revision"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        return ModelScopeClient(http, listOf("https://www.modelscope.cn"))
    }
}
