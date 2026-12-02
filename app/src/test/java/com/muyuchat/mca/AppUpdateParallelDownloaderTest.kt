package com.muyuchat.mca

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SP-FAST-UPDATE behaviour of the cross-line sharded downloader: 8-chunk round-robin across lines,
 * the per-line concurrency cap, chunk failure -> next line retry with retained bytes, single-stream
 * fallback when no line supports Range, resume from the existing `.part` files and the SHA-256
 * refusal in [AppUpdateDownloader].
 *
 * A fake OkHttp interceptor stands in for the network; no new test dependency is introduced and no
 * real download happens.
 */
class AppUpdateParallelDownloaderTest {

    private val assetUrl =
        "https://github.com/lyydfys/MuYu-Chat-Agent/releases/download/v0.4.4/MCA-v0.4.4-arm64-v8a.apk"
    private val repositoryPath =
        "https://github.com/lyydfys/MuYu-Chat-Agent/releases/download/v0.4.4/MCA-v0.4.4-arm64-v8a.apk"

    // ---------------------------------------------------------------------------------------
    // Sharded path
    // ---------------------------------------------------------------------------------------

    @Test
    fun `eight chunks rotate across four range lines with a per-line cap of two`() = runBlocking {
        val payload = ByteArray(16 * 1024) { index -> (index % 251).toByte() }
        val hosts = listOf(
            "gh-proxy.com",
            "gh.acmsz.top",
            "cdn.akaere.online",
            "fastgit.cc"
        )
        val rangesByHost = ConcurrentHashMap<String, CopyOnWriteArrayList<String>>()
        val active = ConcurrentHashMap<String, AtomicInteger>()
        val maxActive = ConcurrentHashMap<String, AtomicInteger>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val host = chain.request().url.host
                val range = requireNotNull(chain.request().header("Range")) { "range missing" }
                val match = requireNotNull(Regex("bytes=(\\d+)-(\\d+)").matchEntire(range))
                val start = match.groupValues[1].toLong()
                val end = match.groupValues[2].toLong()
                val now = active.computeIfAbsent(host) { AtomicInteger() }.incrementAndGet()
                maxActive.computeIfAbsent(host) { AtomicInteger() }
                    .updateAndGet { previous -> maxOf(previous, now) }
                rangesByHost.computeIfAbsent(host) { CopyOnWriteArrayList() }.add(range)
                try {
                    Thread.sleep(30)
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .body(payload.copyOfRange(start.toInt(), end.toInt() + 1).toResponseBody())
                        .build()
                } finally {
                    active.getValue(host).decrementAndGet()
                }
            })
            .build()
        val directory = Files.createTempDirectory("mca-shard-roundrobin").toFile()
        try {
            val temp = File(directory, ".update.apk.part")
            val finalFile = File(directory, "update.apk")
            val downloader = AppUpdateParallelDownloader(concurrency = 8, client = client)
            var stats: AppUpdateDownloadStats? = null
            val lines = hosts.mapIndexed { index, host ->
                AppUpdateDownloadLine(
                    url = "https://$host/$repositoryPath",
                    label = host,
                    supportsRange = true,
                    throughputBytesPerSecond = (4 - index).toLong() * 1_000_000L
                )
            }

            downloader.download(
                lines = lines,
                expectedBytes = payload.size.toLong(),
                tempFile = temp,
                finalFile = finalFile,
                onStats = { value -> stats = value }
            )

            assertTrue(finalFile.isFile)
            assertArrayEquals(payload, finalFile.readBytes())
            assertEquals(emptyList<File>(), directory.listFiles { file -> file.name.contains(".range.") }?.toList())
            // Part i starts at i * 2048 and rotates over 4 lines: line L gets parts L and L+4.
            hosts.forEachIndexed { index, host ->
                val expected = listOf(
                    "bytes=${index * 2_048}-${(index + 1) * 2_048 - 1}",
                    "bytes=${(index + 4) * 2_048}-${(index + 5) * 2_048 - 1}"
                ).toSet()
                assertEquals(
                    "line $host assignment",
                    expected,
                    rangesByHost.getValue(host).toSet()
                )
                assertTrue(
                    "per-line cap exceeded for $host: ${maxActive.getValue(host).get()}",
                    maxActive.getValue(host).get() <= 2
                )
            }
            assertEquals(AppUpdateDownloadMode.SHARDED, stats?.mode)
            assertEquals(payload.size.toLong(), stats?.totalBytes)
            assertEquals(4, stats?.perLineBytes?.size)
            assertEquals(4_096L, stats?.perLineBytes?.get("gh-proxy.com") ?: -1L)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `eight chunks spread over six range lines without exceeding the per-line cap`() = runBlocking {
        val payload = ByteArray(16 * 1024) { index -> (index % 181).toByte() }
        val hosts = listOf(
            "gh-proxy.com",
            "gh.acmsz.top",
            "cdn.akaere.online",
            "fastgit.cc",
            "gh.monlor.com",
            "tvv.tw"
        )
        val requestedHosts = CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val host = chain.request().url.host
                requestedHosts += host
                val range = requireNotNull(chain.request().header("Range"))
                val match = requireNotNull(Regex("bytes=(\\d+)-(\\d+)").matchEntire(range))
                val start = match.groupValues[1].toLong()
                val end = match.groupValues[2].toLong()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${payload.size}")
                    .body(payload.copyOfRange(start.toInt(), end.toInt() + 1).toResponseBody())
                    .build()
            })
            .build()
        val directory = Files.createTempDirectory("mca-shard-source-cap").toFile()
        try {
            val downloader = AppUpdateParallelDownloader(concurrency = 8, client = client)
            downloader.download(
                lines = hosts.map { host ->
                    AppUpdateDownloadLine(
                        url = "https://$host/$repositoryPath",
                        label = host,
                        supportsRange = true
                    )
                },
                expectedBytes = payload.size.toLong(),
                tempFile = File(directory, ".update.apk.part"),
                finalFile = File(directory, "update.apk")
            )
            assertEquals(
                "every range line in the plan must be a shard source",
                hosts.toSet(),
                requestedHosts.toSet()
            )
            assertEquals(8, requestedHosts.size)
            hosts.forEach { host ->
                assertTrue(
                    "each line must receive at least one of the eight chunks",
                    requestedHosts.count { it == host } >= 1
                )
                assertTrue(
                    "a line may serve at most two chunks",
                    requestedHosts.count { it == host } <= 2
                )
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `one range line serves eight chunks at no more than two concurrent sockets`() = runBlocking {
        val payload = ByteArray(16 * 1024) { index -> (index % 97).toByte() }
        val requestCount = AtomicInteger()
        val active = AtomicInteger()
        val maxActive = AtomicInteger()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                requestCount.incrementAndGet()
                val range = requireNotNull(chain.request().header("Range"))
                val match = requireNotNull(Regex("bytes=(\\d+)-(\\d+)").matchEntire(range))
                val start = match.groupValues[1].toLong()
                val end = match.groupValues[2].toLong()
                val now = active.incrementAndGet()
                maxActive.updateAndGet { previous -> maxOf(previous, now) }
                try {
                    Thread.sleep(40)
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .body(payload.copyOfRange(start.toInt(), end.toInt() + 1).toResponseBody())
                        .build()
                } finally {
                    active.decrementAndGet()
                }
            })
            .build()
        val directory = Files.createTempDirectory("mca-shard-single-line").toFile()
        try {
            val temp = File(directory, ".update.apk.part")
            val finalFile = File(directory, "update.apk")
            val downloader = AppUpdateParallelDownloader(concurrency = 8, client = client)
            downloader.download(
                lines = listOf(
                    AppUpdateDownloadLine(
                        url = "https://gh-proxy.com/$repositoryPath",
                        label = "gh-proxy.com",
                        supportsRange = true,
                        throughputBytesPerSecond = 8_000_000L
                    )
                ),
                expectedBytes = payload.size.toLong(),
                tempFile = temp,
                finalFile = finalFile
            )
            assertArrayEquals(payload, finalFile.readBytes())
            assertTrue("cap not enforced: ${maxActive.get()}", maxActive.get() <= 2)
            assertTrue("expected real overlap, saw ${maxActive.get()}", maxActive.get() >= 2)
            assertEquals(8, requestCount.get())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a failing chunk keeps its bytes and retries on the next line`() = runBlocking {
        val payload = ByteArray(16 * 1024) { index -> (index % 211).toByte() }
        val failAfterBytes = 100
        val observedRanges = CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val host = chain.request().url.host
                val range = requireNotNull(chain.request().header("Range"))
                observedRanges += "$host:$range"
                val match = requireNotNull(Regex("bytes=(\\d+)-(\\d+)").matchEntire(range))
                val start = match.groupValues[1].toLong()
                val end = match.groupValues[2].toLong()
                if (host == "gh-proxy.com" && start == 0L) {
                    // First chunk: 206 headers arrive, 100 bytes are written, then the socket dies.
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .body(FailingBody(payload.copyOfRange(0, failAfterBytes + 1), failAfterBytes))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .body(payload.copyOfRange(start.toInt(), end.toInt() + 1).toResponseBody())
                        .build()
                }
            })
            .build()
        val directory = Files.createTempDirectory("mca-shard-retry").toFile()
        try {
            val temp = File(directory, ".update.apk.part")
            val finalFile = File(directory, "update.apk")
            val downloader = AppUpdateParallelDownloader(concurrency = 8, client = client)
            var stats: AppUpdateDownloadStats? = null
            downloader.download(
                lines = listOf(
                    AppUpdateDownloadLine(
                        url = "https://gh-proxy.com/$repositoryPath",
                        label = "gh-proxy.com",
                        supportsRange = true
                    ),
                    AppUpdateDownloadLine(
                        url = "https://gh.acmsz.top/$repositoryPath",
                        label = "gh.acmsz.top",
                        supportsRange = true
                    )
                ),
                expectedBytes = payload.size.toLong(),
                tempFile = temp,
                finalFile = finalFile,
                onStats = { value -> stats = value }
            )
            assertArrayEquals(payload, finalFile.readBytes())
            // The retry resumed at byte 100 instead of restarting the chunk from 0.
            assertEquals(
                "bytes=100-2047",
                observedRanges.first { it == "gh.acmsz.top:bytes=100-2047" }
                    .substringAfter("gh.acmsz.top:")
            )
            assertTrue("expected at least one retry, saw ${stats?.retries}", (stats?.retries ?: 0L) >= 1L)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `no range line falls back to a single stream and says so`() = runBlocking {
        val payload = ByteArray(12 * 1024) { index -> (index % 41).toByte() }
        val hosts = CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                hosts += chain.request().url.host
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            })
            .build()
        val directory = Files.createTempDirectory("mca-single-stream").toFile()
        try {
            val temp = File(directory, ".update.apk.part")
            val finalFile = File(directory, "update.apk")
            val downloader = AppUpdateParallelDownloader(concurrency = 8, client = client)
            val notices = CopyOnWriteArrayList<String>()
            var stats: AppUpdateDownloadStats? = null
            downloader.download(
                lines = listOf(
                    AppUpdateDownloadLine(
                        url = "https://gh-proxy.com/$repositoryPath",
                        label = "gh-proxy.com",
                        supportsRange = false,
                        throughputBytesPerSecond = 7_000_000L
                    ),
                    AppUpdateDownloadLine(
                        url = "$assetUrl",
                        label = APP_UPDATE_DIRECT_LABEL,
                        supportsRange = false
                    )
                ),
                expectedBytes = payload.size.toLong(),
                tempFile = temp,
                finalFile = finalFile,
                onNotice = { notice -> notices += notice },
                onStats = { value -> stats = value }
            )
            assertArrayEquals(payload, finalFile.readBytes())
            assertEquals(listOf("gh-proxy.com"), hosts.toList())
            assertEquals(AppUpdateDownloadMode.SINGLE_STREAM, stats?.mode)
            assertEquals(1, notices.size)
            assertTrue(notices.single(), notices.single().contains("单流"))
            assertTrue(notices.single(), notices.single().contains("不支持分段"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a stalled chunk retries on the best untried line from retained bytes`() = runBlocking {
        val payload = ByteArray(8 * 1024) { index -> (index % 199).toByte() }
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val host = chain.request().url.host
                val range = requireNotNull(chain.request().header("Range"))
                val match = requireNotNull(Regex("bytes=(\\d+)-(\\d+)").matchEntire(range))
                val start = match.groupValues[1].toLong()
                val end = match.groupValues[2].toLong()
                if (host == "gh.acmsz.top") {
                    // The slow line never delivers the first byte inside the 200 ms chunk ceiling.
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .body(StalledBody(payload.copyOfRange(start.toInt(), end.toInt() + 1)) { Thread.sleep(600) })
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .body(payload.copyOfRange(start.toInt(), end.toInt() + 1).toResponseBody())
                        .build()
                }
            })
            .build()
        val directory = Files.createTempDirectory("mca-shard-chunk-timeout").toFile()
        try {
            val downloader = AppUpdateParallelDownloader(
                concurrency = 2,
                chunkTimeoutMs = 200L,
                client = client
            )
            var stats: AppUpdateDownloadStats? = null
            downloader.download(
                lines = listOf(
                    AppUpdateDownloadLine(
                        url = "https://gh-proxy.com/$repositoryPath",
                        label = "gh-proxy.com",
                        supportsRange = true,
                        throughputBytesPerSecond = 8_000_000L
                    ),
                    AppUpdateDownloadLine(
                        url = "https://gh.acmsz.top/$repositoryPath",
                        label = "gh.acmsz.top",
                        supportsRange = true,
                        throughputBytesPerSecond = 1_000_000L
                    )
                ),
                expectedBytes = payload.size.toLong(),
                tempFile = File(directory, ".update.apk.part"),
                finalFile = File(directory, "update.apk"),
                onStats = { value -> stats = value }
            )
            assertArrayEquals(payload, File(directory, "update.apk").readBytes())
            assertTrue("expected a stall retry, saw ${stats?.retries}", (stats?.retries ?: 0L) >= 1L)
        } finally {
            directory.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------------------------------
    // Resume
    // ---------------------------------------------------------------------------------------

    @Test
    fun `existing part files resume at their byte offset and complete one is not requested`() =
        runBlocking {
            val payload = ByteArray(16 * 1024) { index -> (index % 233).toByte() }
            val observedRanges = CopyOnWriteArrayList<String>()
            val client = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val range = requireNotNull(chain.request().header("Range"))
                    observedRanges += range
                    val match = requireNotNull(Regex("bytes=(\\d+)-(\\d+)").matchEntire(range))
                    val start = match.groupValues[1].toLong()
                    val end = match.groupValues[2].toLong()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $start-$end/${payload.size}")
                        .body(payload.copyOfRange(start.toInt(), end.toInt() + 1).toResponseBody())
                        .build()
                })
                .build()
            val directory = Files.createTempDirectory("mca-shard-resume").toFile()
            try {
                val temp = File(directory, ".update.apk.part")
                val finalFile = File(directory, "update.apk")
                // Part 0 has 1000 of 2048 bytes; part 3 is already complete. Part file naming is
                // ".${tempFile.name}.range.$index" -> "..update.apk.part.range.N".
                File(directory, "..update.apk.part.range.0")
                    .writeBytes(payload.copyOfRange(0, 1_000))
                File(directory, "..update.apk.part.range.3")
                    .writeBytes(payload.copyOfRange(6_144, 8_192))
                val downloader = AppUpdateParallelDownloader(concurrency = 8, client = client)
                downloader.download(
                    lines = listOf(
                        AppUpdateDownloadLine(
                            url = "https://gh-proxy.com/$repositoryPath",
                            label = "gh-proxy.com",
                            supportsRange = true
                        )
                    ),
                    expectedBytes = payload.size.toLong(),
                    tempFile = temp,
                    finalFile = finalFile
                )
                assertArrayEquals(payload, finalFile.readBytes())
                assertTrue(observedRanges.contains("bytes=1000-2047"))
                assertFalse(
                    "a complete part must not be re-requested",
                    observedRanges.any { it == "bytes=6144-8191" }
                )
            } finally {
                directory.deleteRecursively()
            }
        }

    // ---------------------------------------------------------------------------------------
    // SHA-256 refusal
    // ---------------------------------------------------------------------------------------

    @Test
    fun `a sha256 mismatch deletes the file and refuses completion`() = runBlocking {
        val payload = ByteArray(8 * 1024) { index -> (index % 53).toByte() }
        val asset = GitHubReleaseAsset(
            name = "MCA-v0.4.4-arm64-v8a.apk",
            downloadUrl = assetUrl,
            sizeBytes = payload.size.toLong(),
            digest = null
        )
        val release = GitHubRelease(
            tagName = "v0.4.4",
            name = "MCA 0.4.4",
            htmlUrl = GITHUB_RELEASE_PAGE_URL,
            body = "",
            publishedAt = "",
            draft = false,
            prerelease = false,
            assets = listOf(asset)
        )
        val candidate = AppUpdateCandidate(
            release = release,
            version = requireNotNull(parseReleaseVersionOrNull("v0.4.4")),
            apkAsset = asset,
            checksumAsset = null,
            expectedSha256 = "00".repeat(32)
        )
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            })
            .build()
        val directory = Files.createTempDirectory("mca-sha-reject").toFile()
        try {
            val downloader = AppUpdateDownloader(
                parallelDownloader = AppUpdateParallelDownloader(client = client)
            )
            val error = runCatching {
                downloader.download(
                    candidate = candidate,
                    expectedSha256 = "00".repeat(32),
                    updatesDirectory = directory,
                    lines = listOf(
                        AppUpdateDownloadLine(
                            url = "https://gh-proxy.com/$repositoryPath",
                            label = "gh-proxy.com",
                            supportsRange = false
                        )
                    )
                )
            }.exceptionOrNull()
            assertTrue(error != null)
            assertTrue(error!!.message.orEmpty().contains("SHA-256"))
            assertFalse(File(directory, asset.name).exists())
            assertEquals(emptyList<File>(), directory.listFiles()?.toList())
        } finally {
            directory.deleteRecursively()
        }
    }
}

/** A 206 body that delivers [failAfterBytes] bytes and then throws, simulating a shard cut-off. */
private class FailingBody(
    private val payload: ByteArray,
    private val failAfterBytes: Int
) : ResponseBody() {
    override fun contentType() = "application/octet-stream".toMediaType()

    override fun contentLength(): Long = payload.size.toLong()

    override fun source(): BufferedSource {
        val source = object : Source {
            private var offset = 0

            override fun timeout(): Timeout = Timeout.NONE

            override fun close() = Unit

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (offset >= failAfterBytes) throw IOException("simulated chunk failure")
                val count = minOf(byteCount, (failAfterBytes - offset).toLong(), 65_536L).toInt()
                sink.write(payload, offset, count)
                offset += count
                return count.toLong()
            }
        }
        return source.buffer()
    }
}

/** A 206 body that stalls before its first byte, letting the per-chunk call timeout fire. */
private class StalledBody(
    private val payload: ByteArray,
    private val beforeFirstByte: () -> Unit
) : ResponseBody() {
    override fun contentType() = "application/octet-stream".toMediaType()

    override fun contentLength(): Long = payload.size.toLong()

    override fun source(): BufferedSource {
        val source = object : Source {
            private var offset = 0
            private var stalled = false

            override fun timeout(): Timeout = Timeout.NONE

            override fun close() = Unit

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (!stalled) {
                    stalled = true
                    beforeFirstByte()
                    throw IOException("simulated stalled chunk")
                }
                if (offset >= payload.size) return -1L
                val count = minOf(byteCount, 65_536L, (payload.size - offset).toLong()).toInt()
                sink.write(payload, offset, count)
                offset += count
                return count.toLong()
            }
        }
        return source.buffer()
    }
}