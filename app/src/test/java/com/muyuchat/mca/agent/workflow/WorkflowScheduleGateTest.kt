package com.muyuchat.mca.agent.workflow

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 条件门控的纯逻辑测试：不依赖 Android、不碰文件、不碰时钟。
 *
 * 覆盖三类真实风险：
 * 1. 阈值语义（变化量绝对值、首次建立基准、无观测值必须明确拒绝）；
 * 2. 「每天最多一次」的跨天边界（同一自然日拦截、次日放行）；
 * 3. 畸形输入拒绝（0/负数/非数字/NaN/Infinity），避免门控被静默退化成"永远放行"。
 */
class WorkflowScheduleGateTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private fun evaluate(
        gate: WorkflowScheduleGate?,
        candidate: Long,
        observed: Double?,
        lastFired: Long? = null,
        lastObserved: Double? = null
    ): WorkflowScheduleGateDecision = WorkflowScheduleGateEvaluator.evaluate(
        gate = gate,
        candidateMillis = candidate,
        zone = zone,
        observedValue = observed,
        lastFiredMillis = lastFired,
        lastObservedAtFire = lastObserved
    )

    @Test
    fun `an absent gate keeps the legacy fire-on-schedule behaviour`() {
        val decision = evaluate(gate = null, candidate = millis(2026, 11, 11, 9, 0), observed = null)
        assertEquals(WorkflowScheduleGateDecision.Allow(), decision)
    }

    @Test
    fun `a gate with both switches off is equivalent to no gate`() {
        val gate = WorkflowScheduleGate(deltaThreshold = null, atMostOncePerDay = false)
        assertTrue(!gate.enabled)
        assertEquals(
            WorkflowScheduleGateDecision.Allow(),
            evaluate(gate = gate, candidate = millis(2026, 11, 11, 9, 0), observed = 1.0)
        )
    }

    @Test
    fun `the first threshold evaluation establishes a baseline instead of blocking forever`() {
        val gate = WorkflowScheduleGate(deltaThreshold = 2.0)
        val decision = evaluate(
            gate = gate,
            candidate = millis(2026, 11, 11, 9, 0),
            observed = 10.0,
            lastObserved = null
        )
        assertEquals(WorkflowScheduleGateDecision.Allow(establishesBaseline = true), decision)
    }

    @Test
    fun `a change below the threshold is blocked and a change at or above it is allowed`() {
        val gate = WorkflowScheduleGate(deltaThreshold = 2.0)
        val candidate = millis(2026, 11, 11, 9, 0)

        val below = evaluate(gate, candidate, observed = 11.5, lastObserved = 10.0)
        assertEquals(
            WorkflowScheduleGateDecision.Block(WorkflowScheduleGateReason.BELOW_THRESHOLD),
            below
        )

        val exact = evaluate(gate, candidate, observed = 12.0, lastObserved = 10.0)
        assertEquals(WorkflowScheduleGateDecision.Allow(), exact)

        val above = evaluate(gate, candidate, observed = 14.0, lastObserved = 10.0)
        assertEquals(WorkflowScheduleGateDecision.Allow(), above)
    }

    @Test
    fun `a drop past the threshold counts as movement in either direction`() {
        val gate = WorkflowScheduleGate(deltaThreshold = 2.0)
        val decision = evaluate(
            gate,
            millis(2026, 11, 11, 9, 0),
            observed = 7.0,
            lastObserved = 10.0
        )
        assertEquals(WorkflowScheduleGateDecision.Allow(), decision)
    }

    @Test
    fun `a missing observation is explicitly not fireable and never treated as unchanged`() {
        val gate = WorkflowScheduleGate(deltaThreshold = 2.0)
        val decision = evaluate(
            gate,
            millis(2026, 11, 11, 9, 0),
            observed = null,
            lastObserved = 10.0
        )
        assertEquals(
            WorkflowScheduleGateDecision.Block(WorkflowScheduleGateReason.NO_OBSERVATION),
            decision
        )
    }

    @Test
    fun `a non-finite observation is rejected instead of producing a false comparison`() {
        val gate = WorkflowScheduleGate(deltaThreshold = 2.0)
        assertEquals(
            WorkflowScheduleGateDecision.Block(WorkflowScheduleGateReason.INVALID_OBSERVATION),
            evaluate(gate, millis(2026, 11, 11, 9, 0), Double.NaN, lastObserved = 10.0)
        )
        assertEquals(
            WorkflowScheduleGateDecision.Block(WorkflowScheduleGateReason.INVALID_OBSERVATION),
            evaluate(
                gate,
                millis(2026, 11, 11, 9, 0),
                observed = Double.POSITIVE_INFINITY,
                lastFired = millis(2026, 11, 10, 9, 0),
                lastObserved = 10.0
            )
        )
    }

    @Test
    fun `at most once per day blocks the same local date and allows the next one`() {
        val gate = WorkflowScheduleGate(atMostOncePerDay = true)
        val fired = millis(2026, 11, 11, 9, 0)

        // 同一自然日的另一个时段：拦下。
        assertEquals(
            WorkflowScheduleGateDecision.Block(WorkflowScheduleGateReason.ALREADY_FIRED_TODAY),
            evaluate(gate, millis(2026, 11, 11, 21, 0), observed = 1.0, lastFired = fired)
        )

        // 跨过午夜后属于新的一天：放行。
        assertEquals(
            WorkflowScheduleGateDecision.Allow(),
            evaluate(gate, millis(2026, 11, 12, 0, 5), observed = 1.0, lastFired = fired)
        )
    }

    @Test
    fun `both gates must pass for a fire to be allowed`() {
        val gate = WorkflowScheduleGate(deltaThreshold = 2.0, atMostOncePerDay = true)
        val fired = millis(2026, 11, 11, 9, 0)

        // 阈值满足但当天已触发：仍然拦下，顺序上"每天最多一次"先判。
        assertEquals(
            WorkflowScheduleGateDecision.Block(WorkflowScheduleGateReason.ALREADY_FIRED_TODAY),
            evaluate(gate, millis(2026, 11, 11, 12, 0), observed = 99.0, lastFired = fired, lastObserved = 10.0)
        )

        // 次日且变化量达标：放行。
        assertEquals(
            WorkflowScheduleGateDecision.Allow(),
            evaluate(gate, millis(2026, 11, 12, 9, 0), observed = 12.5, lastFired = fired, lastObserved = 10.0)
        )

        // 次日但变化量不足：拦下。
        assertEquals(
            WorkflowScheduleGateDecision.Block(WorkflowScheduleGateReason.BELOW_THRESHOLD),
            evaluate(gate, millis(2026, 11, 12, 9, 0), observed = 11.0, lastFired = fired, lastObserved = 10.0)
        )
    }

    @Test
    fun `the gate configuration refuses thresholds it could never explain`() {
        assertTrue(runCatching { WorkflowScheduleGate(deltaThreshold = 0.0) }.isFailure)
        assertTrue(runCatching { WorkflowScheduleGate(deltaThreshold = -1.0) }.isFailure)
        assertTrue(runCatching { WorkflowScheduleGate(deltaThreshold = Double.NaN) }.isFailure)
        assertTrue(
            runCatching { WorkflowScheduleGate(deltaThreshold = Double.POSITIVE_INFINITY) }.isFailure
        )
    }

    @Test
    fun `threshold text parsing separates disabled from malformed input`() {
        assertEquals(WorkflowScheduleGateThresholdParse.Disabled, WorkflowScheduleGateParser.parseThreshold(""))
        assertEquals(WorkflowScheduleGateThresholdParse.Disabled, WorkflowScheduleGateParser.parseThreshold("   "))
        assertEquals(WorkflowScheduleGateThresholdParse.Disabled, WorkflowScheduleGateParser.parseThreshold(null))
        assertEquals(
            WorkflowScheduleGateThresholdParse.Accepted(2.5),
            WorkflowScheduleGateParser.parseThreshold("2.5")
        )
        assertEquals(
            WorkflowScheduleGateThresholdParse.Accepted(3.0),
            WorkflowScheduleGateParser.parseThreshold(" 3 ")
        )

        val invalid = listOf("0", "0.0", "-1", "abc", "2,5", "NaN", "Infinity", "1e400")
        invalid.forEach { text ->
            val parsed = WorkflowScheduleGateParser.parseThreshold(text)
            assertTrue(
                "expected '$text' to be rejected, got $parsed",
                parsed is WorkflowScheduleGateThresholdParse.Invalid
            )
        }
    }

    @Test
    fun `a schedule without its own zone uses the caller fallback for its calendar day`() {
        val interval = com.muyuchat.core.agent.runtime.workflow.WorkflowSchedule.Interval(60)
        assertEquals(
            ZoneId.of("UTC"),
            WorkflowScheduleGateEvaluator.zoneOf(interval, ZoneId.of("UTC"))
        )
        val daily = com.muyuchat.core.agent.runtime.workflow.WorkflowSchedule.Daily(
            java.time.LocalTime.of(8, 0),
            zone
        )
        assertEquals(zone, WorkflowScheduleGateEvaluator.zoneOf(daily, ZoneId.of("UTC")))
    }
}
