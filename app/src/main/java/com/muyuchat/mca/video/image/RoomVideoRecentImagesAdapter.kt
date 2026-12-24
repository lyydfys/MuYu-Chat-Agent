package com.muyuchat.mca.video.image

import android.app.Application
import android.content.Context
import android.net.Uri
import com.muyuchat.core.video.contract.VideoRecentImage
import com.muyuchat.core.video.contract.VideoRecentImagesPort
import com.muyuchat.mca.ImageGenerationHistoryMetadata
import com.muyuchat.mca.McaRoomDatabase
import com.muyuchat.mca.fromJsonOrNull
import java.io.File
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Minimal read-only row projection used by [RoomVideoRecentImagesAdapter] so filtering,
 * normalization, and sorting can be unit-tested cleanly on the JVM without Room or Android.
 */
internal data class VideoRecentImageRow(
    val id: String,
    val uriString: String,
    val source: String,
    val prompt: String,
    val generationMetadataJson: String = "",
    val createdAtMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
)

/**
 * Read-only adapter exposing existing local image-generation history to `:feature:video-workspace`
 * through the pure [VideoRecentImagesPort] contract.
 *
 * Filters out user-uploaded chat photos, blank references, and deleted/unreadable files, returning
 * newest-first entries with normalized local paths or readable `content://` URIs.
 */
internal class RoomVideoRecentImagesAdapter(
    private val readRows: suspend () -> List<VideoRecentImageRow>,
    private val isReadable: (String) -> Boolean,
) : VideoRecentImagesPort {

    constructor(application: Application) : this(
        readRows = {
            withContext(Dispatchers.IO) {
                McaRoomDatabase.get(application).chatSessionDao().images().map { entity ->
                    VideoRecentImageRow(
                        id = entity.id,
                        uriString = entity.uriString,
                        source = entity.source,
                        prompt = entity.prompt,
                        generationMetadataJson = entity.generationMetadataJson,
                        createdAtMs = entity.createdAt,
                        width = entity.width,
                        height = entity.height,
                    )
                }
            }
        },
        isReadable = { ref -> isVideoImageReferenceReadable(application, ref) },
    )

    override suspend fun listRecent(limit: Int): List<VideoRecentImage> {
        if (limit <= 0) return emptyList()
        val rows = runCatching { readRows() }.getOrElse { emptyList() }
        return rows.asSequence()
            .filter { row -> isGeneratedHistoryRow(row) }
            .mapNotNull { row ->
                val normalizedRef = normalizeImageReferenceForVideo(row.uriString) ?: return@mapNotNull null
                if (!runCatching { isReadable(normalizedRef) }.getOrDefault(false)) {
                    return@mapNotNull null
                }
                val resolvedPrompt = ImageGenerationHistoryMetadata
                    .fromJsonOrNull(row.generationMetadataJson)
                    ?.requestPrompt
                    ?.trim()
                    ?.takeIf(String::isNotBlank)
                    ?: row.prompt.trim()
                VideoRecentImage(
                    id = row.id,
                    imageReference = normalizedRef,
                    prompt = resolvedPrompt,
                    createdAtMs = row.createdAtMs,
                    width = row.width,
                    height = row.height,
                )
            }
            .sortedWith(
                compareByDescending<VideoRecentImage> { it.createdAtMs }
                    .thenByDescending { it.id },
            )
            .take(limit)
            .toList()
    }
}

private fun isGeneratedHistoryRow(row: VideoRecentImageRow): Boolean {
    val src = row.source.trim()
    if (src.equals("uploaded", ignoreCase = true)) return false
    return src.startsWith("generated", ignoreCase = true) ||
        src.startsWith("upscaled:", ignoreCase = true) ||
        row.generationMetadataJson.isNotBlank()
}

/**
 * Normalizes a persisted image URI/path into a form accepted by both the video workspace preview
 * decoder and [com.muyuchat.mca.video.worker.LocalVideoWorkerAdapter]:
 * - `file:///...` is decoded to its absolute filesystem path `/...` (handles percent-encoding).
 * - `content://...` and absolute paths `/...` are preserved as-is.
 * - Blank or unsupported strings return `null`.
 */
internal fun normalizeImageReferenceForVideo(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return when {
        trimmed.startsWith("file:/", ignoreCase = true) -> {
            runCatching { File(URI.create(trimmed)).path }
                .getOrElse { trimmed.substringAfter(':').removePrefix("//").takeIf { it.startsWith('/') } ?: return null }
                .trim()
                .takeIf { it.isNotEmpty() }
        }
        trimmed.startsWith("content://", ignoreCase = true) -> trimmed
        trimmed.startsWith("/") -> trimmed
        // Allow Windows/JVM test paths (e.g. C:\... or relative test paths) when non-blank.
        trimmed.length >= 2 && trimmed[1] == ':' -> trimmed
        else -> null
    }
}

internal fun isVideoImageReferenceReadable(context: Context, reference: String): Boolean {
    val trimmed = reference.trim()
    if (trimmed.isEmpty()) return false
    return when {
        trimmed.startsWith("content://", ignoreCase = true) -> {
            runCatching {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(trimmed), "r")?.use { true } == true
            }.getOrDefault(false)
        }
        trimmed.startsWith("file:/", ignoreCase = true) -> {
            val path = normalizeImageReferenceForVideo(trimmed) ?: return false
            val file = File(path)
            file.isFile && file.canRead()
        }
        else -> {
            val file = File(trimmed)
            file.isFile && file.canRead()
        }
    }
}
