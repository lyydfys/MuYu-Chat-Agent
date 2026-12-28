package com.muyuchat.core.dsh.maintenance

import java.io.File
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DshComponentBackupTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun switchBackupPreservesSessionsAndExcludesSecretsAndBinaries() {
        val root = temp.root
        assertNull(DshComponentBackup.create(root))
        val files = listOf("sessions/turn.json", "config/preferences.json", ".credentials.yaml",
            "node_modules/pkg/main.js", "plugin/lib.so")
        for (path in files) File(root, "home/$path").apply { parentFile!!.mkdirs(); writeText("{}") }
        val archive = requireNotNull(DshComponentBackup.create(root))
        ZipFile(archive).use { zip ->
            assertNotNull(zip.getEntry("home/sessions/turn.json"))
            assertNotNull(zip.getEntry("home/config/preferences.json"))
            files.drop(2).forEach { assertNull(zip.getEntry("home/$it")) }
        }
        files.forEach { assertEquals("{}", File(root, "home/$it").readText()) }
    }
}
