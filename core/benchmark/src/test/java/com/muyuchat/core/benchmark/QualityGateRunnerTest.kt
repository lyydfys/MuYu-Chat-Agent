package com.muyuchat.core.benchmark

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatRequest
import com.muyuchat.core.engine.GenerateEvent
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.Role
import com.muyuchat.core.engine.RuntimeStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityGateRunnerTest {
    private val stats = RuntimeStats(promptTokens = 420, completionTokens = 3, ttftMs = 900, prefillMs = 800)

    private class Recorder(private val stats: RuntimeStats, private val answers: Map<String, String>) {
        val requests = mutableListOf<ChatRequest>()
        var failWith: String? = null

        fun stream(request: ChatRequest): Flow<GenerateEvent> {
            requests += request
            failWith?.let { return flowOf(GenerateEvent.Error(it, stats)) }
            val prompt = request.messages.lastOrNull { it.role == Role.USER }?.content.orEmpty()
            val answer = answers[prompt] ?: "x"
            return flowOf(
                GenerateEvent.Chunk(answer, stats),
                GenerateEvent.Done(stats)
            )
        }
    }

    private fun run(
        cases: List<QualityGateCase>,
        answers: Map<String, String>,
        params: GenerationParams = GenerationParams(nPredict = 4096, systemPrompt = "sys")
    ): Pair<QualityGateReport, Recorder> {
        val recorder = Recorder(stats, answers)
        val runner = QualityGateRunner(recorder::stream, cases = cases)
        return runBlocking { runner.run(params) } to recorder
    }

    @Test
    fun everyStandaloneCaseStartsFromSystemPromptPlusItsOwnQuestion() {
        val cases = listOf(
            QualityGateCase("A1", "q1"),
            QualityGateCase("A2", "q2")
        )
        val (report, recorder) = run(cases, mapOf("q1" to "1680"))
        assertEquals(2, report.cases.size)
        assertEquals(listOf(Role.SYSTEM, Role.USER), recorder.requests[0].messages.map { it.role })
        assertEquals("q1", recorder.requests[0].messages.last().content)
        // 第二题独立：不应带上第一题的回答
        assertEquals(2, recorder.requests[1].messages.size)
        assertEquals(QualityGateVerdict.PASS, report.cases[0].verdict)
    }

    @Test
    fun chainedCasesCarryThePreviousAnswerForward() {
        val cases = listOf(
            QualityGateCase("E21", "remember ORION and 4200"),
            QualityGateCase("E22", "codename?", startsSession = false)
        )
        val (report, recorder) = run(
            cases,
            mapOf("remember ORION and 4200" to "OK", "codename?" to "ORION")
        )
        val second = recorder.requests[1].messages
        assertEquals(
            listOf(Role.SYSTEM, Role.USER, Role.ASSISTANT, Role.USER),
            second.map { it.role }
        )
        assertEquals("OK", second[2].content)
        assertEquals(QualityGateVerdict.PASS, report.cases[1].verdict)
    }

    @Test
    fun answerBudgetIsCappedWithoutTouchingSampling() {
        val cases = listOf(QualityGateCase("A1", "q1"))
        val (_, recorder) = run(
            cases,
            mapOf("q1" to "1680"),
            GenerationParams(nPredict = 4096, temperature = 0.6f, systemPrompt = "sys")
        )
        assertEquals(QualityGateSuite.MAX_ANSWER_TOKENS, recorder.requests[0].params.nPredict)
        assertEquals(0.6f, recorder.requests[0].params.temperature)
    }

    @Test
    fun firstTurnFailureAbortsInsteadOfRepeatingThirtyFailures() {
        val cases = QualityGateSuite.cases.take(5)
        val recorder = Recorder(stats, emptyMap()).apply { failWith = "model not loaded" }
        val runner = QualityGateRunner(recorder::stream, cases = cases)
        val report = runBlocking { runner.run(GenerationParams()) }
        assertNotNull(report.abortedReason)
        assertEquals(1, report.cases.size)
        assertEquals(QualityGateVerdict.FAIL, report.cases[0].verdict)
        assertEquals(1, recorder.requests.size)
    }

    @Test
    fun summaryLineReportsVerdictCountsAndScore() {
        val cases = listOf(QualityGateCase("A1", "q1"), QualityGateCase("B6", "q2"))
        val (report, _) = run(cases, mapOf("q1" to "1680", "q2" to "Lyon"))
        assertEquals(1, report.passCount)
        assertEquals(1, report.failCount)
        assertEquals(1.0, report.score, 1e-9)
        assertTrue(report.summaryLine().contains("PASS 1"))
        assertNull(report.abortedReason)
    }
}
