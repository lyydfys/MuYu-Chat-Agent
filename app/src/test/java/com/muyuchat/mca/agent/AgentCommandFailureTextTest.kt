package com.muyuchat.mca.agent

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.mca.agent.projection.AgentCommandFailureText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 命令拒绝必须翻译成用户能懂的话。
 *
 * ## 为什么这条契约值得存在
 *
 * 2026-11-12 真机上，用户再发一次同样的 Agent 请求，聊天气泡里直接出现：
 *
 * ```
 * command chat-agent-d0680da372b7142a4d159f3a was already applied with different content
 * ```
 *
 * 内部命令 id + 内部措辞，用户既不知道错在哪，也看不懂"再发一次"为什么会失败。这条契约钉住：
 * 常见失败必须说人话，且**未知码仍要保留诊断**（不能为了好看而吞信息）。
 */
class AgentCommandFailureTextTest {

    private fun error(code: String, safeMessage: String = "internal detail for $code") = AgentError(
        code = code,
        category = AgentErrorCategory.INTERNAL,
        retryability = AgentRetryability.NEVER,
        safeMessage = safeMessage,
        correlationId = "corr-1"
    )

    @Test
    fun `a repeated request reads as a repeated request, not a content conflict`() {
        val text = AgentCommandFailureText.of(
            error(AgentErrorCodes.COMMAND_IDEMPOTENCY_CONFLICT)
        )
        assertFalse(
            "the internal wording must never reach the user",
            text.contains("was already applied") || text.contains("chat-agent-")
        )
        assertTrue("it must say what actually happened", text.contains("已经发出过"))
        assertTrue("and what to do next", text.contains("修改一下措辞"))
    }

    @Test
    fun `the common operational failures each say something actionable`() {
        mapOf(
            AgentErrorCodes.COMMAND_INVALID_STATE to "状态",
            AgentErrorCodes.RESOURCE_BUSY to "占用",
            AgentErrorCodes.MODEL_NOT_LOADED to "加载",
            AgentErrorCodes.MODEL_CONTEXT_LIMIT to "上下文",
            AgentErrorCodes.BUDGET_STEP_LIMIT to "预算",
            AgentErrorCodes.PERMISSION_EXPIRED to "授权"
        ).forEach { (code, keyword) ->
            val text = AgentCommandFailureText.of(error(code))
            assertTrue("$code must be readable, was: $text", text.contains(keyword))
            assertFalse("$code must not leak the raw message", text.contains("internal detail"))
        }
    }

    @Test
    fun `an unknown code keeps the diagnostic message instead of hiding it`() {
        val text = AgentCommandFailureText.of(error("SOMETHING_NEW", "raw runtime detail"))
        assertEquals(
            "unknown codes must stay diagnosable rather than be swallowed",
            "raw runtime detail",
            text
        )
    }

    @Test
    fun `a null code is treated as unknown`() {
        assertEquals(
            "a missing code is an unknown code",
            "no code given",
            AgentCommandFailureText.of(null, "no code given")
        )
    }
}
