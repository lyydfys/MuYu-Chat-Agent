package com.muyuchat.core.benchmark

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.ArrayDeque

/**
 * 质量门禁结果落盘：`files/logs/mca-quality-gate.jsonl`，一次跑批一行。
 *
 * 与基准历史同目录同格式（JSONL），便于在真机上直接 tail 或导出；
 * 只保存判定所需的答案文本与指标，不写系统提示与用户会话内容。
 */
class QualityGateHistoryLogger(context: Context) {
    private val logDir: File = File(context.applicationContext.filesDir, "logs").also { it.mkdirs() }
    private val logFile: File = File(logDir, "mca-quality-gate.jsonl")

    fun append(report: QualityGateReport) {
        logDir.mkdirs()
        logFile.appendText(report.toJson().toString() + "\n", Charsets.UTF_8)
    }

    fun recent(limit: Int = 10): List<QualityGateReport> {
        if (!logFile.exists()) return emptyList()
        val queue = ArrayDeque<String>(limit)
        logFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                if (queue.size == limit) queue.removeFirst()
                queue.addLast(line)
            }
        }
        return queue.mapNotNull { line ->
            runCatching { decode(JSONObject(line)) }.getOrNull()
        }.asReversed()
    }

    fun exportFile(): File = logFile

    private fun decode(root: JSONObject): QualityGateReport {
        val cases = root.optJSONArray("cases") ?: org.json.JSONArray()
        return QualityGateReport(
            time = root.optLong("time"),
            modelId = root.optString("modelId").takeIf { it.isNotBlank() && it != "null" },
            modelName = root.optString("modelName").takeIf { it.isNotBlank() && it != "null" },
            paramsJson = root.optJSONObject("params")?.toString() ?: "{}",
            cases = buildList {
                for (index in 0 until cases.length()) {
                    val item = cases.optJSONObject(index) ?: continue
                    add(
                        QualityGateCaseResult(
                            key = item.optString("key"),
                            verdict = runCatching {
                                QualityGateVerdict.valueOf(item.optString("verdict"))
                            }.getOrDefault(QualityGateVerdict.FAIL),
                            note = item.optString("note"),
                            answer = item.optString("answer"),
                            promptTokens = item.optInt("promptTokens"),
                            genTokens = item.optInt("genTokens"),
                            ttftMs = item.optLong("ttftMs"),
                            prefillMs = item.optLong("prefillMs"),
                            cacheReusedTokens = item.optInt("cacheReusedTokens"),
                            error = item.optString("error").takeIf { it.isNotBlank() && it != "null" }
                        )
                    )
                }
            },
            abortedReason = root.optString("abortedReason").takeIf { it.isNotBlank() && it != "null" }
        )
    }
}
