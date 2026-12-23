package com.muyuchat.core.sdnative

/**
 * Lazy JNI wrapper for on-device RIFE frame interpolation backed by the APK's bundled
 * `libonnxruntime.so` (loaded via `dlopen` inside `libmca_rife_ort.so`, zero link coupling).
 *
 * Returns null / false cleanly if either `libmca_rife_ort.so`, `libonnxruntime.so`, or the model
 * file is absent. No chipset or device-model gating is applied.
 */
class NativeRifeInterpolator private constructor(private var handle: Long) : AutoCloseable {

    companion object {
        val loadError: Throwable? = runCatching {
            System.loadLibrary("mca_rife_ort")
        }.exceptionOrNull()

        val isLibraryLoaded: Boolean
            get() = loadError == null

        fun open(modelPath: String, threads: Int = 4): NativeRifeInterpolator? {
            if (!isLibraryLoaded || modelPath.isBlank()) return null
            val ptr = runCatching { nativeCreate(modelPath, threads) }.getOrDefault(0L)
            return if (ptr != 0L) NativeRifeInterpolator(ptr) else null
        }

        @JvmStatic
        private external fun nativeCreate(modelPath: String, threads: Int): Long

        @JvmStatic
        private external fun nativeInterpolate(
            handle: Long,
            frame0: ByteArray,
            frame1: ByteArray,
            width: Int,
            height: Int,
            timestep: Float,
            outRgb: ByteArray,
        ): Boolean

        @JvmStatic
        private external fun nativeInterpolateCached(
            handle: Long,
            frame0: ByteArray,
            frame1: ByteArray,
            width: Int,
            height: Int,
            timestep: Float,
            outRgb: ByteArray,
            frame0Id: Long,
            frame1Id: Long,
        ): Boolean

        @JvmStatic
        private external fun nativeDestroy(handle: Long)
    }

    @Synchronized
    fun interpolate(
        frame0: ByteArray,
        frame1: ByteArray,
        width: Int,
        height: Int,
        timestep: Float,
        outRgb: ByteArray,
    ): Boolean {
        val current = handle
        if (current == 0L) return false
        return nativeInterpolate(current, frame0, frame1, width, height, timestep, outRgb)
    }

    @Synchronized
    fun interpolateCached(
        frame0: ByteArray,
        frame1: ByteArray,
        width: Int,
        height: Int,
        timestep: Float,
        outRgb: ByteArray,
        frame0Id: Long,
        frame1Id: Long,
    ): Boolean {
        val current = handle
        if (current == 0L) return false
        return nativeInterpolateCached(current, frame0, frame1, width, height, timestep, outRgb, frame0Id, frame1Id)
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
