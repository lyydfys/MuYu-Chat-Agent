package com.muyuchat.core.dsh.runtime.process

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Installs the browser-side slot bundle as a real profile package.
 *
 * Why a real package and not a relative file: device evidence 2026-10-25 (recorded in
 * [com.muyuchat.core.dsh.runtime.config.DshOverlayComposer]) shows the loader **silently skips an insert row whose
 * `name:` is a relative `.mjs` file**. The row must name a package resolvable from the profile's `node_modules`,
 * which is the same shape `@mca/dsh-mobile`, `@mca/dsh-shell-env` and `@mca/dsh-terminal-bridge` already use.
 *
 * Why the bundle is inert: the browser half reads a contribution table from `window.__MCA_SLOT__`, published by the
 * host-side slot plugin. With no table it registers nothing and logs one warning (asserted by 14 bundle tests). So
 * installing this package changes no visible behaviour until some package declares `mcaDsh` - which is exactly the
 * "off means the official page" property the A-line requires.
 *
 * Two files, both hash-locked against the assets that shipped them:
 *
 *     profiles/web/node_modules/@mca/dsh-client-slot/package.json
 *     profiles/web/node_modules/@mca/dsh-client-slot/lib/client.js
 */
class DshClientSlotInstaller(private val homeDir: File) {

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
     * @param host the Node-safe `lib/host.mjs` content. The manifest `main` points here, so a Node import of the
     *   package does not follow `main` into the browser envelope and throw `window is not defined` (DSH_PARITY §123),
     *   and its absence would make the package unresolvable in Node.
     * @param manifest the package.json declaring `dsh.client` and `exports["./client"]`.
     * @return null on success, or a short failure reason.
     */
    fun install(bundle: String, host: String, manifest: String): String? {
        if (!isBundleSource(bundle)) return "SOURCE_REJECTED: bundle is not a loader-wrapped client bundle"
        if (host.isBlank()) return "SOURCE_REJECTED: host half is empty"
        if (!isSlotManifest(manifest)) return "SOURCE_REJECTED: manifest does not declare dsh.client"
        if (!manifest.contains("\"./client\"")) {
            return "SOURCE_REJECTED: manifest does not declare exports[\"./client\"], so it is not a browser-batch member"
        }

        val dir = packageDir()
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return "WRITE_FAILED: cannot create $dir"
        val libDir = File(dir, LIB_DIR_NAME)
        if (!libDir.isDirectory && !libDir.mkdirs() && !libDir.isDirectory) return "WRITE_FAILED: cannot create $libDir"

        // Write the manifest first: a half-written package with a bundle but no declaration would be skipped by the
        // roster generator anyway, and this order makes that state explicit rather than mysterious.
        writeAtomically(File(dir, MANIFEST_NAME), manifest)?.let { return it }
        writeAtomically(File(libDir, BUNDLE_NAME), bundle)?.let { return it }
        writeAtomically(File(libDir, HOST_NAME), host)?.let { return it }
        return null
    }

    /** Read back what is on disk, so a caller can compare against the expectation rather than assume. */
    fun inspect(): Inspection {
        val dir = packageDir()
        val manifest = File(dir, MANIFEST_NAME)
        // java.io.File has no multi-segment constructor in Kotlin; nest instead.
        val bundle = File(File(dir, LIB_DIR_NAME), BUNDLE_NAME)
        val host = File(File(dir, LIB_DIR_NAME), HOST_NAME)
        if (!manifest.isFile || !bundle.isFile || !host.isFile) {
            // Distinguish WHICH file is missing: "absent" alone hid a host.mjs gap once already.
            val which = when {
                !manifest.isFile -> "manifest"
                !bundle.isFile -> "browser bundle"
                else -> "host half"
            }
            return Inspection(false, 0, 0, null, null, "package files absent ($which)")
        }
        return try {
            val manifestBytes = manifest.readBytes()
            val bundleBytes = bundle.readBytes()
            Inspection(
                installed = true,
                packageBytes = manifestBytes.size,
                bundleBytes = bundleBytes.size,
                packageSha256 = sha256Hex(manifestBytes),
                bundleSha256 = sha256Hex(bundleBytes),
                problem = null
            )
        } catch (error: IOException) {
            Inspection(false, 0, 0, null, null, "read failed: ${error.javaClass.simpleName}")
        }
    }

    private fun packageDir(): File = File(homeDir, PACKAGE_DIR_RELATIVE)

    /**
     * Shape check, not a hash check: the asset's identity is pinned elsewhere (the package lock and
     * `DshPayloadManifest`). Here the question is only "is this a client bundle at all", because writing an arbitrary
     * file into `node_modules` would be worse than failing.
     */
    private fun isBundleSource(bundle: String): Boolean =
        bundle.isNotBlank() &&
            bundle.contains("__ModuleLoader__.load(") &&
            bundle.contains("@mca/dsh-client-slot") &&
            bundle.contains("factory: (require) =>")

    /**
     * Is this a manifest that declares the slot package's browser client?
     *
     * An earlier version also required the literal string `"slots"`, i.e. it demanded `dsh.client.inject: ["slots"]`.
     * That contract was MEASURED WRONG (DSH_PARITY §128): official `inject` values are PACKAGE NAMES, ZERO official
     * packages inject "slots", and nothing provides a slots service - declaring it makes the entry wait forever. The
     * check now validates the package identity only; inject is intentionally empty for this package, and demanding a
     * specific inject value here rejected the corrected manifest and silently kept the stale file on device.
     */
    private fun isSlotManifest(manifest: String): Boolean =
        manifest.isNotBlank() &&
            manifest.contains("\"dsh\"") &&
            manifest.contains("\"client\"") &&
            manifest.contains("@mca/dsh-client-slot")

    /** Atomic write with the same temp-suffix discipline the seeder uses; a crash must not leave a partial file. */
    private fun writeAtomically(target: File, content: String): String? {
        val parent = target.parentFile ?: return "WRITE_FAILED: no parent for ${target.name}"
        val temp = File(parent, ".${target.name}$TEMP_SUFFIX")
        return try {
            temp.writeText(content, Charsets.UTF_8)
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            null
        } catch (error: IOException) {
            runCatching { temp.delete() }
            "WRITE_FAILED: ${target.name} (${error.javaClass.simpleName})"
        }
    }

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
        /** Home-relative directory of the installed package, beside the other `@mca` packages. */
        const val PACKAGE_DIR_RELATIVE = "profiles/web/node_modules/@mca/dsh-client-slot"
        const val MANIFEST_NAME = "package.json"
        const val LIB_DIR_NAME = "lib"
        const val BUNDLE_NAME = "client.js"

        /** Node-safe half the manifest `main` points at. Must exist or a Node import cannot resolve the package. */
        const val HOST_NAME = "host.mjs"

        /** The `name:` the loader resolves against the profile `baseUrl`. Path-independent. */
        const val MODULE_SPECIFIER = "@mca/dsh-client-slot"

        /** Stable id of the overlay insert row this installer owns. */
        const val BLOCK_ID = "mca-client-slot"

        /** Asset paths, under the runtime's `dsh-seam/` family beside `mca-mobile`. */
        const val ASSET_BUNDLE = "dsh-seam/mca-client-slot/client.js"
        const val ASSET_MANIFEST = "dsh-seam/mca-client-slot/package.json"

        private const val TEMP_SUFFIX = ".mca-tmp"
        private val HEX = "0123456789abcdef".toCharArray()
    }
}
