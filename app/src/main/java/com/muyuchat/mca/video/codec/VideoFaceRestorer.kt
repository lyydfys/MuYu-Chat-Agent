package com.muyuchat.mca.video.codec

import android.util.Log
import com.muyuchat.core.sdnative.NativeCodeFormerRestorer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Optional post-decode / post-upscale YuNet + CodeFormer face restoration pass over a PPM P6
 * frame spool. Runs strictly in-place via atomic temp replace per frame; returns the number of
 * restored frames, or 0 cleanly when ORT, models, or faces are absent.
 */
internal object VideoFaceRestorer {
    private const val TAG = "McaFaceRestore"

    fun restorePpmSequence(
        frameDir: File,
        frameNames: List<String>,
        detectorFile: File,
        codeFormerFile: File,
        threads: Int,
        fidelityWeight: Float = 0.72f,
        blend: Float = 0.78f,
        isCancelled: () -> Boolean = { false },
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): Int {
        if (frameNames.isEmpty() || !detectorFile.isFile || !codeFormerFile.isFile) return 0
        val session = NativeCodeFormerRestorer.open(
            detectorModelPath = detectorFile.absolutePath,
            codeFormerModelPath = codeFormerFile.absolutePath,
            threads = threads.coerceIn(1, 8),
        ) ?: run {
            Log.w(TAG, "CodeFormer session unavailable (${NativeCodeFormerRestorer.loadError?.message ?: "init failed"}); skipping")
            return 0
        }
        var restored = 0
        session.use { restorer ->
            frameNames.forEachIndexed { idx, name ->
                if (isCancelled()) return restored
                val file = File(frameDir, name)
                val parsed = readPpmP6(file)
                if (parsed != null) {
                    val (w, h, rgb) = parsed
                    if (restorer.restoreRgbInPlace(rgb, w, h, fidelityWeight, blend)) {
                        val tmp = File(frameDir, ".$name.cf.tmp")
                        if (writePpmP6(tmp, w, h, rgb) && tmp.renameTo(file)) {
                            restored += 1
                        } else {
                            tmp.delete()
                        }
                    }
                }
                onProgress(idx + 1, frameNames.size)
            }
        }
        Log.i(TAG, "CodeFormer restored $restored/${frameNames.size} frames")
        return restored
    }

    private fun readPpmP6(file: File): Triple<Int, Int, ByteArray>? = runCatching {
        if (!file.isFile) return null
        BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
            fun nextToken(): String? {
                val sb = StringBuilder()
                while (true) {
                    val b = input.read()
                    if (b < 0) return if (sb.isEmpty()) null else sb.toString()
                    if (b == '#'.code) {
                        while (true) {
                            val c = input.read()
                            if (c < 0 || c == '\n'.code) break
                        }
                        continue
                    }
                    if (b <= ' '.code) {
                        if (sb.isNotEmpty()) return sb.toString()
                    } else {
                        sb.append(b.toChar())
                    }
                }
            }
            if (nextToken() != "P6") return null
            val w = nextToken()?.toIntOrNull() ?: return null
            val h = nextToken()?.toIntOrNull() ?: return null
            val maxVal = nextToken()?.toIntOrNull() ?: return null
            if (w <= 0 || h <= 0 || maxVal != 255) return null
            val total = w * h * 3
            val rgb = ByteArray(total)
            var offset = 0
            while (offset < total) {
                val read = input.read(rgb, offset, total - offset)
                if (read <= 0) return null
                offset += read
            }
            Triple(w, h, rgb)
        }
    }.getOrNull()

    private fun writePpmP6(file: File, width: Int, height: Int, rgb: ByteArray): Boolean = runCatching {
        BufferedOutputStream(FileOutputStream(file), 64 * 1024).use { out ->
            out.write("P6\n$width $height\n255\n".toByteArray(Charsets.US_ASCII))
            out.write(rgb)
            out.flush()
        }
        true
    }.getOrDefault(false)
}
