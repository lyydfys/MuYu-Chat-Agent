package com.muyuchat.feature.modelhub

import com.muyuchat.core.download.ModelRepositoryProvider
import com.muyuchat.core.download.RemoteModelFile
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommunityQnnRepoExplorerTest {

    @Test
    fun groupsCommunityQnnVariantsAndPreservesEveryChipBuildAcrossAllDevices() {
        val files = listOf(
            remoteZip("xororz/sdxl-qnn", "PonyDiffusionV6XL_qnn2.28_min.zip", 2_050_000_000L),
            remoteZip("xororz/sdxl-qnn", "PonyDiffusionV6XL_qnn2.28_8gen3.zip", 2_280_000_000L),
            remoteZip("xororz/sdxl-qnn", "PonyDiffusionV6XL_qnn2.28_8elite.zip", 2_310_000_000L),
            remoteZip("xororz/sdxl-qnn", "PonyDiffusionV6XL_qnn2.28_8gen2.zip", 2_190_000_000L),
            remoteZip("xororz/sd-qnn", "ChilloutMix_Ni_Fix_8gen3.zip", 1_120_000_000L),
            remoteZip("xororz/sd-qnn", "ChilloutMix_Ni_Fix_8+gen1.zip", 1_090_000_000L),
            remoteZip("xororz/sdxl-qnn", "Juggernaut-XL-v9-DMD2_qnn2.28_8gen3.zip", 2_410_000_000L),
            RemoteModelFile(
                repoId = "xororz/sdxl-qnn",
                revision = "main",
                path = "standalone-model.gguf",
                name = "standalone-model.gguf",
                sizeBytes = 500_000_000L,
                downloadUrl = "https://hf-mirror.com/xororz/sdxl-qnn/resolve/main/standalone-model.gguf",
                provider = ModelRepositoryProvider.HUGGING_FACE
            )
        )

        // Snapdragon 8 Gen 3 device
        val snapdragonPartition = partitionCommunityQnnFiles(files, deviceChipsetCode = "SM8650")
        assertEquals(3, snapdragonPartition.groups.size)
        assertEquals(listOf("standalone-model.gguf"), snapdragonPartition.remainingFiles.map { it.name })

        val pony = snapdragonPartition.groups[0]
        assertEquals("Pony Diffusion V6 XL", pony.title)
        assertEquals("SDXL · 1024", pony.architectureLabel)
        assertEquals("QNN 2.28", pony.qnnSdkLabel)
        assertEquals(listOf("8elite", "8gen3", "8gen2", "min"), pony.variants.map { it.socTag })
        assertEquals(1, pony.recommendedVariantIndex)
        assertTrue(pony.variants[1].recommendedForDevice)
        assertEquals(1, pony.variants.count { it.recommendedForDevice })

        val chillout = snapdragonPartition.groups[1]
        assertEquals("Chillout Mix Ni Fix", chillout.title)
        assertEquals("SD 1.5 · 512", chillout.architectureLabel)
        assertEquals(listOf("8gen3", "8+gen1"), chillout.variants.map { it.socTag })

        val juggernaut = snapdragonPartition.groups[2]
        assertEquals("SDXL · 1024", juggernaut.architectureLabel)
        assertEquals("DMD2", juggernaut.speedTag)

        // Universal Device Admission: non-Snapdragon (MediaTek) and blank/unknown devices
        // still see ALL variants without hiding or removing a single build.
        listOf("MT6989", "EXYNOS2400", "").forEach { chipset ->
            val partition = partitionCommunityQnnFiles(files, deviceChipsetCode = chipset)
            val group = partition.groups.first()
            assertEquals(
                "Chipset '$chipset' must keep every variant visible",
                listOf("8elite", "8gen3", "8gen2", "min"),
                group.variants.map { it.socTag }
            )
            assertEquals("min", group.variants[group.recommendedVariantIndex].socTag)
        }
    }

    @Test
    fun advisorySocRankingCoversFlagshipSnapdragonAndFallbackChipsets() {
        val allTags = listOf("8elite_gen5", "8elite", "8gen3", "8sgen3", "8gen2", "8+gen1", "8gen1", "7+gen2", "min")

        assertEquals("8elite_gen5", recommendQnnSocTagForChipset("SM8850", allTags))
        assertEquals("8elite", recommendQnnSocTagForChipset("SM8750-AB", allTags))
        assertEquals("8gen3", recommendQnnSocTagForChipset("SM8650", allTags))
        assertEquals("8sgen3", recommendQnnSocTagForChipset("SM8635", allTags))
        assertEquals("8gen2", recommendQnnSocTagForChipset("SM8550", allTags))
        assertEquals("8+gen1", recommendQnnSocTagForChipset("SM8475", allTags))
        assertEquals("8gen1", recommendQnnSocTagForChipset("SM8450", allTags))
        assertEquals("7+gen2", recommendQnnSocTagForChipset("SM7475", allTags))
        assertEquals("min", recommendQnnSocTagForChipset("MT6989", allTags))
        assertEquals("min", recommendQnnSocTagForChipset("", allTags))

        // Falls back cleanly when exact SoC build is absent from the repository
        assertEquals("8gen3", recommendQnnSocTagForChipset("SM8750", listOf("8gen3", "8gen2", "min")))
        assertEquals("8gen3", recommendQnnSocTagForChipset("MT6989", listOf("8gen3", "8gen2")))
    }

    @Test
    fun detectsInstalledVariantsAndActivePresetRepos() {
        val file = remoteZip("xororz/sdxl-qnn", "PonyDiffusionV6XL_qnn2.28_8gen3.zip", 2_200_000_000L)
        val installed = listOf(
            LocalImageModelUiItem(
                id = "img-1",
                displayName = "PonyDiffusionV6XL_qnn2.28_8gen3",
                runtimeLabel = "QNN",
                familyLabel = "SDXL",
                fileName = "PonyDiffusionV6XL_qnn2.28_8gen3.zip",
                sizeBytes = 2_200_000_000L,
                imageSize = "1024x1024"
            )
        )
        assertTrue(isCommunityQnnVariantInstalled(file, installed))
        assertFalse(
            isCommunityQnnVariantInstalled(
                remoteZip("xororz/sdxl-qnn", "PonyDiffusionV6XL_qnn2.28_8gen2.zip", 2_100_000_000L),
                installed
            )
        )

        val sdxlPreset = COMMUNITY_QNN_PRESET_REPOS.first { it.repoId == "xororz/sdxl-qnn" }
        assertTrue(matchesCommunityPresetRepo("https://hf-mirror.com/xororz/sdxl-qnn", sdxlPreset))
        assertTrue(matchesCommunityPresetRepo("xororz/sdxl-qnn", sdxlPreset))
        assertFalse(matchesCommunityPresetRepo("https://hf-mirror.com/xororz/sd-qnn", sdxlPreset))
    }

    @Test
    fun communityQnnStringResourcesHaveExactZhEnParity() {
        val pairs = listOf(
            "feature/modelhub/src/main/res/values/strings_modelh_market_and_downloads.xml" to
                "feature/modelhub/src/main/res/values-en/strings_modelh_market_and_downloads.xml",
            "feature/modelhub/src/main/res/values/strings_modelh_recommended_models_section.xml" to
                "feature/modelhub/src/main/res/values-en/strings_modelh_recommended_models_section.xml"
        )
        val keyRegex = Regex("""<string\s+name="([^"]+)"""")
        pairs.forEach { (zhPath, enPath) ->
            val zhKeys = keyRegex.findAll(repoFile(zhPath)).map { it.groupValues[1] }.toSet()
            val enKeys = keyRegex.findAll(repoFile(enPath)).map { it.groupValues[1] }.toSet()
            assertEquals("Key mismatch between $zhPath and $enPath", zhKeys, enKeys)
        }
    }

    private fun remoteZip(repoId: String, name: String, sizeBytes: Long): RemoteModelFile = RemoteModelFile(
        repoId = repoId,
        revision = "main",
        path = name,
        name = name,
        sizeBytes = sizeBytes,
        downloadUrl = "https://hf-mirror.com/$repoId/resolve/main/$name",
        provider = ModelRepositoryProvider.HUGGING_FACE
    )

    private fun repoFile(relativePath: String): String {
        var dir: File? = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText(Charsets.UTF_8)
            dir = dir.parentFile
        }
        error("Unable to locate $relativePath")
    }
}
