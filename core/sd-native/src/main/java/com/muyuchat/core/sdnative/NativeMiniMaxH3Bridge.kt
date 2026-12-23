package com.muyuchat.core.sdnative

/**
 * Isolated JNI bridge for MiniMax-H3 audiovisual generation.
 *
 * Lives in its own DSO (`libmca_minimax_h3.so`) that `dlopen`s the shipped external
 * `libstable-diffusion.so` (commit `abd08f81`), keeping its ABI surface completely separated from
 * `libmca_sd_native.so`'s statically linked engine.
 */
class NativeMiniMaxH3Bridge {
    companion object {
        val loadError: Throwable? = runCatching {
            System.loadLibrary("mca_minimax_h3")
        }.exceptionOrNull()

        val isAvailable: Boolean
            get() = loadError == null
    }

    external fun generate(requestJson: String): String
    external fun getProgress(): String
    external fun cancel()
}
