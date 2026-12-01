package com.muyuchat.feature.agent.workspace

import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `statusDetail` 的码版本与中文版本必须**判据一致**。
 *
 * ## 为什么这条最值得钉
 *
 * 用户看到的"为什么暂停"取决于两层：投影层判断该说哪一句（`describeRunStatus`），
 * 以及渲染层把那个码翻译成什么（`agentStatusDetailText`）。判据被复制到了
 * `statusDetailCode`，两份实现完全可能漂移 —— 一边加了分支另一边没加，
 * 结果就是**用户看到的原因与实际拦住他的条件不符**。
 *
 * 这类错误不会崩、不会报错，只是把用户引向错误的排查方向
 * （2026-11-12 真机上就出现过一次：PAUSED 被描述成"你按了停止"，实际是预算耗尽）。
 *
 * ## 断言方式
 *
 * 对每个状态只比对**非空性**：两边都必须给出说明，或两边都不给。
 * 不比对具体文字（码不是中文串的翻译），只比对"有没有"。
 */
class AgentStatusDetailCodeTest {

    @Test
    fun `the code version agrees with the string version for every status`() {
        // 用事件为空、无快照的最简输入，逐一覆盖所有状态。
        AgentWorkspaceStatus.entries.forEach { status ->
            val stringVersion = testDescribeRunStatus(status)
            val codeVersion = statusDetailCode(
                snapshot = null,
                status = status,
                events = emptyList()
            )
            assertEquals(
                "string and code versions disagree for $status " +
                    "(string='$stringVersion', code='$codeVersion')",
                stringVersion != null,
                codeVersion != null
            )
        }
    }

    @Test
    fun `a protocol repair is reported as its own reason instead of a budget message`() {
        // 这是真机上出过的那类错误：协议修复耗尽预算，却只说"预算用尽"，
        // 用户会去找预算设置，而真正该换的是模型。
        val events = listOf(
            AgentEvent(
                eventId = "e1",
                runId = "r1",
                sequence = 1,
                type = AgentEventTypes.PROTOCOL_ERROR,
                createdAtMillis = 1_000L,
                summary = "invalid protocol"
            )
        )
        val code = statusDetailCode(
            snapshot = null,
            status = AgentWorkspaceStatus.BUDGET_LIMIT,
            events = events
        )
        assertEquals("budget_protocol_repair", code)
        assertTrue(
            "the protocol-repair branch must not fall through to the generic budget message",
            code != "budget_spent"
        )
    }

    @Test
    fun `every code has a string resource`() {
        val codes = listOf(
            "waiting_resource", "waiting_approval", "waiting_user", "stopping", "pausing",
            "paused_binding_changed", "paused_no_foreground_service", "paused_resource_timeout",
            "paused_generic", "denied_approval_expired", "denied_approval_stale", "denied_loop",
            "denied_tool", "denied_approval_gone", "denied_generic", "budget_context_limit",
            "budget_protocol_repair", "budget_spent", "protocol_unsupported", "mcp_offline",
            "skill_missing_tool", "restored", "needs_review", "cancelled", "failed", "idle"
        )
        codes.forEach { code ->
            assertTrue(
                "status detail code '$code' has no string resource",
                com.muyuchat.feature.agent.workspace.ui.agentStatusDetailRes(code) != 0
            )
        }
    }

    @Test
    fun `an unknown code signals a fallback`() {
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentStatusDetailRes("new_code"))
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentStatusDetailRes(null))
    }

    /** 取中文版本是否为空（`describeRunStatus` 是 internal，测试同模块可见）。 */
    private fun testDescribeRunStatus(status: AgentWorkspaceStatus): String? =
        describeRunStatus(snapshot = null, status = status, events = emptyList())
}
