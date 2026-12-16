package com.muyuchat.mca.dsh

import java.util.concurrent.CountDownLatch

/**
 * Bounded, single-flight TTL cache around the installed-but-not-loaded local model listing.
 *
 * Why this exists: `ModelStoreRepository.listModels()` walks the whole MCA `models/` directory
 * (including unregistered-file recovery and GGUF header backfill). One DSH start asks the model
 * catalog several times in quick succession: the assembly's startup snapshot, the endpoint attach /
 * catalog-revision check and the seeder's `/v1/models` request. Without this cache each of those
 * calls rescanned the same directory; on a device whose `models/` directory holds tens of GB of
 * files one scan took seconds, which stalled startup and pushed the seeder past its catalog
 * timeout. This cache collapses that start burst into one scan.
 *
 * Scope: it wraps ONLY the installed-model listing. The currently loaded local model and the
 * configured cloud models are still read live on every catalog call (see
 * [McaDshGatewayBackend.catalog]), so `/v1/models` keeps reflecting a model load/unload
 * immediately.
 *
 * Capacity: exactly one snapshot (the full installed list), replaced atomically on refresh. There
 * is no keyed growth and no per-model entry accumulation.
 *
 * Invalidation: the snapshot expires [ttlMillis] after it was stored (10 s by default), so a model
 * installed or removed in MCA is reflected within one TTL window. A failed load is never cached:
 * the next call retries, so a transient store error does not stick for a full TTL. The next
 * successful load replaces the previous snapshot.
 *
 * Lifecycle: one instance is owned by the process-scoped `MainRuntimeAssembly` for as long as that
 * composition lives (the same owner as the DSH host and gateway). It is deliberately not persisted
 * and is not shared across processes; process death clears it. [get] is thread-safe and blocking:
 * the first caller after an expiry performs the scan while concurrent callers wait for that same
 * in-flight result instead of starting a second scan. Callers must invoke it from an IO dispatcher
 * (the gateway's IO scope / `Dispatchers.IO`), never from the main thread.
 */
internal class DshInstalledModelsCache(
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clock: () -> Long = System::currentTimeMillis,
    private val load: () -> List<DshLocalModel>
) {
    init {
        require(ttlMillis > 0L) { "ttlMillis must be positive" }
    }

    private class Snapshot(val models: List<DshLocalModel>, val loadedAtMillis: Long)

    /** One in-flight load shared by the leader and every caller that arrives while it runs. */
    private class InFlight {
        val done = CountDownLatch(1)

        @Volatile
        var models: List<DshLocalModel>? = null

        @Volatile
        var failure: Throwable? = null
    }

    private val lock = Any()

    /** Guarded by [lock]. */
    private var snapshot: Snapshot? = null

    /** Guarded by [lock]; non-null exactly while the leader is loading. */
    private var inFlight: InFlight? = null

    fun get(): List<DshLocalModel> {
        val flight: InFlight
        val leader: Boolean
        synchronized(lock) {
            val cached = snapshot
            if (cached != null) {
                val age = clock() - cached.loadedAtMillis
                if (age in 0 until ttlMillis) return cached.models
            }
            val running = inFlight
            if (running == null) {
                flight = InFlight()
                inFlight = flight
                leader = true
            } else {
                flight = running
                leader = false
            }
        }
        return if (leader) lead(flight) else await(flight)
    }

    private fun lead(flight: InFlight): List<DshLocalModel> = try {
        val models = load()
        synchronized(lock) {
            snapshot = Snapshot(models, clock())
            inFlight = null
        }
        flight.models = models
        flight.done.countDown()
        models
    } catch (failure: Throwable) {
        synchronized(lock) {
            inFlight = null
        }
        flight.failure = failure
        flight.done.countDown()
        throw failure
    }

    private fun await(flight: InFlight): List<DshLocalModel> {
        try {
            flight.done.await()
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw interrupted
        }
        flight.models?.let { return it }
        throw flight.failure ?: IllegalStateException("installed model load finished without a result")
    }

    internal companion object {
        const val DEFAULT_TTL_MILLIS = 10_000L
    }
}
