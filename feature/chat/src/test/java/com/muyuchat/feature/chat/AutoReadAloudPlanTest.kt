package com.muyuchat.feature.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动朗读的触发时机契约。
 *
 * 三条规则来自用户能感知的行为：**整段完成才念**、**新轮开始先停**、**关掉开关不打断手动朗读**。
 * 抽成纯函数后，这三件事不再只靠源码里"看起来对"的 if 分支。
 */
class AutoReadAloudPlanTest {

    @Test
    fun `a reply that just finished is spoken when auto read is on`() {
        val plan = autoReadAloudPlan(
            autoReadAloud = true,
            isComplete = true,
            hasText = true,
            wasComplete = false
        )
        assertTrue(plan.speak)
        assertFalse(plan.stop)
    }

    @Test
    fun `history messages that were already complete are never spoken on list reuse`() {
        // 打开会话时历史回答首帧就是完成态：不能挨个念一遍。
        val plan = autoReadAloudPlan(
            autoReadAloud = true,
            isComplete = true,
            hasText = true,
            wasComplete = true
        )
        assertFalse("已完成的旧消息不应在进入会话时被朗读", plan.speak)
        assertFalse(plan.stop)
    }

    @Test
    fun `nothing is spoken while the reply is still streaming`() {
        val plan = autoReadAloudPlan(autoReadAloud = true, isComplete = false, hasText = true)
        assertFalse("流式过程中不能逐段出声", plan.speak)
        // 新轮开始要停掉上一轮，否则两条回答会叠着念。
        assertTrue(plan.stop)
    }

    @Test
    fun `an empty finished reply is not spoken`() {
        val plan = autoReadAloudPlan(autoReadAloud = true, isComplete = true, hasText = false)
        assertFalse(plan.speak)
        assertFalse(plan.stop)
    }

    @Test
    fun `turning auto read off never interrupts a manual read aloud`() {
        val streaming = autoReadAloudPlan(autoReadAloud = false, isComplete = false, hasText = true)
        assertFalse("关闭自动朗读时不能 stop，否则会打断用户手动发起的朗读", streaming.stop)
        assertFalse(streaming.speak)

        val finished = autoReadAloudPlan(autoReadAloud = false, isComplete = true, hasText = true)
        assertFalse(finished.speak)
        assertFalse(finished.stop)
    }
}
