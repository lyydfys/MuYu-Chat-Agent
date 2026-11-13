package com.muyuchat.core.dsh.runtime.process

import java.io.File
import java.io.IOException

/**
 * Installs an MCA-authored DSH package (a small file tree, not a single file) into the profile's `node_modules`.
 *
 * Why this exists as its own type instead of a third copy of the seam installers: the two existing installers
 * ([DshMobileSeamInstaller], [DshTerminalSeamInstaller]) each write ONE generated module plus a manifest and own their
 * overlay row. A tool package is a directory - entry module, its runtime imports, and a generated contract module - and its
 * overlay row is composed elsewhere. So the only shared responsibility here is: copy a reviewed asset tree to the exact
 * place the loader resolves it from, atomically, and report a typed state.
 *
 * Why the profile path rather than the payload tree: the payload is hash-verified and replaced on upgrade (hard-lock 11,
 * DshPayloadManifest). Writing inside it would break verification and be lost on the next closure upgrade. The loader
 * resolves a bare package name through `profiles/web/node_modules`, which the seeder already owns, so MCA contributes
 * files there and never touches official bytes.
 *
 * Why every file is written through a temp-and-rename: the loader may read the tree while a generation starts. A half
 * written package is worse than a missing one, because a missing one is skipped visibly while a partial one imports
 * halfway and fails inside `apply`.
 */
class DshToolPackageInstaller(
    private val homeDir: File,
    private val clock: () -> Long = System::currentTimeMillis
) {

    /** Result of one install attempt. Never throws: every failure is a typed state. */
    sealed interface State {
        data class Active(
            val packageSpecifier: String,
            val relativePath: String,
            val fileCount: Int,
            val bytes: Int,
            val atMillis: Long
        ) : State

        data class Pending(val code: SkipCode, val detail: String) : State

        data class Failed(val code: FailureCode, val detail: String) : State
    }

    enum class SkipCode {
        /** The DSH home has not been seeded yet; a later pass retries. */
        HOME_NOT_SEEDED,

        /** The profile root does not exist, so there is nowhere to resolve a package from. */
        PROFILE_MISSING,

        /** The caller supplied no files; refusing rather than creating an empty package. */
        NOTHING_TO_INSTALL
    }

    enum class FailureCode {
        /** A file could not be written; the reason names which one. */
        WRITE_FAILED,

        /** The asset could not be read; the reason names which one. */
        ASSET_UNREADABLE
    }

    /**
     * Writes `files` into `profiles/web/node_modules/<specifier>`.
     *
     * [readAsset] maps a package-relative path to its bytes, or null when the asset is absent. It is injected so this
     * class stays free of an Android `AssetManager` dependency and remains unit testable on the JVM.
     */
    fun install(specifier: String, files: List<String>, readAsset: (String) -> ByteArray?): State {
        val profileRoot = File(File(homeDir, PROFILE_ROOT_RELATIVE), PROFILE_FILE_NAME)
        if (!homeDir.isDirectory) {
            return State.Pending(SkipCode.HOME_NOT_SEEDED, "the DSH home does not exist yet")
        }
        if (!profileRoot.isFile) {
            return State.Pending(
                SkipCode.PROFILE_MISSING,
                "the DSH home has no $PROFILE_ROOT_RELATIVE/$PROFILE_FILE_NAME yet"
            )
        }
        if (files.isEmpty()) {
            return State.Pending(SkipCode.NOTHING_TO_INSTALL, "no files to install for $specifier")
        }

        val targetRoot = File(File(homeDir, NODE_MODULES_RELATIVE), specifier)
        var written = 0
        var bytes = 0
        for (relative in files) {
            val data = readAsset(relative)
                ?: return State.Failed(
                    FailureCode.ASSET_UNREADABLE,
                    "the packaged asset for $specifier/$relative is missing"
                )
            val target = File(targetRoot, relative)
            if (!writeAtomically(target, data)) {
                return State.Failed(
                    FailureCode.WRITE_FAILED,
                    "cannot write ${relativePath(target)}"
                )
            }
            written += 1
            bytes += data.size
        }

        return State.Active(
            packageSpecifier = specifier,
            relativePath = relativePath(targetRoot),
            fileCount = written,
            bytes = bytes,
            atMillis = clock()
        )
    }

    private fun writeAtomically(target: File, data: ByteArray): Boolean {
        val parent = target.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs()) return false
        val temporary = File(parent, target.name + ".mca-tmp")
        return try {
            temporary.writeBytes(data)
            // Rename onto the destination so a reader never observes a partially written file.
            if (!temporary.renameTo(target)) {
                target.delete()
                temporary.renameTo(target)
            } else {
                true
            }
        } catch (failure: IOException) {
            temporary.delete()
            false
        } finally {
            temporary.delete()
        }
    }

    /**
     * Path relative to the DSH home, always `/`-joined.
     *
     * Separators are normalised because every other path this project records - overlay rows, payload paths, diagnostics -
     * uses `/`. A platform-native separator here would make one state record unreadable against the file it describes and
     * would break exact-match assertions that quote such a path.
     */
    fun relativePath(file: File): String {
        val home = homeDir.absolutePath.replace('\\', '/').trimEnd('/')
        val path = file.absolutePath.replace('\\', '/')
        return if (path.startsWith(home)) path.removePrefix(home).trimStart('/') else path
    }

    /** Where a package's files live once installed. */
    fun packageDir(specifier: String): File = File(File(homeDir, NODE_MODULES_RELATIVE), specifier)

    companion object {
        /** The loader resolves bare package names through this directory. */
        const val NODE_MODULES_RELATIVE = "profiles/web/node_modules"

        /** Presence of this file is what makes the profile resolvable at all. */
        const val PROFILE_ROOT_RELATIVE = "profiles/web"

        const val PROFILE_FILE_NAME = "cordis.yml"
    }
}
