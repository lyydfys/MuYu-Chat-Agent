package com.muyuchat.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The backup card may only echo status lines its own action produced; the app's global status
 * surface owns everything else (model errors, download notices, DSH failures).
 *
 * The criterion is provenance, not copy: the backup coordinator publishes a [BackupStatus] record
 * and the card trusts that record. The Chinese prefix test this replaced would have silently
 * dropped the whole line as soon as the producer was localized.
 */
class BackupStatusLineTest {

    @Test
    fun `backup action statuses are shown on the card`() {
        listOf(
            "备份已导出：12 行 / 7 张表（不含聊天正文与凭据）",
            "备份导出失败：无法写入所选位置。",
            "备份校验失败：备份文件过大",
            "可恢复：7 张表 / 12 行；本次只做校验，未改动现有数据",
            "无法恢复：备份版本不受支持：备份版本 2，当前只支持 1"
        ).forEach { message ->
            assertEquals(message.trim(), backupStatusLine(message, BackupStatus(message)))
        }
    }

    @Test
    fun `localized backup statuses stay visible`() {
        // The regression this pins: the old prefix list only matched Chinese, so the line vanished in
        // every other language. Provenance now decides and the copy is irrelevant.
        listOf(
            "Backup exported: 12 rows / 7 tables",
            "Backup export failed: cannot write to the chosen location.",
            "Restorable: 7 tables / 12 rows; verification only, existing data untouched"
        ).forEach { message ->
            assertEquals(message, backupStatusLine(message, BackupStatus(message)))
        }
    }

    @Test
    fun `unrelated statuses are not echoed by the backup card`() {
        listOf(
            null,
            "",
            "   ",
            "模型已加载",
            "诊断报告已导出",
            "本机 API 后台服务未就绪，请回到应用前台后重试。"
        ).forEach { message ->
            assertNull(message, backupStatusLine(message, null))
        }
    }

    @Test
    fun `a backup-looking sentence the owner did not publish stays hidden`() {
        // Text alone must never buy a line: a sentence carrying the old Chinese prefixes is still
        // hidden when the backup coordinator did not produce it.
        listOf(
            "备份已导出：0 行 / 7 张表",
            "无法恢复：备份版本不受支持",
            "可恢复：7 张表",
            "Backup exported: 0 rows / 7 tables"
        ).forEach { message ->
            assertNull(message, backupStatusLine(message, null))
        }
    }

    @Test
    fun `a stale record is not echoed after another status replaces it`() {
        val record = BackupStatus("备份已导出：0 行 / 7 张表")
        assertNull(backupStatusLine("模型已加载", record))
        assertNull(backupStatusLine("", record))
        assertNull(backupStatusLine(null, record))
    }

    @Test
    fun `surrounding whitespace does not hide a backup status`() {
        assertEquals(
            "备份已导出：0 行 / 7 张表",
            backupStatusLine("  备份已导出：0 行 / 7 张表  ", BackupStatus("备份已导出：0 行 / 7 张表"))
        )
    }
}
