package com.muyuchat.mca.dsh

import com.muyuchat.mca.AppUpdateDownloadLine
import com.muyuchat.mca.AppUpdateParallelDownloader
import com.muyuchat.mca.GITHUB_ACCELERATORS
import com.muyuchat.mca.GitHubAcceleratorProber
import com.muyuchat.mca.accelerate
import com.muyuchat.mca.assetDownloadLines
import com.muyuchat.mca.defaultGitHubAcceleratorProbeClient
import com.muyuchat.mca.isTrustedGitHubDownloadUrl
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Request

/** Only the public release goes through accelerators. Never forward a private mirror URL. */
internal fun dshIndexSources(base: String): List<String> {
    val root = base.trim().trimEnd('/')
    if (root != DshComponentTransfer.OFFICIAL) return listOf(root)
    return (listOf(root) + GITHUB_ACCELERATORS.map { accelerate(root, it) }).distinct()
}

// A signed index is smaller than the minimum accepted by the binary throughput probe.
internal suspend fun <T : Any> fetchDshIndex(
    sources: List<String>,
    revision: (T) -> Long,
    readVerified: (String) -> T
): T {
    var failure: Exception? = null
    for (group in sources.chunked(5)) {
        val results = coroutineScope {
            group.map { source ->
                async(Dispatchers.IO) {
                    try {
                        Result.success(readVerified(source))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Result.failure<T>(error)
                    }
                }
            }.awaitAll()
        }
        results.mapNotNull { it.getOrNull() }.maxByOrNull(revision)?.let { return it }
        if (failure == null) failure = results.first().exceptionOrNull() as? Exception
    }
    throw failure ?: IllegalStateException("没有可用的组件下载源")
}

internal fun dshProbeClient() = defaultGitHubAcceleratorProbeClient().newBuilder()
    .followSslRedirects(false)
    .addNetworkInterceptor { chain ->
        require(isTrustedGitHubDownloadUrl(chain.request().url.toString())) { "组件下载地址不受信任" }
        chain.proceed(chain.request())
    }.build()

internal class DshReleaseRoutes(private val prober: GitHubAcceleratorProber) {
    private val downloader = AppUpdateParallelDownloader()
    private val indexClient = dshProbeClient().newBuilder().callTimeout(5, TimeUnit.SECONDS).build()

    fun <T> readIndex(url: String, decode: (InputStream) -> T): T {
        val request = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
        return indexClient.newCall(request).execute().use { response ->
            if (response.code == 404) error("此渠道尚未发布组件，请切换渠道或从本地导入")
            check(response.code == 200) { "下载服务返回 HTTP ${response.code}" }
            decode(requireNotNull(response.body).byteStream())
        }
    }

    suspend fun ranked(url: String) = assetDownloadLines(url, prober.rankedAsset(url))

    private fun temp(file: File, id: String) = File(file.parentFile, "dsh-$id.part")

    fun discardOtherVersions(file: File, keep: String? = null) {
        val pattern = Regex("""^\.?dsh-([a-f0-9]{64})\.part(?:\.range\.\d+)?$""")
        file.parentFile?.listFiles()?.forEach { candidate ->
            val id = pattern.matchEntire(candidate.name)?.groupValues?.get(1) ?: return@forEach
            if (id != keep && candidate.isFile) candidate.delete()
        }
    }

    suspend fun parallel(
        lines: List<AppUpdateDownloadLine>,
        id: String,
        bytes: Long,
        file: File,
        progress: (Int) -> Unit
    ) {
        downloader.download(lines, bytes, temp(file, id), file, onProgress = {
            progress((it.downloadedBytes * 100 / bytes).toInt().coerceIn(0, 100))
        })
        currentCoroutineContext().ensureActive()
    }
}
