package com.muyuchat.core.dsh.a11y.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用户接管判定的阈值行为。
 *
 * ## 为什么这条口径必须保守
 *
 * 误停（agent 无故停下）比漏判更糟：它会让用户以为功能坏了。所以这些用例重点验证
 * **不该判定为接管时一定不判**。
 */
class AgentUserTakeoverSignalTest {

    private val cooldown = AgentUserTakeoverSignal.OWN_ACTION_COOLDOWN_MILLIS
    private val window = AgentUserTakeoverSignal.OBSERVATION_WINDOW_MILLIS
    private val minChanges = AgentUserTakeoverSignal.MIN_CONSECUTIVE_CHANGES

    @Test
    fun `changes right after our own action are attributed to us`() {
        // 工具调用刚完成就出现的界面变化，就是我们自己造成的。
        val verdict = AgentUserTakeoverSignal.onContentChanged(
            changeAtMillis = 10_000L,
            ownActionAtMillis = 9_500L,
            previousStreak = 0,
            previousAtMillis = null
        )
        assertFalse(verdict.isUserTakeover)
        assertEquals("our own change must reset the streak", 0, verdict.ongoingStreak)
    }

    @Test
    fun `a single change outside the cooldown is not a takeover`() {
        val verdict = AgentUserTakeoverSignal.onContentChanged(
            changeAtMillis = 10_000L,
            ownActionAtMillis = 10_000L - cooldown - 1L,
            previousStreak = 0,
            previousAtMillis = null
        )
        assertFalse("one change may be an animation or a refresh", verdict.isUserTakeover)
        assertEquals(1, verdict.ongoingStreak)
    }

    @Test
    fun `consecutive changes outside the cooldown become a takeover`() {
        // 连续 minChanges 次、间隔都在窗口内、且都已过了自己的冷却期 → 判定为用户操作。
        var streak = 0
        var previous: Long? = null
        var base = 20_000L
        repeat(minChanges) {
            val verdict = AgentUserTakeoverSignal.onContentChanged(
                changeAtMillis = base,
                ownActionAtMillis = 1_000L,
                previousStreak = streak,
                previousAtMillis = previous
            )
            streak = verdict.ongoingStreak
            previous = base
            base += 600L
        }
        assertTrue(
            "$minChanges consecutive user changes must count as a takeover",
            streak >= minChanges
        )
    }

    @Test
    fun `a gap longer than the observation window restarts the count`() {
        // 孤立的变化（距上次超过窗口）不能累积成"连续操作"。
        val verdict = AgentUserTakeoverSignal.onContentChanged(
            changeAtMillis = 30_000L,
            ownActionAtMillis = 1_000L,
            previousStreak = 2,
            previousAtMillis = 30_000L - window - 1L
        )
        assertFalse(verdict.isUserTakeover)
        assertEquals("a gap must restart the streak", 1, verdict.ongoingStreak)
    }

    @Test
    fun `never calling a tool means every change is considered`() {
        // ownActionAtMillis = null 表示我们还没动过屏幕，那么连续变化应当被计入。
        var streak = 0
        var previous: Long? = null
        var base = 40_000L
        repeat(minChanges) {
            val verdict = AgentUserTakeoverSignal.onContentChanged(
                changeAtMillis = base,
                ownActionAtMillis = null,
                previousStreak = streak,
                previousAtMillis = previous
            )
            streak = verdict.ongoingStreak
            previous = base
            base += 400L
        }
        assertTrue("with no own action the changes are the user's", streak >= minChanges)
    }

    @Test
    fun `a clock that reports the change before our action is not swallowed`() {
        // 防御：负差值（脏数据）不能把用户操作误当成自己的。
        val verdict = AgentUserTakeoverSignal.onContentChanged(
            changeAtMillis = 50_000L,
            ownActionAtMillis = 50_100L,
            previousStreak = 0,
            previousAtMillis = null
        )
        assertEquals(
            "a negative delta must not be treated as within the cooldown",
            1,
            verdict.ongoingStreak
        )
    }
}
