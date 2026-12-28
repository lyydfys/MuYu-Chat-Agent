package com.muyuchat.mca.agent.kernel

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.routing.AgentRouteInput
import com.muyuchat.mca.agent.routing.AgentTaskRouter
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenTarget
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Group B pure-Kotlin benchmark matching `native/agent-kernel/crates/kernel/examples/kernel_bench.rs`
 * inputs and parameters (30 warmups, 200 measured iterations x 3 rounds).
 */
class AgentKernelKotlinBenchTest {

    private fun genGuiNodes(nodeCount: Int): List<A11yNode> = (0 until nodeCount).map { i ->
        val text = when {
            i == nodeCount - 1 -> "搜索"
            i % 7 == 0 -> "搜索联系人"
            i % 11 == 0 -> "消息设置 Item"
            else -> "常规选项文本"
        }
        A11yNode(
            index = i,
            depth = (i % 8) + 1,
            text = text,
            desc = "",
            cls = "android.widget.TextView",
            rect = A11yRect(16, (i % 30) * 48, 320, 48),
            clickable = i % 2 == 0,
            input = false,
            checked = false,
            selected = false,
            scrollable = false,
            password = i % 19 == 0,
            redacted = false,
            ref = A11yNodeRef(7L, i % com.muyuchat.core.dsh.a11y.policy.A11yLimits.MAX_NODES)
        )
    }

    private fun estimateTokensKotlin(segments: List<String>): Int {
        var total = ("You are MCA.".toByteArray(Charsets.UTF_8).size + 2) / 3 + 1
        for (seg in segments) {
            total += (seg.toByteArray(Charsets.UTF_8).size + 2) / 3 + 1 + 4
        }
        return total
    }

    private fun bench(
        rows: MutableList<String>,
        operator: String,
        inputSize: String,
        payloadBytes: Int,
        op: () -> Int
    ) {
        var sink = 0
        repeat(30) { sink += op() }
        for (round in 1..3) {
            val samples = DoubleArray(200)
            for (i in 0 until 200) {
                val t0 = System.nanoTime()
                sink += op()
                samples[i] = (System.nanoTime() - t0) / 1_000.0
            }
            samples.sort()
            val p50 = samples[samples.size / 2]
            val p95 = samples[(samples.size * 95) / 100]
            val max = samples.last()
            rows += "B_KOTLIN,$operator,$inputSize,$round,200,%.2f,%.2f,%.2f,$payloadBytes,0,$sink"
                .format(java.util.Locale.ROOT, p50, p95, max)
        }
    }

    @Test
    fun `group B pure Kotlin benchmark emits CSV matching Rust tiers`() {
        val rows = mutableListOf(
            "group,operator,input_size,round,iterations,p50_us,p95_us,max_us,payload_bytes,status,checksum"
        )
        val target = ScreenTarget(byText = listOf("搜索", "确定"), byDescription = listOf("搜索"))
        for (n in listOf(32, 128, 250, 512, 2048, 4096)) {
            val nodes = genGuiNodes(n)
            bench(rows, "gui_candidates", "$n", n * 150) {
                AgentScreenTargetResolver.candidates(target, nodes).size
            }
        }
        for (kb in listOf(1, 8, 64, 256)) {
            val count = (kb * 1024 / 512).coerceAtLeast(2)
            val body = "你好world0123456789".repeat(25)
            val segs = List(count) { body }
            bench(rows, "context_plan", "${kb}KiB", kb * 1024) {
                estimateTokensKotlin(segs)
            }
        }
        val routeInput = AgentRouteInput(
            goal = "现在几点了？距离明天还有多久？",
            hasAttachments = false,
            isActiveInterjection = false,
            hasPendingQuestion = false,
            availableToolKeys = setOf("device.status", "device.screen"),
            modelSupportsVision = false,
            offlineForced = true,
            isCloud = false
        )
        bench(rows, "router_suggest", "single", routeInput.goal.toByteArray(Charsets.UTF_8).size) {
            AgentTaskRouter.route(routeInput).tier.ordinal
        }

        val outFile = File(
            System.getProperty("user.dir").let { dir ->
                if (dir.endsWith("app")) File(dir).parentFile else File(dir)
            },
            ".verify/agent-v2/20261225-40349164-r1/kernel-bench-kotlin.csv"
        )
        outFile.parentFile?.mkdirs()
        outFile.writeText(rows.joinToString("\n") + "\n", Charsets.UTF_8)
        assertTrue(outFile.isFile && rows.size > 10)
    }
}
