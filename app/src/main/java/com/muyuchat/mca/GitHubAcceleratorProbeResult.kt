package com.muyuchat.mca

/**
 * Pure data model and deterministic ordering of one accelerator sweep (SP-UPDATE-ACCEL).
 *
 * A line is measured **per channel**: `API` (can it return the Release JSON?) and `ASSET` (can it
 * stream APK bytes at a useful rate?). The host facts prove the channels are independent, so a line
 * that is fastest for metadata is not assumed to be usable for the binary, and vice versa. The
 * measuring requests (timeouts, `Range`, 206/200 rules) live in `GitHubAcceleratorProbeHttp.kt`.
 *
 * Ranking is measured throughput: every accepted line is ordered by `bytes / elapsed`, fastest
 * first; ties fall back to elapsed time and then the stable host label so the result is
 * deterministic. When no line is accepted the caller gets a [GitHubAcceleratorSelection.NoCandidate]
 * carrying a concrete machine-reason summary instead of a silent null.
 *
 * This file owns only the data, the acceptance codes and the pure functions over measurements; it
 * performs no IO and reads no preferences. Cache encoding lives in
 * `GitHubAcceleratorProbeCacheCodec.kt`, storage in `GitHubAcceleratorProbeCache.kt`, and the sweep
 * orchestration in `GitHubAcceleratorProber.kt`.
 */

internal enum class GitHubAcceleratorChannel(val wireName: String, val timeoutMs: Long) {
    API("api", GITHUB_ACCELERATOR_API_TIMEOUT_MS),
    ASSET("asset", GITHUB_ACCELERATOR_ASSET_TIMEOUT_MS)
}

internal const val GITHUB_ACCELERATOR_PROBE_CACHE_PREFIX = "accelerator_probe_v1_"
internal const val GITHUB_ACCELERATOR_PROBE_CACHE_TTL_MS = 6L * 60L * 60L * 1000L
internal const val GITHUB_ACCELERATOR_API_TIMEOUT_MS = 6_000L
internal const val GITHUB_ACCELERATOR_ASSET_TIMEOUT_MS = 8_000L
internal const val GITHUB_ACCELERATOR_OVERALL_TIMEOUT_MS = 15_000L
internal const val GITHUB_ACCELERATOR_MAX_CONCURRENT = 4
internal const val GITHUB_ACCELERATOR_ASSET_PROBE_BYTES = 65_536L

/** The release check may retry an accelerated API line this many times (downgrade + re-measure). */
internal const val GITHUB_ACCELERATOR_API_PROBE_ATTEMPTS = 2

/** How many accelerated API lines one `apiEndpointOrder` result contains after the direct entry. */
internal const val GITHUB_ACCELERATOR_API_FALLBACK_LINES = 1

/** How many accelerated APK lines the download tries before the direct connection. */
internal const val GITHUB_ACCELERATOR_ASSET_PROBE_ATTEMPTS = 2

/** Machine failure codes; the UI never parses these, logs and tests do. */
internal object GitHubAcceleratorFailure {
    const val TIMEOUT = "timeout"
    const val IO = "io"
    const val NO_TAG_NAME = "no_tag_name"
    const val INCOMPLETE_RANGE = "incomplete_range"
    const val EMPTY_BODY = "empty_body"
    const val OVERALL_TIMEOUT = "overall_timeout"
    const val HTTP_PREFIX = "http_"
}

internal data class GitHubAcceleratorProbeResult(
    val accelerator: GitHubAccelerator,
    val channel: GitHubAcceleratorChannel,
    val ok: Boolean,
    val httpCode: Int? = null,
    val elapsedMs: Long = 0L,
    val bytes: Long = 0L,
    val speedBytesPerSecond: Long = 0L,
    val failure: String? = null
) {
    val label: String get() = accelerator.host
}

internal sealed interface GitHubAcceleratorSelection {
    data class Accelerated(val probe: GitHubAcceleratorProbeResult) : GitHubAcceleratorSelection

    /** No line answered; [reason] is concrete enough for a log line or a user-facing sentence. */
    data class NoCandidate(
        val reason: String,
        val results: List<GitHubAcceleratorProbeResult>
    ) : GitHubAcceleratorSelection
}

/** Fastest accepted line first; failed lines stay sorted by label for a deterministic report. */
internal fun rankAcceleratorProbes(
    results: List<GitHubAcceleratorProbeResult>
): List<GitHubAcceleratorProbeResult> = results.sortedWith { left, right ->
    when {
        left.ok != right.ok -> if (left.ok) -1 else 1
        left.ok -> {
            val speed = right.speedBytesPerSecond.compareTo(left.speedBytesPerSecond)
            if (speed != 0) speed else {
                val elapsed = left.elapsedMs.compareTo(right.elapsedMs)
                if (elapsed != 0) elapsed else left.label.compareTo(right.label)
            }
        }

        else -> left.label.compareTo(right.label)
    }
}

internal fun selectionOf(
    ranked: List<GitHubAcceleratorProbeResult>
): GitHubAcceleratorSelection =
    ranked.firstOrNull { it.ok }
        ?.let(GitHubAcceleratorSelection::Accelerated)
        ?: GitHubAcceleratorSelection.NoCandidate(acceleratorNoCandidateReason(ranked), ranked)

internal fun acceleratorNoCandidateReason(
    results: List<GitHubAcceleratorProbeResult>
): String {
    val measured = results.filter { it.failure != GitHubAcceleratorFailure.OVERALL_TIMEOUT }
    val skipped = results.size - measured.size
    if (measured.isEmpty()) return "全部 ${results.size} 条加速线路未能在总时限内测速。"
    val counts = measured
        .map { it.failure ?: "unknown" }
        .groupingBy { it }
        .eachCount()
        .entries
        .sortedBy { it.key }
        .joinToString(",") { "${it.key}x${it.value}" }
    val skippedSuffix = if (skipped > 0) "，另有 ${skipped} 条未测到" else ""
    return "全部 ${measured.size} 条加速线路不可用（$counts$skippedSuffix）。"
}

/** Direct first, then the fastest accepted API line(s); used by the release-check fallback. */
internal fun apiEndpointOrder(
    direct: String,
    ranked: List<GitHubAcceleratorProbeResult>,
    maxAccelerated: Int = GITHUB_ACCELERATOR_API_FALLBACK_LINES
): List<String> {
    val wrapped = ranked
        .filter { it.ok }
        .take(maxAccelerated.coerceAtLeast(0))
        .map { accelerate(direct, it.accelerator) }
        .filter { it != direct }
    return if (wrapped.isEmpty()) listOf(direct) else listOf(direct) + wrapped
}

/** Fastest accepted asset lines first, the direct URL last; used by the APK download fallback. */
internal fun assetDownloadUrlOrder(
    assetUrl: String,
    ranked: List<GitHubAcceleratorProbeResult>,
    maxAccelerated: Int = GITHUB_ACCELERATOR_ASSET_PROBE_ATTEMPTS
): List<String> {
    val direct = assetUrl.trim()
    val wrapped = ranked
        .filter { it.ok }
        .take(maxAccelerated.coerceAtLeast(0))
        .map { accelerate(direct, it.accelerator) }
        .filter { it != direct && it != assetUrl }
    return wrapped + direct
}
