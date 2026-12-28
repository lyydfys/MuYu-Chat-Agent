package com.muyuchat.mca.agent.projection

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentClockQueryTest {

    @Test
    fun plainQueriesOnlyAndMidnightUsesDeviceZoneDstSpringForward() {
        val answer = AgentClockQuery.answer(
            "现在几点了？距离明天还有多久？",
            Instant.parse("2026-03-08T05:00:00Z"),
            ZoneId.of("America/New_York")
        )!!
        assertTrue(answer.contains("00:00:00"))
        assertTrue(answer.contains("America/New_York"))
        assertTrue(answer.contains("23 小时 0 分 0 秒"))
        assertFalse(AgentClockQuery.matches("现在几点了？帮我定个闹钟"))
        assertFalse(AgentClockQuery.matches("东京现在几点"))
    }

    @Test
    fun dstFallBackComputesTwentyFiveHoursToMidnight() {
        val answer = AgentClockQuery.answer(
            "现在几点？距离明天零点还有多久？",
            Instant.parse("2026-11-01T04:00:00Z"),
            ZoneId.of("America/New_York")
        )!!
        assertTrue(answer.contains("00:00:00"))
        assertTrue(answer.contains("25 小时 0 分 0 秒"))
    }

    @Test
    fun crossDayAndYearEndCountdownIsExact() {
        val answer = AgentClockQuery.answer(
            "现在几点距离明天零点还有多久",
            Instant.parse("2026-12-31T15:59:30Z"),
            ZoneId.of("Asia/Shanghai")
        )!!
        assertTrue(answer.contains("23:59:30"))
        assertTrue(answer.contains("Asia/Shanghai"))
        assertTrue(answer.contains("0 小时 0 分 30 秒"))
    }

    @Test
    fun handlesWhitespacePunctuationPolitePrefixAndDateQueries() {
        val now = Instant.parse("2026-03-08T12:05:09Z")
        val zone = ZoneId.of("UTC")

        val spaced = AgentClockQuery.answer("  请问  现在  几点 了 ？ ", now, zone)!!
        assertTrue(spaced.contains("12:05:09"))
        assertTrue(spaced.contains("UTC"))

        val dateOnly = AgentClockQuery.answer("今天几号星期几？", now, zone)!!
        assertTrue(dateOnly.contains("2026-03-08"))
        assertTrue(dateOnly.contains("周日"))
        assertTrue(dateOnly.contains("UTC"))

        val combined = AgentClockQuery.answer("现在几点？今天几号？", now, zone)!!
        assertTrue(combined.contains("12:05:09"))
        assertTrue(combined.contains("2026-03-08"))
    }

    @Test
    fun handlesEnglishQueriesAndCurlyApostrophes() {
        val now = Instant.parse("2026-03-08T05:00:00Z")
        val zone = ZoneId.of("America/New_York")

        val enTime = AgentClockQuery.answer("  What\u2019s the local time?  ", now, zone)!!
        assertTrue(enTime.contains("00:00:00"))
        assertTrue(enTime.contains("America/New_York"))

        val enCountdown = AgentClockQuery.answer(
            "What time is it? How long until midnight?",
            now,
            zone
        )!!
        assertTrue(enCountdown.contains("00:00:00"))
        assertTrue(enCountdown.contains("23 hours 0 minutes 0 seconds"))

        val enAndCountdown = AgentClockQuery.answer(
            "what time is it and how long until tomorrow",
            now,
            zone
        )!!
        assertTrue(enAndCountdown.contains("00:00:00"))
        assertTrue(enAndCountdown.contains("23 hours 0 minutes 0 seconds"))

        val enAndDate = AgentClockQuery.answer(
            "Please what time is it and what date is it",
            now,
            zone
        )!!
        assertTrue(enAndDate.contains("00:00:00"))
        assertTrue(enAndDate.contains("2026-03-08"))

        assertFalse(AgentClockQuery.matches("what time is it and what time is it"))

        val enDate = AgentClockQuery.answer("What is today's date?", now, zone)!!
        assertTrue(enDate.contains("2026-03-08"))
        assertTrue(enDate.contains("Sunday"))
    }

    @Test
    fun rejectsForeignTimezonesCompoundsHistoryFilesBlankAndLongText() {
        val now = Instant.parse("2026-03-08T12:00:00Z")
        val zone = ZoneId.of("UTC")
        val negatives = listOf(
            "",
            "   \t\n  ",
            "？。",
            "东京现在几点",
            "纽约时间是多少",
            "what time is it in Tokyo?",
            "UTC time",
            "现在几点，明早提醒我",
            "现在几点了？帮我定个闹钟",
            "按刚才的时间继续",
            "文件里写的现在几点",
            "图片上的时间",
            "明天几点",
            "what time is it and remind me tomorrow",
            "what time is it, set an alarm",
            "according to the file what time is it",
            "现在几点？现在几点？",
            "现在几点".repeat(25)
        )
        for (query in negatives) {
            assertFalse("Expected false for '$query'", AgentClockQuery.matches(query))
            assertNull("Expected null answer for '$query'", AgentClockQuery.answer(query, now, zone))
        }
        assertNotNull(AgentClockQuery.answer("本地时间是多少", now, zone))
        assertEquals(false, AgentClockQuery.matches("继续"))
        assertEquals(false, AgentClockQuery.matches("不要发"))
    }
}
