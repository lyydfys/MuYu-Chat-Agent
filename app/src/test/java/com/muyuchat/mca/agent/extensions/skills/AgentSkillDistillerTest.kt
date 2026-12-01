package com.muyuchat.mca.agent.extensions.skills

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 技能自动沉淀：把一次**成功运行**的工具序列提炼成候选 SKILL.md。
 *
 * ## 为什么这些断言重要
 *
 * 提炼器产出的 Markdown 必须能被**现有的** frontmatter 解析器接受 ——
 * 否则用户拿到一份"看起来像技能、安装时必然失败"的草稿。
 * 所以这里的主断言不是"字符串里包含什么"，而是**真的解析成功了**。
 */
class AgentSkillDistillerTest {

    private val parser = AgentSkillFrontmatterParser()

    private fun trace(
        goal: String = "列出工作区文件并读取聊天记录",
        tools: List<String> = listOf("workspace.read_text", "workspace.list"),
        finalText: String = "done",
        runId: String = "run-abc"
    ) = AgentSkillTrace(goal = goal, toolKeys = tools, finalText = finalText, runId = runId)

    // ---- 真机回归（2026-11-13）--------------------------------------------------
    // 真机上把"assistant 总结正文"当目标传进来，正文里第一行就是换行，
    // 提炼出的 frontmatter 变成：
    //     name: "工作区文件清单（已实际列举，共 1 个文件）：
    // 双引号字符串在下一行被截断，importer 抛
    //     FRONTMATTER_UNSUPPORTED: unterminated double-quoted string [line=3]
    // 于是「沉淀为技能」在真机上 100% 失败，而单元测试因为目标都是单行而全绿。
    // 下面两条就是那个缺口的回归测试。
    // ---------------------------------------------------------------------------

    @Test
    fun `a multi-line goal still parses and keeps the name on one line`() {
        val goal = """
            列出工作区里的文件
            并且把带 "引号" 与 \ 反斜杠 的名字也带上
            第三行用来确认换行不会撑断 frontmatter
        """.trimIndent()

        val draft = AgentSkillDistiller.distill(
            AgentSkillTrace(
                goal = goal,
                toolKeys = listOf("workspace.list"),
                runId = "run-multiline"
            )
        )

        assertNotNull("多行目标是合法输入，不该被拒绝", draft)
        assertTrue("名字里不能残留换行", !draft!!.name.contains('\n'))
        assertTrue("名字里不能残留回车", !draft.name.contains('\r'))

        // 最关键的一条：必须能真的被解析器接受（真机就是死在这里）。
        val parsed = parser.parse(draft.skillMarkdown.toByteArray(Charsets.UTF_8))
        assertEquals("解析回来的名字必须与草稿一致", draft.name, parsed.frontmatter.name)
        assertTrue(
            "正文仍要保留完整目标（解析器把 frontmatter 去掉后剩下的部分）",
            parsed.body.contains("第三行用来确认换行不会撑断 frontmatter")
        )
    }

    @Test
    fun `frontmatter scalars escape quotes and control characters`() {
        // 目标里同时出现引号、反斜杠与制表符：任意一个没转义都会让解析器在下一条引号处断句。
        val goal = "带\"引号\"和\\反斜杠\t以及制表符的目标"

        val draft = AgentSkillDistiller.distill(
            AgentSkillTrace(goal = goal, toolKeys = listOf("workspace.list"), runId = "run-escape")
        )

        assertNotNull(draft)
        val parsed = parser.parse(draft!!.skillMarkdown.toByteArray(Charsets.UTF_8))
        assertEquals(
            "解析回来的描述必须逐字等于草稿描述（转义不能吞字符）",
            draft.description,
            parsed.frontmatter.description
        )
    }

    @Test
    fun `distilled markdown parses with the existing frontmatter parser`() {
        val draft = AgentSkillDistiller.distill(trace())
        assertNotNull(draft)
        val parsed = parser.parse(draft!!.skillMarkdown.toByteArray(Charsets.UTF_8))
        assertEquals(draft.name, parsed.frontmatter.name)
        assertEquals(draft.description, parsed.frontmatter.description)
        assertTrue("body must carry the goal", parsed.body.contains("列出工作区文件"))
        assertTrue("body must carry the steps", parsed.body.contains("workspace.read_text"))
    }

    @Test
    fun `the generated id satisfies the installable id pattern`() {
        val pattern = Regex("^[a-z0-9][a-z0-9._-]{0,63}$")
        listOf(
            "列出工作区文件",
            "List the workspace root",
            "读取/写入: 文件",
            "!!!",
            "A".repeat(200)
        ).forEach { goal ->
            val draft = AgentSkillDistiller.distill(trace(goal = goal))
            assertNotNull("goal must still yield a draft: $goal", draft)
            assertTrue(
                "id must be installable for goal=$goal but was ${draft!!.id}",
                draft.id.matches(pattern)
            )
        }
    }

    @Test
    fun `consecutive duplicate tools collapse into one step`() {
        val draft = AgentSkillDistiller.distill(
            trace(tools = listOf("workspace.list", "workspace.list", "workspace.read_text", "workspace.list"))
        )
        assertEquals(listOf("workspace.list", "workspace.read_text", "workspace.list"), draft!!.usedTools)
    }

    @Test
    fun `non consecutive repeats stay in the sequence`() {
        val draft = AgentSkillDistiller.distill(
            trace(tools = listOf("workspace.list", "workspace.read_text", "workspace.list"))
        )
        assertEquals(3, draft!!.usedTools.size)
    }

    @Test
    fun `allowed tools are distinct and sorted in the frontmatter`() {
        val draft = AgentSkillDistiller.distill(
            trace(tools = listOf("workspace.read_text", "workspace.list", "workspace.read_text"))
        )!!
        val parsed = parser.parse(draft.skillMarkdown.toByteArray(Charsets.UTF_8))
        val declared = parsed.frontmatter.allowedTools?.patterns?.map { it.canonical }
        assertEquals(listOf("workspace.list", "workspace.read_text"), declared)
    }

    @Test
    fun `the same trace always yields the same id`() {
        val first = AgentSkillDistiller.distill(trace())
        val second = AgentSkillDistiller.distill(trace())
        assertEquals(first!!.id, second!!.id)
    }

    @Test
    fun `a trace without tools yields no draft`() {
        assertNull(AgentSkillDistiller.distill(trace(tools = emptyList())))
    }

    @Test
    fun `a blank goal yields no draft`() {
        assertNull(AgentSkillDistiller.distill(trace(goal = "   ")))
    }

    @Test
    fun `name stays within the manifest code point ceiling`() {
        val draft = AgentSkillDistiller.distill(trace(goal = "任务".repeat(200)))!!
        assertTrue(
            "name must stay within the ceiling but was ${draft.name.length}",
            draft.name.codePointCount(0, draft.name.length) <= AgentSkillLimits.MAX_NAME_CODE_POINTS
        )
    }

    @Test
    fun `description stays within the manifest byte ceiling`() {
        val draft = AgentSkillDistiller.distill(trace(goal = "很长的目标".repeat(300)))!!
        assertTrue(
            "description must stay within the ceiling",
            draft.description.toByteArray(Charsets.UTF_8).size <= AgentSkillLimits.MAX_DESCRIPTION_BYTES
        )
    }

    @Test
    fun `a goal containing yaml metacharacters still parses`() {
        val draft = AgentSkillDistiller.distill(
            trace(goal = "读取 a: b #c \"quoted\" \\ backslash")
        )!!
        val parsed = parser.parse(draft.skillMarkdown.toByteArray(Charsets.UTF_8))
        assertEquals(draft.name, parsed.frontmatter.name)
        assertTrue(parsed.body.contains("backslash"))
    }

    @Test
    fun `the run id is recorded as provenance`() {
        val draft = AgentSkillDistiller.distill(trace(runId = "run-5a979db8"))!!
        assertTrue(draft.skillMarkdown.contains("run-5a979db8"))
    }
}
