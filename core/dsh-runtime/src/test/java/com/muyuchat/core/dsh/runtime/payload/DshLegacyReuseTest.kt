package com.muyuchat.core.dsh.runtime.payload

import com.muyuchat.core.dsh.runtime.config.DshRuntimeConfig
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DshLegacyReuseTest {
    @get:Rule val temp = TemporaryFolder()

    private val config by lazy { DshRuntimeConfig(temp.newFolder("dsh")) }
    private val assets = File("src/main/assets")
    private val old by lazy { DshPayloadManifest.parse(File(assets, "dsh-legacy/v070.json").readText()) }

    private fun store(legacy: DshPayloadManifest, host: DshPayloadManifest) = DshComponentStore(
        config, File(temp.root, "components"),
        { path ->
            when (path) {
                "dsh-legacy/v070.json" -> legacy.toJson().byteInputStream()
                "dsh/MANIFEST.json" -> host.toJson().byteInputStream()
                else -> error("Unexpected archive access: $path")
            }
        },
        { false }
    )

    private fun mark(manifest: DshPayloadManifest) {
        config.payloadMarkerFile.writeText(DshPayloadMarker(
            manifest.manifestVersion, manifest.payloadVersion, manifest.archiveSha256, manifest.fileCount, 123L
        ).toJson())
    }

    @Test fun oldOfficialIdentityIsPinned() {
        assertEquals("dsh-0.3.0-rc.3+mca-android-tools", old.payloadVersion)
        assertEquals("8de27f26d7cd24e46f55d0a4980e5714a91277a63bbb52573c7124626a9124f4", old.archiveSha256)
        assertEquals(42547L, old.fileCount)
        assertEquals(11, old.criticalFiles.size)
    }

    @Test fun reuseIsOfflineAndRejectsTamperingOrIncompatibleNode() {
        val bytes = "kernel".toByteArray()
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val legacy = old.copy(criticalFiles = listOf(DshPayloadCriticalFile(old.kernelEntry, bytes.size.toLong(), sha)))
        val host = legacy.copy(payloadVersion = "new", archiveSha256 = "0".repeat(64))
        val store = store(legacy, host)
        assertFalse(store.installed())
        config.runtimeLibraryDir().mkdirs()
        config.kernelEntry().parentFile!!.mkdirs()
        config.kernelEntry().writeBytes(bytes)
        mark(legacy)
        assertEquals(legacy.payloadVersion, store.installedManifest()?.payloadVersion)
        assertTrue((DshPayloadInstaller(config, store.source()).ensureInstalled() as DshPayloadInstallResult.Installed).reused)
        assertFalse(store(legacy, host.copy(nodeSha256 = "1".repeat(64))).installed())
        mark(legacy.copy(fileCount = 1))
        assertFalse(store.installed())
        mark(legacy.copy(archiveSha256 = "3".repeat(64)))
        assertFalse(store.installed())
        mark(legacy)
        config.kernelEntry().writeText("broken")
        assertFalse(store.installed())
        config.kernelEntry().writeBytes(bytes)
        mark(host)
        assertEquals("new", store.installedManifest()?.payloadVersion)
    }

    @Test fun previousReleaseArchiveReusesAllCriticalFilesWithoutBundledZip() {
        val path = System.getenv("MCA_DSH_LEGACY_APK")
        org.junit.Assume.assumeTrue("Requires the original v0.7.0 release", !path.isNullOrBlank())
        val archive = temp.newFile("original.zip")
        ZipFile(File(requireNotNull(path))).use { apk ->
            assertArrayEquals(File(assets, "dsh-legacy/v070.json").readBytes(),
                apk.getInputStream(apk.getEntry("assets/dsh/MANIFEST.json")).use { it.readBytes() })
            apk.getInputStream(apk.getEntry("assets/dsh/payload.zip")).use { input ->
                archive.outputStream().use { input.copyTo(it) }
            }
        }
        val runtime = DshComponentStore(config, File(temp.root, "components"), { name ->
            check(name != "dsh/payload.zip")
            File(assets, name).inputStream()
        }, { false })
        val installer = DshPayloadInstaller(config, runtime.source())
        assertEquals(old.archiveSha256, installer.sha256(archive))
        ZipFile(archive).use { payload ->
            assertEquals(old.fileCount, payload.size().toLong())
            for (file in old.criticalFiles) {
                val target = File(config.payloadDir, file.path)
                target.parentFile!!.mkdirs()
                payload.getInputStream(payload.getEntry(file.path)).use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
            }
        }
        mark(old)
        val marker = config.payloadMarkerFile.readText()
        val files = listOf("home/sessions/history", "home/config/preferences", "workspace/document").map {
            File(config.dataRoot, it).apply { parentFile!!.mkdirs(); writeText("unchanged") }
        }
        assertEquals(old.payloadVersion, runtime.installedManifest()?.payloadVersion)
        val result = DshPayloadInstaller(config, runtime.source()).ensureInstalled()
        assertTrue(result is DshPayloadInstallResult.Installed && result.reused)
        assertEquals(marker, config.payloadMarkerFile.readText())
        assertTrue(files.all { it.readText() == "unchanged" })
        assertNull(runtime.source().openArchive())
        File(config.payloadDir, old.criticalFiles.last().path).delete()
        assertFalse(runtime.installed())
    }
}
