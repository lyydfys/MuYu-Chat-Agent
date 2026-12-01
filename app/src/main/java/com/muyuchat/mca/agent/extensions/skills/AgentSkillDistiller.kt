package com.muyuchat.mca.agent.extensions.skills

/**
 * 一次**成功完成**的 Agent 运行的轨迹摘要：提炼 Skill 的唯一输入。
 *
 * 只收录"确实发生过"的事实（目标、按执行顺序的工具键、最终回答、run id），
 * 不收录用户隐私内容、不收录工具参数里的具体路径 —— 那些属于单次运行，
 * 写进可复用的 Skill 只会误导后续运行。
 */
data class AgentSkillTrace(
    val goal: String,
    val toolKeys: List<String>,
    val finalText: String = "",
    val runId: String = ""
)

/**
 * 一个**候选** Skill。它还没有被安装：调用方应当先让用户确认，
 * 再走既有的 `AgentSkillImporter` 安装流程（本类不写盘、不改任何状态）。
 */
data class AgentSkillDraft(
    val id: String,
    val name: String,
    val description: String,
    /** 完整的 SKILL.md 文本，可被 [AgentSkillFrontmatterParser] 直接校验。 */
    val skillMarkdown: String,
    /** 按执行顺序去重后的工具键（相邻重复折叠），即该 Skill 声明需要的工具。 */
    val usedTools: List<String>
)

/**
 * 从成功轨迹里提炼候选 Skill（对齐 Mika 的"技能沉淀"能力）。
 *
 * ## 为什么是"候选"而不是直接安装
 *
 * 轨迹里能确定的东西有限：**工具用过哪些、顺序如何**。它不能证明这套顺序是
 * *必要*的，更不能证明它对另一个目标也成立。把这种推断直接变成已启用技能，
 * 等于让 Agent 以后照着一次偶然的成功执行 —— 所以这里只产出草稿，
 * 由用户确认后走正常安装流程。
 *
 * ## 它确实能提供的价值
 *
 * 1. **工具白名单**：`allowed-tools` 精确列出这次成功真正用到的工具，
 *    后续同目标任务可以在更小的权限面上执行；
 * 2. **可复用的步骤骨架**：把执行顺序写成编号步骤，下一次可以直接参考；
 * 3. **可检索的描述**：把目标原文作为 description，让技能目录能被语义命中。
 *
 * ## 输入不足时返回 null
 *
 * 没有工具调用的运行（纯问答）沉淀不出可执行技能；目标为空同理。
 * 返回 null 比产出一个空技能更诚实。
 */
object AgentSkillDistiller {

    /** 相邻重复折叠：连续两次 `workspace.list` 在步骤里只算一步。 */
    private fun collapse(keys: List<String>): List<String> {
        val out = mutableListOf<String>()
        for (key in keys) {
            val normalized = key.trim()
            if (normalized.isEmpty()) continue
            if (out.lastOrNull() == normalized) continue
            out += normalized
        }
        return out
    }

    /** 把任意目标文本压成一个合法 id 片段（只保留 `[a-z0-9-]`）。 */
    private fun slug(raw: String): String {
        val lowered = raw.lowercase()
        val builder = StringBuilder()
        for (ch in lowered) {
            val mapped = when {
                ch in 'a'..'z' || ch in '0'..'9' -> ch
                ch == '-' || ch == '_' || ch == '.' || ch == ' ' || ch == '/' || ch == ':' -> '-'
                else -> null
            }
            if (mapped == null) continue
            if (mapped == '-' && (builder.isEmpty() || builder.last() == '-')) continue
            builder.append(mapped)
            if (builder.length >= MAX_SLUG_CHARS) break
        }
        return builder.toString().trim('-')
    }

    /**
     * 提炼。`null` 表示这条轨迹不足以成为一个技能。
     *
     * 生成的 `skillMarkdown` 结构固定（frontmatter + 三个小节），
     * 因此可以直接被现有的 frontmatter 解析器接受，也能在 UI 里稳定预览。
     */
    fun distill(trace: AgentSkillTrace, nowMillis: Long = System.currentTimeMillis()): AgentSkillDraft? {
        val goal = trace.goal.trim()
        if (goal.isEmpty()) return null
        val steps = collapse(trace.toolKeys)
        if (steps.isEmpty()) return null

        // id 必须匹配 `^[a-z0-9][a-z0-9._-]{0,63}$`。中文目标 slug 出来是空的，
        // 所以退化到 `skill-<工具序列指纹前缀>`，保证**稳定**（同一轨迹给同一 id，
        // 重复沉淀会覆盖而不是堆出无穷多份）。
        val fingerprint = AgentSkillHash.sha256Hex(steps.joinToString("\u0000"))
        val base = slug(goal)
        val id = if (base.isEmpty()) "skill-$FALLBACK_MARKER-${fingerprint.take(8)}" else "skill-$base".take(64)

        // 名字是单行标题：先把任意空白（含换行）折叠成一个空格，再截断。
        // 未折叠时一个多行目标会把 frontmatter 撑断，也会让卡片标题变成好几行。
        val name = goal.replace(Regex("[\\s\\u0000-\\u001f]+"), " ")
            .trim()
            .take(AgentSkillLimits.MAX_NAME_CODE_POINTS)
            .trim()
            .ifBlank { "自动提炼技能" }
        val description = (
            "自动提炼自一次成功运行（$id）。" +
                "原始目标：${goal.take(160)}；" +
                "执行了 ${steps.size} 个步骤、使用 ${steps.distinct().size} 种工具。"
            ).take(MAX_DESCRIPTION_CHARS)

        val markdown = buildString {
            append("---\n")
            append("name: ").append(renderScalar(name)).append('\n')
            append("description: ").append(renderScalar(description)).append('\n')
            append("version: \"1\"\n")
            append("allowed-tools:\n")
            steps.distinct().sorted().forEach { tool ->
                append("  - ").append(tool).append('\n')
            }
            append("---\n\n")
            append("# ").append(name).append("\n\n")
            append("## 适用场景\n\n")
            append(goal).append("\n\n")
            append("## 步骤\n\n")
            steps.forEachIndexed { index, tool ->
                append(index + 1).append(". 使用 `").append(tool).append("`\n")
            }
            append('\n')
            append("## 说明\n\n")
            append("本技能由 MCA 从一次成功运行自动提炼，仅记录**实际发生过的**工具序列，")
            append("不代表这套顺序对该目标必然充分。首次使用请核对参数与结果。")
            append('\n')
            if (trace.runId.isNotBlank()) {
                append('\n').append("_来源运行：`").append(trace.runId).append("`_\n")
            }
        }.let { text ->
            // 极长的目标可能把正文顶过 64 KiB 上限；截断正文而不是产出一个非法包。
            if (text.toByteArray(Charsets.UTF_8).size > AgentSkillLimits.MAX_SKILL_MD_BYTES) {
                text.take(MAX_MARKDOWN_CHARS) + "\n\n_（正文因体积上限被截断）_\n"
            } else {
                text
            }
        }

        return AgentSkillDraft(
            id = id,
            name = name,
            description = description,
            skillMarkdown = markdown,
            // 声明里保留**折叠后的序列**：它既是工具白名单，也是可复用的步骤骨架。
            // （早先误写成 `steps.distinct()`，会把"读→列→再读"压成"读→列"，丢掉顺序信息。）
            usedTools = steps
        )
    }

    /**
     * frontmatter 里的字符串标量：冒号、井号、引号等会让 YAML 解析歧义，
     * 统一用双引号包住并转义，保证解析器拿到的是原值。
     *
     * ## 必须转义换行（真机缺陷 FRONTMATTER_UNSUPPORTED）
     *
     * 只转义 `\\` 与 `"` 是不够的：目标文本只要含一个换行，双引号字符串就会在
     * 下一行被截断，解析器报 `unterminated double-quoted string`，整份技能装不进去。
     * 用户的一句话完全可以是多行的，所以换行/回车/制表符必须转成转义序列，
     * 其余控制字符退化成空格。
     */
    private fun renderScalar(value: String): String {
        val escaped = buildString(value.length + 8) {
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.isISOControl()) append(' ') else append(ch)
                }
            }
        }
        return "\"$escaped\""
    }

    private const val MAX_SLUG_CHARS = 48
    private const val MAX_DESCRIPTION_CHARS = 400
    private const val MAX_MARKDOWN_CHARS = 48 * 1024
    private const val FALLBACK_MARKER = "auto"
}
