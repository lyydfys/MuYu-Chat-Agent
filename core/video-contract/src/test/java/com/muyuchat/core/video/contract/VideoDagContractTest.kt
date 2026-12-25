package com.muyuchat.core.video.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoDagContractTest {

    @Test
    fun planWaves_groupsDiamondGraphIntoParallelWaves() {
        val nodes = listOf(
            VideoDagNodeSpec(id = "prompt", typeId = "input_text"),
            VideoDagNodeSpec(id = "shot_a", typeId = "cloud_video", target = VideoExecutionTarget.CLOUD_API, inputs = listOf("prompt")),
            VideoDagNodeSpec(id = "shot_b", typeId = "wan_sampler", target = VideoExecutionTarget.LOCAL_NATIVE, inputs = listOf("prompt")),
            VideoDagNodeSpec(id = "concat", typeId = "clip_concat", target = VideoExecutionTarget.LOCAL_NATIVE, inputs = listOf("shot_a", "shot_b")),
        )

        val result = VideoDagPlanner.planWaves(nodes)
        assertTrue(result is VideoDagPlanResult.Planned)
        val plan = (result as VideoDagPlanResult.Planned).plan
        assertEquals(3, plan.waveCount)
        assertEquals(listOf("prompt"), plan.waves[0].map { it.id })
        assertEquals(listOf("shot_a", "shot_b"), plan.waves[1].map { it.id })
        assertEquals(listOf("concat"), plan.waves[2].map { it.id })
    }

    @Test
    fun planWaves_detectsCycle() {
        val nodes = listOf(
            VideoDagNodeSpec(id = "a", typeId = "t", inputs = listOf("b")),
            VideoDagNodeSpec(id = "b", typeId = "t", inputs = listOf("a")),
        )
        val result = VideoDagPlanner.planWaves(nodes)
        assertTrue(result is VideoDagPlanResult.CycleDetected)
        assertEquals(listOf("a", "b"), (result as VideoDagPlanResult.CycleDetected).cycleNodeIds)
    }

    @Test
    fun planWaves_detectsMissingDependency() {
        val nodes = listOf(
            VideoDagNodeSpec(id = "a", typeId = "t", inputs = listOf("missing_node")),
        )
        val result = VideoDagPlanner.planWaves(nodes)
        assertTrue(result is VideoDagPlanResult.MissingDependency)
        val missing = result as VideoDagPlanResult.MissingDependency
        assertEquals("a", missing.nodeId)
        assertEquals("missing_node", missing.missingInputId)
    }

    @Test
    fun computeCacheKey_isDeterministicAndStripsSecrets() {
        val baseNode = VideoDagNodeSpec(
            id = "gen",
            typeId = "cloud_video",
            target = VideoExecutionTarget.CLOUD_API,
            inputs = listOf("prompt"),
            params = mapOf("model" to "veo-3", "apiKey" to "secret-1", "authorization" to "Bearer aaa"),
        )
        val rotatedSecretNode = baseNode.copy(
            params = mapOf("model" to "veo-3", "apiKey" to "secret-2", "authorization" to "Bearer bbb"),
        )
        val changedModelNode = baseNode.copy(
            params = mapOf("model" to "sora-2", "apiKey" to "secret-1"),
        )

        val k1 = VideoDagPlanner.computeCacheKey(baseNode, mapOf("prompt" to "abc"))
        val k2 = VideoDagPlanner.computeCacheKey(rotatedSecretNode, mapOf("prompt" to "abc"))
        val k3 = VideoDagPlanner.computeCacheKey(changedModelNode, mapOf("prompt" to "abc"))
        val k4 = VideoDagPlanner.computeCacheKey(baseNode, mapOf("prompt" to "xyz"))

        assertEquals(32, k1.length)
        assertEquals(k1, k2)
        assertNotEquals(k1, k3)
        assertNotEquals(k1, k4)
    }

    @Test
    fun downstreamNodeIds_returnsTransitiveSubgraphOnly() {
        val nodes = listOf(
            VideoDagNodeSpec(id = "a", typeId = "t"),
            VideoDagNodeSpec(id = "b", typeId = "t", inputs = listOf("a")),
            VideoDagNodeSpec(id = "c", typeId = "t", inputs = listOf("a")),
            VideoDagNodeSpec(id = "d", typeId = "t", inputs = listOf("b")),
        )
        assertEquals(setOf("b", "d"), VideoDagPlanner.downstreamNodeIds(nodes, "b"))
    }

    @Test
    fun cloudConfig_sanitizedForLog_masksApiKeyAndAuthHeaders() {
        val cfg = CloudVideoConfig(
            protocol = CloudVideoProtocol.GEMINI_VEO,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            apiKey = "AIza-super-secret",
            modelId = "veo-3.0-generate-preview",
            extraHeaders = mapOf(
                "Authorization" to "Bearer top-secret",
                "x-goog-api-key" to "secret-2",
                "X-Custom-Tag" to "mca-app",
            ),
        )
        val safe = cfg.sanitizedForLog()
        assertEquals("***", safe.apiKey)
        assertEquals("***", safe.extraHeaders["Authorization"])
        assertEquals("***", safe.extraHeaders["x-goog-api-key"])
        assertEquals("mca-app", safe.extraHeaders["X-Custom-Tag"])
    }
}
