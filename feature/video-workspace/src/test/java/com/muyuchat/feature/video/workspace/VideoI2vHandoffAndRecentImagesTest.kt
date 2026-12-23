package com.muyuchat.feature.video.workspace

import androidx.lifecycle.SavedStateHandle
import com.muyuchat.core.video.contract.VideoI2vHandoff
import com.muyuchat.core.video.contract.VideoI2vHandoffPort
import com.muyuchat.core.video.contract.VideoNodeValue
import com.muyuchat.core.video.contract.VideoRecentImage
import com.muyuchat.core.video.contract.VideoRecentImagesPort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoI2vHandoffAndRecentImagesTest {

    private class FakeHandoffPort(initial: VideoI2vHandoff? = null) : VideoI2vHandoffPort {
        private val state = MutableStateFlow(initial)
        override val pending: StateFlow<VideoI2vHandoff?> = state.asStateFlow()
        override fun consume(): VideoI2vHandoff? = state.getAndUpdate { null }
        fun stage(handoff: VideoI2vHandoff) {
            state.value = handoff
        }
    }

    private class FakeRecentImagesPort(
        private val items: List<VideoRecentImage>,
    ) : VideoRecentImagesPort {
        override suspend fun listRecent(limit: Int): List<VideoRecentImage> = items.take(limit)
    }

    private fun currentPrompt(vm: VideoWorkspaceViewModel): String =
        (vm.document().node("n_input")?.params?.get("prompt") as? VideoNodeValue.TextValue)?.text.orEmpty()

    private fun currentImageNodeRef(vm: VideoWorkspaceViewModel): String? =
        (vm.document().node("n_image")?.params?.get("image") as? VideoNodeValue.ImageAssetRefValue)?.assetId

    @Test
    fun `handoff switches to I2V, sets first frame and prompt, preserves MiniMax-H3, and consumes once`() {
        val handoffPort = FakeHandoffPort(
            VideoI2vHandoff(
                imageReference = "/data/user/0/app/files/images/cat.png",
                prompt = "an orange cat stretching in warm morning sunlight",
                createdAtMs = 1_000L,
            ),
        )
        val vm = VideoWorkspaceViewModel(
            savedState = SavedStateHandle(),
            port = null,
            importPort = null,
            remotePort = null,
            i2vHandoffPort = handoffPort,
        )

        assertEquals(VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO, vm.mode.value)
        assertEquals("/data/user/0/app/files/images/cat.png", vm.inputImageUri.value)
        assertEquals("/data/user/0/app/files/images/cat.png", currentImageNodeRef(vm))
        assertEquals("an orange cat stretching in warm morning sunlight", currentPrompt(vm))
        assertNull("handoff must be cleared after first consumption", handoffPort.pending.value)

        // User edits prompt and selects MiniMax-H3 after arriving in Video Workspace.
        vm.setVideoModelFamily("minimax_h3")
        vm.setMiniMaxH3DitMode("flash_14b_q6k")
        vm.setMiniMaxH3Resolution(384, 576)
        vm.setMiniMaxH3Frames(22)
        vm.updatePrompt("user custom follow-up prompt")

        // Re-entering or calling consumePendingI2vHandoff() again must NOT overwrite user edits.
        assertFalse(vm.consumePendingI2vHandoff())
        assertEquals("user custom follow-up prompt", currentPrompt(vm))
        assertEquals("minimax_h3", vm.videoModelFamily.value)
        assertEquals("flash_14b_q6k", vm.miniMaxH3DitMode.value)
        assertEquals(384, vm.miniMaxH3Width.value)
        assertEquals(576, vm.miniMaxH3Height.value)
        assertEquals(22, vm.miniMaxH3Frames.value)

        // A second explicit T2I -> I2V jump updates image & prompt while preserving MiniMax-H3 config.
        handoffPort.stage(
            VideoI2vHandoff(
                imageReference = "/data/user/0/app/files/images/city.png",
                prompt = "neon cyberpunk street at night",
            ),
        )
        assertTrue(vm.consumePendingI2vHandoff())
        assertEquals("/data/user/0/app/files/images/city.png", vm.inputImageUri.value)
        assertEquals("neon cyberpunk street at night", currentPrompt(vm))
        assertEquals("minimax_h3", vm.videoModelFamily.value)
        assertEquals("flash_14b_q6k", vm.miniMaxH3DitMode.value)
        assertEquals(384, vm.miniMaxH3Width.value)
        assertEquals(576, vm.miniMaxH3Height.value)
    }

    @Test
    fun `selecting a recent generated image updates I2V state and conservatively preserves user prompt`() = runBlocking {
        val recent1 = VideoRecentImage(
            id = "img-1",
            imageReference = "/tmp/gen_1.png",
            prompt = "misty pine forest at dawn",
            createdAtMs = 2_000L,
        )
        val recent2 = VideoRecentImage(
            id = "img-2",
            imageReference = "/tmp/gen_2.png",
            prompt = "ocean waves crashing on basalt cliffs",
            createdAtMs = 1_000L,
        )
        val recentNoPrompt = VideoRecentImage(
            id = "img-3",
            imageReference = "/tmp/gen_3.png",
            prompt = "",
            createdAtMs = 500L,
        )
        val vm = VideoWorkspaceViewModel(
            savedState = SavedStateHandle(),
            port = null,
            importPort = null,
            remotePort = null,
            recentImagesPort = FakeRecentImagesPort(listOf(recent1, recent2, recentNoPrompt)),
        )

        val loaded = vm.refreshRecentImagesNow()
        assertEquals(listOf("img-1", "img-2", "img-3"), loaded.map { it.id })
        assertEquals(3, vm.recentImages.value.size)

        // Empty prompt: selecting recent1 fills both first frame and prompt.
        vm.updatePrompt("")
        val outcome1 = vm.selectRecentImage(recent1, overwritePrompt = false)
        assertEquals(VideoWorkspaceViewModel.RecentImageSelectionOutcome.IMAGE_AND_PROMPT, outcome1)
        assertEquals(VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO, vm.mode.value)
        assertEquals("/tmp/gen_1.png", vm.inputImageUri.value)
        assertEquals("/tmp/gen_1.png", currentImageNodeRef(vm))
        assertEquals("misty pine forest at dawn", currentPrompt(vm))

        // User writes custom prompt: selecting recent2 conservatively preserves user prompt.
        vm.updatePrompt("hand-written camera pan prompt")
        val outcome2 = vm.selectRecentImage(recent2, overwritePrompt = false)
        assertEquals(
            VideoWorkspaceViewModel.RecentImageSelectionOutcome.IMAGE_PRESERVED_EXISTING_PROMPT,
            outcome2,
        )
        assertEquals("/tmp/gen_2.png", vm.inputImageUri.value)
        assertEquals("hand-written camera pan prompt", currentPrompt(vm))

        // Explicit overwrite brings in recent2's prompt.
        val outcomeOverwrite = vm.selectRecentImage(recent2, overwritePrompt = true)
        assertEquals(VideoWorkspaceViewModel.RecentImageSelectionOutcome.IMAGE_AND_PROMPT, outcomeOverwrite)
        assertEquals("ocean waves crashing on basalt cliffs", currentPrompt(vm))

        // Recent image without prompt updates only the image.
        val outcomeEmpty = vm.selectRecentImage(recentNoPrompt, overwritePrompt = false)
        assertEquals(VideoWorkspaceViewModel.RecentImageSelectionOutcome.IMAGE_ONLY, outcomeEmpty)
        assertEquals("/tmp/gen_3.png", vm.inputImageUri.value)
        assertEquals("ocean waves crashing on basalt cliffs", currentPrompt(vm))
    }
}
