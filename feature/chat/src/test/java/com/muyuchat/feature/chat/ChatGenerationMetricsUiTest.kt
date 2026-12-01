package com.muyuchat.feature.chat

import com.muyuchat.core.engine.ChatGenerationMetrics
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import org.junit.Assert.*
import org.junit.Test

/**
 * Pins the machine-readable metrics fields a completed reply exposes.
 *
 * The rendered words are resources now (`strings_chat_chat_generation_metrics_ui.xml` under
 * `values` and `values-en`), resolved at the Compose edge by `GenerationMetricsRow`, so the
 * assertions below are on the structured signal — direction, numbers, estimate flags, unit
 * breakdown — instead of on one locale's copy. That is what makes them stable under an English
 * interface, and it pins more than the old sentence assertions did.
 */
class ChatGenerationMetricsUiTest {
    @Test fun displaysAllFourValuesUnderTheReply() {
        val message = ChatMessage(Role.ASSISTANT, "reply",
            generationMetrics = ChatGenerationMetrics(1245, 86, 12.4, 8000))
        val fields = requireNotNull(message.generationMetricsFields())
        assertEquals(
            listOf(
                GenerationMetricField.Tokens(GenerationTokenDirection.PROMPT, 1245, false),
                GenerationMetricField.Tokens(GenerationTokenDirection.COMPLETION, 86, false),
                GenerationMetricField.Speed(12.4, false),
                GenerationMetricField.Elapsed(GenerationElapsed.Seconds(8), false)
            ),
            fields
        )
    }

    @Test fun distinguishesMissingValuesAndEstimates() {
        val message = ChatMessage(Role.ASSISTANT, "reply",
            generationMetrics = ChatGenerationMetrics(120, 30, 2.0, 15_000, true, true))
        val fields = requireNotNull(message.generationMetricsFields())
        assertEquals(GenerationMetricField.Tokens(GenerationTokenDirection.PROMPT, 120, true), fields[0])
        assertEquals(GenerationMetricField.Tokens(GenerationTokenDirection.COMPLETION, 30, true), fields[1])
        assertEquals(GenerationMetricField.Speed(2.0, true), fields[2])
        assertEquals(GenerationMetricField.Elapsed(GenerationElapsed.Seconds(15), true), fields[3])

        val missing = message.copy(generationMetrics = ChatGenerationMetrics(null, null, null, 2000))
        assertEquals(
            listOf(
                GenerationMetricField.Tokens(GenerationTokenDirection.PROMPT, null, false),
                GenerationMetricField.Tokens(GenerationTokenDirection.COMPLETION, null, false),
                GenerationMetricField.Speed(null, false),
                GenerationMetricField.Elapsed(GenerationElapsed.Seconds(2), false)
            ),
            requireNotNull(missing.generationMetricsFields())
        )
    }

    @Test fun unusableRateIsReportedAsMissing() {
        // A backend that reports no rate (NaN) or a negative one must not reach the row as a number.
        val nanRate = ChatMessage(Role.ASSISTANT, "reply",
            generationMetrics = ChatGenerationMetrics(1, 2, Double.NaN, 4))
        assertEquals(
            GenerationMetricField.Speed(null, false),
            requireNotNull(nanRate.generationMetricsFields())[2]
        )
        val negativeRate = nanRate.copy(generationMetrics = ChatGenerationMetrics(1, 2, -3.0, 4))
        assertEquals(
            GenerationMetricField.Speed(null, false),
            requireNotNull(negativeRate.generationMetricsFields())[2]
        )
    }

    @Test fun oldMessagesAndUserMessagesHaveNoStatistics() {
        assertNull(ChatMessage(Role.ASSISTANT, "old reply").generationMetricsFields())
        assertNull(ChatMessage(Role.USER, "question", generationMetrics = ChatGenerationMetrics(1, 2, 3.0, 4))
            .generationMetricsFields())
    }

    @Test fun elapsedTimeSupportsSecondsMinutesAndHours() {
        assertEquals(GenerationElapsed.Seconds(0), generationElapsedOf(0))
        assertEquals(GenerationElapsed.SubSecond, generationElapsedOf(750))
        assertEquals(GenerationElapsed.Seconds(59), generationElapsedOf(59_999))
        assertEquals(GenerationElapsed.MinutesSeconds(1, 0), generationElapsedOf(60_000))
        assertEquals(GenerationElapsed.MinutesSeconds(1, 12), generationElapsedOf(72_000))
        assertEquals(GenerationElapsed.HoursMinutesSeconds(1, 3, 8), generationElapsedOf(3_788_000))
        assertEquals(GenerationElapsed.HoursMinutesSeconds(25, 0, 0), generationElapsedOf(90_000_000))
        // Negative clock values clamp to zero instead of rendering a negative duration.
        assertEquals(GenerationElapsed.Seconds(0), generationElapsedOf(-5))
    }
}
