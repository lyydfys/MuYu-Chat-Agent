package com.muyuchat.mca.agent.projection

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 写入聊天记录时，**角色取值必须与聊天自身一致**。
 *
 * ## 为什么这条值得钉
 *
 * 持久层与协议层用的是两套约定：
 *
 * | 层 | USER | ASSISTANT |
 * | --- | --- | --- |
 * | 持久层（`chat_messages.role`） | `"USER"` | `"ASSISTANT"` |
 * | 协议层（模型消息） | `"user"` | `"assistant"` |
 *
 * 2026-11-12 真机数据库里出现过一次真实的不一致：同一个会话内 9 条 `ASSISTANT` + 1 条
 * `assistant`，而那唯一一条小写的正是 Agent 写进去的（也是唯一带 `agentTraceJson` 的）。
 *
 * 后果不是崩溃，而是**静默漏算**：`AssistantSessionProvenance` 与 `CharacterLongTermMemory`
 * 都以大写判定 assistant 消息，于是 Agent 那条不会被认作 assistant——
 * 溯源、长期记忆与上下文组装都会少算它，而界面上看起来一切正常。
 */
class AgentChatRoleConsistencyTest {

    @Test
    fun `the agent sink writes the same uppercase role the chat store uses`() {
        val sink = source(SINK)
        assertTrue(
            "the agent sink must persist the uppercase role",
            sink.contains("private const val AGENT_ROLE = \"ASSISTANT\"")
        )
        // 真正写进 row 的那一行：曾写 `.lowercase()`，与聊天存储的约定相反。
        // 2026-11-13 真机 pos=156 就是一条 role='assistant' 的 Agent 总结，
        // 读取端 `Role.valueOf("assistant")` 失败后按 USER 渲染。
        assertTrue(
            "the persisted role must not be lowercased",
            !sink.contains("role.name.lowercase()")
        )
        assertTrue(
            "the persisted role must use Role.name",
            sink.contains("role = role.name,")
        )
    }

    @Test
    fun `reading tolerates historical lowercase roles instead of silently becoming user`() {
        val mapping = source(MAPPING)
        assertTrue(
            "the reader must accept lowercase assistant rows written before the fix",
            mapping.contains("Role.valueOf(role.uppercase())")
        )
    }

    @Test
    fun `both provenance and long-term memory judge assistant messages in uppercase`() {
        // 这两处是"什么算一条 assistant 消息"的实际判定点；它们都要求大写。
        assertEquals(
            true,
            source(PROVENANCE).contains("message.role == \"ASSISTANT\"")
        )
        assertEquals(
            true,
            source(LONG_TERM_MEMORY).contains("setOf(\"USER\", \"ASSISTANT\")")
        )
    }

    private fun source(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val SINK =
            "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentTurnSummarySink.kt"
        const val PROVENANCE =
            "app/src/main/java/com/muyuchat/mca/AssistantSessionProvenance.kt"
        const val LONG_TERM_MEMORY =
            "app/src/main/java/com/muyuchat/mca/CharacterLongTermMemory.kt"
        const val MAPPING =
            "app/src/main/java/com/muyuchat/mca/ChatSessionPersistenceMapping.kt"
    }

    @Test
    fun `a row carrying an agent trace is always read as assistant`() {
        // 历史脏数据：pos=154 的 role 是 'USER'，但内容是 Agent 的总结
        // （"当前电量 100%，正在充电。"）且带 agentTrace。按 role 读会把它显示成
        // "用户说的话"——而只有 Agent 会写 trace，所以 trace 本身就是更强的证据。
        val mapping = source(MAPPING)
        assertTrue(
            "a traced row must be forced to ASSISTANT",
            mapping.contains("} else {\n            Role.ASSISTANT\n        }")
        )
        assertTrue(
            "the trace column must gate the role decision",
            mapping.contains("if (agentTraceJson.isNullOrBlank())")
        )
    }
}
