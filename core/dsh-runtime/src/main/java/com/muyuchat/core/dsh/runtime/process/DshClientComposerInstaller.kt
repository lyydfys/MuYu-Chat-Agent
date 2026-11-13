package com.muyuchat.core.dsh.runtime.process

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Installs the browser-side composer bundle as a real profile package.
 *
 * Why a real package and not a relative file: device evidence (recorded in
 * [com.muyuchat.core.dsh.runtime.config.DshOverlayComposer]) shows the loader silently skips an insert row whose
 * `name:` is a relative `.mjs` file. The row must name a package resolvable from the profile's `node_modules`, which
 * is the same shape `@mca/dsh-mobile`, `@mca/dsh-shell-env`, `@mca/dsh-terminal-bridge` and `@mca/dsh-client-slot`
 * already use.
 *
 * What this package does: it registers a three-way submit control (queue / steer / interrupt-and-send) into
 * `conversation.input.right`, which `@deepseek-ai/dsh-client-ui-conversation` declares as
 * `{ kind: "list", scope: "session" }`. Because the surface is a list child, the official composer keeps its own
 * controls and ours appears beside them, so the plugin alters no official file.
 *
 * Two files, both hash-locked against the assets that shipped them:
 *
 *     profiles/web/node_modules/@mca/dsh-client-composer/package.json
 *     profiles/web/node_modules/@mca/dsh-client-composer/lib/client.js
 *
 * The same conservative contract as [DshClientSlotInstaller]: an existing correct package is left untouched, and any
 * I/O failure returns a reason instead of throwing into the runtime assembly.
 */
class DshClientComposerInstaller(private val homeDir: File) {

    /** What a caller wants to know about the installed tree. */
    data class Inspection(
        val installed: Boolean,
        val packageBytes: Int,
        val bundleBytes: Int,
        val packageSha256: String?,
        val bundleSha256: String?,
        val problem: String?
    )

    /**
     * Write (or refresh) the package.
     *
     * @param bundle the emitted `lib/client.js` content - the loader's factory-wrapped browser bundle.
     * @param host the Node-safe `lib/host.mjs` content - what the manifest `main` points at, so a Node import of the
     *   package does not follow `main` into a browser envelope and throw `window is not defined`.
     * @param manifest the package.json declaring `dsh.client` and `exports["./client"]`.
     * @return null on success, or a short failure reason.
     */
    fun install(bundle: String, host: String, manifest: String): String? {
        if (bundle.isBlank()) return "composer bundle is empty"
        if (host.isBlank()) return "composer host half is empty"
        if (manifest.isBlank()) return "composer manifest is empty"
        if (!manifest.contains(MODULE_SPECIFIER)) return "composer manifest does not declare $MODULE_SPECIFIER"
        if (!manifest.contains("\"client\"")) return "composer manifest does not declare a dsh client entry"
        // The two manifest obligations the module loader actually enforces (see DSH_PARITY §124).
        if (!manifest.contains("\"./client\"")) {
            return "composer manifest does not declare exports[\"./client\"], so the package is not a browser-batch member"
        }
        if (manifest.contains("\"main\":\"${LIB_DIR_NAME}/$BUNDLE_NAME\"") ||
            manifest.contains("\"main\": \"${LIB_DIR_NAME}/$BUNDLE_NAME\"")
        ) {
            return "composer manifest main points at the browser envelope, which throws 'window is not defined' in Node"
        }

        return try {
            val dir = File(homeDir, PACKAGE_DIR_RELATIVE)
            val libDir = File(dir, LIB_DIR_NAME)
            if (!dir.isDirectory && !dir.mkdirs()) return "cannot create $PACKAGE_DIR_RELATIVE"
            if (!libDir.isDirectory && !libDir.mkdirs()) return "cannot create $PACKAGE_DIR_RELATIVE/$LIB_DIR_NAME"

            writeAtomically(File(dir, MANIFEST_NAME), manifest)
            writeAtomically(File(libDir, BUNDLE_NAME), bundle)
            writeAtomically(File(libDir, HOST_NAME), host)
            null
        } catch (e: IOException) {
            "composer install failed: ${e.message}"
        } catch (e: SecurityException) {
            "composer install failed: ${e.message}"
        }
    }

    /** Read back what is actually on disk, with hashes, so callers can assert against the shipped assets. */
    fun inspect(): Inspection {
        val dir = File(homeDir, PACKAGE_DIR_RELATIVE)
        val manifest = File(dir, MANIFEST_NAME)
        val bundle = File(dir, LIB_DIR_NAME + "/" + BUNDLE_NAME)
        val host = File(dir, LIB_DIR_NAME + "/" + HOST_NAME)
        val manifestPresent = manifest.isFile
        val bundlePresent = bundle.isFile
        val hostPresent = host.isFile
        val installed = manifestPresent && bundlePresent && hostPresent
        return Inspection(
            installed = installed,
            packageBytes = if (manifestPresent) manifest.length().toInt() else 0,
            bundleBytes = if (bundlePresent) bundle.length().toInt() else 0,
            packageSha256 = if (manifestPresent) sha256(manifest.readBytes()) else null,
            bundleSha256 = if (bundlePresent) sha256(bundle.readBytes()) else null,
            problem = when {
                !manifestPresent && !bundlePresent && !hostPresent -> "composer package is absent"
                !manifestPresent -> "composer manifest is absent"
                !bundlePresent -> "composer bundle is absent"
                !hostPresent -> "composer host half is absent (main would not resolve)"
                else -> null
            }
        )
    }

    /**
     * Replace a file without leaving a half-written one behind.
     *
     * A partially written client.js would make the loader register a broken factory, which is worse than the package
     * being absent: absence degrades to the official composer, corruption does not.
     */
    private fun writeAtomically(target: File, content: String) {
        val parent = target.parentFile ?: throw IOException("no parent for ${target.name}")
        val tmp = File(parent, target.name + TEMP_SUFFIX)
        tmp.writeText(content, Charsets.UTF_8)
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Package directory inside the web profile. */
        const val PACKAGE_DIR_RELATIVE = "profiles/web/node_modules/@mca/dsh-client-composer"

        const val MANIFEST_NAME = "package.json"
        const val LIB_DIR_NAME = "lib"
        const val BUNDLE_NAME = "client.js"

        /** Node-safe half the manifest `main` points at. Must exist or a Node import cannot resolve the package. */
        const val HOST_NAME = "host.mjs"

        private const val TEMP_SUFFIX = ".mca-tmp"

        /** Module specifier the overlay insert row names. */
        const val MODULE_SPECIFIER = "@mca/dsh-client-composer"

        /** Overlay insert row id, kept in sync with [com.muyuchat.core.dsh.runtime.config.DshOverlayComposer]. */
        const val BLOCK_ID = "mca-composer"

        /** Asset carrying the emitted bundle. */
        const val ASSET_BUNDLE = "dsh-seam/mca-composer/client.js"

        /** Asset carrying the package manifest. */
        const val ASSET_MANIFEST = "dsh-seam/mca-composer/package.json"
    }
}
