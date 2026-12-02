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
 * HTTP measurement implementation of the accelerator channels (SP-UPDATE-ACCEL).
 *
 * The measurement is a real request with a real deadline:
 * - `API`: GET `{line}{api.github.com/.../releases/latest}`, 6 s, accepted only when the body is
 *   HTTP 200 and parses with a non-blank `tag_name`.
 * - `ASSET`: GET `{line}{assetUrl}` with `Range: bytes=0-65535`, 8 s, accepted as HTTP 206 with the
 *   complete 64 KB or HTTP 200 (a line that ignores `Range`) counting the bytes it actually
 *   delivered.
 *
 * This file owns the request shape, the per-channel acceptance rules and the byte counting. The
 * data model and ordering are in `GitHubAcceleratorProbeResult.kt`; scheduling, the overall budget
 * and the cold-list policy are orchestrated by `GitHubAcceleratorProber.kt`.
 */

private const val GITHUB_ACCELERATOR_API_PROBE_BYTES = 65_536L

/** Measures one line on one channel; the caller owns the deadline and the concurrency budget. */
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
        .header("User-Agent", "MCA-App-Update")
        .apply {
            when (channel) {
                GitHubAcceleratorChannel.API -> header(
                    "Accept",
                    "application/vnd.github+json"
                )

                GitHubAcceleratorChannel.ASSET -> {
                    header("Range", "bytes=0-65535")
                    header("Accept", "application/octet-stream,*/*")
                    header("Accept-Encoding", "identity")
                }
            }
        }
        .get()
        .build()
    val startedAtNanos = System.nanoTime()
    return try {
        withTimeout(timeoutMs) {
            awaitResponse(client, request).use { response ->
                readProbeResult(channel, accelerator, response, startedAtNanos)
            }
        }
    } catch (timeout: TimeoutCancellationException) {
        failure(channel, accelerator, GitHubAcceleratorFailure.TIMEOUT, startedAtNanos)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        failure(channel, accelerator, GitHubAcceleratorFailure.IO, startedAtNanos)
    }
}

private fun readProbeResult(
    channel: GitHubAcceleratorChannel,
    accelerator: GitHubAccelerator,
    response: Response,
    startedAtNanos: Long
): GitHubAcceleratorProbeResult {
    val code = response.code
    val accepted = when (channel) {
        GitHubAcceleratorChannel.API -> code == 200
        GitHubAcceleratorChannel.ASSET -> code == 200 || code == 206
    }
    if (!accepted) {
        return failure(
            channel = channel,
            accelerator = accelerator,
            reason = GitHubAcceleratorFailure.HTTP_PREFIX + code,
            startedAtNanos = startedAtNanos,
            httpCode = code
        )
    }
    val body = response.body ?: return failure(
        channel = channel,
        accelerator = accelerator,
        reason = GitHubAcceleratorFailure.EMPTY_BODY,
        startedAtNanos = startedAtNanos,
        httpCode = code
    )
    val limit = when (channel) {
        GitHubAcceleratorChannel.API -> GITHUB_ACCELERATOR_API_PROBE_BYTES
        GitHubAcceleratorChannel.ASSET -> GITHUB_ACCELERATOR_ASSET_PROBE_BYTES
    }
    val payload = readCapped(body, limit)
    val bytes = payload.size.toLong()
    if (bytes <= 0L) {
        return failure(
            channel = channel,
            accelerator = accelerator,
            reason = GitHubAcceleratorFailure.EMPTY_BODY,
            startedAtNanos = startedAtNanos,
            httpCode = code
        )
    }
    if (channel == GitHubAcceleratorChannel.API) {
        val hasTag = runCatching {
            JSONObject(String(payload, Charsets.UTF_8)).optString("tag_name").isNotBlank()
        }.getOrDefault(false)
        if (!hasTag) {
            return failure(
                channel = channel,
                accelerator = accelerator,
                reason = GitHubAcceleratorFailure.NO_TAG_NAME,
                startedAtNanos = startedAtNanos,
                httpCode = code,
                bytes = bytes
            )
        }
    } else if (code == 206 && bytes != GITHUB_ACCELERATOR_ASSET_PROBE_BYTES) {
        return failure(
            channel = channel,
            accelerator = accelerator,
            reason = GitHubAcceleratorFailure.INCOMPLETE_RANGE,
            startedAtNanos = startedAtNanos,
            httpCode = code,
            bytes = bytes
        )
    }
    val elapsedMs = elapsedMillis(startedAtNanos)
    return GitHubAcceleratorProbeResult(
        accelerator = accelerator,
        channel = channel,
        ok = true,
        httpCode = code,
        elapsedMs = elapsedMs,
        bytes = bytes,
        speedBytesPerSecond = speed(bytes, elapsedMs)
    )
}

private suspend fun awaitResponse(client: OkHttpClient, request: Request): Response =
    suspendCancellableCoroutine { continuation ->
        val call: Call = client.newCall(request)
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

private fun failure(
    channel: GitHubAcceleratorChannel,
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
    failure = reason
)

private fun elapsedMillis(startedAtNanos: Long): Long =
    ((System.nanoTime() - startedAtNanos) / 1_000_000L).coerceAtLeast(1L)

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
    .readTimeout(GITHUB_ACCELERATOR_ASSET_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .callTimeout(GITHUB_ACCELERATOR_ASSET_TIMEOUT_MS + 1_000L, TimeUnit.MILLISECONDS)
    .build()
