package com.muyuchat.mca.agent.testing

import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentModelMessage
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentTranscriptRole
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 脚本化模型端口的推进规则。
 *
 * 这组用例的存在理由来自一次真机取证失败：脚标曾是**进程级**计数，两条 run 并发时第二条
 * 直接吃掉脚本的第二行，于是"本该一起睡 180 秒"的第二个 run 瞬间完成 —— 并发验证因此拿到
 * 了假证据（见 `docs/verification/FINAL_DELIVERY_2026-11-13-v2.md` 的 BC4）。
 */
class ScriptedAgentModelPortTest {

    private val binding = AgentModelBinding(
        providerId = "scripted",
        modelId = "scripted-agent",
        runtime = "scripted",
        assetFingerprint = "scripted-agent-fingerprint",
        protocolMode = AgentProtocolMode.PROMPTED_V1,
        modelDisplayName = "脚本化模型"
    )

    private fun request(runId: String, ordinal: Int = 1): AgentModelRequest =
        AgentModelRequest(
            attempt = AgentModelAttemptRef(
                attemptId = "attempt-$runId-$ordinal",
                runId = runId,
                stepIndex = 0,
                ordinal = ordinal
            ),
            binding = binding,
            systemPrompt = "s",
            messages = listOf(
                AgentModelMessage(
                    messageId = "m-1",
                    role = AgentTranscriptRole.USER,
                    content = "hi"
                )
            ),
            maxOutputTokens = 64
        )

    private fun infer(port: ScriptedAgentModelPort, runId: String, ordinal: Int = 1): String =
        runBlocking {
            val result = port.infer(request(runId, ordinal), AgentModelProgressSink { })
            (result as AgentModelResult.Success).visibleText
        }

    @Test
    fun `two runs each start from the first scripted line`() {
        val port = ScriptedAgentModelPort(listOf("first", "second"))

        // 关键：run-b 的第一次推理必须拿到 "first"，而不是接着 run-a 消费 "second"。
        assertEquals("first", infer(port, "run-a"))
        assertEquals("first", infer(port, "run-b"))
    }

    @Test
    fun `one run advances through its own script`() {
        val port = ScriptedAgentModelPort(listOf("first", "second"))

        assertEquals("first", infer(port, "run-a", ordinal = 1))
        assertEquals("second", infer(port, "run-a", ordinal = 2))
    }

    @Test
    fun `an exhausted script falls back to the default final envelope`() {
        val port = ScriptedAgentModelPort(listOf("only"))

        assertEquals("only", infer(port, "run-a"))
        assertEquals(
            ScriptedAgentModelPort.DEFAULT_FINAL_ENVELOPE,
            infer(port, "run-a", ordinal = 2)
        )
        assertTrue(
            "默认回复必须是可解码的 final 信封",
            ScriptedAgentModelPort.DEFAULT_FINAL_ENVELOPE.contains("\"kind\":\"final\"")
        )
    }
}
