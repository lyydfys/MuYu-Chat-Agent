package com.muyuchat.mca.agent.kernel

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.routing.RouteTier
import com.muyuchat.mca.agent.tools.ActionVerificationStatus
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenActionCondition
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import com.muyuchat.mca.agent.tools.ScreenTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device ARM64 verification for `libmca_agent_kernel.so` covering both MCAK v1 JSON (`compute`)
 * and MCAK v2 compact binary (`computeBuffer` DirectByteBuffer).
 */
@RunWith(AndroidJUnit4::class)
class AgentKernelDeviceTest {

    @Test
    fun verifyNativeLoadOrCleanKotlinFallback() {
        val loaded = JniAgentKernelTransport.ensureLoaded()
        if (!loaded) {
            val res = AgentKernelRuntime.shared.invoke(AgentKernelOp.GUI_CANDIDATES, "{}")
            assertTrue("Missing library must cleanly fall back", res is AgentKernelRuntime.KernelCallResult.Fallback)
            android.util.Log.i("MCA-KERNEL-TEST", "K05_ABSENT_FALLBACK_OK")
            return
        }

        assertEquals(1, JniAgentKernelTransport.apiVersion())
        val runtime = AgentKernelRuntime(transport = JniAgentKernelTransport)
        try {
            // 1. V2 binary DirectByteBuffer checks across all 6 operators + verify + replay.
            val nodes = listOf(
                A11yNode(0, 1, "搜索联系人", "", "android.widget.TextView", A11yRect(16, 40, 300, 48), false, false, false, false, false, false, false, A11yNodeRef(7L, 0)),
                A11yNode(1, 2, "搜索", "", "android.widget.EditText", A11yRect(16, 100, 300, 56), true, true, false, false, false, true, false, A11yNodeRef(7L, 1)),
                A11yNode(2, 3, "  搜索  ", "Search button", "android.widget.Button", A11yRect(320, 40, 80, 48), true, false, false, false, false, false, false, A11yNodeRef(7L, 2))
            )
            val target = ScreenTarget(byText = listOf("搜索"), byDescription = listOf("搜索"))
            val guiReq = AgentKernelBinaryCodec.encodeGuiCandidatesRequest(7L, 5, target, nodes)!!
            val guiRes = runtime.invokeBytes(
                AgentKernelOp.GUI_CANDIDATES,
                guiReq,
                AgentKernelWireVersion.V2_BINARY,
                AgentKernelTransportMode.DIRECT_BUFFER
            )
            assertTrue("v2 gui_candidates failed: $guiRes", guiRes is AgentKernelRuntime.KernelCallResult.Ok)
            val guiDecoded = AgentKernelBinaryCodec.decodeGuiCandidatesResponse((guiRes as AgentKernelRuntime.KernelCallResult.Ok).payloadBytes)
            assertNotNull(guiDecoded)
            assertEquals(7L, guiDecoded!!.generation)
            assertEquals(1, guiDecoded.filteredSensitive)
            assertEquals(2, guiDecoded.candidates.first().index)
            assertFalse(guiDecoded.candidates.any { it.index == 1 })

            val snapBefore = ScreenPageSnapshot(0, "s1", "pkg.a", 1L, nodes)
            val snapAfter = ScreenPageSnapshot(0, "s1", "pkg.a", 2L, nodes + A11yNode(3, 1, "已保存", "", "android.widget.TextView", A11yRect(0, 0, 100, 40), false, false, false, false, false, false, false, A11yNodeRef(7L, 3)))
            val diffReq = AgentKernelBinaryCodec.encodePageDiffRequest(snapBefore, snapAfter, false)!!
            val diffRes = runtime.invokeBytes(AgentKernelOp.PAGE_DIFF, diffReq, AgentKernelWireVersion.V2_BINARY, AgentKernelTransportMode.DIRECT_BUFFER)
            assertTrue(diffRes is AgentKernelRuntime.KernelCallResult.Ok)
            val diffDec = AgentKernelBinaryCodec.decodePageDiffResponse((diffRes as AgentKernelRuntime.KernelCallResult.Ok).payloadBytes)!!
            assertTrue(diffDec.pageChanged)
            assertEquals(listOf(3), diffDec.addedIndices)
            assertEquals(AgentScreenPageTracker.pageSignature(snapBefore, false), diffDec.beforeSignature)

            val verReq = AgentKernelBinaryCodec.encodeActionVerifyRequest(snapBefore, snapAfter, ScreenActionCondition.TextPresent("已保存"), false)!!
            val verRes = runtime.invokeBytes(AgentKernelOp.ACTION_VERIFY, verReq, AgentKernelWireVersion.V2_BINARY, AgentKernelTransportMode.DIRECT_BUFFER)
            assertTrue(verRes is AgentKernelRuntime.KernelCallResult.Ok)
            val verDec = AgentKernelBinaryCodec.decodeActionVerifyResponse((verRes as AgentKernelRuntime.KernelCallResult.Ok).payloadBytes)!!
            assertEquals(ActionVerificationStatus.SATISFIED, verDec.status)

            val routeReq = AgentKernelBinaryCodec.encodeRouteSuggestRequest(
                AgentRouteInput(
                    goal = "现在几点了？距离明天还有多久？",
                    availableToolKeys = setOf("device.status"),
                    offlineForced = true
                )
            )!!
            val routeRes = runtime.invokeBytes(AgentKernelOp.ROUTE_SUGGEST, routeReq, AgentKernelWireVersion.V2_BINARY, AgentKernelTransportMode.DIRECT_BUFFER)
            assertTrue(routeRes is AgentKernelRuntime.KernelCallResult.Ok)
            val routeDec = AgentKernelBinaryCodec.decodeRouteSuggestResponse((routeRes as AgentKernelRuntime.KernelCallResult.Ok).payloadBytes)!!
            assertEquals(RouteTier.L0_DETERMINISTIC, routeDec.tier)

            val ctxReq = AgentKernelBinaryCodec.encodeContextPlanRequest(
                AgentKernelBinaryCodec.ContextPlanRequest(
                    systemPrompt = "You are MCA.",
                    userGoal = "test",
                    segments = listOf(AgentKernelBinaryCodec.ContextSegmentInput("s1", "user", "你好world"))
                )
            )!!
            val ctxRes = runtime.invokeBytes(AgentKernelOp.CONTEXT_PLAN, ctxReq, AgentKernelWireVersion.V2_BINARY, AgentKernelTransportMode.DIRECT_BUFFER)
            assertTrue(ctxRes is AgentKernelRuntime.KernelCallResult.Ok)
            assertNotNull(AgentKernelBinaryCodec.decodeContextPlanResponse((ctxRes as AgentKernelRuntime.KernelCallResult.Ok).payloadBytes))

            val protoReq = AgentKernelBinaryCodec.encodeProtocolScanRequest("""{"type":"final","text":"ok"}{"extra":1}""".toByteArray(Charsets.UTF_8), true)!!
            val protoRes = runtime.invokeBytes(AgentKernelOp.PROTOCOL_SCAN, protoReq, AgentKernelWireVersion.V2_BINARY, AgentKernelTransportMode.DIRECT_BUFFER)
            assertTrue(protoRes is AgentKernelRuntime.KernelCallResult.Ok)
            val protoDec = AgentKernelBinaryCodec.decodeProtocolScanResponse((protoRes as AgentKernelRuntime.KernelCallResult.Ok).payloadBytes)!!
            assertEquals("invalid", protoDec.status)

            val retrReq = AgentKernelBinaryCodec.encodeRetrievalRankRequest(
                scopeToken = "s1",
                query = "微信",
                topK = 5,
                revokedIds = listOf("m2"),
                candidates = listOf(
                    AgentKernelBinaryCodec.RetrievalCandidateInput("m1", "s1", "打开微信", true),
                    AgentKernelBinaryCodec.RetrievalCandidateInput("m2", "s1", "微信备份", true),
                    AgentKernelBinaryCodec.RetrievalCandidateInput("m3", "other", "微信隐私", true)
                )
            )!!
            val retrRes = runtime.invokeBytes(AgentKernelOp.RETRIEVAL_RANK, retrReq, AgentKernelWireVersion.V2_BINARY, AgentKernelTransportMode.DIRECT_BUFFER)
            assertTrue(retrRes is AgentKernelRuntime.KernelCallResult.Ok)
            val retrDec = AgentKernelBinaryCodec.decodeRetrievalRankResponse((retrRes as AgentKernelRuntime.KernelCallResult.Ok).payloadBytes)!!
            assertEquals(listOf("m1"), retrDec.results.map { it.id })

            val replayReq = AgentKernelBinaryCodec.encodeStateReplayRequest(1, 9, 0, 5)
            val replayRes = runtime.invokeBytes(AgentKernelOp.STATE_REPLAY, replayReq, AgentKernelWireVersion.V2_BINARY, AgentKernelTransportMode.DIRECT_BUFFER)
            assertTrue(replayRes is AgentKernelRuntime.KernelCallResult.Ok)
            val replayDec = AgentKernelBinaryCodec.decodeStateReplayResponse((replayRes as AgentKernelRuntime.KernelCallResult.Ok).payloadBytes)!!
            assertEquals(true, replayDec.matchesActual)

            // 2. Malformed frame rejection via legacy ByteArray compute (K06).
            val bad = JniAgentKernelTransport.compute(byteArrayOf(1, 2, 3, 4))
            assertNotNull(bad)
            val badDecoded = AgentKernelFrameCodec.decodeResponse(bad, AgentKernelOp.GUI_CANDIDATES, 0L, AgentKernelFrameCodec.PROTOCOL_MAJOR_V1)
            assertTrue(badDecoded is AgentKernelFrameCodec.DecodeOutcome.Ok)
            assertEquals(AgentKernelStatus.FRAME_ERROR, (badDecoded as AgentKernelFrameCodec.DecodeOutcome.Ok).response.status)

            // 3. On-device ARM64 benchmark: Kotlin vs V2 ByteArray vs V2 DirectByteBuffer (250 nodes).
            val benchNodes = (0 until 250).map { i ->
                A11yNode(
                    index = i, depth = (i % 8) + 1,
                    text = if (i == 249) "搜索" else "消息设置 $i",
                    desc = "", cls = "android.widget.TextView",
                    rect = A11yRect(0, i * 2, 320, 48),
                    clickable = i % 2 == 0, input = false, checked = false,
                    selected = false, scrollable = false, password = false, redacted = false,
                    ref = A11yNodeRef(7L, i)
                )
            }
            val benchTarget = ScreenTarget(byText = listOf("搜索"), byDescription = listOf("搜索"))
            val kotlinUs = LongArray(100)
            val v2HeapUs = LongArray(100)
            val v2DirectUs = LongArray(100)
            val savedConfig = runtime.config
            try {
                repeat(20) {
                    AgentScreenTargetResolver.candidates(benchTarget, benchNodes)
                    runtime.config = AgentKernelConfig(guiCandidates = AgentKernelMode.ON, minGuiNodesForNative = 0, transportMode = AgentKernelTransportMode.BYTE_ARRAY)
                    AgentKernelOperators.resolveGuiCandidates(7L, benchTarget, benchNodes, runtime)
                    runtime.config = AgentKernelConfig(guiCandidates = AgentKernelMode.ON, minGuiNodesForNative = 0, transportMode = AgentKernelTransportMode.DIRECT_BUFFER)
                    AgentKernelOperators.resolveGuiCandidates(7L, benchTarget, benchNodes, runtime)
                }
                for (i in 0 until 100) {
                    val t0 = System.nanoTime()
                    assertTrue(AgentScreenTargetResolver.candidates(benchTarget, benchNodes).isNotEmpty())
                    kotlinUs[i] = (System.nanoTime() - t0) / 1_000L

                    runtime.config = AgentKernelConfig(guiCandidates = AgentKernelMode.ON, minGuiNodesForNative = 0, transportMode = AgentKernelTransportMode.BYTE_ARRAY)
                    val t1 = System.nanoTime()
                    assertTrue(AgentKernelOperators.resolveGuiCandidates(7L, benchTarget, benchNodes, runtime).isNotEmpty())
                    v2HeapUs[i] = (System.nanoTime() - t1) / 1_000L

                    runtime.config = AgentKernelConfig(guiCandidates = AgentKernelMode.ON, minGuiNodesForNative = 0, transportMode = AgentKernelTransportMode.DIRECT_BUFFER)
                    val t2 = System.nanoTime()
                    assertTrue(AgentKernelOperators.resolveGuiCandidates(7L, benchTarget, benchNodes, runtime).isNotEmpty())
                    v2DirectUs[i] = (System.nanoTime() - t2) / 1_000L
                }
            } finally {
                runtime.config = savedConfig
            }
            kotlinUs.sort()
            v2HeapUs.sort()
            v2DirectUs.sort()
            android.util.Log.i(
                "MCA-KERNEL-TEST",
                "K04_V2_ALL_OK ARM64_250 kotlin_p50=${kotlinUs[50]} kotlin_p95=${kotlinUs[95]} " +
                    "v2_heap_p50=${v2HeapUs[50]} v2_heap_p95=${v2HeapUs[95]} " +
                    "v2_direct_p50=${v2DirectUs[50]} v2_direct_p95=${v2DirectUs[95]}"
            )
        } finally {
            runtime.shutdown()
        }
    }
}
