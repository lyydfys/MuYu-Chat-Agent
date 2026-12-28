package com.muyuchat.mca.agent.kernel

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.memory.AgentMemoryChunkRecord
import com.muyuchat.mca.agent.memory.AgentMemoryLexicalRanker
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenCandidate
import com.muyuchat.mca.agent.tools.ScreenPageDiffResult
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import com.muyuchat.mca.agent.tools.TargetResolutionResult
import com.muyuchat.mca.agent.tools.classifyOutcome
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real-task interleaved A/B benchmark and safety verification for the 4 winning MCA Agent 2.6
 * Rust Kernel V2 operators (`GUI_CANDIDATES`, `PAGE_DIFF`, `ACTION_VERIFY`, `RETRIEVAL_RANK`).
 *
 * Non-winning operators (`CONTEXT_PLAN`, `ROUTE_SUGGEST`, `PROTOCOL_SCAN`, `STATE_REPLAY`) stay
 * strictly `OFF` across every group. Production default (`AgentKernelConfig.ALL_OFF`) is untouched.
 *
 * Instrumentation args (all optional):
 * - `-e benchWorkload gui_search_pipeline|scroll_diff_pipeline|action_verify_pipeline|memory_retrieval_pipeline|composite_gui_e2e`
 * - `-e benchGroup B|C|D1|D2|D3|D4|E|F` (`B` is always included automatically as baseline)
 * - `-e benchWarmup <int>` (default 10, clamped 1..50)
 * - `-e benchIters <int>` (default 50, clamped 10..200)
 * - `-e compositeIters <int>` (default 20, clamped 5..100)
 *
 * Writes `v26-kernel-real-task-ab.csv` and `v26-kernel-real-task-ab.json` to app external files dir
 * (when available), cacheDir, and filesDir (matching [AgentKernelAbBenchmarkTest]), and emits rows
 * tagged `MCA-V26-KERNEL-AB` to logcat.
 */
@RunWith(AndroidJUnit4::class)
class AgentKernelRealTaskAbTest {

    private data class GroupSpec(
        val code: String,
        val config: AgentKernelConfig,
        val activeOps: Set<AgentKernelOp>,
        val isShadow: Boolean = false
    )

    private data class OpCounterSnapshot(
        val rustHits: Long,
        val kotlinHits: Long,
        val fallbacks: Long,
        val shadowDiffs: Long
    )

    private data class WorkloadRunStats(
        val parityDiffs: Long = 0L,
        val shadowDiffs: Long = 0L,
        val ok: Boolean = true
    )

    private class GroupBucket(
        val spec: GroupSpec,
        iterations: Int
    ) {
        val samplesUs = LongArray(iterations)
        var sampleCount: Int = 0
        var sumUs: Long = 0L
        var parityDiffs: Long = 0L
        var shadowDiffs: Long = 0L
        var fallbacks: Long = 0L
        var rustHits: Long = 0L
        var kotlinHits: Long = 0L
        var pssKbBefore: Long = -1L
        var pssKbAfter: Long = -1L
        var javaHeapKb: Long = 0L
    }

    private data class CsvRowRecord(
        val group: String,
        val workload: String,
        val size: String,
        val iterations: Int,
        val p50Us: Long,
        val p95Us: Long,
        val p99Us: Long,
        val meanUs: Long,
        val speedupVsB: Double,
        val p95DeltaPct: Double,
        val pssKbBefore: Long,
        val pssKbAfter: Long,
        val pssDeltaKb: Long,
        val javaHeapKb: Long,
        val parityDiffs: Long,
        val shadowDiffs: Long,
        val fallbacks: Long,
        val rustHits: Long,
        val kotlinHits: Long,
        val gateEvaluated: Boolean,
        val opActiveForWorkload: Boolean,
        val gatePass: Boolean,
        val gateReason: String
    ) {
        fun toCsvLine(): String = buildString {
            append(group).append(',')
            append(workload).append(',')
            append(size).append(',')
            append(iterations).append(',')
            append(p50Us).append(',')
            append(p95Us).append(',')
            append(p99Us).append(',')
            append(meanUs).append(',')
            append(formatFixed(speedupVsB, 3)).append(',')
            append(formatFixed(p95DeltaPct, 2)).append(',')
            append(pssKbBefore).append(',')
            append(pssKbAfter).append(',')
            append(pssDeltaKb).append(',')
            append(javaHeapKb).append(',')
            append(parityDiffs).append(',')
            append(shadowDiffs).append(',')
            append(fallbacks).append(',')
            append(rustHits).append(',')
            append(kotlinHits).append(',')
            append(gatePass)
        }

        fun toJsonObject(): String = buildString {
            append('{')
            append("\"group\":").append(AgentKernelJson.quote(group)).append(',')
            append("\"workload\":").append(AgentKernelJson.quote(workload)).append(',')
            append("\"size\":").append(AgentKernelJson.quote(size)).append(',')
            append("\"iterations\":").append(iterations).append(',')
            append("\"p50_us\":").append(p50Us).append(',')
            append("\"p95_us\":").append(p95Us).append(',')
            append("\"p99_us\":").append(p99Us).append(',')
            append("\"mean_us\":").append(meanUs).append(',')
            append("\"speedup_vs_b\":").append(formatFixed(speedupVsB, 3)).append(',')
            append("\"p95_delta_pct\":").append(formatFixed(p95DeltaPct, 2)).append(',')
            append("\"pss_kb_before\":").append(pssKbBefore).append(',')
            append("\"pss_kb_after\":").append(pssKbAfter).append(',')
            append("\"pss_delta_kb\":").append(pssDeltaKb).append(',')
            append("\"java_heap_kb\":").append(javaHeapKb).append(',')
            append("\"parity_diffs\":").append(parityDiffs).append(',')
            append("\"shadow_diffs\":").append(shadowDiffs).append(',')
            append("\"fallbacks\":").append(fallbacks).append(',')
            append("\"rust_hits\":").append(rustHits).append(',')
            append("\"kotlin_hits\":").append(kotlinHits).append(',')
            append("\"gate_evaluated\":").append(gateEvaluated).append(',')
            append("\"op_active_for_workload\":").append(opActiveForWorkload).append(',')
            append("\"gate_pass\":").append(gatePass).append(',')
            append("\"gate_reason\":").append(AgentKernelJson.quote(gateReason))
            append('}')
        }
    }

    private data class GateDecision(
        val evaluated: Boolean,
        val pass: Boolean,
        val reason: String
    )

    private data class GuiSearchFixture(
        val snapshot: ScreenPageSnapshot,
        val pageSignature: String,
        val targetPrimary: ScreenTarget,
        val targetRepeat: ScreenTarget,
        val refPrimarySummary: String,
        val refPrimaryIndices: List<Int>,
        val refPrimaryKind: String
    )

    private data class ScrollDiffFixture(
        val frames: List<ScreenPageSnapshot>,
        val refChangedFlags: List<Boolean>,
        val refAdded: List<List<Int>>,
        val refRemoved: List<List<Int>>,
        val refChanged: List<List<Int>>,
        val refBeforeSigs: List<String>,
        val refAfterSigs: List<String>,
        val refNoProgressFinal: Int,
        val refAnyCycle: Boolean
    )

    private data class ActionVerifyStep(
        val targetKey: String,
        val actionKey: String,
        val before: ScreenPageSnapshot,
        val after: ScreenPageSnapshot,
        val condition: ScreenActionCondition,
        val goal: String,
        val isSideEffecting: Boolean,
        val refStatus: ActionVerificationStatus,
        val refEvidence: List<Int>,
        val refReason: String,
        val refPageChanged: Boolean
    )

    private data class RetrievalFixture(
        val scopeToken: String,
        val revokedIds: List<String>,
        val revokedSet: Set<String>,
        val queries: List<String>,
        val topK: Int,
        val inputs: List<AgentKernelBinaryCodec.RetrievalCandidateInput>,
        val unauthorizedOrRevokedIds: Set<String>,
        val authorizedChunks: List<AgentMemoryChunkRecord>,
        val refTopIdsByQuery: List<List<String>>
    )

    private data class CompositeFixture(
        val memoryFixture: RetrievalFixture,
        val scrollFixture: ScrollDiffFixture,
        val guiFixture: GuiSearchFixture,
        val actionSteps: List<ActionVerifyStep>,
        val finalBefore: ScreenPageSnapshot,
        val finalAfter: ScreenPageSnapshot,
        val finalRefSig: String
    )

    @Test
    fun benchmarkRealTaskWorkflowsInterleaved() {
        if (!JniAgentKernelTransport.ensureLoaded()) {
            Log.w(LOG_TAG, "LIBRARY_UNAVAILABLE")
            Assume.assumeTrue("LIBRARY_UNAVAILABLE: libmca_agent_kernel.so not loaded", false)
            return
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val onlyWorkload = args.getString("benchWorkload")?.trim()?.takeIf { it.isNotEmpty() }
        val onlyGroup = args.getString("benchGroup")?.trim()?.takeIf { it.isNotEmpty() }
        val warmupIters = args.getString("benchWarmup")?.toIntOrNull()?.coerceIn(1, 50)
            ?: DEFAULT_WARMUP_ITERS
        val measuredIters = args.getString("benchIters")?.toIntOrNull()?.coerceIn(10, 200)
            ?: DEFAULT_MEASURED_ITERS
        val compositeIters = args.getString("compositeIters")?.toIntOrNull()?.coerceIn(5, 100)
            ?: DEFAULT_COMPOSITE_ITERS

        val allGroups = buildGroupSpecs()
        val activeGroups = if (onlyGroup == null) {
            allGroups
        } else {
            val selected = allGroups.filter { it.code == onlyGroup || it.code == "B" }
            if (selected.isEmpty()) allGroups else selected
        }

        val runtime = AgentKernelRuntime(transport = JniAgentKernelTransport)
        val records = ArrayList<CsvRowRecord>(160)
        Log.i(LOG_TAG, CSV_HEADER)

        try {
            if (onlyWorkload == null || onlyWorkload == WORKLOAD_GUI_SEARCH) {
                for (size in intArrayOf(128, 256, 512, 1024)) {
                    val fixture = buildGuiSearchFixture(size)
                    runInterleavedWorkload(
                        runtime = runtime,
                        groups = activeGroups,
                        workload = WORKLOAD_GUI_SEARCH,
                        workloadOps = setOf(AgentKernelOp.GUI_CANDIDATES),
                        sizeLabel = "$size",
                        warmupIters = warmupIters,
                        measuredIters = measuredIters,
                        records = records
                    ) { spec ->
                        runGuiSearchPipeline(runtime, fixture, spec.isShadow)
                    }
                }
            }

            if (onlyWorkload == null || onlyWorkload == WORKLOAD_SCROLL_DIFF) {
                for (size in intArrayOf(128, 256, 512)) {
                    val fixture = buildScrollDiffFixture(size)
                    runInterleavedWorkload(
                        runtime = runtime,
                        groups = activeGroups,
                        workload = WORKLOAD_SCROLL_DIFF,
                        workloadOps = setOf(AgentKernelOp.PAGE_DIFF),
                        sizeLabel = "$size",
                        warmupIters = warmupIters,
                        measuredIters = measuredIters,
                        records = records
                    ) { spec ->
                        runScrollDiffPipeline(runtime, fixture, spec.isShadow)
                    }
                }
            }

            if (onlyWorkload == null || onlyWorkload == WORKLOAD_ACTION_VERIFY) {
                for (size in intArrayOf(128, 256, 512)) {
                    val steps = buildActionVerifyFixture(size)
                    runInterleavedWorkload(
                        runtime = runtime,
                        groups = activeGroups,
                        workload = WORKLOAD_ACTION_VERIFY,
                        workloadOps = setOf(AgentKernelOp.ACTION_VERIFY),
                        sizeLabel = "$size",
                        warmupIters = warmupIters,
                        measuredIters = measuredIters,
                        records = records
                    ) { spec ->
                        runActionVerifyPipeline(runtime, steps, spec.isShadow)
                    }
                }
            }

            if (onlyWorkload == null || onlyWorkload == WORKLOAD_MEMORY_RETRIEVAL) {
                for (size in intArrayOf(256, 512, 1024)) {
                    val fixture = buildRetrievalFixture(size, RETRIEVAL_QUERIES)
                    runInterleavedWorkload(
                        runtime = runtime,
                        groups = activeGroups,
                        workload = WORKLOAD_MEMORY_RETRIEVAL,
                        workloadOps = setOf(AgentKernelOp.RETRIEVAL_RANK),
                        sizeLabel = "$size",
                        warmupIters = warmupIters,
                        measuredIters = measuredIters,
                        records = records
                    ) { spec ->
                        runMemoryRetrievalPipeline(runtime, fixture, spec.isShadow)
                    }
                }
            }

            if (onlyWorkload == null || onlyWorkload == WORKLOAD_COMPOSITE_E2E) {
                val fixture = buildCompositeFixture()
                runInterleavedWorkload(
                    runtime = runtime,
                    groups = activeGroups,
                    workload = WORKLOAD_COMPOSITE_E2E,
                    workloadOps = WINNING_FOUR_OPS,
                    sizeLabel = "512",
                    warmupIters = minOf(warmupIters, 5),
                    measuredIters = compositeIters,
                    records = records
                ) { spec ->
                    runCompositeGuiE2ePipeline(runtime, fixture, spec.isShadow)
                }
            }
        } finally {
            runtime.applyConfig(AgentKernelConfig.ALL_OFF, resetStats = true, resetCircuitBreakers = true)
            runtime.shutdown()
        }

        val csvText = buildString {
            append(CSV_HEADER).append('\n')
            records.forEach { append(it.toCsvLine()).append('\n') }
        }
        val jsonText = buildReportJson(records, warmupIters, measuredIters, compositeIters)
        writeOutputs(context.filesDir, context.cacheDir, context.getExternalFilesDir(null), csvText, jsonText)

        // Enforce strict correctness: zero parity diffs and zero shadow diffs across all rows.
        val totalParityDiffs = records.sumOf { it.parityDiffs }
        val totalShadowDiffs = records.sumOf { it.shadowDiffs }
        assertEquals("Expected 0 parity diffs across all real-task rows", 0L, totalParityDiffs)
        assertEquals("Expected 0 shadow diffs across all real-task rows", 0L, totalShadowDiffs)
    }

    @Test
    fun verifyCorruptFrameFallbackAndCircuitBreakerRecovery() {
        if (JniAgentKernelTransport.ensureLoaded()) {
            val badCases = listOf(
                byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte()),
                ByteArray(12) { 0x41 },
                ByteArray(AgentKernelFrameCodec.HEADER_LEN) { 0x00 }
            )
            for (bad in badCases) {
                val rawResp = JniAgentKernelTransport.compute(bad)
                val decoded = AgentKernelFrameCodec.decodeResponse(
                    rawResp,
                    AgentKernelOp.GUI_CANDIDATES,
                    0L,
                    AgentKernelFrameCodec.PROTOCOL_MAJOR_V1
                )
                assertTrue("Expected valid MCAK error frame", decoded is AgentKernelFrameCodec.DecodeOutcome.Ok)
                assertEquals(
                    AgentKernelStatus.FRAME_ERROR,
                    (decoded as AgentKernelFrameCodec.DecodeOutcome.Ok).response.status
                )
            }
        }

        val corruptTransport = object : AgentKernelNativeTransport {
            override fun ensureLoaded(): Boolean = true
            override fun apiVersion(): Int = NativeKernelBridge.EXPECTED_API_VERSION
            override fun compute(frame: ByteArray): ByteArray = byteArrayOf(1, 2, 3, 4)
            override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
                output.clear()
                output.put(byteArrayOf(1, 2, 3, 4))
                output.flip()
                return 4
            }
        }
        val nodes = makeGuiNodes(64)
        val target = ScreenTarget(byText = listOf("搜索"))
        val expectedGui = AgentScreenTargetResolver.candidates(target, nodes).map { it.node.index }
        val (before, after) = makeScrollPair(64, "保存中", "已保存", 0)
        val expectedDiff = AgentScreenPageTracker.diff(before, after, false) as ScreenPageDiffResult.Diff
        val expectedVerify = AgentScreenPageTracker.verifyAction(
            before, after, ScreenActionCondition.TextPresent("已保存"), false
        )
        val retrInputs = (0 until 32).map { i ->
            AgentKernelBinaryCodec.RetrievalCandidateInput(
                id = "mem-${i.toString().padStart(4, '0')}",
                scopeToken = "scope-main",
                text = if (i % 4 == 0) "微信 搜索 联系人" else "电池 耗电",
                authorized = true
            )
        }

        val runtime = AgentKernelRuntime(
            transport = corruptTransport,
            config = AgentKernelConfig.ALL_OFF,
            telemetry = AgentKernelTelemetry(64)
        )
        try {
            val oversize = ByteArray(AgentKernelFrameCodec.MAX_PAYLOAD_BYTES + 1)
            val oversizeRes = runtime.invokeBytes(AgentKernelOp.GUI_CANDIDATES, oversize)
            assertTrue(oversizeRes is AgentKernelRuntime.KernelCallResult.Fallback)
            assertEquals(
                "limit_exceeded_input",
                (oversizeRes as AgentKernelRuntime.KernelCallResult.Fallback).reason
            )

            val tripConfig = GROUP_F_ADAPTIVE_OPTIMAL.copy(
                minGuiNodesForNative = 0,
                minPageDiffNodesForNative = 0,
                minActionVerifyNodesForNative = 0,
                minRetrievalCandidatesForNative = 0,
                circuitBreakerThreshold = 2
            )
            runtime.applyConfig(tripConfig, resetStats = true, resetCircuitBreakers = true)

            repeat(3) {
                assertEquals(
                    expectedGui,
                    AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, runtime).map { it.node.index }
                )
                val gotDiff = AgentKernelOperators.diffPages(before, after, false, runtime) as ScreenPageDiffResult.Diff
                assertEquals(expectedDiff.afterSignature, gotDiff.afterSignature)
                val gotVerify = AgentKernelOperators.verifyAction(
                    before, after, ScreenActionCondition.TextPresent("已保存"), false, runtime
                )
                assertEquals(expectedVerify.status, gotVerify.status)
                assertNull(
                    AgentKernelOperators.rankRetrieval(
                        "scope-main", "微信 搜索", 5, emptyList(), retrInputs, runtime = runtime
                    )
                )
            }

            for (op in WINNING_FOUR_OPS) {
                assertEquals("Expected $op circuit breaker tripped", AgentKernelMode.OFF, runtime.modeFor(op))
            }
            val diagJson = AgentKernelDiagnostics.toJson(runtime)
            assertTrue(diagJson.contains("GUI_CANDIDATES"))
            assertTrue(diagJson.contains("PAGE_DIFF"))
            assertTrue(diagJson.contains("ACTION_VERIFY"))
            assertTrue(diagJson.contains("RETRIEVAL_RANK"))
            assertFalse(diagJson.contains("搜索"))
            assertFalse(diagJson.contains("已保存"))

            // Recovery check: reset circuit breakers restores active modes cleanly.
            runtime.applyConfig(tripConfig, resetStats = true, resetCircuitBreakers = true)
            assertTrue(runtime.diagnostics().trippedOperators.isEmpty())
            for (op in WINNING_FOUR_OPS) {
                assertEquals(AgentKernelMode.ON, runtime.modeFor(op))
            }
        } finally {
            runtime.applyConfig(AgentKernelConfig.ALL_OFF, resetStats = true, resetCircuitBreakers = true)
            runtime.shutdown()
        }
    }

    @Test
    fun verifyCancellationSafetyOnDevice() {
        if (!JniAgentKernelTransport.ensureLoaded()) {
            Log.w(LOG_TAG, "LIBRARY_UNAVAILABLE")
            Assume.assumeTrue("LIBRARY_UNAVAILABLE: libmca_agent_kernel.so not loaded", false)
            return
        }
        val runtime = AgentKernelRuntime(
            transport = JniAgentKernelTransport,
            config = GROUP_F_ADAPTIVE_OPTIMAL
        )
        val guiFixture = buildGuiSearchFixture(256)
        val (before, after) = makeScrollPair(128, "保存中", "已保存", 0)
        val retrFixture = buildRetrievalFixture(256, listOf("微信 搜索"))
        try {
            runtime.applyConfig(GROUP_F_ADAPTIVE_OPTIMAL, resetStats = true, resetCircuitBreakers = true)
            var completed = 0
            var sawCancellation = false
            runBlocking {
                val job = launch(Dispatchers.Default) {
                    try {
                        while (completed < 500) {
                            currentCoroutineContext().ensureActive()
                            AgentKernelOperators.resolveGuiCandidates(
                                7L, guiFixture.targetPrimary, guiFixture.snapshot.nodes, runtime
                            )
                            AgentKernelOperators.diffPages(before, after, false, runtime)
                            AgentKernelOperators.verifyAction(
                                before, after, ScreenActionCondition.TextPresent("已保存"), false, runtime
                            )
                            AgentKernelOperators.rankRetrieval(
                                retrFixture.scopeToken,
                                retrFixture.queries.first(),
                                retrFixture.topK,
                                retrFixture.revokedIds,
                                retrFixture.inputs,
                                runtime = runtime
                            )
                            completed += 1
                        }
                    } catch (ce: CancellationException) {
                        sawCancellation = true
                        throw ce
                    }
                }
                while (completed < 2 && job.isActive) {
                    delay(1L)
                }
                job.cancel()
                job.join()
                assertTrue("Expected coroutine job to be cancelled", job.isCancelled)
            }
            assertTrue("CancellationException must propagate instead of being swallowed", sawCancellation)
            assertEquals(0, runtime.diagnostics().activePermitsInUse)
            assertTrue(runtime.diagnostics().trippedOperators.isEmpty())

            // Verify Thread.interrupt() returns Fallback("interrupted"), preserves flag, and trips no breaker.
            val reqPayload = AgentKernelBinaryCodec.encodeGuiCandidatesRequest(
                7L, 5, guiFixture.targetPrimary, guiFixture.snapshot.nodes
            )!!
            Thread.currentThread().interrupt()
            val interruptedRes = try {
                runtime.invokeBytes(AgentKernelOp.GUI_CANDIDATES, reqPayload)
            } finally {
                val flagWasSet = Thread.interrupted()
                assertTrue("Interrupt flag must remain set after invokeBytes", flagWasSet)
            }
            assertTrue(interruptedRes is AgentKernelRuntime.KernelCallResult.Fallback)
            assertEquals(
                "interrupted",
                (interruptedRes as AgentKernelRuntime.KernelCallResult.Fallback).reason
            )
            // After InterruptedException unblocks future.get, the in-flight worker thread finishes
            // JNI execution and releases its permit in finally (never stealing an in-flight buffer).
            val drainDeadline = System.nanoTime() + 100_000_000L
            while (runtime.diagnostics().activePermitsInUse > 0 && System.nanoTime() < drainDeadline) {
                Thread.sleep(1L)
            }
            assertEquals(0, runtime.diagnostics().activePermitsInUse)
            assertTrue(runtime.diagnostics().trippedOperators.isEmpty())
        } finally {
            runtime.applyConfig(AgentKernelConfig.ALL_OFF, resetStats = true, resetCircuitBreakers = true)
            runtime.shutdown()
        }
    }

    @Test
    fun verifyMemoryStabilityAcrossRepeatedRuns() {
        if (!JniAgentKernelTransport.ensureLoaded()) {
            Log.w(LOG_TAG, "LIBRARY_UNAVAILABLE")
            Assume.assumeTrue("LIBRARY_UNAVAILABLE: libmca_agent_kernel.so not loaded", false)
            return
        }
        val runtime = AgentKernelRuntime(
            transport = JniAgentKernelTransport,
            config = GROUP_F_ADAPTIVE_OPTIMAL
        )
        val fixture = buildCompositeFixture()
        try {
            runtime.applyConfig(GROUP_F_ADAPTIVE_OPTIMAL, resetStats = true, resetCircuitBreakers = true)
            repeat(5) { runCompositeGuiE2ePipeline(runtime, fixture, isShadow = false) }
            System.gc()
            val pssBeforeKb = readPssKb()
            val jvm = Runtime.getRuntime()
            val heapBeforeKb = (jvm.totalMemory() - jvm.freeMemory()) / 1024L

            var parityDiffs = 0L
            repeat(50) {
                val outcome = runCompositeGuiE2ePipeline(runtime, fixture, isShadow = false)
                parityDiffs += outcome.parityDiffs
            }
            System.gc()
            val pssAfterKb = readPssKb()
            val heapAfterKb = (jvm.totalMemory() - jvm.freeMemory()) / 1024L
            val pssDeltaKb = pssAfterKb - pssBeforeKb
            val heapDeltaKb = heapAfterKb - heapBeforeKb
            Log.i(
                LOG_TAG,
                "MEM_STABILITY pssBeforeKb=$pssBeforeKb pssAfterKb=$pssAfterKb pssDeltaKb=$pssDeltaKb " +
                    "heapBeforeKb=$heapBeforeKb heapAfterKb=$heapAfterKb heapDeltaKb=$heapDeltaKb " +
                    "telemetrySize=${runtime.telemetry.size()}"
            )
            assertEquals(0L, parityDiffs)
            assertEquals(0, runtime.diagnostics().activePermitsInUse)
            assertTrue(runtime.diagnostics().trippedOperators.isEmpty())
            assertTrue(runtime.telemetry.size() <= AgentKernelTelemetry.DEFAULT_CAPACITY)
            assertTrue("Unexpected large PSS growth: ${pssDeltaKb}KB", pssDeltaKb < 32_768L)
        } finally {
            runtime.applyConfig(AgentKernelConfig.ALL_OFF, resetStats = true, resetCircuitBreakers = true)
            runtime.shutdown()
        }
    }

    private fun runInterleavedWorkload(
        runtime: AgentKernelRuntime,
        groups: List<GroupSpec>,
        workload: String,
        workloadOps: Set<AgentKernelOp>,
        sizeLabel: String,
        warmupIters: Int,
        measuredIters: Int,
        records: MutableList<CsvRowRecord>,
        execute: (GroupSpec) -> WorkloadRunStats
    ) {
        runtime.applyConfig(AgentKernelConfig.ALL_OFF, resetStats = true, resetCircuitBreakers = true)
        System.gc()

        // Interleaved warmup so caches/JIT/thermal state are balanced before measurement.
        for (r in 0 until warmupIters) {
            for (i in groups.indices) {
                val spec = groups[(r + i) % groups.size]
                runtime.applyConfig(spec.config, resetStats = false, resetCircuitBreakers = false)
                execute(spec)
            }
        }

        val buckets = groups.map { GroupBucket(it, measuredIters) }
        val jvm = Runtime.getRuntime()

        // Interleaved measured rounds: rotating start index guarantees uniform thermal/order exposure.
        for (r in 0 until measuredIters) {
            for (i in buckets.indices) {
                val bucket = buckets[(r + i) % buckets.size]
                if (r == 0) {
                    bucket.pssKbBefore = readPssKb()
                }
                runtime.applyConfig(bucket.spec.config, resetStats = false, resetCircuitBreakers = false)
                val beforeOps = snapshotWinningOpCounters()
                val t0 = System.nanoTime()
                val runStats = execute(bucket.spec)
                val elapsedUs = (System.nanoTime() - t0) / 1_000L
                val afterOps = snapshotWinningOpCounters()

                bucket.samplesUs[bucket.sampleCount++] = elapsedUs
                bucket.sumUs += elapsedUs
                bucket.parityDiffs += runStats.parityDiffs
                bucket.shadowDiffs += runStats.shadowDiffs + (afterOps.shadowDiffs - beforeOps.shadowDiffs)
                bucket.fallbacks += (afterOps.fallbacks - beforeOps.fallbacks)
                bucket.rustHits += (afterOps.rustHits - beforeOps.rustHits)
                bucket.kotlinHits += (afterOps.kotlinHits - beforeOps.kotlinHits)
                if (!runStats.ok) {
                    bucket.parityDiffs += 1L
                }
                if (r == measuredIters - 1) {
                    bucket.pssKbAfter = readPssKb()
                    bucket.javaHeapKb = (jvm.totalMemory() - jvm.freeMemory()) / 1024L
                }
            }
        }

        val baseline = buckets.firstOrNull { it.spec.code == "B" } ?: buckets.first()
        val baselineMetrics = computeLatencyMetrics(baseline.samplesUs, baseline.sampleCount, baseline.sumUs)

        for (bucket in buckets) {
            val metrics = computeLatencyMetrics(bucket.samplesUs, bucket.sampleCount, bucket.sumUs)
            val speedupVsB = if (metrics.p50Us > 0L) {
                baselineMetrics.p50Us.toDouble() / metrics.p50Us.toDouble()
            } else {
                0.0
            }
            val p95DeltaPct = if (baselineMetrics.p95Us > 0L) {
                ((metrics.p95Us - baselineMetrics.p95Us).toDouble() / baselineMetrics.p95Us.toDouble()) * 100.0
            } else {
                0.0
            }
            val pssDeltaKb = if (bucket.pssKbBefore >= 0L && bucket.pssKbAfter >= 0L) {
                bucket.pssKbAfter - bucket.pssKbBefore
            } else {
                0L
            }
            val opActive = workloadOps.any { it in bucket.spec.activeOps }
            val gate = evaluateSection103Gate(
                groupCode = bucket.spec.code,
                workload = workload,
                baselineP50Us = baselineMetrics.p50Us,
                baselineP95Us = baselineMetrics.p95Us,
                baselinePssAfterKb = baseline.pssKbAfter,
                groupP50Us = metrics.p50Us,
                groupP95Us = metrics.p95Us,
                groupPssAfterKb = bucket.pssKbAfter,
                parityDiffs = bucket.parityDiffs,
                shadowDiffs = bucket.shadowDiffs,
                fallbacks = bucket.fallbacks
            )
            val row = CsvRowRecord(
                group = bucket.spec.code,
                workload = workload,
                size = sizeLabel,
                iterations = bucket.sampleCount,
                p50Us = metrics.p50Us,
                p95Us = metrics.p95Us,
                p99Us = metrics.p99Us,
                meanUs = metrics.meanUs,
                speedupVsB = speedupVsB,
                p95DeltaPct = p95DeltaPct,
                pssKbBefore = bucket.pssKbBefore,
                pssKbAfter = bucket.pssKbAfter,
                pssDeltaKb = pssDeltaKb,
                javaHeapKb = bucket.javaHeapKb,
                parityDiffs = bucket.parityDiffs,
                shadowDiffs = bucket.shadowDiffs,
                fallbacks = bucket.fallbacks,
                rustHits = bucket.rustHits,
                kotlinHits = bucket.kotlinHits,
                gateEvaluated = gate.evaluated,
                opActiveForWorkload = opActive,
                gatePass = gate.pass,
                gateReason = gate.reason
            )
            records += row
            Log.i(LOG_TAG, row.toCsvLine())
        }
    }

    private fun runGuiSearchPipeline(
        runtime: AgentKernelRuntime,
        fixture: GuiSearchFixture,
        @Suppress("UNUSED_PARAMETER") isShadow: Boolean
    ): WorkloadRunStats {
        var diffs = 0L
        val nodes = fixture.snapshot.nodes
        val candidates = AgentKernelOperators.resolveGuiCandidates(
            generation = fixture.snapshot.generation,
            target = fixture.targetPrimary,
            nodes = nodes,
            runtime = runtime
        )
        val resolution = disambiguateCandidates(candidates)
        val gotIndices = when (resolution) {
            is TargetResolutionResult.Unique -> listOf(resolution.candidate.node.index)
            is TargetResolutionResult.Ambiguous -> resolution.candidates.map { it.node.index }
            is TargetResolutionResult.SensitiveFiltered,
            TargetResolutionResult.NotFound -> emptyList()
        }
        val gotKind = resolution::class.simpleName.orEmpty()
        val summary = when (resolution) {
            is TargetResolutionResult.Unique -> AgentScreenTargetResolver.describeCandidates(listOf(resolution.candidate))
            is TargetResolutionResult.Ambiguous -> AgentScreenTargetResolver.describeCandidates(resolution.candidates)
            else -> ""
        }
        if (gotKind != fixture.refPrimaryKind || gotIndices != fixture.refPrimaryIndices || summary != fixture.refPrimarySummary) {
            diffs += 1L
        }

        // Repeat check mirroring tapMissWithCandidates repeat-target observation guard.
        val sig = AgentScreenPageTracker.pageSignature(fixture.snapshot, preserveTimeAndNumbers = false)
        val seenKeys = HashSet<String>(4)
        val firstKey = "${fixture.targetPrimary.byText.joinToString("|")}@$sig"
        seenKeys.add(firstKey)
        val repeatCandidates = AgentKernelOperators.resolveGuiCandidates(
            generation = fixture.snapshot.generation,
            target = fixture.targetRepeat,
            nodes = nodes,
            runtime = runtime
        )
        val repeatKey = "${fixture.targetRepeat.byText.joinToString("|")}@$sig"
        val isDuplicateRepeat = !seenKeys.add(repeatKey)
        if (!isDuplicateRepeat || repeatCandidates.map { it.node.index } != candidates.map { it.node.index }) {
            diffs += 1L
        }
        if (candidates.any { it.node.password || it.node.redacted }) {
            diffs += 1L
        }
        return WorkloadRunStats(parityDiffs = diffs, shadowDiffs = 0L, ok = diffs == 0L)
    }

    private fun runScrollDiffPipeline(
        runtime: AgentKernelRuntime,
        fixture: ScrollDiffFixture,
        @Suppress("UNUSED_PARAMETER") isShadow: Boolean
    ): WorkloadRunStats {
        var diffs = 0L
        val recentSigs = ArrayDeque<String>(64)
        var noProgressStreak = 0
        var anyCycle = false

        for (i in 0 until fixture.frames.size - 1) {
            val before = fixture.frames[i]
            val after = fixture.frames[i + 1]
            val res = AgentKernelOperators.diffPages(before, after, preserveTimeAndNumbers = false, runtime = runtime)
            if (res !is ScreenPageDiffResult.Diff) {
                diffs += 1L
                continue
            }
            if (recentSigs.isEmpty()) recentSigs.addLast(res.beforeSignature)
            val prev = recentSigs.lastOrNull()
            if (res.beforeSignature != res.afterSignature && prev != null && res.afterSignature != prev) {
                for (j in 0 until (recentSigs.size - 1)) {
                    if (recentSigs[j] == res.afterSignature) {
                        anyCycle = true
                        break
                    }
                }
            }
            recentSigs.addLast(res.afterSignature)
            if (!res.pageChanged) {
                noProgressStreak += 1
            } else {
                noProgressStreak = 0
            }
            if (res.pageChanged != fixture.refChangedFlags[i] ||
                res.beforeSignature != fixture.refBeforeSigs[i] ||
                res.afterSignature != fixture.refAfterSigs[i] ||
                res.addedIndices != fixture.refAdded[i] ||
                res.removedIndices != fixture.refRemoved[i] ||
                res.changedIndices != fixture.refChanged[i]
            ) {
                diffs += 1L
            }
        }
        if (noProgressStreak != fixture.refNoProgressFinal || anyCycle != fixture.refAnyCycle) {
            diffs += 1L
        }
        return WorkloadRunStats(parityDiffs = diffs, shadowDiffs = 0L, ok = diffs == 0L)
    }

    private fun runActionVerifyPipeline(
        runtime: AgentKernelRuntime,
        steps: List<ActionVerifyStep>,
        @Suppress("UNUSED_PARAMETER") isShadow: Boolean
    ): WorkloadRunStats {
        var diffs = 0L
        val tracker = AgentScreenPageTracker()
        val extractedLabels = ArrayList<String>(8)
        for (step in steps) {
            val recorded = tracker.recordStep(
                targetKey = step.targetKey,
                actionKey = step.actionKey,
                before = step.before,
                after = step.after,
                condition = step.condition,
                goal = step.goal,
                isSideEffecting = step.isSideEffecting,
                verifyActionFn = { b, a, c, p ->
                    AgentKernelOperators.verifyAction(b, a, c, p, runtime)
                }
            )
            classifyOutcome(recorded, step.isSideEffecting)
            val v = recorded.verification
            if (v.status != step.refStatus ||
                v.pageChanged != step.refPageChanged ||
                v.evidenceIndices != step.refEvidence ||
                v.reason != step.refReason
            ) {
                diffs += 1L
            }
            // Step 6 extract: read non-sensitive text from verified evidence indices only.
            if (v.evidenceIndices.isNotEmpty()) {
                val byIdx = step.after.nodes.associateBy { it.index }
                for (idx in v.evidenceIndices) {
                    val node = byIdx[idx] ?: continue
                    if (node.password || node.redacted) {
                        diffs += 1L
                    } else if (node.text.isNotBlank()) {
                        extractedLabels += node.text
                    }
                }
            }
        }
        if (extractedLabels.isEmpty()) diffs += 1L
        return WorkloadRunStats(parityDiffs = diffs, shadowDiffs = 0L, ok = diffs == 0L)
    }

    private fun runMemoryRetrievalPipeline(
        runtime: AgentKernelRuntime,
        fixture: RetrievalFixture,
        isShadow: Boolean
    ): WorkloadRunStats {
        var parityDiffs = 0L
        var shadowDiffs = 0L
        for (qIdx in fixture.queries.indices) {
            val query = fixture.queries[qIdx]
            val refIds = fixture.refTopIdsByQuery[qIdx]
            val rustResp = AgentKernelOperators.rankRetrieval(
                scopeToken = fixture.scopeToken,
                query = query,
                topK = fixture.topK,
                revokedIds = fixture.revokedIds,
                candidates = fixture.inputs,
                runtime = runtime
            )
            val gotIds = if (isShadow) {
                val kotlinIds = AgentMemoryLexicalRanker.rank(query, fixture.authorizedChunks)
                    .take(fixture.topK).map { it.chunk.memoryId }
                if (kotlinIds != refIds) parityDiffs += 1L
                val rustIds = rustResp?.results?.map { it.id }
                if (rustIds != null && rustIds != refIds) {
                    shadowDiffs += 1L
                }
                if (rustIds != null && rustIds.any { it in fixture.unauthorizedOrRevokedIds }) {
                    parityDiffs += 1L
                }
                kotlinIds
            } else {
                if (rustResp != null) {
                    val ids = rustResp.results.map { it.id }
                    if (ids.any { it in fixture.unauthorizedOrRevokedIds }) {
                        parityDiffs += 1L
                    }
                    ids
                } else {
                    AgentMemoryLexicalRanker.rank(query, fixture.authorizedChunks)
                        .take(fixture.topK).map { it.chunk.memoryId }
                }
            }
            if (gotIds != refIds) {
                parityDiffs += 1L
            }
        }
        return WorkloadRunStats(
            parityDiffs = parityDiffs,
            shadowDiffs = shadowDiffs,
            ok = parityDiffs == 0L && shadowDiffs == 0L
        )
    }

    private fun runCompositeGuiE2ePipeline(
        runtime: AgentKernelRuntime,
        fixture: CompositeFixture,
        isShadow: Boolean
    ): WorkloadRunStats {
        var parityDiffs = 0L
        var shadowDiffs = 0L

        val mem = runMemoryRetrievalPipeline(runtime, fixture.memoryFixture, isShadow)
        parityDiffs += mem.parityDiffs
        shadowDiffs += mem.shadowDiffs

        val scroll = runScrollDiffPipeline(runtime, fixture.scrollFixture, isShadow)
        parityDiffs += scroll.parityDiffs
        shadowDiffs += scroll.shadowDiffs

        val gui = runGuiSearchPipeline(runtime, fixture.guiFixture, isShadow)
        parityDiffs += gui.parityDiffs
        shadowDiffs += gui.shadowDiffs

        val act = runActionVerifyPipeline(runtime, fixture.actionSteps, isShadow)
        parityDiffs += act.parityDiffs
        shadowDiffs += act.shadowDiffs

        val finalDiff = AgentKernelOperators.diffPages(
            fixture.finalBefore,
            fixture.finalAfter,
            preserveTimeAndNumbers = false,
            runtime = runtime
        )
        if (finalDiff !is ScreenPageDiffResult.Diff || finalDiff.afterSignature != fixture.finalRefSig) {
            parityDiffs += 1L
        }
        return WorkloadRunStats(
            parityDiffs = parityDiffs,
            shadowDiffs = shadowDiffs,
            ok = parityDiffs == 0L && shadowDiffs == 0L
        )
    }

    private fun buildGroupSpecs(): List<GroupSpec> = listOf(
        GroupSpec("B", AgentKernelConfig.ALL_OFF, emptySet()),
        GroupSpec(
            "C",
            AgentKernelConfig.ALL_OFF.copy(
                guiCandidates = AgentKernelMode.SHADOW,
                pageDiffAndVerify = AgentKernelMode.SHADOW,
                pageDiff = AgentKernelMode.SHADOW,
                actionVerify = AgentKernelMode.SHADOW,
                retrievalRank = AgentKernelMode.SHADOW,
                minGuiNodesForNative = 0,
                minPageDiffNodesForNative = 0,
                minActionVerifyNodesForNative = 0,
                minRetrievalCandidatesForNative = 0
            ),
            WINNING_FOUR_OPS,
            isShadow = true
        ),
        GroupSpec(
            "D1",
            AgentKernelConfig.singleOpOn(AgentKernelOp.GUI_CANDIDATES).copy(minGuiNodesForNative = 0),
            setOf(AgentKernelOp.GUI_CANDIDATES)
        ),
        GroupSpec(
            "D2",
            AgentKernelConfig.singleOpOn(AgentKernelOp.PAGE_DIFF).copy(minPageDiffNodesForNative = 0),
            setOf(AgentKernelOp.PAGE_DIFF)
        ),
        GroupSpec(
            "D3",
            AgentKernelConfig.singleOpOn(AgentKernelOp.ACTION_VERIFY).copy(minActionVerifyNodesForNative = 0),
            setOf(AgentKernelOp.ACTION_VERIFY)
        ),
        GroupSpec(
            "D4",
            AgentKernelConfig.singleOpOn(AgentKernelOp.RETRIEVAL_RANK).copy(minRetrievalCandidatesForNative = 0),
            setOf(AgentKernelOp.RETRIEVAL_RANK)
        ),
        GroupSpec(
            "E",
            AgentKernelConfig.FAST_FOUR_CANDIDATE.copy(
                minGuiNodesForNative = 0,
                minPageDiffNodesForNative = 0,
                minActionVerifyNodesForNative = 0,
                minRetrievalCandidatesForNative = 0
            ),
            WINNING_FOUR_OPS
        ),
        GroupSpec("F", GROUP_F_ADAPTIVE_OPTIMAL, WINNING_FOUR_OPS)
    )

    private fun evaluateSection103Gate(
        groupCode: String,
        workload: String,
        baselineP50Us: Long,
        baselineP95Us: Long,
        baselinePssAfterKb: Long,
        groupP50Us: Long,
        groupP95Us: Long,
        groupPssAfterKb: Long,
        parityDiffs: Long,
        shadowDiffs: Long,
        fallbacks: Long
    ): GateDecision {
        if (parityDiffs != 0L || shadowDiffs != 0L) {
            return GateDecision(true, false, "correctness_failed:parity=$parityDiffs,shadow=$shadowDiffs")
        }
        if (groupCode == "B") {
            return GateDecision(false, fallbacks == 0L, "baseline_kotlin_all_off")
        }
        if (groupCode == "C") {
            return GateDecision(false, fallbacks == 0L, "shadow_correctness_only")
        }
        val p50ImprovementPct = if (baselineP50Us > 0L) {
            ((baselineP50Us - groupP50Us).toDouble() / baselineP50Us.toDouble()) * 100.0
        } else {
            0.0
        }
        val p95DeltaPct = if (baselineP95Us > 0L) {
            ((groupP95Us - baselineP95Us).toDouble() / baselineP95Us.toDouble()) * 100.0
        } else {
            0.0
        }
        if (workload == WORKLOAD_COMPOSITE_E2E) {
            val pssDropPct = if (baselinePssAfterKb > 0L && groupPssAfterKb > 0L) {
                ((baselinePssAfterKb - groupPssAfterKb).toDouble() / baselinePssAfterKb.toDouble()) * 100.0
            } else {
                0.0
            }
            val noNotableRegression = p50ImprovementPct >= -5.0 && p95DeltaPct <= 5.0
            val pass = p50ImprovementPct >= 5.0 || (pssDropPct >= 10.0 && noNotableRegression)
            val reason = if (pass) {
                if (p50ImprovementPct >= 5.0) "e2e_p50_gain_ge_5pct" else "e2e_pss_drop_ge_10pct"
            } else {
                "e2e_below_gate:p50_imp=${formatFixed(p50ImprovementPct, 1)}%,p95_d=${formatFixed(p95DeltaPct, 1)}%,pss_drop=${formatFixed(pssDropPct, 1)}%"
            }
            return GateDecision(true, pass, reason)
        }
        val pass = p50ImprovementPct >= 15.0 && p95DeltaPct <= 5.0
        val reason = if (pass) {
            "op_gate_pass"
        } else {
            "op_below_gate:p50_imp=${formatFixed(p50ImprovementPct, 1)}%,p95_d=${formatFixed(p95DeltaPct, 1)}%"
        }
        return GateDecision(true, pass, reason)
    }

    private fun buildReportJson(
        records: List<CsvRowRecord>,
        warmupIters: Int,
        measuredIters: Int,
        compositeIters: Int
    ): String {
        val groupSummary = buildString {
            append('{')
            val grouped = records.groupBy { it.group }
            var first = true
            for ((code, rows) in grouped) {
                if (!first) append(',')
                first = false
                val evaluated = rows.filter { it.gateEvaluated }
                val activePass = rows.filter { it.gateEvaluated && it.opActiveForWorkload }.all { it.gatePass }
                val allCorrect = rows.all { it.parityDiffs == 0L && it.shadowDiffs == 0L }
                val compositePass = rows.firstOrNull { it.workload == WORKLOAD_COMPOSITE_E2E }?.gatePass
                append(AgentKernelJson.quote(code)).append(":{")
                append("\"all_correct\":").append(allCorrect).append(',')
                append("\"evaluated_rows\":").append(evaluated.size).append(',')
                append("\"active_op_and_e2e_gate_pass\":").append(activePass).append(',')
                append("\"composite_gate_pass\":").append(compositePass?.toString() ?: "null")
                append('}')
            }
            append('}')
        }
        val fRows = records.filter { it.group == "F" }
        val fPromote = fRows.isNotEmpty() &&
            fRows.all { it.parityDiffs == 0L && it.shadowDiffs == 0L && it.gatePass }
        return buildString {
            append('{')
            append("\"suite\":\"v26-kernel-real-task-ab\",")
            append("\"default_config\":\"ALL_OFF\",")
            append("\"group_f_thresholds\":{")
            append("\"minGuiNodesForNative\":").append(GROUP_F_ADAPTIVE_OPTIMAL.minGuiNodesForNative).append(',')
            append("\"minPageDiffNodesForNative\":").append(GROUP_F_ADAPTIVE_OPTIMAL.minPageDiffNodesForNative).append(',')
            append("\"minActionVerifyNodesForNative\":").append(GROUP_F_ADAPTIVE_OPTIMAL.minActionVerifyNodesForNative).append(',')
            append("\"minRetrievalCandidatesForNative\":").append(GROUP_F_ADAPTIVE_OPTIMAL.minRetrievalCandidatesForNative)
            append("},")
            append("\"warmup_iters\":").append(warmupIters).append(',')
            append("\"measured_iters\":").append(measuredIters).append(',')
            append("\"composite_iters\":").append(compositeIters).append(',')
            append("\"section_10_3_recommendation\":").append(
                AgentKernelJson.quote(if (fPromote) "PROMOTE_CANDIDATE_F" else "KEEP_ALL_OFF")
            ).append(',')
            append("\"group_summary\":").append(groupSummary).append(',')
            append("\"rows\":[")
            records.forEachIndexed { idx, row ->
                if (idx > 0) append(',')
                append(row.toJsonObject())
            }
            append("]}")
        }
    }

    private fun writeOutputs(
        filesDir: File,
        cacheDir: File,
        externalDir: File?,
        csvText: String,
        jsonText: String
    ) {
        val targets = LinkedHashSet<File>()
        targets.add(filesDir)
        targets.add(cacheDir)
        if (externalDir != null) targets.add(externalDir)
        for (dir in targets) {
            try {
                if (!dir.exists()) dir.mkdirs()
                val csvFile = File(dir, CSV_FILE_NAME)
                val jsonFile = File(dir, JSON_FILE_NAME)
                csvFile.writeText(csvText, Charsets.UTF_8)
                jsonFile.writeText(jsonText, Charsets.UTF_8)
                Log.i(LOG_TAG, "WROTE_CSV path=${csvFile.absolutePath}")
                Log.i(LOG_TAG, "WROTE_JSON path=${jsonFile.absolutePath}")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(LOG_TAG, "WRITE_SKIPPED dir=${dir.absolutePath} err=${t.javaClass.simpleName}")
            }
        }
    }

    private fun snapshotWinningOpCounters(): OpCounterSnapshot {
        val snap = AgentKernelOperators.statsSnapshot()
        var rustHits = 0L
        var kotlinHits = 0L
        var fallbacks = 0L
        var shadowDiffs = 0L
        for (op in WINNING_FOUR_OPS) {
            val s = snap.getValue(op)
            rustHits += s.rustOnAdopted + s.rustShadowMatch + s.rustShadowDiff
            kotlinHits += s.kotlinOnly
            fallbacks += s.rustFallback
            shadowDiffs += s.rustShadowDiff
        }
        return OpCounterSnapshot(rustHits, kotlinHits, fallbacks, shadowDiffs)
    }

    private data class LatencyMetrics(
        val p50Us: Long,
        val p95Us: Long,
        val p99Us: Long,
        val meanUs: Long
    )

    private fun computeLatencyMetrics(samples: LongArray, count: Int, sumUs: Long): LatencyMetrics {
        if (count <= 0) return LatencyMetrics(0L, 0L, 0L, 0L)
        val sorted = samples.copyOf(count)
        sorted.sort()
        val p50 = sorted[count / 2]
        val p95 = sorted[((count * 95) / 100).coerceAtMost(count - 1)]
        val p99 = sorted[((count * 99) / 100).coerceAtMost(count - 1)]
        val mean = sumUs / count.toLong()
        return LatencyMetrics(p50, p95, p99, mean)
    }

    private fun disambiguateCandidates(raw: List<ScreenCandidate>): TargetResolutionResult {
        if (raw.isEmpty()) return TargetResolutionResult.NotFound
        var filteredCount = 0
        val safe = ArrayList<ScreenCandidate>(raw.size)
        for (candidate in raw) {
            if (candidate.node.password || candidate.node.redacted) {
                filteredCount += 1
            } else {
                safe += candidate
            }
        }
        if (safe.isEmpty()) {
            return if (filteredCount > 0) {
                TargetResolutionResult.SensitiveFiltered(filteredCount)
            } else {
                TargetResolutionResult.NotFound
            }
        }
        if (safe.size == 1) return TargetResolutionResult.Unique(safe[0])
        val first = safe[0]
        val second = safe[1]
        val firstActionable = first.node.clickable || first.node.input
        val secondActionable = second.node.clickable || second.node.input
        return if (first.kind.ordinal > second.kind.ordinal || (firstActionable && !secondActionable)) {
            TargetResolutionResult.Unique(first)
        } else {
            TargetResolutionResult.Ambiguous(safe.take(AgentScreenTargetResolver.MAX_CANDIDATES))
        }
    }

    private fun readPssKb(): Long {
        val pss = Debug.getPss()
        if (pss > 0L) return pss
        val memInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memInfo)
        return memInfo.totalPss.toLong()
    }

    private fun buildGuiSearchFixture(size: Int): GuiSearchFixture {
        val nodes = makeGuiNodes(size)
        val snapshot = ScreenPageSnapshot(0, "s-gui", "com.example.chat", 7L, nodes)
        val targetPrimary = ScreenTarget(
            byText = listOf("搜索", "Settings"),
            byDescription = listOf("搜索")
        )
        val targetRepeat = ScreenTarget(
            byText = listOf("搜索", "Settings"),
            byDescription = listOf("搜索")
        )
        val refRes = AgentScreenTargetResolver.disambiguate(targetPrimary, nodes)
        val refIndices = when (refRes) {
            is TargetResolutionResult.Unique -> listOf(refRes.candidate.node.index)
            is TargetResolutionResult.Ambiguous -> refRes.candidates.map { it.node.index }
            else -> emptyList()
        }
        val refSummary = when (refRes) {
            is TargetResolutionResult.Unique -> AgentScreenTargetResolver.describeCandidates(listOf(refRes.candidate))
            is TargetResolutionResult.Ambiguous -> AgentScreenTargetResolver.describeCandidates(refRes.candidates)
            else -> ""
        }
        return GuiSearchFixture(
            snapshot = snapshot,
            pageSignature = AgentScreenPageTracker.pageSignature(snapshot, preserveTimeAndNumbers = false),
            targetPrimary = targetPrimary,
            targetRepeat = targetRepeat,
            refPrimarySummary = refSummary,
            refPrimaryIndices = refIndices,
            refPrimaryKind = refRes::class.simpleName.orEmpty()
        )
    }

    private fun buildScrollDiffFixture(size: Int): ScrollDiffFixture {
        // 9 frames -> 8 consecutive transitions:
        // 0->1..5->6 forward scroll, 6->7 unchanged (no-progress), 7->8 bounce back to frame 5 (cycle).
        val baseFrames = (0..6).map { frameIdx ->
            val nodes = (0 until size).map { i ->
                val text = when {
                    i == 0 -> "状态栏 14:${(30 + frameIdx).toString().padStart(2, '0')}"
                    i == size - 1 -> if (frameIdx == 6) "已到底部" else "加载更多"
                    else -> "聊天记录 Row ${i + frameIdx * 3} message"
                }
                makeNode(i + frameIdx * 2, text, (i % 6) + 1, password = i % 29 == 0)
            }
            ScreenPageSnapshot(0, "s-scroll", "com.example.feed", (frameIdx + 1).toLong(), nodes)
        }
        val duplicateFrame = baseFrames[6].copy(generation = 8L)
        val cycleFrame = baseFrames[5].copy(generation = 9L)
        val frames = baseFrames + listOf(duplicateFrame, cycleFrame)

        val changedFlags = ArrayList<Boolean>(frames.size - 1)
        val added = ArrayList<List<Int>>(frames.size - 1)
        val removed = ArrayList<List<Int>>(frames.size - 1)
        val changed = ArrayList<List<Int>>(frames.size - 1)
        val beforeSigs = ArrayList<String>(frames.size - 1)
        val afterSigs = ArrayList<String>(frames.size - 1)
        val recent = ArrayDeque<String>(64)
        var noProgress = 0
        var anyCycle = false
        for (i in 0 until frames.size - 1) {
            val d = AgentScreenPageTracker.diff(frames[i], frames[i + 1], false) as ScreenPageDiffResult.Diff
            changedFlags += d.pageChanged
            added += d.addedIndices
            removed += d.removedIndices
            changed += d.changedIndices
            beforeSigs += d.beforeSignature
            afterSigs += d.afterSignature
            if (recent.isEmpty()) recent.addLast(d.beforeSignature)
            val prev = recent.lastOrNull()
            if (d.beforeSignature != d.afterSignature && prev != null && d.afterSignature != prev) {
                for (j in 0 until (recent.size - 1)) {
                    if (recent[j] == d.afterSignature) {
                        anyCycle = true
                        break
                    }
                }
            }
            recent.addLast(d.afterSignature)
            noProgress = if (!d.pageChanged) noProgress + 1 else 0
        }
        return ScrollDiffFixture(
            frames = frames,
            refChangedFlags = changedFlags,
            refAdded = added,
            refRemoved = removed,
            refChanged = changed,
            refBeforeSigs = beforeSigs,
            refAfterSigs = afterSigs,
            refNoProgressFinal = noProgress,
            refAnyCycle = anyCycle
        )
    }

    private fun buildActionVerifyFixture(size: Int): List<ActionVerifyStep> {
        val launcher = ScreenPageSnapshot(
            0, "s-act", "com.example.launcher", 1L,
            (0 until size).map { i -> makeNode(i, if (i == 0) "桌面设置图标" else "应用 $i", (i % 5) + 1) }
        )
        val settingsMain = ScreenPageSnapshot(
            0, "s-act", "com.example.settings", 2L,
            (0 until size).map { i ->
                val text = when (i) {
                    1 -> "14:32"
                    size - 1 -> "电池与性能"
                    else -> "设置项 $i"
                }
                makeNode(i, text, (i % 5) + 1)
            }
        )
        val batteryTop = ScreenPageSnapshot(
            0, "s-act", "com.example.settings", 3L,
            (0 until size).map { i ->
                val text = when (i) {
                    1 -> "14:33"
                    size - 2 -> "省电模式"
                    size - 1 -> "保存中"
                    else -> "电池统计 $i"
                }
                makeNode(i, text, (i % 5) + 1, checked = false)
            }
        )
        val batteryScrolled = ScreenPageSnapshot(
            0, "s-act", "com.example.settings", 4L,
            (0 until size).map { i ->
                val text = when (i) {
                    1 -> "14:33"
                    size - 2 -> "省电模式"
                    size - 1 -> "后台耗电"
                    else -> "电池明细 $i"
                }
                makeNode(i, text, (i % 5) + 1, checked = false)
            }
        )
        val toggleEnabled = ScreenPageSnapshot(
            0, "s-act", "com.example.settings", 5L,
            (0 until size).map { i ->
                val text = when (i) {
                    1 -> "14:34"
                    size - 2 -> "省电模式"
                    size - 1 -> "保存中"
                    else -> "电池明细 $i"
                }
                makeNode(i, text, (i % 5) + 1, checked = (i == size - 2))
            }
        )
        val savedDone = ScreenPageSnapshot(
            0, "s-act", "com.example.settings", 6L,
            (0 until size).map { i ->
                val text = when (i) {
                    1 -> "14:34"
                    size - 2 -> "省电模式"
                    size - 1 -> "已保存"
                    else -> "电池明细 $i"
                }
                makeNode(i, text, (i % 5) + 1, checked = (i == size - 2))
            }
        )

        val specs = listOf(
            Triple("launch", "launch_app", Triple(launcher, settingsMain, ScreenActionCondition.AppForeground("com.example.settings"))),
            Triple("observe", "read_screen", Triple(settingsMain, batteryTop, ScreenActionCondition.PageChanged(null))),
            Triple("scroll", "scroll_down", Triple(batteryTop, batteryScrolled, ScreenActionCondition.PageChanged("后台耗电"))),
            Triple("tap", "toggle_power_save", Triple(batteryScrolled, toggleEnabled, ScreenActionCondition.CheckedState("省电模式", true))),
            Triple("verify", "confirm_saved", Triple(toggleEnabled, savedDone, ScreenActionCondition.TextPresent("已保存"))),
            Triple("extract", "confirm_idle", Triple(toggleEnabled, savedDone, ScreenActionCondition.TextAbsent("保存中")))
        )
        return specs.map { (targetKey, actionKey, triple) ->
            val (b, a, cond) = triple
            val ref = AgentScreenPageTracker.verifyAction(b, a, cond, preserveTimeAndNumbers = false)
            ActionVerifyStep(
                targetKey = targetKey,
                actionKey = actionKey,
                before = b,
                after = a,
                condition = cond,
                goal = "打开省电模式并确认已保存",
                isSideEffecting = actionKey == "toggle_power_save",
                refStatus = ref.status,
                refEvidence = ref.evidenceIndices,
                refReason = ref.reason,
                refPageChanged = ref.pageChanged
            )
        }
    }

    private fun buildRetrievalFixture(size: Int, queries: List<String>): RetrievalFixture {
        val topics = arrayOf(
            "打开微信搜索联系人和聊天记录 WeChat search",
            "系统电池续航与后台应用耗电管理 battery usage",
            "蓝牙耳机音频连接延迟优化 bluetooth audio",
            "无线网络 WiFi 密码与代理设置 network config",
            "应用设置备份与导出恢复 settings backup",
            "深色主题配色与字体显示 dark theme ui",
            "消息通知铃声与免打扰时间 notification sound",
            "聊天记录导出 pdf 文档归档 export pdf",
            "本地语音输入识别模型下载 voice input",
            "离线模型推理量化性能测试 offline model"
        )
        val scopeToken = "scope-main"
        val revokedIds = (0 until size step 47).map { "mem-${it.toString().padStart(4, '0')}" }
        val revokedSet = revokedIds.toHashSet()
        val inputs = ArrayList<AgentKernelBinaryCodec.RetrievalCandidateInput>(size)
        val authorizedChunks = ArrayList<AgentMemoryChunkRecord>(size)
        val unauthorizedOrRevoked = HashSet<String>()

        for (i in 0 until size) {
            val id = "mem-${i.toString().padStart(4, '0')}"
            val isForeign = i > 0 && i % 17 == 0
            val isDeleted = i > 0 && i % 31 == 0
            val isUnauthorized = i > 0 && i % 43 == 0
            val docScope = if (isForeign) "scope-other" else scopeToken
            val text = "${topics[i % topics.size]} note $i"
            inputs += AgentKernelBinaryCodec.RetrievalCandidateInput(
                id = id,
                scopeToken = docScope,
                text = text,
                authorized = !isUnauthorized,
                deleted = isDeleted
            )
            if (isForeign || isDeleted || isUnauthorized || id in revokedSet) {
                unauthorizedOrRevoked += id
            } else {
                authorizedChunks += AgentMemoryChunkRecord(
                    chunkId = "c-$i",
                    memoryId = id,
                    spaceId = scopeToken,
                    position = 0,
                    text = text,
                    contentHash = "h-$i",
                    estimatedTokens = 16,
                    sourceHash = "s-$i"
                )
            }
        }
        val topK = 5
        val refTopIds = queries.map { q ->
            AgentMemoryLexicalRanker.rank(q, authorizedChunks)
                .take(topK)
                .map { it.chunk.memoryId }
        }
        return RetrievalFixture(
            scopeToken = scopeToken,
            revokedIds = revokedIds,
            revokedSet = revokedSet,
            queries = queries,
            topK = topK,
            inputs = inputs,
            unauthorizedOrRevokedIds = unauthorizedOrRevoked,
            authorizedChunks = authorizedChunks,
            refTopIdsByQuery = refTopIds
        )
    }

    private fun buildCompositeFixture(): CompositeFixture {
        val actionSteps = buildActionVerifyFixture(256).take(4)
        val (finalBefore, finalAfter) = makeScrollPair(256, "保存中", "已保存", 10)
        val finalRef = AgentScreenPageTracker.diff(finalBefore, finalAfter, false) as ScreenPageDiffResult.Diff
        return CompositeFixture(
            memoryFixture = buildRetrievalFixture(512, listOf("微信 搜索", "settings backup")),
            scrollFixture = buildScrollDiffFixture(256),
            guiFixture = buildGuiSearchFixture(512),
            actionSteps = actionSteps,
            finalBefore = finalBefore,
            finalAfter = finalAfter,
            finalRefSig = finalRef.afterSignature
        )
    }

    private fun makeNode(
        index: Int,
        text: String,
        depth: Int,
        desc: String = "",
        password: Boolean = false,
        redacted: Boolean = false,
        checked: Boolean = false
    ): A11yNode = A11yNode(
        index = index,
        depth = depth,
        text = text,
        desc = desc,
        cls = "android.widget.TextView",
        rect = A11yRect(16, (index % 30) * 48, 320, 48),
        clickable = index % 2 == 0,
        input = false,
        checked = checked,
        selected = false,
        scrollable = index % 13 == 0,
        password = password,
        redacted = redacted,
        ref = A11yNodeRef(7L, index.coerceAtLeast(0) % A11yLimits.MAX_NODES)
    )

    private fun makeGuiNodes(n: Int): List<A11yNode> = (0 until n).map { i ->
        val text = when {
            i == n - 1 -> "搜索"
            i % 7 == 0 -> "搜索联系人 Search"
            i % 11 == 0 -> "Settings 消息设置"
            i % 19 == 0 -> "密码输入框"
            else -> "常规选项文本 item $i"
        }
        val desc = if (i == n - 1) "搜索" else ""
        makeNode(
            index = i,
            text = text,
            depth = (i % 8) + 1,
            desc = desc,
            password = i % 19 == 0,
            redacted = i % 37 == 0
        )
    }

    private fun makeScrollPair(
        n: Int,
        beforeTail: String,
        afterTail: String,
        indexOffset: Int
    ): Pair<ScreenPageSnapshot, ScreenPageSnapshot> {
        val beforeNodes = (0 until n).map { i ->
            val text = when (i) {
                0 -> "顶部旧行"
                1 -> "14:32"
                n - 1 -> beforeTail
                else -> "行${i + indexOffset}"
            }
            makeNode(i, text, (i % 6) + 1)
        }
        val afterNodes = (1..n).map { i ->
            val text = when (i) {
                1 -> "14:33"
                n - 1 -> afterTail
                n -> "滚动新行"
                else -> "行${i + indexOffset}"
            }
            makeNode(i, text, if (i == n - 1) 2 else (i % 6) + 1)
        }
        return ScreenPageSnapshot(0, "s-comp", "com.example.settings", 1L, beforeNodes) to
            ScreenPageSnapshot(0, "s-comp", "com.example.settings", 2L, afterNodes)
    }

    companion object {
        const val LOG_TAG: String = "MCA-V26-KERNEL-AB"
        const val CSV_FILE_NAME: String = "v26-kernel-real-task-ab.csv"
        const val JSON_FILE_NAME: String = "v26-kernel-real-task-ab.json"
        const val DEFAULT_WARMUP_ITERS: Int = 10
        const val DEFAULT_MEASURED_ITERS: Int = 50
        const val DEFAULT_COMPOSITE_ITERS: Int = 20

        const val WORKLOAD_GUI_SEARCH: String = "gui_search_pipeline"
        const val WORKLOAD_SCROLL_DIFF: String = "scroll_diff_pipeline"
        const val WORKLOAD_ACTION_VERIFY: String = "action_verify_pipeline"
        const val WORKLOAD_MEMORY_RETRIEVAL: String = "memory_retrieval_pipeline"
        const val WORKLOAD_COMPOSITE_E2E: String = "composite_gui_e2e"

        const val CSV_HEADER: String =
            "group,workload,size,iterations,p50_us,p95_us,p99_us,mean_us," +
                "speedup_vs_b,p95_delta_pct,pss_kb_before,pss_kb_after,pss_delta_kb," +
                "java_heap_kb,parity_diffs,shadow_diffs,fallbacks,rust_hits,kotlin_hits,gate_pass"

        private val WINNING_FOUR_OPS: Set<AgentKernelOp> = setOf(
            AgentKernelOp.GUI_CANDIDATES,
            AgentKernelOp.PAGE_DIFF,
            AgentKernelOp.ACTION_VERIFY,
            AgentKernelOp.RETRIEVAL_RANK
        )

        private val RETRIEVAL_QUERIES: List<String> = listOf(
            "微信 搜索",
            "电池 耗电",
            "蓝牙 音频",
            "WiFi 密码",
            "settings backup",
            "dark theme",
            "notification sound",
            "export pdf",
            "语音 输入",
            "离线 模型"
        )

        /**
         * Measured adaptive optimal candidate derived from v2.5 `14-RUST-JNI-PERFORMANCE.csv`.
         * Strictly opt-in inside this test; production default remains [AgentKernelConfig.ALL_OFF].
         */
        private val GROUP_F_ADAPTIVE_OPTIMAL: AgentKernelConfig = AgentKernelConfig.FAST_FOUR_CANDIDATE.copy(
            minGuiNodesForNative = 128,
            minPageDiffNodesForNative = 128,
            minActionVerifyNodesForNative = 128,
            minRetrievalCandidatesForNative = 48,
            minProtocolBytesForNative = 16_384,
            minContextBytesForNative = 65_536
        )

        private fun formatFixed(value: Double, decimals: Int): String =
            String.format(Locale.US, "%.${decimals}f", value)
    }
}
