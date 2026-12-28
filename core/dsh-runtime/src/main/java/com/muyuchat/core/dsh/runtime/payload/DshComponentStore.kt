package com.muyuchat.core.dsh.runtime.payload

import android.content.Context
import com.muyuchat.core.dsh.runtime.config.DshRuntimeConfig
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/** Immutable signed packages, shared by the UI and :dsh. Only the component owner publishes a selection. */
class DshComponentStore internal constructor(
    private val config: DshRuntimeConfig,
    private val root: File,
    private val openAsset: (String) -> InputStream,
    private val bundled: () -> Boolean
) {
    constructor(context: Context) : this(
        DshRuntimeConfig(File(context.filesDir, "dsh")),
        File(context.noBackupFilesDir, "dsh-components"),
        context.applicationContext.assets::open,
        { context.applicationContext.assets.list("dsh")?.contains("payload.zip") == true }
    )

    private val key by lazy { openAsset("dsh-release.der").use { it.readBytes() } }
    private val baseline by lazy { openAsset(config.manifestAsset).bufferedReader().use { it.readText() } }
    val host by lazy { DshPayloadManifest.parse(baseline) }
    // Only trust manifests shipped in the signed APK. Never construct one from the writable marker.
    private val legacy by lazy {
        val json = openAsset("dsh-legacy/v070.json").bufferedReader().use { it.readText() }
        val old = DshPayloadManifest.parse(json)
        if (old.nodeSha256 == host.nodeSha256 && old.nodeLibraryName == host.nodeLibraryName &&
            old.nodeSize == host.nodeSize && old.kernelEntry == host.kernelEntry &&
            old.runtimeLibraryDir == host.runtimeLibraryDir && old.archiveAsset == host.archiveAsset
        ) old to json else null
    }
    private val pointer = File(root, "selected")
    private val validId = Regex("[0-9a-f]{64}")

    fun read(stream: InputStream) = DshComponent.read(stream, key, host)

    private val pending = File(root, "selected.tmp")

    private fun ids(): List<String> {
        // Recover a process death between installer marker publication and the selector rename.
        if (pending.isFile) {
            val recovered = runCatching {
                val next = pending.readLines().filter { validId.matches(it) }.take(2)
                val candidate = resolve(next.firstOrNull()) ?: return@runCatching null
                val marker = DshPayloadMarker.parse(config.payloadMarkerFile.readText())
                next.takeIf { marker.matches(candidate.manifest) }
            }.getOrNull()
            if (recovered != null) return recovered
        }
        return if (pointer.isFile) pointer.readLines().filter { validId.matches(it) }.take(2) else emptyList()
    }

    private fun archive(id: String) = File(root, "$id.mcadsh")

    fun partial() = File(root, "download.part").also { ensureRoot() }
    fun importing() = File(root, "import.tmp").also { ensureRoot() }

    private fun ensureRoot() {
        require(!Files.isSymbolicLink(root.toPath()) && (root.isDirectory || root.mkdirs()))
    }

    private fun resolve(id: String?): DshComponent? = id?.let {
        runCatching {
            val file = archive(it)
            require(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS))
            file.inputStream().use(::read).also { item -> require(item.id == id && item.bytes == file.length()) }
        }.getOrNull()
    }

    fun current() = resolve(ids().firstOrNull())
    fun previous() = resolve(ids().getOrNull(1))

    private fun marker(): DshPayloadMarker? = runCatching {
        val file = config.payloadMarkerFile
        if (Files.isSymbolicLink(config.dataRoot.toPath()) ||
            !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) ||
            file.length() !in 1..16384L
        ) return null
        DshPayloadMarker.parse(file.readText())
    }.getOrNull()

    private fun installedLegacy(): Pair<DshPayloadManifest, String>? {
        val installed = marker() ?: return null
        if (installed.matches(host)) return null
        return legacy?.takeIf { installed.matches(it.first) }
    }

    /** Read-only check for the workspace. The host checks again under its install lock. */
    fun installedManifest(): DshPayloadManifest? {
        val item = current()
        val manifest = item?.manifest ?: installedLegacy()?.first ?: host
        return DshPayloadInstaller(config, source(item)).verifiedInstallation(manifest)?.manifest
    }

    fun installed(): Boolean = installedManifest() != null

    fun needsMigrationBackup(item: DshComponent): Boolean =
        marker()?.archiveSha256?.let { it != item.manifest.archiveSha256 } == true

    fun hasBundledArchive(): Boolean = bundled()

    fun source(item: DshComponent? = current()): DshPayloadSource = object : DshPayloadSource {
        // A user-selected, verified update always wins over a legacy marker.
        private val inherited = if (item == null) installedLegacy() else null
        override val description = "DSH " + (item?.id ?: inherited?.first?.payloadVersion ?: "APK")
        override fun openManifest() = (item?.manifestJson ?: inherited?.second ?: baseline).byteInputStream()
        override fun openArchive(): InputStream? {
            if (inherited != null) return null
            if (item == null) return runCatching { openAsset(host.archiveAsset) }.getOrNull()
            val stream = archive(item.id).inputStream().buffered()
            try {
                DataInputStream(stream).readFully(ByteArray(item.headerBytes))
                return stream
            } catch (error: Exception) {
                stream.close()
                throw error
            }
        }
    }

    /** The caller has verified the temporary file and holds the production start gate. */
    fun install(item: DshComponent, incoming: File? = null) {
        ensureRoot()
        val file = archive(item.id)
        if (incoming != null) {
            require(incoming == partial() || incoming == importing())
            replace(incoming, file)
        } else item.verify(file)
        val retained = (listOf(item.id) + ids()).distinct().take(2)
        val tmp = pending
        tmp.outputStream().use { it.write(retained.joinToString("\n").toByteArray()); it.fd.sync() }
        when (DshPayloadInstaller(config, source(item)).ensureInstalled()) {
            is DshPayloadInstallResult.Installed -> replace(tmp, pointer)
            else -> {
                tmp.delete()
                if (item.id !in ids()) file.delete()
                error("组件安装失败，请检查可用空间并重试")
            }
        }
        clean(retained)
    }

    private fun replace(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun clean(retained: List<String>) {
        root.listFiles()?.filter { it.extension == "mcadsh" && validId.matches(it.nameWithoutExtension) &&
            it.nameWithoutExtension !in retained }?.forEach { it.delete() }
    }

    fun uninstall() {
        DshPayloadInstaller(config, source()).removeInstalled()
        Files.deleteIfExists(pending.toPath())
        Files.deleteIfExists(pointer.toPath())
        clean(emptyList())
        partial().delete()
        importing().delete()
    }
}
