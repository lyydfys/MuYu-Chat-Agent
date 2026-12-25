package com.muyuchat.core.engine

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import com.muyuchat.core.modelstore.QairtExecutionAdmissionMode
import com.muyuchat.core.modelstore.QairtBundleRuntimeIdentity
import com.muyuchat.core.telemetry.MemorySnapshot
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.CRC32
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McaInferenceServiceLoadRecoveryTest {
    @Test
    fun blockingNativeStatsDuringChatDoesNotBlockTheCollectorDispatcher() = runBlocking {
        val collectorThread = Thread.currentThread()
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        service.loadModel(
            "/models/qwen/config.json", LocalChatRuntime.MNN_CPU,
            LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()
        runner.enqueueGeneration("hello", " world")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val intercepted = AtomicBoolean(false)
        val timedOut = AtomicBoolean(false)
        val statsThread = AtomicReference<Thread>()
        runner.onStatsRead = {
            if (intercepted.compareAndSet(false, true)) {
                statsThread.set(Thread.currentThread())
                entered.countDown()
                if (!release.await(3, TimeUnit.SECONDS)) timedOut.set(true)
            }
        }
        val events = mutableListOf<GenerateEvent>()
        val generation = launch { service.streamChat(textRequest()).toList(events) }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(3, TimeUnit.SECONDS) })
            // This continuation runs on the same dispatcher as collect while the native read
            // is deliberately blocked. Without IO isolation it can only run after timeout.
            assertFalse(timedOut.get())
            assertFalse(collectorThread === statsThread.get())
        } finally {
            release.countDown()
            generation.join()
        }
        assertTrue(events.any { it is GenerateEvent.Done })
    }

    @Test
    fun unconfirmedNativeReleaseBlocksReplacementLoadAndPreservesThePreviousRuntime() = runBlocking {
        val mnn = FakeLocalChatRunner()
        val llama = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.LLAMA_CPP)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(
                LocalChatRuntime.MNN_CPU to mnn,
                LocalChatRuntime.LLAMA_CPP to llama
            )
        )
        service.loadModel(
            "/models/first/config.json",
            LocalChatRuntime.MNN_CPU,
            LoadParams(nCtx = 2048, nThreads = 2)
        ).getOrThrow()

        mnn.nativeReleaseConfirmed = false
        mnn.nativeReleaseMessageValue = "native owner still alive"

        val failed = service.loadModel(
            "/models/second/model.gguf",
            LocalChatRuntime.LLAMA_CPP,
            LoadParams(nCtx = 2048, nThreads = 2)
        )

        assertTrue(failed.isFailure)
        assertTrue(failed.exceptionOrNull()?.message.orEmpty().contains("native owner still alive"))
        assertEquals("no replacement native load may run over an unreleased owner", 1, mnn.loadCalls)
        assertEquals("the new runtime must not be loaded", 0, llama.loadCalls)
        assertEquals("the previous runtime remains the active retry target", "mnn_cpu", service.stats.value.backend)
        assertFalse(service.stats.value.loaded)
        assertTrue(service.stats.value.lastError.orEmpty().contains("native owner still alive"))

        // Once the previous owner proves release, the same replacement request can proceed.
        mnn.nativeReleaseConfirmed = true
        val retry = service.loadModel(
            "/models/second/model.gguf",
            LocalChatRuntime.LLAMA_CPP,
            LoadParams(nCtx = 2048, nThreads = 2)
        ).getOrThrow()

        assertTrue(retry.loaded)
        assertEquals(1, llama.loadCalls)
        assertEquals("llama_cpp", service.stats.value.backend)
    }

    @Test
    fun throwingUnloadAlsoBlocksReplacementLoad() = runBlocking {
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        service.loadModel("/models/first/config.json", LocalChatRuntime.MNN_CPU).getOrThrow()
        runner.nativeReleaseConfirmed = false
        runner.unloadFailure = IllegalStateException("injected unload failure")

        // Same model path but a different load signature bypasses the idempotent MNN fast path and
        // reaches the unload boundary that must refuse the replacement.
        val failed = service.loadModel(
            "/models/first/config.json",
            LocalChatRuntime.MNN_CPU,
            LoadParams(nCtx = 4096, nThreads = 2)
        )

        assertTrue(failed.isFailure)
        val failure = failed.exceptionOrNull()?.message.orEmpty()
        assertTrue(
            "the refused replacement must carry a release-failure diagnostic: $failure",
            failure.contains("injected unload failure") ||
                failure.contains("release") ||
                failure.contains("释放") ||
                failure.contains("IllegalStateException")
        )
        assertEquals("the replacement load must not start", 1, runner.loadCalls)
        assertFalse(service.stats.value.loaded)
    }

    @Test
    fun truncatedLiteRtLmContainerIsRejectedBeforeNativeLoad() = runBlocking {
        val model = Files.createTempFile("truncated", ".litertlm").toFile()
        val bytes = ByteArray(64)
        "LITERTLM".toByteArray(Charsets.US_ASCII).copyInto(bytes)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(8, 1)
            putLong(24, 4_096L)
        }
        model.writeBytes(bytes)
        val liteRtRunner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.LITERT_LM)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(
                LocalChatRuntime.MNN_CPU to FakeLocalChatRunner(),
                LocalChatRuntime.LITERT_LM to liteRtRunner
            )
        )

        val result = service.loadModel(
            modelPath = model.absolutePath,
            runtime = LocalChatRuntime.LITERT_LM
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("文件头/结构无效"))
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("截断"))
        assertEquals(0, liteRtRunner.loadCalls)
    }

    @Test
    fun undeclaredMnnVisualComponentUsesTheNativeVisualLoadPolicy() {
        val bundle = Files.createTempDirectory("mnn-visual-load-policy").toFile()
        File(bundle, "config.json").writeText("""{"llm_model":"llm.mnn"}""")
        File(bundle, "visual.mnn").writeBytes(byteArrayOf(1))

        assertTrue(isMnnVisualProfileForLoad(bundle.absolutePath, "{}"))
        assertTrue(isMnnVisualProfileForLoad(bundle.absolutePath, """{"mmap":true}"""))
    }

    @Test
    fun textOnlyMnnBundleDoesNotEnableTheVisualLoadPolicy() {
        val bundle = Files.createTempDirectory("mnn-text-load-policy").toFile()
        File(bundle, "config.json").writeText("""{"llm_model":"llm.mnn"}""")

        assertFalse(isMnnVisualProfileForLoad(bundle.absolutePath, "{}"))
    }

    @Test
    fun generateErrorKeepsLegacyConstructorDefaults() {
        val stats = RuntimeStats()

        val error = GenerateEvent.Error("测试错误", stats)

        assertEquals("测试错误", error.message)
        assertEquals(stats, error.stats)
        assertEquals(null, error.code)
        assertTrue(error.changedFields.isEmpty())
        assertEquals(null, error.action)
    }

    @Test
    fun exactVerifiedQairtIdentityAllowsNormalHandleCreation() = runBlocking {
        val qairtRunner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.GENIEX_QAIRT)
        val bundle = qairtBundle(kvSpan = 4_095)
        val identity = QairtBundleRuntimeIdentity(
            bundleSha256 = "qwen3-vl-4b-bundle-sha",
            chipset = "SM8750P",
            runtimeFingerprint = "geniex-qairt/test-runtime"
        )
        val verificationStore = QairtExecutionVerificationStore(
            File(bundle, "qairt-verifications.json")
        )
        verificationStore.recordVerified(identity)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(
                LocalChatRuntime.MNN_CPU to FakeLocalChatRunner(),
                LocalChatRuntime.GENIEX_QAIRT to qairtRunner
            ),
            memorySnapshotProvider = { constrainedMemorySnapshot() },
            qairtVerificationStoreOverride = verificationStore,
            qairtIdentityProviderOverride = { requestedSha ->
                identity.takeIf { it.bundleSha256 == requestedSha }
            }
        )

        service.loadModel(
            modelPath = bundle.absolutePath,
            runtime = LocalChatRuntime.GENIEX_QAIRT,
            params = LoadParams(nCtx = 512, nThreads = 4),
            qairtBundleSha256 = identity.bundleSha256
        ).getOrThrow()

        assertEquals(1, qairtRunner.loadCalls)
        assertEquals(QairtExecutionAdmissionMode.VERIFIED_ALLOW, service.qairtExecutionAdmission?.mode)
    }

    @Test
    fun constrainedRamFullKvQairtGraphStillReachesNormalNativeLoad() = runBlocking {
        val mnnRunner = FakeLocalChatRunner()
        val qairtRunner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.GENIEX_QAIRT)
        val bundle = qairtBundle(kvSpan = 4_095)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(
                LocalChatRuntime.MNN_CPU to mnnRunner,
                LocalChatRuntime.GENIEX_QAIRT to qairtRunner
            ),
            memorySnapshotProvider = { constrainedMemorySnapshot() }
        )

        val result = service.loadModel(
            modelPath = bundle.absolutePath,
            runtime = LocalChatRuntime.GENIEX_QAIRT,
            params = LoadParams(nCtx = 512, nThreads = 4)
        )

        assertTrue(result.isSuccess)
        assertEquals(1, qairtRunner.loadCalls)
        assertEquals(QairtExecutionAdmissionMode.ISOLATED_DRY_RUN, service.qairtExecutionAdmission?.mode)
        assertTrue(service.qairtExecutionAdmission?.canAttempt == true)
    }

    @Test
    fun constrainedRamSegmentedQairtGraphStillReachesNormalNativeLoad() = runBlocking {
        val mnnRunner = FakeLocalChatRunner()
        val qairtRunner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.GENIEX_QAIRT)
        val bundle = qairtBundle(kvSpan = 1_023)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(
                LocalChatRuntime.MNN_CPU to mnnRunner,
                LocalChatRuntime.GENIEX_QAIRT to qairtRunner
            ),
            memorySnapshotProvider = { constrainedMemorySnapshot() }
        )

        val result = service.loadModel(
            modelPath = bundle.absolutePath,
            runtime = LocalChatRuntime.GENIEX_QAIRT,
            params = LoadParams(nCtx = 512, nThreads = 4)
        )

        assertTrue(result.isSuccess)
        assertEquals(1, qairtRunner.loadCalls)
        assertEquals(QairtExecutionAdmissionMode.ISOLATED_DRY_RUN, service.qairtExecutionAdmission?.mode)
    }

    @Test
    fun unknownDeviceMemoryRemainsAdvisoryForNormalQairtLoad() = runBlocking {
        val qairtRunner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.GENIEX_QAIRT)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(
                LocalChatRuntime.MNN_CPU to FakeLocalChatRunner(),
                LocalChatRuntime.GENIEX_QAIRT to qairtRunner
            ),
            memorySnapshotProvider = { MemorySnapshot() }
        )

        val result = service.loadModel(
            modelPath = qairtBundle(kvSpan = 1_023).absolutePath,
            runtime = LocalChatRuntime.GENIEX_QAIRT,
            params = LoadParams(nCtx = 512, nThreads = 4)
        )

        assertTrue(result.isSuccess)
        assertEquals(1, qairtRunner.loadCalls)
        assertEquals(QairtExecutionAdmissionMode.ISOLATED_DRY_RUN, service.qairtExecutionAdmission?.mode)
        assertTrue(service.qairtExecutionAdmission?.memoryAdvisory.orEmpty().contains("unavailable"))
    }

    @Test
    fun lowAvailableMemoryRemainsAdvisoryForNormalQairtLoad() = runBlocking {
        val qairtRunner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.GENIEX_QAIRT)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(
                LocalChatRuntime.MNN_CPU to FakeLocalChatRunner(),
                LocalChatRuntime.GENIEX_QAIRT to qairtRunner
            ),
            memorySnapshotProvider = {
                MemorySnapshot(
                    totalMemKb = 16L * 1024L * 1024L,
                    availMemKb = 1L * 1024L * 1024L
                )
            }
        )

        val result = service.loadModel(
            modelPath = qairtBundle(kvSpan = 1_023).absolutePath,
            runtime = LocalChatRuntime.GENIEX_QAIRT,
            params = LoadParams(nCtx = 512, nThreads = 4)
        )

        assertTrue(result.isSuccess)
        assertEquals(1, qairtRunner.loadCalls)
        assertEquals(QairtExecutionAdmissionMode.ISOLATED_DRY_RUN, service.qairtExecutionAdmission?.mode)
        assertTrue(service.qairtExecutionAdmission?.memoryAdvisory.orEmpty().contains("advisory native headroom"))
    }

    @Test
    fun failedLocalRuntimeLoadUnloadsRunnerAndLeavesExplicitErrorStats() = runBlocking {
        val runner = FakeLocalChatRunner(
            loadReturnCode = -202,
            statsJson = JSONObject()
                .put("backend", "mnn_cpu")
                .put("loaded", false)
                .put("loadFailureCode", "MCA_LOAD_RUNTIME_CONFIG_INVALID")
                .put("lastError", "bad config")
                .toString()
        )
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )

        val result = service.loadModel(
            modelPath = "/models/broken/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 6)
        )

        assertTrue(result.isFailure)
        val failure = result.exceptionOrNull() as NativeModelLoadFailure
        assertEquals(-202, failure.returnCode)
        assertEquals("MCA_LOAD_RUNTIME_CONFIG_INVALID", JSONObject(failure.failureStats).getString("loadFailureCode"))
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("Native loadModel failed: -202"))
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("bad config"))
        assertTrue(runner.requestStopCalls >= 2)
        assertTrue(runner.unloadCalls >= 2)
        assertEquals(1, runner.loadCalls)

        val stats = service.stats.value
        assertFalse(stats.loaded)
        assertEquals("mnn_cpu", stats.backend)
        assertEquals("/models/broken/config.json", stats.modelPath)
        assertEquals(32768, stats.nCtx)
        assertEquals(32768, stats.maxAllTokens)
        assertEquals(6, stats.nThreads)
        assertTrue(stats.lastError.orEmpty().contains("bad config"))
    }

    @Test
    fun mnnVisionGenerationReloadsSessionBeforeTheNextTextRequest() = runBlocking {
        val context = FakeContext()
        val image = File(context.cacheDir, "vision-smoke.png").apply {
            writeBytes(validPngBytes())
        }
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = context,
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )

        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()

        runner.enqueueGeneration("first turn")
        val visionEvents = service.streamChat(
            ChatRequest(
                messages = listOf(
                    ChatMessage(
                        role = Role.USER,
                        content = "describe",
                        imageAttachments = listOf(
                            ChatImageAttachment(
                                name = image.name,
                                uriString = image.absolutePath,
                                mimeType = "image/png"
                            )
                        )
                    )
                ),
                params = GenerationParams(
                    nCtx = 32768,
                    nPredict = 8,
                    nThreads = 4,
                    reasoningMode = ReasoningMode.OFF,
                    hideReasoning = true
                )
            )
        ).toList()

        assertTrue(visionEvents.any { it is GenerateEvent.Done })
        assertEquals(1, runner.loadCalls)

        runner.enqueueGeneration("second turn")
        val textEvents = service.streamChat(
            ChatRequest(
                messages = listOf(ChatMessage(Role.USER, "hello")),
                params = GenerationParams(
                    nCtx = 32768,
                    nPredict = 8,
                    nThreads = 4,
                    reasoningMode = ReasoningMode.OFF,
                    hideReasoning = true
                )
            )
        ).toList()

        assertTrue(textEvents.any { it is GenerateEvent.Done })
        assertEquals(2, runner.loadCalls)
        assertEquals(2, runner.unloadCalls)
        assertEquals(2, runner.beginCalls)
    }

    @Test
    fun visionPreparationReachesDebugAndRequestSinksWithoutAffectingInference() = runBlocking {
        val context = FakeContext()
        val image = File(context.cacheDir, "vision-diagnostic.png").apply {
            writeBytes(validPngBytes())
        }
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = context,
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        val debugDiagnostics = mutableListOf<Pair<String, JSONObject>>()
        val requestDiagnostics = mutableListOf<Pair<String, JSONObject>>()
        val previousDebugSink = LocalChatRunnerDebug.stageSink

        try {
            LocalChatRunnerDebug.stageSink = { stage, details ->
                debugDiagnostics += stage to JSONObject(details.toString())
            }
            service.loadModel(
                modelPath = "/models/qwen/config.json",
                runtime = LocalChatRuntime.MNN_CPU,
                params = LoadParams(nCtx = 32768, nThreads = 4)
            ).getOrThrow()
            runner.enqueueGeneration("vision response")

            val events = service.streamChat(
                ChatRequest(
                    messages = listOf(
                        ChatMessage(
                            role = Role.USER,
                            content = "describe",
                            imageAttachments = listOf(
                                ChatImageAttachment(
                                    name = image.name,
                                    uriString = image.absolutePath,
                                    mimeType = "image/png"
                                )
                            )
                        )
                    ),
                    params = testGenerationParams()
                ),
                LocalChatExecutionContext(
                    requestId = "ui-vision-diagnostic",
                    visionDiagnosticSink = { stage, details ->
                        requestDiagnostics += stage to JSONObject(details.toString())
                        details.put("requestSinkMutation", true)
                        error("observer failures must not affect inference")
                    }
                )
            ).toList()

            assertTrue(events.any { it is GenerateEvent.Done })
            val debugPrepared = debugDiagnostics.single { it.first == "local_vision_input_prepared" }.second
            val requestPrepared = requestDiagnostics.single { it.first == "local_vision_input_prepared" }.second
            assertEquals(debugPrepared.getString("inputSha256"), requestPrepared.getString("inputSha256"))
            assertEquals("prepared", requestPrepared.getString("status"))
            assertEquals("passthrough", requestPrepared.getString("preprocessing"))
            assertFalse(requestPrepared.has("attachmentName"))
            assertFalse(requestPrepared.has("nativeReadablePath"))
            assertFalse(debugPrepared.has("requestSinkMutation"))
        } finally {
            LocalChatRunnerDebug.stageSink = previousDebugSink
        }
    }

    @Test
    fun visionPreparationFailureEmitsRequestDiagnosticSkipsNativeBeginAndKeepsSessionReusable() = runBlocking {
        val context = FakeContext()
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = context,
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        val requestDiagnostics = mutableListOf<Pair<String, JSONObject>>()
        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()

        val failedEvents = service.streamChat(
            ChatRequest(
                messages = listOf(
                    ChatMessage(
                        role = Role.USER,
                        content = "describe",
                        imageAttachments = listOf(
                            ChatImageAttachment(
                                name = "missing.png",
                                uriString = File(context.cacheDir, "missing-vision-input.png").absolutePath,
                                mimeType = "image/png"
                            )
                        )
                    )
                ),
                params = testGenerationParams()
            ),
            LocalChatExecutionContext(
                requestId = "ui-missing-vision",
                visionDiagnosticSink = { stage, details ->
                    requestDiagnostics += stage to JSONObject(details.toString())
                    error("observer failures must not replace preparation errors")
                }
            )
        ).toList()

        assertTrue(
            failedEvents.any {
                it is GenerateEvent.Error && it.message.contains("本地图片预处理失败")
            }
        )
        assertEquals(0, runner.beginCalls)
        val failure = requestDiagnostics.single { it.first == "local_vision_input_prepare_failed" }.second
        assertEquals("failed", failure.getString("status"))
        assertEquals("not_started", failure.getString("preprocessing"))
        assertFalse(failure.has("inputSha256"))
        assertFalse(failure.has("errorType"))

        runner.enqueueGeneration("text recovery")
        assertTrue(service.streamChat(textRequest()).toList().any { it is GenerateEvent.Done })
        assertEquals(1, runner.loadCalls)
        assertEquals(1, runner.beginCalls)
    }

    @Test
    fun mnnTextGenerationReusesLoadedSessionForTheFollowingTextRequest() = runBlocking {
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()

        runner.enqueueGeneration("first text")
        assertTrue(service.streamChat(textRequest()).toList().any { it is GenerateEvent.Done })
        assertEquals(1, runner.loadCalls)

        runner.enqueueGeneration("second text")
        assertTrue(service.streamChat(textRequest()).toList().any { it is GenerateEvent.Done })

        assertEquals(1, runner.loadCalls)
        assertEquals(2, runner.beginCalls)
        assertEquals(1, runner.unloadCalls)
    }

    @Test
    fun systemOnlyRequestOverExactContextBudgetFailsBeforeNativeGeneration() = runBlocking {
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 512, nThreads = 4)
        ).getOrThrow()

        val events = service.streamChat(
            ChatRequest(
                messages = listOf(ChatMessage(Role.SYSTEM, "system ".repeat(600))),
                params = GenerationParams(
                    nCtx = 512,
                    nPredict = 8,
                    nThreads = 4,
                    systemPrompt = "",
                    reasoningMode = ReasoningMode.OFF,
                    hideReasoning = true
                )
            )
        ).toList()

        assertTrue(events.any { it is GenerateEvent.Error && it.message.contains("系统提示") })
        assertEquals(0, runner.beginCalls)
    }

    @Test
    fun oversizedLatestUserInputFailsBeforeNativeGeneration() = runBlocking {
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 512, nThreads = 4)
        ).getOrThrow()

        val events = service.streamChat(
            request = ChatRequest(
                messages = listOf(ChatMessage(Role.USER, "\u4e2d".repeat(400))),
                params = GenerationParams(
                    nCtx = 512,
                    nPredict = 8,
                    nThreads = 4,
                    systemPrompt = "",
                    reasoningMode = ReasoningMode.OFF,
                    hideReasoning = true
                )
            ),
            executionContext = LocalChatExecutionContext(includeDeviceClockContext = false)
        ).toList()

        val error = events.filterIsInstance<GenerateEvent.Error>().single()
        assertTrue(error.message.contains("\u5f53\u524d\u8f93\u5165"))
        assertEquals("context_length_exceeded", error.code)
        assertEquals(0, runner.beginCalls)
    }

    @Test
    fun oversizedHistoryIsTrimmedBeforeNativeGenerationAndKeepsLatestUserInput() = runBlocking {
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 512, nThreads = 4)
        ).getOrThrow()
        val historicalInput = "old-history:" + "a".repeat(3_000)
        val latestInput = "latest user input"
        runner.enqueueGeneration("done")

        val events = service.streamChat(
            request = ChatRequest(
                messages = listOf(
                    ChatMessage(Role.USER, historicalInput),
                    ChatMessage(Role.ASSISTANT, "old answer"),
                    ChatMessage(Role.USER, latestInput)
                ),
                params = GenerationParams(
                    nCtx = 512,
                    nPredict = 8,
                    nThreads = 4,
                    systemPrompt = "",
                    reasoningMode = ReasoningMode.OFF,
                    hideReasoning = true
                )
            ),
            executionContext = LocalChatExecutionContext(includeDeviceClockContext = false)
        ).toList()

        assertTrue(events.any { it is GenerateEvent.Done })
        assertEquals(1, runner.beginCalls)
        assertFalse(runner.lastMessagesJson.contains("old-history:"))
        assertTrue(runner.lastMessagesJson.contains(latestInput))
    }

    @Test
    fun gemma4TextIsolationRefreshesBeforeTheFollowingSuccessfulTextRequest() = runBlocking {
        val bundle = Files.createTempDirectory("gemma4-mnn-text-isolation").toFile()
        File(bundle, "config.json").writeText(
            """{"is_visual":false,"llm_config":"llm_config.json"}"""
        )
        File(bundle, "llm_config.json").writeText(
            """{"model_type":"gemma4","is_visual":false}"""
        )
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        service.loadModel(
            modelPath = bundle.absolutePath,
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()

        runner.enqueueGeneration("first text")
        assertTrue(service.streamChat(textRequest()).toList().any { it is GenerateEvent.Done })
        assertEquals(1, runner.loadCalls)

        runner.enqueueGeneration("second text")
        assertTrue(service.streamChat(textRequest()).toList().any { it is GenerateEvent.Done })

        assertEquals(2, runner.loadCalls)
        assertEquals(2, runner.beginCalls)
        assertEquals(2, runner.unloadCalls)
    }

    @Test
    fun repeatedHealthyMnnLoadForTheSameModelIsIdempotent() = runBlocking {
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        val params = LoadParams(nCtx = 32768, nThreads = 4)

        service.loadModel(
            modelPath = "/models/gemma/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = params
        ).getOrThrow()
        val reused = service.loadModel(
            modelPath = "/models/gemma/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = params
        ).getOrThrow()

        assertTrue(reused.loaded)
        assertEquals(1, runner.loadCalls)
        // The first load clears the initially selected default runner. The
        // second identical request must not tear down the active MNN session.
        assertEquals(1, runner.unloadCalls)
    }

    @Test
    fun downstreamChunkCollectorFailurePropagatesWithoutSecondFlowEmission() = runBlocking {
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()
        runner.enqueueGeneration("visible answer")

        val downstreamFailure = IllegalStateException("collector stopped")
        var thrown: Throwable? = null
        try {
            service.streamChat(textRequest()).collect { event ->
                if (event is GenerateEvent.Chunk) throw downstreamFailure
            }
        } catch (error: Throwable) {
            thrown = error
        }

        assertTrue(thrown === downstreamFailure)
        assertFalse(thrown?.message.orEmpty().contains("Flow exception transparency is violated"))
        assertTrue(runner.requestStopCalls > 0)
    }

    @Test
    fun mnnEmptyVisibleOutputIsReportedAsGenerationErrorAndRefreshesBeforeRetry() = runBlocking {
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()

        val emptyEvents = service.streamChat(textRequest()).toList()
        assertTrue(
            emptyEvents.any {
                it is GenerateEvent.Error && it.message.contains("没有生成可见正文")
            }
        )
        assertFalse(emptyEvents.any { it is GenerateEvent.Done })

        runner.enqueueGeneration("recovered text")
        assertTrue(service.streamChat(textRequest()).toList().any { it is GenerateEvent.Done })
        assertEquals(2, runner.loadCalls)
        assertEquals(2, runner.beginCalls)
    }

    @Test
    fun interruptedMnnNativeTurnRefreshesBeforeTheFollowingRequest() = runBlocking {
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()

        runner.setGenerationStopReason("stop_requested")
        runner.enqueueGeneration("partial answer")
        assertTrue(service.streamChat(textRequest()).toList().any { it is GenerateEvent.Done })
        assertEquals(1, runner.loadCalls)

        runner.setGenerationStopReason(null)
        runner.enqueueGeneration("recovered answer")
        assertTrue(service.streamChat(textRequest()).toList().any { it is GenerateEvent.Done })

        assertEquals(2, runner.loadCalls)
        assertEquals(2, runner.beginCalls)
        assertTrue(runner.unloadCalls >= 2)
    }

    @Test
    fun repeatedMnnVisionGenerationReloadsSessionBeforeNativeBeginCompletion() = runBlocking {
        val context = FakeContext()
        val image = File(context.cacheDir, "vision-smoke.png").apply {
            writeBytes(validPngBytes())
        }
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = context,
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        val visionRequest = ChatRequest(
            messages = listOf(
                ChatMessage(
                    role = Role.USER,
                    content = "describe",
                    imageAttachments = listOf(
                        ChatImageAttachment(
                            name = image.name,
                            uriString = image.absolutePath,
                            mimeType = "image/png"
                        )
                    )
                )
            ),
            params = GenerationParams(
                nCtx = 32768,
                nPredict = 8,
                nThreads = 4,
                reasoningMode = ReasoningMode.OFF,
                hideReasoning = true
            )
        )

        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()

        runner.enqueueGeneration("first vision")
        val firstEvents = service.streamChat(visionRequest).toList()

        assertTrue(firstEvents.any { it is GenerateEvent.Done })
        assertEquals(1, runner.beginCalls)

        runner.enqueueGeneration("second vision")
        val secondEvents = service.streamChat(visionRequest).toList()

        assertTrue(secondEvents.any { it is GenerateEvent.Done })
        assertEquals(2, runner.beginCalls)
        assertEquals(2, runner.loadCalls)
        assertEquals(2, runner.unloadCalls)
    }

    @Test
    fun mnnVisionBeginUsesContiguousImageTagsBeforeUserText() = runBlocking {
        val context = FakeContext()
        val firstImage = File(context.cacheDir, "first-vision.png").apply {
            writeBytes(validPngBytes())
        }
        val secondImage = File(context.cacheDir, "second-vision.png").apply {
            writeBytes(validPngBytes(distinct = true))
        }
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = context,
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )
        val request = ChatRequest(
            messages = listOf(
                ChatMessage(
                    role = Role.USER,
                    content = "describe both",
                    imageAttachments = listOf(
                        ChatImageAttachment(
                            name = firstImage.name,
                            uriString = firstImage.absolutePath,
                            mimeType = "image/png"
                        ),
                        ChatImageAttachment(
                            name = secondImage.name,
                            uriString = secondImage.absolutePath,
                            mimeType = "image/png"
                        )
                    )
                )
            ),
            params = testGenerationParams()
        )

        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()
        runner.enqueueGeneration("vision response")

        assertTrue(service.streamChat(request).toList().any { it is GenerateEvent.Done })
        val content = JSONArray(runner.lastMessagesJson)
            .userMessage()
            .getString("content")

        assertEquals(
            "<img>${firstImage.absolutePath}</img><img>${secondImage.absolutePath}</img>describe both",
            content
        )
        assertFalse(content.contains("</img>\n"))
    }

    @Test
    fun nonMnnVisionBeginKeepsOpenAiTextFirstParts() = runBlocking {
        val context = FakeContext()
        val image = File(context.cacheDir, "llama-vision.png").apply {
            writeBytes(validPngBytes())
        }
        val mnnRunner = FakeLocalChatRunner()
        val llamaRunner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.LLAMA_CPP)
        val service = McaInferenceService(
            context = context,
            runners = mapOf(
                LocalChatRuntime.MNN_CPU to mnnRunner,
                LocalChatRuntime.LLAMA_CPP to llamaRunner
            )
        )
        val request = ChatRequest(
            messages = listOf(
                ChatMessage(
                    role = Role.USER,
                    content = "describe",
                    imageAttachments = listOf(
                        ChatImageAttachment(
                            name = image.name,
                            uriString = image.absolutePath,
                            mimeType = "image/png"
                        )
                    )
                )
            ),
            params = testGenerationParams()
        )

        service.loadModel(
            modelPath = "/models/minicpm/model.gguf",
            runtime = LocalChatRuntime.LLAMA_CPP,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()
        llamaRunner.enqueueGeneration("vision response")

        assertTrue(service.streamChat(request).toList().any { it is GenerateEvent.Done })
        val content = JSONArray(llamaRunner.lastMessagesJson)
            .userMessage()
            .getJSONArray("content")

        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertEquals("describe", content.getJSONObject(0).getString("text"))
        assertEquals("image_url", content.getJSONObject(1).getString("type"))
    }

    @Test
    fun llamaLoadSignatureMismatchReloadsCommittedProfileAndRetriesOnlyOnce() = runBlocking {
        val context = FakeContext()
        val runner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.LLAMA_CPP)
        val service = McaInferenceService(
            context = context,
            runners = mapOf(LocalChatRuntime.LLAMA_CPP to runner),
            installationScopeId = "test-installation"
        )
        service.loadModel(
            modelPath = "/models/llama/model.gguf",
            runtime = LocalChatRuntime.LLAMA_CPP,
            params = LoadParams(nCtx = 4096, nThreads = 4)
        ).getOrThrow()
        runner.enqueueBeginReturnCodes(-11, 0)
        runner.enqueueGeneration("recovered")

        val events = service.streamChat(
            ChatRequest(
                messages = listOf(ChatMessage(Role.USER, "hello")),
                params = GenerationParams(
                    nCtx = 4096,
                    nThreads = 4,
                    nPredict = 32,
                    advancedJson = "{\"future_native\":true}"
                )
            ),
            LocalChatExecutionContext(requestId = "llama-recovery-1")
        ).toList()

        assertTrue(events.any { it is GenerateEvent.Done })
        assertEquals(2, runner.loadCalls)
        assertEquals(2, runner.beginCalls)
        val retryParams = JSONObject(runner.lastBeginParamsJson)
        assertFalse(retryParams.has("n_ctx"))
        assertFalse(retryParams.has("n_batch"))
        assertFalse(retryParams.has("advanced_json"))
        assertFalse(retryParams.has("future_native"))
        assertEquals(4, retryParams.getInt("n_threads"))
    }

    @Test
    fun isolatedWorkerLossRestoresTheExactLoadedSessionBeforeTheNextTurn() = runBlocking {
        val runner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.LLAMA_CPP)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.LLAMA_CPP to runner),
            installationScopeId = "test-installation"
        )
        service.loadModel(
            modelPath = "/models/worker-recovery/model.gguf",
            runtime = LocalChatRuntime.LLAMA_CPP,
            params = LoadParams(nCtx = 4096, nThreads = 4)
        ).getOrThrow()
        runner.simulateWorkerSessionLoss()
        runner.enqueueGeneration("recovered after worker loss")

        val events = service.streamChat(
            ChatRequest(
                messages = listOf(ChatMessage(Role.USER, "continue")),
                params = GenerationParams(
                    nCtx = 4096,
                    nPredict = 8,
                    nThreads = 4,
                    reasoningMode = ReasoningMode.OFF,
                    hideReasoning = true
                )
            )
        ).toList()

        assertTrue(events.any { event ->
            event is GenerateEvent.Phase && event.phase == GenerationPhase.LOAD
        })
        assertTrue(events.any { it is GenerateEvent.Done })
        assertEquals(2, runner.loadCalls)
        assertTrue(service.stats.value.loaded)
        assertEquals(null, service.stats.value.lastError)
    }

    @Test
    fun acceleratedWorkerTimeoutRequiresExplicitReloadInsteadOfRetryingTheSameBackend() = runBlocking {
        val message = "MNN OpenCL 未在限定时间内完成，请显式重新加载或选择 CPU。"
        val runner = FakeLocalChatRunner(
            runnerRuntime = LocalChatRuntime.MNN_CPU,
            recoveryPolicy = LocalChatSessionRecoveryPolicy.EXPLICIT_RELOAD_REQUIRED,
            recoveryMessage = message
        )
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner),
            installationScopeId = "test-installation"
        )
        service.loadModel(
            modelPath = "/models/mnn-opencl/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 4096, nThreads = 4)
        ).getOrThrow()
        runner.simulateWorkerSessionLoss()

        val events = service.streamChat(simpleWorkerRecoveryRequest()).toList()

        val error = events.single() as GenerateEvent.Error
        assertEquals(message, error.message)
        assertFalse(events.any { it is GenerateEvent.Done })
        assertFalse(events.any { it is GenerateEvent.Phase && it.phase == GenerationPhase.LOAD })
        assertEquals(1, runner.loadCalls)
        assertEquals(0, runner.beginCalls)
        assertFalse(service.stats.value.loaded)
        assertEquals(message, service.stats.value.lastError)
    }

    @Test
    fun thrownWorkerReloadIsCoherentAndRetriesOnTheNextTurn() = runBlocking {
        val runner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.LLAMA_CPP)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.LLAMA_CPP to runner),
            installationScopeId = "test-installation"
        )
        service.loadModel(
            modelPath = "/models/worker-recovery/model.gguf",
            runtime = LocalChatRuntime.LLAMA_CPP,
            params = LoadParams(nCtx = 4096, nThreads = 4)
        ).getOrThrow()
        runner.simulateWorkerSessionLoss()
        runner.loadFailure = IllegalStateException("binder died during reload")

        val failed = service.streamChat(simpleWorkerRecoveryRequest()).toList()

        assertTrue(failed.last() is GenerateEvent.Error)
        assertFalse(service.stats.value.loaded)
        assertTrue(service.stats.value.lastError.orEmpty().contains("binder died"))
        assertEquals(2, runner.loadCalls)

        runner.loadFailure = null
        runner.enqueueGeneration("recovered after retry")
        val recovered = service.streamChat(simpleWorkerRecoveryRequest()).toList()

        assertTrue(recovered.last() is GenerateEvent.Done)
        assertTrue(service.stats.value.loaded)
        assertEquals(3, runner.loadCalls)
    }

    @Test
    fun cancelledWorkerReloadCleansUpAndRemainsRetryable() = runBlocking {
        val runner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.LLAMA_CPP)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.LLAMA_CPP to runner),
            installationScopeId = "test-installation"
        )
        service.loadModel(
            modelPath = "/models/worker-recovery/model.gguf",
            runtime = LocalChatRuntime.LLAMA_CPP,
            params = LoadParams(nCtx = 4096, nThreads = 4)
        ).getOrThrow()
        runner.simulateWorkerSessionLoss()
        runner.loadFailure = kotlinx.coroutines.CancellationException("reload cancelled")

        var cancelled = false
        try {
            service.streamChat(simpleWorkerRecoveryRequest()).toList()
        } catch (_: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
        assertFalse(service.stats.value.loaded)

        runner.loadFailure = null
        runner.enqueueGeneration("recovered after cancellation")
        assertTrue(service.streamChat(simpleWorkerRecoveryRequest()).toList().last() is GenerateEvent.Done)
        assertEquals(3, runner.loadCalls)
    }

    @Test
    fun repeatedLlamaLoadSignatureMismatchDoesNotEnterReloadLoop() = runBlocking {
        val runner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.LLAMA_CPP)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.LLAMA_CPP to runner),
            installationScopeId = "test-installation"
        )
        service.loadModel(
            modelPath = "/models/llama/model.gguf",
            runtime = LocalChatRuntime.LLAMA_CPP,
            params = LoadParams(nCtx = 4096, nThreads = 4)
        ).getOrThrow()
        runner.enqueueBeginReturnCodes(-11, -11, 0)

        val events = service.streamChat(
            ChatRequest(
                messages = listOf(ChatMessage(Role.USER, "hello")),
                params = GenerationParams(nCtx = 4096, nThreads = 4, nPredict = 32)
            ),
            LocalChatExecutionContext(requestId = "llama-recovery-2")
        ).toList()

        assertTrue(events.any { it is GenerateEvent.Error })
        assertEquals(2, runner.loadCalls)
        assertEquals(2, runner.beginCalls)
    }

    @Test
    fun failedMnnVisionBeginReloadsSessionBeforeNextRequest() = runBlocking {
        val context = FakeContext()
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = context,
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )

        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()

        runner.beginReturnCode = -91
        val failedEvents = service.streamChat(visionRequest(context)).toList()

        assertTrue(failedEvents.any { it is GenerateEvent.Error })
        assertEquals(1, runner.loadCalls)

        runner.beginReturnCode = 0
        runner.enqueueGeneration("recovered")
        val recoveredEvents = service.streamChat(textRequest()).toList()

        assertTrue(recoveredEvents.any { it is GenerateEvent.Done })
        assertEquals(2, runner.loadCalls)
        assertEquals(2, runner.beginCalls)
        assertTrue(runner.unloadCalls >= 2)
    }

    @Test
    fun throwingMnnVisionBeginReloadsSessionBeforeNextRequest() = runBlocking {
        val context = FakeContext()
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = context,
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner)
        )

        service.loadModel(
            modelPath = "/models/qwen/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 32768, nThreads = 4)
        ).getOrThrow()

        runner.beginFailure = IllegalStateException("vision begin crashed")
        val failedEvents = service.streamChat(visionRequest(context)).toList()

        assertTrue(failedEvents.any { it is GenerateEvent.Error && it.message.contains("vision begin crashed") })
        assertEquals(1, runner.loadCalls)

        runner.beginFailure = null
        runner.enqueueGeneration("recovered")
        val recoveredEvents = service.streamChat(textRequest()).toList()

        assertTrue(recoveredEvents.any { it is GenerateEvent.Done })
        assertEquals(2, runner.loadCalls)
        assertEquals(2, runner.beginCalls)
        assertTrue(runner.unloadCalls >= 2)
    }

    @Test
    fun qairtWorkerLossRestoresTheExactLoadedSessionBeforeTheNextTurn() = runBlocking {
        val runner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.GENIEX_QAIRT)
        val bundle = qairtBundle(kvSpan = 1_023)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(
                LocalChatRuntime.MNN_CPU to FakeLocalChatRunner(),
                LocalChatRuntime.GENIEX_QAIRT to runner
            ),
            memorySnapshotProvider = { generousMemorySnapshot() },
            installationScopeId = "test-installation"
        )
        service.loadModel(
            modelPath = bundle.absolutePath,
            runtime = LocalChatRuntime.GENIEX_QAIRT,
            params = LoadParams(nCtx = 4096, nThreads = 4)
        ).getOrThrow()
        runner.simulateWorkerSessionLoss()
        runner.enqueueGeneration("recovered QAIRT session")

        val events = service.streamChat(simpleWorkerRecoveryRequest()).toList()

        assertTrue(events.any { event ->
            event is GenerateEvent.Phase && event.phase == GenerationPhase.LOAD
        })
        assertTrue(events.any { it is GenerateEvent.Done })
        assertEquals(2, runner.loadCalls)
        assertTrue(service.stats.value.loaded)
    }

    @Test
    fun qairtSessionSupportsConsecutiveRequestsAndShutdownReleasesEveryRunner() = runBlocking {
        val mnnRunner = FakeLocalChatRunner()
        val qairtRunner = FakeLocalChatRunner(runnerRuntime = LocalChatRuntime.GENIEX_QAIRT)
        val bundle = qairtBundle(kvSpan = 1_023)
        val identity = QairtBundleRuntimeIdentity(
            bundleSha256 = "verified-qairt-session",
            chipset = "SM8750P",
            runtimeFingerprint = "geniex-qairt/test-runtime"
        )
        val verificationStore = QairtExecutionVerificationStore(File(bundle, "verifications.json"))
        verificationStore.recordVerified(identity)
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(
                LocalChatRuntime.MNN_CPU to mnnRunner,
                LocalChatRuntime.GENIEX_QAIRT to qairtRunner
            ),
            memorySnapshotProvider = { generousMemorySnapshot() },
            qairtVerificationStoreOverride = verificationStore,
            qairtIdentityProviderOverride = { requested -> identity.takeIf { it.bundleSha256 == requested } }
        )
        val request = ChatRequest(
            messages = listOf(ChatMessage(Role.USER, "describe the image")),
            params = GenerationParams(
                nCtx = 32768,
                nPredict = 8,
                nThreads = 4,
                reasoningMode = ReasoningMode.OFF,
                hideReasoning = true
            )
        )

        service.loadModel(
            modelPath = bundle.absolutePath,
            runtime = LocalChatRuntime.GENIEX_QAIRT,
            params = LoadParams(nCtx = 32768, nThreads = 4),
            qairtBundleSha256 = identity.bundleSha256
        ).getOrThrow()

        qairtRunner.enqueueGeneration("first response")
        assertTrue(service.streamChat(request).toList().any { it is GenerateEvent.Done })
        qairtRunner.enqueueGeneration("second response")
        assertTrue(service.streamChat(request).toList().any { it is GenerateEvent.Done })

        assertEquals(1, qairtRunner.loadCalls)
        assertEquals(2, qairtRunner.beginCalls)
        assertEquals(0, qairtRunner.unloadCalls)

        service.shutdown()

        assertEquals(1, qairtRunner.shutdownCalls)
        assertEquals(1, mnnRunner.shutdownCalls)
        assertFalse(service.stats.value.loaded)
        assertTrue(service.parameterSignatureSnapshot()?.active == null)
    }

    @Test
    fun persistedExecutionProfileIsLoadedWithItsStableIdAndRevision() = runBlocking {
        val identity = ModelRuntimeIdentity(
            modelId = "persisted-model",
            artifactFingerprint = "sha256:persisted-model",
            runtime = LocalChatRuntime.MNN_CPU,
            runtimeVersion = "mnn-test",
            nativeLibrarySha256 = "native-test",
            installationScopeId = "installation-test"
        )
        val coordinator = ParameterCoordinator()
        val profile = coordinator.resolveProfile(
            identity,
            "{\"n_ctx\":4096,\"n_threads\":4}",
            profileId = "persisted-profile",
            revision = 7
        ).profile
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner),
            parameterCoordinator = coordinator
        )

        service.loadModel(
            modelPath = "/models/persisted/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 9999, nThreads = 2),
            runtimeIdentity = identity,
            executionProfile = profile
        ).getOrThrow()

        assertEquals("persisted-profile", service.activeExecutionProfile()?.profileId)
        assertEquals(7L, service.activeExecutionProfile()?.revision)
        assertEquals(4096, service.stats.value.nCtx)
        assertEquals(4, service.stats.value.nThreads)
    }

    @Test
    fun parameterPreflightRejectionEmitsStructuredChineseError() = runBlocking {
        val identity = ModelRuntimeIdentity(
            modelId = "structured-preflight-model",
            artifactFingerprint = "sha256:structured-preflight-model",
            runtime = LocalChatRuntime.MNN_CPU,
            runtimeVersion = "mnn-test",
            nativeLibrarySha256 = "native-test",
            installationScopeId = "installation-test"
        )
        val coordinator = ParameterCoordinator()
        val profile = coordinator.resolveProfile(
            identity = identity,
            requestedParamsJson = "{\"n_ctx\":4096,\"n_threads\":4}",
            profileId = "structured-preflight-profile"
        ).profile
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner),
            parameterCoordinator = coordinator
        )
        service.loadModel(
            modelPath = "/models/structured-preflight/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 4096, nThreads = 4),
            runtimeIdentity = identity,
            executionProfile = profile
        ).getOrThrow()

        val events = service.streamChat(
            ChatRequest(
                messages = listOf(ChatMessage(Role.USER, "hello")),
                params = GenerationParams(
                    nCtx = 8192,
                    nPredict = 8,
                    nThreads = 4,
                    reasoningMode = ReasoningMode.OFF,
                    hideReasoning = true
                )
            )
        ).toList()

        val error = events.filterIsInstance<GenerateEvent.Error>().single()
        assertEquals("model_reload_required", error.code)
        assertEquals(setOf("n_ctx"), error.changedFields)
        assertEquals("apply_and_reload", error.action)
        assertEquals(
            "本次请求修改了需要重新加载模型的参数，请先应用参数并重新加载模型。",
            error.message
        )
        assertEquals(error.message, error.stats.lastError)
        assertFalse(error.message.contains("changed_fields"))
        assertFalse(error.message.contains("Load-bound"))
        assertEquals(0, runner.beginCalls)
        assertFalse(events.any { it is GenerateEvent.Done })
    }

    @Test
    fun consecutiveMnnModelLoadsDoNotLeakPreviousIdentityRuntimeOverride() = runBlocking {
        val firstIdentity = ModelRuntimeIdentity(
            modelId = "first-mnn-model",
            artifactFingerprint = "sha256:first-mnn-model",
            runtime = LocalChatRuntime.MNN_CPU,
            runtimeVersion = "mnn-test",
            nativeLibrarySha256 = "native-test",
            installationScopeId = "installation-test"
        )
        val secondIdentity = firstIdentity.copy(
            modelId = "second-mnn-model",
            artifactFingerprint = "sha256:second-mnn-model"
        )
        val coordinator = ParameterCoordinator()
        val firstProfile = coordinator.resolveProfile(
            firstIdentity,
            "{\"n_ctx\":4096,\"n_threads\":4}",
            profileId = "first-mnn-profile"
        ).profile
        val secondProfile = coordinator.resolveProfile(
            secondIdentity,
            "{\"n_ctx\":8192,\"n_threads\":6}",
            profileId = "second-mnn-profile"
        ).profile
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner),
            parameterCoordinator = coordinator
        )

        service.loadModel(
            modelPath = "/models/first-mnn/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 4096, nThreads = 4),
            runtimeIdentity = firstIdentity,
            executionProfile = firstProfile
        ).getOrThrow()
        coordinator.setRuntimeOverride(CanonicalParameterSet.of(mapOf("n_threads" to 2)))
        assertFalse(requireNotNull(service.parameterSignatureSnapshot()).override.isNone)

        val secondLoad = service.loadModel(
            modelPath = "/models/second-mnn/config.json",
            runtime = LocalChatRuntime.MNN_CPU,
            params = LoadParams(nCtx = 8192, nThreads = 6),
            runtimeIdentity = secondIdentity,
            executionProfile = secondProfile
        ).getOrThrow()

        assertTrue(secondLoad.loaded)
        assertEquals(2, runner.loadCalls)
        val signatures = requireNotNull(service.parameterSignatureSnapshot())
        val secondIdentityHash = secondIdentity.identityHash
        assertEquals(secondIdentityHash, signatures.desired.identityHash)
        assertEquals(secondIdentityHash, signatures.resolved.identityHash)
        assertEquals(secondIdentityHash, signatures.active?.identityHash)
        assertEquals(secondIdentityHash, signatures.committed.identityHash)
        assertEquals(secondIdentityHash, signatures.override.identityHash)
        assertEquals(secondIdentityHash, signatures.effective?.identityHash)
        assertTrue(signatures.override.isNone)
    }

    @Test
    fun authorizedPendingProfileCommitsBeforeDoneAndUsesExactCandidateSignatures() = runBlocking {
        val identity = ModelRuntimeIdentity(
            modelId = "transaction-model",
            artifactFingerprint = "sha256:transaction-model",
            runtime = LocalChatRuntime.MNN_CPU,
            runtimeVersion = "mnn-test",
            nativeLibrarySha256 = "native-test",
            installationScopeId = "installation-test"
        )
        val coordinator = ParameterCoordinator()
        val active = coordinator.resolveProfile(identity, "{\"n_ctx\":4096,\"n_threads\":4}", profileId = "active").profile
        val candidate = coordinator.resolveProfile(identity, "{\"n_ctx\":8192,\"n_threads\":4}", profileId = "candidate", revision = 2).profile
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner),
            parameterCoordinator = coordinator
        )
        service.loadModel(
            "/models/transaction/config.json",
            LocalChatRuntime.MNN_CPU,
            LoadParams(nCtx = 4096, nThreads = 4),
            runtimeIdentity = identity,
            executionProfile = active
        ).getOrThrow()
        val authorization = service.stagePendingExecutionProfile("tx-candidate", candidate, "active")
        runner.enqueueGeneration("candidate answer")

        val request = ChatRequest(
            messages = listOf(ChatMessage(Role.USER, "hello")),
            params = GenerationParams(nCtx = 8192, nPredict = 8, nThreads = 4, reasoningMode = ReasoningMode.OFF, hideReasoning = true)
        )
        val events = service.streamChat(
            request,
            LocalChatExecutionContext(requestId = "candidate-request", loadAuthorization = authorization)
        ).toList()

        assertTrue(events.any { it is GenerateEvent.Done })
        assertEquals("candidate", service.activeExecutionProfile()?.profileId)
        assertEquals(2L, service.activeExecutionProfile()?.revision)
        assertEquals(2, runner.loadCalls)
        assertEquals(candidate.committedExecutionSignature.digest, service.parameterSignatureSnapshot()?.committed?.digest)
    }

    @Test
    fun failedPendingProfileHasOneBoundedRollbackToCommittedProfile() = runBlocking {
        val identity = ModelRuntimeIdentity(
            modelId = "rollback-model",
            artifactFingerprint = "sha256:rollback-model",
            runtime = LocalChatRuntime.MNN_CPU,
            runtimeVersion = "mnn-test",
            nativeLibrarySha256 = "native-test",
            installationScopeId = "installation-test"
        )
        val coordinator = ParameterCoordinator()
        val active = coordinator.resolveProfile(identity, "{\"n_ctx\":4096,\"n_threads\":4}", profileId = "active").profile
        val candidate = coordinator.resolveProfile(identity, "{\"n_ctx\":8192,\"n_threads\":4}", profileId = "candidate").profile
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner),
            parameterCoordinator = coordinator
        )
        service.loadModel(
            "/models/rollback/config.json",
            LocalChatRuntime.MNN_CPU,
            LoadParams(nCtx = 4096, nThreads = 4),
            runtimeIdentity = identity,
            executionProfile = active
        ).getOrThrow()
        val authorization = service.stagePendingExecutionProfile("tx-rollback", candidate, "active")

        val events = service.streamChat(
            ChatRequest(
                messages = listOf(ChatMessage(Role.USER, "hello")),
                params = GenerationParams(nCtx = 8192, nPredict = 8, nThreads = 4, reasoningMode = ReasoningMode.OFF, hideReasoning = true)
            ),
            LocalChatExecutionContext(requestId = "rollback-request", loadAuthorization = authorization)
        ).toList()

        assertTrue(events.any { it is GenerateEvent.Error })
        assertEquals("active", service.activeExecutionProfile()?.profileId)
        assertEquals(3, runner.loadCalls) // initial, candidate, one rollback
        assertTrue(service.stats.value.loaded)
    }

    @Test
    fun candidateEvaluationDispositionRestoresCommittedProfileAfterVisibleCanary() = runBlocking {
        val identity = ModelRuntimeIdentity(
            modelId = "canary-model",
            artifactFingerprint = "sha256:canary-model",
            runtime = LocalChatRuntime.MNN_CPU,
            runtimeVersion = "mnn-test",
            nativeLibrarySha256 = "native-test",
            installationScopeId = "installation-test"
        )
        val coordinator = ParameterCoordinator()
        val active = coordinator.resolveProfile(identity, "{\"n_ctx\":4096,\"n_threads\":4}", profileId = "active").profile
        val candidate = coordinator.resolveProfile(identity, "{\"n_ctx\":8192,\"n_threads\":4}", profileId = "canary").profile
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner),
            parameterCoordinator = coordinator
        )
        service.loadModel(
            "/models/canary/config.json",
            LocalChatRuntime.MNN_CPU,
            LoadParams(nCtx = 4096, nThreads = 4),
            runtimeIdentity = identity,
            executionProfile = active
        ).getOrThrow()
        val lease = service.acquireExclusiveLifecycleLease()
        val events = try {
            val authorization = service.stagePendingExecutionProfile("tx-canary", candidate, "active")
            runner.enqueueGeneration("visible canary")
            service.streamChat(
                ChatRequest(
                    messages = listOf(ChatMessage(Role.USER, "canary")),
                    params = GenerationParams(nCtx = 8192, nPredict = 8, nThreads = 4, reasoningMode = ReasoningMode.OFF, hideReasoning = true)
                ),
                LocalChatExecutionContext(
                    requestId = "canary-request",
                    loadAuthorization = authorization,
                    pendingProfileDisposition = PendingProfileDisposition.DEFER_TO_LEASE_HOLDER,
                    lifecycleLease = lease
                )
            ).toList()
        } finally {
            lease.release()
        }

        assertTrue(events.any { it is GenerateEvent.Done })
        assertEquals("active", service.activeExecutionProfile()?.profileId)
        assertEquals(3, runner.loadCalls)
        assertTrue(service.stats.value.loaded)
    }

    @Test
    fun deferredCandidateCanBeCommittedOnlyAfterExternalCorrectnessGate() = runBlocking {
        val identity = ModelRuntimeIdentity(
            modelId = "deferred-model",
            artifactFingerprint = "sha256:deferred-model",
            runtime = LocalChatRuntime.MNN_CPU,
            runtimeVersion = "mnn-test",
            nativeLibrarySha256 = "native-test",
            installationScopeId = "installation-test"
        )
        val coordinator = ParameterCoordinator()
        val active = coordinator.resolveProfile(identity, "{\"n_ctx\":4096,\"n_threads\":4}", profileId = "active").profile
        val candidate = coordinator.resolveProfile(identity, "{\"n_ctx\":8192,\"n_threads\":4}", profileId = "deferred").profile
        val runner = FakeLocalChatRunner()
        val service = McaInferenceService(
            context = FakeContext(),
            runners = mapOf(LocalChatRuntime.MNN_CPU to runner),
            parameterCoordinator = coordinator
        )
        service.loadModel(
            "/models/deferred/config.json",
            LocalChatRuntime.MNN_CPU,
            LoadParams(nCtx = 4096, nThreads = 4),
            runtimeIdentity = identity,
            executionProfile = active
        ).getOrThrow()
        val lease = service.acquireExclusiveLifecycleLease()
        try {
            val authorization = service.stagePendingExecutionProfile("tx-deferred", candidate, "active")
            runner.enqueueGeneration("deferred canary")
            val events = service.streamChat(
                ChatRequest(
                    messages = listOf(ChatMessage(Role.USER, "deferred")),
                    params = GenerationParams(nCtx = 8192, nPredict = 8, nThreads = 4, reasoningMode = ReasoningMode.OFF, hideReasoning = true)
                ),
                LocalChatExecutionContext(
                    requestId = "deferred-request",
                    loadAuthorization = authorization,
                    pendingProfileDisposition = PendingProfileDisposition.DEFER_TO_LEASE_HOLDER,
                    lifecycleLease = lease
                )
            ).toList()

            assertTrue(events.any { it is GenerateEvent.Done })
            assertEquals("active", service.activeExecutionProfile()?.profileId)
            service.commitDeferredPendingExecutionProfile(authorization, lease)
            assertEquals("deferred", service.activeExecutionProfile()?.profileId)
        } finally {
            lease.release()
        }
        assertEquals(2, runner.loadCalls)
    }

    private fun constrainedMemorySnapshot(): MemorySnapshot = MemorySnapshot(
        totalMemKb = 12L * 1024L * 1024L,
        availMemKb = 4L * 1024L * 1024L
    )

    private fun generousMemorySnapshot(): MemorySnapshot = MemorySnapshot(
        totalMemKb = 16L * 1024L * 1024L,
        availMemKb = 8L * 1024L * 1024L
    )

    private fun qairtBundle(kvSpan: Int): File {
        val bundle = Files.createTempDirectory("mca-qairt-admission").toFile()
        val metadata = """
            {
              "model_name": "Qwen3 test",
              "model_files": {
                "part2.bin": {
                  "inputs": {
                    "past_key_0_in": {"shape": [8, 1, 128, $kvSpan], "dtype": "uint8"},
                    "past_value_0_in": {"shape": [8, 1, $kvSpan, 128], "dtype": "uint8"}
                  }
                }
              }
            }
        """.trimIndent()
        File(bundle, "metadata.json").writeText(metadata)
        return bundle
    }

    private fun visionRequest(context: Context): ChatRequest {
        val image = File(context.cacheDir, "vision-begin-failure.png").apply {
            writeBytes(validPngBytes())
        }
        return ChatRequest(
            messages = listOf(
                ChatMessage(
                    role = Role.USER,
                    content = "describe",
                    imageAttachments = listOf(
                        ChatImageAttachment(
                            name = image.name,
                            uriString = image.absolutePath,
                            mimeType = "image/png"
                        )
                    )
                )
            ),
            params = testGenerationParams()
        )
    }

    private fun validPngBytes(distinct: Boolean = false): ByteArray {
        val image = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAAXNSR0IArs4c6QAAAARnQU1BAACxjwv8YQU" +
                "AAAAJcEhZcwAADsMAAA7DAcdvqGQAAAANSURBVBhXY/jPwPAfAAUAAf+mXJtdAAAAAElFTkSuQmCC"
        )
        if (!distinct) return image
        val type = "tEXt".toByteArray(Charsets.US_ASCII)
        val data = "variant\u0000second".toByteArray(Charsets.US_ASCII)
        val checksum = CRC32().apply {
            update(type)
            update(data)
        }
        val chunk = ByteBuffer.allocate(12 + data.size).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(data.size)
            put(type)
            put(data)
            putInt(checksum.value.toInt())
        }.array()
        return image.copyOfRange(0, image.size - 12) + chunk + image.copyOfRange(image.size - 12, image.size)
    }

    private fun textRequest(): ChatRequest = ChatRequest(
        messages = listOf(ChatMessage(Role.USER, "hello")),
        params = testGenerationParams()
    )

    private fun simpleWorkerRecoveryRequest(): ChatRequest = ChatRequest(
        messages = listOf(ChatMessage(Role.USER, "continue")),
        params = GenerationParams(
            nCtx = 4096,
            nPredict = 8,
            nThreads = 4,
            reasoningMode = ReasoningMode.OFF,
            hideReasoning = true
        )
    )

    private fun testGenerationParams(): GenerationParams = GenerationParams(
        nCtx = 32768,
        nPredict = 8,
        nThreads = 4,
        reasoningMode = ReasoningMode.OFF,
        hideReasoning = true
    )

    private class FakeContext : ContextWrapper(null) {
        private val root = File(System.getProperty("java.io.tmpdir"), "mca-engine-test-${System.nanoTime()}")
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

    private class FakeLocalChatRunner(
        private val runnerRuntime: LocalChatRuntime = LocalChatRuntime.MNN_CPU,
        private val loadReturnCode: Int = 0,
        private var statsJson: String = loadedStatsJson(runnerRuntime),
        private val recoveryPolicy: LocalChatSessionRecoveryPolicy =
            LocalChatSessionRecoveryPolicy.AUTOMATIC,
        private val recoveryMessage: String? = null
    ) : LocalChatRunner {
        var loadCalls = 0
        var unloadCalls = 0
        var requestStopCalls = 0
        var beginCalls = 0
        var shutdownCalls = 0
        var unloadFailure: Throwable? = null
        var nativeReleaseConfirmed: Boolean = true
        var nativeReleaseMessageValue: String? = null
        var beginReturnCode = 0
        var beginFailure: Throwable? = null
        var loadFailure: Throwable? = null
        var lastMessagesJson: String = ""
        var lastBeginParamsJson: String = ""
        var onStatsRead: (() -> Unit)? = null
        val loadParamsJson = mutableListOf<String>()
        private val queuedBeginReturnCodes = ArrayDeque<Int>()
        private val chunks = ArrayDeque<String>()

        override val runtime: LocalChatRuntime = runnerRuntime
        override val isAvailable: Boolean = true
        override val loadError: Throwable? = null

        override fun initBackends(nativeLibDir: String) = Unit

        override fun loadModel(modelPath: String, paramsJson: String): Int {
            loadCalls += 1
            loadParamsJson += paramsJson
            loadFailure?.let { throw it }
            if (loadReturnCode == 0) {
                statsJson = loadedStatsJson(runtime, paramsJson)
            }
            return loadReturnCode
        }

        override fun unloadModel() {
            unloadCalls += 1
            unloadFailure?.let { throw it }
        }

        override fun isNativeReleaseConfirmed(): Boolean = nativeReleaseConfirmed

        override fun nativeReleaseMessage(): String? = nativeReleaseMessageValue

        override fun beginCompletion(messagesJson: String, paramsJson: String): Int {
            beginCalls += 1
            lastMessagesJson = messagesJson
            lastBeginParamsJson = paramsJson
            beginFailure?.let { throw it }
            return if (queuedBeginReturnCodes.isEmpty()) beginReturnCode else queuedBeginReturnCodes.removeFirst()
        }

        override fun generateNextChunk(): String? =
            if (chunks.isEmpty()) null else chunks.removeFirst()

        override fun requestStop() {
            requestStopCalls += 1
        }

        override fun sessionRecoveryPolicy(): LocalChatSessionRecoveryPolicy = recoveryPolicy

        override fun sessionRecoveryMessage(): String? = recoveryMessage

        override fun getRuntimeStatsJson(): String {
            onStatsRead?.invoke()
            return statsJson
        }
        override fun shutdown() {
            shutdownCalls += 1
            unloadModel()
        }

        fun enqueueGeneration(vararg values: String) {
            chunks.clear()
            values.forEach { chunks.addLast(it) }
        }

        fun enqueueBeginReturnCodes(vararg values: Int) {
            queuedBeginReturnCodes.clear()
            values.forEach(queuedBeginReturnCodes::addLast)
        }

        fun setGenerationStopReason(reason: String?) {
            val stats = JSONObject(statsJson)
            if (reason == null) {
                stats.remove("generationStopReason")
            } else {
                stats.put("generationStopReason", reason)
            }
            statsJson = stats.toString()
        }

        fun simulateWorkerSessionLoss() {
            statsJson = JSONObject()
                .put("backend", runtime.backendId)
                .put("loaded", false)
                .put("runnerReady", false)
                .put("workerSessionLost", true)
                .put("lastError", "isolated worker exited")
                .toString()
        }

        private companion object {
            fun loadedStatsJson(runtime: LocalChatRuntime, paramsJson: String = "{}"): String {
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
                val nCtx = (value("n_ctx", 8192) as Number).toInt()
                val nThreads = (value("n_threads", 4) as Number).toInt()
                val stats = JSONObject()
                    .put("backend", runtime.backendId)
                    .put("loaded", true)
                    .put("runnerReady", true)
                    .put("visionReady", true)
                    .put("nThreads", nThreads)
                    .put("nCtx", nCtx)
                    .put("maxAllTokens", nCtx)
                    .put("maxNewTokens", 8)
                    .put(
                        "backendDevices",
                        org.json.JSONArray().put(
                            if (runtime == LocalChatRuntime.GENIEX_QAIRT) "QAIRT NPU" else "cpu"
                        )
                    )
                if (runtime == LocalChatRuntime.MNN_CPU) {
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
                    stats.put("loadedConfigJson", loadedConfig.toString())
                    stats.put("lastConfigJson", loadedConfig.toString())
                } else if (runtime == LocalChatRuntime.LLAMA_CPP) {
                    stats.put(
                        "effectiveConfig",
                        JSONObject()
                            .put("n_ctx", nCtx)
                            .put("n_threads", nThreads)
                            .put("n_threads_batch", value("n_threads_batch", nThreads))
                            .put("n_batch", value("n_batch", 512))
                            .put("n_ubatch", value("n_ubatch", 512))
                            .put("n_gpu_layers", value("n_gpu_layers", 0))
                            .put("main_gpu", value("main_gpu", 0))
                            .put("split_mode", value("split_mode", "none"))
                            .put("n_cpu_moe", value("n_cpu_moe", 0))
                            .put("cache_type_k", value("cache_type_k", "f16"))
                            .put("cache_type_v", value("cache_type_v", "f16"))
                            .put("flash_attn", value("flash_attn", "auto"))
                            .put("perf", value("perf", false))
                            .put("n_parallel", value("n_parallel", 1))
                            .put("spec_type", value("spec_type", "none"))
                            .put("spec_draft_n_max", value("spec_draft_n_max", 0))
                            .put("mmap", value("mmap", true))
                            .put("mlock", value("mlock", false))
                    )
                }
                return stats.toString()
            }
        }
    }

    private fun JSONArray.userMessage(): JSONObject =
        (0 until length())
            .asSequence()
            .map(::getJSONObject)
            .first { it.getString("role") == "user" }
}
