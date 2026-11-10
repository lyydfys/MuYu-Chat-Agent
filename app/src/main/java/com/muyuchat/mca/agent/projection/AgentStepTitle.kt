package com.muyuchat.mca.agent.projection

/**
 * Human-readable titles for agent steps, modelled on IRIDIS' `StepTitle`.
 *
 * ## Why this exists
 *
 * The live card used to say only `第 1 步已完成` — a counter with no content. A user watching the
 * agent work cannot tell whether it is reading a file, tapping a control, or about to do something
 * irreversible, and "第 3 步进行中" is equally uninformative at every stage. IRIDIS settled this by
 * mapping each tool to one short sentence a person would say out loud ("打开 QQ", "读取 notes.md",
 * "搜索「天气」") rather than echoing the model-facing `key=value` arguments.
 *
 * ## What it can and cannot see
 *
 * The step row carries a `toolKey` and an `invocationId`, and the frozen arguments live in a
 * separate payload file that is only worth reading when the user expands a finished turn. So the
 * live card titles are derived from the tool key alone: precise enough to say *what kind* of thing
 * is happening, without inventing the argument it does not have. Where an argument would matter
 * (which app, which file), the title stays honest and generic instead of guessing.
 */
internal object AgentStepTitle {

    /** One line, clamped: a notification or a one-line card cannot wrap. */
    fun of(toolKey: String?, kind: String): String {
        val key = toolKey?.trim().orEmpty()
        if (key.isEmpty()) return kindFallback(kind)
        return TOOL_TITLES[key] ?: genericOf(key)
    }

    /**
     * Unknown tools still get something readable: `device.foo` → "设备操作".
     *
     * A bare `device.foo` on screen is worse than a slightly vague Chinese phrase, and a new tool
     * added tomorrow should not show a raw key until this map is updated.
     */
    private fun genericOf(toolKey: String): String {
        val family = toolKey.substringBefore('.')
        return FAMILY_TITLES[family] ?: toolKey
    }

    private fun kindFallback(kind: String): String = when (kind) {
        "MODEL" -> "思考中"
        "USER_QUESTION" -> "等待你回答"
        "APPROVAL" -> "等待你授权"
        else -> "处理中"
    }

    private val FAMILY_TITLES = mapOf(
        "device" to "操作手机",
        "workspace" to "处理文件",
        "artifact" to "生成文件",
        "terminal" to "执行命令",
        "browser" to "浏览网页",
        "memory" to "整理记忆",
        "pkg" to "调用扩展工具"
    )

    /**
     * Exact titles for the tools this app ships.
     *
     * Phrased as the *action*, never as the result: the status line already carries completion, so
     * "已打开 QQ" here would read as "已完成 已打开 QQ".
     */
    private val TOOL_TITLES = mapOf(
        // Phone control. launch is what finally made "open QQ" work, so it names the intent.
        "device.screen" to "读取或操作屏幕",
        "device.launch" to "启动应用",
        "device.info" to "查询设备信息",
        "device.status" to "查询设备状态",
        "device.notify" to "发送通知",
        "device.clipboard_write" to "写入剪贴板",
        "device.open_url" to "打开链接",
        "device.open_notification_settings" to "打开通知设置",

        // Files in the run's workspace.
        "workspace.read_text" to "读取文件",
        "workspace.write_text" to "写入文件",
        "workspace.edit_text" to "修改文件",
        "workspace.list" to "列出目录",
        "workspace.search_text" to "搜索文件内容",

        // Generated output.
        "artifact.write_text" to "生成文件",

        // Local shell.
        "terminal.exec" to "执行命令"
    )
}
