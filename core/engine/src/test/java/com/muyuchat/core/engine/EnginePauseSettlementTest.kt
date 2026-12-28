package com.muyuchat.core.engine

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies [SuspendNativeQuiescenceRefresh] on [McaInferenceService.awaitStopSettlement]:
 * - an idle isolated-worker-shaped runner whose local mirror is stuck ACTIVE settles quickly (< 200 ms);
 * - a genuinely active native decode still blocks until timeout and never falsely releases;
 * - a refresh failure or UNKNOWN keeps the fence without converting errors into IDLE.
 */
class EnginePauseSettlementTest {

    @Test
    fun idleRefresherClearsStuckMirrorAndSettlesQuickly() = runBlocking {
        val runner = RefreshableWorkerProxyRunner(workerActuallyIdle = true)
        val service = loadedService(runner)
        val collector = async(Dispatchers.Default) {
            service.streamChat(request(), LocalChatExecutionContext(requestId = REQUEST_ID)).toList()
        }
        assertTrue(runner.generateEntered.await(5, TimeUnit.SECONDS))
        val token = requireNotNull(service.activeGenerationStopToken())
        assertTrue(service.stopGenerationIfActive(token))
        assertTrue(withTimeoutOrNull(5_000L) { collector.await() } != null)

        // Simulate RemoteLocalChatRunner after cancellation without a terminal null chunk:
        // process-local mirror is stuck ACTIVE even though the worker itself is already idle.
        assertEquals(NativeGenerationActivity.ACTIVE, runner.nativeGenerationActivity())

        val started = System.nanoTime()
        val settlement = service.awaitStopSettlement(token, 5_000L)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L

        assertTrue("idle worker refresh must settle Released, got $settlement", settlement is EngineStopSettlement.Released)
        assertTrue("idle pause settlement must not stall near 5s, elapsedMs=$elapsedMs", elapsedMs < 200L)
        assertTrue("refresh must have been consulted", runner.refreshCalls.get() >= 1)
    }

    @Test
    fun genuinelyActiveWorkerStillWaitsAndTimesOutWithoutRelease() = runBlocking {
        val runner = RefreshableWorkerProxyRunner(workerActuallyIdle = false, stopReleasesGenerate = false)
        val service = loadedService(runner)
        val collector = async(Dispatchers.Default) {
            service.streamChat(request(), LocalChatExecutionContext(requestId = REQUEST_ID)).toList()
        }
        try {
            assertTrue(runner.generateEntered.await(5, TimeUnit.SECONDS))
            val started = System.nanoTime()
            val settlement = service.awaitStopSettlement(REQUEST_ID, 200L)
            val elapsedMs = (System.nanoTime() - started) / 1_000_000L

            assertTrue("active native decode must time out, got $settlement", settlement is EngineStopSettlement.TimedOut)
            assertTrue("must honor bounded timeout, elapsedMs=$elapsedMs", elapsedMs >= 180L)
            assertEquals(NativeGenerationActivity.ACTIVE, (settlement as EngineStopSettlement.TimedOut).activity)
        } finally {
            runner.releaseGenerate()
            service.stopGenerationIfActive()
            withTimeoutOrNull(5_000L) { collector.await() }
        }
    }

    @Test
    fun failingRefreshNeverReleasesTheFence() = runBlocking {
        val runner = RefreshableWorkerProxyRunner(
            workerActuallyIdle = true,
            throwOnRefresh = IllegalStateException("binder dead")
        )
        val service = loadedService(runner)
        val collector = async(Dispatchers.Default) {
            service.streamChat(request(), LocalChatExecutionContext(requestId = REQUEST_ID)).toList()
        }
        assertTrue(runner.generateEntered.await(5, TimeUnit.SECONDS))
        val token = requireNotNull(service.activeGenerationStopToken())
        assertTrue(service.stopGenerationIfActive(token))
        assertTrue(withTimeoutOrNull(5_000L) { collector.await() } != null)

        val settlement = service.awaitStopSettlement(token, 120L)
        assertTrue("failed refresh must never release, got $settlement", settlement is EngineStopSettlement.TimedOut)
        assertTrue(runner.refreshCalls.get() >= 1)
    }

    @Test
    fun refreshReturningIdleWithoutClearingMirrorDoesNotBusySpin() = runBlocking {
        val runner = RefreshableWorkerProxyRunner(
            workerActuallyIdle = true,
            clearMirrorOnRefresh = false
        )
        val service = loadedService(runner)
        val collector = async(Dispatchers.Default) {
            service.streamChat(request(), LocalChatExecutionContext(requestId = REQUEST_ID)).toList()
        }
        assertTrue(runner.generateEntered.await(5, TimeUnit.SECONDS))
        val token = requireNotNull(service.activeGenerationStopToken())
        assertTrue(service.stopGenerationIfActive(token))
        assertTrue(withTimeoutOrNull(5_000L) { collector.await() } != null)

        val settlement = service.awaitStopSettlement(token, 120L)
        assertTrue("mirror still ACTIVE must stay TimedOut, got $settlement", settlement is EngineStopSettlement.TimedOut)
        assertTrue(
            "poll cadence must cap refresh calls (got ${runner.refreshCalls.get()})",
            runner.refreshCalls.get() <= 20
        )
    }

    private suspend fun loadedService(runner: LocalChatRunner): McaInferenceService {
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(runner.runtime to runner),
            io = Dispatchers.IO,
            prefillProgressPollIntervalMs = 5L
        )
        service.loadModel(
            modelPath = "/models/pause-proof/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 4096, nThreads = 2)
        ).getOrThrow()
        return service
    }

    private fun request(): ChatRequest = ChatRequest(
        messages = listOf(ChatMessage(Role.USER, "pause settlement fixture")),
        params = GenerationParams(
            nCtx = 4096,
            nPredict = 8,
            nThreads = 2,
            reasoningMode = ReasoningMode.OFF,
            hideReasoning = true
        )
    )

    private class RefreshableWorkerProxyRunner(
        private val workerActuallyIdle: Boolean,
        private val stopReleasesGenerate: Boolean = true,
        private val clearMirrorOnRefresh: Boolean = true,
        private val throwOnRefresh: Throwable? = null
    ) : LocalChatRunner, NativeQuiescenceProbe, SuspendNativeQuiescenceRefresh {
        override val runtime: LocalChatRuntime = LocalChatRuntime.MNN_CPU
        override val isAvailable: Boolean = true
        override val loadError: Throwable? = null

        @Volatile private var mirrorActivity: NativeGenerationActivity = NativeGenerationActivity.ACTIVE
        @Volatile private var generateRelease: CountDownLatch = CountDownLatch(1)
        @Volatile private var statsJson: String = "{}"
        val generateEntered = CountDownLatch(1)
        val refreshCalls = AtomicInteger(0)

        override fun nativeGenerationActivity(): NativeGenerationActivity = mirrorActivity

        override suspend fun refreshNativeGenerationActivity(): NativeGenerationActivity {
            refreshCalls.incrementAndGet()
            throwOnRefresh?.let { throw it }
            if (!workerActuallyIdle) return NativeGenerationActivity.ACTIVE
            if (clearMirrorOnRefresh) mirrorActivity = NativeGenerationActivity.IDLE
            return NativeGenerationActivity.IDLE
        }

        override fun initBackends(nativeLibDir: String) = Unit

        override fun loadModel(modelPath: String, paramsJson: String): Int {
            statsJson = pauseProofStatsJson(runtime, paramsJson)
            return 0
        }

        override fun unloadModel() = Unit

        override fun beginCompletion(messagesJson: String, paramsJson: String): Int {
            generateRelease = CountDownLatch(1)
            mirrorActivity = NativeGenerationActivity.ACTIVE
            return 0
        }

        override fun generateNextChunk(): String? {
            generateEntered.countDown()
            generateRelease.await(10, TimeUnit.SECONDS)
            return null
        }

        override fun requestStop() {
            if (stopReleasesGenerate) generateRelease.countDown()
        }

        override fun getRuntimeStatsJson(): String = statsJson
        override fun shutdown() = Unit

        fun releaseGenerate() {
            generateRelease.countDown()
        }
    }

    private class FakeContext : ContextWrapper(null) {
        private val root = File(System.getProperty("java.io.tmpdir"), "mca-pause-proof-test-${System.nanoTime()}")
        private val files = File(root, "files").also { it.mkdirs() }
        private val cache = File(root, "cache").also { it.mkdirs() }
        private val appInfo = ApplicationInfo().apply {
            nativeLibraryDir = File(root, "lib").also { it.mkdirs() }.absolutePath
        }

        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = files
        override fun getCacheDir(): File = cache
        override fun getApplicationInfo(): ApplicationInfo = appInfo
    }

    private companion object {
        const val REQUEST_ID = "engine-pause-proof-1"
    }
}

private fun pauseProofStatsJson(runtime: LocalChatRuntime, paramsJson: String): String {
    val params = runCatching { JSONObject(paramsJson) }.getOrElse { JSONObject() }
    val advanced = when (val raw = params.opt("advanced_json")) {
        is JSONObject -> raw
        is String -> runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        else -> JSONObject()
    }
    fun value(key: String, fallback: Any): Any = when {
        params.has(key) && !params.isNull(key) -> params.opt(key)
        advanced.has(key) && !advanced.isNull(key) -> advanced.opt(key)
        else -> fallback
    }
    val nCtx = (value("n_ctx", 4096) as Number).toInt()
    val nThreads = (value("n_threads", 2) as Number).toInt()
    val loadedConfig = JSONObject()
        .put("backend_type", value("backend_type", "cpu"))
        .put("precision", value("precision", "low"))
        .put("memory", value("memory", "low"))
        .put("power", value("power", "normal"))
        .put("use_mmap", value("mmap", true))
        .put("kvcache_mmap", value("kvcache_mmap", true))
        .put("max_all_tokens", nCtx)
        .put("n_ctx", nCtx)
        .put("thread_num", nThreads)
        .put("chunk", value("chunk", 128))
    return JSONObject()
        .put("backend", runtime.backendId)
        .put("loaded", true)
        .put("effectiveConfig", params)
        .put("runnerReady", true)
        .put("visionReady", true)
        .put("nThreads", nThreads)
        .put("nCtx", nCtx)
        .put("maxAllTokens", nCtx)
        .put("maxNewTokens", 8)
        .put("backendDevices", JSONArray().put("cpu"))
        .put("loadedConfigJson", loadedConfig.toString())
        .put("lastConfigJson", loadedConfig.toString())
        .toString()
}
