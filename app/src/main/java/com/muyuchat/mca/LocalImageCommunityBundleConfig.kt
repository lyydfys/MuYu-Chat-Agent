package com.muyuchat.mca

import java.io.File
import org.json.JSONObject

/**
 * Community QNN/MNN bundle defaults (`config.json`) and in-memory Zstd `.patch` discovery.
 *
 * Pure bundle-topology inspection only — never consults chipset, SoC, or device allowlists.
 */
internal data class CommunityBundleConfigDefaults(
    val defaultPrompt: String? = null,
    val defaultNegativePrompt: String? = null,
    val defaultSteps: Int? = null,
    val defaultCfg: Double? = null,
    val defaultScheduler: ImageSchedulerAlgorithm? = null,
    val useKarrasSigmas: Boolean = false
)

internal data class CommunityQnnPatchInventory(
    /** Maps `"WxH"` (e.g. `"512x768"`, `"768x768"`) to relative `.patch` path inside bundle root. */
    val resolutionPatches: Map<String, String> = emptyMap(),
    /** Maps max token count (`154`, `231`, `308`) to relative `.patch` path inside bundle root. */
    val tokenChunkPatches: Map<Int, String> = emptyMap()
) {
    val supportedPatchedDimensions: List<Pair<Int, Int>>
        get() = resolutionPatches.keys.mapNotNull { key ->
            val parts = key.split('x')
            if (parts.size != 2) return@mapNotNull null
            val w = parts[0].toIntOrNull() ?: return@mapNotNull null
            val h = parts[1].toIntOrNull() ?: return@mapNotNull null
            w to h
        }

    val maxSupportedTokens: Int
        get() = tokenChunkPatches.keys.maxOrNull() ?: 77

    fun patchForResolution(width: Int, height: Int): String? =
        resolutionPatches["${width}x${height}"]

    fun patchForTokenCount(requiredTokens: Int): String? {
        if (requiredTokens <= 77 || tokenChunkPatches.isEmpty()) return null
        return tokenChunkPatches.entries
            .sortedBy { it.key }
            .firstOrNull { it.key >= requiredTokens }
            ?.value
            ?: tokenChunkPatches.maxByOrNull { it.key }?.value
    }
}

private val RESOLUTION_PATCH_VALIDATION_PENDING_RECOMMENDATIONS = setOf(
    "dreamshaper_sd15_qnn228",
    "meinamix_sd15_qnn228"
)

/**
 * The public DreamShaperV8 and MeinaMixV12 mirror archives include optional
 * 768/1024 resolution patches. Their native graph compatibility has not been
 * device-verified yet, so keep the default graph path free of unverified
 * `unetPatchBinary` inputs until that proof exists. Other cards and SDXL token
 * chunks keep their existing behavior.
 */
internal fun shouldAttachCommunityQnnResolutionPatch(
    profile: ImageExecutionProfile
): Boolean = profile.provenance.recommendationId !in
    RESOLUTION_PATCH_VALIDATION_PENDING_RECOMMENDATIONS

private val RESOLUTION_WH_PATCH_REGEX = Regex("^(\\d{3,4})x(\\d{3,4})\\.patch$", RegexOption.IGNORE_CASE)
private val NUMERIC_PATCH_REGEX = Regex("^(\\d{2,4})\\.patch$", RegexOption.IGNORE_CASE)

internal fun readCommunityBundleConfigDefaults(
    bundleRoot: File,
    artifactDirectory: File
): CommunityBundleConfigDefaults? {
    val configFileNames = listOf("config.json", "model_info.json", "model_config.json")
    val candidates = buildList {
        for (name in configFileNames) {
            File(artifactDirectory, name).takeIf(File::isFile)?.let(::add)
        }
        if (bundleRoot.canonicalPath != artifactDirectory.canonicalPath) {
            for (name in configFileNames) {
                File(bundleRoot, name).takeIf(File::isFile)?.let(::add)
            }
        }
    }
    var primary: CommunityBundleConfigDefaults? = null
    for (file in candidates) {
        val parsed = runCatching {
            val raw = file.readText(Charsets.UTF_8)
            parseCommunityBundleConfigJson(raw)
        }.getOrNull()
        if (parsed != null) {
            primary = parsed
            break
        }
    }
    if (primary != null && primary.defaultScheduler != null) return primary

    val schedulerCandidates = buildList {
        File(artifactDirectory, "scheduler/scheduler_config.json").takeIf(File::isFile)?.let(::add)
        File(artifactDirectory, "scheduler_config.json").takeIf(File::isFile)?.let(::add)
        if (bundleRoot.canonicalPath != artifactDirectory.canonicalPath) {
            File(bundleRoot, "scheduler/scheduler_config.json").takeIf(File::isFile)?.let(::add)
            File(bundleRoot, "scheduler_config.json").takeIf(File::isFile)?.let(::add)
        }
    }
    var schedulerFallback: CommunityBundleConfigDefaults? = null
    for (file in schedulerCandidates) {
        val parsed = runCatching {
            parseCommunityBundleConfigJson(file.readText(Charsets.UTF_8))
        }.getOrNull()
        if (parsed?.defaultScheduler != null) {
            schedulerFallback = parsed
            break
        }
    }
    return when {
        primary == null -> schedulerFallback
        schedulerFallback == null -> primary
        else -> primary.copy(
            defaultScheduler = primary.defaultScheduler ?: schedulerFallback.defaultScheduler,
            useKarrasSigmas = primary.useKarrasSigmas || schedulerFallback.useKarrasSigmas
        )
    }
}

private fun JSONObject.firstNonBlankString(vararg keys: String): String? {
    for (key in keys) {
        if (has(key) && !isNull(key)) {
            val value = optString(key).trim()
            if (value.isNotEmpty()) return value
        }
    }
    return null
}

private fun JSONObject.firstPresentString(vararg keys: String): String? {
    for (key in keys) {
        if (has(key) && !isNull(key)) {
            return optString(key).trim()
        }
    }
    return null
}

private fun JSONObject.firstIntInRange(range: IntRange, vararg keys: String): Int? {
    for (key in keys) {
        if (has(key) && !isNull(key)) {
            val value = optInt(key, -1)
            if (value in range) return value
        }
    }
    return null
}

private fun JSONObject.firstDoubleInRange(min: Double, max: Double, vararg keys: String): Double? {
    for (key in keys) {
        if (has(key) && !isNull(key)) {
            val value = optDouble(key, Double.NaN)
            if (value.isFinite() && value in min..max) return value
        }
    }
    return null
}

internal fun parseCommunityBundleConfigJson(rawJson: String): CommunityBundleConfigDefaults? {
    val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
    val recognizedKeys = listOf(
        "default_prompt", "prompt",
        "default_negative_prompt", "negative_prompt",
        "default_steps", "steps", "num_inference_steps",
        "default_cfg", "cfg", "cfg_scale", "guidance_scale",
        "default_scheduler", "scheduler", "sampler", "_class_name",
        "use_karras_sigmas", "karras"
    )
    if (recognizedKeys.none(json::has)) return null

    val defaultPrompt = json.firstNonBlankString("default_prompt", "prompt")
    val defaultNegativePrompt = json.firstPresentString("default_negative_prompt", "negative_prompt")
    val defaultSteps = json.firstIntInRange(1..150, "default_steps", "steps", "num_inference_steps")
    val defaultCfg = json.firstDoubleInRange(0.0, 30.0, "default_cfg", "cfg", "cfg_scale", "guidance_scale")
    val rawScheduler = json.firstNonBlankString("default_scheduler", "scheduler", "sampler", "_class_name").orEmpty()
    val (scheduler, karrasFromName) = parseCommunitySchedulerName(rawScheduler)
    val explicitKarras = json.optBoolean("use_karras_sigmas", false) || json.optBoolean("karras", false)
    if (defaultPrompt == null &&
        defaultNegativePrompt == null &&
        defaultSteps == null &&
        defaultCfg == null &&
        scheduler == null &&
        !explicitKarras
    ) {
        return null
    }
    return CommunityBundleConfigDefaults(
        defaultPrompt = defaultPrompt,
        defaultNegativePrompt = defaultNegativePrompt,
        defaultSteps = defaultSteps,
        defaultCfg = defaultCfg,
        defaultScheduler = scheduler,
        useKarrasSigmas = explicitKarras || karrasFromName
    )
}

internal fun parseCommunitySchedulerName(raw: String): Pair<ImageSchedulerAlgorithm?, Boolean> {
    if (raw.isBlank()) return null to false
    val normalized = raw.trim().lowercase().replace('-', '_').replace(' ', '_')
    val isKarras = normalized.endsWith("_karras")
    val base = if (isKarras) normalized.removeSuffix("_karras") else normalized
    val algorithm = when (base) {
        "dpm_sde", "dpmpp_2m_sde", "dpm++2m_sde", "dpm++_2m_sde",
        "dpmsolversde", "dpmsolversdescheduler" ->
            ImageSchedulerAlgorithm.DPMPP_2M_SDE
        "dpm", "dpmpp", "dpmpp_2m", "dpm++2m", "dpm++_2m", "dpm_plus_plus_2m",
        "dpmsolvermultistep", "dpmsolvermultistepscheduler",
        "dpmsolversinglestep", "dpmsolversinglestepscheduler" ->
            ImageSchedulerAlgorithm.DPMPP_2M
        "euler", "euler_discrete", "eulerdiscrete", "eulerdiscretescheduler" ->
            ImageSchedulerAlgorithm.EULER
        "euler_a", "euler_ancestral", "euler_ancestral_discrete",
        "eulerancestraldiscrete", "eulerancestraldiscretescheduler" ->
            ImageSchedulerAlgorithm.EULER_A
        "ddim", "ddim_trailing", "ddimscheduler" -> ImageSchedulerAlgorithm.DDIM
        "pndm", "pndm_plms", "plms", "pndmscheduler" -> ImageSchedulerAlgorithm.PNDM_PLMS
        "lcm", "lcmscheduler", "lcm_scheduler" -> ImageSchedulerAlgorithm.LCM
        "flow", "flow_match", "flowmatch", "flowmatcheulerdiscretescheduler" ->
            ImageSchedulerAlgorithm.FLOW_MATCH
        else -> null
    }
    return algorithm to isKarras
}

internal fun scanCommunityQnnPatchInventory(
    bundleRoot: File,
    artifactDirectory: File,
    family: LocalImageModelFamily
): CommunityQnnPatchInventory {
    if (!artifactDirectory.isDirectory) return CommunityQnnPatchInventory()
    val resolutionPatches = linkedMapOf<String, String>()
    val tokenChunkPatches = linkedMapOf<Int, String>()
    val files = artifactDirectory.listFiles()?.filter(File::isFile).orEmpty()
    for (file in files.sortedBy { it.name.lowercase() }) {
        val name = file.name
        if (!name.endsWith(".patch", ignoreCase = true) || file.length() <= 0L) continue
        val relPath = runCatching {
            file.relativeTo(bundleRoot).invariantSeparatorsPath
        }.getOrElse { name }

        val whMatch = RESOLUTION_WH_PATCH_REGEX.matchEntire(name)
        if (whMatch != null) {
            val w = whMatch.groupValues[1].toIntOrNull() ?: continue
            val h = whMatch.groupValues[2].toIntOrNull() ?: continue
            if (w in 256..1_536 && h in 256..1_536 && w % 64 == 0 && h % 64 == 0) {
                resolutionPatches["${w}x${h}"] = relPath
            }
            continue
        }

        val numMatch = NUMERIC_PATCH_REGEX.matchEntire(name)
        if (numMatch != null) {
            val number = numMatch.groupValues[1].toIntOrNull() ?: continue
            if (number in setOf(154, 231, 308)) {
                tokenChunkPatches[number] = relPath
            } else if (family != LocalImageModelFamily.SDXL &&
                number in 256..1_536 &&
                number % 64 == 0
            ) {
                resolutionPatches["${number}x${number}"] = relPath
            }
        }
    }
    return CommunityQnnPatchInventory(
        resolutionPatches = resolutionPatches,
        tokenChunkPatches = tokenChunkPatches
    )
}

internal fun isQnnSplitDitAnimaDirectory(directory: File): Boolean {
    if (!directory.isDirectory) return false
    val names = directory.listFiles()
        ?.asSequence()
        ?.filter(File::isFile)
        ?.map { it.name.lowercase() }
        ?.toSet()
        .orEmpty()
    val hasSplitUnet = "unet_part1.bin" in names && "unet_part2.bin" in names
    val hasVae = "vae_decoder.bin" in names || "vae.bin" in names
    val hasAnimaMarker = "anima" in names || "clip.bin" in names
    return hasSplitUnet && hasVae && hasAnimaMarker
}
