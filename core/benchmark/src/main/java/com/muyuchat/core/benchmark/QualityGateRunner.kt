package com.muyuchat.core.benchmark

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatRequest
import com.muyuchat.core.engine.GenerateEvent
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.Role
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

data class QualityGateCaseResult(
    val key: String,
    val verdict: QualityGateVerdict,
    val note: String = "",
    val answer: String = "",
    val promptTokens: Int = 0,
    val genTokens: Int = 0,
    val ttftMs: Long = 0,
    val prefillMs: Long = 0,
    val cacheReusedTokens: Int = 0,
    val error: String? = null
)

data class QualityGateReport(
    val time: Long = System.currentTimeMillis(),
    val modelId: String? = null,
    val modelName: String? = null,
    val paramsJson: String = "{}",
    val cases: List<QualityGateCaseResult> = emptyList(),
    /** 非空表示跑批整体中断（例如模型未加载），此时 [cases] 只包含已完成的题。 */
    val abortedReason: String? = null
) {
    val passCount: Int get() = cases.count { it.verdict == QualityGateVerdict.PASS }
    val partialCount: Int get() = cases.count { it.verdict == QualityGateVerdict.PARTIAL }
    val failCount: Int get() = cases.count { it.verdict == QualityGateVerdict.FAIL }

    /** 与既有 30 题基线同口径：PASS=1，PARTIAL=0.5，分母为已判定题数。 */
    val score: Double get() = passCount + partialCount * 0.5

    fun summaryLine(): String = buildString {
        append("质量门禁 ${cases.size}/${QualityGateSuite.cases.size} 题：")
        append("PASS $passCount · PARTIAL $partialCount · FAIL $failCount")
        append("，得分 ${"%.1f".format(score)}")
        abortedReason?.let { append("（中断：$it）") }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("time", time)
        .put("modelId", modelId)
        .put("modelName", modelName)
        .put("params", runCatching { JSONObject(paramsJson) }.getOrDefault(JSONObject()))
        .put("pass", passCount)
        .put("partial", partialCount)
        .put("fail", failCount)
        .put("score", score)
        .put("abortedReason", abortedReason)
        .put(
            "cases",
            JSONArray().apply {
                cases.forEach { case ->
                    put(
                        JSONObject()
                            .put("key", case.key)
                            .put("verdict", case.verdict.name)
                            .put("note", case.note)
                            .put("answer", case.answer)
                            .put("promptTokens", case.promptTokens)
                            .put("genTokens", case.genTokens)
                            .put("ttftMs", case.ttftMs)
                            .put("prefillMs", case.prefillMs)
                            .put("cacheReusedTokens", case.cacheReusedTokens)
                            .put("error", case.error)
                    )
                }
            }
        )
}

/**
 * 30 题质量门禁跑批。
 *
 * 只依赖一个窄执行口 [streamChat]（生产上传 `McaInferenceService::streamChat`），
 * 因此可以在单测里用假事件流验证调度与判定，不需要真实模型。
 *
 * 判定口径与真机基线一致：
 * - 每题独立上下文（等价于界面上「新建会话」），E21–E25 例外，按同一会话连续追问；
 * - 采样参数沿用调用方当前生效参数，仅把单题回答上限压到 [maxAnswerTokens]，避免跑飞时无限生成；
 * - 回答只取可见内容，隐藏推理不计入判定。
 */
class QualityGateRunner(
    private val streamChat: (ChatRequest) -> Flow<GenerateEvent>,
    private val maxAnswerTokens: Int = QualityGateSuite.MAX_ANSWER_TOKENS,
    private val cases: List<QualityGateCase> = QualityGateSuite.cases
) {
    suspend fun run(
        params: GenerationParams,
        onProgress: (completed: Int, total: Int, key: String) -> Unit = { _, _, _ -> }
    ): QualityGateReport {
        val gateParams = params.copy(nPredict = min(params.nPredict, maxAnswerTokens))
        val system = params.systemPrompt.trim()
        val results = mutableListOf<QualityGateCaseResult>()
        var session = mutableListOf<ChatMessage>()
        var aborted: String? = null

        for ((index, case) in cases.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (case.startsSession) {
                session = mutableListOf()
                if (system.isNotEmpty()) session += ChatMessage(Role.SYSTEM, system)
            }
            val userTurn = ChatMessage(Role.USER, case.prompt)
            val outcome = turn(gateParams, session + userTurn)
            val judgement = if (outcome.error != null) {
                QualityGateJudgement(QualityGateVerdict.FAIL, outcome.error)
            } else {
                QualityGateSuite.judge(case.key, outcome.text)
            }
            results += QualityGateCaseResult(
                key = case.key,
                verdict = judgement.verdict,
                note = judgement.note,
                answer = outcome.text,
                promptTokens = outcome.promptTokens,
                genTokens = outcome.genTokens,
                ttftMs = outcome.ttftMs,
                prefillMs = outcome.prefillMs,
                cacheReusedTokens = outcome.cacheReusedTokens,
                error = outcome.error
            )
            if (outcome.error != null) {
                // 第一题就报错通常意味着模型未加载/运行时不可用，继续跑只会刷 30 条同样的失败。
                if (index == 0) {
                    aborted = outcome.error
                    break
                }
            } else {
                // 多轮题目需要把本轮回答并入下一轮上下文
                session += userTurn
                session += ChatMessage(Role.ASSISTANT, outcome.text)
            }
            onProgress(index + 1, cases.size, case.key)
        }

        return QualityGateReport(
            paramsJson = runCatching { params.toJson() }.getOrDefault("{}"),
            cases = results,
            abortedReason = aborted
        )
    }

    private data class TurnOutcome(
        val text: String = "",
        val promptTokens: Int = 0,
        val genTokens: Int = 0,
        val ttftMs: Long = 0,
        val prefillMs: Long = 0,
        val cacheReusedTokens: Int = 0,
        val error: String? = null
    )

    private suspend fun turn(params: GenerationParams, messages: List<ChatMessage>): TurnOutcome {
        val builder = StringBuilder()
        var outcome = TurnOutcome()
        val request = ChatRequest(messages = messages, params = params)
        var failed: String? = null
        streamChat(request).collect { event ->
            when (event) {
                is GenerateEvent.Chunk -> {
                    builder.append(event.text)
                    outcome = outcome.copy(
                        promptTokens = event.stats.promptTokens,
                        genTokens = event.stats.completionTokens,
                        ttftMs = event.stats.ttftMs,
                        prefillMs = event.stats.prefillMs,
                        cacheReusedTokens = event.stats.cacheReusedTokens
                    )
                }
                is GenerateEvent.Done -> {
                    outcome = outcome.copy(
                        promptTokens = event.stats.promptTokens,
                        genTokens = event.stats.completionTokens,
                        ttftMs = event.stats.ttftMs,
                        prefillMs = event.stats.prefillMs,
                        cacheReusedTokens = event.stats.cacheReusedTokens
                    )
                }
                is GenerateEvent.Error -> failed = event.message
                is GenerateEvent.Phase, is GenerateEvent.Persist -> Unit
            }
        }
        return outcome.copy(text = builder.toString(), error = failed)
    }
}
