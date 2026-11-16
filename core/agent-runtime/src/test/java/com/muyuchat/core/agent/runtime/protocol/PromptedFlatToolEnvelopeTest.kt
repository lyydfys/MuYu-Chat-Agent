package com.muyuchat.core.agent.runtime.protocol

import com.muyuchat.core.agent.runtime.AgentControlMessage
import com.muyuchat.core.agent.runtime.AgentDecodeResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 扁平 tool 信封（R399）。
 *
 * 4B 本地模型在「只教嵌套形状」时稳定卡在 `"kind":"` 之后 —— 正是要开 `call` 的那一字符。
 * 扁平形状少一层嵌套，解码结果与嵌套完全一致，所以下游（校验/审批/派发/日志）无从区分。
 */
class PromptedFlatToolEnvelopeTest {

    private val toolKeys = setOf("workspace.list", "workspace.read_text")

    private fun decode(raw: String) = PromptedV1Decoder({ toolKeys }).decode(raw)

    @Test
    fun `flat envelope decodes to the same tool call as the nested one`() {
        val nested = decode(
            """{"protocol":"mca.agent.v1","kind":"tool","call":{"name":"workspace.list","arguments":{"path":"."}}}"""
        )
        val flat = decode(
            """{"protocol":"mca.agent.v1","kind":"tool","name":"workspace.list","arguments":{"path":"."}}"""
        )
        assertTrue("nested: " + nested, nested is AgentDecodeResult.Accepted)
        assertTrue("flat: " + flat, flat is AgentDecodeResult.Accepted)
        assertEquals(
            (nested as AgentDecodeResult.Accepted).message,
            (flat as AgentDecodeResult.Accepted).message
        )
        assertEquals(
            """{"path":"."}""",
            ((flat.message as AgentControlMessage.ToolCall).argumentsJson)
        )
    }

    @Test
    fun `flat envelope still rejects an unknown tool and a missing name`() {
        val unknown = decode(
            """{"protocol":"mca.agent.v1","kind":"tool","name":"workspace.delete","arguments":{}}"""
        )
        assertTrue("unknown tool must be rejected: " + unknown, unknown is AgentDecodeResult.Rejected)

        val missing = decode("""{"protocol":"mca.agent.v1","kind":"tool","arguments":{}}""")
        assertTrue("missing name must be rejected: " + missing, missing is AgentDecodeResult.Rejected)
    }
}
