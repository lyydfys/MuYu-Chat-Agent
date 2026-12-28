package com.muyuchat.mca.agent.kernel

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.muyuchat.core.agent.runtime.AgentJsonParseResult
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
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
import com.muyuchat.mca.agent.tools.ScreenPageDiffResult
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end A–F real-pipeline instrumentation benchmark for MCA Agent 2.5 Rust Kernel V2.
 *
 * Every timed iteration enters [AgentKernelOperators] with raw Kotlin business objects (never
 * pre-encoded wire bytes), capturing input prep, encode, JNI round-trip, Rust compute, decode,
 * validation, and adoption costs across Groups B (Kotlin OFF), C (Shadow), D (single op ON),
 * E (fast-4 combo ON), and F (adaptive input-size thresholds ON).
 *
 * Instrumentation args (all optional):
 * - `-e benchOp gui_candidates|page_diff|action_verify|retrieval_rank|protocol_scan`
 * - `-e benchGroup B_KOTLIN_OFF|C_SHADOW|D_SINGLE_ON|E_FAST_FOUR_ON|F_ADAPTIVE_ON|F_ADAPTIVE_PROTO_PROBE`
 * - `-e benchWarmup <int>` (default 20)
 * - `-e benchIters <int>` (default 100)
 *
 * Emits single-line CSV rows tagged `MCA-V25-KERNEL-BENCH` to logcat and writes
 * `v25-kernel-ab.csv` under `targetContext.filesDir`.
 */
@RunWith(AndroidJUnit4::class)
class AgentKernelAbBenchmarkTest {

    private data class GroupSpec(
        val name: String,
        val config: AgentKernelConfig
    )

    private val jsonCodec = StrictAgentJsonCodec()

    @Test
    fun benchmarkEndToEndGroupsBToF() {
        if (!JniAgentKernelTransport.ensureLoaded()) {
            Log.w(LOG_TAG, "LIBRARY_UNAVAILABLE")
            Assume.assumeTrue("LIBRARY_UNAVAILABLE: libmca_agent_kernel.so not loaded", false)
            return
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val onlyOp = args.getString("benchOp")?.trim()?.takeIf { it.isNotEmpty() }
        val onlyGroup = args.getString("benchGroup")?.trim()?.takeIf { it.isNotEmpty() }
        val warmupIters = args.getString("benchWarmup")?.toIntOrNull()?.coerceIn(1, 200)
            ?: DEFAULT_WARMUP_ITERS
        val measuredIters = args.getString("benchIters")?.toIntOrNull()?.coerceIn(10, 1000)
            ?: DEFAULT_MEASURED_ITERS

        val runtime = AgentKernelRuntime(transport = JniAgentKernelTransport)
        val csvRows = ArrayList<String>(160).apply { add(CSV_HEADER) }
        Log.i(LOG_TAG, CSV_HEADER)
        try {
            if (onlyOp == null || onlyOp == "gui_candidates") {
                runGuiCandidatesMatrix(runtime, onlyGroup, warmupIters, measuredIters, csvRows)
            }
            if (onlyOp == null || onlyOp == "page_diff") {
                runPageDiffMatrix(runtime, onlyGroup, warmupIters, measuredIters, csvRows)
            }
            if (onlyOp == null || onlyOp == "action_verify") {
                runActionVerifyMatrix(runtime, onlyGroup, warmupIters, measuredIters, csvRows)
            }
            if (onlyOp == null || onlyOp == "retrieval_rank") {
                runRetrievalRankMatrix(runtime, onlyGroup, warmupIters, measuredIters, csvRows)
            }
            if (onlyOp == null || onlyOp == "protocol_scan") {
                runProtocolScanMatrix(runtime, onlyGroup, warmupIters, measuredIters, csvRows)
            }
        } finally {
            runtime.applyConfig(AgentKernelConfig.ALL_OFF, resetStats = true)
            runtime.shutdown()
        }

        val outFile = File(context.filesDir, CSV_FILE_NAME)
        outFile.writeText(csvRows.joinToString("\n") + "\n", Charsets.UTF_8)
        Log.i(LOG_TAG, "WROTE_CSV path=${outFile.absolutePath} rows=${csvRows.size - 1}")
    }

    /**
     * Verifies corrupt/oversize payloads and simulated circuit-breaker trips fall back cleanly
     * to Kotlin without crashes, and confirms zero-PII diagnostics JSON formatting.
     */
    @Test
    fun verifyFallbackAndCircuitBreakerOnDevice() {
        val loaded = JniAgentKernelTransport.ensureLoaded()
        if (loaded) {
            val bad = JniAgentKernelTransport.compute(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte()))
            val decoded = AgentKernelFrameCodec.decodeResponse(
                bad, AgentKernelOp.GUI_CANDIDATES, 0L, AgentKernelFrameCodec.PROTOCOL_MAJOR_V1
            )
            assertTrue(decoded is AgentKernelFrameCodec.DecodeOutcome.Ok)
            assertEquals(
                AgentKernelStatus.FRAME_ERROR,
                (decoded as AgentKernelFrameCodec.DecodeOutcome.Ok).response.status
            )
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
        val expected = AgentScreenTargetResolver.candidates(target, nodes).map { it.node.index }

        val runtime = AgentKernelRuntime(
            transport = corruptTransport,
            config = AgentKernelConfig.ALL_OFF,
            telemetry = AgentKernelTelemetry(32)
        )
        try {
            // 1. Oversize payload must fall back cleanly without crashing.
            val oversize = ByteArray(AgentKernelFrameCodec.MAX_PAYLOAD_BYTES + 1)
            val oversizeRes = runtime.invokeBytes(AgentKernelOp.PROTOCOL_SCAN, oversize)
            assertTrue(oversizeRes is AgentKernelRuntime.KernelCallResult.Fallback)
            assertEquals(
                "limit_exceeded_input",
                (oversizeRes as AgentKernelRuntime.KernelCallResult.Fallback).reason
            )

            // 2. Consecutive corrupt responses trip circuit breaker and fall back to Kotlin.
            runtime.applyConfig(
                AgentKernelConfig.singleOpOn(AgentKernelOp.GUI_CANDIDATES).copy(
                    minGuiNodesForNative = 0,
                    circuitBreakerThreshold = 2
                ),
                resetStats = true
            )
            val r1 = AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, runtime)
            val r2 = AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, runtime)
            val r3 = AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, runtime)
            assertEquals(expected, r1.map { it.node.index })
            assertEquals(expected, r2.map { it.node.index })
            assertEquals(expected, r3.map { it.node.index })
            assertEquals(AgentKernelMode.OFF, runtime.modeFor(AgentKernelOp.GUI_CANDIDATES))

            val json = AgentKernelDiagnostics.toJson(runtime)
            assertTrue(json.contains("\"trippedOperators\":[\"GUI_CANDIDATES\"]"))
            assertFalse(json.contains("搜索"))
            assertFalse(json.contains("常规选项文本"))

            // 3. applyConfig with resetStats clears tripped breaker and counters.
            runtime.applyConfig(AgentKernelConfig.ALL_OFF, resetStats = true)
            assertTrue(runtime.diagnostics().trippedOperators.isEmpty())
            assertEquals(0L, AgentKernelOperators.statsSnapshot().getValue(AgentKernelOp.GUI_CANDIDATES).totalCalls)
        } finally {
            runtime.shutdown()
        }
    }

    private fun runGuiCandidatesMatrix(
        runtime: AgentKernelRuntime,
        onlyGroup: String?,
        warmupIters: Int,
        measuredIters: Int,
        out: MutableList<String>
    ) {
        val target = ScreenTarget(byText = listOf("搜索", "确定"), byDescription = listOf("搜索"))
        val groups = groupsFor(AgentKernelOp.GUI_CANDIDATES, includeProtoProbe = false)
        for (n in intArrayOf(64, 128, 256, 512, 1024)) {
            val nodes = makeGuiNodes(n)
            val refIndices = AgentScreenTargetResolver.candidates(target, nodes).map { it.node.index }
            for (group in groups) {
                if (onlyGroup != null && onlyGroup != group.name) continue
                measureCell(
                    runtime = runtime,
                    group = group,
                    op = AgentKernelOp.GUI_CANDIDATES,
                    opName = "gui_candidates",
                    sizeLabel = "$n",
                    warmupIters = warmupIters,
                    measuredIters = measuredIters,
                    runAndCheckParity = {
                        val got = AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, runtime)
                            .map { it.node.index }
                        got == refIndices
                    },
                    runOnce = {
                        AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, runtime).isNotEmpty()
                    },
                    out = out
                )
            }
        }
    }

    private fun runPageDiffMatrix(
        runtime: AgentKernelRuntime,
        onlyGroup: String?,
        warmupIters: Int,
        measuredIters: Int,
        out: MutableList<String>
    ) {
        val groups = groupsFor(AgentKernelOp.PAGE_DIFF, includeProtoProbe = false)
        for (n in intArrayOf(64, 128, 256, 512)) {
            val (before, after) = makeScrollPagePair(n)
            val ref = AgentScreenPageTracker.diff(before, after, false) as ScreenPageDiffResult.Diff
            for (group in groups) {
                if (onlyGroup != null && onlyGroup != group.name) continue
                measureCell(
                    runtime = runtime,
                    group = group,
                    op = AgentKernelOp.PAGE_DIFF,
                    opName = "page_diff",
                    sizeLabel = "$n",
                    warmupIters = warmupIters,
                    measuredIters = measuredIters,
                    runAndCheckParity = {
                        val got = AgentKernelOperators.diffPages(before, after, false, runtime)
                        got is ScreenPageDiffResult.Diff &&
                            got.pageChanged == ref.pageChanged &&
                            got.beforeSignature == ref.beforeSignature &&
                            got.afterSignature == ref.afterSignature &&
                            got.addedIndices == ref.addedIndices &&
                            got.removedIndices == ref.removedIndices &&
                            got.changedIndices == ref.changedIndices
                    },
                    runOnce = {
                        val got = AgentKernelOperators.diffPages(before, after, false, runtime)
                        got is ScreenPageDiffResult.Diff && got.pageChanged
                    },
                    out = out
                )
            }
        }
    }

    private fun runActionVerifyMatrix(
        runtime: AgentKernelRuntime,
        onlyGroup: String?,
        warmupIters: Int,
        measuredIters: Int,
        out: MutableList<String>
    ) {
        val condition = ScreenActionCondition.TextPresent("已保存")
        val groups = groupsFor(AgentKernelOp.ACTION_VERIFY, includeProtoProbe = false)
        for (n in intArrayOf(64, 128, 256, 512)) {
            val (before, after) = makeScrollPagePair(n)
            val ref = AgentScreenPageTracker.verifyAction(before, after, condition, false)
            for (group in groups) {
                if (onlyGroup != null && onlyGroup != group.name) continue
                measureCell(
                    runtime = runtime,
                    group = group,
                    op = AgentKernelOp.ACTION_VERIFY,
                    opName = "action_verify",
                    sizeLabel = "$n",
                    warmupIters = warmupIters,
                    measuredIters = measuredIters,
                    runAndCheckParity = {
                        val got = AgentKernelOperators.verifyAction(before, after, condition, false, runtime)
                        got.status == ref.status &&
                            got.pageChanged == ref.pageChanged &&
                            got.evidenceIndices == ref.evidenceIndices &&
                            got.reason == ref.reason
                    },
                    runOnce = {
                        AgentKernelOperators.verifyAction(before, after, condition, false, runtime).status ==
                            ActionVerificationStatus.SATISFIED
                    },
                    out = out
                )
            }
        }
    }

    private fun runRetrievalRankMatrix(
        runtime: AgentKernelRuntime,
        onlyGroup: String?,
        warmupIters: Int,
        measuredIters: Int,
        out: MutableList<String>
    ) {
        val revoked = listOf("mem-0005")
        val topK = 5
        val groups = groupsFor(AgentKernelOp.RETRIEVAL_RANK, includeProtoProbe = false)
        for (n in intArrayOf(16, 64, 128, 256, 512)) {
            val chunks = (0 until n).map { i ->
                AgentMemoryChunkRecord(
                    chunkId = "c-$i",
                    memoryId = "mem-${i.toString().padStart(4, '0')}",
                    spaceId = if (i > 0 && i % 17 == 0) "other" else "scope-1",
                    position = 0,
                    text = if (i % 5 == 0) "打开微信搜索联系人和聊天记录" else "系统电池续航与后台应用耗电管理设置",
                    contentHash = "h-$i",
                    estimatedTokens = 16,
                    sourceHash = "s-$i"
                )
            }
            val inputs = chunks.map { c ->
                AgentKernelBinaryCodec.RetrievalCandidateInput(c.memoryId, c.spaceId, c.text, authorized = true)
            }
            val authorizedChunks = chunks.filter { it.spaceId == "scope-1" && it.memoryId !in revoked }
            val refIds = AgentMemoryLexicalRanker.rank("微信 搜索", authorizedChunks)
                .take(topK).map { it.chunk.memoryId }
            for (group in groups) {
                if (onlyGroup != null && onlyGroup != group.name) continue
                val isShadow = group.config.modeFor(AgentKernelOp.RETRIEVAL_RANK) == AgentKernelMode.SHADOW
                measureCell(
                    runtime = runtime,
                    group = group,
                    op = AgentKernelOp.RETRIEVAL_RANK,
                    opName = "retrieval_rank",
                    sizeLabel = "$n",
                    warmupIters = warmupIters,
                    measuredIters = measuredIters,
                    runAndCheckParity = {
                        val rustResp = AgentKernelOperators.rankRetrieval(
                            "scope-1", "微信 搜索", topK, revoked, inputs, runtime = runtime
                        )
                        val gotIds = if (rustResp != null) {
                            rustResp.results.map { it.id }
                        } else {
                            AgentMemoryLexicalRanker.rank("微信 搜索", authorizedChunks)
                                .take(topK).map { it.chunk.memoryId }
                        }
                        if (isShadow) {
                            AgentMemoryLexicalRanker.rank("微信 搜索", authorizedChunks)
                                .take(topK).map { it.chunk.memoryId } == refIds && gotIds == refIds
                        } else {
                            gotIds == refIds
                        }
                    },
                    runOnce = {
                        if (isShadow) {
                            val kotlinHits = AgentMemoryLexicalRanker.rank("微信 搜索", authorizedChunks)
                            val rustHits = AgentKernelOperators.rankRetrieval(
                                "scope-1", "微信 搜索", topK, revoked, inputs, runtime = runtime
                            )
                            kotlinHits.isNotEmpty() && rustHits != null
                        } else {
                            val rustHits = AgentKernelOperators.rankRetrieval(
                                "scope-1", "微信 搜索", topK, revoked, inputs, runtime = runtime
                            )
                            if (rustHits != null) {
                                rustHits.results.isNotEmpty()
                            } else {
                                AgentMemoryLexicalRanker.rank("微信 搜索", authorizedChunks).isNotEmpty()
                            }
                        }
                    },
                    out = out
                )
            }
        }
    }

    private fun runProtocolScanMatrix(
        runtime: AgentKernelRuntime,
        onlyGroup: String?,
        warmupIters: Int,
        measuredIters: Int,
        out: MutableList<String>
    ) {
        val groups = groupsFor(AgentKernelOp.PROTOCOL_SCAN, includeProtoProbe = true)
        val specs = arrayOf(
            "512B" to 512,
            "2KiB" to 2 * 1024,
            "8KiB" to 8 * 1024,
            "32KiB" to 32 * 1024
        )
        for ((label, byteLen) in specs) {
            val rawText = buildValidProtocolJson(byteLen)
            for (group in groups) {
                if (onlyGroup != null && onlyGroup != group.name) continue
                val isShadow = group.config.modeFor(AgentKernelOp.PROTOCOL_SCAN) == AgentKernelMode.SHADOW
                measureCell(
                    runtime = runtime,
                    group = group,
                    op = AgentKernelOp.PROTOCOL_SCAN,
                    opName = "protocol_scan",
                    sizeLabel = label,
                    warmupIters = warmupIters,
                    measuredIters = measuredIters,
                    runAndCheckParity = {
                        val scanned = AgentKernelOperators.scanProtocol(rawText, true, runtime)
                        val parsed = jsonCodec.parse(rawText) is AgentJsonParseResult.Parsed
                        if (scanned != null) {
                            scanned.complete && scanned.status == "complete" && parsed
                        } else {
                            parsed
                        }
                    },
                    runOnce = {
                        if (isShadow) {
                            val scanned = AgentKernelOperators.scanProtocol(rawText, true, runtime)
                            val parsed = jsonCodec.parse(rawText) is AgentJsonParseResult.Parsed
                            scanned != null && scanned.complete && parsed
                        } else {
                            val scanned = AgentKernelOperators.scanProtocol(rawText, true, runtime)
                            if (scanned != null) {
                                scanned.complete
                            } else {
                                jsonCodec.parse(rawText) is AgentJsonParseResult.Parsed
                            }
                        }
                    },
                    out = out
                )
            }
        }
    }

    private fun groupsFor(op: AgentKernelOp, includeProtoProbe: Boolean): List<GroupSpec> {
        val zeroThresholds = AgentKernelConfig.ALL_OFF.copy(
            minGuiNodesForNative = 0,
            minPageDiffNodesForNative = 0,
            minActionVerifyNodesForNative = 0,
            minContextBytesForNative = 0,
            minProtocolBytesForNative = 0,
            minRetrievalCandidatesForNative = 0
        )
        val list = mutableListOf(
            GroupSpec("B_KOTLIN_OFF", AgentKernelConfig.ALL_OFF),
            GroupSpec(
                "C_SHADOW",
                AgentKernelConfig.ALL_SHADOW.copy(
                    minGuiNodesForNative = 0,
                    minPageDiffNodesForNative = 0,
                    minActionVerifyNodesForNative = 0,
                    minContextBytesForNative = 0,
                    minProtocolBytesForNative = 0,
                    minRetrievalCandidatesForNative = 0
                )
            ),
            GroupSpec(
                "D_SINGLE_ON",
                AgentKernelConfig.singleOpOn(op).copy(
                    minGuiNodesForNative = zeroThresholds.minGuiNodesForNative,
                    minPageDiffNodesForNative = zeroThresholds.minPageDiffNodesForNative,
                    minActionVerifyNodesForNative = zeroThresholds.minActionVerifyNodesForNative,
                    minContextBytesForNative = zeroThresholds.minContextBytesForNative,
                    minProtocolBytesForNative = zeroThresholds.minProtocolBytesForNative,
                    minRetrievalCandidatesForNative = zeroThresholds.minRetrievalCandidatesForNative
                )
            ),
            GroupSpec(
                "E_FAST_FOUR_ON",
                AgentKernelConfig.FAST_FOUR_CANDIDATE.copy(
                    minGuiNodesForNative = 0,
                    minPageDiffNodesForNative = 0,
                    minActionVerifyNodesForNative = 0,
                    minRetrievalCandidatesForNative = 0
                )
            ),
            GroupSpec("F_ADAPTIVE_ON", AgentKernelConfig.ADAPTIVE_CANDIDATE)
        )
        if (includeProtoProbe) {
            list += GroupSpec(
                "F_ADAPTIVE_PROTO_PROBE",
                AgentKernelConfig.ADAPTIVE_CANDIDATE.copy(protocolScan = AgentKernelMode.ON)
            )
        }
        return list
    }

    private fun measureCell(
        runtime: AgentKernelRuntime,
        group: GroupSpec,
        op: AgentKernelOp,
        opName: String,
        sizeLabel: String,
        warmupIters: Int,
        measuredIters: Int,
        runAndCheckParity: () -> Boolean,
        runOnce: () -> Boolean,
        out: MutableList<String>
    ) {
        runtime.applyConfig(group.config, resetStats = true)
        System.gc()
        repeat(warmupIters) { runOnce() }
        val parityBefore = runAndCheckParity()
        // Reset stats right after warmup & parity check so diagnostics reflect measuredIters only.
        runtime.applyConfig(group.config, resetStats = true)

        val samples = LongArray(measuredIters)
        val jvm = Runtime.getRuntime()
        val gcBefore = readGcCount()
        var allOk = true
        var sumUs = 0L
        for (i in 0 until measuredIters) {
            val t0 = System.nanoTime()
            val ok = runOnce()
            val elapsedUs = (System.nanoTime() - t0) / 1_000L
            samples[i] = elapsedUs
            sumUs += elapsedUs
            if (!ok) allOk = false
        }
        val gcAfter = readGcCount()
        val javaHeapKb = (jvm.totalMemory() - jvm.freeMemory()) / 1024L
        val nativeHeapKb = Debug.getNativeHeapAllocatedSize() / 1024L
        val memInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memInfo)
        val pssKb = memInfo.totalPss
        val gcCount = if (gcBefore >= 0L && gcAfter >= gcBefore) gcAfter - gcBefore else -1L

        val diag = AgentKernelDiagnostics.snapshot(runtime).operators.first { it.op == op }
        samples.sort()
        val p50Us = samples[measuredIters / 2]
        val p95Us = samples[((measuredIters * 95) / 100).coerceAtMost(measuredIters - 1)]
        val meanUs = sumUs / measuredIters.toLong()
        val parityOk = parityBefore && allOk && diag.rustShadowDiff == 0L
        val modeName = group.config.modeFor(op).name

        val row = "${group.name},$opName,$sizeLabel,$modeName,$warmupIters,$measuredIters," +
            "$p50Us,$p95Us,$meanUs,${diag.avgEncodeUs},${diag.avgComputeUs},${diag.avgDecodeUs}," +
            "$parityOk,${diag.rustFallback},${diag.kotlinOnly},${diag.rustOnAdopted}," +
            "${diag.rustShadowMatch},${diag.rustShadowDiff},$javaHeapKb,$nativeHeapKb,$pssKb,$gcCount"
        out += row
        Log.i(LOG_TAG, row)
    }

    private fun readGcCount(): Long = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: -1L

    private fun makeNode(index: Int, text: String, depth: Int, password: Boolean = false): A11yNode =
        A11yNode(
            index = index,
            depth = depth,
            text = text,
            desc = "",
            cls = "android.widget.TextView",
            rect = A11yRect(16, (index % 30) * 48, 320, 48),
            clickable = index % 2 == 0,
            input = false,
            checked = false,
            selected = false,
            scrollable = false,
            password = password,
            redacted = false,
            ref = A11yNodeRef(7L, index % A11yLimits.MAX_NODES)
        )

    private fun makeGuiNodes(n: Int): List<A11yNode> = (0 until n).map { i ->
        val text = when {
            i == n - 1 -> "搜索"
            i % 7 == 0 -> "搜索联系人"
            i % 11 == 0 -> "消息设置 Item"
            else -> "常规选项文本"
        }
        makeNode(i, text, (i % 8) + 1, password = i % 19 == 0)
    }

    private fun makeScrollPagePair(n: Int): Pair<ScreenPageSnapshot, ScreenPageSnapshot> {
        val beforeNodes = (0 until n).map { i ->
            val text = when (i) {
                0 -> "顶部旧行"
                1 -> "14:32"
                n - 1 -> "保存中"
                else -> "行$i"
            }
            makeNode(i, text, (i % 6) + 1)
        }
        val afterNodes = (1..n).map { i ->
            val text = when (i) {
                1 -> "14:33"
                n - 1 -> "已保存"
                n -> "滚动新行"
                else -> "行$i"
            }
            makeNode(i, text, if (i == n - 1) 2 else (i % 6) + 1)
        }
        return ScreenPageSnapshot(0, "s1", "pkg.a", 1L, beforeNodes) to
            ScreenPageSnapshot(0, "s1", "pkg.a", 2L, afterNodes)
    }

    private fun buildValidProtocolJson(exactBytes: Int): String {
        val prefix = "{\"protocol\":\"prompted_v1\",\"kind\":\"final\",\"text\":\""
        val suffix = "\"}"
        val fillLen = (exactBytes - prefix.length - suffix.length).coerceAtLeast(16)
        return prefix + "x".repeat(fillLen) + suffix
    }

    companion object {
        const val DEFAULT_WARMUP_ITERS: Int = 20
        const val DEFAULT_MEASURED_ITERS: Int = 100
        const val LOG_TAG: String = "MCA-V25-KERNEL-BENCH"
        const val CSV_FILE_NAME: String = "v25-kernel-ab.csv"
        const val CSV_HEADER: String =
            "group,op,size,config_mode,warmup_iters,measured_iters," +
                "p50_us,p95_us,mean_us,encode_us,compute_us,decode_us," +
                "parity_ok,fallback_count,kotlin_calls,rust_on_calls," +
                "shadow_match,shadow_diff,java_heap_kb,native_heap_kb,pss_kb,gc_count"
    }
}
