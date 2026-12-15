package com.muyuchat.mca.safety

import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Downloads and verifies the Apache-2.0 OpenNSFW2 MNN safety classifier (`safety_checker.mnn`) into
 * app-private storage so enabling the optional image safety filter can never silently no-op when
 * weights are missing.
 */
internal object OpenNsfw2ModelInstaller {
    const val PRIMARY_URL =
        "https://huggingface.co/Void2377/toon-neuron-storage/resolve/main/safety_checker.mnn"
    const val MIRROR_URL =
        "https://hf-mirror.com/Void2377/toon-neuron-storage/resolve/main/safety_checker.mnn"
    val DEFAULT_URLS: List<String> = listOf(PRIMARY_URL, MIRROR_URL)

    const val EXPECTED_SIZE_BYTES = 11_919_816L
    const val EXPECTED_SHA256 =
        "e99828f414f50a09e940cb284f6d7c22ce78f9b45a387a8ec26b95f033835259"

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val IO_BUFFER_BYTES = 64 * 1024
    private const val MAX_REDIRECTS = 6

    suspend fun downloadTo(
        targetFile: File,
        urls: List<String> = DEFAULT_URLS,
        expectedSizeBytes: Long = EXPECTED_SIZE_BYTES,
        expectedSha256: String = EXPECTED_SHA256,
        onProgress: (Float) -> Unit = {}
    ): File = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()
        for (url in urls) {
            currentCoroutineContext().ensureActive()
            val attempt = runCatching {
                downloadSingleUrl(
                    urlString = url,
                    targetFile = targetFile,
                    expectedSizeBytes = expectedSizeBytes,
                    expectedSha256 = expectedSha256,
                    onProgress = onProgress
                )
            }
            attempt.getOrNull()?.let { return@withContext it }
            val err = attempt.exceptionOrNull()
            if (err is kotlinx.coroutines.CancellationException) throw err
            errors += "${url.substringBefore("/resolve/")}: ${err?.message ?: err?.javaClass?.simpleName}"
        }
        throw IOException("OpenNSFW2 模型下载失败：${errors.joinToString(" | ")}")
    }

    internal fun installFromStream(
        source: InputStream,
        targetFile: File,
        expectedSizeBytes: Long = EXPECTED_SIZE_BYTES,
        expectedSha256: String = EXPECTED_SHA256,
        onProgress: (Float) -> Unit = {}
    ): File {
        val normalizedExpectedSha = expectedSha256.trim().lowercase(Locale.ROOT)
        targetFile.parentFile?.let { parent ->
            if (!parent.exists() && !parent.mkdirs()) {
                throw IOException("Unable to create safety model directory: ${parent.absolutePath}")
            }
        }
        val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var copied = 0L
        try {
            FileOutputStream(partFile).use { rawOut ->
                val buffer = ByteArray(IO_BUFFER_BYTES)
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    copied += read
                    if (copied > expectedSizeBytes) {
                        throw IOException(
                            "OpenNSFW2 模型大小超出预期（$copied > $expectedSizeBytes）"
                        )
                    }
                    digest.update(buffer, 0, read)
                    rawOut.write(buffer, 0, read)
                    if (expectedSizeBytes > 0L) {
                        onProgress((copied.toFloat() / expectedSizeBytes.toFloat()).coerceIn(0f, 1f))
                    }
                }
                rawOut.flush()
                rawOut.fd.sync()
            }
            require(copied == expectedSizeBytes) {
                "OpenNSFW2 模型文件不完整（$copied / $expectedSizeBytes 字节）"
            }
            val actualSha = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            require(actualSha == normalizedExpectedSha) {
                "OpenNSFW2 模型 SHA-256 校验失败（实际 $actualSha）"
            }
            if (targetFile.exists() && !targetFile.delete()) {
                throw IOException("Unable to overwrite existing safety model: ${targetFile.absolutePath}")
            }
            if (!partFile.renameTo(targetFile)) {
                throw IOException("Unable to commit safety model to ${targetFile.absolutePath}")
            }
            onProgress(1f)
            return targetFile
        } catch (failure: Throwable) {
            runCatching { if (partFile.exists()) partFile.delete() }
            throw failure
        }
    }

    private fun downloadSingleUrl(
        urlString: String,
        targetFile: File,
        expectedSizeBytes: Long,
        expectedSha256: String,
        onProgress: (Float) -> Unit
    ): File {
        var currentUrl = urlString
        var connection: HttpURLConnection? = null
        try {
            for (hop in 0..MAX_REDIRECTS) {
                val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    setRequestProperty("User-Agent", "MCA-ImageSafety/1.0")
                }
                connection = conn
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    conn.disconnect()
                    if (location.isBlank()) throw IOException("Redirect without Location header (HTTP $code)")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw IOException("HTTP $code")
                }
                return BufferedInputStream(conn.inputStream).use { input ->
                    installFromStream(
                        source = input,
                        targetFile = targetFile,
                        expectedSizeBytes = expectedSizeBytes,
                        expectedSha256 = expectedSha256,
                        onProgress = onProgress
                    )
                }
            }
            throw IOException("Too many HTTP redirects")
        } finally {
            connection?.disconnect()
        }
    }
}
