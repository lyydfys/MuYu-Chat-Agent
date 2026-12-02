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
import okhttp3.ResponseBody.Companion.toResponseBody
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
        // Range is part of the asset measurement contract: every probe asked for the first 64 KB.
        assertTrue(server.ranges.all { it == "bytes=0-65535" })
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
                else -> response(request, 200, ByteArray(256) { 2 })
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
        elapsed: Long = 0L
    ) = GitHubAcceleratorProbeResult(
        accelerator = GitHubAccelerator(host),
        channel = GitHubAcceleratorChannel.API,
        ok = ok,
        elapsedMs = elapsed,
        bytes = if (ok) 65_536L else 0L,
        speedBytesPerSecond = speed,
        failure = if (ok) null else GitHubAcceleratorFailure.HTTP_PREFIX + 403
    )
}

private class FakeServer(
    private val sleepMs: Long = 0L,
    private val handler: (Request) -> Response
) {
    val requests = CopyOnWriteArrayList<String>()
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
