package com.muyuchat.core.agent.runtime.context

import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.protocol.AgentNativeTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.AgentPromptedTranscriptSerializer
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.core.agent.runtime.testing.AgentTestFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic tests for the authoritative full-body `contextPlanner` hook on [AgentContextAssembler]. */
class AgentContextPlannerHookTest {

    private val codec = StrictAgentJsonCodec()
    private val callHash = "b".repeat(64)

    @Test
    fun authoritativePlannerReceivesRealBodiesAndAdoptsEstimateTruncationAndOverflow() {
        var captured: AgentContextPlanInput? = null
        val toolValue = AgentJsonValue.Obj(listOf("content" to AgentJsonValue.Str("中".repeat(40))))
        val entries = listOf(
            AgentTranscriptEntry.AssistantEnvelope(AgentTestFixtures.toolEnvelope()),
            AgentTranscriptEntry.ToolResult("invocation-1", callHash, "workspace.read_text", toolValue),
            AgentTranscriptEntry.UserInterjection("别截断这段用户插话", receivedAtMillis = 123L)
        )
        val assembler = AgentContextAssembler(
            serializer = AgentPromptedTranscriptSerializer(codec),
            codec = codec,
            contextPlanner = { input ->
                captured = input
                AgentContextPlanAdvice(
                    status = "ok",
                    paired = true,
                    overflow = false,
                    estimatedTokens = 777L,
                    truncatedCount = 1,
                    segments = listOf(
                        AgentContextSegmentAdvice(0, safeTruncateBytes = 0, truncated = false, isProtected = false, estimatedTokens = 10L),
                        AgentContextSegmentAdvice(1, safeTruncateBytes = 23, truncated = true, isProtected = false, estimatedTokens = 20L),
                        // Even if planner tries to truncate protected UserInterjection, assembler must protect it.
                        AgentContextSegmentAdvice(2, safeTruncateBytes = 2, truncated = true, isProtected = false, estimatedTokens = 5L)
                    ),
                    authoritative = true
                )
            }
        )
        val ready = assembler.assemble(
            AgentContextAssemblyRequest(
                systemPrompt = "REAL_SYSTEM_PROMPT",
                userGoal = "REAL_USER_GOAL",
                entries = entries,
                contextWindowTokens = 10_000,
                reservedOutputTokens = 512,
                protocolMode = AgentProtocolMode.PROMPTED_V1
            )
        ) as AgentContextAssemblyResult.Ready

        val input = requireNotNull(captured)
        assertEquals("REAL_SYSTEM_PROMPT", input.systemPrompt)
        assertEquals("REAL_USER_GOAL", input.userGoal)
        assertEquals(3, input.segments.size)
        assertEquals("assistant", input.segments[0].role)
        assertTrue(input.segments[0].text.isNotEmpty())
        assertEquals("tool", input.segments[1].role)
        assertEquals("invocation-1", input.segments[1].invocationId)
        assertEquals(callHash, input.segments[1].callHash)
        assertTrue(input.segments[1].text.contains("中"))
        assertTrue(input.segments[2].explicitProtected)
        assertEquals("别截断这段用户插话", input.segments[2].text)

        assertEquals(777, ready.estimatedTokens)
        assertEquals(1, ready.truncatedToolResults)
        val truncatedFields = (
            (ready.context.entries[1] as AgentTranscriptEntry.ToolResult).result as AgentJsonValue.Obj
            ).fields.toMap()
        assertEquals(true, (truncatedFields["truncated"] as AgentJsonValue.Bool).value)
        val excerpt = (truncatedFields["excerpt"] as AgentJsonValue.Str).value
        assertTrue(excerpt.toByteArray(Charsets.UTF_8).size <= 23)
        assertFalse(excerpt.contains('\uFFFD'))
        assertEquals("别截断这段用户插话", (ready.context.entries[2] as AgentTranscriptEntry.UserInterjection).text)

        // Authoritative overflow verdict is adopted verbatim.
        val overflowAssembler = AgentContextAssembler(
            serializer = AgentPromptedTranscriptSerializer(codec),
            codec = codec,
            contextPlanner = { plan ->
                AgentContextPlanAdvice(
                    status = "overflow",
                    paired = true,
                    overflow = true,
                    estimatedTokens = 9_999L,
                    truncatedCount = 0,
                    segments = plan.segments.indices.map {
                        AgentContextSegmentAdvice(it, 0, false, false, 100L)
                    },
                    authoritative = true
                )
            }
        )
        val overflow = overflowAssembler.assemble(
            AgentContextAssemblyRequest(
                systemPrompt = "SYS",
                userGoal = "GOAL",
                entries = entries,
                contextWindowTokens = 500_000,
                reservedOutputTokens = 0
            )
        ) as AgentContextAssemblyResult.Overflow
        assertEquals(9_999, overflow.estimatedTokens)
    }

    @Test
    fun nonAuthoritativeOrOutOfBoundsAdviceFallsBackToKotlinCalculation() {
        val entries = listOf(
            AgentTranscriptEntry.AssistantEnvelope(AgentTestFixtures.toolEnvelope()),
            AgentTranscriptEntry.ToolResult("invocation-1", callHash, "workspace.read_text", AgentJsonValue.Str("ok"))
        )
        val baseline = AgentContextAssembler(AgentPromptedTranscriptSerializer(codec), codec = codec).assemble(
            AgentContextAssemblyRequest("SYS", "GOAL", entries, contextWindowTokens = 8_192, reservedOutputTokens = 0)
        ) as AgentContextAssemblyResult.Ready

        val nonAuth = AgentContextAssembler(
            serializer = AgentPromptedTranscriptSerializer(codec),
            codec = codec,
            contextPlanner = { plan ->
                AgentContextPlanAdvice(
                    status = "shadow",
                    paired = true,
                    overflow = true,
                    estimatedTokens = 123_456L,
                    truncatedCount = 9,
                    segments = plan.segments.indices.map {
                        AgentContextSegmentAdvice(it, 0, false, false, 1L)
                    },
                    authoritative = false
                )
            }
        ).assemble(
            AgentContextAssemblyRequest("SYS", "GOAL", entries, contextWindowTokens = 8_192, reservedOutputTokens = 0)
        ) as AgentContextAssemblyResult.Ready
        assertEquals(baseline.estimatedTokens, nonAuth.estimatedTokens)
        assertEquals(0, nonAuth.truncatedToolResults)

        val outOfBounds = AgentContextAssembler(
            serializer = AgentPromptedTranscriptSerializer(codec),
            codec = codec,
            contextPlanner = { plan ->
                AgentContextPlanAdvice(
                    status = "bad",
                    paired = true,
                    overflow = false,
                    estimatedTokens = 55L,
                    truncatedCount = 1,
                    segments = plan.segments.indices.map { idx ->
                        AgentContextSegmentAdvice(idx, safeTruncateBytes = if (idx == 1) 99_999 else 0, truncated = idx == 1, isProtected = false, estimatedTokens = 1L)
                    },
                    authoritative = true
                )
            }
        ).assemble(
            AgentContextAssemblyRequest("SYS", "GOAL", entries, contextWindowTokens = 8_192, reservedOutputTokens = 0)
        ) as AgentContextAssemblyResult.Ready
        assertNotNull(outOfBounds)
        assertEquals(baseline.estimatedTokens, outOfBounds.estimatedTokens)
        assertEquals(0, outOfBounds.truncatedToolResults)
    }

    @Test
    fun invalidHistoryAndNativeSerializerEquivalenceMatchContract() {
        var plannerCalled = false
        val assembler = AgentContextAssembler(
            serializer = AgentPromptedTranscriptSerializer(codec),
            nativeSerializer = AgentNativeTranscriptSerializer(codec),
            codec = codec,
            contextPlanner = { plan ->
                plannerCalled = true
                AgentContextPlanAdvice(
                    status = "ok",
                    paired = true,
                    overflow = false,
                    estimatedTokens = 123L,
                    truncatedCount = 0,
                    segments = plan.segments.indices.map {
                        AgentContextSegmentAdvice(it, 0, false, false, 10L)
                    },
                    authoritative = true
                )
            }
        )

        // Unpaired trailing assistant envelope fails closed without calling external planner.
        val unpaired = listOf(AgentTranscriptEntry.AssistantEnvelope(AgentTestFixtures.toolEnvelope()))
        val inv1 = assembler.assemble(
            AgentContextAssemblyRequest("SYS", "GOAL", unpaired, contextWindowTokens = 8_192, reservedOutputTokens = 0)
        )
        assertTrue(inv1 is AgentContextAssemblyResult.InvalidHistory)
        assertFalse(plannerCalled)

        // Duplicate invocationId fails closed for both PROMPTED_V1 and NATIVE modes.
        val dupIds = listOf(
            AgentTranscriptEntry.AssistantEnvelope(AgentTestFixtures.toolEnvelope()),
            AgentTranscriptEntry.ToolResult("dup-1", callHash, "workspace.read_text", AgentJsonValue.Str("a")),
            AgentTranscriptEntry.AssistantEnvelope(AgentTestFixtures.toolEnvelope()),
            AgentTranscriptEntry.ToolResult("dup-1", callHash, "workspace.read_text", AgentJsonValue.Str("b"))
        )
        assertTrue(
            assembler.assemble(
                AgentContextAssemblyRequest("SYS", "GOAL", dupIds, 8_192, 0, protocolMode = AgentProtocolMode.PROMPTED_V1)
            ) is AgentContextAssemblyResult.InvalidHistory
        )
        assertTrue(
            assembler.assemble(
                AgentContextAssemblyRequest("SYS", "GOAL", dupIds, 8_192, 0, protocolMode = AgentProtocolMode.NATIVE)
            ) is AgentContextAssemblyResult.InvalidHistory
        )

        // Paired legacy-shaped history produces equivalent Ready metadata across PROMPTED_V1 and NATIVE.
        val paired = listOf(
            AgentTranscriptEntry.AssistantEnvelope(AgentTestFixtures.toolEnvelope()),
            AgentTranscriptEntry.ToolResult("inv-ok-1", callHash, "workspace.read_text", AgentJsonValue.Str("ok"))
        )
        val promptedReady = assembler.assemble(
            AgentContextAssemblyRequest("SYS", "GOAL", paired, 8_192, 0, protocolMode = AgentProtocolMode.PROMPTED_V1)
        ) as AgentContextAssemblyResult.Ready
        val nativeReady = assembler.assemble(
            AgentContextAssemblyRequest("SYS", "GOAL", paired, 8_192, 0, protocolMode = AgentProtocolMode.NATIVE)
        ) as AgentContextAssemblyResult.Ready
        assertTrue(plannerCalled)
        assertEquals(promptedReady.estimatedTokens, nativeReady.estimatedTokens)
        assertEquals(promptedReady.truncatedToolResults, nativeReady.truncatedToolResults)
        assertEquals(promptedReady.context.entries.size, nativeReady.context.entries.size)
        assertEquals(promptedReady.serialization.messages.size, nativeReady.serialization.messages.size)
    }

    @Test
    fun prefixMetadataTracksPreviousCallAcrossModelAndScopeChanges() {
        val seen = mutableListOf<AgentContextPlanInput>()
        val assembler = AgentContextAssembler(
            serializer = AgentPromptedTranscriptSerializer(codec),
            codec = codec,
            contextPlanner = { input ->
                seen += input
                AgentContextPlanAdvice(
                    status = "ok",
                    paired = true,
                    overflow = false,
                    estimatedTokens = 64L,
                    truncatedCount = 0,
                    segments = input.segments.indices.map {
                        AgentContextSegmentAdvice(it, 0, false, false, 8L)
                    },
                    authoritative = true,
                    prefixInvalidated = input.previousModelId != null && input.previousModelId != input.modelId,
                    prefixInvalidationReason = if (input.previousModelId != null && input.previousModelId != input.modelId) "model_changed" else null
                )
            }
        )
        val entries = listOf(
            AgentTranscriptEntry.AssistantEnvelope(AgentTestFixtures.toolEnvelope()),
            AgentTranscriptEntry.ToolResult("inv-p1", callHash, "workspace.read_text", AgentJsonValue.Str("ok"))
        )
        assembler.assemble(
            AgentContextAssemblyRequest(
                systemPrompt = "SYS_A",
                userGoal = "GOAL",
                entries = entries,
                contextWindowTokens = 8_192,
                reservedOutputTokens = 0,
                modelId = "model-a",
                tokenizerId = "tok-a",
                scope = "run-1",
                generation = "1"
            )
        )
        assembler.assemble(
            AgentContextAssemblyRequest(
                systemPrompt = "SYS_A",
                userGoal = "GOAL",
                entries = entries,
                contextWindowTokens = 8_192,
                reservedOutputTokens = 0,
                modelId = "model-b",
                tokenizerId = "tok-b",
                scope = "run-1",
                generation = "2"
            )
        )
        assertEquals(2, seen.size)
        assertEquals("model-a", seen[0].modelId)
        assertEquals("tok-a", seen[0].tokenizerId)
        assertEquals("run-1", seen[0].scope)
        assertEquals("1", seen[0].generation)
        assertEquals(null, seen[0].previousModelId)

        assertEquals("model-b", seen[1].modelId)
        assertEquals("model-a", seen[1].previousModelId)
        assertEquals("tok-a", seen[1].previousTokenizerId)
        assertEquals("run-1", seen[1].previousScope)
        assertEquals("1", seen[1].previousGeneration)
        assertEquals("SYS_A", seen[1].previousSystemPrompt)
        assertEquals(2, seen[1].previousSegments?.size)
    }
}
