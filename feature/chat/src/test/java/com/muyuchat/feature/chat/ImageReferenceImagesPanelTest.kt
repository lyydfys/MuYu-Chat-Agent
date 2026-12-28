package com.muyuchat.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageReferenceImagesPanelTest {

    @Test
    fun `json roundtrip enforces sixteen slot bound and filters blank entries`() {
        val raw = imageReferenceUrisToJson(
            listOf("content://a/1", " ") + (2..17).map { "content://a/$it" }
        )
        assertEquals(
            (1..16).map { "content://a/$it" },
            imageReferenceUrisFromJson(raw),
        )
        assertEquals(MAX_IMAGE_EDIT_REFERENCE_COUNT, 16)
        assertEquals(emptyList<String>(), imageReferenceUrisFromJson("not-json"))
    }

    @Test
    fun `slot update replaces appends and clears cleanly`() {
        val step1 = imageReferenceUrisWithSlotUpdated(emptyList(), 0, "file:///ref0.png")
        val step2 = imageReferenceUrisWithSlotUpdated(step1, 1, "file:///ref1.png")
        val step3 = imageReferenceUrisWithSlotUpdated(step2, 0, "file:///ref0_new.png")
        val step4 = imageReferenceUrisWithSlotUpdated(step3, 0, null)

        assertEquals(listOf("file:///ref0.png"), step1)
        assertEquals(listOf("file:///ref0.png", "file:///ref1.png"), step2)
        assertEquals(listOf("file:///ref0_new.png", "file:///ref1.png"), step3)
        assertEquals(listOf("file:///ref1.png"), step4)
    }

    @Test
    fun `task mode scoping strips stale inputs from inactive modes`() {
        val refs = listOf("file:///garment.png")
        val t2i = scopedImageInputsForTaskMode(
            taskMode = ImageGenerationUiTaskMode.TEXT_TO_IMAGE,
            inputUri = "file:///person.png",
            maskUri = "file:///mask.png",
            controlUri = "file:///ctrl.png",
            referenceUris = refs,
            supportsMultiReferenceEdit = true,
            increaseRefIndex = true,
        )
        assertEquals(ScopedImageInputs(null, null, null, emptyList(), false), t2i)

        val edit = scopedImageInputsForTaskMode(
            taskMode = ImageGenerationUiTaskMode.EDIT,
            inputUri = "file:///person.png",
            maskUri = "file:///mask.png",
            controlUri = "file:///ctrl.png",
            referenceUris = refs,
            supportsMultiReferenceEdit = true,
            increaseRefIndex = true,
        )
        assertEquals(ScopedImageInputs("file:///person.png", null, null, refs, true), edit)

        val img2img = scopedImageInputsForTaskMode(
            taskMode = ImageGenerationUiTaskMode.IMG2IMG,
            inputUri = "file:///person.png",
            maskUri = "file:///mask.png",
            controlUri = "file:///ctrl.png",
            referenceUris = refs,
            supportsMultiReferenceEdit = true,
            increaseRefIndex = true,
        )
        assertEquals(ScopedImageInputs("file:///person.png", null, null, emptyList(), false), img2img)
    }
}
