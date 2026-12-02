package com.muyuchat.mca

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * HTTP measurement implementation of the accelerator channels (SP-UPDATE-ACCEL / SP-FAST-UPDATE).
 *
 * The measurement is a real request with a real deadline. Three request shapes exist:
 *
 * - `API`: GET `{line}{api.github.com/.../releases/latest}`, 6 s, accepted only when the body is
 *   HTTP 200 and parses with a non-blank `tag_name`.
 * - `LIVENESS` (asset phase 1): GET `{line}{assetUrl}` with `Range: bytes=0-65535`, 8 s, accepted as
 *   HTTP 200/206 when at least [GITHUB_ACCELERATOR_LIVENESS_MIN_BYTES] arrived. This sample only
 *   removes dead lines; its speed is diagnostic and never ranks.
 * - `THROUGHPUT` (asset phase 2): GET `{line}{assetUrl}` with `Range: bytes=0-(sample-1)`, accepted
 *   when the whole requested sample arrived (or the whole file when it is smaller than the sample).
 *   `ttfbMs` is measured at the OkHttp response-header callback; `throughputBytesPerSecond` excludes
 *   it, which is the number the downloader is actually going to get.
 *
 * The file owns request shape, per-phase acceptance rules and the timing/byte counting. The data
 * model and ordering are in `GitHubAcceleratorProbeResult.kt`; scheduling, the two-phase policy,
 * mobile degradation and the cold-list policy are orchestrated by `GitHubAcceleratorProber.kt`.
 */

private const val USER_AGENT = "MCA-App-Update"
private val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")

/** TTFB and body bytes are captured from the same response, so both timings share one clock. */
private class TimedResponse(val response: Response, val headersAtNanos: Long)

/** Measures the release-metadata channel; the caller owns the deadline and concurrency budget. */
internal suspend fun probeGitHubAcceleratorChannel(
    client: OkHttpClient,
    channel: GitHubAcceleratorChannel,
    targetUrl: String,
    accelerator: GitHubAccelerator,
    timeoutMs: Long
): GitHubAcceleratorProbeResult {
    val url = accelerate(targetUrl, accelerator)
    val request = Request.Builder()
        .url(url)
        .header("User-Agent", USER_AGENT)
        .header("Accept", "application/vnd.github+json")
        .get()
        .build()
    val startedAtNanos = System.nanoTime()
    return try {
        withTimeout(timeoutMs) {
            awaitResponse(client, request, startedAtNanos).let { timed ->
                timed.response.use { response ->
                    readApiProbeResult(channel, accelerator, response, timed, startedAtNanos)
                }
            }
        }
    } catch (timeout: TimeoutCancellationException) {
        failure(channel, GitHubAcceleratorProbePhase.API, accelerator, GitHubAcceleratorFailure.TIMEOUT, startedAtNanos)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        failure(channel, GitHubAcceleratorProbePhase.API, accelerator, GitHubAcceleratorFailure.IO, startedAtNanos)
    }
}

/**
 * Phase 1: 64 KB liveness sample. `ok` means "this line delivered >= 32 KB with status 200/206";
 * `throughputBytesPerSecond` is intentionally 0 so this sample can never rank the line.
 */
internal suspend fun probeGitHubAcceleratorLiveness(
    client: OkHttpClient,
    accelerator: GitHubAccelerator,
    targetUrl: String,
    timeoutMs: Long
): GitHubAcceleratorProbeResult {
    val url = accelerate(targetUrl, accelerator)
    val request = Request.Builder()
        .url(url)
        .header("User-Agent", USER_AGENT)
        .header("Range", "bytes=0-${GITHUB_ACCELERATOR_ASSET_PROBE_BYTES - 1L}")
        .header("Accept", "application/octet-stream,*/*")
        .header("Accept-Encoding", "identity")
        .get()
        .build()
    val startedAtNanos = System.nanoTime()
    return try {
        withTimeout(timeoutMs) {
            awaitResponse(client, request, startedAtNanos).let { timed ->
                timed.response.use { response ->
                    readLivenessProbeResult(accelerator, response, timed, startedAtNanos)
                }
            }
        }
    } catch (timeout: TimeoutCancellationException) {
        failure(
            channel = GitHubAcceleratorChannel.ASSET,
            phase = GitHubAcceleratorProbePhase.LIVENESS,
            accelerator = accelerator,
            reason = GitHubAcceleratorFailure.TIMEOUT,
            startedAtNanos = startedAtNanos
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        failure(
            channel = GitHubAcceleratorChannel.ASSET,
            phase = GitHubAcceleratorProbePhase.LIVENESS,
            accelerator = accelerator,
            reason = GitHubAcceleratorFailure.IO,
            startedAtNanos = startedAtNanos
        )
    }
}

/**
 * Phase 2: a [sampleBytes] throughput sample with `Range`, falling back to reading the first
 * [sampleBytes] of a range-ignoring 200. Throughput is `bytes / max(1, elapsed - ttfb)`; the raw
 * speed (`bytes / elapsed`) is kept for diagnostics.
 */
internal suspend fun probeGitHubAcceleratorThroughput(
    client: OkHttpClient,
    accelerator: GitHubAccelerator,
    targetUrl: String,
    sampleBytes: Long,
    timeoutMs: Long
): GitHubAcceleratorProbeResult {
    require(sampleBytes > 0L) { "加速线路吞吐采样大小必须为正。" }
    val url = accelerate(targetUrl, accelerator)
    val request = Request.Builder()
        .url(url)
        .header("User-Agent", USER_AGENT)
        .header("Range", "bytes=0-${sampleBytes - 1L}")
        .header("Accept", "application/octet-stream,*/*")
        .header("Accept-Encoding", "identity")
        .get()
        .build()
    val startedAtNanos = System.nanoTime()
    return try {
        withTimeout(timeoutMs) {
            awaitResponse(client, request, startedAtNanos).let { timed ->
                timed.response.use { response ->
                    readThroughputProbeResult(accelerator, response, timed, startedAtNanos, sampleBytes)
                }
            }
        }
    } catch (timeout: TimeoutCancellationException) {
        failure(
            channel = GitHubAcceleratorChannel.ASSET,
            phase = GitHubAcceleratorProbePhase.THROUGHPUT,
            accelerator = accelerator,
            reason = GitHubAcceleratorFailure.TIMEOUT,
            startedAtNanos = startedAtNanos
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        failure(
            channel = GitHubAcceleratorChannel.ASSET,
            phase = GitHubAcceleratorProbePhase.THROUGHPUT,
            accelerator = accelerator,
            reason = GitHubAcceleratorFailure.IO,
            startedAtNanos = startedAtNanos
        )
    }
}

private fun readApiProbeResult(
    channel: GitHubAcceleratorChannel,
    accelerator: GitHubAccelerator,
    response: Response,
    timed: TimedResponse,
    startedAtNanos: Long
): GitHubAcceleratorProbeResult {
    val code = response.code
    if (code != 200) {
        return failure(channel, GitHubAcceleratorProbePhase.API, accelerator, GitHubAcceleratorFailure.HTTP_PREFIX + code, startedAtNanos, httpCode = code)
    }
    val body = response.body ?: return failure(channel, GitHubAcceleratorProbePhase.API, accelerator, GitHubAcceleratorFailure.EMPTY_BODY, startedAtNanos, httpCode = code)
    val payload = readCapped(body, GITHUB_ACCELERATOR_ASSET_PROBE_BYTES)
    val bytes = payload.size.toLong()
    if (bytes <= 0L) {
        return failure(channel, GitHubAcceleratorProbePhase.API, accelerator, GitHubAcceleratorFailure.EMPTY_BODY, startedAtNanos, httpCode = code)
    }
    val hasTag = runCatching {
        JSONObject(String(payload, Charsets.UTF_8)).optString("tag_name").isNotBlank()
    }.getOrDefault(false)
    if (!hasTag) {
        return failure(
            channel = channel,
            phase = GitHubAcceleratorProbePhase.API,
            accelerator = accelerator,
            reason = GitHubAcceleratorFailure.NO_TAG_NAME,
            startedAtNanos = startedAtNanos,
            httpCode = code,
            bytes = bytes
        )
    }
    val elapsedMs = elapsedMillis(startedAtNanos)
    val ttfbMs = ttfbMillis(timed, startedAtNanos)
    val speed = speed(bytes, elapsedMs)
    return GitHubAcceleratorProbeResult(
        accelerator = accelerator,
        channel = channel,
        ok = true,
        httpCode = code,
        elapsedMs = elapsedMs,
        ttfbMs = ttfbMs,
        bytes = bytes,
        speedBytesPerSecond = speed,
        // The metadata channel has no bandwidth ranking contract; raw speed keeps the old order.
        throughputBytesPerSecond = speed,
        supportsRange = false,
        phase = GitHubAcceleratorProbePhase.API
    )
}

private fun readLivenessProbeResult(
    accelerator: GitHubAccelerator,
    response: Response,
    timed: TimedResponse,
    startedAtNanos: Long
): GitHubAcceleratorProbeResult {
    val code = response.code
    val phase = GitHubAcceleratorProbePhase.LIVENESS
    if (code != 200 && code != 206) {
        return failure(GitHubAcceleratorChannel.ASSET, phase, accelerator, GitHubAcceleratorFailure.HTTP_PREFIX + code, startedAtNanos, httpCode = code)
    }
    val body = response.body ?: return failure(GitHubAcceleratorChannel.ASSET, phase, accelerator, GitHubAcceleratorFailure.EMPTY_BODY, startedAtNanos, httpCode = code)
    val payload = readCapped(body, GITHUB_ACCELERATOR_ASSET_PROBE_BYTES)
    val bytes = payload.size.toLong()
    if (bytes <= 0L) {
        return failure(GitHubAcceleratorChannel.ASSET, phase, accelerator, GitHubAcceleratorFailure.EMPTY_BODY, startedAtNanos, httpCode = code)
    }
    if (bytes < GITHUB_ACCELERATOR_LIVENESS_MIN_BYTES) {
        // A short 206 is an incomplete range; a short 200 simply failed the liveness threshold.
        val reason = if (code == 206) {
            GitHubAcceleratorFailure.INCOMPLETE_RANGE
        } else {
            GitHubAcceleratorFailure.EMPTY_BODY
        }
        return failure(
            channel = GitHubAcceleratorChannel.ASSET,
            phase = phase,
            accelerator = accelerator,
            reason = reason,
            startedAtNanos = startedAtNanos,
            httpCode = code,
            bytes = bytes
        )
    }
    val elapsedMs = elapsedMillis(startedAtNanos)
    return GitHubAcceleratorProbeResult(
        accelerator = accelerator,
        channel = GitHubAcceleratorChannel.ASSET,
        ok = true,
        httpCode = code,
        elapsedMs = elapsedMs,
        ttfbMs = ttfbMillis(timed, startedAtNanos),
        bytes = bytes,
        speedBytesPerSecond = speed(bytes, elapsedMs),
        throughputBytesPerSecond = 0L,
        supportsRange = code == 206,
        phase = phase
    )
}

private fun readThroughputProbeResult(
    accelerator: GitHubAccelerator,
    response: Response,
    timed: TimedResponse,
    startedAtNanos: Long,
    sampleBytes: Long
): GitHubAcceleratorProbeResult {
    val code = response.code
    val phase = GitHubAcceleratorProbePhase.THROUGHPUT
    if (code != 200 && code != 206) {
        return failure(GitHubAcceleratorChannel.ASSET, phase, accelerator, GitHubAcceleratorFailure.HTTP_PREFIX + code, startedAtNanos, httpCode = code)
    }
    val body = response.body ?: return failure(GitHubAcceleratorChannel.ASSET, phase, accelerator, GitHubAcceleratorFailure.EMPTY_BODY, startedAtNanos, httpCode = code)
    val expected = expectedSampleBytes(code, response, sampleBytes)
    if (expected <= 0L) {
        return failure(
            channel = GitHubAcceleratorChannel.ASSET,
            phase = phase,
            accelerator = accelerator,
            reason = GitHubAcceleratorFailure.INCOMPLETE_RANGE,
            startedAtNanos = startedAtNanos,
            httpCode = code
        )
    }
    val payload = readCapped(body, expected)
    val bytes = payload.size.toLong()
    if (bytes != expected) {
        return failure(
            channel = GitHubAcceleratorChannel.ASSET,
            phase = phase,
            accelerator = accelerator,
            reason = GitHubAcceleratorFailure.INCOMPLETE_RANGE,
            startedAtNanos = startedAtNanos,
            httpCode = code,
            bytes = bytes
        )
    }
    val elapsedMs = elapsedMillis(startedAtNanos)
    val ttfbMs = ttfbMillis(timed, startedAtNanos)
    return GitHubAcceleratorProbeResult(
        accelerator = accelerator,
        channel = GitHubAcceleratorChannel.ASSET,
        ok = true,
        httpCode = code,
        elapsedMs = elapsedMs,
        ttfbMs = ttfbMs,
        bytes = bytes,
        speedBytesPerSecond = speed(bytes, elapsedMs),
        throughputBytesPerSecond = acceleratorThroughputBytesPerSecond(bytes, elapsedMs, ttfbMs),
        supportsRange = code == 206,
        phase = phase
    )
}

/**
 * How many bytes a valid phase-2 response must deliver:
 * - 206: the requested sample, or the whole file when `Content-Range` says it is smaller;
 * - 200 (Range ignored): the declared `Content-Length` when it is smaller than the sample, else
 *   the sample prefix (we stop reading at the sample boundary).
 * A malformed/missing `Content-Range` on a 206 yields 0, i.e. an `INCOMPLETE_RANGE` failure.
 */
private fun expectedSampleBytes(code: Int, response: Response, sampleBytes: Long): Long {
    if (code == 206) {
        val contentRange = response.header("Content-Range")
        val match = contentRange?.let(CONTENT_RANGE::matchEntire) ?: return 0L
        val total = match.groupValues[3].toLongOrNull() ?: return 0L
        if (total <= 0L) return 0L
        return minOf(sampleBytes, total)
    }
    val contentLength = response.header("Content-Length")?.toLongOrNull()
        ?: response.body?.contentLength()?.takeIf { it > 0L }
    return if (contentLength != null && contentLength in 1L until sampleBytes) {
        contentLength
    } else {
        sampleBytes
    }
}

private suspend fun awaitResponse(
    client: OkHttpClient,
    request: Request,
    startedAtNanos: Long
): TimedResponse = suspendCancellableCoroutine { continuation ->
    val call: Call = client.newCall(request)
    continuation.invokeOnCancellation { call.cancel() }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            // OkHttp calls onResponse when the response headers arrive, before the body is read:
            // this is exactly the TTFB boundary the throughput formula subtracts.
            val headersAtNanos = System.nanoTime()
            if (continuation.isActive) {
                continuation.resume(TimedResponse(response, headersAtNanos))
            } else {
                response.close()
            }
        }
    })
}

private fun failure(
    channel: GitHubAcceleratorChannel,
    phase: GitHubAcceleratorProbePhase,
    accelerator: GitHubAccelerator,
    reason: String,
    startedAtNanos: Long,
    httpCode: Int? = null,
    bytes: Long = 0L
): GitHubAcceleratorProbeResult = GitHubAcceleratorProbeResult(
    accelerator = accelerator,
    channel = channel,
    ok = false,
    httpCode = httpCode,
    elapsedMs = elapsedMillis(startedAtNanos),
    bytes = bytes,
    speedBytesPerSecond = 0L,
    throughputBytesPerSecond = 0L,
    supportsRange = false,
    phase = phase,
    failure = reason
)

private fun elapsedMillis(startedAtNanos: Long): Long =
    ((System.nanoTime() - startedAtNanos) / 1_000_000L).coerceAtLeast(1L)

private fun ttfbMillis(timed: TimedResponse, startedAtNanos: Long): Long =
    ((timed.headersAtNanos - startedAtNanos) / 1_000_000L).coerceAtLeast(1L)

private fun speed(bytes: Long, elapsedMs: Long): Long =
    if (bytes <= 0L || elapsedMs <= 0L) 0L else bytes * 1000L / elapsedMs

private fun readCapped(body: ResponseBody, limit: Long): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    body.byteStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (total < limit) {
            val read = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - total).toInt())
            if (read < 0) break
            output.write(buffer, 0, read)
            total += read
        }
    }
    return output.toByteArray()
}

/** Production client for measuring. Internal so the prober can use it as its default. */
internal fun defaultGitHubAcceleratorProbeClient(): OkHttpClient = OkHttpClient.Builder()
    .followRedirects(true)
    .followSslRedirects(true)
    // Probing must measure the line as it is, not mask a dead one with a transport retry.
    .retryOnConnectionFailure(false)
    .connectTimeout(GITHUB_ACCELERATOR_API_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .readTimeout(GITHUB_ACCELERATOR_PHASE2_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    // Phase 1 is bounded by its own withTimeout (8 s). Phase 2's 4 MB sample needs the larger
    // call ceiling: a slow-but-alive line must fail on its own deadline, not truncate the sample.
    .callTimeout(GITHUB_ACCELERATOR_PHASE2_TIMEOUT_MS + 1_000L, TimeUnit.MILLISECONDS)
    .build()
