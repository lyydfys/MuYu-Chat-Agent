package com.muyuchat.mca.agent.kernel

import java.nio.ByteBuffer

/**
 * Single narrow JNI entry point for `libmca_agent_kernel.so`.
 *
 * Exposes exactly three methods:
 * - [apiVersion]: compatibility probe
 * - [compute]: legacy `ByteArray` transport (MCAK v1/v2)
 * - [computeBuffer]: direct-buffer transport (MCAK v1/v2, NDK slots 230/231)
 *
 * No arbitrary command execution or platform object reference ever crosses JNI.
 * Release R8 retains these signatures via the `native <methods>` rule in `app/proguard-rules.pro`.
 */
internal object NativeKernelBridge {
    const val LIBRARY_NAME: String = "mca_agent_kernel"
    const val EXPECTED_API_VERSION: Int = 1

    const val BUFFER_ERR_INVALID_ENV_OR_BUF: Int = -1
    const val BUFFER_ERR_INPUT_LEN: Int = -2
    const val BUFFER_ERR_OUTPUT_TOO_SMALL: Int = -3
    const val BUFFER_ERR_RUST_PANIC: Int = -4

    external fun apiVersion(): Int
    external fun compute(frame: ByteArray): ByteArray
    external fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int
}

/** Injectable transport seam so JVM tests can exercise framing, timeouts, concurrency and breakers. */
internal interface AgentKernelNativeTransport {
    fun ensureLoaded(): Boolean
    fun apiVersion(): Int
    fun compute(frame: ByteArray): ByteArray

    /**
     * Optional zero-array-pinning direct-buffer transport. Returns bytes written (> 0) or one of
     * `NativeKernelBridge.BUFFER_ERR_*`. Returning [NativeKernelBridge.BUFFER_ERR_OUTPUT_TOO_SMALL]
     * lets the runtime fall back to [compute] or retry with a larger buffer.
     */
    fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int {
        val copy = ByteArray(inputLen)
        val view = input.duplicate()
        view.position(0)
        view.get(copy, 0, inputLen)
        val resp = compute(copy)
        if (resp.size > output.capacity()) return NativeKernelBridge.BUFFER_ERR_OUTPUT_TOO_SMALL
        output.clear()
        output.put(resp)
        output.flip()
        return resp.size
    }
}

internal object JniAgentKernelTransport : AgentKernelNativeTransport {
    @Volatile
    private var loadAttempted: Boolean = false

    @Volatile
    private var loaded: Boolean = false

    override fun ensureLoaded(): Boolean {
        if (loadAttempted) return loaded
        synchronized(this) {
            if (loadAttempted) return loaded
            loadAttempted = true
            loaded = try {
                System.loadLibrary(NativeKernelBridge.LIBRARY_NAME)
                val ver = NativeKernelBridge.apiVersion()
                ver == NativeKernelBridge.EXPECTED_API_VERSION
            } catch (_: UnsatisfiedLinkError) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: Throwable) {
                false
            }
            return loaded
        }
    }

    override fun apiVersion(): Int = NativeKernelBridge.apiVersion()

    override fun compute(frame: ByteArray): ByteArray = NativeKernelBridge.compute(frame)

    override fun computeBuffer(input: ByteBuffer, inputLen: Int, output: ByteBuffer): Int =
        NativeKernelBridge.computeBuffer(input, inputLen, output)
}
