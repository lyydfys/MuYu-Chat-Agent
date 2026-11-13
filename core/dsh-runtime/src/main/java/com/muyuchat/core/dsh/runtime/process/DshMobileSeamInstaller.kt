package com.muyuchat.core.dsh.runtime.process

import com.muyuchat.core.dsh.runtime.config.DshMobilePluginManifest
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Typed state of the home-level JS seam that adds MCA's mobile adaptation to the official Web UI.
 *
 * The seam is two files plus one overlay row, so [Active] is a claim about three real artifacts on
 * disk. A written plugin whose overlay row is missing would never be imported by the loader, so
 * that state is never reported as active.
 */
sealed interface DshMobileSeamState {

    /** Bounded, secret-free one-line fact for the console/diagnostics projection. */
    val summary: String

    /** Plugin files and the overlay insert row are in place for the next Node boot. */
    data class Active(
        val pluginRelativePath: String,
        val sha256: String,
        /** The exact `name:` specifier written into the overlay row. */
        val moduleSpecifier: String,
        val atMillis: Long
    ) : DshMobileSeamState {
        override val summary: String get() = "mobile=active sha=${sha256.take(12)}"
    }

    /** A precondition of the seeded home is missing; nothing unsafe was written. */
    data class Pending(val code: SkipCode, val detail: String) : DshMobileSeamState {
        override val summary: String get() = "mobile=pending(${code.name})"
    }

    /** A write or read failed; previously installed artifacts are left as they were. */
    data class Failed(val code: FailureCode, val detail: String) : DshMobileSeamState {
        override val summary: String get() = "mobile=failed(${code.name})"
    }

    /** Why the seam is not active yet. None of these is an error. */
    enum class SkipCode {
        /** `$DSH_HOME` does not exist (first run); the seeder has not created it yet. */
        HOME_NOT_SEEDED,

        /** The home exists but the seeded profile template is missing. */
        PROFILE_MISSING,

        /** The MCA overlay does not exist yet; the seeder owns creating it. */
        OVERLAY_MISSING,

        /** Inspection only: the plugin files are not installed in the home. */
        PLUGIN_MISSING,

        /** Inspection only: installed bytes differ from this build's assets. */
        SOURCE_STALE
    }

    enum class FailureCode {
        /** An asset is empty, oversized, or not the expected shape. */
        SOURCE_REJECTED,

        /** A plugin file could not be written atomically. */
        PLUGIN_WRITE_FAILED,

        /** The overlay exists but cannot be read. */
        OVERLAY_UNREADABLE,

        /** The owned overlay block could not be written. */
        OVERLAY_WRITE_FAILED
    }
}

/**
 * Installs MCA's mobile adaptation as a home-level Cordis plugin in the official DSH home.
 *
 * Why a home-level plugin and not a payload edit: the payload tree is hash-verified and replaced on
 * every payload upgrade, so anything written inside it is lost and would also break verification.
 * The official loader already imports patch rows from the seeded home `cordis.patch.yml`, and the
 * official `@deepseek-ai/dsh-host-webserver` exposes `tapIndex`/`webserver-index-inject`, which is
 * the documented way an additional package contributes markup to the served index. The seam
 * therefore ships as a dependency-free `.mjs` file below the profile plus one `- insert:` row that
 * names it by package specifier.
 *
 * Specifier form was learned from the terminal seam (see [DshTerminalSeamInstaller]): a relative
 * `./`-prefixed row is resolved against `DSH_HOME`, not the profile, so the plugin ships at
 * `profiles/web/node_modules/@mca/dsh-mobile/` and the row names the bare package name.
 *
 * Overlay ownership: [DshGatewayConfigSeeder] owns every MCA platform row and rewrites them per
 * host generation; this installer owns exactly one self-identified `- insert:` block and never
 * creates the overlay, never rewrites another block, and is idempotent (a second install replaces
 * only its own block, byte-for-byte identical output).
 *
 * Data-loss guard: nothing is written until `profiles/web/cordis.yml` proves the home is seeded.
 *
 * Android-free on purpose: the App composition reads the two assets and passes their text, so the
 * whole policy is unit tested on the JVM.
 */
class DshMobileSeamInstaller(
    private val homeDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * When true the owned insert row is written with `disabled: true`, so the official loader skips the MCA mobile
     * adaptation entirely and the page is the official one. This is the switch A-line acceptance asks for
     * ("关掉 MCA 插件 → 官方原样"); the plugin FILES are still written, because the flag is what turns them off and a
     * later generation can flip it back without reinstalling.
     */
    private val disabled: Boolean = false
) {

    /**
     * Writes both plugin files and the owned overlay row.
     *
     * Idempotent; safe to call once per host generation. Never throws: every failure is a typed
     * [DshMobileSeamState.Failed] and previously installed files are left untouched.
     */
    fun install(mobileJs: String, mobileCss: String): DshMobileSeamState {
        if (!isMobileSource(mobileJs) || mobileCss.isBlank()) {
            return DshMobileSeamState.Failed(
                DshMobileSeamState.FailureCode.SOURCE_REJECTED,
                "the mobile adaptation assets are empty or are not the expected shape"
            )
        }
        val indexMjs = DshMobilePluginManifest.indexMjs(mobileJs, mobileCss)
        val indexBytes = indexMjs.toByteArray(Charsets.UTF_8)
        if (indexBytes.size > MAX_SOURCE_BYTES) {
            return DshMobileSeamState.Failed(
                DshMobileSeamState.FailureCode.SOURCE_REJECTED,
                "the generated plugin is ${indexBytes.size} bytes (limit $MAX_SOURCE_BYTES)"
            )
        }
        readiness()?.let { return it }
        val overlay = File(homeDir, OVERLAY_NAME)
        if (!overlay.isFile) {
            // The seeder owns overlay creation. Adding only our row would boot a patch layer
            // without the MCA platform rows and the shell provider.
            return DshMobileSeamState.Pending(
                DshMobileSeamState.SkipCode.OVERLAY_MISSING,
                "the seeded home has no $OVERLAY_NAME yet"
            )
        }
        if (!writeAtomically(pluginFile(), indexBytes)) {
            return DshMobileSeamState.Failed(
                DshMobileSeamState.FailureCode.PLUGIN_WRITE_FAILED,
                "cannot write ${relative(pluginFile())}"
            )
        }
        // The loader resolves a bare package name through this manifest.
        val manifest = DshMobilePluginManifest.packageJson().toByteArray(Charsets.UTF_8)
        if (!writeAtomically(packageJsonFile(), manifest)) {
            return DshMobileSeamState.Failed(
                DshMobileSeamState.FailureCode.PLUGIN_WRITE_FAILED,
                "cannot write ${relative(packageJsonFile())}"
            )
        }
        val previous = runCatching { overlay.readText(Charsets.UTF_8) }.getOrNull()
            ?: return DshMobileSeamState.Failed(
                DshMobileSeamState.FailureCode.OVERLAY_UNREADABLE,
                "cannot read $OVERLAY_NAME (the plugin files were written)"
            )
        val merged = withOwnedBlock(previous, block())
        if (!writeAtomically(overlay, merged.toByteArray(Charsets.UTF_8))) {
            return DshMobileSeamState.Failed(
                DshMobileSeamState.FailureCode.OVERLAY_WRITE_FAILED,
                "cannot write the $OVERLAY_NAME insert row (the plugin files were written)"
            )
        }
        return DshMobileSeamState.Active(
            pluginRelativePath = relative(pluginFile()),
            sha256 = sha256Hex(indexBytes),
            moduleSpecifier = moduleSpecifier(),
            atMillis = clock()
        )
    }

    /** Read-only check of the same three artifacts; performs no write. */
    fun inspect(mobileJs: String, mobileCss: String): DshMobileSeamState {
        if (!isMobileSource(mobileJs) || mobileCss.isBlank()) {
            return DshMobileSeamState.Failed(
                DshMobileSeamState.FailureCode.SOURCE_REJECTED,
                "the mobile adaptation assets are empty or are not the expected shape"
            )
        }
        readiness()?.let { return it }
        val expected = sha256Hex(DshMobilePluginManifest.indexMjs(mobileJs, mobileCss).toByteArray(Charsets.UTF_8))
        val installed = runCatching { sha256Hex(pluginFile().readBytes()) }.getOrNull()
            ?: return DshMobileSeamState.Pending(
                DshMobileSeamState.SkipCode.PLUGIN_MISSING,
                "the mobile adaptation plugin is not installed"
            )
        if (installed != expected) {
            return DshMobileSeamState.Pending(
                DshMobileSeamState.SkipCode.SOURCE_STALE,
                "the installed mobile adaptation plugin differs from this build's assets"
            )
        }
        if (!packageJsonFile().isFile) {
            return DshMobileSeamState.Pending(
                DshMobileSeamState.SkipCode.PLUGIN_MISSING,
                "the mobile adaptation package manifest is not installed"
            )
        }
        val overlay = File(homeDir, OVERLAY_NAME)
        val text: String = if (overlay.isFile) {
            runCatching { overlay.readText(Charsets.UTF_8) }.getOrNull()
        } else {
            null
        } ?: return DshMobileSeamState.Pending(
            DshMobileSeamState.SkipCode.OVERLAY_MISSING,
            "the seeded home has no $OVERLAY_NAME"
        )
        if (ownedBlockRange(text) == null) {
            return DshMobileSeamState.Pending(
                DshMobileSeamState.SkipCode.OVERLAY_MISSING,
                "the $OVERLAY_NAME has no $BLOCK_ID insert row"
            )
        }
        return DshMobileSeamState.Active(
            pluginRelativePath = relative(pluginFile()),
            sha256 = installed,
            moduleSpecifier = moduleSpecifier(),
            atMillis = clock()
        )
    }

    /** The exact overlay row this installer owns. Exposed so tests and diagnostics can assert it. */
    fun block(): String = buildString {
        appendLine("- insert:")
        appendLine("    # MCA-owned mobile adaptation seam ($BLOCK_ID). Regenerated per host generation;")
        appendLine("    # every other row in this file belongs to the seeder or to the user.")
        appendLine("    - id: $BLOCK_ID")
        appendLine("      name: '${moduleSpecifier()}'")
        // A-line acceptance requires "关掉 MCA 插件 → 官方原样": the official loader honours `disabled: true` on an
        // insert row (the live overlay already uses it for bash-sandbox and three others), so switching the seam off
        // is a row-level flag rather than a deletion. The flag is emitted INSIDE our own insert block, which is the
        // one block this installer rewrites each generation, so "off" cannot be overwritten by a later generation.
        if (disabled) appendLine("      disabled: true")
    }

    /** The module specifier the loader imports, resolved from the profile's node_modules. */
    fun moduleSpecifier(): String = MODULE_SPECIFIER

    fun pluginFile(): File = File(File(homeDir, SEAM_DIR_RELATIVE), SEAM_FILE_NAME)

    fun packageJsonFile(): File = File(pluginFile().parentFile, PACKAGE_FILE_NAME)

    private fun readiness(): DshMobileSeamState.Pending? {
        if (!homeDir.isDirectory) {
            return DshMobileSeamState.Pending(
                DshMobileSeamState.SkipCode.HOME_NOT_SEEDED,
                "the DSH home does not exist yet"
            )
        }
        if (!File(File(homeDir, PROFILE_ROOT_RELATIVE), PROFILE_ROOT_FILE).isFile) {
            return DshMobileSeamState.Pending(
                DshMobileSeamState.SkipCode.PROFILE_MISSING,
                "the DSH home has no $PROFILE_ROOT_RELATIVE/$PROFILE_ROOT_FILE yet"
            )
        }
        return null
    }

    /**
     * Replaces only this installer's `- insert:` block and keeps every other byte of the overlay.
     * Returns the append form when no owned block exists yet.
     */
    private fun withOwnedBlock(previous: String, block: String): String {
        val owned = ownedBlockRange(previous)
        if (owned != null) {
            val tail = previous.substring(owned.second)
            val separator = if (tail.isEmpty() || tail.startsWith("\n")) "" else "\n"
            return previous.substring(0, owned.first) + block + separator + tail
        }
        if (previous.isBlank()) return block
        return previous.trimEnd() + "\n\n" + block
    }

    /**
     * Half-open range of the single-row `- insert:` block this installer owns, or null.
     *
     * The scan mirrors the seeder's block rule (a top-level line starting with `- ` begins a
     * block). A block only counts as ours when it is an insert block, carries our id, and has no
     * other `- id:` row: the seeder's shared insert block is never matched, so it can never be
     * replaced by our single row.
     */
    private fun ownedBlockRange(text: String): Pair<Int, Int>? {
        for (block in blocks(text)) {
            if (!block.raw.startsWith("- insert:")) continue
            if (!block.raw.contains("id: $BLOCK_ID")) continue
            if (occurrences(block.raw, "- id:") != 1) continue
            return block.first to block.second
        }
        return null
    }

    private class Block(val first: Int, val second: Int, val raw: String)

    /** Top-level `- ` blocks with their half-open ranges; leading comments are not a block. */
    private fun blocks(text: String): List<Block> {
        val starts = ArrayList<Int>()
        var index = 0
        while (index < text.length) {
            val isBlockStart = index == 0 || text[index - 1] == '\n'
            if (isBlockStart && text.startsWith("- ", index)) starts += index
            val newline = text.indexOf('\n', index)
            if (newline < 0) break
            index = newline + 1
        }
        if (starts.isEmpty()) return emptyList()
        return starts.mapIndexed { position, from ->
            val to = if (position + 1 < starts.size) starts[position + 1] else text.length
            Block(from, to, text.substring(from, to))
        }
    }

    private fun occurrences(text: String, needle: String): Int {
        var count = 0
        var index = text.indexOf(needle)
        while (index >= 0) {
            count += 1
            index = text.indexOf(needle, index + needle.length)
        }
        return count
    }

    private fun writeAtomically(target: File, bytes: ByteArray): Boolean {
        val parent = target.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return false
        val temp = File(parent, ".${target.name}$TEMP_SUFFIX")
        return runCatching {
            FileOutputStream(temp).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            moveAtomically(temp, target)
            target.isFile
        }.getOrElse {
            runCatching { temp.delete() }
            false
        }
    }

    private fun moveAtomically(temp: File, target: File) {
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: UnsupportedOperationException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Home-relative, '/'-separated path for facts. Never an absolute app-private path in a log. */
    private fun relative(file: File): String = file.absolutePath
        .removePrefix(homeDir.absolutePath)
        .trimStart(File.separatorChar, '/')
        .replace(File.separatorChar, '/')

    /** Shape check only: the JS asset must be the adaptation script, not an arbitrary file. */
    private fun isMobileSource(mobileJs: String): Boolean =
        mobileJs.isNotBlank() &&
            mobileJs.contains("__mcaMobile") &&
            mobileJs.contains("visualViewport")

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (byte in digest) {
                val value = byte.toInt() and 0xFF
                append(HEX[value ushr 4])
                append(HEX[value and 0x0F])
            }
        }
    }

    companion object {
        /** Home-relative directory of the installed plugin, inside the seeded profile tree. */
        const val SEAM_DIR_RELATIVE = "profiles/web/node_modules/@mca/dsh-mobile"
        const val SEAM_FILE_NAME = "index.mjs"
        const val PACKAGE_FILE_NAME = "package.json"

        /** The `name:` the loader resolves against the profile `baseUrl`. Path-independent. */
        const val MODULE_SPECIFIER = "@mca/dsh-mobile"

        /** Stable id of the overlay insert row this installer owns. */
        const val BLOCK_ID = "mca-mobile"

        /** The MCA overlay the seeder owns; this installer only edits its own block in it. */
        const val OVERLAY_NAME = "cordis.patch.yml"

        /** Seeded profile anchors; their presence is the "home is really seeded" evidence. */
        const val PROFILE_ROOT_RELATIVE = "profiles/web"
        const val PROFILE_ROOT_FILE = "cordis.yml"

        const val MAX_SOURCE_BYTES = 512 * 1024

        private const val TEMP_SUFFIX = ".mca-tmp"
        private val HEX = "0123456789abcdef".toCharArray()
    }
}
