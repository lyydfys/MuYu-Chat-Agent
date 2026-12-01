package com.muyuchat.mca.agent.extensions.skills

import java.io.File
import java.io.FileInputStream

/**
 * [AgentSkillTreeDocument] 的**本地目录**实现。
 *
 * ## 为什么需要它
 *
 * 技能导入有两条现成通道，但都要求用户从系统文件选择器挑东西：
 * - `AgentSkillAdminService.importTree(source: AgentDocumentRef)` → SAF 树
 * - `AgentSkillAdminService.importZip(...)` → SAF 文件
 *
 * 而"从一次运行自动提炼技能"的产物是**我们自己刚写在缓存目录里的一份 SKILL.md**，
 * 根本没有 SAF URI。为了不被 `ActivityResult` 往返绑住，这里把 `File` 目录适配成
 * 同一个 `AgentSkillTreeDocument` 抽象 —— 这样 `AgentSkillManager.installTree`
 * 的校验（路径安全、大小上限、节点类型）**全部照常生效**，不是绕过 importer 的后门。
 *
 * ## 与 SAF 实现的一处有意差别
 *
 * SAF 那边靠 `DocumentsContract` 提供 `documentId`；这里用**绝对路径**做 id。
 * 提炼产物本身就是我们自己在 `cacheDir` 下建的临时目录，路径天然唯一且可控，
 * 而且 `installTree` 完成后该目录会被删除，不存在 id 复用的风险。
 */
internal class FileSkillTreeDocument(file: File) : AgentSkillTreeDocument {

    private val root: File = file

    override val documentId: String get() = root.absolutePath

    override val displayName: String get() = root.name

    override val type: AgentSkillDocumentType
        get() = when {
            root.isDirectory -> AgentSkillDocumentType.DIRECTORY
            root.isFile -> AgentSkillDocumentType.FILE
            else -> AgentSkillDocumentType.OTHER
        }

    override val sizeBytes: Long get() = if (root.isFile) root.length() else 0L

    override fun children(): List<AgentSkillTreeDocument> =
        // 与 SAF 实现保持一致：目录项按名字排序，让导入过程可复现。
        root.listFiles()?.sortedBy { it.name }?.map(::FileSkillTreeDocument).orEmpty()

    override fun openStream(): java.io.InputStream = FileInputStream(root)
}
