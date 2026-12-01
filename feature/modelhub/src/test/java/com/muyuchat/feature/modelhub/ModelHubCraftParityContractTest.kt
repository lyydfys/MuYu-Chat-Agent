package com.muyuchat.feature.modelhub

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards 4-theme craft parity across `:feature:modelhub` (System / Light / Dark / Soft-Light Glass):
 * standalone page scope, soft-glass card & segmented-pill surfaces, zero shadow elevation in
 * soft-glass mode, and top scroll-edge feathering across every scrollable tab.
 */
class ModelHubCraftParityContractTest {

    @Test
    fun `model hub screen wires soft glass page scope and segmented pill craft`() {
        val screen = repoFile("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/ModelHubScreen.kt")
        assertTrue(screen.contains("McaSoftGlassPageScope"))
        assertTrue(screen.contains(".mcaSoftGlassPageCanvas()"))
        assertTrue(screen.contains("McaSoftGlassTier.Pill"))
        assertTrue(screen.contains("MaterialTheme.colorScheme.surfaceBright"))
    }

    @Test
    fun `shared card box uses soft glass regular tier and suppresses m3 shadow in glass mode`() {
        val shared = repoFile("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/ModelHubSharedComponents.kt")
        assertTrue(shared.contains(".mcaSoftGlass(cardShape, McaSoftGlassTier.Regular, sampleBackdrop = false)"))
        assertTrue(shared.contains("if (softGlass) 0.dp"))
    }

    @Test
    fun `all model hub scrollable sections feather top scroll edge and cloud editor inherits canvas`() {
        listOf(
            "feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/LocalModelsSection.kt",
            "feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/CloudModelsSection.kt",
            "feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/RecommendedModelsSection.kt",
            "feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/MarketAndDownloads.kt",
        ).forEach { relative ->
            val source = repoFile(relative)
            assertTrue("$relative must feather top scroll edge", source.contains(".mcaTopScrollEdgeFade("))
        }

        val cloud = repoFile("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/CloudModelsSection.kt")
        assertTrue(
            "CloudModelEditorPage must use mcaSoftGlassCanvas inside SwipeBackPage",
            cloud.contains(".mcaSoftGlassCanvas()"),
        )
    }

    private fun repoFile(relativePath: String): String {
        var dir: File? = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText(Charsets.UTF_8)
            dir = dir.parentFile
        }
        error("Unable to locate $relativePath from ${System.getProperty("user.dir")}")
    }
}
