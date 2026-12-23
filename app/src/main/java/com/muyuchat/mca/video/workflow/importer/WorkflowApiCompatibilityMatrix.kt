package com.muyuchat.mca.video.workflow.importer

import com.muyuchat.core.video.contract.VideoErrorCode
import com.muyuchat.mca.video.model.VideoModelComponentRole
import com.muyuchat.mca.video.model.Wan22Ti2v5bProfiles

/**
 * The frozen API-format workflow support matrix (V2-01/V2-02).
 *
 * Only the class_types, inputs and outputs listed here are accepted. Everything else is
 * rejected with a diagnostic instead of being dropped or guessed. Link inputs carry the exact
 * source class_types they may consume; a two-element array on any other field is a type error.
 */
enum class WorkflowApiInputKind { STRING, INTEGER, DECIMAL, LINK }

data class WorkflowApiInputSpec(
    val name: String,
    val kind: WorkflowApiInputKind,
    val required: Boolean,
    /** For LINK inputs: the class_types allowed to feed this input. Empty = any supported. */
    val sourceClassTypes: Set<String> = emptySet(),
    /** For LINK inputs: allowed output indices per source class; missing key = any in range. */
    val sourceOutputIndexes: Map<String, Set<Int>> = emptyMap(),
    val note: String = "",
)

data class WorkflowApiNodeSpec(
    val classType: String,
    val role: String,
    val inputs: List<WorkflowApiInputSpec>,
    val outputNames: List<String>,
) {
    val outputCount: Int get() = outputNames.size

    val inputsByName: Map<String, WorkflowApiInputSpec> = inputs.associateBy { it.name }

    fun input(name: String): WorkflowApiInputSpec? = inputsByName[name]
}

/** One pinned model profile the importer can bind a workflow loader triple to. */
data class WorkflowApiModelProfileBinding(
    val modelId: String,
    val profileRevision: String,
    val ditFileName: String,
    val encoderFileName: String,
    val vaeFileName: String,
)

enum class WorkflowApiModelRole { DIT, TEXT_ENCODER, VAE }

data class WorkflowApiModelBindingIssue(
    val roles: Set<WorkflowApiModelRole>,
    val message: String,
)

sealed class WorkflowApiModelBindingResult {
    data class Bound(val profile: WorkflowApiModelProfileBinding) : WorkflowApiModelBindingResult()

    data class Unbound(val issues: List<WorkflowApiModelBindingIssue>) : WorkflowApiModelBindingResult()
}

enum class WorkflowApiWarningTarget { LATENT, CLIP, SAMPLER, SAVE }

data class WorkflowApiMappingWarning(
    val target: WorkflowApiWarningTarget,
    val input: String,
    val message: String,
)

/** Typed input failure from the compatibility readers; the importer turns it into a Rejected preview. */
class WorkflowApiValueFailure(
    val code: VideoErrorCode,
    val nodeId: String?,
    val path: String,
    override val message: String,
) : RuntimeException(message)

object WorkflowApiCompatibilityMatrix {

    const val MAPPING_VERSION = "comfy-api/2026-10-25"

    const val UNET_LOADER = "UNETLoader"
    const val CLIP_LOADER = "CLIPLoader"
    const val VAE_LOADER = "VAELoader"
    const val CLIP_TEXT_ENCODE = "CLIPTextEncode"
    const val EMPTY_LATENT = "EmptyHunyuanLatentVideo"
    const val WAN_IMAGE_TO_VIDEO = "WanImageToVideo"
    const val LOAD_IMAGE = "LoadImage"
    const val MODEL_SAMPLING_SD3 = "ModelSamplingSD3"
    const val K_SAMPLER = "KSampler"
    const val VAE_DECODE = "VAEDecode"
    const val CREATE_VIDEO = "CreateVideo"
    const val SAVE_VIDEO = "SaveVideo"
    const val LORA_LOADER = "LoraLoader"
    const val LORA_LOADER_MODEL_ONLY = "LoraLoaderModelOnly"

    private fun link(name: String, required: Boolean, vararg sources: Pair<String, Set<Int>>): WorkflowApiInputSpec =
        WorkflowApiInputSpec(
            name = name,
            kind = WorkflowApiInputKind.LINK,
            required = required,
            sourceClassTypes = sources.map { it.first }.toSet(),
            sourceOutputIndexes = sources.toMap(),
        )

    val NODE_SPECS: List<WorkflowApiNodeSpec> = listOf(
        WorkflowApiNodeSpec(
            classType = UNET_LOADER,
            role = "DiT 模型加载；unet_name 参与固定 profile 文件名绑定",
            inputs = listOf(
                WorkflowApiInputSpec("unet_name", WorkflowApiInputKind.STRING, required = true),
                WorkflowApiInputSpec("weight_dtype", WorkflowApiInputKind.STRING, required = true),
            ),
            outputNames = listOf("MODEL"),
        ),
        WorkflowApiNodeSpec(
            classType = CLIP_LOADER,
            role = "UMT5 文本编码器加载；type 必须为 wan",
            inputs = listOf(
                WorkflowApiInputSpec("clip_name", WorkflowApiInputKind.STRING, required = true),
                WorkflowApiInputSpec("type", WorkflowApiInputKind.STRING, required = true),
                WorkflowApiInputSpec("device", WorkflowApiInputKind.STRING, required = false),
            ),
            outputNames = listOf("CLIP"),
        ),
        WorkflowApiNodeSpec(
            classType = VAE_LOADER,
            role = "Wan2.2 5B VAE 加载；vae_name 参与固定 profile 文件名绑定",
            inputs = listOf(
                WorkflowApiInputSpec("vae_name", WorkflowApiInputKind.STRING, required = true),
            ),
            outputNames = listOf("VAE"),
        ),
        WorkflowApiNodeSpec(
            classType = LORA_LOADER,
            role = "LoRA 叠加（MODEL+CLIP）；按链式顺序展平为 comfy.loras 并提示本地配对",
            inputs = listOf(
                link("model", true, UNET_LOADER to setOf(0), LORA_LOADER to setOf(0), LORA_LOADER_MODEL_ONLY to setOf(0)),
                link("clip", true, CLIP_LOADER to setOf(0), LORA_LOADER to setOf(1)),
                WorkflowApiInputSpec("lora_name", WorkflowApiInputKind.STRING, required = true),
                WorkflowApiInputSpec("strength_model", WorkflowApiInputKind.DECIMAL, required = true),
                WorkflowApiInputSpec("strength_clip", WorkflowApiInputKind.DECIMAL, required = true),
            ),
            outputNames = listOf("MODEL", "CLIP"),
        ),
        WorkflowApiNodeSpec(
            classType = LORA_LOADER_MODEL_ONLY,
            role = "仅模型 LoRA 叠加（MODEL）；按链式顺序展平为 comfy.loras 并提示本地配对",
            inputs = listOf(
                link("model", true, UNET_LOADER to setOf(0), LORA_LOADER to setOf(0), LORA_LOADER_MODEL_ONLY to setOf(0)),
                WorkflowApiInputSpec("lora_name", WorkflowApiInputKind.STRING, required = true),
                WorkflowApiInputSpec("strength_model", WorkflowApiInputKind.DECIMAL, required = true),
            ),
            outputNames = listOf("MODEL"),
        ),
        WorkflowApiNodeSpec(
            classType = CLIP_TEXT_ENCODE,
            role = "文本条件；由 KSampler positive/negative 的连线方向决定正负",
            inputs = listOf(
                WorkflowApiInputSpec("text", WorkflowApiInputKind.STRING, required = true),
                link("clip", true, CLIP_LOADER to setOf(0), LORA_LOADER to setOf(1)),
            ),
            outputNames = listOf("CONDITIONING"),
        ),
        WorkflowApiNodeSpec(
            classType = EMPTY_LATENT,
            role = "文生视频条件几何与 latent 源",
            inputs = listOf(
                WorkflowApiInputSpec("width", WorkflowApiInputKind.INTEGER, required = true),
                WorkflowApiInputSpec("height", WorkflowApiInputKind.INTEGER, required = true),
                WorkflowApiInputSpec("length", WorkflowApiInputKind.INTEGER, required = true),
                WorkflowApiInputSpec("batch_size", WorkflowApiInputKind.INTEGER, required = true),
            ),
            outputNames = listOf("LATENT"),
        ),
        WorkflowApiNodeSpec(
            classType = WAN_IMAGE_TO_VIDEO,
            role = "图生视频条件几何；输出 2 为 latent，start_image 来自 LoadImage",
            inputs = listOf(
                link("positive", false, CLIP_TEXT_ENCODE to setOf(0)),
                link("negative", false, CLIP_TEXT_ENCODE to setOf(0)),
                link("vae", false, VAE_LOADER to setOf(0)),
                WorkflowApiInputSpec("width", WorkflowApiInputKind.INTEGER, required = true),
                WorkflowApiInputSpec("height", WorkflowApiInputKind.INTEGER, required = true),
                WorkflowApiInputSpec("length", WorkflowApiInputKind.INTEGER, required = true),
                WorkflowApiInputSpec("batch_size", WorkflowApiInputKind.INTEGER, required = true),
                link("start_image", true, LOAD_IMAGE to setOf(0)),
                link("end_image", false, LOAD_IMAGE to setOf(0)),
            ),
            outputNames = listOf("positive", "negative", "latent"),
        ),
        WorkflowApiNodeSpec(
            classType = LOAD_IMAGE,
            role = "图生视频输入图；仅记录来源名，导入不视为本地已验证资产",
            inputs = listOf(
                WorkflowApiInputSpec("image", WorkflowApiInputKind.STRING, required = true),
                WorkflowApiInputSpec("upload", WorkflowApiInputKind.STRING, required = false),
            ),
            outputNames = listOf("IMAGE", "MASK"),
        ),
        WorkflowApiNodeSpec(
            classType = MODEL_SAMPLING_SD3,
            role = "flow shift 映射",
            inputs = listOf(
                WorkflowApiInputSpec("shift", WorkflowApiInputKind.DECIMAL, required = true),
                link("model", true, UNET_LOADER to setOf(0), LORA_LOADER to setOf(0), LORA_LOADER_MODEL_ONLY to setOf(0)),
            ),
            outputNames = listOf("MODEL"),
        ),
        WorkflowApiNodeSpec(
            classType = K_SAMPLER,
            role = "采样参数；只有 euler/normal/denoise=1 可精确映射",
            inputs = listOf(
                WorkflowApiInputSpec("seed", WorkflowApiInputKind.INTEGER, required = true),
                WorkflowApiInputSpec("steps", WorkflowApiInputKind.INTEGER, required = true),
                WorkflowApiInputSpec("cfg", WorkflowApiInputKind.DECIMAL, required = true),
                WorkflowApiInputSpec("sampler_name", WorkflowApiInputKind.STRING, required = true),
                WorkflowApiInputSpec("scheduler", WorkflowApiInputKind.STRING, required = true),
                WorkflowApiInputSpec("denoise", WorkflowApiInputKind.DECIMAL, required = true),
                link(
                    "model",
                    true,
                    UNET_LOADER to setOf(0),
                    MODEL_SAMPLING_SD3 to setOf(0),
                ),
                link(
                    "positive",
                    true,
                    CLIP_TEXT_ENCODE to setOf(0),
                    WAN_IMAGE_TO_VIDEO to setOf(0),
                ),
                link(
                    "negative",
                    true,
                    CLIP_TEXT_ENCODE to setOf(0),
                    WAN_IMAGE_TO_VIDEO to setOf(1),
                ),
                link(
                    "latent_image",
                    true,
                    EMPTY_LATENT to setOf(0),
                    WAN_IMAGE_TO_VIDEO to setOf(2, 0),
                ),
            ),
            outputNames = listOf("LATENT"),
        ),
        WorkflowApiNodeSpec(
            classType = VAE_DECODE,
            role = "latent 解码",
            inputs = listOf(
                link("samples", true, K_SAMPLER to setOf(0)),
                link("vae", true, VAE_LOADER to setOf(0)),
            ),
            outputNames = listOf("IMAGE"),
        ),
        WorkflowApiNodeSpec(
            classType = CREATE_VIDEO,
            role = "帧率映射",
            inputs = listOf(
                link("images", true, VAE_DECODE to setOf(0)),
                WorkflowApiInputSpec("fps", WorkflowApiInputKind.INTEGER, required = true),
            ),
            outputNames = listOf("VIDEO"),
        ),
        WorkflowApiNodeSpec(
            classType = SAVE_VIDEO,
            role = "输出根；format/codec 只作元数据约束",
            inputs = listOf(
                link("video", true, CREATE_VIDEO to setOf(0)),
                WorkflowApiInputSpec("filename_prefix", WorkflowApiInputKind.STRING, required = false),
                WorkflowApiInputSpec("format", WorkflowApiInputKind.STRING, required = false),
                WorkflowApiInputSpec("codec", WorkflowApiInputKind.STRING, required = false),
            ),
            outputNames = emptyList(),
        ),
    )

    private val byClassType: Map<String, WorkflowApiNodeSpec> = NODE_SPECS.associateBy { it.classType }

    fun nodeSpec(classType: String): WorkflowApiNodeSpec? = byClassType[classType]

    val supportedClassTypes: Set<String> get() = byClassType.keys

    val modelProfiles: List<WorkflowApiModelProfileBinding> = Wan22Ti2v5bProfiles.ALL.map { manifest ->
        WorkflowApiModelProfileBinding(
            modelId = manifest.modelId,
            profileRevision = manifest.revision,
            ditFileName = baseFileName(manifest.componentFor(VideoModelComponentRole.DIT).relativePath),
            encoderFileName = baseFileName(
                manifest.componentFor(VideoModelComponentRole.TEXT_ENCODER_UMT5_XXL).relativePath,
            ),
            vaeFileName = baseFileName(manifest.componentFor(VideoModelComponentRole.VAE_WAN22_5B).relativePath),
        )
    }

    fun baseFileName(path: String): String =
        path.substringAfterLast('/').substringAfterLast('\\')

    /** Detects MiniMax-H3 loader triples so H3 ComfyUI API graphs bind cleanly without silent loss. */
    fun isMiniMaxH3Profile(unetName: String, clipName: String, vaeName: String): Boolean {
        val u = baseFileName(unetName).lowercase()
        val c = baseFileName(clipName).lowercase()
        val v = baseFileName(vaeName).lowercase()
        return u.contains("minimax_h3") || c.contains("minimax-h3") || c.contains("minimax_h3") || v.contains("minimax_h3")
    }

    /**
     * Binds the three workflow loader file names to one pinned profile. A role present in no
     * profile, or roles split across profiles, yields Unbound with role-anchored issues.
     */
    fun bindModelFiles(unetName: String, clipName: String, vaeName: String): WorkflowApiModelBindingResult {
        val profiles = modelProfiles
        val unetBase = baseFileName(unetName)
        val clipBase = baseFileName(clipName)
        val vaeBase = baseFileName(vaeName)
        val ditMatches = profiles.filter { it.ditFileName == unetBase }
        val clipMatches = profiles.filter { it.encoderFileName == clipBase }
        val vaeMatches = profiles.filter { it.vaeFileName == vaeBase }
        val common = profiles.filter { it in ditMatches && it in clipMatches && it in vaeMatches }
        if (common.size == 1) return WorkflowApiModelBindingResult.Bound(common.single())

        val issues = mutableListOf<WorkflowApiModelBindingIssue>()
        if (ditMatches.isEmpty()) {
            issues += WorkflowApiModelBindingIssue(
                roles = setOf(WorkflowApiModelRole.DIT),
                message = "unet_name '$unetName' 不是固定 profile 的 DiT 文件名" +
                    "（${profiles.joinToString("/") { it.ditFileName }}）；仍可导入，但需模型库绑定校验",
            )
        }
        if (clipMatches.isEmpty()) {
            issues += WorkflowApiModelBindingIssue(
                roles = setOf(WorkflowApiModelRole.TEXT_ENCODER),
                message = "clip_name '$clipName' 不是固定 profile 的文本编码器文件名" +
                    "（${profiles.joinToString("/") { it.encoderFileName }}）；仍可导入，但需模型库绑定校验",
            )
        }
        if (vaeMatches.isEmpty()) {
            issues += WorkflowApiModelBindingIssue(
                roles = setOf(WorkflowApiModelRole.VAE),
                message = "vae_name '$vaeName' 不是固定 profile 的 VAE 文件名" +
                    "（${profiles.joinToString("/") { it.vaeFileName }}）；仍可导入，但需模型库绑定校验",
            )
        }
        if (common.size > 1) {
            issues += WorkflowApiModelBindingIssue(
                roles = setOf(WorkflowApiModelRole.DIT),
                message = "多个固定 profile 共用这些文件名，无法唯一绑定模型角色；runnable=false",
            )
        } else if (ditMatches.isNotEmpty() && clipMatches.isNotEmpty() && vaeMatches.isNotEmpty()) {
            issues += WorkflowApiModelBindingIssue(
                roles = setOf(WorkflowApiModelRole.DIT, WorkflowApiModelRole.TEXT_ENCODER, WorkflowApiModelRole.VAE),
                message = "UNET/CLIP/VAE 文件名分别匹配不同固定 profile，无法确认同一 manifest；runnable=false",
            )
        }
        return WorkflowApiModelBindingResult.Unbound(issues)
    }

    /** Converts an exact JSON decimal to a fixed-point value at [targetScale] digits, HALF_UP. */
    fun toFixedScale(value: WorkflowApiJsonValue.NumberValue, targetScale: Int = 3): Long? {
        require(targetScale in 0..WORKFLOW_API_JSON_MAX_SCALE) { "target scale out of range" }
        if (value.unscaled == Long.MIN_VALUE) return null
        if (value.scale <= targetScale) {
            val factor = pow10(targetScale - value.scale)
            return try {
                Math.multiplyExact(value.unscaled, factor)
            } catch (_: ArithmeticException) {
                null
            }
        }
        val divisor = pow10(value.scale - targetScale)
        val negative = value.unscaled < 0
        val magnitude = if (negative) -value.unscaled else value.unscaled
        val quotient = magnitude / divisor
        val remainder = magnitude % divisor
        val rounded = if (remainder * 2 >= divisor) quotient + 1 else quotient
        return if (negative) -rounded else rounded
    }

    /** Checks the fixed-value rules that cannot be represented exactly by the MCA contract. */
    fun mappingWarnings(
        batchSize: Long,
        clipType: String,
        samplerName: String,
        scheduler: String,
        denoise: WorkflowApiJsonValue.NumberValue,
        saveFormat: String?,
        saveCodec: String?,
    ): List<WorkflowApiMappingWarning> = buildList {
        if (batchSize != 1L) {
            add(
                WorkflowApiMappingWarning(
                    WorkflowApiWarningTarget.LATENT,
                    "batch_size",
                    "batch_size=$batchSize 无法在 MCA 单视频图中精确表达；runnable=false",
                ),
            )
        }
        if (clipType != "wan") {
            add(
                WorkflowApiMappingWarning(
                    WorkflowApiWarningTarget.CLIP,
                    "type",
                    "CLIPLoader.type='$clipType' 不是 wan；需要模型库绑定校验",
                ),
            )
        }
        if (samplerName != "euler") {
            add(
                WorkflowApiMappingWarning(
                    WorkflowApiWarningTarget.SAMPLER,
                    "sampler_name",
                    "sampler_name='$samplerName' 不能精确映射；仅 euler 可运行",
                ),
            )
        }
        if (scheduler != "normal") {
            add(
                WorkflowApiMappingWarning(
                    WorkflowApiWarningTarget.SAMPLER,
                    "scheduler",
                    "scheduler='$scheduler' 不能精确映射；仅 normal 可运行",
                ),
            )
        }
        if (denoise.scale != 0 || denoise.unscaled != 1L) {
            add(
                WorkflowApiMappingWarning(
                    WorkflowApiWarningTarget.SAMPLER,
                    "denoise",
                    "denoise=${formatDecimal(denoise)} 不能精确映射；仅 1.0 可运行",
                ),
            )
        }
        if (saveFormat != null && saveFormat.lowercase() !in setOf("mp4", "h264")) {
            add(
                WorkflowApiMappingWarning(
                    WorkflowApiWarningTarget.SAVE,
                    "format",
                    "SaveVideo.format='$saveFormat' 不支持；仅 mp4/h264 或未指定可运行",
                ),
            )
        }
        if (saveCodec != null && saveCodec.lowercase() != "h264") {
            add(
                WorkflowApiMappingWarning(
                    WorkflowApiWarningTarget.SAVE,
                    "codec",
                    "SaveVideo.codec='$saveCodec' 不支持；仅 h264 或未指定可运行",
                ),
            )
        }
    }

    fun formatDecimal(value: WorkflowApiJsonValue.NumberValue): String {
        if (value.scale == 0) return value.unscaled.toString()
        val negative = value.unscaled < 0
        val digits = (if (negative) -value.unscaled else value.unscaled)
            .toString()
            .padStart(value.scale + 1, '0')
        val split = digits.length - value.scale
        val fraction = digits.substring(split).trimEnd('0')
        return buildString {
            if (negative) append('-')
            append(digits.substring(0, split))
            if (fraction.isNotEmpty()) append('.').append(fraction)
        }
    }

    private fun pow10(exponent: Int): Long {
        var value = 1L
        repeat(exponent) { value *= 10L }
        return value
    }
}

/** Typed accessors for a parsed node. The parser guarantees these shapes; failures stay explicit. */
fun WorkflowApiNode.linkInput(name: String): WorkflowApiInputValue.Link {
    val value = inputs[name] ?: failInput(VideoErrorCode.WORKFLOW_INVALID, name, "缺少输入 '$name'")
    return value as? WorkflowApiInputValue.Link
        ?: failInput(VideoErrorCode.WORKFLOW_TYPE_MISMATCH, name, "输入 '$name' 必须是引用")
}

fun WorkflowApiNode.stringInput(name: String): String {
    val value = literalValue(name) ?: failInput(VideoErrorCode.WORKFLOW_INVALID, name, "缺少字符串输入 '$name'")
    return (value as? WorkflowApiJsonValue.StringValue)?.value
        ?: failInput(VideoErrorCode.WORKFLOW_TYPE_MISMATCH, name, "输入 '$name' 必须是字符串")
}

fun WorkflowApiNode.optionalStringInput(name: String): String? {
    val inputValue = inputs[name] ?: return null
    if (inputValue is WorkflowApiInputValue.Literal && inputValue.value is WorkflowApiJsonValue.NullValue) return null
    return stringInput(name)
}

fun WorkflowApiNode.longInput(name: String): Long {
    val value = literalValue(name) ?: failInput(VideoErrorCode.WORKFLOW_INVALID, name, "缺少整数输入 '$name'")
    val number = value as? WorkflowApiJsonValue.NumberValue
        ?: failInput(VideoErrorCode.WORKFLOW_TYPE_MISMATCH, name, "输入 '$name' 必须是整数")
    if (number.scale != 0) {
        failInput(VideoErrorCode.WORKFLOW_TYPE_MISMATCH, name, "输入 '$name' 必须是整数")
    }
    return number.unscaled
}

fun WorkflowApiNode.decimalInput(name: String): WorkflowApiJsonValue.NumberValue {
    val value = literalValue(name) ?: failInput(VideoErrorCode.WORKFLOW_INVALID, name, "缺少数值输入 '$name'")
    return value as? WorkflowApiJsonValue.NumberValue
        ?: failInput(VideoErrorCode.WORKFLOW_TYPE_MISMATCH, name, "输入 '$name' 必须是数值")
}

private fun WorkflowApiNode.literalValue(name: String): WorkflowApiJsonValue? =
    (inputs[name] as? WorkflowApiInputValue.Literal)?.value

private fun WorkflowApiNode.failInput(code: VideoErrorCode, name: String, message: String): Nothing =
    throw WorkflowApiValueFailure(code, id, "$id/inputs/$name", message)
