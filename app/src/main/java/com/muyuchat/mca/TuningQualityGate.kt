package com.muyuchat.mca

import com.muyuchat.core.benchmark.QualityGateHistoryLogger
import com.muyuchat.core.benchmark.QualityGateReport
import com.muyuchat.core.benchmark.QualityGateRunner
import com.muyuchat.core.benchmark.QualityGateVerdict
import com.muyuchat.core.engine.EngineLifecycleLease
import com.muyuchat.core.engine.LoadAuthorization
import com.muyuchat.core.engine.LocalChatExecutionContext
import com.muyuchat.core.engine.ModelExecutionProfile
import com.muyuchat.core.engine.PendingProfileDisposition
import com.muyuchat.core.tuning.QualityGateAdmission
import com.muyuchat.core.tuning.QualityGateAdmissionPolicy
import com.muyuchat.core.tuning.QualityGateEvidence
import com.muyuchat.core.tuning.QualityGateState
import java.util.UUID
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 把 30 题质量门禁接进调参硬闸。
 *
 * 跑批只发生在「阶段候选已胜出、即将自动落库」这一处：一次门禁约十余分钟，逐候选跑会把调参拖到
 * 不可用的时长。其余路径——手动加载、历史 profile、autoApply=false 的暂存候选——不跑门禁，
 * 保持 [QualityGateState.NOT_RUN] 的中性语义，不会被这道闸误伤。
 */
internal const val QUALITY_GATE_TIMEOUT_MILLIS: Long = 90 * 60_000L

internal data class TuningQualityGateOutcome(
    val evidence: QualityGateEvidence,
    val admission: QualityGateAdmission
) {
    /** 非空表示候选不得自动落库；文本带门禁码与失败题号。 */
    val failureMessage: String?
        get() = if (admission.admitted) null else buildString {
            append(admission.code ?: "QUALITY_GATE_FAILED")
            append("：")
            append(evidence.reason ?: admission.detail)
            if (evidence.reason != null && admission.detail.isNotBlank()) {
                append("；")
                append(admission.detail)
            }
        }
}

/**
 * 门禁报告 → 准入证据。阈值只来自 [policy]，不在这里另写一套数字；中断（例如第一题就报错）
 * 一律记为 FAILED，绝不当成通过。`state` 只表达结论，得分与失败题号原样保留供复核。
 */
internal fun QualityGateReport.toAdmissionEvidence(
    policy: QualityGateAdmissionPolicy = QualityGateAdmissionPolicy()
): QualityGateEvidence {
    val evidence = QualityGateEvidence(
        state = QualityGateState.PASSED,
        score = score,
        judged = cases.size,
        failCount = failCount,
        failedKeys = cases.filter { it.verdict == QualityGateVerdict.FAIL }.map { it.key }
    )
    val admitted = abortedReason == null && policy.admit(evidence).admitted
    return evidence.copy(
        state = if (admitted) QualityGateState.PASSED else QualityGateState.FAILED,
        reason = abortedReason?.let { "门禁中断：$it" }
    )
}

/**
 * 在 pending 候选 profile 生效期间跑一次 30 题门禁，并给出准入结论。
 *
 * 调用方必须持有排他 lifecycle lease，且已通过 [PendingProfileDisposition.DEFER_TO_LEASE_HOLDER]
 * 把候选 profile 暂存到引擎上；门禁的每一题都复用同一份 authorization，因此测量的是候选参数，
 * 而不是提交前的旧 profile。
 *
 * 整体有 [QUALITY_GATE_TIMEOUT_MILLIS] 上限：超时记为 FAILED 而不是无限占用 lease；
 * 用户取消则抛错交由调参主流程按取消处理。
 */
internal suspend fun TuningOwner.runCandidateQualityGate(
    jobId: String,
    profile: ModelExecutionProfile,
    authorization: LoadAuthorization,
    lifecycleLease: EngineLifecycleLease,
    policy: QualityGateAdmissionPolicy = QualityGateAdmissionPolicy(requireEvidence = true)
): TuningQualityGateOutcome {
    awaitTuningBoundary(jobId)
    store.update {
        it.copy(
            tuningPhase = "质量门禁",
            statusMessage = "候选已定选，正在跑 30 题质量门禁（通过后才允许自动落库）…"
        )
    }
    // pending profile 尚未提交，engine.activeExecutionProfile() 仍是旧 profile；这里直接用候选
    // 的 resolved 值合并采样参数，确保门禁测到的是候选参数。
    val params = mergedExecutionProfile(store.current.params, profile)
    val runner = QualityGateRunner(
        streamChat = { request ->
            engine.streamChat(
                request,
                LocalChatExecutionContext(
                    requestId = "tuning-quality-gate-${UUID.randomUUID()}",
                    loadAuthorization = authorization,
                    pendingProfileDisposition = PendingProfileDisposition.DEFER_TO_LEASE_HOLDER,
                    lifecycleLease = lifecycleLease
                )
            )
        }
    )
    val report = withTimeoutOrNull(QUALITY_GATE_TIMEOUT_MILLIS) {
        runner.run(params) { completed, total, key ->
            if (adaptiveTuningCancelRequested.get()) error("用户取消调优")
            store.update {
                it.copy(
                    tuningPhase = "质量门禁 $completed/$total",
                    statusMessage = "30 题质量门禁：已完成 $completed/$total（$key）"
                )
            }
        }.let { base ->
            val model = admission.activeModelForRuntimeProfile
            base.copy(modelId = model?.id, modelName = model?.displayName)
        }
    }
    val evidence = if (report == null) {
        QualityGateEvidence(
            state = QualityGateState.FAILED,
            reason = "30 题质量门禁超过 ${QUALITY_GATE_TIMEOUT_MILLIS / 60_000L} 分钟未完成"
        )
    } else {
        runCatching { QualityGateHistoryLogger(application).append(report) }
        report.toAdmissionEvidence(policy)
    }
    val decision = policy.admit(evidence)
    store.update {
        it.copy(
            tuningPhase = if (decision.admitted) "质量门禁已通过" else "质量门禁未通过",
            statusMessage = report?.summaryLine()
                ?: "质量门禁未产生结果：${evidence.reason}"
        )
    }
    return TuningQualityGateOutcome(evidence = evidence, admission = decision)
}
