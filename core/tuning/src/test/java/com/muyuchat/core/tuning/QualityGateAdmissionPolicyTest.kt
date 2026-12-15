package com.muyuchat.core.tuning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 门禁准入的契约：未运行保持中性、失败必须阻断、阈值取自 30 题基线口径。
 */
class QualityGateAdmissionPolicyTest {
    private fun gate(qualityGate: QualityGateEvidence) = CandidateHardGate(
        correctnessPassed = true,
        crashCount = 0,
        anrCount = 0,
        nativeFatalSignalCount = 0,
        lowMemoryTriggered = false,
        outputVisible = true,
        templateValid = true,
        safetyPassed = true,
        signaturesMatch = true,
        qualityGate = qualityGate
    )

    @Test
    fun notRunStaysNeutralForOrdinaryCandidates() {
        val evidence = QualityGateEvidence.notRun()
        assertTrue(gate(evidence).passed)
        assertTrue(QualityGateAdmissionPolicy().admit(evidence).admitted)
    }

    @Test
    fun autoCommitRequiresEvidence() {
        val admission = QualityGateAdmissionPolicy(requireEvidence = true)
            .admit(QualityGateEvidence.notRun())
        assertFalse(admission.admitted)
        assertEquals("QUALITY_GATE_NOT_RUN", admission.code)
    }

    @Test
    fun passingEvidenceAdmitsCandidate() {
        val evidence = QualityGateEvidence(
            state = QualityGateState.PASSED,
            score = 28.5,
            judged = 30,
            failCount = 1,
            failedKeys = listOf("A5")
        )
        assertTrue(gate(evidence).passed)
        assertTrue(QualityGateAdmissionPolicy(requireEvidence = true).admit(evidence).admitted)
    }

    @Test
    fun failedEvidenceBlocksTheCandidateAndNamesTheCases() {
        val evidence = QualityGateEvidence(
            state = QualityGateState.FAILED,
            score = 21.0,
            judged = 30,
            failCount = 9,
            failedKeys = listOf("B7", "B10", "C12")
        )
        assertFalse(gate(evidence).passed)
        val admission = QualityGateAdmissionPolicy().admit(evidence)
        assertFalse(admission.admitted)
        assertEquals("QUALITY_GATE_FAILED", admission.code)
        assertTrue(admission.detail.contains("B7"))
    }

    @Test
    fun scoreBelowFloorOrTooManyFailsIsRejectedEvenWhenMarkedPassed() {
        val lowScore = QualityGateEvidence(
            state = QualityGateState.PASSED, score = 24.5, judged = 30, failCount = 5
        )
        assertFalse(QualityGateAdmissionPolicy().admit(lowScore).admitted)

        val tooManyFails = lowScore.copy(score = 30.0)
        assertFalse(QualityGateAdmissionPolicy().admit(tooManyFails).admitted)

        val ok = lowScore.copy(score = 26.0, failCount = 4)
        assertTrue(QualityGateAdmissionPolicy().admit(ok).admitted)
    }

    @Test
    fun emptyEvidenceDoesNotAccidentallyTripTheScoreFloor() {
        val blank = QualityGateEvidence(state = QualityGateState.PASSED, judged = 0)
        val admission = QualityGateAdmissionPolicy().admit(blank)
        assertTrue(admission.admitted)
        assertNull(admission.code)
    }
}
