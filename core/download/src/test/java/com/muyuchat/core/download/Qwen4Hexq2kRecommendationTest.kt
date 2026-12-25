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

class Qwen4Hexq2kRecommendationTest {
    private val model = ModelScopeClient().userFacingRecommendedModels()
        .single { it.id == "qwen4_35b_a3b_hexq2k_dflash2" }
    private val names = listOf(
        "Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf",
        "Qwen4-35B-A3B-HEXQ2K-00002-of-00002.gguf",
        "dflash2.gguf"
    )
    private val projectorName = "mmproj-F16.gguf"
    private val allNames = names + projectorName
    private val sizes = listOf(12_922_970_208L, 11_520_258_240L, 431_123_776L)
    private val allSizes = sizes + 899_283_200L
    private val hashes = listOf(
        "e9e21a445df8efd4824ec5dc7c5a907cc9c84d17e48ed7760d698efbcf225089",
        "419b93856e79a6f2338160d98d3b6b75042c57786af92c3010405b7b808dc4b4",
        "e738c27675318a72ce83ff8d38b0bd73cc4c59fd3c7d331533b09c4a84827384"
    )
    private val projectorSha = "3805de49141d2695d7d399ec67766b9f9d9b5f7b00050c1f3e78b3793be77ac6"
    private val allHashes = hashes + projectorSha

    @Test
    fun cardBindsTwoShardsAndSeparateDraftToThePublicModelScopeRelease() {
        assertEquals("lyydfys/MCA-Qwen4-35B-A3B-HEXQ2K", model.repoId)
        assertEquals("84e11b77d56fdf61c1f08edecdd00d2f75d3278d", model.revision)
        assertEquals("Qwen4-35B-A3B HEXQ2K + Code v3", model.title)
        assertTrue(model.description.contains("RadixArk DFlash2 Q8_0"))
        assertFalse(model.description.contains("Code v2"))
        assertEquals(ModelRepositoryProvider.MODELSCOPE, model.provider)
        assertEquals(ModelScopeRecommendedGroup.QUALITY_CHAT, model.group)
        assertEquals(RecommendedModelSection.CPU_CHAT, model.section)
        assertEquals(RecommendedChatRuntime.GGUF, model.chatRuntime)
        assertEquals(RecommendedModelDownloadPolicy.ALL_DEVICES, model.downloadPolicy)
        assertTrue(model.downloadEligibilityFor("unknown").canDownload)
        assertEquals(names.take(2), model.ggufShards.map { it.fileName })
        assertEquals(names.first(), model.recommendedFileName)
        val client = client(names.reversed().map { entry(it) } + entry("other.gguf"))
        val files = client.recommendedGgufShardFiles(model)
        assertEquals(allNames, files.map { it.relativePath })
        assertEquals(allSizes, files.map { it.sizeBytes })
        assertEquals(25_773_635_424L, files.sumOf { requireNotNull(it.sizeBytes) })
        assertEquals(allHashes, files.map { it.sha256 })
        assertEquals(RemoteModelFileKind.PROJECTOR, files.last().fileKind())
        assertFalse(files.last().isChatModelCandidate())
        assertEquals(files, client.listRecommendedFiles(model))
        assertEquals(files.first(), client.recommendedFile(model))
        files.dropLast(1).forEach {
            assertEquals("https://www.modelscope.cn/models/${model.repoId}/resolve/${model.revision}/${it.name}", it.downloadUrl)
        }
        assertTrue(files.last().downloadUrl.contains("unsloth/Qwen4-35B-A3B-GGUF"))
        assertTrue(files.last().downloadUrl.contains(projectorName))
    }

    @Test
    fun publishedTransportKeepsTheLegacyDirectoryAndResumeKeys() {
        val before = client(names.indices.map { i ->
            entry(names[i]).put("Size", sizes[i]).put("Sha256", hashes[i])
        }).recommendedGgufShardFiles(model)
        val after = ModelScopeClient().recommendedGgufShardFiles(model)
        assertEquals(before.map { it.sourceIdentity() }, after.map { it.sourceIdentity() })
        assertEquals(modelBundleSourceIdentity(before, "gguf-shards"), modelBundleSourceIdentity(after, "gguf-shards"))
        assertEquals(allNames, after.map { it.relativePath })
        assertEquals(allHashes, after.map { it.sha256 })
        assertTrue(after.all { it.downloadUrl.startsWith("https://modelscope.cn/models/${model.repoId}/resolve/") })
    }

    @Test
    fun retiredDraftCannotBeInstalledWithUnchangedTargetShards() {
        val old = entry("dflash2.gguf").put("Size", 335_442_144L)
            .put("Sha256", "bd4bf359b94162a51afc369074a8707f099ec5fbfb8876dc8f1eed5b2c71b8e2")
        val error = runCatching {
            client(names.take(2).map(::entry) + old).recommendedGgufShardFiles(model)
        }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("dflash2.gguf"))
    }

    @Test
    fun wrongOrMissingCompanionsCannotBeSubstitutedFromAnotherDirectory() {
        val complete = names.indices.map { i -> entry(names[i]).put("Size", sizes[i]).put("Sha256", hashes[i]) }
        assertEquals(allNames, client(complete).recommendedGgufShardFiles(model).map { it.name })
        names.indices.forEach { index ->
            val rest = complete.filterIndexed { i, _ -> index != i }
            listOf(
                rest,
                rest + entry("old/${names[index]}"),
                rest + entry(names[index]).put("Size", sizes[index] - 1),
                rest + entry(names[index]).put("Sha256", "0".repeat(64))
            ).forEach { bad ->
                val error = runCatching { client(bad).recommendedFile(model) }.exceptionOrNull()
                assertTrue("Expected component failure for ${names[index]}, got $error",
                    error?.message.orEmpty().contains(names[index]))
            }
        }
        assertTrue(runCatching { model.copy(ggufShards = emptyList()) }.isFailure)
        assertTrue(runCatching { DFlash2DraftSpec(1, "not-sha256") }.isFailure)
        assertTrue(runCatching { DFlash2DraftSpec(0, hashes.last()) }.isFailure)
    }

    @Test
    fun cancellingDraftPreservesStagedShardsAndRetryInstallsOnlyVerifiedSiblings() =
        checkResume(names.last())

    @Test
    fun retryAt96PercentOnlyRequestsTheProjector() {
        assertEquals(96.51, 100.0 * sizes.sum() / allSizes.sum(), 0.01)
        checkResume(projectorName)
    }

    private fun checkResume(interruptedFile: String) = runBlocking {
        val parent = Files.createTempDirectory("mca-paired-gguf").toFile()
        try {
            val root = File(parent, "pair")
            val files = client(names.map(::entry)).recommendedGgufShardFiles(model).map { file ->
                file.copy(sizeBytes = file.name.length.toLong(), sha256 = sha256(file.name))
            }
            var interrupt = true
            val requests = mutableListOf<String>()
            val installer = ModelBundleInstaller(BundleComponentDownloader { remote, temp, staged, progress ->
                requests += remote.name
                if (interrupt && remote.name == interruptedFile) throw CancellationException("interrupted")
                staged.writeText(remote.name)
                DownloadTaskSnapshot(
                    repoId = remote.repoId, revision = remote.revision, fileName = remote.name,
                    url = remote.downloadUrl, expectedLength = staged.length(), downloadedBytes = staged.length(),
                    tempFile = temp, finalFile = staged, status = DownloadStatus.DONE
                ).also(progress)
            })
            val cancelled = runCatching { installer.install(root, files) }.exceptionOrNull()
            assertTrue(cancelled is CancellationException)
            assertFalse(root.exists())
            interrupt = false
            val resumed = mutableListOf<DownloadTaskSnapshot>()
            val result = installer.install(root, files) { resumed += it }
            assertEquals(allNames, resumed.map { it.fileName })
            assertEquals(files.sumOf { it.sizeBytes!! }, resumed.sumOf { it.downloadedBytes })
            val interruptedIndex = allNames.indexOf(interruptedFile)
            assertEquals(allNames.take(interruptedIndex + 1) + allNames.drop(interruptedIndex), requests)
            assertEquals(allNames.map { File(root, it) }, resumed.map { it.finalFile })
            assertEquals(allNames, result.files.map { it.relativePath })
            assertTrue(allNames.all { File(root, it).readText() == it })
            assertTrue(installer.verifyInstalledBundle(root).isVerified)
            File(root, "dflash2.gguf").writeText("x".repeat(names.last().length))
            assertFalse(installer.verifyInstalledBundle(root).isVerified)
        } finally {
            parent.deleteRecursively()
        }
    }

    private fun entry(path: String) = JSONObject().put("Path", path)

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun client(entries: List<JSONObject>): ModelScopeClient {
        val body = JSONObject().put("Data", JSONObject().put("Files", JSONArray(entries))).toString()
        val hfTree = JSONArray().put(
            JSONObject().put("type", "file").put("path", projectorName).put("size", 899_283_200L)
                .put("lfs", JSONObject().put("size", 899_283_200L).put("oid", projectorSha))
        ).toString()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val responseBody = if (request.url.encodedPath.startsWith("/api/models/")) {
                assertEquals("/api/models/unsloth/Qwen4-35B-A3B-GGUF/tree/3260a77d6f04ad2a5b227b1915b6a1d148140fad",
                    request.url.encodedPath)
                hfTree
            } else {
                assertEquals("/api/v1/models/${model.repoId}/repo/files", request.url.encodedPath)
                assertEquals(model.revision, request.url.queryParameter("Revision"))
                body
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(responseBody.toResponseBody()).build()
        }.build()
        return ModelScopeClient(http, listOf("https://www.modelscope.cn"))
    }
}
