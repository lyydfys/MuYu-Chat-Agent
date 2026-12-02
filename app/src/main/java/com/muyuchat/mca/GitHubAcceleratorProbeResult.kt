package com.muyuchat.mca

/**
 * Pure data model and deterministic ordering of one accelerator sweep (SP-UPDATE-ACCEL / SP-FAST-UPDATE).
 *
 * A line is measured **per channel**: `API` (can it return the Release JSON?) and `ASSET` (can it
 * stream APK bytes at a useful rate?). The host facts prove the channels are independent, so a line
 * that is fastest for metadata is not assumed to be usable for the binary, and vice versa. The
 * measuring requests (timeouts, `Range`, 206/200 rules) live in `GitHubAcceleratorProbeHttp.kt`.
 *
 * ## Two-phase asset measurement (SP-FAST-UPDATE)
 *
 * The old sweep measured every line with one 64 KB `Range` request and ranked `bytes / elapsed`.
 * That number is dominated by the cross-border connection + TLS + first-byte latency (700-1000 ms)
 * and under-reported a line's real bandwidth by 70-370x: it ranked "lowest latency", not "highest
 * bandwidth". The asset channel is therefore measured in two phases:
 *
 * 1. **Phase 1 / liveness** ([GitHubAcceleratorProbePhase.LIVENESS]): 19 x 64 KB requests. This
 *    only filters dead lines (accepted when bytes >= [GITHUB_ACCELERATOR_LIVENESS_MIN_BYTES] and
 *    status 200/206); its speed is kept as a diagnostic and never used as the ranking throughput.
 * 2. **Phase 2 / throughput** ([GitHubAcceleratorProbePhase.THROUGHPUT]): up to
 *    [GITHUB_ACCELERATOR_PHASE2_MAX_LINES] phase-1 survivors each pull 4 MB with
 *    `Range: bytes=0-4194303` (or the first 4 MB of a range-ignoring 200). TTFB is the OkHttp
 *    response-header arrival time; throughput is `bytes / (elapsedMs - ttfbMs)` with the
 *    denominator floored at 1 ms. `speedBytesPerSecond` keeps the old raw `bytes / elapsed` value
 *    for diagnostics.
 *
 * On a metered (non-Wi-Fi) connection phase 2 is reduced to 2 lines x 1 MB
 * ([throughputSamplePlan]) so a mobile sweep costs a few MB instead of ~25 MB.
 *
 * Ranking is **Range-capable lines first, then throughput descending, then TTFB ascending**, with elapsed and
 * finally the stable host label so the result is deterministic. When no line is accepted the caller
 * gets a [GitHubAcceleratorSelection.NoCandidate] carrying a concrete machine-reason summary instead of a silent null.
 *
 * This file owns only the data, the acceptance codes, the two-phase selection/merge helpers and the
 * pure functions over measurements; it performs no IO and reads no preferences. Cache encoding lives
 * in `GitHubAcceleratorProbeCacheCodec.kt`, storage in `GitHubAcceleratorProbeCache.kt`, and the sweep
 * orchestration in `GitHubAcceleratorProber.kt`.
 */

internal enum class GitHubAcceleratorChannel(val wireName: String, val timeoutMs: Long) {
    API("api", GITHUB_ACCELERATOR_API_TIMEOUT_MS),
    ASSET("asset", GITHUB_ACCELERATOR_ASSET_TIMEOUT_MS)
}

/** Which measurement produced one row; logged as `phase1` / `phase2` / `api`. */
internal enum class GitHubAcceleratorProbePhase(val wireName: String) {
    API("api"),
    LIVENESS("phase1"),
    THROUGHPUT("phase2")
}

/** Mobile (non-Wi-Fi) sweeps pay for every byte, so phase 2 shrinks; the plan is pure/testable. */
internal enum class UpdateNetworkCost(val wireName: String) {
    UNMETERED("unmetered"),
    METERED("metered")
}

internal const val GITHUB_ACCELERATOR_PROBE_CACHE_PREFIX = "accelerator_probe_v1_"
internal const val GITHUB_ACCELERATOR_PROBE_CACHE_TTL_MS = 6L * 60L * 60L * 1000L
internal const val GITHUB_ACCELERATOR_API_TIMEOUT_MS = 6_000L
internal const val GITHUB_ACCELERATOR_ASSET_TIMEOUT_MS = 8_000L
internal const val GITHUB_ACCELERATOR_OVERALL_TIMEOUT_MS = 15_000L
internal const val GITHUB_ACCELERATOR_MAX_CONCURRENT = 4
internal const val GITHUB_ACCELERATOR_ASSET_PROBE_BYTES = 65_536L

/** Phase 1 is a liveness filter, not a ranking: a line must deliver this much to survive. */
internal const val GITHUB_ACCELERATOR_LIVENESS_MIN_BYTES = 32L * 1024L

/** Phase 2 throughput sample: 4 MB per line, 6 lines on Wi-Fi/ethernet (~25 MB per 6 h sweep). */
internal const val GITHUB_ACCELERATOR_PHASE2_SAMPLE_BYTES = 4L * 1024L * 1024L
internal const val GITHUB_ACCELERATOR_PHASE2_MAX_LINES = 6

/** Metered (non-Wi-Fi) phase 2: 2 lines x 1 MB instead of 6 x 4 MB. */
internal const val GITHUB_ACCELERATOR_PHASE2_METERED_SAMPLE_BYTES = 1L * 1024L * 1024L
internal const val GITHUB_ACCELERATOR_PHASE2_METERED_MAX_LINES = 2

/** A 4 MB sample at >= 350 KB/s finishes inside this; slower lines are not useful for an 800 MB APK. */
internal const val GITHUB_ACCELERATOR_PHASE2_TIMEOUT_MS = 12_000L

/** The release check may retry an accelerated API line this many times (downgrade + re-measure). */
internal const val GITHUB_ACCELERATOR_API_PROBE_ATTEMPTS = 2

/** How many accelerated API lines one `apiEndpointOrder` result contains after the direct entry. */
internal const val GITHUB_ACCELERATOR_API_FALLBACK_LINES = 1

/** How many accelerated APK lines the single-line fallback tries before the direct connection. */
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

/**
 * One measured row. [phase] says which stage produced it:
 *
 * - [GitHubAcceleratorProbePhase.API]: metadata probe; [throughputBytesPerSecond] is the raw speed.
 * - [GitHubAcceleratorProbePhase.LIVENESS]: 64 KB phase 1; ok means "alive", throughput is 0 because
 *   this sample must never rank a line.
 * - [GitHubAcceleratorProbePhase.THROUGHPUT]: 4 MB phase 2; [throughputBytesPerSecond] excludes
 *   [ttfbMs] and is the only number ranking may use.
 *
 * [supportsRange] is true only when the server answered `206 Partial Content`. A line that ignores
 * `Range` (answers 200) can still be measured, but it cannot be a shard source for the parallel
 * downloader.
 */
internal data class GitHubAcceleratorProbeResult(
    val accelerator: GitHubAccelerator,
    val channel: GitHubAcceleratorChannel,
    val ok: Boolean,
    val httpCode: Int? = null,
    val elapsedMs: Long = 0L,
    /** Time from request start to the OkHttp response headers (DNS + connect + TLS + server). */
    val ttfbMs: Long = 0L,
    val bytes: Long = 0L,
    /** Raw `bytes / elapsed`; diagnostic only, it still contains the TTFB penalty. */
    val speedBytesPerSecond: Long = 0L,
    /** `bytes / max(1, elapsedMs - ttfbMs)`; the ranking number for phase 2. */
    val throughputBytesPerSecond: Long = 0L,
    val supportsRange: Boolean = false,
    val phase: GitHubAcceleratorProbePhase = GitHubAcceleratorProbePhase.API,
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

/** The phase-2 cost plan for one network class; metered connections get the smaller sample. */
internal data class GitHubAcceleratorThroughputPlan(
    val maxLines: Int,
    val sampleBytes: Long,
    val networkCost: UpdateNetworkCost
)

/**
 * The phase-2 throughput formula, pure so the TTFB subtraction and the divide-by-zero floor are
 * directly testable: `bytes / max(1, elapsedMs - ttfbMs)`. A sample whose headers arrive at (or
 * later than) the end still reports a positive number instead of crashing or dividing by 0.
 */
internal fun acceleratorThroughputBytesPerSecond(
    bytes: Long,
    elapsedMs: Long,
    ttfbMs: Long
): Long {
    if (bytes <= 0L) return 0L
    val transferMs = (elapsedMs - ttfbMs).coerceAtLeast(1L)
    return bytes * 1000L / transferMs
}

/** Production defaults; the sample sizes/lines are parameters so tests can shrink the plan. */
internal fun throughputSamplePlan(
    networkCost: UpdateNetworkCost,
    unmeteredMaxLines: Int = GITHUB_ACCELERATOR_PHASE2_MAX_LINES,
    unmeteredSampleBytes: Long = GITHUB_ACCELERATOR_PHASE2_SAMPLE_BYTES,
    meteredMaxLines: Int = GITHUB_ACCELERATOR_PHASE2_METERED_MAX_LINES,
    meteredSampleBytes: Long = GITHUB_ACCELERATOR_PHASE2_METERED_SAMPLE_BYTES
): GitHubAcceleratorThroughputPlan = when (networkCost) {
    UpdateNetworkCost.UNMETERED -> GitHubAcceleratorThroughputPlan(
        maxLines = unmeteredMaxLines.coerceAtLeast(0),
        sampleBytes = unmeteredSampleBytes.coerceAtLeast(1L),
        networkCost = networkCost
    )

    UpdateNetworkCost.METERED -> GitHubAcceleratorThroughputPlan(
        maxLines = meteredMaxLines.coerceAtLeast(0),
        sampleBytes = meteredSampleBytes.coerceAtLeast(1L),
        networkCost = networkCost
    )
}

/**
 * Ranks accepted lines by real throughput: Range-capable first, then throughput descending, TTFB
 * ascending, elapsed ascending and finally the stable label. Failed lines stay sorted by label
 * for a deterministic report.
 */
internal fun rankAcceleratorProbes(
    results: List<GitHubAcceleratorProbeResult>
): List<GitHubAcceleratorProbeResult> = results.sortedWith(Comparator { left, right ->
    when {
        left.ok != right.ok -> if (left.ok) -1 else 1
        left.ok -> {
            val range = right.supportsRange.compareTo(left.supportsRange)
            if (range != 0) {
                range
            } else {
                val throughput = right.throughputBytesPerSecond.compareTo(
                    left.throughputBytesPerSecond
                )
                if (throughput != 0) throughput else {
                    val ttfb = left.ttfbMs.compareTo(right.ttfbMs)
                    if (ttfb != 0) ttfb else {
                        val elapsed = left.elapsedMs.compareTo(right.elapsedMs)
                        if (elapsed != 0) elapsed else left.label.compareTo(right.label)
                    }
                }
            }
        }

        else -> left.label.compareTo(right.label)
    }
})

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

/** Fastest accepted asset lines first, the direct URL last; used by the single-line fallback. */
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

/**
 * Phase-2 shortlist: up to [maxLines] phase-1 survivors ordered by connection health (lowest TTFB
 * first), then by sample bytes and the stable label, truncated to bound cost.
 *
 * Phase 1 must not **rank** a line: `rankAcceleratorProbes` orders exclusively by phase-2
 * throughput / TTFB, and the phase-1 rows carry `throughputBytesPerSecond = 0`. But when more than
 * [maxLines] lines pass the liveness filter, some survivors still have to be chosen to pay the
 * 4 MB sample. The phase-1 TTFB is the only health signal available at that point (raw 64 KB speed
 * is latency-dominated and is exactly the metric this task removes), so the shortlist is ordered by
 * TTFB as a **cost-bounding heuristic**, never as a final ranking. Lines whose phase-1 sample was
 * below [GITHUB_ACCELERATOR_LIVENESS_MIN_BYTES] never reach phase 2.
 */
internal fun phase2Candidates(
    livenessResults: List<GitHubAcceleratorProbeResult>,
    maxLines: Int
): List<GitHubAcceleratorProbeResult> = livenessResults
    .filter { it.ok && it.bytes >= GITHUB_ACCELERATOR_LIVENESS_MIN_BYTES }
    .sortedWith(
        compareBy<GitHubAcceleratorProbeResult> { it.ttfbMs }
            .thenByDescending { it.bytes }
            .thenBy { it.label }
    )
    .take(maxLines.coerceAtLeast(0))

/**
 * Combines the two phases: a line that was measured in phase 2 reports its phase-2 row (including
 * a phase-2 failure, which must *not* be replaced by the phase-1 success); the remaining phase-1
 * rows keep `ok=true` with `throughputBytesPerSecond=0` so they stay usable as last-resort
 * download lines but rank below every real throughput measurement.
 */
internal fun mergeLivenessAndThroughput(
    livenessResults: List<GitHubAcceleratorProbeResult>,
    throughputResults: List<GitHubAcceleratorProbeResult>
): List<GitHubAcceleratorProbeResult> {
    if (throughputResults.isEmpty()) return livenessResults
    val measured = throughputResults.associateBy { it.label }
    return livenessResults.map { measured[it.label] ?: it }
}
