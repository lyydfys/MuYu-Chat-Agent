package com.muyuchat.mca.agent.kernel

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.muyuchat.core.agent.runtime.AgentJsonParseResult
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.memory.AgentMemoryChunkRecord
import com.muyuchat.mca.agent.memory.AgentMemoryLexicalRanker
import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.routing.AgentTaskRouter
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenPageDiffResult
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Release-grade on-device JNI benchmark comparing Kotlin baselines against Rust V1 JSON
 * (`ByteArray`), Rust V2 Binary (`ByteArray`), and Rust V2 Binary (`DirectByteBuffer`) from the
 * exact same raw Kotlin business inputs (encode + JNI + compute + decode + result check).
 *
 * Args: `-e benchOp <op>` (`gui_candidates`|`page_diff`|`action_verify`|`context_plan`|
 * `retrieval_rank`|`route_suggest`|`protocol_scan`), `-e benchSize <size>`,
 * `-e benchVariant <variant>`, `-e benchParity true` (or `parity`),
 * `-e benchLocalFullChain true` (or `local_full_chain`).
 * Memory columns report per-variant deltas or final-round process snapshots, never exclusive RAM.
 */
@RunWith(AndroidJUnit4::class)
class AgentKernelDeviceBenchmarkTest {

    private data class IterTimings(
        var prepEncodeMicros: Long = 0L,
        var jniComputeMicros: Long = 0L,
        var decodeVerifyMicros: Long = 0L,
        var totalMicros: Long = 0L
    )

    private var onlySize: String? = null
    private var onlyVariant: String? = null
    private var checkParity: Boolean = false
    private var includeLocalFullChain: Boolean = false
    private val jsonCodec = StrictAgentJsonCodec()

    @Test
    fun benchmarkAllOperatorsAcrossTransports() {
        if (!JniAgentKernelTransport.ensureLoaded()) {
            Log.w(CSV_TAG, "LIBRARY_UNAVAILABLE")
            Assume.assumeTrue("LIBRARY_UNAVAILABLE: libmca_agent_kernel.so not loaded", false)
            return
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val onlyOp = args.getString("benchOp")?.trim()?.takeIf { it.isNotEmpty() }
        onlySize = args.getString("benchSize")?.trim()?.takeIf { it.isNotEmpty() }
        onlyVariant = args.getString("benchVariant")?.trim()?.takeIf { it.isNotEmpty() }
        checkParity = parseBoolArg(args.getString("benchParity") ?: args.getString("parity"))
        includeLocalFullChain = parseBoolArg(
            args.getString("benchLocalFullChain") ?: args.getString("local_full_chain")
        )
        val runtime = AgentKernelRuntime(transport = JniAgentKernelTransport)
        val csvLines = ArrayList<String>(256).apply { add(CSV_HEADER) }
        Log.i(CSV_TAG, CSV_HEADER)
        try {
            if (onlyOp == null || onlyOp == "gui_candidates") benchGuiCandidates(runtime, csvLines)
            if (onlyOp == null || onlyOp == "page_diff") benchPageDiff(runtime, csvLines)
            if (onlyOp == null || onlyOp == "action_verify") benchActionVerify(runtime, csvLines)
            if (onlyOp == null || onlyOp == "context_plan") benchContextPlan(runtime, csvLines)
            if (onlyOp == null || onlyOp == "retrieval_rank") benchRetrievalRank(runtime, csvLines)
            if (onlyOp == null || onlyOp == "route_suggest") benchRouteSuggest(runtime, csvLines)
            if (onlyOp == null || onlyOp == "protocol_scan") benchProtocolScan(runtime, csvLines)
        } finally {
            runtime.shutdown()
        }
        val outFile = File(context.filesDir, CSV_FILE_NAME)
        outFile.writeText(csvLines.joinToString("\n") + "\n", Charsets.UTF_8)
        Log.i(CSV_TAG, "WROTE_CSV path=${outFile.absolutePath} rows=${csvLines.size - 1}")
    }

    private fun benchGuiCandidates(runtime: AgentKernelRuntime, out: MutableList<String>) {
        val target = ScreenTarget(byText = listOf("搜索", "确定"), byDescription = listOf("搜索"))
        for (n in intArrayOf(32, 128, 250, 512)) {
            val nodes = makeGuiNodes(n)
            val ref = if (checkParity) AgentScreenTargetResolver.candidates(target, nodes) else emptyList()
            runMatrix(
                runtime, AgentKernelOp.GUI_CANDIDATES, "gui_candidates", "$n",
                kotlinBlock = { t -> timeKotlin(t) { AgentScreenTargetResolver.candidates(target, nodes).isNotEmpty() } },
                v1Encode = { buildGuiV1Json(target, nodes).toByteArray(Charsets.UTF_8) },
                v1Verify = { b -> parseV1Object(b)?.let { jsonArraySize(it, "candidates") > 0 } == true },
                v2Encode = { AgentKernelBinaryCodec.encodeGuiCandidatesRequest(7L, 5, target, nodes) },
                v2Verify = { b -> AgentKernelBinaryCodec.decodeGuiCandidatesResponse(b)?.candidates?.isNotEmpty() == true },
                fullChainBlock = { tr ->
                    runtime.config = AgentKernelConfig(guiCandidates = AgentKernelMode.ON, minGuiNodesForNative = 0, transportMode = tr)
                    AgentKernelOperators.resolveGuiCandidates(7L, target, nodes, runtime).isNotEmpty()
                },
                v1Parity = { b ->
                    val obj = parseV1Object(b) ?: return@runMatrix "v1_parse_failed"
                    if (jsonArraySize(obj, "candidates") == ref.size) null else "v1_count_mismatch"
                },
                v2Parity = { b ->
                    val dec = AgentKernelBinaryCodec.decodeGuiCandidatesResponse(b) ?: return@runMatrix "decode_null"
                    val got = dec.candidates.map { it.index }; val exp = ref.map { it.node.index }
                    if (got == exp) null else "idx:$exp!=$got"
                },
                out = out
            )
        }
    }

    private fun benchPageDiff(runtime: AgentKernelRuntime, out: MutableList<String>) {
        for (n in intArrayOf(250, 512)) {
            val (before, after) = makePagePair(n)
            val ref = if (checkParity) AgentScreenPageTracker.diff(before, after, false) as? ScreenPageDiffResult.Diff else null
            runMatrix(
                runtime, AgentKernelOp.PAGE_DIFF, "page_diff", "$n",
                kotlinBlock = { t ->
                    timeKotlin(t) {
                        val r = AgentScreenPageTracker.diff(before, after, false)
                        r is ScreenPageDiffResult.Diff && r.pageChanged
                    }
                },
                v1Encode = { buildPagePairV1Json(before, after, null).toByteArray(Charsets.UTF_8) },
                v1Verify = { b -> parseV1Object(b)?.let { jsonBool(it, "pageChanged") == true } == true },
                v2Encode = { AgentKernelBinaryCodec.encodePageDiffRequest(before, after, false) },
                v2Verify = { b -> AgentKernelBinaryCodec.decodePageDiffResponse(b)?.pageChanged == true },
                fullChainBlock = { tr ->
                    runtime.config = AgentKernelConfig(pageDiff = AgentKernelMode.ON, minGuiNodesForNative = 0, transportMode = tr)
                    val r = AgentKernelOperators.diffPages(before, after, false, runtime)
                    r is ScreenPageDiffResult.Diff && r.pageChanged
                },
                v1Parity = { b ->
                    val expected = ref ?: return@runMatrix "kotlin_ref_missing"
                    val obj = parseV1Object(b) ?: return@runMatrix "v1_parse_failed"
                    if (jsonBool(obj, "pageChanged") == expected.pageChanged &&
                        jsonStr(obj, "beforeSignature") == expected.beforeSignature
                    ) null else "v1_diff_mismatch"
                },
                v2Parity = { b ->
                    val expected = ref ?: return@runMatrix "kotlin_ref_missing"
                    val dec = AgentKernelBinaryCodec.decodePageDiffResponse(b) ?: return@runMatrix "decode_null"
                    when {
                        dec.pageChanged != expected.pageChanged -> "pageChanged"
                        dec.beforeSignature != expected.beforeSignature -> "beforeSig"
                        dec.afterSignature != expected.afterSignature -> "afterSig"
                        dec.changedIndices != expected.changedIndices -> "changedIndices"
                        else -> null
                    }
                },
                out = out
            )
        }
    }

    private fun benchActionVerify(runtime: AgentKernelRuntime, out: MutableList<String>) {
        val condition = ScreenActionCondition.TextPresent("已保存")
        for (n in intArrayOf(250, 512)) {
            val (before, after) = makePagePair(n)
            val ref = if (checkParity) AgentScreenPageTracker.verifyAction(before, after, condition, false) else null
            runMatrix(
                runtime, AgentKernelOp.ACTION_VERIFY, "action_verify", "$n",
                kotlinBlock = { t ->
                    timeKotlin(t) {
                        AgentScreenPageTracker.verifyAction(before, after, condition, false).status ==
                            ActionVerificationStatus.SATISFIED
                    }
                },
                v1Encode = { buildPagePairV1Json(before, after, "已保存").toByteArray(Charsets.UTF_8) },
                v1Verify = { b -> parseV1Object(b)?.let { jsonStr(it, "status") == "satisfied" } == true },
                v2Encode = { AgentKernelBinaryCodec.encodeActionVerifyRequest(before, after, condition, false) },
                v2Verify = { b -> AgentKernelBinaryCodec.decodeActionVerifyResponse(b)?.status == ActionVerificationStatus.SATISFIED },
                fullChainBlock = { tr ->
                    runtime.config = AgentKernelConfig(actionVerify = AgentKernelMode.ON, minGuiNodesForNative = 0, transportMode = tr)
                    AgentKernelOperators.verifyAction(before, after, condition, false, runtime).status ==
                        ActionVerificationStatus.SATISFIED
                },
                v1Parity = { b ->
                    val expected = ref ?: return@runMatrix "kotlin_ref_missing"
                    val obj = parseV1Object(b) ?: return@runMatrix "v1_parse_failed"
                    if (jsonStr(obj, "status") == expected.status.name.lowercase()) null else "v1_status_mismatch"
                },
                v2Parity = { b ->
                    val expected = ref ?: return@runMatrix "kotlin_ref_missing"
                    val dec = AgentKernelBinaryCodec.decodeActionVerifyResponse(b) ?: return@runMatrix "decode_null"
                    when {
                        dec.status != expected.status -> "status"
                        dec.pageChanged != expected.pageChanged -> "pageChanged"
                        dec.evidenceIndices != expected.evidenceIndices -> "evidence"
                        dec.reason != expected.reason -> "reason"
                        else -> null
                    }
                },
                out = out
            )
        }
    }

    private fun benchContextPlan(runtime: AgentKernelRuntime, out: MutableList<String>) {
        val body = "你好world0123456789".repeat(25)
        for (kb in intArrayOf(1, 8, 64)) {
            val pairCount = (kb * 1024 / 512).coerceAtLeast(1)
            val segments = ArrayList<AgentKernelBinaryCodec.ContextSegmentInput>(pairCount * 2)
            for (i in 0 until pairCount) {
                segments += AgentKernelBinaryCodec.ContextSegmentInput("a-$i", "assistant_envelope", """{"kind":"tool","i":$i}""")
                segments += AgentKernelBinaryCodec.ContextSegmentInput(
                    "t-$i", "tool_result", body, invocationId = "inv-$i", callHash = "h-$i", maxBytes = 16_384L
                )
            }
            val req = AgentKernelBinaryCodec.ContextPlanRequest(
                systemPrompt = "You are MCA.", userGoal = "summarize",
                toolResultToModelBytes = 16_384L, segments = segments
            )
            runMatrix(
                runtime, AgentKernelOp.CONTEXT_PLAN, "context_plan", "${kb}KiB",
                kotlinBlock = { t -> timeKotlin(t) { kotlinContextPlanBaseline(req) > 0L } },
                v1Encode = { buildContextV1Json(req).toByteArray(Charsets.UTF_8) },
                v1Verify = { b -> parseV1Object(b)?.let { jsonBool(it, "paired") == true } == true },
                v2Encode = { AgentKernelBinaryCodec.encodeContextPlanRequest(req) },
                v2Verify = { b -> AgentKernelBinaryCodec.decodeContextPlanResponse(b)?.paired == true },
                fullChainBlock = { tr ->
                    runtime.config = AgentKernelConfig(contextPlan = AgentKernelMode.ON, minContextBytesForNative = 0, transportMode = tr)
                    AgentKernelOperators.planContext(req, runtime)?.paired == true
                },
                v1Parity = { b ->
                    val obj = parseV1Object(b) ?: return@runMatrix "v1_parse_failed"
                    if (jsonBool(obj, "paired") == true) null else "v1_ctx_mismatch"
                },
                v2Parity = { b ->
                    val dec = AgentKernelBinaryCodec.decodeContextPlanResponse(b) ?: return@runMatrix "decode_null"
                    if (dec.paired && dec.segments.size == req.segments.size) null else "ctx_mismatch"
                },
                out = out
            )
        }
    }

    private fun benchRetrievalRank(runtime: AgentKernelRuntime, out: MutableList<String>) {
        val revoked = listOf("mem-0005")
        for (n in intArrayOf(10, 100, 1000)) {
            val chunks = (0 until n).map { i ->
                AgentMemoryChunkRecord(
                    chunkId = "c-$i", memoryId = "mem-${i.toString().padStart(4, '0')}",
                    spaceId = if (i > 0 && i % 17 == 0) "other" else "scope-1", position = 0,
                    text = if (i % 5 == 0) "打开微信搜索联系人和聊天记录" else "系统电池续航与后台应用耗电管理设置",
                    contentHash = "h-$i", estimatedTokens = 16, sourceHash = "s-$i"
                )
            }
            val inputs = chunks.map { c ->
                AgentKernelBinaryCodec.RetrievalCandidateInput(c.memoryId, c.spaceId, c.text, authorized = true)
            }
            val refIds = if (checkParity) {
                AgentMemoryLexicalRanker.rank("微信 搜索", chunks.filter { it.spaceId == "scope-1" && it.memoryId !in revoked })
                    .take(5).map { it.chunk.memoryId }
            } else emptyList()
            runMatrix(
                runtime, AgentKernelOp.RETRIEVAL_RANK, "retrieval_rank", "$n",
                kotlinBlock = { t -> timeKotlin(t) { AgentMemoryLexicalRanker.rank("微信 搜索", chunks).isNotEmpty() } },
                v1Encode = { buildRetrievalV1Json("scope-1", "微信 搜索", 5, revoked, inputs).toByteArray(Charsets.UTF_8) },
                v1Verify = { b -> parseV1Object(b)?.let { jsonArraySize(it, "results") > 0 } == true },
                v2Encode = { AgentKernelBinaryCodec.encodeRetrievalRankRequest("scope-1", "微信 搜索", 5, revoked, inputs) },
                v2Verify = { b -> AgentKernelBinaryCodec.decodeRetrievalRankResponse(b)?.results?.isNotEmpty() == true },
                fullChainBlock = { tr ->
                    runtime.config = AgentKernelConfig(retrievalRank = AgentKernelMode.ON, minRetrievalCandidatesForNative = 0, transportMode = tr)
                    AgentKernelOperators.rankRetrieval("scope-1", "微信 搜索", 5, revoked, inputs, runtime = runtime)
                        ?.results?.isNotEmpty() == true
                },
                v1Parity = { b ->
                    val obj = parseV1Object(b) ?: return@runMatrix "v1_parse_failed"
                    if (jsonArraySize(obj, "results") == refIds.size) null else "v1_retr_count"
                },
                v2Parity = { b ->
                    val dec = AgentKernelBinaryCodec.decodeRetrievalRankResponse(b) ?: return@runMatrix "decode_null"
                    val got = dec.results.map { it.id }
                    if (got == refIds) null else "retr:$refIds!=$got"
                },
                out = out
            )
        }
    }

    private fun benchRouteSuggest(runtime: AgentKernelRuntime, out: MutableList<String>) {
        val input = AgentRouteInput(
            goal = "现在几点了？距离明天还有多久？",
            availableToolKeys = setOf("device.status", "device.screen"),
            offlineForced = true
        )
        val ref = if (checkParity) AgentTaskRouter.route(input) else null
        runMatrix(
            runtime, AgentKernelOp.ROUTE_SUGGEST, "route_suggest", "single",
            kotlinBlock = { t -> timeKotlin(t) { AgentTaskRouter.route(input).clockMatched } },
            v1Encode = {
                ("""{"goal":${AgentKernelJson.quote(input.goal)},"hasAttachments":false,""" +
                    """"isActiveInterjection":false,"hasPendingQuestion":false,""" +
                    """"availableToolKeys":["device.screen","device.status"],""" +
                    """"modelSupportsVision":false,"offlineForced":true,"isCloud":false}""")
                    .toByteArray(Charsets.UTF_8)
            },
            v1Verify = { b -> parseV1Object(b)?.let { jsonBool(it, "clockMatched") == true } == true },
            v2Encode = { AgentKernelBinaryCodec.encodeRouteSuggestRequest(input) },
            v2Verify = { b -> AgentKernelBinaryCodec.decodeRouteSuggestResponse(b)?.clockMatched == true },
            fullChainBlock = { tr ->
                runtime.config = AgentKernelConfig(routeSuggest = AgentKernelMode.ON, transportMode = tr)
                AgentKernelOperators.routeTask(input, runtime).clockMatched
            },
            v1Parity = { b ->
                val expected = ref ?: return@runMatrix "kotlin_ref_missing"
                val obj = parseV1Object(b) ?: return@runMatrix "v1_parse_failed"
                if (jsonBool(obj, "clockMatched") == expected.clockMatched) null else "v1_route_mismatch"
            },
            v2Parity = { b ->
                val expected = ref ?: return@runMatrix "kotlin_ref_missing"
                val dec = AgentKernelBinaryCodec.decodeRouteSuggestResponse(b) ?: return@runMatrix "decode_null"
                if (dec.tier == expected.tier && dec.clockMatched == expected.clockMatched &&
                    dec.reason == expected.reason
                ) null else "route_mismatch"
            },
            out = out
        )
    }

    private fun benchProtocolScan(runtime: AgentKernelRuntime, out: MutableList<String>) {
        for (kb in intArrayOf(1, 8)) {
            val rawText = buildValidProtocolJson(kb * 1024)
            runMatrix(
                runtime, AgentKernelOp.PROTOCOL_SCAN, "protocol_scan", "${kb}KiB",
                kotlinBlock = { t -> timeKotlin(t) { jsonCodec.parse(rawText) is AgentJsonParseResult.Parsed } },
                v1Encode = { """{"text":${AgentKernelJson.quote(rawText)},"ended":true}""".toByteArray(Charsets.UTF_8) },
                v1Verify = { b -> parseV1Object(b)?.let { jsonBool(it, "complete") == true } == true },
                v2Encode = { AgentKernelBinaryCodec.encodeProtocolScanRequest(rawText.toByteArray(Charsets.UTF_8), true) },
                v2Verify = { b -> AgentKernelBinaryCodec.decodeProtocolScanResponse(b)?.complete == true },
                fullChainBlock = { tr ->
                    runtime.config = AgentKernelConfig(protocolScan = AgentKernelMode.ON, minProtocolBytesForNative = 0, transportMode = tr)
                    AgentKernelOperators.scanProtocol(rawText, true, runtime)?.complete == true
                },
                v1Parity = { b ->
                    val obj = parseV1Object(b) ?: return@runMatrix "v1_parse_failed"
                    if (jsonBool(obj, "complete") == true) null else "v1_scan_mismatch"
                },
                v2Parity = { b ->
                    val dec = AgentKernelBinaryCodec.decodeProtocolScanResponse(b) ?: return@runMatrix "decode_null"
                    if (dec.complete && dec.status == "complete") null else "scan_mismatch"
                },
                out = out
            )
        }
    }

    private fun runMatrix(
        runtime: AgentKernelRuntime, op: AgentKernelOp, opName: String, sizeLabel: String,
        kotlinBlock: (IterTimings) -> Boolean, v1Encode: () -> ByteArray, v1Verify: (ByteArray) -> Boolean,
        v2Encode: () -> ByteArray?, v2Verify: (ByteArray) -> Boolean,
        fullChainBlock: (AgentKernelTransportMode) -> Boolean,
        v1Parity: (ByteArray) -> String?, v2Parity: (ByteArray) -> String?,
        out: MutableList<String>
    ) {
        measureVariant(opName, sizeLabel, "kotlin_baseline", "skipped", kotlinBlock, out)
        val specs = arrayOf(
            Triple("rust_v1_json_byte_array", v1Encode, AgentKernelWireVersion.V1_JSON to AgentKernelTransportMode.BYTE_ARRAY),
            Triple("rust_v2_bin_byte_array", v2Encode, AgentKernelWireVersion.V2_BINARY to AgentKernelTransportMode.BYTE_ARRAY),
            Triple("rust_v2_bin_direct_buffer", v2Encode, AgentKernelWireVersion.V2_BINARY to AgentKernelTransportMode.DIRECT_BUFFER)
        )
        for ((name, encodeFn, pair) in specs) {
            if (!shouldRunVariant(sizeLabel, name)) continue
            val (wire, transport) = pair
            val verifyFn = if (wire == AgentKernelWireVersion.V1_JSON) v1Verify else v2Verify
            val parityFn = if (wire == AgentKernelWireVersion.V1_JSON) v1Parity else v2Parity
            val parityStatus = runParityIfRequested(opName, sizeLabel, name) {
                val payload = encodeFn() ?: return@runParityIfRequested "encode_null"
                val res = runtime.invokeBytes(op, payload, wire, transport, recordTelemetry = false)
                if (res is AgentKernelRuntime.KernelCallResult.Ok) parityFn(res.payloadBytes) else "invoke_failed"
            }
            measureVariant(opName, sizeLabel, name, parityStatus, { t ->
                val t0 = System.nanoTime()
                val payload = encodeFn()
                val tEnc = System.nanoTime()
                if (payload == null) {
                    t.prepEncodeMicros = (tEnc - t0) / 1_000L
                    t.jniComputeMicros = 0L; t.decodeVerifyMicros = 0L
                    t.totalMicros = t.prepEncodeMicros
                    return@measureVariant false
                }
                val res = runtime.invokeBytes(op, payload, wire, transport, recordTelemetry = false)
                val tJni = System.nanoTime()
                val ok = res is AgentKernelRuntime.KernelCallResult.Ok && verifyFn(res.payloadBytes)
                val tEnd = System.nanoTime()
                t.prepEncodeMicros = (tEnc - t0) / 1_000L
                t.jniComputeMicros = (tJni - tEnc) / 1_000L
                t.decodeVerifyMicros = (tEnd - tJni) / 1_000L
                t.totalMicros = (tEnd - t0) / 1_000L
                ok
            }, out)
        }
        if (includeLocalFullChain) {
            val savedConfig = runtime.config
            try {
                for (transport in arrayOf(AgentKernelTransportMode.BYTE_ARRAY, AgentKernelTransportMode.DIRECT_BUFFER)) {
                    val name = "rust_v2_full_chain_${transport.name.lowercase()}"
                    if (!shouldRunVariant(sizeLabel, name)) continue
                    val parityStatus = runParityIfRequested(opName, sizeLabel, name) {
                        val payload = v2Encode() ?: return@runParityIfRequested "encode_null"
                        val res = runtime.invokeBytes(op, payload, AgentKernelWireVersion.V2_BINARY, transport, recordTelemetry = false)
                        if (res is AgentKernelRuntime.KernelCallResult.Ok) v2Parity(res.payloadBytes) else "invoke_failed"
                    }
                    measureVariant(opName, sizeLabel, name, parityStatus, { t ->
                        val t0 = System.nanoTime()
                        val ok = fullChainBlock(transport)
                        val tEnd = System.nanoTime()
                        t.prepEncodeMicros = 0L; t.jniComputeMicros = 0L; t.decodeVerifyMicros = 0L
                        t.totalMicros = (tEnd - t0) / 1_000L
                        ok
                    }, out)
                }
            } finally {
                runtime.config = savedConfig
            }
        }
    }

    private inline fun timeKotlin(t: IterTimings, block: () -> Boolean): Boolean {
        val t0 = System.nanoTime()
        val ok = block()
        val t1 = System.nanoTime()
        t.prepEncodeMicros = 0L
        t.jniComputeMicros = (t1 - t0) / 1_000L
        t.decodeVerifyMicros = 0L
        t.totalMicros = t.jniComputeMicros
        return ok
    }

    private fun runParityIfRequested(opName: String, sizeLabel: String, variant: String, check: () -> String?): String {
        if (!checkParity) return "skipped"
        val diff = check()
        val ok = diff == null
        Log.i(CSV_TAG, "PARITY op=$opName size=$sizeLabel variant=$variant match=$ok detail=${diff ?: "ok"}")
        return ok.toString()
    }

    private fun shouldRunVariant(sizeLabel: String, variant: String): Boolean =
        (onlySize == null || onlySize == sizeLabel) && (onlyVariant == null || onlyVariant == variant)

    private fun measureVariant(
        opName: String, sizeLabel: String, variant: String, parityStatus: String,
        block: (IterTimings) -> Boolean, out: MutableList<String>
    ) {
        if (!shouldRunVariant(sizeLabel, variant)) return
        // Reclaim prior variant garbage outside warmup and timed loops to avoid cumulative ART stalls.
        System.gc()
        Log.i(CSV_TAG, "STAGE start $opName,$sizeLabel,$variant")
        val scratch = IterTimings()
        repeat(WARMUP_ITERS) { block(scratch) }
        val jvm = Runtime.getRuntime()
        val prepSamples = LongArray(MEASURED_ITERS)
        val jniSamples = LongArray(MEASURED_ITERS)
        val decSamples = LongArray(MEASURED_ITERS)
        val totalSamples = LongArray(MEASURED_ITERS)
        for (round in 1..ROUNDS) {
            Log.d(CSV_TAG, "STAGE round_start $opName,$sizeLabel,$variant,$round")
            val gcBefore = readGcCount()
            val javaBeforeKb = (jvm.totalMemory() - jvm.freeMemory()) / 1024L
            val nativeBeforeKb = Debug.getNativeHeapAllocatedSize() / 1024L
            var failures = 0
            for (i in 0 until MEASURED_ITERS) {
                val ok = block(scratch)
                prepSamples[i] = scratch.prepEncodeMicros
                jniSamples[i] = scratch.jniComputeMicros
                decSamples[i] = scratch.decodeVerifyMicros
                totalSamples[i] = scratch.totalMicros
                if (!ok) failures++
            }
            val gcAfter = readGcCount()
            val javaDeltaKb = ((jvm.totalMemory() - jvm.freeMemory()) / 1024L) - javaBeforeKb
            val nativeDeltaKb = (Debug.getNativeHeapAllocatedSize() / 1024L) - nativeBeforeKb
            val gcDelta = if (gcBefore >= 0L && gcAfter >= gcBefore) gcAfter - gcBefore else -1L
            prepSamples.sort(); jniSamples.sort(); decSamples.sort(); totalSamples.sort()
            // Sample totalPss once per variant on the final round (process snapshot, not exclusive RAM).
            val pssSnapshotKb = if (round == ROUNDS) {
                val info = Debug.MemoryInfo()
                Debug.getMemoryInfo(info)
                info.totalPss
            } else -1
            val line = "$opName,$sizeLabel,$variant,$round," +
                "${prepSamples[MEASURED_ITERS / 2]},${jniSamples[MEASURED_ITERS / 2]}," +
                "${decSamples[MEASURED_ITERS / 2]},${totalSamples[MEASURED_ITERS / 2]}," +
                "${totalSamples[(MEASURED_ITERS * 95) / 100]},${totalSamples[MEASURED_ITERS - 1]}," +
                "$failures,$javaDeltaKb,$nativeDeltaKb,$pssSnapshotKb,$gcDelta,$parityStatus"
            out += line
            Log.i(CSV_TAG, line)
        }
        Log.i(CSV_TAG, "STAGE done $opName,$sizeLabel,$variant")
    }

    private fun parseBoolArg(raw: String?): Boolean =
        raw != null && (raw.equals("true", ignoreCase = true) || raw == "1")

    private fun parseV1Object(bytes: ByteArray): AgentJsonValue.Obj? =
        (jsonCodec.parse(bytes.toString(Charsets.UTF_8)) as? AgentJsonParseResult.Parsed)?.value as? AgentJsonValue.Obj

    private fun jsonBool(obj: AgentJsonValue.Obj, name: String): Boolean? =
        (obj.fields.firstOrNull { it.first == name }?.second as? AgentJsonValue.Bool)?.value

    private fun jsonStr(obj: AgentJsonValue.Obj, name: String): String? =
        (obj.fields.firstOrNull { it.first == name }?.second as? AgentJsonValue.Str)?.value

    private fun jsonArraySize(obj: AgentJsonValue.Obj, name: String): Int =
        (obj.fields.firstOrNull { it.first == name }?.second as? AgentJsonValue.Arr)?.items?.size ?: -1

    private fun readGcCount(): Long = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: -1L

    private fun kotlinContextPlanBaseline(req: AgentKernelBinaryCodec.ContextPlanRequest): Long {
        fun est(bytes: Int): Long = (bytes.toLong() + 2L) / 3L + 1L
        var tokens = est(AgentKernelContextOperators.utf8ByteLength(req.systemPrompt)) +
            est(AgentKernelContextOperators.utf8ByteLength(req.userGoal)) + 4L
        val seen = HashSet<Pair<String, String>>(req.segments.size)
        for (seg in req.segments) {
            val raw = seg.text.toByteArray(Charsets.UTF_8)
            var safe = (seg.maxBytes ?: req.toolResultToModelBytes).coerceAtMost(raw.size.toLong()).toInt()
            while (safe > 0 && safe < raw.size && (raw[safe].toInt() and 0xC0) == 0x80) safe--
            tokens += est(safe) + 4L
            seen.add(seg.role to seg.text)
        }
        return tokens + seen.size
    }

    private fun makePagePair(n: Int): Pair<ScreenPageSnapshot, ScreenPageSnapshot> {
        val beforeNodes = (0 until n).map { i ->
            makeNode(i, if (i == 0) "14:32" else if (i == n - 1) "保存中" else "行$i", (i % 6) + 1)
        }
        val afterNodes = (0 until n).map { i ->
            makeNode(i, if (i == 0) "14:33" else if (i == n - 1) "已保存" else "行$i", if (i == n - 1) 2 else (i % 6) + 1)
        }
        return ScreenPageSnapshot(0, "s1", "pkg.a", 1L, beforeNodes) to
            ScreenPageSnapshot(0, "s1", "pkg.a", 2L, afterNodes)
    }

    private fun makeNode(index: Int, text: String, depth: Int, password: Boolean = false): A11yNode =
        A11yNode(index, depth, text, "", "android.widget.TextView", A11yRect(16, (index % 30) * 48, 320, 48),
            index % 2 == 0, false, false, false, false, password, false,
            A11yNodeRef(7L, index % A11yLimits.MAX_NODES))

    private fun makeGuiNodes(n: Int): List<A11yNode> = (0 until n).map { i ->
        val text = if (i == n - 1) "搜索" else if (i % 7 == 0) "搜索联系人" else if (i % 11 == 0) "消息设置 Item" else "常规选项文本"
        makeNode(i, text, (i % 8) + 1, password = i % 19 == 0)
    }

    private fun encodeNodesJson(nodes: List<A11yNode>): String =
        nodes.joinToString(",", "[", "]") { n ->
            AgentKernelJson.encodeGuiNode(n.index, n.depth, n.cls, n.text, n.desc, n.clickable,
                n.input, n.scrollable, n.password, n.redacted, n.rect.x, n.rect.y, n.rect.w, n.rect.h)
        }

    private fun buildGuiV1Json(target: ScreenTarget, nodes: List<A11yNode>): String =
        """{"generation":7,"maxCandidates":5,"target":{"byText":${AgentKernelJson.stringArray(target.byText)},""" +
            """"byId":${AgentKernelJson.stringArray(target.byId)},"byDescription":${AgentKernelJson.stringArray(target.byDescription)}},"nodes":${encodeNodesJson(nodes)}}"""

    private fun buildPagePairV1Json(before: ScreenPageSnapshot, after: ScreenPageSnapshot, verifyText: String?): String {
        val cond = if (verifyText == null) "" else ""","condition":{"type":"text_present","text":${AgentKernelJson.quote(verifyText)}}"""
        return """{"preserveTimeAndNumbers":false,"before":{"displayId":${before.displayId},"sessionKey":${AgentKernelJson.quote(before.sessionKey)},""" +
            """"packageName":${AgentKernelJson.quote(before.packageName)},"nodes":${encodeNodesJson(before.nodes)}},""" +
            """"after":{"displayId":${after.displayId},"sessionKey":${AgentKernelJson.quote(after.sessionKey)},""" +
            """"packageName":${AgentKernelJson.quote(after.packageName)},"nodes":${encodeNodesJson(after.nodes)}}$cond}"""
    }

    private fun buildContextV1Json(req: AgentKernelBinaryCodec.ContextPlanRequest): String {
        val segs = req.segments.joinToString(",", "[", "]") { s ->
            buildString {
                append("""{"id":${AgentKernelJson.quote(s.id)},"role":${AgentKernelJson.quote(s.role)},"text":${AgentKernelJson.quote(s.text)}""")
                s.invocationId?.let { append(""","invocationId":${AgentKernelJson.quote(it)}""") }
                s.callHash?.let { append(""","callHash":${AgentKernelJson.quote(it)}""") }
                s.maxBytes?.let { append(""","maxBytes":$it""") }
                append('}')
            }
        }
        return """{"systemPrompt":${AgentKernelJson.quote(req.systemPrompt)},"userGoal":${AgentKernelJson.quote(req.userGoal)},""" +
            """"toolResultToModelBytes":${req.toolResultToModelBytes},"segments":$segs}"""
    }

    private fun buildRetrievalV1Json(
        scope: String, query: String, topK: Int, revoked: List<String>,
        cands: List<AgentKernelBinaryCodec.RetrievalCandidateInput>
    ): String {
        val arr = cands.joinToString(",", "[", "]") { c ->
            """{"id":${AgentKernelJson.quote(c.id)},"scopeToken":${AgentKernelJson.quote(c.scopeToken)},""" +
                """"text":${AgentKernelJson.quote(c.text)},"authorized":${c.authorized},"deleted":${c.deleted}}"""
        }
        return """{"scopeToken":${AgentKernelJson.quote(scope)},"query":${AgentKernelJson.quote(query)},""" +
            """"topK":$topK,"revokedIds":${AgentKernelJson.stringArray(revoked)},"candidates":$arr}"""
    }

    private fun buildValidProtocolJson(targetBytes: Int): String =
        """{"protocol":"prompted_v1","kind":"final","text":"${"x".repeat((targetBytes - 80).coerceAtLeast(16))}"}"""

    companion object {
        const val WARMUP_ITERS: Int = 30
        const val MEASURED_ITERS: Int = 200
        const val ROUNDS: Int = 3
        const val CSV_TAG: String = "MCA-KERNEL-BENCH-CSV"
        const val CSV_FILE_NAME: String = "kernel-jni-bench.csv"
        const val CSV_HEADER: String =
            "op,size,variant,round,prep_encode_p50_us,jni_compute_p50_us,decode_verify_p50_us," +
                "total_p50_us,total_p95_us,total_max_us,failures," +
                "variant_java_heap_delta_kb,variant_native_heap_delta_kb,variant_pss_kb_snapshot," +
                "variant_gc_delta,parity_ok"
    }
}
