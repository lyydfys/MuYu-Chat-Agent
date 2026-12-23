package com.muyuchat.core.sdnative

/**
 * Lazy JNI wrapper for on-device YuNet + CodeFormer face restoration backed by the APK's bundled
 * `libonnxruntime.so` (loaded via `dlopen` inside `libmca_codeformer_ort.so`, zero link coupling).
 *
 * Returns null / false cleanly if either `libmca_codeformer_ort.so`, `libonnxruntime.so`, or the
 * ONNX model files are absent. Zero chipset or device-model gating.
 */
class NativeCodeFormerRestorer private constructor(private var handle: Long) : AutoCloseable {

    companion object {
        val loadError: Throwable? = runCatching {
            System.loadLibrary("mca_codeformer_ort")
        }.exceptionOrNull()

        val isLibraryLoaded: Boolean
            get() = loadError == null

        fun open(
            detectorModelPath: String,
            codeFormerModelPath: String,
            threads: Int = 4,
        ): NativeCodeFormerRestorer? {
            if (!isLibraryLoaded || detectorModelPath.isBlank() || codeFormerModelPath.isBlank()) {
                return null
            }
            val ptr = runCatching { nativeCreate(detectorModelPath, codeFormerModelPath, threads) }
                .getOrDefault(0L)
            return if (ptr != 0L) NativeCodeFormerRestorer(ptr) else null
        }

        @JvmStatic
        private external fun nativeCreate(
            detectorModelPath: String,
            codeFormerModelPath: String,
            threads: Int,
        ): Long

        @JvmStatic
        private external fun nativeRestoreRgb(
            handle: Long,
            rgb: ByteArray,
            width: Int,
            height: Int,
            fidelityWeight: Float,
            blend: Float,
        ): Boolean

        @JvmStatic
        private external fun nativeDestroy(handle: Long)
    }

    @Synchronized
    fun restoreRgbInPlace(
        rgb: ByteArray,
        width: Int,
        height: Int,
        fidelityWeight: Float = 0.72f,
        blend: Float = 0.78f,
    ): Boolean {
        val current = handle
        if (current == 0L) return false
        return nativeRestoreRgb(current, rgb, width, height, fidelityWeight, blend)
    }

    @Synchronized
    override fun close() {
        val current = handle
        if (current != 0L) {
            handle = 0L
            nativeDestroy(current)
        }
    }
}
