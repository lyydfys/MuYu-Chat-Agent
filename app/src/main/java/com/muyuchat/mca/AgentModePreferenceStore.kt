package com.muyuchat.mca

import android.content.Context

/**
 * Agent 模式这个「用户决定」的持久化端口。
 *
 * ## 为什么需要它
 *
 * `agentModeEnabled` 原本只活在 `MainUiState` 里，而 `UiStateStore` 是纯内存的
 * `MutableStateFlow`。因此 App 被系统回收或用户重启后，Agent 模式会**静默复位为关**：
 * 用户明明上一轮还在让 Agent 干活，回来却发出一条普通聊天，只会以为「Agent 又坏了」。
 * 模式是跨越单轮对话的显式选择，必须活过进程。
 *
 * ## 为什么是一个独立的小端口
 *
 * 写入方只有一个（`WebSearchWorkflowCoordinator.changeAgentMode`），读取方也只有一个
 * （启动恢复）。用一个两方法的 typed 端口表达它，好过把 `Context` 塞进协调器：
 * 协调器保持可测，测试给 [Unavailable] 即可，不必伪造 Android。
 */
internal interface AgentModePreferencePort {
    /** 上次进程退出时用户是否把 Agent 模式开着。读失败一律回到「关」。 */
    fun read(): Boolean

    /** 记录用户这次的选择。实现不得抛异常：一次持久化失败不该打断模式切换本身。 */
    fun write(enabled: Boolean)

    companion object {
        /** 无持久化（测试与无 Context 的构造路径）。永远读到「关」，写入是空操作。 */
        val Unavailable: AgentModePreferencePort = object : AgentModePreferencePort {
            override fun read(): Boolean = false
            override fun write(enabled: Boolean) = Unit
        }
    }
}

/**
 * `SharedPreferences` 实现。
 *
 * 用自己的文件而**不**并进既有的检索/外观文档：这是一个用户明确按下的开关，混进
 * 有 golden 冻结的 surface 只会让两边都更难解释。写入用 `apply()`，切换开关不在主线程
 * 等磁盘；正常退出前会落盘，冷启动读到的是上次的值。
 *
 * 损坏或不可读一律回答 `false`（关闭态），所以坏文件最多让用户以为模式没开，
 * 绝不会凭空进入 Agent 模式。
 */
internal class AgentModePreferenceStore(context: Context) : AgentModePreferencePort {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun read(): Boolean =
        runCatching { preferences.getBoolean(KEY_AGENT_MODE_ENABLED, false) }.getOrDefault(false)

    override fun write(enabled: Boolean) {
        runCatching { preferences.edit().putBoolean(KEY_AGENT_MODE_ENABLED, enabled).apply() }
    }

    private companion object {
        const val PREFERENCES_NAME = "mca_agent_mode"
        const val KEY_AGENT_MODE_ENABLED = "agentModeEnabled"
    }
}
