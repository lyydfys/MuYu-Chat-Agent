package com.muyuchat.mca

import java.io.File
import org.json.JSONObject

internal const val STABLE_DIFFUSION_COMPONENT_MODE_MANIFEST = "manifest_roles"
internal const val STABLE_DIFFUSION_COMPONENT_MODE_COMPATIBILITY = "compatibility_inference"

/**
 * Auditable stable-diffusion.cpp component selection resolved before JNI is
 * entered. Installed MCA bundles use manifest roles and fail closed. The old
 * filename inference is retained only for manually imported bundles that do
 * not declare component roles.
 */
internal data class StableDiffusionComponentSelection(
    val mode: String,
    val family: LocalImageModelFamily,
    val bundleRoot: String,
    val primaryPath: String,
    val primarySlot: String,
    val vaePath: String? = null,
    val textEncoderPath: String? = null,
    val textEncoderSlot: String? = null,
    val clipLPath: String? = null,
    val clipGPath: String? = null,
    val t5xxlPath: String? = null,
    val controlNetPath: String? = null,
    val tokenizerPath: String? = null,
    val llmVisionPath: String? = null,
    val manifestPath: String? = null,
    val requireVae: Boolean = false,
    val requireTextEncoder: Boolean = false,
    val requireTokenizer: Boolean = false
) {
    val fallback: Boolean
        get() = mode == STABLE_DIFFUSION_COMPONENT_MODE_COMPATIBILITY

    fun withControlNetPath(resolvedPath: String?): StableDiffusionComponentSelection {
        if (resolvedPath == null) return this
        controlNetPath?.let { declared ->
            require(File(declared).canonicalPath == File(resolvedPath).canonicalPath) {
                "Image profile and component manifest resolve different ControlNet files."
            }
        }
        return copy(controlNetPath = resolvedPath)
    }

    /** Requires the native bridge to consume the exact encoder proven by a language contract. */
    fun requireTextEncoderPath(resolvedPath: String): StableDiffusionComponentSelection {
        val declared = requireNotNull(textEncoderPath) {
            "Stable-diffusion component selection is missing the evidence-bound text encoder."
        }
        require(File(declared).canonicalPath == File(resolvedPath).canonicalPath) {
            "Image profile and component manifest resolve different text-encoder files."
        }
        return copy(requireTextEncoder = true)
    }

    fun putIntoNativeParams(params: JSONObject): JSONObject = params
        .put("componentSelectionMode", mode)
        .put("componentBundleRoot", bundleRoot)
        .put("componentPrimaryPath", primaryPath)
        .put("componentPrimarySlot", primarySlot)
        .put("componentVaePath", vaePath.orEmpty())
        .put("componentTextEncoderPath", textEncoderPath.orEmpty())
        .put("componentTextEncoderSlot", textEncoderSlot.orEmpty())
        .put("componentClipLPath", clipLPath.orEmpty())
        .put("componentClipGPath", clipGPath.orEmpty())
        .put("componentT5XxlPath", t5xxlPath.orEmpty())
        .put("componentControlNetPath", controlNetPath.orEmpty())
        .put("componentTokenizerPath", tokenizerPath.orEmpty())
        .put("componentLlmVisionPath", llmVisionPath.orEmpty())
        .put("componentManifestPath", manifestPath.orEmpty())
        .put("componentRequireVae", requireVae)
        .put("componentRequireTextEncoder", requireTextEncoder)
        .put("componentRequireTokenizer", requireTokenizer)

    fun toAuditJson(): JSONObject = JSONObject()
        .put("mode", mode)
        .put("fallback", fallback)
        .put("family", family.name)
        .put("bundleRoot", bundleRoot)
        .put("primarySlot", primarySlot)
        .put("primaryPath", primaryPath)
        .put("vaePath", vaePath.orEmpty())
        .put("textEncoderPath", textEncoderPath.orEmpty())
        .put("textEncoderSlot", textEncoderSlot.orEmpty())
        .put("clipLPath", clipLPath.orEmpty())
        .put("clipGPath", clipGPath.orEmpty())
        .put("t5xxlPath", t5xxlPath.orEmpty())
        .put("controlNetPath", controlNetPath.orEmpty())
        .put("tokenizerPath", tokenizerPath.orEmpty())
        .put("llmVisionPath", llmVisionPath.orEmpty())
        .put("manifestPath", manifestPath.orEmpty())
        .put("requireVae", requireVae)
        .put("requireTextEncoder", requireTextEncoder)
        .put("requireTokenizer", requireTokenizer)

    fun verifyNativeEcho(result: JSONObject): JSONObject {
        val actual = result.optJSONObject("componentSelection")
            ?: throw IllegalArgumentException(
                "stable-diffusion.cpp did not report the selected component paths."
            )
        require(actual.optString("mode") == mode) {
            "stable-diffusion.cpp component selection mode changed from $mode to ${actual.optString("mode")}."
        }
        require(actual.optBoolean("fallback", !fallback) == fallback) {
            "stable-diffusion.cpp component fallback state did not match the request."
        }
        require(actual.optString("primarySlot") == primarySlot) {
            "stable-diffusion.cpp selected an unexpected primary component slot."
        }
        requireSamePath("primaryPath", primaryPath, actual.optString("primaryPath"))
        if (fallback) {
            listOf(
                "vaePath",
                "textEncoderPath",
                "clipLPath",
                "clipGPath",
                "t5xxlPath",
                "controlNetPath",
                "tokenizerPath",
                "llmVisionPath"
            ).forEach { name ->
                actual.optString(name).takeIf { it.isNotBlank() }?.let { selectedPath ->
                    requirePathInsideBundle(name, selectedPath)
                }
            }
            return actual
        }
        requireOptionalSamePath("vaePath", vaePath, actual.optString("vaePath"))
        requireOptionalSamePath(
            "textEncoderPath",
            textEncoderPath,
            actual.optString("textEncoderPath")
        )
        if (clipLPath != null || actual.has("clipLPath")) {
            requireOptionalSamePath("clipLPath", clipLPath, actual.optString("clipLPath"))
        }
        if (clipGPath != null || actual.has("clipGPath")) {
            requireOptionalSamePath("clipGPath", clipGPath, actual.optString("clipGPath"))
        }
        if (t5xxlPath != null || actual.has("t5xxlPath")) {
            requireOptionalSamePath("t5xxlPath", t5xxlPath, actual.optString("t5xxlPath"))
        }
        requireOptionalSamePath("controlNetPath", controlNetPath, actual.optString("controlNetPath"))
        requireOptionalSamePath("tokenizerPath", tokenizerPath, actual.optString("tokenizerPath"))
        if (llmVisionPath != null || actual.has("llmVisionPath")) {
            requireOptionalSamePath("llmVisionPath", llmVisionPath, actual.optString("llmVisionPath"))
        }
        if (textEncoderPath != null) {
            require(actual.optString("textEncoderSlot") == textEncoderSlot) {
                "stable-diffusion.cpp selected an unexpected text encoder slot."
            }
        }
        return actual
    }

    private fun requirePathInsideBundle(name: String, selectedPath: String) {
        val root = File(bundleRoot).canonicalFile
        val selected = File(selectedPath).canonicalFile
        require(selected.isFile && selected.path.startsWith(root.path + File.separator)) {
            "stable-diffusion.cpp compatibility fallback selected unsafe $name=${selected.path}."
        }
    }

    private fun requireOptionalSamePath(name: String, expected: String?, actual: String) {
        if (expected == null) {
            require(actual.isBlank()) { "stable-diffusion.cpp unexpectedly selected $name=$actual." }
        } else {
            requireSamePath(name, expected, actual)
        }
    }

    private fun requireSamePath(name: String, expected: String, actual: String) {
        require(actual.isNotBlank()) { "stable-diffusion.cpp did not report $name." }
        val expectedCanonical = File(expected).canonicalPath
        val actualCanonical = File(actual).canonicalPath
        require(expectedCanonical == actualCanonical) {
            "stable-diffusion.cpp selected $name=$actualCanonical, expected $expectedCanonical."
        }
    }
}

internal fun resolveProfileControlNetPath(
    bundleRoot: File,
    profile: ImageExecutionProfile
): String? {
    val relativePath = profile.graph.controlNet?.relativePath?.trim()?.takeIf(String::isNotEmpty)
        ?: return null
    require(!File(relativePath).isAbsolute && !Regex("^[A-Za-z]:[\\\\/]").containsMatchIn(relativePath)) {
        "Image profile graph.controlNet path must be bundle-relative."
    }
    val root = bundleRoot.canonicalFile
    val candidate = File(root, relativePath).canonicalFile
    require(candidate.path.startsWith(root.path + File.separator) && candidate.isFile) {
        "Image profile ControlNet component is missing or escapes the bundle root."
    }
    return candidate.path
}

internal fun resolveProfileTextEncoderPath(
    bundleRoot: File,
    profile: ImageExecutionProfile
): String? {
    val relativePath = profile.graph.textEncoder?.relativePath?.trim()?.takeIf(String::isNotEmpty)
        ?: return null
    require(!File(relativePath).isAbsolute && !Regex("^[A-Za-z]:[\\\\/]").containsMatchIn(relativePath)) {
        "Image profile graph.textEncoder path must be bundle-relative."
    }
    val root = bundleRoot.canonicalFile
    val candidate = File(root, relativePath).canonicalFile
    require(candidate.path.startsWith(root.path + File.separator) && candidate.isFile) {
        "Image profile text-encoder component is missing or escapes the bundle root."
    }
    return candidate.path
}

internal fun resolveStableDiffusionComponentSelection(
    model: LocalImageModelRecord
): StableDiffusionComponentSelection {
    require(model.runtime == LocalImageRuntime.STABLE_DIFFUSION_CPP) {
        "Component selection is only available for stable-diffusion.cpp models."
    }
    val primary = File(model.path).canonicalFile
    require(primary.isFile) { "stable-diffusion.cpp primary model does not exist: ${primary.path}" }

    val candidateRoots = buildList {
        model.bundleRoot?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isDirectory }?.let(::add)
        primary.parentFile?.takeIf { it.isDirectory }?.let(::add)
    }.map { it.canonicalFile }.distinctBy { it.path }
    val manifestFile = candidateRoots.asSequence()
        .mapNotNull(::findStableDiffusionManifest)
        .firstOrNull()
        ?: return compatibilityStableDiffusionSelection(model, primary, candidateRoots.firstOrNull())

    val manifest = JSONObject(manifestFile.readText(Charsets.UTF_8))
    val components = manifest.optJSONArray("components")
    val hasDeclaredRole = components?.let { array ->
        (0 until array.length()).any { index ->
            array.optJSONObject(index)?.optString("role")?.isNotBlank() == true
        }
    } == true
    val isInstalledMcaManifest = manifest.optString("schema") == "mca.image_engine.bundle.v1"
    if (!hasDeclaredRole) {
        require(!isInstalledMcaManifest) {
            "Installed image bundle manifest does not declare component roles."
        }
        return compatibilityStableDiffusionSelection(model, primary, manifestFile.parentFile)
    }

    val declaredComponents = requireNotNull(components) {
        "Image bundle manifest components are missing."
    }
    require(declaredComponents.length() > 0) {
        "Image bundle manifest components are missing."
    }
    val root = requireNotNull(manifestFile.parentFile) {
        "Image bundle manifest has no parent directory."
    }.canonicalFile
    val effectiveFamily = manifest.optString("family")
        .takeIf { it.isNotBlank() }
        ?.let { LocalImageModelFamily.from(it) }
        ?.takeUnless { it == LocalImageModelFamily.CUSTOM && model.family != LocalImageModelFamily.CUSTOM }
        ?: model.family
    val byRole = linkedMapOf<String, ManifestComponentPath>()
    val textEncoderFiles = mutableListOf<ManifestComponentPath>()
    var declaredLlmVision: ManifestComponentPath? = null
    for (index in 0 until declaredComponents.length()) {
        val component = declaredComponents.optJSONObject(index)
            ?: throw IllegalArgumentException("Image bundle manifest component $index is not an object.")
        val role = component.optString("role").trim().uppercase()
        val required = component.optBoolean("required", role != "OPTIONAL")
        require(role.isNotBlank()) {
            "Role-based image bundle manifest component $index is missing role."
        }
        val rawPath = component.optString("path")
            .ifBlank { component.optString("fileName") }
        if (rawPath.isBlank()) {
            require(!required) { "Required image bundle component $role is missing path." }
            continue
        }
        val file = resolveManifestComponent(root, rawPath)
        if (required) {
            require(file.isFile) { "Required image bundle component $role does not exist: ${file.path}" }
        } else if (!file.exists()) {
            continue
        } else {
            require(file.isFile) { "Image bundle component $role is not a file: ${file.path}" }
        }
        val lowerRaw = rawPath.lowercase()
        val looksLikeLlmVision = role == "LLM_VISION" ||
            (role in setOf("CONDITIONING", "OPTIONAL") &&
                ("llm_vision" in lowerRaw || "llm-vision" in lowerRaw || "mmproj" in lowerRaw))
        if (looksLikeLlmVision) {
            if (declaredLlmVision == null) {
                declaredLlmVision = ManifestComponentPath(file, required)
            }
        }
        if (role == "TEXT_ENCODER") {
            textEncoderFiles += ManifestComponentPath(file, required)
        } else if (role != "OPTIONAL" && role != "CONFIG" && role != "CONDITIONING" && role != "LLM_VISION") {
            require(byRole.put(role, ManifestComponentPath(file, required)) == null) {
                "Image bundle manifest declares more than one $role component."
            }
        }
    }

    val primaryComponent = listOf("DIFFUSION", "MODEL", "UNET", "TRANSFORMER")
        .mapNotNull(byRole::get)
        .singleOrNull()
        ?: throw IllegalArgumentException(
            "Role-based image bundle manifest must declare exactly one DIFFUSION component."
        )
    require(primaryComponent.file.canonicalPath == primary.canonicalPath) {
        "Image bundle record primary model does not match the manifest DIFFUSION component."
    }
    val splitFamily = effectiveFamily.requiresExplicitStableDiffusionCompanions()
    val vae = byRole["VAE"]
    val isPixelSpaceChroma = effectiveFamily == LocalImageModelFamily.CHROMA &&
        ("radiance" in primaryComponent.file.name.lowercase() || vae == null)
    val requireVaeComponent = splitFamily && !isPixelSpaceChroma

    var clipLComponent: ManifestComponentPath? = null
    var clipGComponent: ManifestComponentPath? = null
    var t5XxlComponent: ManifestComponentPath? = null
    var legacySingleTextEncoder: ManifestComponentPath? = null
    if (textEncoderFiles.size == 1 &&
        effectiveFamily !in setOf(LocalImageModelFamily.FLUX, LocalImageModelFamily.SD3)
    ) {
        legacySingleTextEncoder = textEncoderFiles.single()
    } else if (textEncoderFiles.isNotEmpty()) {
        for (entry in textEncoderFiles) {
            val lowerName = entry.file.name.lowercase()
            when {
                "clip_l" in lowerName || "clip-l" in lowerName -> {
                    require(clipLComponent == null) {
                        "Image bundle manifest declares more than one CLIP-L text encoder component."
                    }
                    clipLComponent = entry
                }
                "clip_g" in lowerName || "clip-g" in lowerName -> {
                    require(clipGComponent == null) {
                        "Image bundle manifest declares more than one CLIP-G text encoder component."
                    }
                    clipGComponent = entry
                }
                "t5xxl" in lowerName || "t5-v1_1" in lowerName || "t5-xxl" in lowerName || "umt5" in lowerName -> {
                    require(t5XxlComponent == null) {
                        "Image bundle manifest declares more than one T5-XXL text encoder component."
                    }
                    t5XxlComponent = entry
                }
                else -> {
                    require(legacySingleTextEncoder == null) {
                        "Image bundle manifest declares more than one TEXT_ENCODER component."
                    }
                    legacySingleTextEncoder = entry
                }
            }
        }
    }
    val hasAnyTextEncoder = legacySingleTextEncoder != null ||
        clipLComponent != null ||
        clipGComponent != null ||
        t5XxlComponent != null
    val tokenizer = byRole["TOKENIZER"]
    val controlNetCandidates = listOfNotNull(byRole["CONTROL_NET"], byRole["CONTROLNET"])
    require(controlNetCandidates.size <= 1) {
        "Image bundle manifest declares more than one ControlNet component."
    }
    val controlNet = controlNetCandidates.singleOrNull()
    require(!requireVaeComponent || vae != null) {
        "${effectiveFamily.label} image bundle manifest is missing required VAE role."
    }
    require(!splitFamily || hasAnyTextEncoder) {
        "${effectiveFamily.label} image bundle manifest is missing required TEXT_ENCODER role."
    }

    return StableDiffusionComponentSelection(
        mode = STABLE_DIFFUSION_COMPONENT_MODE_MANIFEST,
        family = effectiveFamily,
        bundleRoot = root.path,
        primaryPath = primaryComponent.file.path,
        primarySlot = if (splitFamily) "diffusion" else "model",
        vaePath = vae?.file?.path,
        textEncoderPath = legacySingleTextEncoder?.file?.path,
        textEncoderSlot = legacySingleTextEncoder?.let { effectiveFamily.stableDiffusionTextEncoderSlot() },
        clipLPath = clipLComponent?.file?.path,
        clipGPath = clipGComponent?.file?.path,
        t5xxlPath = t5XxlComponent?.file?.path,
        controlNetPath = controlNet?.file?.path,
        tokenizerPath = tokenizer?.file?.path,
        llmVisionPath = declaredLlmVision?.file?.path
            ?: inferOptionalLlmVisionPath(root, primaryComponent.file),
        manifestPath = manifestFile.canonicalPath,
        requireVae = requireVaeComponent,
        requireTextEncoder = splitFamily,
        requireTokenizer = tokenizer?.required == true
    )
}

private data class ManifestComponentPath(val file: File, val required: Boolean)

private fun compatibilityStableDiffusionSelection(
    model: LocalImageModelRecord,
    primary: File,
    candidateRoot: File?
): StableDiffusionComponentSelection {
    val root = candidateRoot?.canonicalFile ?: primary.parentFile?.canonicalFile
        ?: throw IllegalArgumentException("stable-diffusion.cpp model has no bundle directory.")
    val inferredLlmVision = inferOptionalLlmVisionPath(root, primary)
    return StableDiffusionComponentSelection(
        mode = STABLE_DIFFUSION_COMPONENT_MODE_COMPATIBILITY,
        family = model.family,
        bundleRoot = root.path,
        primaryPath = primary.path,
        primarySlot = if (model.family.requiresExplicitStableDiffusionCompanions()) {
            "diffusion"
        } else {
            "model"
        },
        llmVisionPath = inferredLlmVision
    )
}

private fun inferOptionalLlmVisionPath(root: File, primary: File): String? =
    root.walkTopDown()
        .maxDepth(2)
        .filter { it.isFile && it.canonicalPath != primary.canonicalPath }
        .firstOrNull { file ->
            val lower = file.name.lowercase()
            ("llm_vision" in lower || "llm-vision" in lower || "mmproj" in lower) &&
                (lower.endsWith(".gguf") || lower.endsWith(".safetensors") || lower.endsWith(".bin"))
        }?.canonicalPath

private fun findStableDiffusionManifest(root: File): File? {
    val direct = File(root, "manifest.json")
    if (direct.isFile) return direct.canonicalFile
    return root.walkTopDown()
        .maxDepth(2)
        .firstOrNull { it.isFile && it.name.equals("manifest.json", ignoreCase = true) }
        ?.canonicalFile
}

private fun resolveManifestComponent(root: File, rawPath: String): File {
    require(rawPath.isNotBlank() && '\u0000' !in rawPath) {
        "Image bundle component path is invalid."
    }
    val normalized = rawPath.replace('\\', '/').trim()
    require(!normalized.startsWith('/') && !Regex("^[A-Za-z]:/").containsMatchIn(normalized)) {
        "Image bundle component path must be relative: $rawPath"
    }
    val candidate = File(root, normalized.replace('/', File.separatorChar)).canonicalFile
    require(candidate.path.startsWith(root.path + File.separator)) {
        "Image bundle component path escapes its bundle root: $rawPath"
    }
    return candidate
}

private fun LocalImageModelFamily.requiresExplicitStableDiffusionCompanions(): Boolean = when (this) {
    LocalImageModelFamily.Z_IMAGE,
    LocalImageModelFamily.QWEN_IMAGE,
    LocalImageModelFamily.GLM_IMAGE,
    LocalImageModelFamily.LONGCAT_IMAGE,
    LocalImageModelFamily.ERNIE_IMAGE,
    LocalImageModelFamily.OVIS_IMAGE,
    LocalImageModelFamily.DREAMLITE,
    LocalImageModelFamily.FLUX,
    LocalImageModelFamily.CHROMA,
    LocalImageModelFamily.SD3,
    LocalImageModelFamily.WAN,
    LocalImageModelFamily.ANIMA -> true

    LocalImageModelFamily.HIDREAM_O1,
    LocalImageModelFamily.SANA,
    LocalImageModelFamily.SD_TURBO,
    LocalImageModelFamily.SDXL,
    LocalImageModelFamily.SD21,
    LocalImageModelFamily.SD15,
    LocalImageModelFamily.CUSTOM -> false
}

private fun LocalImageModelFamily.stableDiffusionTextEncoderSlot(): String = when (this) {
    LocalImageModelFamily.WAN,
    LocalImageModelFamily.CHROMA -> "t5xxl"
    else -> "llm"
}
