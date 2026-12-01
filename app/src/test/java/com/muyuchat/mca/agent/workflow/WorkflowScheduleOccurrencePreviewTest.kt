package com.muyuchat.mca.agent.workflow

import com.muyuchat.core.agent.runtime.workflow.WorkflowSchedule
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「下次三次触发时间」纯函数测试。
 *
 * 为什么必须测跨天与多时刻：预览是给用户看的时间承诺，一旦跨天/跨周/多时段算错，
 * 用户会按错误的预期等待任务；这里同时覆盖区间型（对齐整点桶）、每天型、每周型，
 * 以及"每天最多一次"门控对同一天后续时段的折叠。
 */
class WorkflowScheduleOccurrencePreviewTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun millis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    @Test
    fun `an interval plan previews three consecutive aligned slots across a day boundary`() {
        val schedule = WorkflowSchedule.Interval(60)
        // 2026-11-11 23:30 起：三次落在 23:00 之后，必然跨过午夜。
        val after = millis(2026, 11, 11, 23, 30)
        val preview = WorkflowScheduleOccurrencePreview.nextThree(schedule, after, zone)
        assertEquals(3, preview.size)
        assertEquals(millis(2026, 11, 12, 0, 0), preview[0])
        assertEquals(millis(2026, 11, 12, 1, 0), preview[1])
        assertEquals(millis(2026, 11, 12, 2, 0), preview[2])
        preview.forEach { assertTrue(it > after) }
    }

    @Test
    fun `a daily plan previews the same wall clock time on three different days`() {
        val schedule = WorkflowSchedule.Daily(LocalTime.of(8, 0), zone)
        val after = millis(2026, 11, 11, 9, 0)
        val preview = WorkflowScheduleOccurrencePreview.nextThree(schedule, after, zone)
        assertEquals(
            listOf(
                millis(2026, 11, 12, 8, 0),
                millis(2026, 11, 13, 8, 0),
                millis(2026, 11, 14, 8, 0)
            ),
            preview
        )
    }

    @Test
    fun `a weekly plan previews multiple daily times across the week boundary`() {
        // 周一与周五各一个时刻：三次预览必须跨过周末回到下一周。
        val schedule = WorkflowSchedule.Weekly(
            days = setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY),
            time = LocalTime.of(9, 0),
            zone = zone
        )
        val after = millis(2026, 11, 11, 12, 0) // 周三
        val preview = WorkflowScheduleOccurrencePreview.nextThree(schedule, after, zone)
        assertEquals(
            listOf(
                millis(2026, 11, 13, 9, 0), // 周五
                millis(2026, 11, 16, 9, 0), // 下周一
                millis(2026, 11, 20, 9, 0) // 下周五
            ),
            preview
        )
    }

    @Test
    fun `at most once per day collapses an interval plan to one slot per day`() {
        val schedule = WorkflowSchedule.Interval(60)
        val gate = WorkflowScheduleGate(atMostOncePerDay = true)
        val after = millis(2026, 11, 11, 0, 30)
        val preview = WorkflowScheduleOccurrencePreview.nextThree(
            schedule = schedule,
            afterMillis = after,
            zone = zone,
            gate = gate
        )
        assertEquals(3, preview.size)
        // 每天只取第一个候选，其余时段被门控折叠掉；起始日从 00:30 起算，故当天首个候选是 01:00，
        // 后续整日从 00:00 的整点桶开始。
        assertEquals(millis(2026, 11, 11, 1, 0), preview[0])
        assertEquals(millis(2026, 11, 12, 0, 0), preview[1])
        assertEquals(millis(2026, 11, 13, 0, 0), preview[2])
        val dates = preview.map { WorkflowScheduleGateEvaluator.localDate(it, zone) }
        assertEquals(dates.toSet().size, dates.size)
    }

    @Test
    fun `a plan that already fired today starts previewing from the next day`() {
        val schedule = WorkflowSchedule.Interval(60)
        val gate = WorkflowScheduleGate(atMostOncePerDay = true)
        val fired = millis(2026, 11, 11, 9, 0)
        val preview = WorkflowScheduleOccurrencePreview.nextThree(
            schedule = schedule,
            afterMillis = millis(2026, 11, 11, 10, 0),
            zone = zone,
            gate = gate,
            lastFiredMillis = fired
        )
        assertEquals(millis(2026, 11, 12, 0, 0), preview.first())
        assertEquals(3, preview.size)
    }

    @Test
    fun `the preview is empty rather than fabricated when the schedule cannot be resolved`() {
        // 只有一个不存在的本地时间点（清空星期集合）时构造会失败，这里改用永远走不到的时刻验证
        // 边界：afterMillis 已超过 370 天回溯窗口里的最后一个可解析日期时返回空列表。
        val schedule = WorkflowSchedule.Daily(LocalTime.of(8, 0), zone)
        val preview = WorkflowScheduleOccurrencePreview.nextThree(schedule, Long.MAX_VALUE, zone)
        assertTrue(preview.isEmpty())
    }

    @Test
    fun `the preview never returns more than three entries`() {
        val schedule = WorkflowSchedule.Interval(15)
        val preview = WorkflowScheduleOccurrencePreview.nextThree(
            schedule,
            millis(2026, 11, 11, 8, 0),
            zone
        )
        assertEquals(WorkflowScheduleOccurrencePreview.COUNT, preview.size)
    }
}
