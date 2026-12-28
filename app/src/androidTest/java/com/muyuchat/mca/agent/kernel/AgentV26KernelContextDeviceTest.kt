package com.muyuchat.mca.agent.kernel

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.context.AgentContextAssembler
import com.muyuchat.core.agent.runtime.context.AgentContextAssemblyRequest
import com.muyuchat.core.agent.runtime.context.AgentContextAssemblyResult
import com.muyuchat.core.agent.runtime.context.AgentContextPlanAdvice
import com.muyuchat.core.agent.runtime.protocol.AgentNativeTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.mca.composition.AgentKernelHostWiring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device ARM64 verification for K14 (CONTEXT_PLAN Ready/Overflow/InvalidHistory + PROMPTED_V1 vs
 * NATIVE serializer equivalence) and K16 (model/tokenizer/scope/generation prefix invalidation)
 * exercising the real `AgentKernelHostWiring.planContextAdvice` -> DirectByteBuffer JNI -> Rust
 * `libmca_agent_kernel.so` path.
 */
@RunWith(AndroidJUnit4::class)
class AgentV26KernelContextDeviceTest {

    private val codec = StrictAgentJsonCodec()
    private val callHash = "c".repeat(64)
    private val validEnvelope =
        """{"type":"tool_call","tool":"workspace.read_text","arguments":{"path":"notes.txt"}}"""

    @Test
    fun k14_readyOverflowInvalidHistoryAndSerializerEquivalenceOnNativeKernel() {
        Assume.assumeTrue("libmca_agent_kernel.so unavailable", JniAgentKernelTransport.ensureLoaded())
        val saved = AgentKernelRuntime.shared.config
        val observedAdvice = mutableListOf<AgentContextPlanAdvice>()
        try {
            AgentKernelRuntime.shared.applyConfig(
                AgentKernelConfig.singleOpOn(AgentKernelOp.CONTEXT_PLAN),
                resetStats = true
            )
            val assembler = AgentContextAssembler(
                serializer = AgentPromptedTranscriptSerializer(codec),
                nativeSerializer = AgentNativeTranscriptSerializer(codec),
                codec = codec,
                contextPlanner = { input ->
                    AgentKernelHostWiring.planContextAdvice(input)?.also { observedAdvice += it }
                }
            )

            // 1. InvalidHistory fails closed across both serializers without trusting external planner.
            val unpaired = listOf(AgentTranscriptEntry.AssistantEnvelope(validEnvelope))
            assertTrue(
                assembler.assemble(
                    AgentContextAssemblyRequest("SYS", "GOAL", unpaired, 8_192, 256, protocolMode = AgentProtocolMode.PROMPTED_V1)
                ) is AgentContextAssemblyResult.InvalidHistory
            )
            assertTrue(
                assembler.assemble(
                    AgentContextAssemblyRequest("SYS", "GOAL", unpaired, 8_192, 256, protocolMode = AgentProtocolMode.NATIVE)
                ) is AgentContextAssemblyResult.InvalidHistory
            )
            assertTrue("InvalidHistory must fail closed before calling Rust", observedAdvice.isEmpty())

            // 2. Paired history with oversized CJK payload truncates safely on UTF-8 boundaries in both modes.
            val largePayload = AgentJsonValue.Obj(listOf("content" to AgentJsonValue.Str("测".repeat(8_000))))
            val paired = listOf(
                AgentTranscriptEntry.AssistantEnvelope(validEnvelope),
                AgentTranscriptEntry.ToolResult("inv-k14-1", callHash, "workspace.read_text", largePayload),
                AgentTranscriptEntry.UserInterjection("保留用户插话不要截断", receivedAtMillis = 42L)
            )
            val promptedReady = assembler.assemble(
                AgentContextAssemblyRequest(
                    systemPrompt = "You are MCA Agent.",
                    userGoal = "Check notes",
                    entries = paired,
                    contextWindowTokens = 64_000,
                    reservedOutputTokens = 512,
                    toolResultToModelBytes = 4_096,
                    protocolMode = AgentProtocolMode.PROMPTED_V1
                )
            ) as AgentContextAssemblyResult.Ready
            val nativeReady = assembler.assemble(
                AgentContextAssemblyRequest(
                    systemPrompt = "You are MCA Agent.",
                    userGoal = "Check notes",
                    entries = paired,
                    contextWindowTokens = 64_000,
                    reservedOutputTokens = 512,
                    toolResultToModelBytes = 4_096,
                    protocolMode = AgentProtocolMode.NATIVE
                )
            ) as AgentContextAssemblyResult.Ready
            assertEquals("Rust CONTEXT_PLAN must execute twice", 2, observedAdvice.size)
            assertTrue(observedAdvice.all { it.authoritative && it.paired && !it.overflow })
            assertEquals(promptedReady.estimatedTokens, nativeReady.estimatedTokens)
            assertEquals(promptedReady.truncatedToolResults, nativeReady.truncatedToolResults)
            assertTrue("Large CJK tool result must be truncated", promptedReady.truncatedToolResults >= 1)
            assertEquals(
                "保留用户插话不要截断",
                (promptedReady.context.entries[2] as AgentTranscriptEntry.UserInterjection).text
            )
            assertEquals(
                "保留用户插话不要截断",
                (nativeReady.context.entries[2] as AgentTranscriptEntry.UserInterjection).text
            )

            // 3. Overflow reported accurately on small window.
            val overflow = assembler.assemble(
                AgentContextAssemblyRequest(
                    systemPrompt = "You are MCA Agent.",
                    userGoal = "Check notes",
                    entries = paired,
                    contextWindowTokens = 16,
                    reservedOutputTokens = 8,
                    toolResultToModelBytes = 4_096,
                    protocolMode = AgentProtocolMode.PROMPTED_V1
                )
            )
            assertTrue("Expected Overflow, got $overflow", overflow is AgentContextAssemblyResult.Overflow)
            assertTrue(observedAdvice.last().overflow)
        } finally {
            AgentKernelRuntime.shared.applyConfig(saved, resetStats = false)
        }
    }

    @Test
    fun k16_modelTokenizerScopeGenerationPrefixInvalidationOnNativeKernel() {
        Assume.assumeTrue("libmca_agent_kernel.so unavailable", JniAgentKernelTransport.ensureLoaded())
        val saved = AgentKernelRuntime.shared.config
        val adviceLog = mutableListOf<AgentContextPlanAdvice>()
        try {
            AgentKernelRuntime.shared.applyConfig(
                AgentKernelConfig.singleOpOn(AgentKernelOp.CONTEXT_PLAN).copy(minContextBytesForNative = 0),
                resetStats = true
            )
            val assembler = AgentContextAssembler(
                serializer = AgentPromptedTranscriptSerializer(codec),
                nativeSerializer = AgentNativeTranscriptSerializer(codec),
                codec = codec,
                contextPlanner = { input ->
                    AgentKernelHostWiring.planContextAdvice(input)?.also { adviceLog += it }
                }
            )
            val entries = listOf(
                AgentTranscriptEntry.AssistantEnvelope(validEnvelope),
                AgentTranscriptEntry.ToolResult("inv-k16-1", callHash, "workspace.read_text", AgentJsonValue.Str("alpha beta ".repeat(40)))
            )
            fun call(model: String, tok: String, scope: String, gen: String) {
                val res = assembler.assemble(
                    AgentContextAssemblyRequest(
                        systemPrompt = "STATIC_PREFIX_V26",
                        userGoal = "Inspect prefix reuse",
                        entries = entries,
                        contextWindowTokens = 32_768,
                        reservedOutputTokens = 256,
                        modelId = model,
                        tokenizerId = tok,
                        scope = scope,
                        generation = gen
                    )
                )
                assertTrue("Expected Ready, got $res", res is AgentContextAssemblyResult.Ready)
            }

            // First call seeds prefix; second identical call must reuse without invalidation.
            call("Nanbeige4.3-3B", "llama:fp1", "run-a", "1")
            call("Nanbeige4.3-3B", "llama:fp1", "run-a", "1")
            assertEquals(2, adviceLog.size)
            assertFalse("Identical metadata must preserve shared prefix", adviceLog[1].prefixInvalidated)
            assertTrue("Shared prefix bytes must be > 0", adviceLog[1].sharedPrefixBytes > 0L)

            // Model switch must invalidate prefix.
            call("MiniCPM5-K4", "llama:fp1", "run-a", "1")
            assertTrue("Model switch must invalidate prefix", adviceLog.last().prefixInvalidated)
            assertNotNull(adviceLog.last().prefixInvalidationReason)

            // Tokenizer switch must invalidate prefix.
            call("MiniCPM5-K4", "llama:fp2", "run-a", "1")
            assertTrue("Tokenizer switch must invalidate prefix", adviceLog.last().prefixInvalidated)

            // Scope (runId) switch must invalidate prefix.
            call("MiniCPM5-K4", "llama:fp2", "run-b", "1")
            assertTrue("Scope switch must invalidate prefix", adviceLog.last().prefixInvalidated)

            // Generation (epoch) switch must invalidate prefix.
            call("MiniCPM5-K4", "llama:fp2", "run-b", "2")
            assertTrue("Generation switch must invalidate prefix", adviceLog.last().prefixInvalidated)
        } finally {
            AgentKernelRuntime.shared.applyConfig(saved, resetStats = false)
        }
    }
}
