package com.muyuchat.mca.agent.projection

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class AgentClockQueryTest {
    @Test fun plainQueriesOnlyAndMidnightUsesDeviceZone() {
        val answer = AgentClockQuery.answer("现在几点了？距离明天还有多久？",
            Instant.parse("2026-03-08T05:00:00Z"), ZoneId.of("America/New_York"))!!
        assertTrue(answer.contains("00:00:00"))
        assertTrue(answer.contains("23 小时 0 分 0 秒"))
        assertFalse(AgentClockQuery.matches("现在几点了？帮我定个闹钟"))
        assertFalse(AgentClockQuery.matches("东京现在几点"))
    }
}
