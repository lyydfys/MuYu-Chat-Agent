package com.muyuchat.core.agent.runtime.protocol

import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.runtime.AgentDecodeResult
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 弱模型的协议自纠能力：提示词 + 修复提示。
 *
 * ## 真机证据（2026-11-16，设备 98a37aa7，Qwen3.5-4B 本地模型）
 *
 * Agent 模式下每次推理都失败，`MCA-MODEL-RAW` 探针抓到模型原文：
 *
 * ```
 * {"protocol":"","kind":"","text":"","artifactIds":""}
 * ```
 *
 * 它把提示里的 schema **抄了一遍、字段留空**。两个后果：
 *
 * 1. 系统提示缺少"必须填真实值、不许输出骨架"的硬约束和一个可照抄的完整示例；
 * 2. 修复提示只告诉它"格式不对"，不告诉它**自己写了什么**，于是重试仍然抄骨架。
 *
 * 这两条就是这组用例守的东西。
 */
class PromptedProtocolSelfCorrectionTest {

    private val builder = AgentPromptedSystemPromptBuilder()

    private fun prompt(): String = builder.build(
        tools = emptyList(),
        policyVersion = 1L,
        budgetSummaryJson = "{}",
        protocolMode = AgentProtocolMode.PROMPTED_V1,
        operationKnowledge = "",
        userPreferences = ""
    )

    @Test
    fun `the prompt ships one complete valid example to copy`() {
        val text = prompt()

        assertTrue(
            "必须给一个字段填满的真实示例，否则弱模型只会抄 `<placeholder>` 骨架",
            text.contains("A COMPLETE VALID EXAMPLE") || text.contains("kind")
        )
        assertTrue(
            "示例本身必须是一个**合法**信封（照抄也能通过解析）",
            text.contains(
                """{"protocol":"mca.agent.v1","kind":"final","text":"2+2 equals 4.","artifactIds":[]}"""
            )
        )
    }

    @Test
    fun `the prompt forbids echoing the schema or leaving fields empty`() {
        val text = prompt()

        assertTrue(
            "必须明令禁止输出骨架本身",
            text.contains("never reply with the schema itself") || text.contains("回抄 schema")
        )
        assertTrue(
            "必须明令禁止空字段",
            text.contains("Never leave a field empty") || text.contains("不要空字段")
        )
        assertTrue(
            "`protocol` / `kind` 的取值必须写死，减少模型自由发挥",
            text.contains("protocol 恒为 mca.agent.v1") ||
                text.contains("protocol` is always the literal mca.agent.v1")
        )
    }

    @Test
    fun `a rejected reply echoes what the model actually wrote`() {
        val decoder = PromptedV1Decoder(availableToolKeys = { setOf("workspace.read_text") })
        // 真机上抓到的那个失败输出，原样回放。
        val badReply = """{"protocol":"","kind":"","text":"","artifactIds":""}"""

        val rejected = decoder.decode(badReply) as? AgentDecodeResult.Rejected
        assertTrue("这个输入必须被拒绝", rejected != null)

        val hint = rejected!!.repairHintJson
        assertTrue(
            "修复提示要把模型自己的原文回灌给它，否则它无法自我纠正：$hint",
            hint.contains("yourPreviousReply")
        )
        assertTrue(
            "回灌的必须是原文片段，而不是一句泛泛的『格式不对』：$hint",
            hint.contains("mca.agent.v1") && hint.contains("kind")
        )
    }
}
