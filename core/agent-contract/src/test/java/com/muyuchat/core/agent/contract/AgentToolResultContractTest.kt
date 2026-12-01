package com.muyuchat.core.agent.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * `AgentToolResult` 的构造期约束。
 *
 * ## 为什么补这条测试
 *
 * 2026-11-13 核对契约不变量时发现：`AgentToolResult.init` 有两条 `require`，但**全仓零测试覆盖**
 * （`core/agent-contract` 的测试里没有任何一处构造它）。同类约束在 `AgentModelTurn` 那边是有测试的
 * （`artifactReferencesAreUniqueAndBounded`），只有它被漏了。
 *
 * 这两条约束的实际后果不对称：
 * - **空 `summary`** 会抛异常，把一次工具调用直接打断。而工具是自己构造成功结果的，
 *   一个写错的 `summary = ""` 会让整轮 run 失败在构造期，而且看不出是"契约拒绝"还是"工具坏了"。
 * - **超过 20 个 artifact** 同样抛异常，但它更像是"工具该分批而不是该崩"。
 *
 * 补测试的目的不是让约束更严，而是让**违反它的方式变得可预期**：现在任何人改工具实现时，
 * 至少有一条用例说明"这两个字段有硬约束"。
 */
class AgentToolResultContractTest {

    private fun result(
        summary: String = "ok",
        artifactIds: List<String> = emptyList()
    ) = AgentToolResult(
        status = AgentToolResultStatus.SUCCEEDED,
        summary = summary,
        artifactIds = artifactIds
    )

    @Test
    fun `a normal result is accepted`() {
        assertEquals(AgentToolResultStatus.SUCCEEDED, result().status)
    }

    @Test
    fun `a blank summary is rejected`() {
        // 空白（含纯空格）与空串一样被拒：模型读到一行空格等于没有内容。
        listOf("", "   ", "\n\t ").forEach { blank ->
            assertThrows(
                "summary '$blank' must be rejected",
                IllegalArgumentException::class.java
            ) { result(summary = blank) }
        }
    }

    @Test
    fun `twenty artifact references are allowed and twenty-one are not`() {
        // 边界要成对断言：只测 21 个会掩盖"20 个被误拒"。
        assertEquals(20, result(artifactIds = (1..20).map { "artifact-$it" }).artifactIds.size)
        assertThrows(IllegalArgumentException::class.java) {
            result(artifactIds = (1..21).map { "artifact-$it" })
        }
    }

}
