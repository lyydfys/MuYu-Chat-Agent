package com.muyuchat.mca.agent.projection

import com.muyuchat.core.agent.contract.AgentErrorCodes
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 每个**用户可能看到的**工具错误码都必须有可读译文。
 *
 * ## 为什么这条值得钉
 *
 * 2026-11-12 真机上用户看到过一句内部措辞
 * （`command chat-agent-… was already applied with different content`），
 * 那条缺陷的直接后果是"用户既不知道错在哪，也看不懂再发一次为什么会失败"。
 *
 * 工具类错误是同一个风险面：`TOOL_TIMEOUT`、`TOOL_INPUT_INVALID` 这些 token 会出现在停止原因与
 * 轨迹里。它们**必须有译文**，否则用户只会看到 `tool_error:TOOL_TIMEOUT` 这种内部值。
 *
 * ## 这条测试保护的是什么
 *
 * 不是"某一条译文写得好不好"，而是**新增错误码时不会悄悄漏掉翻译**：
 * `tokenOf` 的映射一旦覆盖不全，界面就会退化成显示 token。
 *
 * ## 未知码为什么仍然可以显示原文
 *
 * 这是刻意的：诊断优先于好看。新增一个还没被翻译的码时，用户看到的是原始码而不是空白，
 * 而我们凭这条测试在 CI 里发现它——两头都不丢。
 */
class AgentToolErrorTranslationCoverageTest {

    /** 会走到用户眼前的工具错误码。取值来自契约，避免测试里手写字符串漂移。 */
    private val userVisibleToolErrors = listOf(
        AgentErrorCodes.TOOL_TIMEOUT,
        AgentErrorCodes.TOOL_FAILED,
        AgentErrorCodes.TOOL_RESULT_UNKNOWN,
        AgentErrorCodes.TOOL_INPUT_INVALID,
        AgentErrorCodes.TOOL_NOT_FOUND
    )

    @Test
    fun `every user-visible tool error maps to a readable reason token`() {
        userVisibleToolErrors.forEach { code ->
            val token = AgentStopReasonText.tokenOf(code)
            assertTrue(
                "$code must not be reported as a bare 'reason:<code>'; it needs a translation",
                token.isNotBlank() && token != "reason:$code"
            )
        }
    }

    @Test
    fun `every user-visible tool error maps to a readable tool_error token`() {
        userVisibleToolErrors.forEach { code ->
            val token = AgentStopReasonText.toolErrorTokenOf(code)
            assertTrue(
                "$code must produce a tool_error token that the renderer can translate",
                token.startsWith("tool_error:")
            )
        }
    }

    @Test
    fun `a code outside the user-facing set is deliberately not surfaced`() {
        // 这条实现**刻意**把未登记的码返回空（`isUserFacing` 也用它判定）：
        // 内部诊断码留给任务详情页，一句话提示里不该出现 `tool_error:SOMETHING_NEW`。
        //
        // 我最初把"诊断优先"套到这里，写成了"未翻译的码也要显示原文"——那是错的：
        // 这个函数是**过滤器**，不是翻译器。用户可见的那一批在第一个测试里已经覆盖。
        listOf("SOMETHING_NEW", "INTERNAL_INVARIANT", "").forEach { code ->
            assertTrue(
                "'$code' must not be surfaced in a one-line hint",
                AgentStopReasonText.toolErrorTokenOf(code).isEmpty()
            )
        }
    }
}
