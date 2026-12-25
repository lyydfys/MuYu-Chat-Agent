package com.muyuchat.mca.video.dag

import com.muyuchat.core.video.contract.VideoDagNodeSpec
import com.muyuchat.core.video.contract.VideoDagNodeStatus
import com.muyuchat.core.video.contract.VideoExecutionTarget
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoHybridDagExecutorTest {

    @Test
    fun execute_cachesNodesOnDiskAndSupportsSingleNodeRerunInvalidation() = runBlocking {
        val tempDir = Files.createTempDirectory("dag_exec_test").toFile()
        val cacheFile = File(tempDir, "dag_node_cache.json")
        val nodes = listOf(
            VideoDagNodeSpec(id = "a", typeId = "prompt", target = VideoExecutionTarget.LOCAL_NATIVE),
            VideoDagNodeSpec(id = "b", typeId = "cloud_gen", target = VideoExecutionTarget.CLOUD_API, inputs = listOf("a")),
            VideoDagNodeSpec(id = "c", typeId = "local_gen", target = VideoExecutionTarget.LOCAL_NATIVE, inputs = listOf("a")),
            VideoDagNodeSpec(id = "d", typeId = "concat", target = VideoExecutionTarget.LOCAL_NATIVE, inputs = listOf("b", "c")),
        )

        val execCount = AtomicInteger(0)
        val executor1 = VideoHybridDagExecutor(cacheFile)
        val firstRun = executor1.execute(nodes, VideoHybridDagExecutor.NodeHandler { node, _ ->
            execCount.incrementAndGet()
            VideoHybridDagExecutor.NodeOutput(nodeId = node.id, cacheKey = "", metadata = mapOf("run" to "1"))
        })
        assertTrue(firstRun.succeeded)
        assertEquals(4, firstRun.executedCount)
        assertEquals(0, firstRun.cacheHits)
        assertEquals(4, execCount.get())

        // Second run with fresh executor reading persisted cache hits 100% cache
        val executor2 = VideoHybridDagExecutor(cacheFile)
        val secondRun = executor2.execute(nodes, VideoHybridDagExecutor.NodeHandler { node, _ ->
            execCount.incrementAndGet()
            VideoHybridDagExecutor.NodeOutput(nodeId = node.id, cacheKey = "")
        })
        assertTrue(secondRun.succeeded)
        assertEquals(0, secondRun.executedCount)
        assertEquals(4, secondRun.cacheHits)
        assertEquals(4, execCount.get())

        // Single-node rerun from "b" invalidates only {b, d}; "a" and "c" stay cached
        val invalidated = executor2.invalidateFrom(nodes, "b")
        assertEquals(setOf("b", "d"), invalidated)

        val thirdRun = executor2.execute(nodes, VideoHybridDagExecutor.NodeHandler { node, _ ->
            execCount.incrementAndGet()
            VideoHybridDagExecutor.NodeOutput(nodeId = node.id, cacheKey = "")
        })
        assertTrue(thirdRun.succeeded)
        assertEquals(2, thirdRun.executedCount)
        assertEquals(2, thirdRun.cacheHits)
        assertEquals(VideoDagNodeStatus.CACHED, thirdRun.statuses["a"])
        assertEquals(VideoDagNodeStatus.CACHED, thirdRun.statuses["c"])
        assertEquals(VideoDagNodeStatus.SUCCEEDED, thirdRun.statuses["b"])
        assertEquals(VideoDagNodeStatus.SUCCEEDED, thirdRun.statuses["d"])
    }

    @Test
    fun execute_skipsDownstreamNodesWhenUpstreamFails() = runBlocking {
        val nodes = listOf(
            VideoDagNodeSpec(id = "a", typeId = "prompt"),
            VideoDagNodeSpec(id = "b", typeId = "cloud_gen", inputs = listOf("a")),
        )
        val executor = VideoHybridDagExecutor()
        val report = executor.execute(nodes, VideoHybridDagExecutor.NodeHandler { node, _ ->
            if (node.id == "a") error("boom")
            VideoHybridDagExecutor.NodeOutput(nodeId = node.id, cacheKey = "")
        })
        assertFalse(report.succeeded)
        assertEquals("a", report.failedNodeId)
        assertEquals(VideoDagNodeStatus.FAILED, report.statuses["a"])
        assertEquals(VideoDagNodeStatus.SKIPPED, report.statuses["b"])
    }
}
