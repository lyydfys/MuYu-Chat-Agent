package com.muyuchat.feature.chat

/**
 * 运行卡上「接管」相关按钮的可见性。
 *
 * ## 为什么单独抽出来
 *
 * 这两个判断本来写在 `AgentLiveRunCard` 里，只能靠 androidTest 覆盖；而"暂停按钮该不该出现"
 * 是个纯判断，抽出来就能在 JVM 单测里穷举。卡片只在 `if` 里读结果。
 *
 * ## 规则
 *
 * - **暂停**只在运行中（`running == true`）且不在暂停态时出现：已暂停的卡片再点暂停没有意义；
 * - **继续**只在暂停态出现：停止中/完成中再点继续会被 owner 拒绝，不如不给按钮；
 * - 两者互斥 —— 同一时刻卡片只该给一个"把控制权交出去/拿回来"的入口。
 */
internal data class AgentLiveRunActions(
    val showPause: Boolean,
    val showContinue: Boolean
)

/**
 * @param statusToken 运行状态 token（`RUNNING` / `PAUSED` / `STOPPING` …）
 * @param running 卡片是否仍在自走（决定脉冲点与暂停按钮）
 */
internal fun agentLiveRunActions(statusToken: String, running: Boolean): AgentLiveRunActions =
    AgentLiveRunActions(
        showPause = running && statusToken != AGENT_RUN_STATUS_PAUSED &&
            statusToken != "PAUSING" && statusToken != "STOPPING",
        showContinue = statusToken == AGENT_RUN_STATUS_PAUSED
    )

/** 暂停态的 status token（由 `ChatAgentLiveRunUi` 的构造方从 run state 生成）。 */
internal const val AGENT_RUN_STATUS_PAUSED: String = "PAUSED"
