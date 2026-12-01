package com.muyuchat.mca

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `ChatSessionStore.messagesOf` 是 Agent 总结写入后的**按会话重读**入口。
 *
 * ## 为什么需要它
 *
 * `RoomAgentTurnSummarySink` 写完总结会广播"哪个会话多了消息"（`agentMessagesInserted`）。
 * 订阅方收到后要重读那一会话。用整表 `load()` 会读所有会话且是 `runBlocking`，
 * 放在 UI 订阅里卡主线程；所以要一个按会话、`suspend` 的读。
 *
 * ## 为什么钉 `null` 与空列表的区别
 *
 * - `null` = 读失败（表读异常）
 * - `emptyList` = 这个会话确实一条消息都没有
 *
 * 合并两者会让"读失败"看起来像"消息被清空了"，于是调用方可能把界面的消息**清空掉**。
 * 这是比"不刷新"严重得多的后果，所以必须钉住。
 */
class AgentSessionMessagesReadTest {

    private fun store(): String = File(
        projectRoot(),
        "app/src/main/java/com/muyuchat/mca/ChatSessionStore.kt"
    ).readText(Charsets.UTF_8)

    @Test
    fun `a single session can be read without loading the whole table`() {
        val source = store()
        assertTrue(
            "the per-session read must exist",
            source.contains("suspend fun messagesOf(sessionId: String): List<ChatMessage>?")
        )
        assertTrue(
            "it must read that session only",
            source.contains("database.chatSessionDao().messages(sessionId)")
        )
        // 不能用整表 load：那会读所有会话，且是 runBlocking。
        val body = source.substringAfter("suspend fun messagesOf(sessionId: String)")
            .substringBefore("fun save(sessions")
        assertFalse(
            "the read must not call load() (whole-table, runBlocking)",
            body.contains("load()")
        )
    }

    @Test
    fun `a failed read is null, not an empty list`() {
        val source = store()
        val body = source.substringAfter("suspend fun messagesOf(sessionId: String)")
            .substringBefore("fun save(sessions")
        assertTrue(
            "a failure must be null so it cannot be mistaken for an empty session",
            body.contains("runCatching")
        )
        assertFalse(
            "a failure must not degrade to emptyList()",
            body.contains("getOrDefault(emptyList())")
        )
        assertTrue(
            "it must be suspend so the collector never blocks a thread",
            source.contains("suspend fun messagesOf(sessionId: String)")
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
