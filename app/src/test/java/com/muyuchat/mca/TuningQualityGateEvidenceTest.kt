package com.muyuchat.mca

import com.muyuchat.core.benchmark.QualityGateCaseResult
import com.muyuchat.core.benchmark.QualityGateReport
import com.muyuchat.core.benchmark.QualityGateVerdict
import com.muyuchat.core.tuning.QualityGateAdmissionPolicy
import com.muyuchat.core.tuning.QualityGateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 门禁报告到准入证据的映射：得分口径、失败题号、中断语义和硬闸结论都不许在接线时被放宽。
 */
class TuningQualityGateEvidenceTest {

    private fun report(
        pass: Int,
        partial: Int,
        failKeys: List<String>,
        aborted: String? = null
    ): QualityGateReport = QualityGateReport(
        cases = buildList {
            repeat(pass) { index -> add(QualityGateCaseResult("P$index", QualityGateVerdict.PASS)) }
            repeat(partial) { index -> add(QualityGateCaseResult("Q$index", QualityGateVerdict.PARTIAL)) }
            failKeys.forEach { key -> add(QualityGateCaseResult(key, QualityGateVerdict.FAIL)) }
        },
        abortedReason = aborted
    )

    @Test
    fun baselineReportBecomesPassingEvidence() {
        val evidence = report(pass = 28, partial = 1, failKeys = listOf("A5")).toAdmissionEvidence()

        assertEquals(QualityGateState.PASSED, evidence.state)
        assertEquals(28.5, evidence.score, 1e-9)
        assertEquals(30, evidence.judged)
        assertEquals(1, evidence.failCount)
        assertEquals(listOf("A5"), evidence.failedKeys)
        assertNull(evidence.reason)
        assertTrue(QualityGateAdmissionPolicy(requireEvidence = true).admit(evidence).admitted)
    }

    @Test
    fun lowScoreReportBecomesFailedEvidenceWithTheOffendingKeys() {
        val failedKeys = listOf("A1", "B7", "B10", "C12", "D13", "E21", "F26")
        val evidence = report(pass = 23, partial = 0, failKeys = failedKeys).toAdmissionEvidence()
        val outcome = TuningQualityGateOutcome(
            evidence = evidence,
            admission = QualityGateAdmissionPolicy(requireEvidence = true).admit(evidence)
        )

        assertEquals(QualityGateState.FAILED, evidence.state)
        assertEquals(failedKeys, evidence.failedKeys)
        assertFalse(outcome.admission.admitted)
        assertEquals("QUALITY_GATE_FAILED", outcome.admission.code)
        val message = outcome.failureMessage ?: error("失败候选必须带出门禁码")
        assertTrue(message.startsWith("QUALITY_GATE_FAILED"))
        assertTrue(message.contains("B7"))
    }

    @Test
    fun abortedReportIsAFailureNotASilentPass() {
        val evidence = report(pass = 0, partial = 0, failKeys = listOf("A1"), aborted = "model_not_loaded")
            .toAdmissionEvidence()

        assertEquals(QualityGateState.FAILED, evidence.state)
        assertTrue(evidence.blocksAdmission)
        assertTrue(evidence.reason.orEmpty().contains("门禁中断"))
        val admission = QualityGateAdmissionPolicy(requireEvidence = true).admit(evidence)
        assertFalse(admission.admitted)
        assertEquals("QUALITY_GATE_FAILED", admission.code)
    }

    @Test
    fun admittedEvidenceProducesNoFailureMessage() {
        val evidence = report(pass = 30, partial = 0, failKeys = emptyList()).toAdmissionEvidence()
        val outcome = TuningQualityGateOutcome(
            evidence = evidence,
            admission = QualityGateAdmissionPolicy(requireEvidence = true).admit(evidence)
        )

        assertNull(outcome.failureMessage)
        assertTrue(outcome.admission.admitted)
    }
}
