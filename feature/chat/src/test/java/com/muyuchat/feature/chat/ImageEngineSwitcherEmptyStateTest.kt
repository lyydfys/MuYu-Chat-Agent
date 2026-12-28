package com.muyuchat.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// B45/S2: the image-page model dropdown must distinguish "capabilities still being prepared" from
// "the catalog really has no models". Only the local source can be in the loading state; the cloud
// rows are projected synchronously from state.cloudModels and keep their existing wording.
//
// The three sentences moved into values / values-en. The pure helper has no composition context, so
// it now returns a @StringRes id and the composition resolves it with stringResource; these
// assertions therefore pin the branch-to-resource mapping instead of a literal in one language.
class ImageEngineSwitcherEmptyStateTest {
    @Test
    fun localEmptyStateShowsLoadingUntilTheCatalogRowsArePrepared() {
        assertEquals(
            R.string.image_engine_template_screens_empty_local_models_loading,
            imageEngineMenuEmptyTextRes(isCloud = false, loading = true)
        )
        assertEquals(
            R.string.image_engine_template_screens_empty_local_models,
            imageEngineMenuEmptyTextRes(isCloud = false, loading = false)
        )
    }

    @Test
    fun cloudEmptyStateKeepsItsWordingRegardlessOfTheLocalLoadingFlag() {
        assertEquals(
            R.string.image_engine_template_screens_empty_cloud_models,
            imageEngineMenuEmptyTextRes(isCloud = true, loading = true)
        )
        assertEquals(
            R.string.image_engine_template_screens_empty_cloud_models,
            imageEngineMenuEmptyTextRes(isCloud = true, loading = false)
        )
    }

    @Test
    fun theThreeEmptyStatesStayThreeDistinctResources() {
        // Keeps what the old literal assertions protected: "still preparing" must not collapse onto
        // "there are no models" (a copy-pasted resource id would silently show the wrong sentence).
        val emptyStateResources = setOf(
            imageEngineMenuEmptyTextRes(isCloud = false, loading = true),
            imageEngineMenuEmptyTextRes(isCloud = false, loading = false),
            imageEngineMenuEmptyTextRes(isCloud = true, loading = false)
        )
        assertTrue(
            "三种空态必须映射到三条不同文案，实际是 $emptyStateResources",
            emptyStateResources.size == 3
        )
    }

    @Test
    fun compactImageModelPillLabelShortensVerboseNamesCleanly() {
        assertEquals(
            "Qwen 2.1 DMD2 · Q4",
            compactImageModelPillLabel("Qwen-Image-2.1 DMD2 (2-step Q4)")
        )
        assertEquals(
            "Qwen 2.1 · Q4",
            compactImageModelPillLabel("Qwen-Image-2.1 (Q4)")
        )
        assertEquals(
            "SDXL Turbo QNN",
            compactImageModelPillLabel("SDXL Turbo QNN")
        )
        assertEquals("", compactImageModelPillLabel("   "))
    }
}
