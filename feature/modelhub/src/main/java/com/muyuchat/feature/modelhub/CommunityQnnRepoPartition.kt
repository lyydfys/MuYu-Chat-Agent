package com.muyuchat.feature.modelhub

import androidx.annotation.StringRes
import com.muyuchat.core.download.RemoteModelFile
import com.muyuchat.core.download.isImageModelCandidate
import java.util.Locale

internal data class CommunityQnnPresetRepo(
    val id: String,
    val repoId: String,
    val fetchUrl: String,
    val browseUrl: String,
    val archBadge: String,
    @StringRes val descriptionRes: Int
)

internal const val COMMUNITY_QNN_SDXL_REPO_URL: String = "https://hf-mirror.com/xororz/sdxl-qnn"
internal const val COMMUNITY_QNN_SD15_REPO_URL: String = "https://hf-mirror.com/xororz/sd-qnn"
internal const val COMMUNITY_QNN_ANIMAGINE_REPO_URL: String =
    "https://hf-mirror.com/YuuiKurata/animagineXL_qnn2.28"
internal const val COMMUNITY_QNN_ANIMA_REPO_URL: String = "https://hf-mirror.com/xororz/anima-qnn"
internal const val COMMUNITY_QNN_UPSCALER_REPO_URL: String = "https://hf-mirror.com/xororz/upscaler"

internal val COMMUNITY_QNN_PRESET_REPOS: List<CommunityQnnPresetRepo> = listOf(
    CommunityQnnPresetRepo(
        id = "xororz-sdxl-qnn",
        repoId = "xororz/sdxl-qnn",
        fetchUrl = COMMUNITY_QNN_SDXL_REPO_URL,
        browseUrl = "https://huggingface.co/xororz/sdxl-qnn",
        archBadge = "SDXL · 1024",
        descriptionRes = R.string.community_qnn_preset_sdxl_desc
    ),
    CommunityQnnPresetRepo(
        id = "xororz-sd-qnn",
        repoId = "xororz/sd-qnn",
        fetchUrl = COMMUNITY_QNN_SD15_REPO_URL,
        browseUrl = "https://huggingface.co/xororz/sd-qnn",
        archBadge = "SD 1.5 · 512",
        descriptionRes = R.string.community_qnn_preset_sd15_desc
    ),
    CommunityQnnPresetRepo(
        id = "xororz-anima-qnn",
        repoId = "xororz/anima-qnn",
        fetchUrl = COMMUNITY_QNN_ANIMA_REPO_URL,
        browseUrl = "https://huggingface.co/xororz/anima-qnn",
        archBadge = "Anima · Split-DiT",
        descriptionRes = R.string.community_qnn_preset_anima_desc
    ),
    CommunityQnnPresetRepo(
        id = "xororz-upscaler",
        repoId = "xororz/upscaler",
        fetchUrl = COMMUNITY_QNN_UPSCALER_REPO_URL,
        browseUrl = "https://huggingface.co/xororz/upscaler",
        archBadge = "4x HTP Upscaler",
        descriptionRes = R.string.community_qnn_preset_upscaler_desc
    ),
    CommunityQnnPresetRepo(
        id = "yuuikurata-animaginexl-qnn228",
        repoId = "YuuiKurata/animagineXL_qnn2.28",
        fetchUrl = COMMUNITY_QNN_ANIMAGINE_REPO_URL,
        browseUrl = "https://huggingface.co/YuuiKurata/animagineXL_qnn2.28",
        archBadge = "SDXL · QNN 2.28",
        descriptionRes = R.string.community_qnn_preset_animagine_desc
    )
)

internal data class CommunityQnnSocVariant(
    val socTag: String,
    val file: RemoteModelFile,
    val recommendedForDevice: Boolean
)

internal data class CommunityQnnModelGroup(
    val key: String,
    val title: String,
    val architectureLabel: String,
    val qnnSdkLabel: String?,
    val speedTag: String?,
    val variants: List<CommunityQnnSocVariant>,
    val recommendedVariantIndex: Int
)

internal data class CommunityQnnFilePartition(
    val groups: List<CommunityQnnModelGroup>,
    val remainingFiles: List<RemoteModelFile>
)

private val CANONICAL_QNN_SOC_ORDER = listOf(
    "8elite_gen5",
    "8elite",
    "8gen3",
    "8sgen3",
    "8gen2",
    "8+gen1",
    "8gen1",
    "7+gen2",
    "min"
)

private val QNN_SDK_TOKEN_REGEX = Regex(
    pattern = """(?:^|[_-])qnn(\d+(?:\.\d+)?)(?=$|[_-])""",
    option = RegexOption.IGNORE_CASE
)

private val QNN_SOC_SUFFIX_REGEX = Regex(
    pattern = """(?:^|[_-])(8elite[_-]?gen5|8elite|8s[_-]?gen3|8[_-]?gen3|8[_-]?gen2|8\+[_-]?gen1|8p[_-]?gen1|8[_-]?gen1|7\+[_-]?gen2|7p[_-]?gen2|min)$""",
    option = RegexOption.IGNORE_CASE
)

private data class ParsedCommunityQnnFile(
    val groupKey: String,
    val title: String,
    val socTag: String,
    val qnnSdkLabel: String?,
    val isAnima: Boolean,
    val isSdxl: Boolean,
    val speedTag: String?,
    val file: RemoteModelFile
)

/**
 * Advisory SoC ranking for community QNN bundles.
 *
 * Strictly advisory per Universal Device Admission: this helper ONLY picks which variant chip
 * receives the star indicator and initial selection. It NEVER hides, removes, or disables any
 * variant on any device.
 */
internal fun recommendQnnSocTagForChipset(
    deviceChipsetCode: String,
    availableTags: Collection<String>
): String? {
    if (availableTags.isEmpty()) return null
    val availableNormalized = availableTags.map { it.lowercase(Locale.ROOT) }.toSet()
    val normalizedChipset = deviceChipsetCode.trim().uppercase(Locale.ROOT)
    val preferredOrder = when {
        normalizedChipset.startsWith("SM8850") -> listOf("8elite_gen5", "8elite", "8gen3", "min")
        normalizedChipset.startsWith("SM8750") -> listOf("8elite", "8gen3", "min")
        normalizedChipset.startsWith("SM8650") -> listOf("8gen3", "8sgen3", "min")
        normalizedChipset.startsWith("SM8635") -> listOf("8sgen3", "8gen3", "8gen2", "min")
        normalizedChipset.startsWith("SM8550") -> listOf("8gen2", "min")
        normalizedChipset.startsWith("SM8475") -> listOf("8+gen1", "8gen1", "min")
        normalizedChipset.startsWith("SM8450") -> listOf("8gen1", "8+gen1", "min")
        normalizedChipset.startsWith("SM7475") -> listOf("7+gen2", "8+gen1", "min")
        else -> listOf("min")
    }
    preferredOrder.firstOrNull { it in availableNormalized }?.let { return it }
    CANONICAL_QNN_SOC_ORDER.firstOrNull { it in availableNormalized }?.let { return it }
    return availableTags.firstOrNull()?.lowercase(Locale.ROOT)
}

internal fun canonicalQnnSocDisplayLabel(
    socTag: String,
    universalMinLabel: String = "Min"
): String = when (socTag.lowercase(Locale.ROOT)) {
    "8elite_gen5" -> "8 Elite Gen 5"
    "8elite" -> "8 Elite"
    "8gen3" -> "8 Gen 3"
    "8sgen3" -> "8s Gen 3"
    "8gen2" -> "8 Gen 2"
    "8+gen1" -> "8+ Gen 1"
    "8gen1" -> "8 Gen 1"
    "7+gen2" -> "7+ Gen 2"
    "min" -> universalMinLabel
    else -> socTag
}

internal fun matchesCommunityPresetRepo(repoInput: String, preset: CommunityQnnPresetRepo): Boolean {
    val normalizedInput = repoInput.trim().lowercase(Locale.ROOT)
    if (normalizedInput.isEmpty()) return false
    return normalizedInput.contains(preset.repoId.lowercase(Locale.ROOT))
}

internal fun isCommunityQnnVariantInstalled(
    file: RemoteModelFile,
    installedModels: List<LocalImageModelUiItem>
): Boolean {
    if (installedModels.isEmpty()) return false
    val targetFileName = file.name.substringAfterLast('/').trim().lowercase(Locale.ROOT)
    val targetStem = targetFileName.removeSuffix(".zip")
    return installedModels.any { installed ->
        val installedFile = installed.fileName.substringAfterLast('/').trim().lowercase(Locale.ROOT)
        val installedStem = installedFile.removeSuffix(".zip")
        installedFile == targetFileName ||
            (targetStem.isNotEmpty() && installedStem == targetStem) ||
            (targetStem.isNotEmpty() && installed.displayName.trim().lowercase(Locale.ROOT) == targetStem)
    }
}

/**
 * Partitions remote files into smart grouped community QNN image bundles (preserving EVERY variant
 * for Universal Device Admission) and all remaining standalone files.
 */
internal fun partitionCommunityQnnFiles(
    files: List<RemoteModelFile>,
    deviceChipsetCode: String = ""
): CommunityQnnFilePartition {
    val parsedByGroup = LinkedHashMap<String, MutableList<ParsedCommunityQnnFile>>()
    val remaining = mutableListOf<RemoteModelFile>()

    files.forEach { file ->
        val parsed = parseCommunityQnnFile(file)
        if (parsed != null) {
            parsedByGroup.getOrPut(parsed.groupKey) { mutableListOf() }.add(parsed)
        } else {
            remaining += file
        }
    }

    val groups = parsedByGroup.entries.map { (groupKey, entries) ->
        val dedupedBySoc = LinkedHashMap<String, ParsedCommunityQnnFile>()
        entries.forEach { entry ->
            val existing = dedupedBySoc[entry.socTag]
            if (existing == null || (entry.file.sizeBytes ?: 0L) > (existing.file.sizeBytes ?: 0L)) {
                dedupedBySoc[entry.socTag] = entry
            }
        }
        val sortedEntries = dedupedBySoc.values.sortedWith(
            compareBy<ParsedCommunityQnnFile> { entry ->
                val idx = CANONICAL_QNN_SOC_ORDER.indexOf(entry.socTag)
                if (idx >= 0) idx else CANONICAL_QNN_SOC_ORDER.size
            }.thenBy { it.file.name.lowercase(Locale.ROOT) }
        )
        val recommendedTag = recommendQnnSocTagForChipset(
            deviceChipsetCode = deviceChipsetCode,
            availableTags = sortedEntries.map { it.socTag }
        )
        val variants = sortedEntries.map { entry ->
            CommunityQnnSocVariant(
                socTag = entry.socTag,
                file = entry.file,
                recommendedForDevice = recommendedTag != null && entry.socTag == recommendedTag
            )
        }
        val recommendedIndex = variants.indexOfFirst { it.recommendedForDevice }.coerceAtLeast(0)
        val first = sortedEntries.first()
        val isAnima = sortedEntries.any { it.isAnima }
        val isSdxl = sortedEntries.any { it.isSdxl }
        CommunityQnnModelGroup(
            key = groupKey,
            title = first.title,
            architectureLabel = when {
                isAnima -> "Anima · 1024"
                isSdxl -> "SDXL · 1024"
                else -> "SD 1.5 · 512"
            },
            qnnSdkLabel = sortedEntries.firstNotNullOfOrNull { it.qnnSdkLabel },
            speedTag = sortedEntries.firstNotNullOfOrNull { it.speedTag },
            variants = variants,
            recommendedVariantIndex = recommendedIndex
        )
    }

    return CommunityQnnFilePartition(
        groups = groups,
        remainingFiles = remaining
    )
}

private fun parseCommunityQnnFile(file: RemoteModelFile): ParsedCommunityQnnFile? {
    if (!file.isImageModelCandidate()) return null
    val baseName = file.name.substringAfterLast('/').substringAfterLast('\\').trim()
    if (!baseName.endsWith(".zip", ignoreCase = true)) return null

    val withoutZip = baseName.dropLast(4)
    val sdkMatch = QNN_SDK_TOKEN_REGEX.find(withoutZip)
    val qnnSdkLabel = sdkMatch?.groupValues?.getOrNull(1)?.let { "QNN $it" }

    // Strip any QNN SDK token before matching the trailing SoC tag so both
    // `Model_qnn2.28_8gen3.zip` and `Model_8gen3_qnn2.28.zip` parse cleanly.
    val withoutSdk = withoutZip
        .replace(QNN_SDK_TOKEN_REGEX, "")
        .trimEnd('_', '-')
    val socMatch = QNN_SOC_SUFFIX_REGEX.find(withoutSdk) ?: return null
    val rawSoc = socMatch.groupValues[1]
    val canonicalSoc = normalizeQnnSocTag(rawSoc) ?: return null
    val rawStem = withoutSdk.removeRange(socMatch.range).trim('_', '-', ' ')
    if (rawStem.isBlank()) return null

    val groupKey = rawStem.lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .ifBlank { return null }

    val lowerContext = "${file.path} ${file.name} ${file.downloadUrl}".lowercase(Locale.ROOT)
    val isAnima = lowerContext.contains("anima-qnn") ||
        Regex("""(^|[_\-.\s/])anima($|[_\-.\s0-9/])""").containsMatchIn(lowerContext)
    val isSdxl = !isAnima && (
        lowerContext.contains("sdxl") ||
            lowerContext.contains("pony") ||
            lowerContext.contains("illustrious") ||
            lowerContext.contains("noobai") ||
            lowerContext.contains("animagine") ||
            lowerContext.contains("juggernaut") ||
            lowerContext.contains("realvis") ||
            Regex("""(^|[_\-.\s])xl($|[_\-.\s0-9])""").containsMatchIn(lowerContext)
        )

    val speedTag = when {
        lowerContext.contains("dmd2") -> "DMD2"
        lowerContext.contains("lightning") -> "Lightning"
        lowerContext.contains("hyper") -> "Hyper"
        lowerContext.contains("turbo") -> "Turbo"
        lowerContext.contains("lcm") -> "LCM"
        else -> null
    }

    return ParsedCommunityQnnFile(
        groupKey = groupKey,
        title = formatCommunityQnnTitle(rawStem),
        socTag = canonicalSoc,
        qnnSdkLabel = qnnSdkLabel,
        isAnima = isAnima,
        isSdxl = isSdxl,
        speedTag = speedTag,
        file = file
    )
}

private fun normalizeQnnSocTag(raw: String): String? {
    val compact = raw.lowercase(Locale.ROOT).replace("_", "").replace("-", "")
    return when (compact) {
        "8elitegen5" -> "8elite_gen5"
        "8elite" -> "8elite"
        "8gen3" -> "8gen3"
        "8sgen3" -> "8sgen3"
        "8gen2" -> "8gen2"
        "8+gen1", "8pgen1" -> "8+gen1"
        "8gen1" -> "8gen1"
        "7+gen2", "7pgen2" -> "7+gen2"
        "min" -> "min"
        else -> null
    }
}

internal fun formatCommunityQnnTitle(rawStem: String): String {
    val spaced = rawStem
        .replace('_', ' ')
        .replace('-', ' ')
        .replace(Regex("([a-z0-9])([A-Z][a-z])"), "$1 $2")
        .replace(Regex("([a-z])([Vv]\\d)"), "$1 $2")
        .replace(Regex("([a-z0-9])(XL)(?=$|\\s|\\d)"), "$1 $2")
        .replace(Regex("\\s+"), " ")
        .trim()
    if (spaced.isEmpty()) return rawStem
    return spaced.split(' ').joinToString(" ") { token ->
        when (token.lowercase(Locale.ROOT)) {
            "xl" -> "XL"
            "sdxl" -> "SDXL"
            "sd15", "sd1.5" -> "SD 1.5"
            "dmd2" -> "DMD2"
            "lcm" -> "LCM"
            "qnn" -> "QNN"
            "noobai" -> "NoobAI"
            "fp16" -> "FP16"
            "w8a8" -> "W8A8"
            else -> if (token.first().isLowerCase() && !token.startsWith("v", ignoreCase = true)) {
                token.replaceFirstChar { it.titlecase(Locale.ROOT) }
            } else {
                token
            }
        }
    }
}
