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

private val RESOLUTION_WH_PATCH_REGEX = Regex("^(\\d{3,4})x(\\d{3,4})\\.patch$", RegexOption.IGNORE_CASE)
private val NUMERIC_PATCH_REGEX = Regex("^(\\d{2,4})\\.patch$", RegexOption.IGNORE_CASE)

internal fun readCommunityBundleConfigDefaults(
    bundleRoot: File,
    artifactDirectory: File
): CommunityBundleConfigDefaults? {
    val candidates = listOfNotNull(
        File(artifactDirectory, "config.json").takeIf(File::isFile),
        File(bundleRoot, "config.json")
            .takeIf { it.isFile && it.canonicalPath != File(artifactDirectory, "config.json").canonicalPath }
    )
    for (file in candidates) {
        val parsed = runCatching {
            val raw = file.readText(Charsets.UTF_8)
            parseCommunityBundleConfigJson(raw)
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return null
}

internal fun parseCommunityBundleConfigJson(rawJson: String): CommunityBundleConfigDefaults? {
    val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
    val hasAnyRecognizedField = json.has("default_prompt") ||
        json.has("default_negative_prompt") ||
        json.has("default_steps") ||
        json.has("default_cfg") ||
        json.has("default_scheduler") ||
        json.has("use_karras_sigmas")
    if (!hasAnyRecognizedField) return null

    val defaultPrompt = json.optString("default_prompt").trim().takeIf(String::isNotEmpty)
    val defaultNegativePrompt = if (json.has("default_negative_prompt") && !json.isNull("default_negative_prompt")) {
        json.optString("default_negative_prompt").trim()
    } else {
        null
    }
    val defaultSteps = if (json.has("default_steps") && !json.isNull("default_steps")) {
        json.optInt("default_steps", -1).takeIf { it in 1..150 }
    } else {
        null
    }
    val defaultCfg = if (json.has("default_cfg") && !json.isNull("default_cfg")) {
        json.optDouble("default_cfg", Double.NaN).takeIf { it.isFinite() && it in 0.0..30.0 }
    } else {
        null
    }
    val rawScheduler = json.optString("default_scheduler").trim()
    val (scheduler, karrasFromName) = parseCommunitySchedulerName(rawScheduler)
    val explicitKarras = json.optBoolean("use_karras_sigmas", false)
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
        "dpm_sde", "dpmpp_2m_sde", "dpm++2m_sde", "dpm++_2m_sde" ->
            ImageSchedulerAlgorithm.DPMPP_2M_SDE
        "dpm", "dpmpp", "dpmpp_2m", "dpm++2m", "dpm++_2m", "dpm_plus_plus_2m" ->
            ImageSchedulerAlgorithm.DPMPP_2M
        "euler", "euler_discrete" -> ImageSchedulerAlgorithm.EULER
        "euler_a", "euler_ancestral", "euler_ancestral_discrete" ->
            ImageSchedulerAlgorithm.EULER_A
        "ddim", "ddim_trailing" -> ImageSchedulerAlgorithm.DDIM
        "pndm", "pndm_plms", "plms" -> ImageSchedulerAlgorithm.PNDM_PLMS
        "lcm" -> ImageSchedulerAlgorithm.LCM
        "flow", "flow_match", "flowmatch" -> ImageSchedulerAlgorithm.FLOW_MATCH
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
