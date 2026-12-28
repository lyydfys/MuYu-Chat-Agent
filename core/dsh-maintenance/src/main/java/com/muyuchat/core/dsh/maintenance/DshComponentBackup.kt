package com.muyuchat.core.dsh.maintenance

import java.io.File
import java.nio.file.Files
import java.util.UUID

/** Reuse the console's archive format and exclusions under the caller's exclusive maintenance lease. */
object DshComponentBackup {
    fun create(dataRoot: File): File? {
        val home = File(dataRoot, "home")
        if (!home.exists()) return null
        check(home.isDirectory && !Files.isSymbolicLink(home.toPath()) &&
            !Files.isSymbolicLink(dataRoot.toPath())) { "DSH 数据目录不可用，已保留原版本" }
        val selection = DshBackupPlanner().plan(listOf(DshBackupSource(home, "home")))
        check(selection.failure == null && selection.skipped.none { it.reason == DshBackupSkipReason.LIMIT }) {
            "DSH 备份超出限制，已保留原版本"
        }
        if (selection.entries.isEmpty()) return null
        val maintenance = File(dataRoot, "maintenance")
        val backups = File(maintenance, "backups")
        check(!Files.isSymbolicLink(maintenance.toPath()) && !Files.isSymbolicLink(backups.toPath()) &&
            (backups.isDirectory || backups.mkdirs())) { "无法创建备份目录，已保留原版本" }
        val output = File(backups, "component-${UUID.randomUUID()}.zip")
        val result = DshBackupWriter().write(selection, output, note = "Before DSH component switch")
        check(result is DshBackupWriteResult.Created) { "组件切换前备份失败，已保留原版本" }
        if (DshBackupValidator().validate(output, maintenance) !is DshBackupValidation.Valid) {
            output.delete()
            error("组件切换前备份校验失败，已保留原版本")
        }
        return output
    }
}
