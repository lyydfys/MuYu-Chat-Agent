package com.muyuchat.mca.agent.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「排队中 · 前面还有 N 个任务」的口径。
 *
 * 这个数字是单执行槽下唯一能把"在排队"和"卡死"分开的信号，所以它的口径值得钉死：
 * 数错一个，用户看到的就是一个永远不减少的假位置。
 *
 * 纯函数测试，无 DAO、无 Room、无协程：口径本身就是被验证的东西。
 */
class QueuedAheadCountTest {

    @Test
    fun `only strictly earlier runs count as ahead`() {
        val ahead = queuedAheadCount(
            selfRunId = "run-me",
            selfCreatedAt = 100L,
            activeRuns = listOf(
                "run-old" to 10L,
                "run-mid" to 50L,
                "run-me" to 100L,
                "run-new" to 150L
            )
        )
        assertEquals(2, ahead)
    }

    @Test
    fun `self is never counted even when timestamps tie`() {
        // 同批创建（或同一毫秒）是竞态下的正常现象；此时"前面"必须判为 0 而不是把自己算进去。
        val ahead = queuedAheadCount(
            selfRunId = "run-me",
            selfCreatedAt = 100L,
            activeRuns = listOf("run-me" to 100L, "run-sibling" to 100L)
        )
        assertEquals(0, ahead)
    }

    @Test
    fun `empty active list means nothing ahead`() {
        assertEquals(0, queuedAheadCount("run-me", 100L, emptyList()))
    }

    @Test
    fun `unknown self timestamp does not invent a position`() {
        // createdAt 缺失（历史行或损坏数据）时，调用方无法排序；这里只有"自己"在场，
        // 于是答案是 0 —— 但真正的"未知"由调用方用 null 表达，不由这个纯函数伪造。
        val ahead = queuedAheadCount(
            selfRunId = "run-me",
            selfCreatedAt = 0L,
            activeRuns = listOf("run-me" to 0L)
        )
        assertEquals(0, ahead)
    }
}
