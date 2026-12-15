package com.muyuchat.core.tuning

/**
 * 30 题质量门禁的准入证据与阈值。
 *
 * 设计原则：
 * - 门禁**未运行**不等于通过，也不等于失败；它在通用硬闸里保持中性（不能因为老流程没跑过门禁就
 *   阻断手动加载/历史 profile），是否强制要求证据交给 [QualityGateAdmissionPolicy.requireEvidence]，
 *   由调参作业的自动提交路径显式打开。
 * - 门禁**失败**一律阻断候选：得分低于 [QualityGateAdmissionPolicy.minScore] 或失败题数超过
 *   [QualityGateAdmissionPolicy.maxFails]，都会让候选不可入选，并带出失败的题号。
 */
enum class QualityGateState { NOT_RUN, PASSED, FAILED }

data class QualityGateEvidence(
    val state: QualityGateState = QualityGateState.NOT_RUN,
    val score: Double = 0.0,
    val judged: Int = 0,
    val failCount: Int = 0,
    val failedKeys: List<String> = emptyList(),
    val reason: String? = null
) {
    /** 只用于硬闸聚合：失败必须阻断，未运行保持中性。 */
    val blocksAdmission: Boolean get() = state == QualityGateState.FAILED

    companion object {
        fun notRun(reason: String? = null) = QualityGateEvidence(
            state = QualityGateState.NOT_RUN,
            reason = reason
        )
    }
}

data class QualityGateAdmission(
    val admitted: Boolean,
    val code: String? = null,
    val detail: String = ""
)

/**
 * @param minScore 30 题基线口径：PASS=1、PARTIAL=0.5。默认 26.0 对应历史上「26/30」的可接受水位。
 * @param maxFails 允许的 FAIL 题数上限；基线里 A5/F26 这类已知缺口不应把候选直接判死。
 * @param requireEvidence 调参自动提交时必须为 true：没有门禁证据就不许落库。
 */
data class QualityGateAdmissionPolicy(
    val minScore: Double = 26.0,
    val maxFails: Int = 4,
    val requireEvidence: Boolean = false
) {
    fun admit(evidence: QualityGateEvidence): QualityGateAdmission = when {
        evidence.state == QualityGateState.NOT_RUN && requireEvidence ->
            QualityGateAdmission(false, "QUALITY_GATE_NOT_RUN", "候选没有 30 题质量门禁证据")

        evidence.state == QualityGateState.FAILED || evidence.failCount > maxFails ||
            (evidence.judged > 0 && evidence.score < minScore) -> {
            val failures = evidence.failedKeys.joinToString(",").ifBlank { "unknown" }
            QualityGateAdmission(
                admitted = false,
                code = "QUALITY_GATE_FAILED",
                detail = "质量门禁未达标：得分 ${"%.1f".format(evidence.score)}/${evidence.judged}" +
                    "，失败 $failures"
            )
        }

        else -> QualityGateAdmission(true)
    }
}
