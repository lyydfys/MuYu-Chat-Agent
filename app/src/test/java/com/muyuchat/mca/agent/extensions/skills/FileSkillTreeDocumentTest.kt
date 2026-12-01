package com.muyuchat.mca.agent.extensions.skills

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [FileSkillTreeDocument] 把本地目录适配成 `AgentSkillTreeDocument`。
 *
 * 这条适配让「从运行提炼技能」可以直接安装到技能库（产物是我们自己写在缓存目录的 SKILL.md），
 * 不必先让用户走一遍系统文件选择器。断言的重点是：它交给 importer 的**节点类型、名字、
 * 内容**必须与真实目录一致 —— 一旦这里贴错，importer 的路径安全与体积上限就形同虚设。
 */
class FileSkillTreeDocumentTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `a file node reports its name, size and content`() {
        val dir = temp.newFolder("skill")
        val skillMd = File(dir, "SKILL.md")
        skillMd.writeText("---\nname: x\n---\nbody\n", Charsets.UTF_8)

        val node = FileSkillTreeDocument(dir).children().single()

        assertEquals("SKILL.md", node.displayName)
        assertEquals(AgentSkillDocumentType.FILE, node.type)
        assertEquals(skillMd.length(), node.sizeBytes)
        assertEquals(skillMd.readText(Charsets.UTF_8), node.openStream().use { it.readBytes() }
            .toString(Charsets.UTF_8))
    }

    @Test
    fun `a directory node reports DIRECTORY and its children sorted by name`() {
        val dir = temp.newFolder("skill")
        File(dir, "b.txt").writeText("b", Charsets.UTF_8)
        File(dir, "a.txt").writeText("a", Charsets.UTF_8)
        File(dir, "SKILL.md").writeText("---\nname: x\n---\n", Charsets.UTF_8)

        val root = FileSkillTreeDocument(dir)

        assertEquals(AgentSkillDocumentType.DIRECTORY, root.type)
        assertEquals(0L, root.sizeBytes)
        assertEquals(
            listOf("SKILL.md", "a.txt", "b.txt"),
            root.children().map { it.displayName }
        )
    }

    @Test
    fun `nested directories are walked as nodes not flattened`() {
        val dir = temp.newFolder("skill")
        val nested = File(dir, "scripts").apply { mkdirs() }
        File(nested, "run.sh").writeText("echo hi", Charsets.UTF_8)

        val scripts = FileSkillTreeDocument(dir).children().single()

        assertEquals("scripts", scripts.displayName)
        assertEquals(AgentSkillDocumentType.DIRECTORY, scripts.type)
        assertEquals("run.sh", scripts.children().single().displayName)
    }

    @Test
    fun `a missing path reports OTHER so the importer rejects it`() {
        // 不存在 / 不可读的路径必须不是 FILE 也不是 DIRECTORY：importer 只安装常规文件，
        // 把"看不见的东西"报成 FILE 会让它以为拿到了内容。
        val ghost = FileSkillTreeDocument(File(temp.root, "does-not-exist"))

        assertEquals(AgentSkillDocumentType.OTHER, ghost.type)
        assertTrue(ghost.children().isEmpty())
    }

    @Test
    fun `the document id is the absolute path and stays unique per tree`() {
        val one = temp.newFolder("one")
        val two = temp.newFolder("two")

        val idOne = FileSkillTreeDocument(one).documentId
        val idTwo = FileSkillTreeDocument(two).documentId

        assertEquals(one.absolutePath, idOne)
        assertTrue("两棵不同的树不能撞 id", idOne != idTwo)
    }
}
