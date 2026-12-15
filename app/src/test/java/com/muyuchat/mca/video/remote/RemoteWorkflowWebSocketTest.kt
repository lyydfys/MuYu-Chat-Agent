package com.muyuchat.mca.video.remote

import com.muyuchat.core.video.contract.VideoRunStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteWorkflowWebSocketTest {

    private val nodes = mapOf(
        "1" to "CLIPTextEncode",
        "2" to "KSampler",
        "3" to "VAEDecode",
        "4" to "SaveVideo",
    )

    @Test
    fun mapsKnownNodeClassesToStages() {
        assertEquals(VideoRunStage.TEXT_ENCODE, RemoteWorkflowNodeStages.stageFor("CLIPTextEncode"))
        assertEquals(VideoRunStage.SAMPLE, RemoteWorkflowNodeStages.stageFor("KSampler"))
        assertEquals(VideoRunStage.SAMPLE, RemoteWorkflowNodeStages.stageFor("KSamplerAdvanced"))
        assertEquals(VideoRunStage.SAMPLE, RemoteWorkflowNodeStages.stageFor("WanVideoSampler"))
        assertEquals(VideoRunStage.DECODE, RemoteWorkflowNodeStages.stageFor("VAEDecode"))
        assertEquals(VideoRunStage.DECODE, RemoteWorkflowNodeStages.stageFor("VAEDecodeTiled"))
        assertEquals(VideoRunStage.ENCODE, RemoteWorkflowNodeStages.stageFor("CreateVideo"))
        assertEquals(VideoRunStage.ENCODE, RemoteWorkflowNodeStages.stageFor("SaveVideo"))
        assertNull(RemoteWorkflowNodeStages.stageFor("LoadCheckpoint"))
        assertFalse(RemoteWorkflowNodeStages.isSampler("KSamplerSelect"))
    }

    @Test
    fun executingMappedNodeEmitsItsStage() {
        val projection = RemoteWorkflowWsProjection(nodes)
        val result = projection.apply(
            parse("""{"type":"executing","data":{"node":"1","prompt_id":"p1"}}"""),
        )
        val stage = result as RemoteWorkflowWsProjectionResult.Stage
        assertEquals(VideoRunStage.TEXT_ENCODE, stage.signal.stage)
        assertEquals("1", projection.currentNodeId)
    }

    @Test
    fun samplingProgressRequiresCurrentSamplerNode() {
        val projection = RemoteWorkflowWsProjection(nodes)
        projection.apply(parse("""{"type":"executing","data":{"node":"2","prompt_id":"p1"}}"""))
        val progress = projection.apply(
            parse("""{"type":"progress","data":{"value":3,"max":20,"node":"2","prompt_id":"p1"}}"""),
        )
        val stage = progress as RemoteWorkflowWsProjectionResult.Stage
        assertEquals(VideoRunStage.SAMPLE, stage.signal.stage)
        assertEquals(3L, stage.signal.step ?: -1L)
        assertEquals(20L, stage.signal.stepTotal ?: -1L)
    }

    @Test
    fun progressDoesNotMoveACompletedSamplerBackIntoStage() {
        val projection = RemoteWorkflowWsProjection(nodes)
        projection.apply(parse("""{"type":"executing","data":{"node":"2","prompt_id":"p1"}}"""))
        projection.apply(parse("""{"type":"executing","data":{"node":"3","prompt_id":"p1"}}"""))
        val stale = projection.apply(
            parse("""{"type":"progress","data":{"value":4,"max":20,"node":"2","prompt_id":"p1"}}"""),
        )
        assertSame(RemoteWorkflowWsProjectionResult.Ignored, stale)
    }

    @Test
    fun progressOnNonSamplerIsIgnored() {
        val projection = RemoteWorkflowWsProjection(nodes)
        projection.apply(parse("""{"type":"executing","data":{"node":"3","prompt_id":"p1"}}"""))
        val progress = projection.apply(
            parse("""{"type":"progress","data":{"value":4,"max":20,"node":"3","prompt_id":"p1"}}"""),
        )
        assertSame(RemoteWorkflowWsProjectionResult.Ignored, progress)
    }

    @Test
    fun nullExecutingNodeAndExecutionSuccessComplete() {
        val projection = RemoteWorkflowWsProjection(nodes)
        assertSame(
            RemoteWorkflowWsProjectionResult.Completed,
            projection.apply(parse("""{"type":"executing","data":{"node":null,"prompt_id":"p1"}}""")),
        )
        assertSame(
            RemoteWorkflowWsProjectionResult.Completed,
            projection.apply(parse("""{"type":"execution_success","data":{"prompt_id":"p1"}}""")),
        )
        assertSame(
            RemoteWorkflowWsProjectionResult.Ignored,
            projection.apply(
                parse("""{"type":"progress","data":{"value":4,"max":20,"node":"2","prompt_id":"p1"}}"""),
            ),
        )
    }

    @Test
    fun onlyOwnPromptEventsAreAccepted() {
        val own = parse("""{"type":"executing","data":{"node":"2","prompt_id":"p1"}}""")
        val foreign = parse("""{"type":"executing","data":{"node":"2","prompt_id":"p2"}}""")
        val noPrompt = parse("""{"type":"progress","data":{"value":1,"max":2,"node":"2"}}""")
        assertTrue(own.matchesPrompt("p1"))
        assertFalse(foreign.matchesPrompt("p1"))
        assertTrue(noPrompt.matchesPrompt("p1"))
    }

    @Test
    fun executionErrorSummaryContainsTypeButNeverPromptOrKey() {
        val projection = RemoteWorkflowWsProjection(nodes)
        val result = projection.apply(
            parse(
                """{"type":"execution_error","data":{"prompt_id":"p1","node_id":"2","exception_type":"RuntimeError","exception_message":"prompt=secret apiKey=sk-xyz"}}""",
            ),
        )
        val failed = result as RemoteWorkflowWsProjectionResult.Failed
        assertTrue(failed.summary.contains("RuntimeError"))
        assertFalse(failed.summary.contains("secret"))
        assertFalse(failed.summary.contains("sk-xyz"))
    }

    @Test
    fun malformedOrUnknownMessagesAreIgnored() {
        assertNull(RemoteWorkflowWsParser.parse("not-json"))
        assertNull(RemoteWorkflowWsParser.parse("""{"data":{}}"""))
        val other = RemoteWorkflowWsParser.parse("""{"type":"status","data":{}}""")
        assertTrue(other is RemoteWorkflowWsEvent.Other)
    }

    private fun parse(json: String): RemoteWorkflowWsEvent =
        RemoteWorkflowWsParser.parse(json) ?: throw AssertionError("expected a parsed event")
}
