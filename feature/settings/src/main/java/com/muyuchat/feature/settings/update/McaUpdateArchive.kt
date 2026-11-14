package com.muyuchat.feature.settings.update

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Fetches an update archive and proves it is the one the manifest described.
 *
 * ## Why verification happens while writing, not after
 *
 * The archive is up to hundreds of megabytes, so reading it twice is wasteful - but more importantly, hashing only at the end means a truncated
 * download is written to disk in full before anybody notices. This hashes as it copies, refuses to exceed a size ceiling, and deletes the partial
 * file on any failure, so a half-written APK can never be handed to the installer by a later code path.
 *
 * ## Why the ceiling exists
 *
 * An update URL is remote input. Without a cap, a wrong or hostile manifest could fill the device's storage before the digest is ever checked.
 */
object McaUpdateArchive {

    /** 512 MiB: comfortably above a real MCA build and far below a device's free space. */
    const val DEFAULT_MAX_BYTES: Long = 512L * 1024 * 1024

    data class Verified(val file: File, val bytes: Long)

    sealed interface Failure {
        data class TooLarge(val limit: Long) : Failure
        data class SizeMismatch(val expected: Long, val actual: Long) : Failure
        data class DigestMismatch(val expected: String) : Failure
        data class Io(val reason: String) : Failure
    }

    /**
     * Copies [input] into [target], hashing on the way, and refuses anything that does not match [expectedSha256].
     *
     * [expectedSize] is optional: when the manifest states it, a mismatch is refused *before* the digest, because it means the transfer or the
     * manifest is wrong and there is no point hashing the rest.
     */
    fun copyAndVerify(
        input: InputStream,
        target: File,
        expectedSha256: String,
        expectedSize: Long? = null,
        maxBytes: Long = DEFAULT_MAX_BYTES
    ): Result<Verified> {
        target.parentFile?.mkdirs()
        // Written aside and only moved into place once verified. Deleting a file whose stream is still open is not portable (it fails on
        // Windows), and a verified-but-unrenamed file left at the final path is exactly what a later code path must never find.
        val staging = File(target.parentFile, target.name + ".part")
        staging.delete()

        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L
        var refused: Failure? = null

        try {
            input.use { source ->
                staging.outputStream().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = source.read(buffer)
                        if (read <= 0) break
                        written += read
                        if (written > maxBytes) {
                            refused = Failure.TooLarge(maxBytes)
                            break
                        }
                        digest.update(buffer, 0, read)
                        sink.write(buffer, 0, read)
                    }
                }
            }
        } catch (error: IOException) {
            refused = Failure.Io(error.message ?: "io error")
        }

        if (refused == null && expectedSize != null && expectedSize > 0 && written != expectedSize) {
            refused = Failure.SizeMismatch(expectedSize, written)
        }
        if (refused == null && !McaUpdateRules.digestMatches(expectedSha256, digest.digest().joinToString("") { "%02x".format(it) })) {
            refused = Failure.DigestMismatch(expectedSha256)
        }
        if (refused != null) {
            staging.delete()
            return Result.failure(Refused(refused!!))
        }

        target.delete()
        if (!staging.renameTo(target)) {
            staging.delete()
            return Result.failure(Refused(Failure.Io("cannot move verified archive into place")))
        }
        return Result.success(Verified(target, written))
    }

    /** Wraps a [Failure] as the throwable a [Result] needs, keeping the typed reason inside. */
    class Refused(val failure: Failure) : Exception(failure.toString())

    /**
     * Opens [url] and copies it through [copyAndVerify].
     *
     * Only `https` is accepted here as well: the manifest is already checked, but this is the method that actually opens a socket, and a caller
     * that constructs a manifest by hand must not be able to reach plain http through it.
     */
    fun download(url: String, target: File, manifest: McaUpdateManifest, maxBytes: Long = DEFAULT_MAX_BYTES): Result<Verified> {
        if (!url.startsWith("https://")) {
            return Result.failure(Refused(Failure.Io("update url must be https")))
        }
        val connection = runCatching { URL(url).openConnection() as HttpURLConnection }.getOrElse {
            return Result.failure(Refused(Failure.Io("cannot open connection")))
        }
        return try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "application/vnd.android.package-archive")
            if (connection.responseCode !in 200..299) {
                return Result.failure(Refused(Failure.Io("http " + connection.responseCode)))
            }
            copyAndVerify(connection.inputStream, target, manifest.sha256, manifest.sizeBytes, maxBytes)
        } catch (error: IOException) {
            Result.failure(Refused(Failure.Io(error.message ?: "io error")))
        } finally {
            runCatching { connection.disconnect() }
        }
    }
}
