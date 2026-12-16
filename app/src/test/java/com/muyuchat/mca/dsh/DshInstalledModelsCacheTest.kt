package com.muyuchat.mca.dsh

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit coverage for the installed-model catalog cache: bounded TTL reuse, refresh after expiry,
 * one shared in-flight scan for concurrent readers, and failures that are never cached.
 */
class DshInstalledModelsCacheTest {

    @Test
    fun repeatedReadsWithinTheTtlShareOneScan() {
        var now = 1_000L
        val loads = AtomicInteger()
        val cache = DshInstalledModelsCache(
            ttlMillis = 10_000L,
            clock = { now },
            load = {
                loads.incrementAndGet()
                listOf(installed("model-${loads.get()}"))
            }
        )

        assertEquals(listOf("model-1"), cache.get().map { it.modelId })
        now += 9_999L
        assertEquals(listOf("model-1"), cache.get().map { it.modelId })
        assertEquals("reads inside the TTL must reuse the snapshot", 1, loads.get())
    }

    @Test
    fun theSnapshotIsReplacedOnceTheTtlExpires() {
        var now = 1_000L
        val loads = AtomicInteger()
        val cache = DshInstalledModelsCache(
            ttlMillis = 10_000L,
            clock = { now },
            load = {
                loads.incrementAndGet()
                listOf(installed("model-${loads.get()}"))
            }
        )

        assertEquals(listOf("model-1"), cache.get().map { it.modelId })
        now += 10_000L
        assertEquals(
            "an expired snapshot must be replaced instead of served stale",
            listOf("model-2"),
            cache.get().map { it.modelId }
        )
        assertEquals(2, loads.get())
        // A single snapshot is kept: another read just after the refresh needs no new scan.
        now += 1L
        assertEquals(listOf("model-2"), cache.get().map { it.modelId })
        assertEquals(2, loads.get())
    }

    @Test
    fun concurrentReadersShareASingleInFlightScan() {
        val loadStarted = CountDownLatch(1)
        val releaseLoad = CountDownLatch(1)
        val secondCallerReady = CountDownLatch(1)
        val loads = AtomicInteger()
        val cache = DshInstalledModelsCache(
            ttlMillis = 10_000L,
            clock = { 0L },
            load = {
                loads.incrementAndGet()
                loadStarted.countDown()
                releaseLoad.await(5, TimeUnit.SECONDS)
                listOf(installed("shared"))
            }
        )
        val leader = Executors.newSingleThreadExecutor()
        val follower = Executors.newSingleThreadExecutor()
        try {
            val leaderResult = leader.submit<List<DshLocalModel>> { cache.get() }
            assertTrue("the leader scan must start", loadStarted.await(5, TimeUnit.SECONDS))
            val followerResult = follower.submit<List<DshLocalModel>> {
                secondCallerReady.countDown()
                cache.get()
            }
            assertTrue("the follower must reach the cache", secondCallerReady.await(5, TimeUnit.SECONDS))
            // Give the follower time to join the in-flight scan; it must not start a second one.
            Thread.sleep(150L)
            assertEquals("a concurrent reader must join the in-flight scan", 1, loads.get())
            assertFalse("the follower must still be waiting on the leader", followerResult.isDone)
            releaseLoad.countDown()
            assertEquals(
                listOf("shared"),
                leaderResult.get(5, TimeUnit.SECONDS).map { it.modelId }
            )
            assertEquals(
                listOf("shared"),
                followerResult.get(5, TimeUnit.SECONDS).map { it.modelId }
            )
            assertEquals("one scan must serve every concurrent reader", 1, loads.get())
        } finally {
            releaseLoad.countDown()
            leader.shutdownNow()
            follower.shutdownNow()
        }
    }

    @Test
    fun aFailedScanIsNotCachedSoTheNextCallRetries() {
        var failing = true
        val loads = AtomicInteger()
        val cache = DshInstalledModelsCache(
            ttlMillis = 10_000L,
            clock = { 0L },
            load = {
                loads.incrementAndGet()
                if (failing) throw IllegalStateException("model store unavailable")
                listOf(installed("recovered"))
            }
        )

        val failure = runCatching { cache.get() }.exceptionOrNull()
        assertTrue("the loader failure must reach the caller", failure is IllegalStateException)
        failing = false
        assertEquals(listOf("recovered"), cache.get().map { it.modelId })
        assertEquals(2, loads.get())
    }

    private fun installed(id: String): DshLocalModel = DshLocalModel(
        modelId = id,
        displayName = "Installed $id",
        contextWindow = 4_096,
        maxOutputTokens = 1_024,
        runtimeValuesJson = "{}"
    )
}
