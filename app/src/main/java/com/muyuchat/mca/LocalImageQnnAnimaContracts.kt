package com.muyuchat.mca

import com.muyuchat.core.sdnative.NativeStableDiffusionBridge
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

private const val ANIMA_SEQ_LEN = 512
private const val ANIMA_QWEN_PAD_ID = 151_643

internal data class AnimaDualTokenBranchPayload(
    val qwenIds: IntArray,
    val qwenWeights: FloatArray,
    val qwenMask: IntArray,
    val t5Ids: IntArray,
    val t5Weights: FloatArray,
    val t5Mask: IntArray,
    val weightedTokenCount: Int
)

/**
 * Clean-room parser for Stable Diffusion `(word:weight)` / `[word]` attention syntax,
 * matching upstream token-segment multipliers for Anima Qwen3 token embedding weighting.
 */
internal fun parseAnimaAttentionSegments(prompt: String): List<Pair<String, Float>> {
    val result = mutableListOf<Pair<String, Float>>()
    val roundBrackets = mutableListOf<Int>()
    val squareBrackets = mutableListOf<Int>()
    val pattern = Regex("\\\\([()\\[\\]])|([()\\[\\]])|([^()\\[\\]\\\\]+)")

    fun multiplyRange(startPos: Int, multiplier: Float) {
        for (idx in startPos until result.size) {
            result[idx] = result[idx].first to (result[idx].second * multiplier)
        }
    }

    for (match in pattern.findAll(prompt)) {
        val escaped = match.groups[1]?.value
        val bracket = match.groups[2]?.value
        val plain = match.groups[3]?.value
        when {
            escaped != null -> result.add(escaped to 1.0f)
            bracket == "(" -> roundBrackets.add(result.size)
            bracket == "[" -> squareBrackets.add(result.size)
            bracket == ")" && roundBrackets.isNotEmpty() -> {
                val start = roundBrackets.removeAt(roundBrackets.lastIndex)
                val tailText = if (result.size > start) result.last().first else ""
                val weightMatch = Regex("^(.*):([+-]?[0-9]*\\.?[0-9]+)\\s*$").matchEntire(tailText)
                if (weightMatch != null) {
                    val cleanTail = weightMatch.groupValues[1]
                    val parsedWeight = weightMatch.groupValues[2].toFloatOrNull() ?: 1.1f
                    if (cleanTail.isEmpty()) {
                        result.removeAt(result.lastIndex)
                    } else {
                        result[result.lastIndex] = cleanTail to result.last().second
                    }
                    multiplyRange(start, parsedWeight)
                } else {
                    multiplyRange(start, 1.1f)
                }
            }
            bracket == "]" && squareBrackets.isNotEmpty() -> {
                val start = squareBrackets.removeAt(squareBrackets.lastIndex)
                multiplyRange(start, 1.0f / 1.1f)
            }
            plain != null -> result.add(plain to 1.0f)
        }
    }
    while (roundBrackets.isNotEmpty()) {
        multiplyRange(roundBrackets.removeAt(roundBrackets.lastIndex), 1.1f)
    }
    while (squareBrackets.isNotEmpty()) {
        multiplyRange(squareBrackets.removeAt(squareBrackets.lastIndex), 1.0f / 1.1f)
    }
    if (result.isEmpty()) {
        result.add("" to 1.0f)
    }
    val merged = mutableListOf<Pair<String, Float>>()
    for ((text, weight) in result) {
        if (merged.isNotEmpty() && abs(merged.last().second - weight) < 1e-6f) {
            merged[merged.lastIndex] = (merged.last().first + text) to weight
        } else {
            merged.add(text to weight)
        }
    }
    return merged
}

private fun tokenizeAnimaBranch(
    prompt: String,
    tokenizePrompt: (prompt: String, qwenMaxTokens: Int, t5MaxTokens: Int) -> String
): AnimaDualTokenBranchPayload {
    val fullJson = JSONObject(tokenizePrompt(prompt, ANIMA_SEQ_LEN, ANIMA_SEQ_LEN))
    require(fullJson.optBoolean("ok", false)) {
        fullJson.optString("message").ifBlank { "Native Anima tokenizer failed." }
    }
    fun JSONArray.toIntArray512(): IntArray {
        require(length() == ANIMA_SEQ_LEN) { "Expected $ANIMA_SEQ_LEN Anima tokens, got ${length()}." }
        return IntArray(ANIMA_SEQ_LEN) { getInt(it) }
    }
    fun JSONArray.toFloatArray512(): FloatArray {
        require(length() == ANIMA_SEQ_LEN) { "Expected $ANIMA_SEQ_LEN Anima weights, got ${length()}." }
        return FloatArray(ANIMA_SEQ_LEN) { getDouble(it).toFloat() }
    }

    val fullQwenIds = fullJson.getJSONArray("qwenTokenIds").toIntArray512()
    val fullQwenMask = fullJson.getJSONArray("qwenAttentionMask").toIntArray512()
    val t5Ids = fullJson.getJSONArray("t5TokenIds").toIntArray512()
    val t5Weights = fullJson.getJSONArray("t5TokenWeights").toFloatArray512()
    val t5Mask = fullJson.getJSONArray("t5AttentionMask").toIntArray512()

    val segments = parseAnimaAttentionSegments(prompt)
    val hasNonUnitySegment = segments.any { abs(it.second - 1.0f) > 1e-4f }
    val qwenIds = IntArray(ANIMA_SEQ_LEN) { ANIMA_QWEN_PAD_ID }
    val qwenMask = IntArray(ANIMA_SEQ_LEN)
    val qwenWeights = FloatArray(ANIMA_SEQ_LEN)

    if (!hasNonUnitySegment) {
        fullQwenIds.copyInto(qwenIds)
        fullQwenMask.copyInto(qwenMask)
        for (i in 0 until ANIMA_SEQ_LEN) {
            qwenWeights[i] = if (qwenMask[i] == 1) 1.0f else 0.0f
        }
    } else {
        var cursor = 0
        for ((segText, segWeight) in segments) {
            if (segText.isEmpty() || cursor >= ANIMA_SEQ_LEN) continue
            val segJson = JSONObject(tokenizePrompt(segText, ANIMA_SEQ_LEN, ANIMA_SEQ_LEN))
            require(segJson.optBoolean("ok", false)) {
                segJson.optString("message").ifBlank { "Native Anima segment tokenizer failed." }
            }
            val segIds = segJson.getJSONArray("qwenTokenIds").toIntArray512()
            val segMask = segJson.getJSONArray("qwenAttentionMask").toIntArray512()
            for (i in 0 until ANIMA_SEQ_LEN) {
                if (segMask[i] != 1) break
                if (cursor >= ANIMA_SEQ_LEN) break
                qwenIds[cursor] = segIds[i]
                qwenMask[cursor] = 1
                qwenWeights[cursor] = segWeight
                cursor++
            }
        }
        if (cursor == 0) {
            fullQwenIds.copyInto(qwenIds)
            fullQwenMask.copyInto(qwenMask)
            for (i in 0 until ANIMA_SEQ_LEN) {
                qwenWeights[i] = if (qwenMask[i] == 1) 1.0f else 0.0f
            }
        }
    }

    var weightedCount = 0
    for (i in 0 until ANIMA_SEQ_LEN) {
        if ((qwenMask[i] == 1 && abs(qwenWeights[i] - 1.0f) > 1e-4f) ||
            (t5Mask[i] == 1 && abs(t5Weights[i] - 1.0f) > 1e-4f)
        ) {
            weightedCount++
        }
    }
    return AnimaDualTokenBranchPayload(
        qwenIds = qwenIds,
        qwenWeights = qwenWeights,
        qwenMask = qwenMask,
        t5Ids = t5Ids,
        t5Weights = t5Weights,
        t5Mask = t5Mask,
        weightedTokenCount = weightedCount
    )
}

internal fun encodeQnnAnimaDualPromptPayload(
    prompt: String,
    negativePrompt: String,
    useCfg: Boolean,
    outputFile: File,
    params: JSONObject,
    tokenizePrompt: (prompt: String, qwenMaxTokens: Int, t5MaxTokens: Int) -> String =
        { p, q, t -> NativeStableDiffusionBridge().tokenizeAnimaPrompt(p, q, t) }
): String = runCatching {
    val pos = tokenizeAnimaBranch(prompt, tokenizePrompt)
    val neg = if (useCfg) tokenizeAnimaBranch(negativePrompt, tokenizePrompt) else null

    fun putBranch(prefix: String, suffix: String, branch: AnimaDualTokenBranchPayload) {
        params.put("${prefix}QwenIds$suffix", JSONArray(branch.qwenIds.toList()))
        params.put("${prefix}QwenWeights$suffix", JSONArray(branch.qwenWeights.map { it.toDouble() }))
        params.put("${prefix}QwenMask$suffix", JSONArray(branch.qwenMask.toList()))
        params.put("${prefix}T5Ids$suffix", JSONArray(branch.t5Ids.toList()))
        params.put("${prefix}T5Weights$suffix", JSONArray(branch.t5Weights.map { it.toDouble() }))
        params.put("${prefix}T5Mask$suffix", JSONArray(branch.t5Mask.toList()))
    }
    putBranch("anima", "", pos)
    if (neg != null) {
        putBranch("anima", "Neg", neg)
    }

    // Write deterministic dual-token binary artifact so SHA-256 evidence & handoff audit bind cleanly.
    val branchIntCount = ANIMA_SEQ_LEN * 4
    val branchFloatCount = ANIMA_SEQ_LEN * 2
    val branchBytes = branchIntCount * Int.SIZE_BYTES + branchFloatCount * Float.SIZE_BYTES
    val totalBytes = 8 + branchBytes * (if (neg != null) 2 else 1)
    val bb = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)
    bb.putInt(0x414E4D31) // ANM1
    bb.putInt(if (neg != null) 2 else 1)
    fun writeBranch(b: AnimaDualTokenBranchPayload) {
        b.qwenIds.forEach(bb::putInt)
        b.qwenMask.forEach(bb::putInt)
        b.t5Ids.forEach(bb::putInt)
        b.t5Mask.forEach(bb::putInt)
        b.qwenWeights.forEach(bb::putFloat)
        b.t5Weights.forEach(bb::putFloat)
    }
    neg?.let(::writeBranch)
    writeBranch(pos)

    outputFile.parentFile?.mkdirs()
    outputFile.writeBytes(bb.array())
    val sha256 = outputFile.sha256Contents()
    val weightedTotal = pos.weightedTokenCount + (neg?.weightedTokenCount ?: 0)
    params.put("conditioningArtifactSha256", sha256)

    JSONObject()
        .put("ok", true)
        .put("conditioningFormat", "qnn_anima_dual_tokens_v1")
        .put("tokenizerBackend", "SDCPP_NATIVE")
        .put("tokenCount", ANIMA_SEQ_LEN * 2 * (if (neg != null) 2 else 1))
        .put("promptWeightingApplied", weightedTotal > 0)
        .put("positiveWeightedTokenCount", pos.weightedTokenCount)
        .put("negativeWeightedTokenCount", neg?.weightedTokenCount ?: 0)
        .put("promptWeightFingerprint", sha256)
        .put("nativePromptExecutionSha256", sha256)
        .put("nativePromptBindingStage", "qnn_anima_dual_tokens_ready")
        .put("conditioningArtifactSha256", sha256)
        .put("outputPath", outputFile.absolutePath)
        .toString()
}.getOrElse { error ->
    JSONObject()
        .put("ok", false)
        .put("error", error.message ?: "Failed to tokenize Anima dual Qwen3+T5 prompt.")
        .toString()
}

internal fun verifyAndSanitizeAnimaQnnProductInput(
    result: JSONObject,
    options: LocalImageGenerationOptions,
    prepared: QnnPreparedInputTensor
): JSONObject {
    val nativeEffective = result.optJSONObject("nativeEffective")
        ?: localImageInputReject(
            "invalid_native_input_evidence",
            "QNN Anima image input did not report nativeEffective evidence."
        )
    val expectedTask = options.taskMode.wireName
    require(result.optString("taskMode") == expectedTask &&
        nativeEffective.optString("taskMode") == expectedTask
    ) { "QNN Anima did not report expected taskMode=$expectedTask." }
    require(result.optString("inputImageTensorSha256") == prepared.tensorSha256 &&
        nativeEffective.optString("inputImageTensorSha256") == prepared.tensorSha256
    ) { "QNN Anima input tensor SHA-256 differs from prepared contract." }
    require(result.optInt("inputImageExecutionCount", 0) == 1) {
        "QNN Anima did not confirm inputImageExecutionCount == 1."
    }
    if (options.taskMode == LocalImageTaskMode.INPAINT) {
        require(result.optInt("maskImageExecutionCount", 0) == 1) {
            "QNN Anima inpaint did not confirm maskImageExecutionCount == 1."
        }
    }
    listOf(
        "inputImagePath",
        "inputImageTensorPath",
        "maskImagePath",
        "maskImageFullTensorPath",
        "controlImagePath"
    ).forEach { field ->
        result.remove(field)
        nativeEffective.remove(field)
    }
    return options.inputAuditJson()
        .put("nativeExecution", true)
        .put("inputImageExecutionCount", 1)
        .put("maskImageExecutionCount", if (options.taskMode == LocalImageTaskMode.INPAINT) 1 else 0)
        .put("inputImageTensorSha256", prepared.tensorSha256)
        .put("vaeEncoderExecuted", result.optBoolean("vaeEncoderExecuted", false))
        .put("img2imgBeginIndex", result.optInt("img2imgBeginIndex", 0))
        .put("effectiveDenoiseSteps", result.optInt("effectiveDenoiseSteps", 0))
        .put("inpaintPixelBlendApplied", result.optBoolean("inpaintPixelBlendApplied", false))
}
