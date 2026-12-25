package com.muyuchat.mca.video.cloud

import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoProtocol
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Runs on the adapter IO dispatcher. Cancellation must close the body even during a read. */
internal class CloudVideoTransport(client: OkHttpClient) {
    private val network = client.newBuilder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()

    suspend fun <T> execute(request: Request, read: (Response) -> T): T {
        require(request.url.isHttps && request.url.username.isEmpty() && request.url.password.isEmpty()) {
            "Cloud video requires HTTPS without embedded credentials"
        }
        return suspendCancellableCoroutine { continuation ->
            val call = network.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            val result = try {
                Result.success(call.execute().use(read))
            } catch (e: Exception) {
                Result.failure(e)
            }
            continuation.resumeWith(result)
        }
    }

    suspend fun download(config: CloudVideoConfig, source: String, part: File) {
        var url = source.toHttpUrl()
        repeat(6) {
            val request = downloadRequest(config, url)
            val next = execute(request) { response ->
                if (response.isRedirect) {
                    val location = response.header("Location") ?: error("Missing download location")
                    url.resolve(location) ?: error("Invalid redirect")
                } else {
                    check(response.isSuccessful) { "Video download HTTP ${response.code}" }
                    val body = checkNotNull(response.body)
                    check(body.contentLength() <= MAX_VIDEO_BYTES) { "Video too large" }
                    part.outputStream().use { copyBounded(body.byteStream(), it, MAX_VIDEO_BYTES) }
                    null
                }
            } ?: return
            url = next
        }
        error("Too many video redirects")
    }

    companion object {
        private const val MAX_VIDEO_BYTES = 1024L * 1024 * 1024

        fun downloadRequest(config: CloudVideoConfig, url: HttpUrl): Request {
            require(url.isHttps && url.username.isEmpty() && url.password.isEmpty()) { "Unsafe download URL" }
            val base = config.baseUrl.trim().toHttpUrl()
            return Request.Builder().url(url).apply {
                if (config.protocol == CloudVideoProtocol.GEMINI_VEO && base.isHttps &&
                    base.host == url.host && base.port == url.port && config.apiKey.isNotBlank()) {
                    header("x-goog-api-key", config.apiKey.trim())
                }
            }.build()
        }

        fun copyBounded(input: InputStream, out: OutputStream, limit: Long) {
            val buffer = ByteArray(64 * 1024)
            var remaining = limit
            while (true) {
                val count = input.read(buffer)
                if (count < 0) return
                remaining -= count
                check(remaining >= 0) { "Cloud response exceeds size limit" }
                out.write(buffer, 0, count)
            }
        }
    }
}
