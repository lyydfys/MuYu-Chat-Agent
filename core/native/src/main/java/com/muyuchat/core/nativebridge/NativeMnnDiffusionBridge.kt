package com.muyuchat.core.nativebridge

class NativeMnnDiffusionBridge {
    companion object {
        /**
         * Failure to load `libmca_mnn_native.so` itself. Only this condition means
         * "the MNN diffusion bridge is not packaged in this APK".
         */
        private val libraryLoadError: Throwable? = runCatching {
            System.loadLibrary("mca_mnn_native")
        }.exceptionOrNull()

        /**
         * Linkage failure of the capability probe. A JNI entrypoint missing from
         * an otherwise loadable library is a packaging/link defect, not "this APK
         * has no MNN diffusion capability", so it is reported through [loadError]
         * instead of being silently folded into `runnerReady == false`.
         */
        private val entryPointLoadError: Throwable? = libraryLoadError ?: runCatching {
            NativeMnnDiffusionBridge().isRunnerReady()
        }.exceptionOrNull()

        val loadError: Throwable?
            get() = libraryLoadError ?: entryPointLoadError

        val isAvailable: Boolean
            get() = libraryLoadError == null

        val runnerReady: Boolean
            get() = libraryLoadError == null && entryPointLoadError == null &&
                runCatching { NativeMnnDiffusionBridge().isRunnerReady() }.getOrDefault(false)
    }

    external fun isRunnerReady(): Boolean
    external fun resetImageCancellation()
    external fun inspectBundle(bundleRoot: String): String
    external fun runUnetSmoke(bundleRoot: String, backendMode: String): String
    /**
     * Tokenizes a CLIP prompt into the unconditional + conditional pair used
     * by QNN Stable Diffusion text_encoder graphs. The returned array contains
     * exactly 154 ids (77 negative, followed by 77 positive) for the default
     * SD1.5/SD2.1 CLIP configuration, or an empty array when the sidecar
     * tokenizer cannot be loaded.
     */
    external fun tokenizePromptTokenIds(bundleRoot: String, prompt: String): IntArray

    /**
     * Parameterized form for bundles whose tokenizer vocabulary is provided by
     * a shared sidecar. This keeps the tokenizer reusable for SD1.5/SD2.1 and
     * avoids baking a per-model or per-device admission rule into the bridge.
     */
    external fun tokenizePromptTokenIdsWithConfig(
        bundleRoot: String,
        prompt: String,
        tokenizerRoot: String,
        bosId: Int,
        eosId: Int,
        maxTokens: Int
    ): IntArray

    /**
     * Executes a complete Hugging Face tokenizer.json contract. The output is
     * negative then positive and contains exactly maxTokens ids per side.
     */
    external fun tokenizePromptTokenIdsFromJson(
        tokenizerJsonPath: String,
        prompt: String,
        negativePrompt: String,
        bosId: Int,
        eosId: Int,
        padId: Int,
        maxTokens: Int
    ): IntArray

    /**
     * Returns exact untruncated prompt-token information from the selected
     * production tokenizer, or an error JSON when that backend is unavailable.
     */
    external fun measurePromptTokens(
        bundleRoot: String,
        tokenizerBackend: String,
        tokenizerJsonPath: String,
        prompt: String,
        bosId: Int,
        eosId: Int,
        padId: Int,
        maxTokens: Int,
        promptWeightingEnabled: Boolean
    ): String

    /**
     * Writes a versioned little-endian CLIP conditioning payload containing
     * negative+positive token IDs and their native prompt-attention weights.
     * The returned JSON is execution evidence produced by the tokenizer, not
     * a copy of request-side capability flags.
     */
    external fun encodePromptTokenIdsWithWeightsFromJson(
        tokenizerJsonPath: String,
        prompt: String,
        negativePrompt: String,
        bosId: Int,
        eosId: Int,
        padId: Int,
        maxTokens: Int,
        promptToEncoderClosureSha256: String,
        outputPath: String
    ): String
    external fun encodeSd15PromptEmbeddings(
        bundleRoot: String,
        prompt: String,
        negativePrompt: String,
        outputPath: String,
        backendMode: String,
        threads: Int,
        conditioningOrder: String,
        promptWeightingEnabled: Boolean,
        textualInversionJson: String
    ): String

    /**
     * Writes a versioned little-endian SDXL conditioning payload. Split QNN
     * callers select positive-only or negative-then-positive branches through
     * [useCfg]; the returned JSON is native execution evidence.
     */
    external fun encodeSdxlPromptConditioning(
        bundleRoot: String,
        prompt: String,
        negativePrompt: String,
        outputPath: String,
        width: Int,
        height: Int,
        backendMode: String,
        threads: Int,
        useCfg: Boolean,
        promptWeightingEnabled: Boolean,
        textualInversionJson: String
    ): String

    external fun convertSafeTensorsToMnnBundleJson(requestJson: String): String
    external fun generate(
        bundleRoot: String,
        paramsJson: String,
        outputPath: String
    ): String
    external fun getProgress(): String
    external fun cancel()
    external fun getRuntimeStatsJson(): String

    /**
     * Evaluates an optional local Apache-2.0 OpenNSFW2 `.mnn` model on a 224x224 BGR Caffe-mean
     * normalized input buffer (`224 * 224 * 3` floats) and returns a JSON object with `ok`,
     * `available`, `sfwScore`, and `nsfwScore`.
     */
    external fun evaluateNsfwSafetyMnn(modelPath: String, inputNhwcBgr224: FloatArray): String

    fun evaluateNsfwSafetyOrUnavailable(modelPath: String, inputNhwcBgr224: FloatArray): String =
        if (!isAvailable) {
            """{"ok":false,"available":false,"error":"MNN native library failed to load."}"""
        } else {
            runCatching { evaluateNsfwSafetyMnn(modelPath, inputNhwcBgr224) }
                .getOrElse { error ->
                    val message = (error.message ?: error.javaClass.simpleName).replace("\"", "'")
                    """{"ok":false,"available":false,"error":"$message"}"""
                }
        }
}
