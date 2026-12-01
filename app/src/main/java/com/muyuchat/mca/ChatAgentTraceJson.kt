package com.muyuchat.mca

import com.muyuchat.core.engine.AgentTurnTrace
import org.json.JSONObject

/**
 * `AgentTurnTrace` 的持久化编解码。
 *
 * ## 为什么必须有这一层
 *
 * 2026-11-12 真机：Agent 运行成功后，聊天里**看不到轨迹气泡**。原因是 `ChatMessage.agentTrace`
 * 从来没有落库——`chat_messages` 表有 `webSearchTraceJson`、`contextAssemblyTraceJson`，却没有
 * 任何 agent 轨迹列。于是内存里构造的 trace 一旦重启（甚至只是在读库重建消息时）就消失，
 * 轨迹气泡的入口条件 `message.agentTrace != null` 永远不成立。
 *
 * 这也解释了为什么前几轮反复"验证轨迹"都失败：不是渲染问题，是**数据在落库时就被丢掉了**。
 *
 * ## 为什么不复用现成 JSON 框架
 *
 * 与相邻的 `webSearchTraceJson` 等字段保持一致：`org.json` + 显式字段，解码失败返回 null 而不是
 * 抛异常。一条损坏的 trace 只应让气泡不显示，不能让整条消息读不出来。
 */
internal object ChatAgentTraceJson {

    /**
     * 编码成 JSON 字符串；[trace] 为空返回 null（对应"这一列没有值"）。
     *
     * null 而不是 `"{}"`：空对象的语义是"有 trace 但内容为空"，那是另一件事。
     */
    fun encode(trace: AgentTurnTrace?): String? {
        if (trace == null) return null
        return JSONObject()
            .put(FIELD_TURN_ID, trace.turnId)
            .put(FIELD_KIND, trace.kind)
            .put(FIELD_FINAL_SUMMARY, trace.finalSummary)
            .toString()
    }

    /**
     * 解码；缺失、空白、格式错误一律返回 null。
     *
     * 返回 null 的后果是"气泡不显示"，这比抛异常安全：读库路径不能因为一条历史脏行而失败。
     * `turnId` 为空也返回 null——没有 turnId 的 trace 无法发起轨迹查询，留着它只会让气泡
     * 显示一个点了没反应的入口。
     */
    fun decode(raw: String?): AgentTurnTrace? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            val turnId = obj.optString(FIELD_TURN_ID)
            if (turnId.isBlank()) return@runCatching null
            AgentTurnTrace(
                turnId = turnId,
                kind = obj.optString(FIELD_KIND).ifBlank { AgentTurnTrace.SUMMARY },
                finalSummary = obj.optString(FIELD_FINAL_SUMMARY)
            )
        }.getOrNull()
    }

    private const val FIELD_TURN_ID = "turnId"
    private const val FIELD_KIND = "kind"
    private const val FIELD_FINAL_SUMMARY = "finalSummary"
}
