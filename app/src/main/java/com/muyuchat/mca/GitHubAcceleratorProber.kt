package com.muyuchat.mca

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import org.json.JSONObject

/**
 * Orchestration of the accelerator probe (SP-UPDATE-ACCEL).
 *
 * The measurement is a real request with a real deadline; the request shape and per-channel
 * acceptance rules live in `GitHubAcceleratorProbeHttp.kt`, the measured data and deterministic
 * ordering in `GitHubAcceleratorProbeResult.kt`. This file owns the lifecycle around them: the
 * hot/cold plan, the concurrency gate, cache read/write and the automatic deep scan.
 *
 * ## Model
 *
 * A line is measured **per channel**: `API` (can it return the Release JSON?) and `ASSET` (can it
 * stream APK bytes at a useful rate?). The host facts prove the channels are independent, so a line
 * that is fastest for metadata is not assumed to be usable for the binary, and vice versa.
 *
 * ## Two-phase asset measurement (SP-FAST-UPDATE)
 *
 * A 64 KB sample is dominated by cross-border connection/TLS/first-byte latency (~700-1000 ms),
 * so `bytes / elapsed` under-reported real bandwidth by 70-370x and ranked the lowest-latency line
 * instead of the highest-bandwidth one. The asset channel is now measured in two phases:
 *
 * 1. **Phase 1** -- 19 lines x 64 KB. Only a liveness filter: status 200/206 and at least
 *    [GITHUB_ACCELERATOR_LIVENESS_MIN_BYTES]. Its speed is diagnostic and never ranks.
 * 2. **Phase 2** -- up to 6 phase-1 survivors each pull [GITHUB_ACCELERATOR_PHASE2_SAMPLE_BYTES]
 *    (4 MB). Throughput excludes the measured TTFB and is the only ranking input. On a metered
 *    (non-Wi-Fi) connection [throughputSamplePlan] shrinks this to 2 lines x 1 MB, so one mobile
 *    sweep costs a few MB instead of ~25 MB.
 *
 * ## Cache
 *
 * Results live in the existing update preferences file (`mca_app_updates_v1`) under
 * `accelerator_probe_v1_*` keys with a 6 hour TTL. A cache hit is used without any network; a cache
 * with only failed lines is not trusted and re-measured. An asset measurement also records the asset
 * URL it measured, so a new release invalidates the old numbers instead of ranking a stale file.
 *
 * ## Runtime failure
 *
 * [markRuntimeFailure] immediately excludes the failed line, adds one to its persisted consecutive
 * failure streak and arms a re-measure for the next selection, which is what "降级并重测" means in
 * practice: the next call ranks again from fresh measurements, with the failed line still excluded
 * for this process.
 *
 * ## Cold list (SP-UPDATE-COLD)
 *
 * Failure streaks live in `mca_app_updates_v1` under `accelerator_failure_v1` (the pure policy and
 * codec are in `GitHubAcceleratorColdList.kt`). A line with
 * [GITHUB_ACCELERATOR_COLD_STREAK_THRESHOLD] consecutive failures becomes **cold** for
 * [GITHUB_ACCELERATOR_COLD_COOLDOWN_MS]; a QUICK sweep skips it, and an expired cooldown puts it
 * back into the hot pool for one trial. [markRuntimeSuccess] and any accepted probe clear the
 * record immediately. An explicit [GitHubAcceleratorProbeMode.DEEP] sweep always measures all 19
 * lines, and a QUICK sweep whose hot pool completely failed automatically falls back to exactly
 * one DEEP sweep (bounded by [deepTimeoutMs]) so a recovered cold line is never unreachable.
 *
 * ## Bounded cost
 *
 * At most [maxConcurrent] probes run at once and the whole sweep is bounded by
 * [overallTimeoutMs] (15 s in production). Probes that never got a turn report a
 * `overall_timeout` failure so the caller can tell "measured and failed" from "not reached".
 *
 * Logging receives only label / status code / elapsed / speed / failure code. URLs (which can carry
 * per-user signed query parameters on the artifact CDN) and response bodies are never logged.
 */
internal class GitHubAcceleratorProber(
    private val client: OkHttpClient = defaultGitHubAcceleratorProbeClient(),
    private val cache: GitHubAcceleratorProbeCache = NoOpGitHubAcceleratorProbeCache,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxConcurrent: Int = GITHUB_ACCELERATOR_MAX_CONCURRENT,
    private val overallTimeoutMs: Long = GITHUB_ACCELERATOR_OVERALL_TIMEOUT_MS,
    private val apiTimeoutMs: Long = GITHUB_ACCELERATOR_API_TIMEOUT_MS,
    private val assetTimeoutMs: Long = GITHUB_ACCELERATOR_ASSET_TIMEOUT_MS,
    /** Budget ceiling of an explicit DEEP sweep; production uses 20 s, tests may shrink it. */
    private val deepTimeoutMs: Long = GITHUB_ACCELERATOR_DEEP_TIMEOUT_MS,
    /** Phase-2 per-line deadline; a constructor parameter so tests can shrink a 4 MB sample wait. */
    private val phase2TimeoutMs: Long = GITHUB_ACCELERATOR_PHASE2_TIMEOUT_MS,
    /**
     * Network class of the current connection. Production injects a ConnectivityManager check
     * (`UpdateNetworkCostProvider.kt`); the JVM default is unmetered so unit tests never touch
     * Android APIs, and tests can inject METERED to assert the 2x1 MB downgrade.
     */
    private val networkCost: () -> UpdateNetworkCost = { UpdateNetworkCost.UNMETERED },
    /** Pure phase-2 sample plan for the current network class; injectable for cost assertions. */
    private val phase2Plan: (UpdateNetworkCost) -> GitHubAcceleratorThroughputPlan = { cost ->
        throughputSamplePlan(cost)
    },
    /** Consecutive failures that make a line cold; a constructor parameter so tests can lower it. */
    private val coldStreakThreshold: Int = GITHUB_ACCELERATOR_COLD_STREAK_THRESHOLD,
    /** Cold-line cooldown; a constructor parameter so tests can expire it deterministically. */
    private val coldCooldownMs: Long = GITHUB_ACCELERATOR_COLD_COOLDOWN_MS,
    private val log: (String) -> Unit = {}
) {
    private val runtimeLock = Any()
    private val runtimeFailures = LinkedHashSet<String>()

    /** Arms one re-measure after a line fails during real traffic; cleared by the next sweep. */
    @Volatile
    private var pendingRecheck = false

    /** Hot/cold split for [mode] at [now]; the pure policy lives in `GitHubAcceleratorColdList.kt`. */
    fun plan(
        mode: GitHubAcceleratorProbeMode = GitHubAcceleratorProbeMode.QUICK,
        now: Long = clock()
    ): GitHubAcceleratorPoolSelection = selectGitHubAcceleratorPool(
        all = GITHUB_ACCELERATORS,
        failureRecords = loadFailureRecords(),
        nowMs = now,
        mode = mode,
        threshold = coldStreakThreshold,
        cooldownMs = coldCooldownMs
    )

    /** Hot pool at [now] (includes cold lines whose cooldown expired for their one trial). */
    fun warmSet(now: Long = clock()): List<GitHubAccelerator> = plan(mode = GitHubAcceleratorProbeMode.QUICK, now = now).warm

    /** Currently cold lines; QUICK sweeps skip exactly this set. */
    fun coldSet(now: Long = clock()): List<GitHubAccelerator> = plan(mode = GitHubAcceleratorProbeMode.QUICK, now = now).cold

    /**
     * Measures one channel with the cold-list policy.
     *
     * QUICK requests only [GitHubAcceleratorPoolSelection.probeLines] (the hot pool). When every
     * hot line failed and at least one cold line exists, the sweep runs exactly one DEEP follow-up
     * bounded by [deepTimeoutMs] -- this is the "all hot lines are dead but the cold ones recovered"
     * escape hatch, and never recurses. DEEP itself always requests all catalog lines.
     */
    suspend fun probe(
        mode: GitHubAcceleratorProbeMode,
        channel: GitHubAcceleratorChannel = GitHubAcceleratorChannel.API,
        targetUrl: String = GITHUB_RELEASE_API_URL,
        assetUrl: String? = null
    ): List<GitHubAcceleratorProbeResult> =
        measurePolicy(channel, targetUrl, assetUrl, mode, allowDeepFallback = true)

    /** Measures the API channel unconditionally (debug evidence / explicit full sweeps). */
    suspend fun probeApi(): List<GitHubAcceleratorProbeResult> =
        measureUnconditional(GitHubAcceleratorChannel.API, GITHUB_RELEASE_API_URL, assetUrl = null)

    /** Measures the asset channel unconditionally for one concrete asset URL. */
    suspend fun probeAsset(assetUrl: String): List<GitHubAcceleratorProbeResult> =
        measureUnconditional(GitHubAcceleratorChannel.ASSET, assetUrl, assetUrl = assetUrl)

    /** Cache-first API ranking. Only a cache that contains at least one accepted hot line is trusted. */
    suspend fun rankedApi(
        forceRefresh: Boolean = false,
        mode: GitHubAcceleratorProbeMode = GitHubAcceleratorProbeMode.QUICK
    ): List<GitHubAcceleratorProbeResult> {
        if (!shouldProbe(forceRefresh)) {
            cachedWarm(GitHubAcceleratorChannel.API, assetUrl = null)
                ?.takeIf { results -> results.any { it.ok } }
                ?.let { return rankAcceleratorProbes(excludeRuntimeFailures(it)) }
        }
        return measurePolicy(
            GitHubAcceleratorChannel.API, GITHUB_RELEASE_API_URL, null,
            mode, allowDeepFallback = true
        )
    }

    /** Cache-first asset ranking for one concrete asset URL. */
    suspend fun rankedAsset(
        assetUrl: String,
        forceRefresh: Boolean = false,
        mode: GitHubAcceleratorProbeMode = GitHubAcceleratorProbeMode.QUICK
    ): List<GitHubAcceleratorProbeResult> {
        if (!shouldProbe(forceRefresh)) {
            cachedWarm(GitHubAcceleratorChannel.ASSET, assetUrl = assetUrl)
                ?.takeIf { results -> results.any { it.ok } }
                ?.let { return rankAcceleratorProbes(excludeRuntimeFailures(it)) }
        }
        return measurePolicy(
            GitHubAcceleratorChannel.ASSET, assetUrl, assetUrl, mode, allowDeepFallback = true
        )
    }

    /**
     * Non-network view of the last asset sweep for [assetUrl]. Used for display and for the
     * checksum sidecar; an expired/missing cache yields an empty list, never a fabricated line.
     * Cold lines are omitted: they are not candidates for the normal flow.
     */
    fun cachedAssetRanking(assetUrl: String): List<GitHubAcceleratorProbeResult> =
        cachedWarm(GitHubAcceleratorChannel.ASSET, assetUrl = assetUrl)
            ?.let { results -> rankAcceleratorProbes(excludeRuntimeFailures(results)) }
            .orEmpty()

    suspend fun selectApi(
        forceRefresh: Boolean = false,
        mode: GitHubAcceleratorProbeMode = GitHubAcceleratorProbeMode.QUICK
    ): GitHubAcceleratorSelection =
        selectionOf(rankedApi(forceRefresh, mode))

    suspend fun selectAsset(
        assetUrl: String,
        forceRefresh: Boolean = false,
        mode: GitHubAcceleratorProbeMode = GitHubAcceleratorProbeMode.QUICK
    ): GitHubAcceleratorSelection = selectionOf(rankedAsset(assetUrl, forceRefresh, mode))


    /**
     * Records that this line just failed in real traffic. The line stays excluded for this process
     * and the next selection re-measures instead of trusting the numbers captured before the failure.
     * SP-UPDATE-COLD: the persisted streak also advances, so a line that keeps failing becomes cold.
     */
    fun markRuntimeFailure(probe: GitHubAcceleratorProbeResult) {
        markRuntimeFailure(probe.channel, probe.accelerator)
    }

    fun markRuntimeFailure(channel: GitHubAcceleratorChannel, accelerator: GitHubAccelerator) {
        synchronized(runtimeLock) {
            runtimeFailures += runtimeKey(channel, accelerator.host)
            pendingRecheck = true
        }
        dropCacheEntry(channel, accelerator.host)
        val now = clock()
        val updated = recordGitHubAcceleratorFailure(loadFailureRecords(), accelerator.host, now)
        persistFailureRecords(updated)
        val record = updated.of(accelerator.host)
        val cold = isGitHubAcceleratorCold(record, now, coldStreakThreshold, coldCooldownMs)
        log(
            "MCA-ACCEL-FAIL channel=${channel.wireName} label=${accelerator.host} source=runtime " +
                "streak=${record?.streak ?: 0} cold=$cold"
        )
        if (cold) {
            log("MCA-ACCEL-COLD label=${accelerator.host} action=cold 连续失败达阈值")
        }
    }

    /**
     * Records that the line just served real traffic: "成功一次即清零" -- the failure record is
     * removed, so the line is hot again immediately even if it was about to go cold.
     */
    fun markRuntimeSuccess(probe: GitHubAcceleratorProbeResult) {
        markRuntimeSuccess(probe.channel, probe.accelerator)
    }

    fun markRuntimeSuccess(channel: GitHubAcceleratorChannel, accelerator: GitHubAccelerator) {
        val records = loadFailureRecords()
        val previous = records.of(accelerator.host) ?: return
        persistFailureRecords(recordGitHubAcceleratorSuccess(records, accelerator.host))
        log(
            "MCA-ACCEL-OK channel=${channel.wireName} label=${accelerator.host} source=runtime " +
                "action=clear_streak 成功清零 previousStreak=${previous.streak}"
        )
    }

    private fun shouldProbe(forceRefresh: Boolean): Boolean = forceRefresh || pendingRecheck

    private fun budgetFor(mode: GitHubAcceleratorProbeMode): Long = when (mode) {
        GitHubAcceleratorProbeMode.QUICK -> overallTimeoutMs
        // DEEP may use its own larger ceiling; the debug harness passes a bigger value for both.
        GitHubAcceleratorProbeMode.DEEP -> maxOf(overallTimeoutMs, deepTimeoutMs).coerceAtLeast(0L)
    }

    private suspend fun measurePolicy(
        channel: GitHubAcceleratorChannel,
        targetUrl: String,
        assetUrl: String?,
        mode: GitHubAcceleratorProbeMode,
        allowDeepFallback: Boolean
    ): List<GitHubAcceleratorProbeResult> {
        val plan = plan(mode, clock())
        logPlan(plan)
        val first = measurePlanned(channel, targetUrl, plan.probeLines, budgetFor(mode))
        val hotAnswered = excludeRuntimeFailures(first).any { it.ok }
        val final = if (allowDeepFallback &&
            mode == GitHubAcceleratorProbeMode.QUICK &&
            !hotAnswered &&
            plan.cold.isNotEmpty()
        ) {
            // Escape hatch: every hot line failed and cold lines exist. Exactly one DEEP sweep --
            // it is issued here, not recursively from measurePolicy, so the "once" is structural.
            log("MCA-ACCEL-DEEP reason=hot_all_failed cold=${plan.cold.size} 自动深度扫描")
            val deepPlan = plan(GitHubAcceleratorProbeMode.DEEP, clock())
            logPlan(deepPlan)
            measurePlanned(
                channel,
                targetUrl,
                deepPlan.probeLines,
                budgetFor(GitHubAcceleratorProbeMode.DEEP)
            )
        } else {
            first
        }
        recordSweepOutcomes(final, channel)
        writeCache(channel, assetUrl, final)
        return rankAcceleratorProbes(excludeRuntimeFailures(final))
    }

    /**
     * Runs the channel-appropriate measurement for one planned line set.
     *
     * `API` remains one 64 KB request per line. `ASSET` is the two-phase sweep: phase 1 liveness for
     * every planned line, then phase 2 throughput for the capped shortlist. Phase 1's budget is the
     * sweep budget (15 s QUICK); phase 2 is bounded structurally by [phase2TimeoutMs] and the plan's
     * line cap, so it cannot park the update flow on 19 x 4 MB samples.
     */
    private suspend fun measurePlanned(
        channel: GitHubAcceleratorChannel,
        targetUrl: String,
        lines: List<GitHubAccelerator>,
        budgetMs: Long
    ): List<GitHubAcceleratorProbeResult> = when (channel) {
        GitHubAcceleratorChannel.API -> sweep(channel, targetUrl, lines, budgetMs)
        GitHubAcceleratorChannel.ASSET -> measureAssetThroughput(targetUrl, lines, budgetMs)
    }

    /**
     * Two-phase asset sweep. The returned list always contains one row per phase-1 line; phase-2
     * rows replace their phase-1 row, and phase-1-only survivors keep `ok=true` with throughput 0
     * (usable as last-resort download lines, never ranked above a measured line).
     */
    private suspend fun measureAssetThroughput(
        targetUrl: String,
        lines: List<GitHubAccelerator>,
        budgetMs: Long
    ): List<GitHubAcceleratorProbeResult> {
        val liveness = sweep(GitHubAcceleratorChannel.ASSET, targetUrl, lines, budgetMs)
        val plan = phase2Plan(networkCost())
        val shortlist = phase2Candidates(liveness, plan.maxLines)
        if (shortlist.isEmpty()) {
            log(
                "MCA-ACCEL-PHASE2 phase=phase2 lines=0 reason=no_liveness_survivor " +
                    "network=${plan.networkCost.wireName}"
            )
            return liveness
        }
        log(
            "MCA-ACCEL-PHASE2 phase=phase2 lines=${shortlist.size} " +
                "network=${plan.networkCost.wireName} sampleBytes=${plan.sampleBytes} " +
                "selected=${shortlist.joinToString(",") { it.label }}"
        )
        // Sequential on purpose: six concurrent 4 MB samples would share one radio and each would
        // measure a fraction of the line's real bandwidth, which is exactly the ranking bug this
        // task removes. The sample plan bounds the cost; phase2TimeoutMs bounds one line.
        val throughput = shortlist.map { candidate ->
            val result = probeGitHubAcceleratorThroughput(
                client = client,
                accelerator = candidate.accelerator,
                targetUrl = targetUrl,
                sampleBytes = plan.sampleBytes,
                timeoutMs = phase2TimeoutMs
            )
            logProbe(result)
            result
        }
        return mergeLivenessAndThroughput(liveness, throughput)
    }

    /** Debug/full measurement: every catalog line, no cold-list filtering. */
    private suspend fun measureUnconditional(
        channel: GitHubAcceleratorChannel,
        targetUrl: String,
        assetUrl: String?
    ): List<GitHubAcceleratorProbeResult> {
        val results = measurePlanned(channel, targetUrl, GITHUB_ACCELERATORS, overallTimeoutMs)
        recordSweepOutcomes(results, channel)
        writeCache(channel, assetUrl, results)
        return rankAcceleratorProbes(excludeRuntimeFailures(results))
    }

    private suspend fun sweep(
        channel: GitHubAcceleratorChannel,
        targetUrl: String,
        lines: List<GitHubAccelerator>,
        budgetMs: Long
    ): List<GitHubAcceleratorProbeResult> {
        val startedAtMs = clock()
        val deadline = if (budgetMs > 0L) startedAtMs + budgetMs else Long.MAX_VALUE
        val semaphore = Semaphore(maxConcurrent.coerceAtLeast(1))
        val results = coroutineScope {
            lines.map { accelerator ->
                async {
                    semaphore.withPermit {
                        val remaining = if (deadline == Long.MAX_VALUE) {
                            channelTimeout(channel)
                        } else {
                            (deadline - clock()).coerceAtLeast(0L)
                        }
                        val result =
                            if (remaining <= 0L) {
                                skipped(channel, accelerator)
                            } else {
                                measuredLine(channel, targetUrl, accelerator, remaining)
                            }
                        logProbe(result)
                        result
                    }
                }
            }.awaitAll()
        }
        pendingRecheck = false
        return results
    }

    /** Emits the cold-list explanation once per sweep: skip / revive / plan, never silently. */
    private fun logPlan(plan: GitHubAcceleratorPoolSelection) {
        logGitHubAcceleratorPoolSelection(plan, loadFailureRecords(), clock(), log)
    }

    /** One read-modify-write per sweep: every measured failure advances exactly one line's streak. */
    private fun recordSweepOutcomes(
        results: List<GitHubAcceleratorProbeResult>,
        channel: GitHubAcceleratorChannel
    ) {
        val records = loadFailureRecords()
        val updated = applyGitHubAcceleratorProbeOutcomes(
            records = records,
            channelName = channel.wireName,
            results = results,
            nowMs = clock(),
            threshold = coldStreakThreshold,
            cooldownMs = coldCooldownMs,
            log = log
        )
        if (updated != records) persistFailureRecords(updated)
    }

    private fun skipped(
        channel: GitHubAcceleratorChannel,
        accelerator: GitHubAccelerator
    ): GitHubAcceleratorProbeResult = GitHubAcceleratorProbeResult(
        accelerator = accelerator,
        channel = channel,
        ok = false,
        failure = GitHubAcceleratorFailure.OVERALL_TIMEOUT
    )

    private fun channelTimeout(channel: GitHubAcceleratorChannel): Long = when (channel) {
        GitHubAcceleratorChannel.API -> apiTimeoutMs
        GitHubAcceleratorChannel.ASSET -> assetTimeoutMs
    }

    private fun excludeRuntimeFailures(
        results: List<GitHubAcceleratorProbeResult>
    ): List<GitHubAcceleratorProbeResult> = synchronized(runtimeLock) {
        results.filterNot { result ->
            runtimeFailures.contains(runtimeKey(result.channel, result.label))
        }
    }

    private fun cached(
        channel: GitHubAcceleratorChannel,
        assetUrl: String?
    ): List<GitHubAcceleratorProbeResult>? {
        val raw = cache.read(cacheKey(channel)) ?: return null
        return decodeProbeCache(raw, channel, assetUrl, clock())
    }

    /** Cache hit minus cold lines: a cached number must not resurrect a cold line for the flow. */
    private fun cachedWarm(
        channel: GitHubAcceleratorChannel,
        assetUrl: String?
    ): List<GitHubAcceleratorProbeResult>? {
        val results = cached(channel, assetUrl) ?: return null
        val now = clock()
        val records = loadFailureRecords()
        return results.filterNot { result ->
            isGitHubAcceleratorCold(
                records.of(result.label), now, coldStreakThreshold, coldCooldownMs
            )
        }
    }

    private fun loadFailureRecords(): GitHubAcceleratorFailureRecords =
        decodeGitHubAcceleratorFailureRecords(cache.read(GITHUB_ACCELERATOR_FAILURE_RECORDS_KEY))

    private fun persistFailureRecords(records: GitHubAcceleratorFailureRecords) {
        runCatching {
            cache.write(
                GITHUB_ACCELERATOR_FAILURE_RECORDS_KEY,
                encodeGitHubAcceleratorFailureRecords(records)
            )
        }
    }

    private fun writeCache(
        channel: GitHubAcceleratorChannel,
        assetUrl: String?,
        results: List<GitHubAcceleratorProbeResult>
    ) {
        runCatching {
            cache.write(cacheKey(channel), encodeProbeCache(channel, assetUrl, results, clock()))
        }
    }

    private fun dropCacheEntry(channel: GitHubAcceleratorChannel, host: String) {
        runCatching {
            val raw = cache.read(cacheKey(channel)) ?: return
            val root = JSONObject(raw)
            root.optJSONObject("entries")?.remove(host)
            cache.write(cacheKey(channel), root.toString())
        }
    }

    private fun cacheKey(channel: GitHubAcceleratorChannel): String =
        GITHUB_ACCELERATOR_PROBE_CACHE_PREFIX + channel.wireName

    private fun runtimeKey(channel: GitHubAcceleratorChannel, host: String): String =
        channel.wireName + "|" + host

    private fun logProbe(result: GitHubAcceleratorProbeResult) {
        log(
            "MCA-ACCEL-PROBE phase=${result.phase.wireName} channel=${result.channel.wireName} " +
                "label=${result.label} code=${result.httpCode ?: 0} ok=${result.ok} " +
                "elapsedMs=${result.elapsedMs} ttfbMs=${result.ttfbMs} bytes=${result.bytes} " +
                "speedBps=${result.speedBytesPerSecond} throughputBps=${result.throughputBytesPerSecond} " +
                "range=${result.supportsRange} failure=${result.failure ?: "-"}"
        )
    }

    /** One measured request per channel: the metadata probe or the phase-1 liveness sample. */
    private suspend fun measuredLine(
        channel: GitHubAcceleratorChannel,
        targetUrl: String,
        accelerator: GitHubAccelerator,
        timeoutMs: Long
    ): GitHubAcceleratorProbeResult = when (channel) {
        GitHubAcceleratorChannel.API -> probeGitHubAcceleratorChannel(
            client = client,
            channel = channel,
            targetUrl = targetUrl,
            accelerator = accelerator,
            timeoutMs = minOf(channelTimeout(channel), timeoutMs)
        )

        GitHubAcceleratorChannel.ASSET -> probeGitHubAcceleratorLiveness(
            client = client,
            accelerator = accelerator,
            targetUrl = targetUrl,
            timeoutMs = minOf(channelTimeout(channel), timeoutMs)
        )
    }
}
