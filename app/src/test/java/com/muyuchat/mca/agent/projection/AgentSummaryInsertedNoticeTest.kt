package com.muyuchat.mca.agent.projection

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 总结消息写进会话之后，必须广播"哪个会话多了一条消息"。
 *
 * ## 为什么
 *
 * 写库不会让聊天页重新读。2026-11-13 真机：run 结束瞬间运行卡正确消失，
 * 但交接消息要**重进会话或重启**才出现，用户当场看不到结论
 * （`DELIVERY_AGENT_IN_CHAT_2026-11-13.md` §7.14）。
 *
 * 这条通道只广播**事实**，由订阅方决定是否重读——所以它能独立测试，
 * 也不会与 `ChatMessageListSection` 的 `LaunchedEffect` 取消语义纠缠。
 *
 * ## 为什么用契约断言而不是跑一遍 sink
 *
 * 构造一个真的 sink 需要 journal + dao + lastPositionOf 三个协程依赖，
 * 而这里要钉的是"**插入之后**才通知、且宿主默认不被告知"这两个顺序/默认事实，
 * 静态检查比伪造半个数据层更直接。
 */
class AgentSummaryInsertedNoticeTest {

    private fun sink(): String = File(
        projectRoot(),
        "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentTurnSummarySink.kt"
    ).readText(Charsets.UTF_8)

    private fun assembly(): String = File(
        projectRoot(),
        "app/src/main/java/com/muyuchat/mca/composition/AgentHostAssembly.kt"
    ).readText(Charsets.UTF_8)

    @Test
    fun `the notice is emitted only after the row is inserted`() {
        val source = sink()
        val insertAt = source.indexOf("dao.insertMessages(listOf(message.toEntity(chatSessionId, position)))")
        val notifyAt = source.indexOf("onMessageInserted(chatSessionId)")
        assertTrue("the sink must call the notice", notifyAt >= 0)
        assertTrue(
            "the notice must come AFTER the insert so a reload cannot miss the row",
            insertAt >= 0 && notifyAt > insertAt
        )
    }

    @Test
    fun `hosts without a subscriber keep the old behaviour`() {
        // 默认空实现：测试与无人值守调度（scheduled/intent/workflow run）行为完全不变。
        val source = sink()
        assertTrue(
            "the callback must default to a no-op",
            source.contains("private val onMessageInserted: (sessionId: String) -> Unit = {}")
        )
    }

    @Test
    fun `the assembly wires the notice to a real channel`() {
        val source = assembly()
        assertTrue(
            "the assembly must provide the callback",
            source.contains("onMessageInserted = { sessionId -> agentMessageInserted.tryEmit(sessionId) }")
        )
        assertTrue(
            "the channel must not block the writer",
            source.contains("agentMessageInserted.tryEmit(sessionId)")
        )
        assertFalse(
            "a suspending emit would let an optional notice stall the summary write",
            source.contains("agentMessageInserted.emit(sessionId)")
        )
    }

    @Test
    fun `the channel is exposed for the transcript to subscribe`() {
        val source = assembly()
        assertTrue(
            "subscribers need a read-only view",
            source.contains("internal val agentMessagesInserted: SharedFlow<String>")
        )
        assertTrue(
            "it must be a real shared flow, not a single-consumer channel",
            source.contains("agentMessageInserted.asSharedFlow()")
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
}
