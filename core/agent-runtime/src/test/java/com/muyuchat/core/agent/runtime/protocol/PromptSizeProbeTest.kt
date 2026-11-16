package com.muyuchat.core.agent.runtime.protocol

import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import org.junit.Test

/**
 * 只为量一次：真实规模下的 Agent 系统提示有多大。
 *
 * 真机现象是「模型每次只吐 40 个字符就停」，怀疑提示被引擎按上下文窗口截断。
 * 上下文窗口未知（binding.contextWindowTokens = null），所以先量出提示的**实际体积**，
 * 才能判断 4096 的 n_ctx 是否装得下。
 */
class PromptSizeProbeTest {

    @Test
    fun `print the real-world system prompt size`() {
        val builder = AgentPromptedSystemPromptBuilder()
        val tools = (1..14).map { i ->
            AgentToolDescriptor(
                toolKey = "workspace.tool_$i",
                version = "1",
                displayName = "Workspace tool $i",
                description = "Does the number $i thing with files: reads, writes, lists and reports. " +
                    "Arguments must match the declared schema exactly.",
                schemaJson = "{\"type\":\"object\",\"properties\":{" +
                    "\"path\":{\"type\":\"string\",\"description\":\"workspace relative path\"}," +
                    "\"content\":{\"type\":\"string\",\"description\":\"utf-8 text\"}}," +
                    "\"required\":[\"path\"],\"additionalProperties\":false}",
                schemaHash = "sha256:probe000000000000000000000000000000000000000000000000000000000$i",
                sideEffect = AgentToolSideEffect.READ_ONLY,
                dataClass = AgentDataClass.PUBLIC
            )
        }
        val prompt = builder.build(
            tools = tools,
            policyVersion = 7L,
            budgetSummaryJson = "{\"textOutputTokens\":2048,\"toolInvocations\":8,\"modelAttempts\":12}",
            protocolMode = AgentProtocolMode.PROMPTED_V1,
            operationKnowledge = "",
            userPreferences = ""
        )
        println("PROBE systemPrompt chars=" + prompt.length)
        println("PROBE rough tokens=" + (prompt.length / 4))
        println("PROBE toolsSection=" + (prompt.length - prompt.indexOf("AVAILABLE TOOLS:")))
    }
}
