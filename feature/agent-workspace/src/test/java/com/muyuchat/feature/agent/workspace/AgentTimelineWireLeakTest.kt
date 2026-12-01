package com.muyuchat.feature.agent.workspace

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 任务详情页的时间线**不得显示 `model.*` / `protocol.*` 的原始 summary**。
 *
 * ## 真机来源（2026-11-13）
 *
 * 从聊天页的「查看任务详情」进入后，时间线显示：
 *
 * ```
 * model.attempt_started / attemptOrdinal=1 step=0
 * model.attempt_settled / terminal=SUCCEEDED
 * protocol.error        / PROTOCOL_INVALID_JSON
 * ```
 *
 * 这是**第三个**渲染点。R179 只改了 `feature:chat` 的 `agentStepLineText`，
 * R180 补了 `AgentTraceBubble` 的 `text = step.summary`，而详情页走的是
 * `feature:agent-workspace` 的 `AgentTimelineProjection` —— **跨模块，所以两轮都没覆盖到**。
 *
 * ## 教训
 *
 * "修显示层泄漏"必须先 `grep` 出**所有** `event.summary` / `step.summary` 的渲染点，
 * 再逐个改。按模块边界找会漏。
 */
class AgentTimelineWireLeakTest {

    private fun projection(): String = File(
        projectRoot(),
        "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/AgentTimelineProjection.kt"
    ).readText(Charsets.UTF_8)

    @Test
    fun `model attempt events render typed copy instead of their summary`() {
        val source = projection()
        assertTrue(
            "model.attempt_started must be rewritten",
            source.contains("event.type == AgentEventTypes.MODEL_ATTEMPT_STARTED -> notes.modelAttemptStarted")
        )
        assertTrue(
            "model.attempt_settled must be rewritten",
            source.contains("event.type == AgentEventTypes.MODEL_ATTEMPT_SETTLED -> notes.modelAttemptSettled")
        )
    }

    @Test
    fun `protocol events render their localized type label`() {
        val source = projection()
        assertTrue(
            "protocol.* must not fall back to the raw summary",
            source.contains("event.type.startsWith(\"protocol.\")")
        )
    }

    @Test
    fun `the notes carry localized defaults`() {
        val source = projection()
        assertTrue(
            "the started note must have a Chinese default",
            source.contains("val modelAttemptStarted: String = \"模型开始\"")
        )
        assertTrue(
            "the settled note must have a Chinese default",
            source.contains("val modelAttemptSettled: String = \"模型回复完成\"")
        )
    }

    @Test
    fun `other events still show their human summary`() {
        // 工具结果、产物路径的 summary 是运行时的人话摘要，必须保留。
        val source = projection()
        assertTrue(
            "the fallback must still bound and show the real summary",
            source.contains("boundedText(event.summary, MAX_DETAIL_CHARS")
        )
        // 只断言"回退分支存在"，不检查具体字符串：工具生命周期那条原有分支
        // 用的是 `else -> null`，宽断言会误伤它（本轮第一版就这么错过了）。
        assertTrue(
            "the fallback branch must still exist",
            source.contains("else -> boundedText(event.summary")
        )
    }

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun `the activity draft path also rewrites model and protocol summaries`() {
        // 本文件有**两条**渲染路径：
        //   1. timelineLines 的 events.map（R196 修的）
        //   2. projectTimeline -> TimelineActivity.toDraft（详情页「轨迹」tab 走这条）
        // R196 只改了 (1)，真机上详情页仍然显示 attemptOrdinal=1 step=0，所以补 (2)。
        val source = projection()
        assertTrue(
            "TimelineActivity.toDraft must rewrite model.attempt_started",
            source.contains("first.type == AgentEventTypes.MODEL_ATTEMPT_STARTED -> notes.modelAttemptStarted")
        )
        assertTrue(
            "TimelineActivity.toDraft must rewrite protocol events",
            source.contains("first.type.startsWith(\"protocol.\")")
        )
        assertTrue(
            "the typed branch must win before the raw summary is consulted",
            source.contains("val summary = typedSummary ?:")
        )
    }

    @Test
    fun `tool rows keep their parsed summary`() {
        // 工具行的 summary 来自 parseToolLifecycleEvent（人话），必须优先于类型改写。
        val source = projection()
        assertTrue(
            "tool lifecycle summaries must still be preferred",
            source.contains("parsedEvents.asReversed()")
        )
    }
}
