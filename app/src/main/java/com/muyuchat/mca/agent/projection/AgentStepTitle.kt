package com.muyuchat.mca.agent.projection

/**
 * 把工具 key 与步骤种类折成一个**稳定的标题 token**（不是文案），模型沿用 IRIDIS 的 `StepTitle`。
 *
 * ## 为什么只产出 token，不产出中文
 *
 * 这里曾经直接返回中文字面量（"读取文件"/"启动应用"…）。它跑在 app 的 suspend 数据层里，没有也
 * 不该拿 `Context`，于是又一次成为 i18n 迁移跟不上的角落——和任务列表、运行卡状态行同类。
 *
 * 现在这一层只回答"这是哪一类动作"，翻译在渲染层（`AgentLiveRunCard` 的
 * `agentStepTitleText`）完成：数据层零用户可见文案，未知工具也不会掉成空白。
 *
 * ## 为什么要有 family 兜底
 *
 * 明天新增一个 `device.foo` 工具时，没有人会记得同时改映射表。若直接回退成原始 key，界面上
 * 就会出现 `device.foo` 这种模型内部标识；所以先按"工具家族"给一个大类 token（`family:device`），
 * 至少说清"在操作手机"。这比裸 key 诚实，也比编造具体动作诚实。
 */
internal object AgentStepTitle {

    /**
     * 一步的标题 token。
     *
     * 形如 `read_text`（具体工具）、`family:device`（已知家族但具体工具未映射）、
     * `kind:model`（连工具 key 都没有时的种类兜底）。渲染层按这些前缀决定去哪张表里查。
     */
    fun of(toolKey: String?, kind: String): String {
        val key = toolKey?.trim().orEmpty()
        if (key.isEmpty()) return kindToken(kind)
        return TOOL_TOKENS[key] ?: familyToken(key)
    }

    /** 已知家族但具体工具未注册：给大类，不给裸 key。 */
    private fun familyToken(toolKey: String): String {
        val family = toolKey.substringBefore('.')
        return FAMILY_TOKENS[family]?.let { "family:$it" } ?: "raw:$toolKey"
    }

    /**
     * 种类兜底 token。
     *
     * 入参既可能是 `AgentStepKind` 的枚举名（`MODEL` / `USER_QUESTION` / `APPROVAL`），
     * 也可能是 journal 的**事件类型**（`model.attempt_started` / `question.asked` / …）。
     * 两种都要认：轨迹加载器拿的是事件类型，而运行卡的步骤行给的是枚举名——
     * 2026-11-13 真机上因为只认枚举名，模型事件与运行事件全部显示成"其他"。
     */
    private fun kindToken(kind: String): String {
        val normalized = kind.trim()
        if (normalized.isEmpty()) return "kind:other"
        return when {
            // 枚举名
            normalized == "MODEL" -> "kind:model"
            normalized == "USER_QUESTION" -> "kind:user_question"
            normalized == "APPROVAL" -> "kind:approval"
            // 事件类型前缀
            normalized.startsWith("model.") -> "kind:model"
            normalized.startsWith("question.") -> "kind:user_question"
            normalized.startsWith("tool.approval") -> "kind:approval"
            normalized.startsWith("tool.") -> "kind:tool"
            normalized.startsWith("run.") -> "kind:run"
            normalized.startsWith("artifact.") -> "kind:artifact"
            else -> "kind:other"
        }
    }

    /** 家族 token；值是稳定的英文标识，不是文案。 */
    private val FAMILY_TOKENS = mapOf(
        "device" to "device",
        "workspace" to "workspace",
        "artifact" to "artifact",
        "terminal" to "terminal",
        "browser" to "browser",
        "memory" to "memory",
        "pkg" to "pkg"
    )

    /**
     * 具体工具的 token。
     *
     * 命名规则：`<家组>_<动作>` 的短标识，与资源键一一对应（渲染层用 `agent_step_title_<token>`）。
     * 措辞在资源里写"动作"而不是"结果"——状态行已经负责完成度，标题写"已打开 QQ"会读成
     * "完成 已打开 QQ"。
     */
    private val TOOL_TOKENS = mapOf(
        // Phone control. launch is what finally made "open QQ" work, so it names the intent.
        "device.screen" to "screen",
    "device.virtual_screen" to "virtual_screen",
        "device.launch" to "launch_app",
        "device.info" to "device_info",
        "device.status" to "device_status",
        "device.notify" to "notify",
        "device.clipboard_write" to "clipboard_write",
        "device.open_url" to "open_url",
        "device.open_notification_settings" to "open_notification_settings",

        // Files in the run's workspace.
        "workspace.read_text" to "read_text",
        "workspace.write_text" to "write_text",
        "workspace.edit_text" to "edit_text",
        "workspace.list" to "list_dir",
        "workspace.search_text" to "search_text",

        // Generated output.
        "artifact.write_text" to "write_artifact",

        // Local shell.
        "terminal.exec" to "exec_command"
    )
}
