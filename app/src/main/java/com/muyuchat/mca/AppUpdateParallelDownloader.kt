package com.muyuchat.mca

import com.muyuchat.core.download.DownloadStatus
import com.muyuchat.core.download.DownloadTaskSnapshot
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Cross-line sharded range downloader for the update APK (SP-FAST-UPDATE).
 *
 * ## Why shards span lines
 *
 * The previous implementation opened [concurrency] connections to **one** line. A single proxy/IP is
 * commonly rate-limited, so eight sockets to the same host do not add up: the measured 4 MB
 * throughput of the best lines is a per-line figure. This downloader splits the file into
 * [concurrency] chunks and rotates each chunk onto a *different* Range-capable line, with at most
 * [maxPerLine] concurrent sockets per line, so aggregate throughput is the sum of the lines rather
 * than eight times one line's rate.
 *
 * ## Contract
 *
 * - Only lines whose probe saw `206` (`supportsRange = true`) may source a chunk. A line that
 *   answers `200` to a Range request is demoted at runtime and the chunk is retried elsewhere.
 * - Chunk `i` starts on source line `i % rangeLineCount`; a failed chunk (timeout, 5xx, wrong byte
 *   count) keeps its already-written bytes and retries on the **best line it has not tried yet**
 *   (the plan order is the phase-2 throughput order), up to [maxRetries] times (3 by default). A
 *   slow line therefore cannot own a full-size chunk forever: one attempt is bounded by
 *   [chunkTimeoutMs], and the retry starts at the retained byte offset. The exception names the
 *   chunk, the line and the failure code.
 * - If no line supports ranges at all, the downloader falls back to a single stream on the best
 *   candidate line and says so through [onNotice] and the progress snapshot message.
 * - Each chunk has its own `.part`; a new call resumes at the existing byte offset. Final assembly
 *   re-checks the exact size, and the caller still verifies SHA-256 / package / version / ABI.
 * - Progress is aggregated across all chunks, so the existing UI keeps working unchanged.
 */
internal class AppUpdateParallelDownloader(
    private val concurrency: Int = 8,
    /** Per-line concurrent socket cap; a proxy usually throttles one IP, not one connection. */
    private val maxPerLine: Int = 2,
    /** Line switches allowed for one chunk after its first attempt fails. */
    private val maxRetries: Int = 3,
    /**
     * Wall-clock ceiling of one chunk attempt. A 103 MB chunk at >= ~1.8 MB/s finishes in ~60 s;
     * slower lines time out, keep their bytes and retry on the best untried line. This is what
     * keeps an unmeasured 5 KB/s proxy from owning a chunk for hours.
     */
    private val chunkTimeoutMs: Long = 60_000L,
    private val client: OkHttpClient = defaultUpdateRangeClient(),
    private val log: (String) -> Unit = {}
) {
    /** Chunk transfers get a bounded per-call ceiling; the single-stream fallback stays unlimited. */
    private val chunkClient: OkHttpClient =
        if (chunkTimeoutMs > 0L) {
            client.newBuilder().callTimeout(chunkTimeoutMs, TimeUnit.MILLISECONDS).build()
        } else {
            client
        }
    init {
        require(concurrency > 0) { "更新下载并发数必须为正。" }
        require(maxPerLine > 0) { "单线路并发上限必须为正。" }
        require(maxRetries >= 0) { "更新分片重试次数不能为负。" }
    }

    /**
     * Downloads [expectedBytes] to [finalFile] using the ordered [lines] plan.
     *
     * @param onNotice called once when the downloader falls back to a single stream (the UI shows
     *   that the chosen line cannot shard); never used for a sharded download.
     */
    suspend fun download(
        lines: List<AppUpdateDownloadLine>,
        expectedBytes: Long,
        tempFile: File,
        finalFile: File,
        onProgress: (DownloadTaskSnapshot) -> Unit = {},
        onStats: (AppUpdateDownloadStats) -> Unit = {},
        onNotice: (String) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        require(expectedBytes > 0L) { "更新 APK 缺少文件大小。" }
        require(lines.isNotEmpty()) { "更新 APK 没有可用的下载线路。" }
        require(lines.all { isTrustedGitHubDownloadUrl(it.url) }) {
            "更新 APK 地址不是受信任的 GitHub 地址。"
        }
        val parent = requireNotNull(tempFile.parentFile) { "更新临时目录无效。" }
        parent.mkdirs()
        val startedAtNanos = System.nanoTime()
        val rangeLines = lines.filter { it.supportsRange }
        if (rangeLines.isEmpty()) {
            val chosen = lines.first()
            val notice = singleStreamNotice(chosen, reason = "所有候选线路均不支持 Range 分段")
            log("MCA-UPDATE-DL mode=single_stream label=${chosen.label} reason=no_range_line")
            onNotice(notice)
            val file = downloadSingleStream(chosen, expectedBytes, tempFile, finalFile, onProgress, notice)
            emitStats(
                onStats = onStats,
                mode = AppUpdateDownloadMode.SINGLE_STREAM,
                perLineBytes = mapOf(chosen.label to file.length()),
                elapsedMs = elapsedMillis(startedAtNanos),
                totalBytes = file.length(),
                retries = 0,
                failures = emptyList()
            )
            return@withContext file
        }
        log(
            "MCA-UPDATE-DL mode=sharded rangeLines=${rangeLines.size} parts=$concurrency " +
                "perLineCap=$maxPerLine retries=$maxRetries chunkTimeoutMs=$chunkTimeoutMs " +
                "labels=${rangeLines.joinToString(",") { it.label }}"
        )
        val perLineBytes = ConcurrentHashMap<String, AtomicLong>()
        val failureNotes = ConcurrentHashMap.newKeySet<String>()
        try {
            val parts = buildParts(expectedBytes, parent, tempFile)
            val progress = Progress(
                expectedBytes = expectedBytes,
                initialBytes = parts.sumOf { part -> existingBytes(part) },
                tempFile = tempFile,
                finalFile = finalFile,
                onProgress = onProgress
            )
            progress.publish(force = true, status = DownloadStatus.RUNNING)
            val unusable = ConcurrentHashMap.newKeySet<String>()
            val perLineSlots = rangeLines.associate { line -> line.label to Semaphore(maxPerLine) }
            val retryCount = AtomicLong()
            coroutineScope {
                parts.map { part ->
                    async(Dispatchers.IO) {
                        downloadPart(
                            part = part,
                            lines = rangeLines,
                            initialLineIndex = part.index % rangeLines.size,
                            perLineSlots = perLineSlots,
                            unusable = unusable,
                            progress = progress,
                            perLineBytes = perLineBytes,
                            failureNotes = failureNotes,
                            retryCount = retryCount,
                            totalBytes = expectedBytes
                        )
                    }
                }.awaitAll()
            }
            val combined = assemble(parts, tempFile, expectedBytes)
            moveFinished(combined, finalFile)
            parts.forEach { part -> part.file.delete() }
            progress.publish(force = true, status = DownloadStatus.DONE)
            emitStats(
                onStats = onStats,
                mode = AppUpdateDownloadMode.SHARDED,
                perLineBytes = perLineBytes.toMap().mapValues { (_, value) -> value.get() },
                elapsedMs = elapsedMillis(startedAtNanos),
                totalBytes = expectedBytes,
                retries = retryCount.toLong(),
                failures = failureNotes.toList()
            )
            finalFile
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ShardingImpossible) {
            // Everything claimed Range and then refused it. Parts are unusable; restart as a
            // single stream on the best still-trusted candidate and report the fallback.
            partsFor(tempFile, concurrency).forEach { file -> file.delete() }
            tempFile.delete()
            val chosen = lines.first()
            val notice = singleStreamNotice(chosen, reason = "运行时发现候选线路不支持 Range 分段")
            log("MCA-UPDATE-DL mode=single_stream label=${chosen.label} reason=runtime_no_range")
            onNotice(notice)
            val file = downloadSingleStream(chosen, expectedBytes, tempFile, finalFile, onProgress, notice)
            emitStats(
                onStats = onStats,
                mode = AppUpdateDownloadMode.SINGLE_STREAM,
                perLineBytes = mapOf(chosen.label to file.length()),
                elapsedMs = elapsedMillis(startedAtNanos),
                totalBytes = file.length(),
                retries = 0,
                failures = failureNotes.toList()
            )
            file
        } catch (error: Throwable) {
            throw error
        }
    }

    /** Removes partial chunk files after the caller abandons this download line plan. */
    fun discard(tempFile: File) {
        partsFor(tempFile, concurrency).forEach { file -> file.delete() }
        tempFile.delete()
    }

    // -------------------------------------------------------------------------------------------
    // Sharded path
    // -------------------------------------------------------------------------------------------

    private suspend fun downloadPart(
        part: RangePart,
        lines: List<AppUpdateDownloadLine>,
        initialLineIndex: Int,
        perLineSlots: Map<String, Semaphore>,
        unusable: MutableSet<String>,
        progress: Progress,
        perLineBytes: ConcurrentHashMap<String, AtomicLong>,
        failureNotes: MutableSet<String>,
        retryCount: AtomicLong,
        totalBytes: Long
    ) {
        var existing = existingBytes(part)
        if (existing == part.length) {
            progress.add(0L)
            return
        }
        val written = AtomicLong(existing)
        val tried = mutableSetOf<String>()
        // First attempt keeps the round-robin assignment; later attempts choose the best untried
        // line from the plan order, so a slow line is abandoned instead of stalling the chunk.
        var pendingLine: AppUpdateDownloadLine? = lines[initialLineIndex]
        var retries = 0
        var lastFailure: Throwable? = null
        var lastLabel = lines[initialLineIndex].label
        var lastCode = "unknown"
        while (true) {
            currentCoroutineContext().ensureActive()
            // The plan is ordered by phase-2 throughput, so "first untried" is also "best untried".
            val line = pendingLine?.takeIf { it.label !in unusable }
                ?: nextUntriedLine(lines, tried, unusable)
                ?: run {
                    if (unusable.containsAll(lines.map { it.label })) {
                        // Every line answered 200 to a Range request: this plan cannot be sharded.
                        throw ShardingImpossible("所有候选线路在运行时均不支持 Range")
                    }
                    throw AppUpdateDownloadException(
                        message = "更新分片 ${part.index} 已尝试所有可用线路仍失败：" +
                            "range=${part.start}-${part.end} error=$lastCode " +
                            "tried=${tried.joinToString(",")}",
                        partIndex = part.index,
                        lineLabel = lastLabel,
                        rangeStart = part.start,
                        rangeEnd = part.end,
                        errorCode = lastCode,
                        failedLineLabels = failureNotes.toList(),
                        cause = lastFailure
                    )
                }
            pendingLine = null
            tried += line.label
            val slot = perLineSlots.getValue(line.label)
            try {
                slot.withPermit {
                    fetchRange(
                        line = line,
                        part = part,
                        written = written,
                        totalBytes = totalBytes,
                        progress = progress,
                        perLineBytes = perLineBytes
                    )
                }
                require(part.file.length() == part.length) {
                    "更新分片不完整：${part.file.length()} / ${part.length}"
                }
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                lastFailure = error
                lastLabel = line.label
                lastCode = classify(error)
                if (error is RangeUnsupported) {
                    // A Range-ignoring 200 demotes the line for the whole download, not just this
                    // chunk: shard sources must answer 206.
                    unusable += line.label
                    failureNotes += "${line.label}: range_unsupported part=${part.index}"
                    log(
                        "MCA-UPDATE-DL part=${part.index} line=${line.label} " +
                            "action=demote reason=range_unsupported"
                    )
                } else {
                    failureNotes += "${line.label}: $lastCode part=${part.index}"
                    log(
                        "MCA-UPDATE-DL part=${part.index} line=${line.label} " +
                            "attempt=${retries + 1} failure=$lastCode detail=${error.message ?: "-"}"
                    )
                }
            }
            retries++
            retryCount.incrementAndGet()
            if (retries > maxRetries) {
                throw AppUpdateDownloadException(
                    message = "更新分片 ${part.index} 下载失败：line=$lastLabel " +
                        "range=${part.start}-${part.end} error=$lastCode " +
                        "retries=$retries message=${lastFailure?.message ?: "-"}",
                    partIndex = part.index,
                    lineLabel = lastLabel,
                    rangeStart = part.start,
                    rangeEnd = part.end,
                    errorCode = lastCode,
                    failedLineLabels = failureNotes.toList(),
                    cause = lastFailure
                )
            }
            delay(400L * retries)
        }
    }

    private suspend fun fetchRange(
        line: AppUpdateDownloadLine,
        part: RangePart,
        written: AtomicLong,
        totalBytes: Long,
        progress: Progress,
        perLineBytes: ConcurrentHashMap<String, AtomicLong>
    ) {
        val start = part.start + written.get()
        val request = Request.Builder()
            .url(line.url)
            .header("Range", "bytes=$start-${part.end}")
            .header("Accept", "application/octet-stream,*/*")
            .header("Accept-Encoding", "identity")
            .header("User-Agent", "MCA-App-Update")
            .get()
            .build()
        val response = awaitResponse(chunkClient, request)
        response.use {
            if (response.code == 416 && written.get() == part.length) return
            if (response.code == 200) throw RangeUnsupported(line.label)
            require(response.code == 206) {
                "更新分片下载失败：HTTP ${response.code}（line=${line.label} part=${part.index}）"
            }
            val contentRange = response.header("Content-Range")
            val range = contentRange?.let(CONTENT_RANGE::matchEntire)
            require(range != null) { "更新分片缺少 Content-Range（line=${line.label}）。" }
            val responseStart = range.groupValues[1].toLongOrNull()
            val responseEnd = range.groupValues[2].toLongOrNull()
            val responseTotal = range.groupValues[3].toLongOrNull()
            require(
                responseStart == start &&
                    responseEnd == part.end &&
                    responseTotal == totalBytes
            ) {
                "更新分片范围不匹配（line=${line.label} part=${part.index}）。"
            }
            val body = requireNotNull(response.body) { "更新分片响应为空（line=${line.label}）。" }
            RandomAccessFile(part.file, "rw").use { output ->
                output.seek(written.get())
                body.byteStream().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written.addAndGet(read.toLong())
                        progress.add(read.toLong())
                        perLineBytes.computeIfAbsent(line.label) { AtomicLong() }
                            .addAndGet(read.toLong())
                    }
                }
            }
        }
    }

    private fun buildParts(expectedBytes: Long, parent: File, tempFile: File): List<RangePart> {
        val chunkLength = (expectedBytes + concurrency - 1L) / concurrency
        return (0 until concurrency).map { index ->
            val start = index * chunkLength
            val end = ((index + 1L) * chunkLength - 1L).coerceAtMost(expectedBytes - 1L)
            RangePart(index, start, end, File(parent, partName(tempFile, index)))
        }.filter { it.start <= it.end }
    }

    private fun assemble(parts: List<RangePart>, tempFile: File, expectedBytes: Long): File {
        tempFile.delete()
        tempFile.outputStream().buffered(1024 * 1024).use { output ->
            parts.forEach { part ->
                part.file.inputStream().buffered(1024 * 1024).use { input ->
                    input.copyTo(output, 1024 * 1024)
                }
            }
        }
        require(tempFile.length() == expectedBytes) {
            "更新 APK 大小不匹配：${tempFile.length()} / $expectedBytes"
        }
        return tempFile
    }

    // -------------------------------------------------------------------------------------------
    // Single-stream fallback
    // -------------------------------------------------------------------------------------------

    private suspend fun downloadSingleStream(
        line: AppUpdateDownloadLine,
        expectedBytes: Long,
        tempFile: File,
        finalFile: File,
        onProgress: (DownloadTaskSnapshot) -> Unit,
        notice: String
    ): File {
        var existing = if (tempFile.isFile) tempFile.length().coerceAtMost(expectedBytes) else 0L
        if (existing >= expectedBytes) {
            require(tempFile.length() == expectedBytes) { "单流续传文件大小不匹配。" }
            moveFinished(tempFile, finalFile)
            Progress(
                expectedBytes = expectedBytes,
                initialBytes = existing,
                tempFile = tempFile,
                finalFile = finalFile,
                onProgress = onProgress,
                notice = notice
            ).publish(force = true, status = DownloadStatus.DONE)
            return finalFile
        }
        val progress = Progress(
            expectedBytes = expectedBytes,
            initialBytes = existing,
            tempFile = tempFile,
            finalFile = finalFile,
            onProgress = onProgress,
            notice = notice
        )
        progress.publish(force = true, status = DownloadStatus.RUNNING)
        val started = existing
        val request = Request.Builder()
            .url(line.url)
            .apply { if (started > 0L) header("Range", "bytes=$started-") }
            .header("Accept", "application/octet-stream,*/*")
            .header("Accept-Encoding", "identity")
            .header("User-Agent", "MCA-App-Update")
            .get()
            .build()
        var appendFrom = started
        val response = awaitResponse(client, request)
        response.use {
            require(response.code == 200 || response.code == 206) {
                "单流更新下载失败：HTTP ${response.code}（line=${line.label}）"
            }
            if (response.code == 200 && started > 0L) {
                // The server ignored the resume Range: restart from byte 0, never join two bodies.
                appendFrom = 0L
                progress.reset(0L)
                RandomAccessFile(tempFile, "rw").use { output -> output.setLength(0L) }
            }
            if (response.code == 206) {
                val range = response.header("Content-Range")?.let(CONTENT_RANGE::matchEntire)
                require(range != null) { "单流续传缺少 Content-Range。" }
                require(
                    range.groupValues[1].toLongOrNull() == appendFrom &&
                        range.groupValues[3].toLongOrNull() == expectedBytes
                ) { "单流续传范围不匹配（line=${line.label}）。" }
            }
            val body = requireNotNull(response.body) { "单流更新下载响应为空。" }
            RandomAccessFile(tempFile, "rw").use { output ->
                output.seek(appendFrom)
                body.byteStream().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = appendFrom
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        total += read
                        progress.add(read.toLong())
                        if (total > expectedBytes) {
                            throw IOException("单流更新下载超出文件大小：$total / $expectedBytes")
                        }
                    }
                }
            }
        }
        progress.setNotice(null)
        require(tempFile.length() == expectedBytes) {
            "单流更新下载大小不匹配：${tempFile.length()} / $expectedBytes"
        }
        moveFinished(tempFile, finalFile)
        progress.publish(force = true, status = DownloadStatus.DONE)
        return finalFile
    }

    private fun moveFinished(source: File, finalFile: File) {
        if (source.canonicalFile == finalFile.canonicalFile) return
        Files.move(
            source.toPath(),
            finalFile.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
        )
    }

    // -------------------------------------------------------------------------------------------
    // Shared helpers
    // -------------------------------------------------------------------------------------------

    private suspend fun awaitResponse(client: OkHttpClient, request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) {
                        continuation.resume(response)
                    } else {
                        response.close()
                    }
                }
            })
        }

    private fun existingBytes(part: RangePart): Long {
        if (!part.file.isFile) return 0L
        val actual = part.file.length()
        return if (actual > part.length) {
            part.file.delete()
            0L
        } else {
            actual
        }
    }

    private fun nextUntriedLine(
        lines: List<AppUpdateDownloadLine>,
        tried: Set<String>,
        unusable: Set<String>
    ): AppUpdateDownloadLine? = lines.firstOrNull { line ->
        line.label !in tried && line.label !in unusable
    }

    private fun classify(error: Throwable): String = when {
        error is RangeUnsupported -> "range_unsupported"
        error is java.io.InterruptedIOException -> "timeout"
        error is AppUpdateDownloadException -> error.errorCode
        error is IOException -> "io"
        else -> "error"
    }

    private fun singleStreamNotice(line: AppUpdateDownloadLine, reason: String): String {
        val speed = if (line.throughputBytesPerSecond > 0L) {
            "，实测吞吐 ${String.format(java.util.Locale.US, "%.1f", line.throughputBytesPerSecond / (1024.0 * 1024.0))} MB/s"
        } else {
            ""
        }
        return "线路 ${line.label} 不支持分段下载（$reason$speed），已改用单流下载。"
    }

    private fun emitStats(
        onStats: (AppUpdateDownloadStats) -> Unit,
        mode: AppUpdateDownloadMode,
        perLineBytes: Map<String, Long>,
        elapsedMs: Long,
        totalBytes: Long,
        retries: Long,
        failures: List<String>
    ) {
        log(
            "MCA-UPDATE-DL done mode=${mode.wireName} bytes=$totalBytes elapsedMs=$elapsedMs " +
                "avgBps=${if (elapsedMs > 0) totalBytes * 1000L / elapsedMs else 0L} " +
                "retries=$retries perLine=${perLineBytes.entries.joinToString(",") { "${it.key}=${it.value}" }}"
        )
        onStats(
            AppUpdateDownloadStats(
                mode = mode,
                perLineBytes = perLineBytes,
                elapsedMs = elapsedMs,
                totalBytes = totalBytes,
                retries = retries,
                failures = failures
            )
        )
    }

    private fun elapsedMillis(startedAtNanos: Long): Long =
        ((System.nanoTime() - startedAtNanos) / 1_000_000L).coerceAtLeast(1L)

    private data class RangePart(
        val index: Int,
        val start: Long,
        val end: Long,
        val file: File
    ) {
        val length: Long get() = end - start + 1L
    }

    private class RangeUnsupported(val label: String) : IOException("服务端不支持更新分片下载。")

    private class ShardingImpossible(message: String) : IOException(message)

    private inner class Progress(
        private val expectedBytes: Long,
        initialBytes: Long,
        private val tempFile: File,
        private val finalFile: File,
        private val onProgress: (DownloadTaskSnapshot) -> Unit,
        private var notice: String? = null
    ) {
        private val downloaded = AtomicLong(initialBytes)
        private val startedAt = System.nanoTime()
        private val lastPublishAt = AtomicLong(0L)

        fun add(bytes: Long) {
            if (bytes > 0L) downloaded.addAndGet(bytes)
            publish(force = false)
        }

        fun reset(bytes: Long) {
            downloaded.set(bytes)
        }

        fun setNotice(value: String?) {
            notice = value
        }

        fun publish(force: Boolean, status: DownloadStatus = DownloadStatus.RUNNING) {
            val now = System.nanoTime()
            val previous = lastPublishAt.get()
            if (!force && now - previous < PUBLISH_INTERVAL_NANOS) return
            if (!lastPublishAt.compareAndSet(previous, now)) return
            val bytes = downloaded.get().coerceAtMost(expectedBytes)
            val elapsedSeconds = ((now - startedAt) / 1_000_000_000L).coerceAtLeast(1L)
            val speed = (bytes / elapsedSeconds).coerceAtLeast(0L)
            val remaining = if (speed > 0L) {
                val left = expectedBytes - bytes
                left / speed + if (left % speed == 0L) 0L else 1L
            } else null
            onProgress(
                DownloadTaskSnapshot(
                    repoId = GITHUB_RELEASE_REPOSITORY,
                    revision = finalFile.name,
                    fileName = finalFile.name,
                    url = "",
                    expectedLength = expectedBytes,
                    downloadedBytes = bytes,
                    speedBytesPerSecond = speed,
                    remainingSeconds = remaining,
                    // A single-stream fallback must stay visible in the UI: the owner maps this
                    // field to AppUpdateState.message, so the explanation does not flash for 250 ms.
                    errorMessage = notice,
                    tempFile = tempFile,
                    finalFile = finalFile,
                    status = status
                )
            )
        }
    }

    private companion object {
        private val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
        private val PUBLISH_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(250L)

        fun partName(tempFile: File, index: Int): String = ".${tempFile.name}.range.$index"

        fun partsFor(tempFile: File, concurrency: Int): List<File> {
            val parent = tempFile.parentFile ?: return emptyList()
            return (0 until concurrency).map { index -> File(parent, partName(tempFile, index)) }
        }
    }
}

/** How one download ran; used by the device evidence host and by failure diagnostics. */
internal data class AppUpdateDownloadStats(
    val mode: AppUpdateDownloadMode,
    val perLineBytes: Map<String, Long>,
    val elapsedMs: Long,
    val totalBytes: Long,
    val retries: Long,
    val failures: List<String>
) {
    val averageBytesPerSecond: Long
        get() = if (elapsedMs > 0L) totalBytes * 1000L / elapsedMs else 0L
}

internal enum class AppUpdateDownloadMode(val wireName: String) {
    SHARDED("sharded"),
    SINGLE_STREAM("single_stream")
}

/**
 * Typed failure so the update fallback can name the line/chunk that failed and downgrade exactly
 * those lines instead of blaming the whole plan.
 */
internal class AppUpdateDownloadException(
    message: String,
    val partIndex: Int?,
    val lineLabel: String?,
    val rangeStart: Long?,
    val rangeEnd: Long?,
    val errorCode: String,
    val failedLineLabels: List<String>,
    cause: Throwable? = null
) : IOException(message, cause)

private fun defaultUpdateRangeClient(): OkHttpClient = OkHttpClient.Builder()
    .followRedirects(true)
    .followSslRedirects(true)
    .retryOnConnectionFailure(true)
    .connectTimeout(20, TimeUnit.SECONDS)
    .readTimeout(90, TimeUnit.SECONDS)
    .callTimeout(0, TimeUnit.SECONDS)
    .addNetworkInterceptor { chain ->
        require(isTrustedGitHubDownloadUrl(chain.request().url.toString())) {
            "更新 APK 分片重定向到了不受信任的地址。"
        }
        chain.proceed(chain.request())
    }
    .build()
