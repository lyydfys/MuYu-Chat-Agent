package com.muyuchat.mca.converter

import com.muyuchat.core.nativebridge.NativeMnnDiffusionBridge
import com.muyuchat.mca.LocalImageModelFamily
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal enum class SafeTensorsArch(
    val wireName: String,
    val family: LocalImageModelFamily
) {
    SD15("sd15", LocalImageModelFamily.SD15),
    SDXL("sdxl", LocalImageModelFamily.SDXL);

    companion object {
        fun infer(tensorNames: Set<String>): SafeTensorsArch {
            if (tensorNames.isEmpty()) error("SafeTensors checkpoint contains no tensors.")
            if (tensorNames.any { name ->
                    name.startsWith("conditioner.embedders.") ||
                        name.startsWith("text_encoder_2.") ||
                        ".conditioner.embedders." in name
                }
            ) {
                return SDXL
            }
            if (tensorNames.any { name ->
                    name.startsWith("model.diffusion_model.") ||
                        name.startsWith("cond_stage_model.") ||
                        name.startsWith("first_stage_model.") ||
                        name.startsWith("unet.") ||
                        "diffusion_model" in name ||
                        "conv_in" in name
                }
            ) {
                return SD15
            }
            error("Unrecognized diffusion checkpoint layout in SafeTensors keys.")
        }
    }
}

internal enum class SafeTensorsWeightPrecision(val wireName: String, val dtype: SafeTensorDType) {
    FP16("fp16", SafeTensorDType.F16),
    FP32("fp32", SafeTensorDType.F32)
}

internal data class SafeTensorsLoraSpec(
    val file: File,
    val strength: Float = 1.0f
)

internal class SafeTensorsMissingTemplateException(
    val arch: SafeTensorsArch,
    message: String
) : IllegalStateException(message)

internal data class SafeTensorsConversionProgress(
    val phase: String,
    val completedSteps: Int,
    val totalSteps: Int,
    val detail: String
)

internal data class SafeTensorsConversionResult(
    val bundleDir: File,
    val manifestFile: File,
    val arch: SafeTensorsArch,
    val totalTensorsWritten: Int,
    val fusedLoraLayerCount: Int,
    val weightFiles: List<File>,
    val clipSkip: Int = 1,
    val quantBits: Int = 8
)

private data class LoraLayerPair(
    val canonicalKey: String,
    val downName: String,
    val upName: String,
    val alphaName: String?
)

internal typealias SafeTensorsNativeRewriter = (
    fusedSafeTensors: File,
    templateDir: File,
    outputDir: File,
    arch: SafeTensorsArch,
    quantBits: Int,
    clipSkip: Int
) -> Unit

/**
 * Clean-room SafeTensors (+ multi Kohya/Diffusers LoRA + CLIP Skip 1/2) to MNN converter.
 * Fuses multiple LoRA adapters in FP32 and invokes MNN FlatBuffers external-weight serialization
 * backed by an installed same-architecture `.mnn` template (refusing to fake SafeTensors as
 * `.mnn.weight` when no template exists).
 */
internal object SafeTensorsMnnConverter {

    fun convertToBundle(
        baseCheckpoint: File,
        targetBundleDir: File,
        bundleDisplayName: String,
        loraCheckpoint: File? = null,
        loraStrength: Float = 1.0f,
        precision: SafeTensorsWeightPrecision = SafeTensorsWeightPrecision.FP16,
        templateBundleDir: File? = null,
        onProgress: (SafeTensorsConversionProgress) -> Unit = {},
        checkCancelled: () -> Unit = {}
    ): SafeTensorsConversionResult = convertToBundle(
        baseCheckpoint = baseCheckpoint,
        targetBundleDir = targetBundleDir,
        bundleDisplayName = bundleDisplayName,
        loras = listOfNotNull(loraCheckpoint?.let { SafeTensorsLoraSpec(it, loraStrength) }),
        precision = precision,
        clipSkip = 1,
        quantBits = if (precision == SafeTensorsWeightPrecision.FP16) 8 else 16,
        templateBundleDir = templateBundleDir,
        autoTemplateCandidates = emptyList(),
        nativeRewriter = null,
        onProgress = onProgress,
        checkCancelled = checkCancelled
    )

    fun convertToBundle(
        baseCheckpoint: File,
        targetBundleDir: File,
        bundleDisplayName: String,
        loras: List<SafeTensorsLoraSpec> = emptyList(),
        precision: SafeTensorsWeightPrecision = SafeTensorsWeightPrecision.FP16,
        clipSkip: Int = 1,
        quantBits: Int = 8,
        templateBundleDir: File? = null,
        autoTemplateCandidates: List<File> = emptyList(),
        nativeRewriter: SafeTensorsNativeRewriter? = null,
        onProgress: (SafeTensorsConversionProgress) -> Unit = {},
        checkCancelled: () -> Unit = {}
    ): SafeTensorsConversionResult {
        val normalizedClipSkip = if (clipSkip == 2) 2 else 1
        val normalizedQuantBits = if (quantBits == 16) 16 else 8

        checkCancelled()
        onProgress(SafeTensorsConversionProgress("inspecting", 0, 4, baseCheckpoint.name))

        val baseIndex = SafeTensorsReader.readIndex(baseCheckpoint)
        val arch = SafeTensorsArch.infer(baseIndex.tensors.keys)

        val resolvedTemplate = resolveTemplateDir(templateBundleDir, autoTemplateCandidates)
        val loadedLoras = loras.mapNotNull { spec ->
            val strength = spec.strength.takeIf { it.isFinite() }?.coerceIn(-2f, 2f) ?: 1.0f
            if (strength == 0f || !spec.file.isFile) return@mapNotNull null
            val idx = SafeTensorsReader.readIndex(spec.file)
            Triple(spec.file, idx, indexLoraPairs(idx) to strength)
        }

        checkCancelled()
        onProgress(SafeTensorsConversionProgress("fusing", 1, 4, "Merging ${loadedLoras.size} LoRA adapter(s)"))

        val fusedTensors = linkedMapOf<String, SafeTensorData>()
        var fusedCount = 0
        for ((name, entry) in baseIndex.tensors) {
            checkCancelled()
            var values = SafeTensorsReader.readTensorAsFloatArray(baseCheckpoint, baseIndex, name)
            for ((loraFile, loraIndex, pairsAndStrength) in loadedLoras) {
                val (pairs, strength) = pairsAndStrength
                val pair = matchLoraPair(name, pairs) ?: continue
                val merged = applyLoraDeltaIfCompatible(
                    baseValues = values,
                    baseShape = entry.shape,
                    loraFile = loraFile,
                    loraIndex = loraIndex,
                    pair = pair,
                    strength = strength
                )
                if (merged != null) {
                    values = merged
                    fusedCount += 1
                }
            }
            val outDType = when (entry.dtype) {
                SafeTensorDType.I8, SafeTensorDType.U8, SafeTensorDType.I32, SafeTensorDType.I64 -> entry.dtype
                else -> precision.dtype
            }
            fusedTensors[name] = SafeTensorData(outDType, entry.shape, values)
        }

        checkCancelled()
        if (resolvedTemplate == null) {
            throw SafeTensorsMissingTemplateException(
                arch = arch,
                message = "未检测到同架构（${arch.wireName.uppercase()}）的 MNN 基础图结构模板（需含 unet.mnn）。" +
                    "请直接通过 sd-native 导入以直接运行 SafeTensors 与动态 LoRA，或先安装/指定一个同架构 MNN 基础包后再转换。"
            )
        }

        val parentDir = targetBundleDir.parentFile
            ?: error("Target bundle directory must have a parent directory: ${targetBundleDir.absolutePath}")
        parentDir.mkdirs()
        val stagingDir = File(parentDir, ".st-convert-${UUID.randomUUID()}")
        try {
            check(stagingDir.mkdirs()) { "Unable to create conversion staging directory." }
            onProgress(SafeTensorsConversionProgress("writing", 2, 4, "Building MNN FlatBuffer & weights"))

            val tempFusedSafeTensors = File(stagingDir, ".fused-checkpoint.safetensors")
            SafeTensorsReader.writeTensors(
                tempFusedSafeTensors,
                fusedTensors,
                mapOf("arch" to arch.wireName)
            )
            checkCancelled()

            val effectiveRewriter = nativeRewriter ?: defaultNativeRewriter()
            effectiveRewriter(
                tempFusedSafeTensors,
                resolvedTemplate,
                stagingDir,
                arch,
                normalizedQuantBits,
                normalizedClipSkip
            )
            tempFusedSafeTensors.delete()

            checkCancelled()
            copyTemplateTokenizerSidecars(resolvedTemplate, stagingDir, checkCancelled)

            val writtenWeights = stagingDir.listFiles()
                .orEmpty()
                .filter { it.isFile && (it.name.endsWith(".mnn.weight") || it.name.endsWith("_emb.bin")) }
                .sortedBy { it.name }
            check(File(stagingDir, "unet.mnn").isFile && File(stagingDir, "unet.mnn.weight").isFile) {
                "Native MNN FlatBuffer serialization did not produce runnable unet.mnn + unet.mnn.weight."
            }

            onProgress(SafeTensorsConversionProgress("manifest", 3, 4, "Finalizing bundle manifest"))
            val manifestFile = File(stagingDir, "manifest.json")
            writeConversionManifest(
                manifestFile = manifestFile,
                bundleId = targetBundleDir.name,
                displayName = bundleDisplayName,
                arch = arch,
                precision = precision,
                clipSkip = normalizedClipSkip,
                quantBits = normalizedQuantBits,
                fusedLoraCount = fusedCount,
                stagingDir = stagingDir
            )

            checkCancelled()
            if (targetBundleDir.exists()) {
                check(targetBundleDir.deleteRecursively()) {
                    "Unable to replace existing bundle directory: ${targetBundleDir.absolutePath}"
                }
            }
            check(stagingDir.renameTo(targetBundleDir)) {
                "Unable to commit converted bundle to ${targetBundleDir.absolutePath}"
            }

            onProgress(SafeTensorsConversionProgress("done", 4, 4, targetBundleDir.name))
            return SafeTensorsConversionResult(
                bundleDir = targetBundleDir,
                manifestFile = File(targetBundleDir, "manifest.json"),
                arch = arch,
                totalTensorsWritten = baseIndex.tensors.size,
                fusedLoraLayerCount = fusedCount,
                weightFiles = writtenWeights.map { File(targetBundleDir, it.name) },
                clipSkip = normalizedClipSkip,
                quantBits = normalizedQuantBits
            )
        } finally {
            if (stagingDir.exists()) {
                runCatching { stagingDir.deleteRecursively() }
            }
        }
    }

    private fun resolveTemplateDir(explicit: File?, candidates: List<File>): File? {
        fun validTemplate(dir: File?): File? =
            dir?.takeIf { it.isDirectory && File(it, "unet.mnn").isFile }
        validTemplate(explicit)?.let { return it }
        for (c in candidates) {
            validTemplate(c)?.let { return it }
        }
        return null
    }

    private fun defaultNativeRewriter(): SafeTensorsNativeRewriter =
        { fusedSafeTensors, templateDir, outputDir, arch, quantBits, clipSkip ->
            require(NativeMnnDiffusionBridge.isAvailable) {
                "MNN native converter library is unavailable in this environment."
            }
            val req = JSONObject()
                .put("fusedSafeTensorsPath", fusedSafeTensors.absolutePath)
                .put("templateBundleDir", templateDir.absolutePath)
                .put("outputDir", outputDir.absolutePath)
                .put("arch", arch.wireName)
                .put("quantBits", quantBits)
                .put("clipSkip", clipSkip)
                .toString()
            val resp = JSONObject(NativeMnnDiffusionBridge().convertSafeTensorsToMnnBundleJson(req))
            require(resp.optBoolean("ok", false)) {
                resp.optString("error").ifBlank { "Native MNN FlatBuffer conversion failed." }
            }
        }

    internal fun classifyComponentGroup(tensorName: String): String {
        val lower = tensorName.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("model.diffusion_model.") || lower.startsWith("unet.") ||
                "diffusion_model" in lower -> "unet"
            lower.startsWith("first_stage_model.") || lower.startsWith("vae.") -> "vae"
            lower.startsWith("cond_stage_model.") || lower.startsWith("conditioner.") ||
                lower.startsWith("text_encoder") -> "clip"
            else -> "other"
        }
    }

    private fun indexLoraPairs(loraIndex: SafeTensorsIndex): Map<String, LoraLayerPair> {
        val downs = mutableMapOf<String, String>()
        val ups = mutableMapOf<String, String>()
        val alphas = mutableMapOf<String, String>()
        for (key in loraIndex.tensors.keys) {
            when {
                key.endsWith(".lora_down.weight") ->
                    downs[canonicalLoraStem(key.removeSuffix(".lora_down.weight"))] = key
                key.endsWith(".lora_A.weight") ->
                    downs[canonicalLoraStem(key.removeSuffix(".lora_A.weight"))] = key
                key.endsWith(".lora_up.weight") ->
                    ups[canonicalLoraStem(key.removeSuffix(".lora_up.weight"))] = key
                key.endsWith(".lora_B.weight") ->
                    ups[canonicalLoraStem(key.removeSuffix(".lora_B.weight"))] = key
                key.endsWith(".alpha") ->
                    alphas[canonicalLoraStem(key.removeSuffix(".alpha"))] = key
            }
        }
        return buildMap {
            for ((stem, downKey) in downs) {
                val upKey = ups[stem] ?: continue
                put(stem, LoraLayerPair(stem, downKey, upKey, alphas[stem]))
            }
        }
    }

    private fun matchLoraPair(baseWeightName: String, loraPairs: Map<String, LoraLayerPair>): LoraLayerPair? {
        if (!baseWeightName.endsWith(".weight")) return null
        val stem = canonicalLoraStem(baseWeightName.removeSuffix(".weight"))
        loraPairs[stem]?.let { return it }
        val normalized = normalizeSegmentTokens(stem)
        return loraPairs.entries.firstOrNull { (k, _) -> normalizeSegmentTokens(k) == normalized }?.value
    }

    private fun canonicalLoraStem(raw: String): String {
        var s = raw
        val prefixes = listOf(
            "model.diffusion_model.",
            "cond_stage_model.",
            "conditioner.embedders.0.",
            "conditioner.embedders.1.",
            "lora_unet_",
            "lora_te1_",
            "lora_te2_",
            "lora_te_",
            "unet."
        )
        for (p in prefixes) {
            if (s.startsWith(p)) {
                s = s.removePrefix(p)
                break
            }
        }
        return s.lowercase(Locale.ROOT)
    }

    private fun normalizeSegmentTokens(stem: String): String =
        stem.replace('.', '_')
            .replace('-', '_')
            .trim('_')

    private fun applyLoraDeltaIfCompatible(
        baseValues: FloatArray,
        baseShape: List<Long>,
        loraFile: File,
        loraIndex: SafeTensorsIndex,
        pair: LoraLayerPair,
        strength: Float
    ): FloatArray? {
        val downEntry = loraIndex.tensors[pair.downName] ?: return null
        val upEntry = loraIndex.tensors[pair.upName] ?: return null
        if (downEntry.shape.size < 2 || upEntry.shape.size < 2) return null

        val rank = downEntry.shape[0].toInt()
        if (rank <= 0) return null
        val upRank = upEntry.shape[1].toInt()
        if (upRank != rank) return null

        val outDim = upEntry.shape[0].toInt()
        val inDim = downEntry.shape.drop(1).fold(1L) { a, b -> a * b }.toInt()
        if (outDim <= 0 || inDim <= 0) return null

        val expectedElems = outDim * inDim
        if (baseValues.size != expectedElems) return null
        if (baseShape.isEmpty() || baseShape[0].toInt() != outDim) return null

        val downValues = SafeTensorsReader.readTensorAsFloatArray(loraFile, loraIndex, pair.downName)
        val upValues = SafeTensorsReader.readTensorAsFloatArray(loraFile, loraIndex, pair.upName)
        if (downValues.size != rank * inDim) return null
        val upExtra = upEntry.shape.drop(2).fold(1L) { a, b -> a * b }.toInt()
        if (upExtra != 1 || upValues.size != outDim * rank) return null

        val alpha = pair.alphaName?.let { alphaKey ->
            runCatching {
                SafeTensorsReader.readTensorAsFloatArray(loraFile, loraIndex, alphaKey).firstOrNull()
            }.getOrNull()
        } ?: rank.toFloat()

        val scale = (alpha / rank.toFloat()) * strength
        val result = baseValues.copyOf()
        for (o in 0 until outDim) {
            val rowOffset = o * inDim
            val upRowOffset = o * rank
            for (i in 0 until inDim) {
                var dot = 0f
                for (r in 0 until rank) {
                    dot += upValues[upRowOffset + r] * downValues[r * inDim + i]
                }
                result[rowOffset + i] += scale * dot
            }
        }
        return result
    }

    private fun copyTemplateTokenizerSidecars(
        templateDir: File,
        stagingDir: File,
        checkCancelled: () -> Unit
    ) {
        val canonicalTemplate = templateDir.canonicalFile
        templateDir.walkTopDown()
            .filter { it.isFile }
            .forEach { src ->
                checkCancelled()
                val rel = src.canonicalFile.relativeTo(canonicalTemplate).invariantSeparatorsPath
                if (rel == "manifest.json" || rel.endsWith(".mnn") || rel.endsWith(".mnn.weight")) return@forEach
                val allowed = rel.endsWith(".txt") ||
                    rel.endsWith(".json") ||
                    rel.endsWith(".mtok") ||
                    rel.endsWith(".bin")
                if (!allowed) return@forEach
                val dst = File(stagingDir, rel)
                if (dst.exists()) return@forEach
                dst.parentFile?.mkdirs()
                src.copyTo(dst, overwrite = true)
            }
    }

    private fun writeConversionManifest(
        manifestFile: File,
        bundleId: String,
        displayName: String,
        arch: SafeTensorsArch,
        precision: SafeTensorsWeightPrecision,
        clipSkip: Int,
        quantBits: Int,
        fusedLoraCount: Int,
        stagingDir: File
    ) {
        val componentsArray = JSONArray()
        val files = stagingDir.walkTopDown()
            .filter { it.isFile && it.name != "manifest.json" }
            .sortedBy { it.relativeTo(stagingDir).invariantSeparatorsPath }
            .toList()
        files.forEach { file ->
            val rel = file.relativeTo(stagingDir).invariantSeparatorsPath
            componentsArray.put(
                JSONObject()
                    .put("path", rel)
                    .put("sizeBytes", file.length())
                    .put("sha256", sha256File(file))
            )
        }
        val primaryRelative = files.firstOrNull { it.name == "unet.mnn" }?.name
            ?: files.firstOrNull { it.name == "unet.mnn.weight" }?.name
            ?: files.firstOrNull()?.relativeTo(stagingDir)?.invariantSeparatorsPath
            ?: "unet.mnn"
        val json = JSONObject()
            .put("schema", "mca_mnn_converted_bundle_v1")
            .put("id", bundleId)
            .put("displayName", displayName)
            .put("runtime", "MNN_DIFFUSION")
            .put("family", arch.family.name)
            .put("arch", arch.wireName)
            .put("precision", precision.wireName)
            .put("quantBits", quantBits)
            .put("clipSkip", clipSkip)
            .put("fusedLoraLayerCount", fusedLoraCount)
            .put("primary", primaryRelative)
            .put("componentCount", files.size)
            .put("components", componentsArray)
        manifestFile.writeText(json.toString(2), Charsets.UTF_8)
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(128 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
