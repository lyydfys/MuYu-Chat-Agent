package com.muyuchat.mca.agent.extensions.skills

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 「从一次运行提炼技能」的**完整安装链**，用真实的 `AgentSkillManager` 跑一遍。
 *
 * ## 为什么这条测试重要
 *
 * 提炼链路有三个环节，其中两个已有各自的测试（`AgentSkillDistiller` 12 条、
 * `FileSkillTreeDocument` 5 条）。**真正没被测过的是中间那一段**：
 * 把提炼产物交给 `installTree` 之后，它是否真的被接受、被启用、并进入运行期快照。
 *
 * 这一段最容易出错的地方是**节点类型与目录结构**（importer 只安装常规文件、
 * 要求 `SKILL.md` 在根），而这些错误只有在真的调用 importer 时才会暴露。
 */
class SkillDistillInstallPathTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun manager(skillsRoot: File): AgentSkillManager = AgentSkillManager(
        store = FileAgentSkillStore(skillsRoot),
        snapshots = FileAgentSkillSnapshotRepository(File(skillsRoot, "snapshots"))
    )

    /** 造一个"提炼产物"目录，返回它的路径。 */
    private fun distillInto(root: File, goal: String, tools: List<String>): Pair<File, AgentSkillDraft> {
        val draft = AgentSkillDistiller.distill(
            AgentSkillTrace(goal = goal, toolKeys = tools, runId = "run-test-0001")
        )
        assertNotNull("distiller 必须为这条轨迹产出草稿", draft)
        val dir = File(root, "draft-${draft!!.id}").apply { mkdirs() }
        File(dir, "SKILL.md").writeText(draft.skillMarkdown, Charsets.UTF_8)
        return dir to draft
    }

    @Test
    fun `a distilled skill is accepted by the real importer and can be enabled`() {
        val skillsRoot = temp.newFolder("skills")
        val work = temp.newFolder("work")
        val manager = manager(skillsRoot)
        val (dir, draft) = distillInto(work, "列出工作区文件", listOf("workspace.list", "workspace.read_text"))

        val manifest = manager.installTree(
            sourceUri = "mca-distill://run/run-test-0001",
            root = FileSkillTreeDocument(dir),
            enable = false
        )

        // 安装后的 id 由 importer 自己生成（形如 `skill-3ecd12ae`），**不沿用草稿的 id**。
        // 这一点很重要：`AgentHostAssembly` 回报给 UI 的必须是 manifest.id，
        // 拿草稿 id 去 setEnabled 会找不到技能。名称则原样带过来。
        assertEquals("安装后的技能名必须来自提炼草稿", draft.name, manifest.name)
        assertTrue(
            "importer 生成的 id 必须符合可安装的 id 形状，实际 ${manifest.id}",
            manifest.id.matches(Regex("^[a-z0-9][a-z0-9._-]{0,63}$"))
        )
        assertTrue("安装后必须出现在 list() 里", manager.list().any { it.id == manifest.id })
        assertTrue("安装时 enable=false，此时不应是启用状态", !manifest.enabled)

        val enabled = manager.setEnabled(manifest.id, true)
        assertTrue("启用后 should be enabled", enabled.enabled)
        assertTrue(
            "启用状态必须持久化到 list()",
            manager.list().single { it.id == manifest.id }.enabled
        )
    }

    @Test
    fun `distilling the same trace twice is idempotent on id`() {
        // 用户可能对同一条运行连点两次「沉淀为技能」。如果每次生成新 id，
        // 技能库里会堆出同名副本；id 由内容派生时第二次会落到同一个技能上。
        val skillsRoot = temp.newFolder("skills")
        val work = temp.newFolder("work")
        val manager = manager(skillsRoot)

        val (first, _) = distillInto(work, "列出工作区文件", listOf("workspace.list"))
        val firstManifest = manager.installTree(
            "mca-distill://run/same", FileSkillTreeDocument(first), enable = false
        )

        val (second, _) = distillInto(work, "列出工作区文件", listOf("workspace.list"))
        val secondOutcome = runCatching {
            manager.installTree(
                "mca-distill://run/same", FileSkillTreeDocument(second), enable = false
            )
        }

        // 无论第二次是"更新同一个技能"还是"被拒绝为重复"，都不应该静默堆出第二份。
        val sameId = secondOutcome.getOrNull()?.id == firstManifest.id
        val rejected = secondOutcome.isFailure
        assertTrue("重复提炼既不应产生新 id，也不应静默成功成新技能", sameId || rejected)
        assertTrue(
            "技能库里同名技能不应出现两份",
            manager.list().count { it.name == firstManifest.name } == 1
        )
    }

    @Test
    fun `the enabled skill reaches the run-time snapshot`() {
        val skillsRoot = temp.newFolder("skills")
        val work = temp.newFolder("work")
        val manager = manager(skillsRoot)
        val (dir, draft) = distillInto(work, "读取聊天记录", listOf("workspace.read_text"))

        val manifest = manager.installTree(
            sourceUri = "mca-distill://run/run-test-0002",
            root = FileSkillTreeDocument(dir),
            enable = true
        )

        // buildRunSnapshot 是生产路径真正消费技能的地方：只装不生效等于没装。
        val snapshot = manager.buildRunSnapshot(
            availableToolKeys = setOf("workspace.read_text", "workspace.list")
        )
        val entry = snapshot.skills.firstOrNull { it.id == manifest.id }
        assertNotNull("启用的技能必须出现在运行快照里（id=${draft.id}）", entry)
    }

    @Test
    fun `enabling is capped so the caller must report installed-but-disabled`() {
        val skillsRoot = temp.newFolder("skills")
        val work = temp.newFolder("work")
        val manager = manager(skillsRoot)

        // 装满启用槽位（上限 4），再装第 5 个。
        repeat(AgentSkillLimits.MAX_ENABLED_SKILLS) { index ->
            val (dir, _) = distillInto(
                work,
                "占位技能 $index",
                listOf("workspace.list")
            )
            manager.installTree(
                sourceUri = "mca-distill://run/seed-$index",
                root = FileSkillTreeDocument(dir),
                enable = true
            )
        }

        val (extraDir, extraDraft) = distillInto(work, "第五个技能", listOf("workspace.read_text"))
        val extra = manager.installTree(
            sourceUri = "mca-distill://run/seed-extra",
            root = FileSkillTreeDocument(extraDir),
            enable = false
        )
        val enabled = runCatching { manager.setEnabled(extra.id, true) }.isSuccess

        // 这正是 AgentHostAssembly 回报 installed.enabled=false 的场景：
        // 技能**装上了**，但因为槽位已满没能启用 —— 不能算安装失败。
        assertTrue("技能本身必须已安装", manager.list().any { it.id == extra.id })
        assertTrue("槽位已满时启用应当失败", !enabled)
        assertTrue(
            "未启用不影响它作为合法技能存在（id=${extraDraft.id}）",
            manager.list().count { it.enabled } == AgentSkillLimits.MAX_ENABLED_SKILLS
        )
    }

    @Test
    fun `a directory without SKILL_md at the root is rejected`() {
        val skillsRoot = temp.newFolder("skills")
        val work = temp.newFolder("work")
        val manager = manager(skillsRoot)
        val broken = File(work, "broken").apply { mkdirs() }
        File(broken, "README.md").writeText("not a skill", Charsets.UTF_8)

        val rejected = runCatching {
            manager.installTree(
                sourceUri = "mca-distill://run/broken",
                root = FileSkillTreeDocument(broken),
                enable = false
            )
        }.isFailure

        assertTrue("缺少根 SKILL.md 的目录必须被拒绝，而不是装出一个空技能", rejected)
    }
}
