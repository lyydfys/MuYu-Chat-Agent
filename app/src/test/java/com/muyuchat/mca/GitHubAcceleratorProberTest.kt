package com.muyuchat.mca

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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
/**
 * Behaviour of the runtime prober: acceptance rules per channel, measured-speed ranking, bounded
 * concurrency, the 6 h cache, runtime downgrade + re-measure and the explicit all-failed reason.
 *
 * A fake OkHttp interceptor stands in for the network: the existing app tests use the same
 * technique (see GitHubReleaseUpdateTest / AppUpdateParallelDownloaderTest), so no new test
 * dependency is introduced.
 */
class GitHubAcceleratorProberTest {

    private val assetUrl =
        "https://github.com/lyydfys/MuYu-Chat-Agent/releases/download/v0.4.3/MCA-v0.4.3-arm64-v8a.apk"
    private val releaseJson = """{"tag_name":"v0.4.3","name":"MCA 0.4.3","assets":[]}"""

    @Test
    fun `api probe accepts tag_name and reports 403 and missing tag as failures`() = runBlocking {
        val server = FakeServer { request ->
            when (request.url.host) {
                "git.yylx.win" -> response(request, 200, releaseJson)
                "ghproxy.icu" -> response(request, 403, "forbidden")
                else -> response(request, 200, """{"name":"untagged"}""")
            }
        }
        val prober = GitHubAcceleratorProber(client = server.client())

        val results = prober.probeApi()

        assertEquals(GITHUB_ACCELERATORS.size, results.size)
        val accepted = results.single { it.accelerator.host == "git.yylx.win" }
        assertTrue(accepted.ok)
        assertEquals(200, accepted.httpCode)
        assertTrue(accepted.bytes > 0L)
        assertTrue(accepted.speedBytesPerSecond > 0L)

        val forbidden = results.single { it.accelerator.host == "ghproxy.icu" }
        assertFalse(forbidden.ok)
        assertEquals("http_403", forbidden.failure)

        val untagged = results.single { it.accelerator.host == "tvv.tw" }
        assertFalse(untagged.ok)
        assertEquals(GitHubAcceleratorFailure.NO_TAG_NAME, untagged.failure)

        assertEquals("git.yylx.win", rankAcceleratorProbes(results).first().label)
        val selection = prober.selectApi(forceRefresh = true)
        assertTrue(selection is GitHubAcceleratorSelection.Accelerated)
        assertEquals(
            "git.yylx.win",
            (selection as GitHubAcceleratorSelection.Accelerated).probe.label
        )
    }

    @Test
    fun `asset probe accepts complete 206 and counts bytes of range-ignoring 200`() = runBlocking {
        val payload = ByteArray(GITHUB_ACCELERATOR_ASSET_PROBE_BYTES.toInt()) { 7 }
        val server = FakeServer { request ->
            when (request.url.host) {
                // Complete partial content, no artificial delay: the fastest measured line.
                "cdn.akaere.online" -> response(request, 206, payload)
                // Range ignored, whole body arrives as 200; the probe counts the first 64 KB.
                "gh.chjina.com" -> {
                    Thread.sleep(80)
                    response(request, 200, payload)
                }
                // A short 206 body is an incomplete range and must not rank.
                "g.blfrp.cn" -> response(request, 206, ByteArray(1024) { 1 })
                else -> response(request, 403, "nope")
            }
        }
        val prober = GitHubAcceleratorProber(client = server.client())

        val results = prober.probeAsset(assetUrl)

        val partial = results.single { it.accelerator.host == "cdn.akaere.online" }
        assertTrue(partial.ok)
        assertEquals(206, partial.httpCode)
        assertEquals(GITHUB_ACCELERATOR_ASSET_PROBE_BYTES, partial.bytes)

        val ignoredRange = results.single { it.accelerator.host == "gh.chjina.com" }
        assertTrue(ignoredRange.ok)
        assertEquals(200, ignoredRange.httpCode)
        assertEquals(GITHUB_ACCELERATOR_ASSET_PROBE_BYTES, ignoredRange.bytes)

        val short = results.single { it.accelerator.host == "g.blfrp.cn" }
        assertFalse(short.ok)
        assertEquals(GitHubAcceleratorFailure.INCOMPLETE_RANGE, short.failure)

        assertEquals("cdn.akaere.online", rankAcceleratorProbes(results).first().label)
        // Two-phase contract (SP-FAST-UPDATE): every catalog line paid one 64 KB liveness request,
        // then only the two survivors (cdn.akaere.online and gh.chjina.com) paid a 4 MB sample.
        assertEquals(
            GITHUB_ACCELERATORS.size,
            server.ranges.count { it == "bytes=0-65535" }
        )
        assertEquals(2, server.ranges.count { it == "bytes=0-4194303" })
        // Phase 1 never ranks: its row keeps throughput 0 and the phase-2 row carries the value.
        assertTrue(partial.phase == GitHubAcceleratorProbePhase.THROUGHPUT)
        assertTrue(ignoredRange.phase == GitHubAcceleratorProbePhase.THROUGHPUT)
        assertFalse(ignoredRange.supportsRange)
        assertTrue(ignoredRange.ttfbMs >= 80L)
    }

    @Test
    fun `a slow line times out without stalling the whole sweep`() = runBlocking {
        val server = FakeServer { request ->
            if (request.url.host == "github.tbap.top") {
                Thread.sleep(2_500)
            }
            response(request, 200, releaseJson)
        }
        val prober = GitHubAcceleratorProber(
            client = server.client(),
            apiTimeoutMs = 1_000L,
            assetTimeoutMs = 1_000L
        )

        val results = prober.probeApi()

        val slow = results.single { it.accelerator.host == "github.tbap.top" }
        assertFalse(slow.ok)
        assertEquals(GitHubAcceleratorFailure.TIMEOUT, slow.failure)
        // The remaining 18 lines still produced their own measurement.
        assertEquals(18, results.count { it.ok })
    }

    @Test
    fun `probes run at most four at a time`() = runBlocking {
        val server = FakeServer(
            sleepMs = 40L,
            handler = { request -> response(request, 200, releaseJson) }
        )
        val prober = GitHubAcceleratorProber(client = server.client(), apiTimeoutMs = 10_000L)

        prober.probeApi()

        assertTrue("expected real overlap, saw ${server.maxActive.get()}", server.maxActive.get() >= 2)
        assertTrue("concurrency cap exceeded: ${server.maxActive.get()}", server.maxActive.get() <= 4)
        assertEquals(GITHUB_ACCELERATORS.size, server.requests.size)
    }

    @Test
    fun `cache hit skips the network and a stale cache is re-measured`() = runBlocking {
        val cache = InMemoryCache()
        var now = 1_000L
        val server = FakeServer { request ->
            if (request.url.host == "ghproxy.icu") response(request, 200, releaseJson)
            else response(request, 403, "nope")
        }
        val prober = GitHubAcceleratorProber(
            client = server.client(),
            cache = cache,
            clock = { now },
            apiTimeoutMs = 10_000L
        )

        val first = prober.selectApi()
        assertTrue(first is GitHubAcceleratorSelection.Accelerated)
        assertEquals("ghproxy.icu", (first as GitHubAcceleratorSelection.Accelerated).probe.label)
        val measuredRequests = server.requests.size
        assertEquals(GITHUB_ACCELERATORS.size, measuredRequests)

        // Within the 6 h TTL the cached sweep answers with zero requests.
        now += GITHUB_ACCELERATOR_PROBE_CACHE_TTL_MS - 60_000L
        val cachedSelection = prober.selectApi()
        assertEquals("ghproxy.icu", (cachedSelection as GitHubAcceleratorSelection.Accelerated).probe.label)
        assertEquals(measuredRequests, server.requests.size)

        // Past the TTL the cache is stale and the sweep runs again.
        now += 2L * 60_000L
        prober.selectApi()
        assertEquals(measuredRequests + GITHUB_ACCELERATORS.size, server.requests.size)
    }

    @Test
    fun `runtime failure downgrades the line and forces a re-measure`() = runBlocking {
        val cache = InMemoryCache()
        val server = FakeServer { request ->
            when (request.url.host) {
                "cdn.akaere.online" -> response(request, 206, ByteArray(65_536) { 1 })
                else -> response(request, 200, ByteArray(65_536) { 2 })
            }
        }
        val prober = GitHubAcceleratorProber(
            client = server.client(),
            cache = cache,
            assetTimeoutMs = 10_000L
        )

        val firstRanking = prober.rankedAsset(assetUrl)
        val best = firstRanking.first()
        assertEquals("cdn.akaere.online", best.label)

        prober.markRuntimeFailure(best)
        val afterFailure = prober.rankedAsset(assetUrl)

        assertFalse(
            "the failed line must not be offered again in this process",
            afterFailure.any { it.label == "cdn.akaere.online" }
        )
        assertTrue(afterFailure.any { it.ok })
        // A failed line triggers a fresh sweep, not just a re-read of the old numbers.
        assertTrue(server.requests.size >= GITHUB_ACCELERATORS.size * 2)
    }

    @Test
    fun `all lines failing yields a concrete no-candidate reason`() = runBlocking {
        val server = FakeServer { request -> response(request, 403, "forbidden") }
        val prober = GitHubAcceleratorProber(client = server.client(), apiTimeoutMs = 10_000L)

        val selection = prober.selectApi(forceRefresh = true)

        assertTrue(selection is GitHubAcceleratorSelection.NoCandidate)
        selection as GitHubAcceleratorSelection.NoCandidate
        assertEquals(GITHUB_ACCELERATORS.size, selection.results.size)
        assertTrue(selection.results.none { it.ok })
        assertTrue(selection.reason, selection.reason.contains("http_403x19"))
        assertTrue(selection.reason, selection.reason.contains("19"))
    }

    @Test
    fun `unreached lines are reported as overall timeout instead of silence`() = runBlocking {
        val server = FakeServer { request ->
            Thread.sleep(200)
            response(request, 200, releaseJson)
        }
        val prober = GitHubAcceleratorProber(
            client = server.client(),
            apiTimeoutMs = 200L,
            overallTimeoutMs = 80L
        )

        val results = prober.probeApi()

        // The first wave overruns the overall budget; later lines must still be accounted for.
        assertTrue(results.any { it.failure == GitHubAcceleratorFailure.OVERALL_TIMEOUT })
        assertFalse(results.any { it.ok })
        assertEquals(GITHUB_ACCELERATORS.size, results.size)
    }

    @Test
    fun `probe cache round-trips per asset and drops stale or unknown entries`() {
        val results = listOf(
            GitHubAcceleratorProbeResult(
                accelerator = GitHubAccelerator("git.yylx.win"),
                channel = GitHubAcceleratorChannel.ASSET,
                ok = true,
                httpCode = 206,
                elapsedMs = 100L,
                bytes = 65_536L,
                speedBytesPerSecond = 655_360L
            ),
            GitHubAcceleratorProbeResult(
                accelerator = GitHubAccelerator("ghproxy.icu"),
                channel = GitHubAcceleratorChannel.ASSET,
                ok = false,
                httpCode = 403,
                failure = "http_403"
            )
        )
        val encoded = encodeProbeCache(
            channel = GitHubAcceleratorChannel.ASSET,
            assetUrl = assetUrl,
            results = results,
            testedAtMs = 1_000L
        )

        val decoded = decodeProbeCache(
            raw = encoded,
            channel = GitHubAcceleratorChannel.ASSET,
            assetUrl = assetUrl,
            nowMs = 1_000L + GITHUB_ACCELERATOR_PROBE_CACHE_TTL_MS - 1L
        )
        assertEquals(2, decoded?.size)
        val ok = decoded!!.single { it.label == "git.yylx.win" }
        assertTrue(ok.ok)
        assertEquals(655_360L, ok.speedBytesPerSecond)
        assertEquals(206, ok.httpCode)
        assertEquals("http_403", decoded.single { it.label == "ghproxy.icu" }.failure)

        // A different asset URL must not reuse this release's measurements.
        assertNull(
            decodeProbeCache(encoded, GitHubAcceleratorChannel.ASSET, "$assetUrl.part", 1_000L)
        )
        // Expired entries are dropped.
        assertNull(
            decodeProbeCache(
                encoded,
                GitHubAcceleratorChannel.ASSET,
                assetUrl,
                1_000L + GITHUB_ACCELERATOR_PROBE_CACHE_TTL_MS + 1L
            )
        )
        // Unknown hosts cannot smuggle a fake line into the catalog.
        val tampered = decodeProbeCache(
            encoded.replace("git.yylx.win", "evil.example"),
            GitHubAcceleratorChannel.ASSET,
            assetUrl,
            1_000L
        )
        assertTrue(tampered == null || tampered.size == 1)
        assertTrue(tampered.orEmpty().none { it.label == "evil.example" })
    }

    @Test
    fun `endpoint and asset orders follow the required fallback sequence`() {
        val ranked = rankAcceleratorProbes(
            listOf(
                httpProbe("fast.example", ok = true, speed = 900, elapsed = 100),
                httpProbe("slow.example", ok = true, speed = 100, elapsed = 900),
                httpProbe("dead.example", ok = false)
            )
        )

        val apiOrder = apiEndpointOrder(GITHUB_RELEASE_API_URL, ranked)
        assertEquals(2, apiOrder.size)
        assertEquals(GITHUB_RELEASE_API_URL, apiOrder.first())
        assertTrue(apiOrder[1].startsWith("https://fast.example/"))

        val assetOrder = assetDownloadUrlOrder(assetUrl, ranked)
        assertEquals(3, assetOrder.size)
        assertTrue(assetOrder[0].startsWith("https://fast.example/"))
        assertTrue(assetOrder[1].startsWith("https://slow.example/"))
        assertEquals(assetUrl, assetOrder.last())
        // No accepted line at all: the API order is the direct endpoint and the download is direct.
        assertEquals(
            listOf(GITHUB_RELEASE_API_URL),
            apiEndpointOrder(GITHUB_RELEASE_API_URL, ranked.filterNot { it.ok })
        )
        assertEquals(listOf(assetUrl), assetDownloadUrlOrder(assetUrl, ranked.filterNot { it.ok }))
    }

    // ---------------------------------------------------------------------------------------
    // SP-UPDATE-COLD: cold-list policy, persistence and QUICK/DEEP semantics.
    // ---------------------------------------------------------------------------------------

    @Test
    fun `three consecutive failures cold a line and one success revives it`() = runBlocking {
        val cache = InMemoryCache()
        val now = 1_000L
        val prober = GitHubAcceleratorProber(
            client = FakeServer { request -> response(request, 403, "down") }.client(),
            cache = cache,
            clock = { now }
        )
        val line = GitHubAccelerator("ghproxy.net")

        repeat(3) { prober.markRuntimeFailure(GitHubAcceleratorChannel.API, line) }

        assertTrue("expected the line to be cold", prober.coldSet().contains(line))
        assertFalse("a cold line must leave the hot pool", prober.warmSet().contains(line))
        val stored = decodeGitHubAcceleratorFailureRecords(
            cache.read(GITHUB_ACCELERATOR_FAILURE_RECORDS_KEY)
        )
        assertEquals(3, stored.of("ghproxy.net")?.streak)
        assertEquals(now, stored.of("ghproxy.net")?.lastFailAtMillis)
        // Persistence is not just an in-memory flag: a restarted prober reads the same state.
        val restarted = GitHubAcceleratorProber(cache = cache, clock = { now })
        assertTrue(restarted.coldSet().contains(line))

        prober.markRuntimeSuccess(GitHubAcceleratorChannel.API, line)

        assertFalse(prober.coldSet().contains(line))
        assertTrue("one success must clear the streak and revive the line", prober.warmSet().contains(line))
        assertTrue(
            "a success removes the record instead of storing streak=0",
            decodeGitHubAcceleratorFailureRecords(
                cache.read(GITHUB_ACCELERATOR_FAILURE_RECORDS_KEY)
            ).entries.isEmpty()
        )
    }

    @Test
    fun `the cold threshold and cooldown are injectable`() {
        val cache = InMemoryCache()
        var now = 5_000L
        val prober = GitHubAcceleratorProber(
            cache = cache,
            clock = { now },
            coldStreakThreshold = 2,
            coldCooldownMs = 1_000L
        )
        val line = GitHubAccelerator("ghproxy.icu")

        prober.markRuntimeFailure(GitHubAcceleratorChannel.API, line)
        assertFalse("one failure below the injected threshold stays hot", prober.coldSet().contains(line))
        prober.markRuntimeFailure(GitHubAcceleratorChannel.API, line)
        assertTrue("two failures reach the injected threshold", prober.coldSet().contains(line))

        now += 2_000L
        assertFalse("the injected cooldown expired", prober.coldSet().contains(line))
        assertTrue(prober.plan().revived.contains(line))
    }

    @Test
    fun `quick skips cold lines while deep measures all of them`() = runBlocking {
        val cache = InMemoryCache()
        val now = 10_000L
        val coldHosts = listOf(
            "ghproxy.net",
            "github.tbap.top",
            "git.yylx.win",
            "ghproxy.felicity.land",
            "gh-proxy.com"
        )
        cache.write(
            GITHUB_ACCELERATOR_FAILURE_RECORDS_KEY,
            encodeGitHubAcceleratorFailureRecords(coldRecords(coldHosts, now - 1_000L, streak = 3))
        )
        val logs = CopyOnWriteArrayList<String>()
        val server = FakeServer { request -> response(request, 200, releaseJson) }
        val prober = GitHubAcceleratorProber(
            client = server.client(),
            cache = cache,
            clock = { now },
            apiTimeoutMs = 10_000L,
            log = { message -> logs += message }
        )

        val quick = prober.probe(GitHubAcceleratorProbeMode.QUICK)

        val warmCount = GITHUB_ACCELERATORS.size - coldHosts.size
        assertEquals("QUICK must return only hot measurements", warmCount, quick.size)
        assertEquals("QUICK must send one request per hot line", warmCount, server.requests.size)
        assertTrue(
            "no cold host may receive a QUICK request",
            server.requests.none { url -> coldHosts.any { url.startsWith("https://$it/") } }
        )
        assertEquals(
            "each skipped cold line is logged",
            coldHosts.size,
            logs.count { it.contains("跳过（冷）") }
        )

        val quickRequests = server.requests.size
        val deep = prober.probe(GitHubAcceleratorProbeMode.DEEP)

        assertEquals("DEEP must include every catalog line", GITHUB_ACCELERATORS.size, deep.size)
        assertEquals(
            "DEEP must send one request per catalog line even for cold lines",
            GITHUB_ACCELERATORS.size,
            server.requests.size - quickRequests
        )
        coldHosts.forEach { host ->
            assertTrue(
                "DEEP must request cold line $host",
                server.requests.drop(quickRequests).any { it.startsWith("https://$host/") }
            )
        }
    }

    @Test
    fun `an expired cooldown puts a cold line back into the hot pool`() = runBlocking {
        val cache = InMemoryCache()
        // Wall-clock time large enough that "6 h ago" is still a positive timestamp.
        val now = GITHUB_ACCELERATOR_COLD_COOLDOWN_MS + 10_000L
        val expiredHost = "ghproxy.net"
        val stillColdHost = "github.tbap.top"
        cache.write(
            GITHUB_ACCELERATOR_FAILURE_RECORDS_KEY,
            encodeGitHubAcceleratorFailureRecords(
                GitHubAcceleratorFailureRecords(
                    mapOf(
                        expiredHost to GitHubAcceleratorFailureRecord(
                            streak = 3,
                            lastFailAtMillis =
                                now - GITHUB_ACCELERATOR_COLD_COOLDOWN_MS - 1_000L
                        ),
                        stillColdHost to GitHubAcceleratorFailureRecord(
                            streak = 3,
                            lastFailAtMillis = now - 1_000L
                        )
                    )
                )
            )
        )
        val logs = CopyOnWriteArrayList<String>()
        val server = FakeServer { request -> response(request, 200, releaseJson) }
        val prober = GitHubAcceleratorProber(
            client = server.client(),
            cache = cache,
            clock = { now },
            apiTimeoutMs = 10_000L,
            log = { message -> logs += message }
        )

        val plan = prober.plan(GitHubAcceleratorProbeMode.QUICK)
        assertTrue("the expired line must be hot again", plan.warm.any { it.host == expiredHost })
        assertTrue("the line still in cooldown stays cold", plan.cold.any { it.host == stillColdHost })
        assertEquals(listOf(expiredHost), plan.revived.map { it.host })

        val results = prober.probe(GitHubAcceleratorProbeMode.QUICK)
        assertEquals(GITHUB_ACCELERATORS.size - 1, results.size)
        assertEquals(
            "the revival must be logged, not silent",
            1,
            logs.count { it.contains("复活（冷却到期）") && it.contains(expiredHost) }
        )
        assertTrue(
            "the revived line must be measured once",
            server.requests.any { it.startsWith("https://$expiredHost/") }
        )
        // A successful trial clears the revived line; the line still in cooldown remains cold.
        assertEquals(listOf(stillColdHost), prober.coldSet().map { it.host })
    }

    @Test
    fun `all hot lines failing triggers exactly one automatic deep sweep`() = runBlocking {
        val cache = InMemoryCache()
        val now = 10_000L
        val coldHosts = listOf("ghproxy.net", "git.yylx.win", "gh-proxy.com")
        cache.write(
            GITHUB_ACCELERATOR_FAILURE_RECORDS_KEY,
            encodeGitHubAcceleratorFailureRecords(coldRecords(coldHosts, now - 1_000L, streak = 3))
        )
        val logs = CopyOnWriteArrayList<String>()
        val warmCount = GITHUB_ACCELERATORS.size - coldHosts.size
        val server = FakeServer { request ->
            if (request.url.host in coldHosts) response(request, 200, releaseJson)
            else response(request, 403, "down")
        }
        val prober = GitHubAcceleratorProber(
            client = server.client(),
            cache = cache,
            clock = { now },
            apiTimeoutMs = 10_000L,
            log = { message -> logs += message }
        )

        val results = prober.probe(GitHubAcceleratorProbeMode.QUICK)

        // Wave 1: the hot pool. Wave 2: exactly one DEEP sweep of all 19 lines. No third wave.
        assertEquals(warmCount + GITHUB_ACCELERATORS.size, server.requests.size)
        assertEquals("the DEEP follow-up is the returned evidence", GITHUB_ACCELERATORS.size, results.size)
        assertTrue("a revived cold line answered", results.any { it.ok })
        assertEquals(
            "the automatic deep scan happens once and is logged once",
            1,
            logs.count { it.contains("自动深度扫描") }
        )
        assertTrue(
            "the recovered cold line was really requested",
            server.requests.drop(warmCount).any { it.startsWith("https://ghproxy.net/") }
        )
    }

    @Test
    fun `a manual recheck forces deep even when hot lines answer`() = runBlocking {
        val cache = InMemoryCache()
        val now = 10_000L
        val coldHosts = listOf("ghproxy.net", "github.tbap.top", "git.yylx.win")
        cache.write(
            GITHUB_ACCELERATOR_FAILURE_RECORDS_KEY,
            encodeGitHubAcceleratorFailureRecords(coldRecords(coldHosts, now - 1_000L, streak = 3))
        )
        val server = FakeServer { request -> response(request, 200, releaseJson) }
        val prober = GitHubAcceleratorProber(
            client = server.client(),
            cache = cache,
            clock = { now },
            apiTimeoutMs = 10_000L
        )

        // A normal refresh is QUICK: it skips cold lines.
        val quick = prober.rankedApi(forceRefresh = true)
        assertEquals(GITHUB_ACCELERATORS.size - coldHosts.size, quick.size)
        val quickRequests = server.requests.size

        // "重新测速" goes through exactly this call: forceRefresh + DEEP.
        val deep = prober.rankedApi(
            forceRefresh = true,
            mode = GitHubAcceleratorProbeMode.DEEP
        )
        assertEquals(GITHUB_ACCELERATORS.size, deep.size)
        assertEquals(GITHUB_ACCELERATORS.size, server.requests.size - quickRequests)
        coldHosts.forEach { host ->
            assertTrue(
                "the forced deep scan must test cold line $host",
                server.requests.drop(quickRequests).any { it.startsWith("https://$host/") }
            )
        }
        assertEquals("answering cold lines are hot again", 0, prober.coldSet().size)
    }

    @Test
    fun `failure records round-trip and corrupt values never crash`() {
        val records = GitHubAcceleratorFailureRecords(
            mapOf(
                "ghproxy.net" to GitHubAcceleratorFailureRecord(3, 1_000L),
                "ghproxy.icu" to GitHubAcceleratorFailureRecord(1, 900L)
            )
        )
        val encoded = encodeGitHubAcceleratorFailureRecords(records)
        assertEquals(records, decodeGitHubAcceleratorFailureRecords(encoded))

        assertTrue(decodeGitHubAcceleratorFailureRecords(null).entries.isEmpty())
        assertTrue(decodeGitHubAcceleratorFailureRecords("not json").entries.isEmpty())
        assertTrue(decodeGitHubAcceleratorFailureRecords("[]").entries.isEmpty())
        assertTrue(
            "a foreign schema version is ignored instead of misread",
            decodeGitHubAcceleratorFailureRecords("""{"version":2,"entries":{}}""")
                .entries.isEmpty()
        )
        assertTrue(
            "unknown hosts cannot smuggle state into the cold list",
            decodeGitHubAcceleratorFailureRecords(
                """{"version":1,"entries":{"evil.example":{"streak":3,"lastFailAt":1000}}}"""
            ).entries.isEmpty()
        )
        // Non-numeric, negative and zero values are dropped, not parsed into a quarantine.
        assertTrue(
            decodeGitHubAcceleratorFailureRecords(
                """{"version":1,"entries":{"ghproxy.net":{"streak":"bad","lastFailAt":-5}}}"""
            ).entries.isEmpty()
        )
    }

    // ---------------------------------------------------------------------------------------
    // SP-FAST-UPDATE: two-phase measurement, TTFB-corrected throughput, mobile downgrade.
    // ---------------------------------------------------------------------------------------

    @Test
    fun `phase one only filters while phase two throughput decides the ranking`() = runBlocking {
        val assetSize = 826_058_439L
        val sample = GITHUB_ACCELERATOR_PHASE2_SAMPLE_BYTES
        val small = GITHUB_ACCELERATOR_ASSET_PROBE_BYTES
        val bytes4Mb = ByteArray(sample.toInt()) { 3 }
        val bytes64Kb = ByteArray(small.toInt()) { 4 }
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val host = chain.request().url.host
                if (host != "cdn.akaere.online" && host != "gh-proxy.com") {
                    return@Interceptor Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(403)
                        .message("forbidden")
                        .body("no".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
                val range = chain.request().header("Range").orEmpty()
                val phase2 = range.startsWith("bytes=0-4194303")
                // Premise: cdn.akaere.online wins the 64 KB sample (low latency), gh-proxy.com
                // loses it, yet gh-proxy.com has the higher bandwidth once TTFB is removed.
                val headerDelayMs = if (phase2) {
                    if (host == "gh-proxy.com") 150L else 10L
                } else {
                    if (host == "cdn.akaere.online") 10L else 150L
                }
                if (headerDelayMs > 0L) Thread.sleep(headerDelayMs)
                val bodyDelayMs = if (phase2) {
                    if (host == "gh-proxy.com") 100L else 600L
                } else {
                    0L
                }
                val payload = if (phase2) bytes4Mb else bytes64Kb
                val end = if (phase2) sample - 1L else small - 1L
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("partial")
                    .header("Content-Range", "bytes 0-$end/$assetSize")
                    .body(DelayedBody(payload, bodyDelayMs))
                    .build()
            })
            .build()
        val prober = GitHubAcceleratorProber(client = client, phase2TimeoutMs = 10_000L)

        // Phase-1 premise, measured directly: the 64 KB sample alone ranks cdn.akaere.online first.
        val livenessCdn = probeGitHubAcceleratorLiveness(
            client, GitHubAccelerator("cdn.akaere.online"), assetUrl, 5_000L
        )
        val livenessProxy = probeGitHubAcceleratorLiveness(
            client, GitHubAccelerator("gh-proxy.com"), assetUrl, 5_000L
        )
        assertTrue(livenessCdn.ok)
        assertTrue(livenessProxy.ok)
        assertEquals(GitHubAcceleratorProbePhase.LIVENESS, livenessCdn.phase)
        assertEquals(0L, livenessCdn.throughputBytesPerSecond)
        assertEquals(0L, livenessProxy.throughputBytesPerSecond)
        assertTrue(
            "64 KB sample must favour the low-latency line, saw cdn=" +
                "${livenessCdn.speedBytesPerSecond} proxy=${livenessProxy.speedBytesPerSecond}",
            livenessCdn.speedBytesPerSecond > livenessProxy.speedBytesPerSecond * 2
        )

        val results = prober.probeAsset(assetUrl)

        val cdnPhase2 = results.single { it.label == "cdn.akaere.online" }
        val ghProxyPhase2 = results.single { it.label == "gh-proxy.com" }
        assertTrue(cdnPhase2.ok)
        assertTrue(ghProxyPhase2.ok)
        assertEquals(GitHubAcceleratorProbePhase.THROUGHPUT, ghProxyPhase2.phase)
        // ...but the TTFB-corrected 4 MB throughput ranks gh-proxy.com first.
        assertTrue(
            "expected ${ghProxyPhase2.throughputBytesPerSecond} > " +
                "${cdnPhase2.throughputBytesPerSecond}",
            ghProxyPhase2.throughputBytesPerSecond > cdnPhase2.throughputBytesPerSecond
        )
        assertEquals("gh-proxy.com", rankAcceleratorProbes(results).first().label)
        // Only the two survivors paid phase 2 (all other lines were filtered by phase 1).
        assertEquals(2, results.count { it.phase == GitHubAcceleratorProbePhase.THROUGHPUT })
    }

    @Test
    fun `a metered network shrinks phase two to two one-megabyte samples`() = runBlocking {
        val sample1Mb = GITHUB_ACCELERATOR_PHASE2_METERED_SAMPLE_BYTES
        val phase2Ranges = CopyOnWriteArrayList<String>()
        val logs = CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val range = requireNotNull(chain.request().header("Range"))
                val end = Regex("bytes=0-(\\d+)").matchEntire(range)?.groupValues?.get(1)?.toLong()
                val body = if (end == sample1Mb - 1L) {
                    phase2Ranges += range
                    ByteArray(sample1Mb.toInt()) { 5 }
                } else {
                    ByteArray(GITHUB_ACCELERATOR_ASSET_PROBE_BYTES.toInt()) { 6 }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("partial")
                    .header("Content-Range", "bytes 0-${body.size - 1}/${body.size}")
                    .body(body.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            })
            .build()
        val prober = GitHubAcceleratorProber(
            client = client,
            networkCost = { UpdateNetworkCost.METERED },
            log = { message -> logs += message }
        )

        val results = prober.probeAsset(assetUrl)

        assertEquals(2, phase2Ranges.size)
        assertTrue(phase2Ranges.all { it == "bytes=0-1048575" })
        assertEquals(2, results.count { it.phase == GitHubAcceleratorProbePhase.THROUGHPUT })
        assertTrue(
            results.filter { it.phase == GitHubAcceleratorProbePhase.THROUGHPUT }
                .all { it.bytes == sample1Mb }
        )
        assertTrue(logs.any { it.contains("phase=phase2") && it.contains("network=metered") })
    }

    @Test
    fun `phase two shortlist uses connection health and never the 64 KB speed`() {
        fun liveness(label: String, ttfb: Long, bytes: Long, elapsed: Long) =
            GitHubAcceleratorProbeResult(
                accelerator = GitHubAccelerator(label),
                channel = GitHubAcceleratorChannel.ASSET,
                ok = true,
                httpCode = 206,
                elapsedMs = elapsed,
                ttfbMs = ttfb,
                bytes = bytes,
                speedBytesPerSecond = bytes * 1000L / elapsed,
                throughputBytesPerSecond = 0L,
                supportsRange = true,
                phase = GitHubAcceleratorProbePhase.LIVENESS
            )

        val candidates = listOf(
            // 64 KB "speed" is fastest here, but it is the highest-latency line.
            liveness("slow-latency", ttfb = 2_000L, bytes = 65_536L, elapsed = 2_050L),
            liveness("healthy-1", ttfb = 100L, bytes = 65_536L, elapsed = 150L),
            liveness("healthy-2", ttfb = 120L, bytes = 65_536L, elapsed = 180L),
            // Below the liveness threshold: never a phase-2 candidate.
            liveness("short-sample", ttfb = 10L, bytes = 1_024L, elapsed = 20L)
        )

        val selected = phase2Candidates(candidates, maxLines = 2)
        assertEquals(listOf("healthy-1", "healthy-2"), selected.map { it.label })
        assertEquals(
            "the shortlist must not be raw 64 KB speed order",
            listOf("healthy-1", "healthy-2", "slow-latency"),
            phase2Candidates(candidates, maxLines = 3).map { it.label }
        )
    }

    @Test
    fun `throughput subtracts ttfb and floors the divisor at one millisecond`() {
        val bytes = 4L * 1024L * 1024L
        // 4 MB over 2 s of transfer after a 1 s TTFB.
        assertEquals(2_097_152L, acceleratorThroughputBytesPerSecond(bytes, 3_000L, 1_000L))
        // Headers never arrive before the end: denominator floor, never a divide-by-zero.
        assertEquals(bytes * 1_000L, acceleratorThroughputBytesPerSecond(bytes, 500L, 500L))
        assertEquals(bytes * 1_000L, acceleratorThroughputBytesPerSecond(bytes, 400L, 600L))
        assertEquals(0L, acceleratorThroughputBytesPerSecond(0L, 1_000L, 100L))
    }

    @Test
    fun `range capable lines rank before faster single stream lines`() {
        val ranked = rankAcceleratorProbes(
            listOf(
                httpProbe("fast-single", ok = true, throughput = 900, supportsRange = false),
                httpProbe("slow-range", ok = true, throughput = 100, supportsRange = true, ttfb = 50),
                httpProbe("fast-range", ok = true, throughput = 200, supportsRange = true, ttfb = 80),
                httpProbe("dead", ok = false)
            )
        )

        assertEquals(
            listOf("fast-range", "slow-range", "fast-single", "dead"),
            ranked.map { it.label }
        )
        // Same throughput: lower TTFB wins among Range lines.
        val tied = rankAcceleratorProbes(
            listOf(
                httpProbe("high-ttfb", ok = true, throughput = 500, supportsRange = true, ttfb = 200),
                httpProbe("low-ttfb", ok = true, throughput = 500, supportsRange = true, ttfb = 20)
            )
        )
        assertEquals("low-ttfb", tied.first().label)
    }

    @Test
    fun `legacy cache without throughput still decodes and ranks below phase two rows`() {
        val now = 10_000L
        val legacy = """
            {"version":1,"channel":"asset","assetUrl":"$assetUrl","entries":{
              "gh-proxy.com":{"ok":true,"code":206,"elapsedMs":1200,"bytes":65536,
                "speedBps":6553600,"failure":"","testedAtMs":9000},
              "gh.acmsz.top":{"ok":true,"code":200,"elapsedMs":900,"bytes":65536,
                "speedBps":4369066,"failure":"","testedAtMs":9000}
            }}
        """.trimIndent()
        val decoded = decodeProbeCache(legacy, GitHubAcceleratorChannel.ASSET, assetUrl, now)
        assertEquals(2, decoded?.size)
        // Old entries stay readable (no crash, no dropped host) but carry no ranking throughput.
        val legacyRows = requireNotNull(decoded)
        assertTrue(legacyRows.all { it.throughputBytesPerSecond == 0L })
        assertTrue(legacyRows.all { it.phase == GitHubAcceleratorProbePhase.LIVENESS })
        assertEquals(6553600L, legacyRows.single { it.label == "gh-proxy.com" }.speedBytesPerSecond)
        // TTL is still 6 h regardless of schema.
        assertNull(
            decodeProbeCache(
                legacy,
                GitHubAcceleratorChannel.ASSET,
                assetUrl,
                now + GITHUB_ACCELERATOR_PROBE_CACHE_TTL_MS
            )
        )
        // A real phase-2 row always outranks a legacy row even at a low throughput.
        val mixed = legacyRows + GitHubAcceleratorProbeResult(
            accelerator = GitHubAccelerator("cdn.akaere.online"),
            channel = GitHubAcceleratorChannel.ASSET,
            ok = true,
            httpCode = 206,
            elapsedMs = 5_000L,
            ttfbMs = 500L,
            bytes = 4_194_304L,
            speedBytesPerSecond = 838_861L,
            throughputBytesPerSecond = 931_000L,
            supportsRange = true,
            phase = GitHubAcceleratorProbePhase.THROUGHPUT
        )
        assertEquals("cdn.akaere.online", rankAcceleratorProbes(mixed).first().label)
    }

    private fun coldRecords(
        hosts: List<String>,
        lastFailAtMillis: Long,
        streak: Int
    ): GitHubAcceleratorFailureRecords = GitHubAcceleratorFailureRecords(
        hosts.associateWith { host ->
            GitHubAcceleratorFailureRecord(streak = streak, lastFailAtMillis = lastFailAtMillis)
        }
    )

    private fun httpProbe(
        host: String,
        ok: Boolean,
        speed: Long = 0L,
        elapsed: Long = 0L,
        throughput: Long = speed,
        supportsRange: Boolean = false,
        ttfb: Long = 0L
    ) = GitHubAcceleratorProbeResult(
        accelerator = GitHubAccelerator(host),
        channel = GitHubAcceleratorChannel.API,
        ok = ok,
        elapsedMs = elapsed,
        ttfbMs = ttfb,
        bytes = if (ok) 65_536L else 0L,
        speedBytesPerSecond = speed,
        throughputBytesPerSecond = throughput,
        supportsRange = supportsRange,
        failure = if (ok) null else GitHubAcceleratorFailure.HTTP_PREFIX + 403
    )
}

private class FakeServer(
    private val sleepMs: Long = 0L,
    private val handler: (Request) -> Response
) {    val requests = CopyOnWriteArrayList<String>()
    val ranges = CopyOnWriteArrayList<String?>()
    val active = AtomicInteger()
    val maxActive = AtomicInteger()

    fun client(): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            active.incrementAndGet()
            maxActive.set(maxOf(maxActive.get(), active.get()))
            try {
                if (sleepMs > 0L) Thread.sleep(sleepMs)
                requests += chain.request().url.toString()
                ranges += chain.request().header("Range")
                handler(chain.request())
            } finally {
                active.decrementAndGet()
            }
        })
        .build()
}

private class InMemoryCache : GitHubAcceleratorProbeCache {
    private val values = mutableMapOf<String, String>()

    override fun read(key: String): String? = synchronized(values) { values[key] }

    override fun write(key: String, value: String) {
        synchronized(values) { values[key] = value }
    }
}

private fun response(request: Request, code: Int, body: String): Response =
    Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("probe")
        .body(body.toResponseBody("application/json".toMediaType()))
        .build()

private fun response(request: Request, code: Int, body: ByteArray): Response =
    Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("probe")
        .header("Content-Range", "bytes 0-${body.size - 1}/${body.size}")
        .body(body.toResponseBody("application/octet-stream".toMediaType()))
        .build()

/**
 * A body whose transfer phase costs [transferDelayMs]: the first read sleeps once (the headers
 * already arrived, so this is body transfer time, not TTFB), then the bytes are delivered in 64 KB
 * chunks. Used to prove the phase-2 throughput formula and the TTFB subtraction.
 */
private class DelayedBody(
    private val payload: ByteArray,
    private val transferDelayMs: Long
) : ResponseBody() {
    override fun contentType() = "application/octet-stream".toMediaType()

    override fun contentLength(): Long = payload.size.toLong()

    override fun source(): BufferedSource {
        val source = object : Source {
            private var offset = 0
            private var delayDone = false

            override fun timeout(): Timeout = Timeout.NONE

            override fun close() = Unit

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (offset >= payload.size) return -1L
                if (!delayDone) {
                    if (transferDelayMs > 0L) Thread.sleep(transferDelayMs)
                    delayDone = true
                }
                val count = minOf(byteCount, 65_536L, (payload.size - offset).toLong()).toInt()
                sink.write(payload, offset, count)
                offset += count
                return count.toLong()
            }
        }
        return source.buffer()
    }
}