package com.muyuchat.core.engine

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class McaInferenceMoeDecodeTest {
    private val prefix = "visible-".repeat(16)

    @Test
    fun onePendingReadPreservesOrderWhitespaceAndSingleTerminalRead() = runBlocking {
        val second = CountDownLatch(1)
        val runner = Runner { call ->
            when (call) {
                1 -> prefix
                2 -> "  ".also { second.countDown() }
                3 -> "two"
                else -> null
            }
        }
        val events = service(runner).streamChat(request()).onEach { event ->
            if (event is GenerateEvent.Chunk && event.text.length > 2 && event.text.startsWith("visible")) {
                assertTrue(second.await(5, TimeUnit.SECONDS))
                assertEquals(2, runner.reads.get())
            }
        }.toList()
        assertEquals(prefix + "  two", events.filterIsInstance<GenerateEvent.Chunk>().joinToString("") { it.text })
        assertEquals(4, runner.reads.get())
        assertTrue(events.last() is GenerateEvent.Done)
    }

    @Test
    fun noReadAfterSplitStopWord() = runBlocking {
        val runner = Runner { call ->
            when (call) {
                1 -> "here<st"
                2 -> "op>ignored"
                else -> error("unexpected read")
            }
        }
        val events = service(runner).streamChat(request(listOf("<stop>"))).toList()
        assertEquals("here", events.filterIsInstance<GenerateEvent.Chunk>().joinToString("") { it.text })
        assertTrue(events.last() is GenerateEvent.Done)
        assertEquals(2, runner.reads.get())
        assertEquals(1, runner.stops.get())
    }

    @Test
    fun denseModelDoesNotReadAheadWhileCollectorIsBusy() = runBlocking {
        val runner = Runner(layers = 0) { if (it == 1) prefix else null }
        var observed = false
        service(runner).streamChat(request()).collect { event ->
            if (event is GenerateEvent.Chunk && !observed) {
                assertEquals(1, runner.reads.get())
                observed = true
            }
        }
        assertTrue(observed)
        assertEquals(2, runner.reads.get())
    }

    @Test
    fun cancelledReadPropagatesAndReleasesGeneration() = runBlocking {
        val runner = Runner { if (it == 1) prefix else throw CancellationException("cancelled read") }
        val engine = service(runner)
        val failure = runCatching { engine.streamChat(request()).toList() }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertNull(engine.activeGenerationStopToken())
        assertEquals(2, runner.reads.get())
    }

    @Test
    fun nativeFailureArrivesAfterPreviousChunk() = runBlocking {
        val runner = Runner { if (it == 1) prefix else error("native read failed") }
        val events = service(runner).streamChat(request()).toList()
        val visible = events.filterIsInstance<GenerateEvent.Chunk>().single().text
        assertTrue(visible.isNotEmpty() && prefix.startsWith(visible))
        assertTrue(events.last() is GenerateEvent.Error)
        assertEquals(2, runner.reads.get())
        assertEquals(1, runner.stops.get())
    }

    @Test
    fun collectorFailureStopsAndJoinsBlockedReadBeforeReleasingRequest() = runBlocking {
        val entered = CountDownLatch(1)
        val released = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val runner = Runner(onStop = { released.countDown() }) {
            if (it == 1) prefix else {
                entered.countDown()
                check(released.await(5, TimeUnit.SECONDS))
                finished.countDown()
                "late"
            }
        }
        val engine = service(runner)
        val failure = IllegalStateException("collector failed")
        val thrown = runCatching {
            engine.streamChat(request()).collect {
                if (it is GenerateEvent.Chunk) {
                    assertTrue(entered.await(5, TimeUnit.SECONDS))
                    throw failure
                }
            }
        }.exceptionOrNull()
        assertSame(failure, thrown)
        assertEquals(0L, finished.count)
        assertNull(engine.activeGenerationStopToken())
        assertEquals(1, runner.stops.get())
    }

    @Test
    fun stopDiscardsLateReadAndWaitsForTerminalAcknowledgement() = runBlocking {
        val entered = CountDownLatch(1)
        val released = CountDownLatch(1)
        val runner = Runner(onStop = { released.countDown() }) {
            when (it) {
                1 -> prefix
                2 -> {
                    entered.countDown()
                    check(released.await(5, TimeUnit.SECONDS))
                    "late"
                }
                3, 4 -> "late$it"
                else -> null
            }
        }
        val engine = service(runner)
        val generation = async(Dispatchers.Default) { engine.streamChat(request()).toList() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertTrue(engine.stopGenerationIfActive())
        val events = generation.await()
        assertTrue(events.filterIsInstance<GenerateEvent.Chunk>().none { "late" in it.text })
        assertEquals("REQUEST_CANCELLED", (events.last() as GenerateEvent.Error).code)
        assertEquals(1, runner.stops.get())
        assertEquals(5, runner.reads.get())
        assertNull(engine.activeGenerationStopToken())
    }

    private suspend fun service(runner: Runner): McaInferenceService {
        val engine = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(runner.runtime to runner)
        )
        engine.loadModel("/models/moe/model.gguf", runner.runtime, LoadParams(nCtx = 4096, nThreads = 2)).getOrThrow()
        return engine
    }

    private fun request(stops: List<String> = emptyList()) = ChatRequest(
        messages = listOf(ChatMessage(Role.USER, "test")),
        params = GenerationParams(nCtx = 4096, nPredict = 8, nThreads = 2, stopWords = stops)
    )

    private class Runner(
        val layers: Int = 40,
        val onStop: () -> Unit = {},
        val read: (Int) -> String?
    ) : LocalChatRunner {
        override val runtime = LocalChatRuntime.LLAMA_CPP
        override val isAvailable = true
        override val loadError: Throwable? = null
        val reads = AtomicInteger()
        val stops = AtomicInteger()
        private var config = JSONObject()

        override fun initBackends(nativeLibDir: String) = Unit
        override fun loadModel(modelPath: String, paramsJson: String): Int {
            config = JSONObject(paramsJson)
            return 0
        }

        override fun unloadModel() = Unit
        override fun beginCompletion(messagesJson: String, paramsJson: String) = 0
        override fun generateNextChunk() = read(reads.incrementAndGet())
        override fun requestStop() {
            stops.incrementAndGet()
            onStop()
        }

        override fun getRuntimeStatsJson() = JSONObject()
            .put("backend", runtime.backendId).put("loaded", true).put("runnerReady", true)
            .put("effectiveConfig", config).put("nCtx", 4096).put("nThreads", 2)
            .put("moeCache", JSONObject().put("layers", layers)).toString()

        override fun shutdown() = Unit
    }

    private class FakeContext : ContextWrapper(null) {
        private val root = File(System.getProperty("java.io.tmpdir"), "mca-moe-decode-${System.nanoTime()}")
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
}
