package com.muyuchat.feature.video.workspace

import androidx.lifecycle.SavedStateHandle
import com.muyuchat.core.video.contract.VideoNodeTypeId
import com.muyuchat.core.video.contract.VideoNodeValue
import com.muyuchat.core.video.contract.isWanAlignedFrameCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoQualityUpgradePresetsTest {

    @Test
    fun freshWorkspaceSelectsSamplerBeforeFirstSubmit() {
        val prefs = InMemoryQualityPrefs()
        assertEquals(VideoSamplerPreset.LCM.samplerId, sampler(workspace()))
        prefs.setExternalEngineEnabled(false)
        assertEquals(VideoSamplerPreset.EULER.samplerId, sampler(workspace(enginePreference = prefs)))
    }

    @Test
    fun invalidDraftUsesPreferenceButReopeningKeepsSavedSampler() {
        val store = object : VideoDraftStore {
            var data = "invalid"
            override fun load() = data
            override fun save(encoded: String) { data = encoded }
        }
        val prefs = InMemoryQualityPrefs()
        fun open() = workspace(enginePreference = prefs, draftStore = store)
        assertEquals(VideoSamplerPreset.LCM.samplerId, sampler(open()))
        prefs.setExternalEngineEnabled(false)
        assertEquals(VideoSamplerPreset.LCM.samplerId, sampler(open()))
    }

    private fun sampler(vm: VideoWorkspaceViewModel): String {
        val node = vm.document().nodes.single { it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId }
        return (node.params.getValue("sampler") as VideoNodeValue.TextValue).text
    }

    @Test
    fun `full vae quality preset uses 6 steps to avoid decoding 4-step noise`() {
        assertEquals(6L, VideoQualitySpeedPreset.QUALITY_FULL_VAE.steps)
        assertTrue(VideoQualitySpeedPreset.QUALITY_FULL_VAE.fullVaeDecode)
        assertTrue(VideoQualitySpeedPreset.QUALITY_FULL_VAE.externalEngineEnabled)
    }

    @Test
    fun `remote refine presets stay 32-aligned and preserve user prompt and orientation`() {
        RemoteVideoRefinePreset.entries.forEach { preset ->
            assertEquals(0L, preset.portraitWidth % 32L)
            assertEquals(0L, preset.portraitHeight % 32L)
            assertEquals(0L, preset.landscapeWidth % 32L)
            assertEquals(0L, preset.landscapeHeight % 32L)
            assertEquals(0L, preset.squareSize % 32L)
            assertTrue(isWanAlignedFrameCount(preset.frames))
        }

        val prefs = InMemoryQualityPrefs()
        val vm = workspace(enginePreference = prefs)
        vm.switchTemplate(VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO)
        vm.setInputImage("file:///data/user/0/app/files/gen.png")
        vm.updatePrompt("cinematic neon rain reflection")
        vm.applyAspectRatio(VideoAspectRatioPreset.LANDSCAPE_16_9)

        assertTrue(vm.applyRemoteRefinePreset(RemoteVideoRefinePreset.REMOTE_720P_REFINE))
        val doc = vm.document()
        val textNode = doc.nodes.first { it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId }
        val condNode = doc.nodes.first { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }
        val samplerNode = doc.nodes.first { it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId }

        assertEquals(
            "cinematic neon rain reflection",
            (textNode.params["prompt"] as VideoNodeValue.TextValue).text,
        )
        assertEquals("file:///data/user/0/app/files/gen.png", vm.inputImageUri.value)
        assertEquals(1280L, (condNode.params["width"] as VideoNodeValue.LongValue).value)
        assertEquals(736L, (condNode.params["height"] as VideoNodeValue.LongValue).value)
        assertEquals(49L, (condNode.params["frames"] as VideoNodeValue.LongValue).value)
        assertEquals(20L, (samplerNode.params["steps"] as VideoNodeValue.LongValue).value)
    }

    @Test
    fun `view model persists wan22 dit quant, post enhance, and hevc preferences`() {
        val prefs = InMemoryQualityPrefs()
        val vm = workspace(enginePreference = prefs)

        assertEquals("q4_0", vm.wan22DitQuant.value)
        assertTrue(vm.videoPostEnhanceEnabled.value)
        assertFalse(vm.preferHevcEncoding.value)

        vm.setWan22DitQuant("q4_k_m")
        vm.setVideoPostEnhanceEnabled(false)
        vm.setPreferHevcEncoding(true)

        assertEquals("q4_k_m", vm.wan22DitQuant.value)
        assertEquals("q4_k_m", prefs.wan22DitQuant())
        assertFalse(vm.videoPostEnhanceEnabled.value)
        assertFalse(prefs.videoPostEnhanceEnabled())
        assertTrue(vm.preferHevcEncoding.value)
        assertTrue(prefs.preferHevcEncoding())
    }

    private fun workspace(
        enginePreference: VideoExperimentalEnginePreference? = null,
        draftStore: VideoDraftStore? = null,
    ) = VideoWorkspaceViewModel(
        savedState = SavedStateHandle(), port = null, importPort = null, remotePort = null,
        enginePreference = enginePreference, draftStore = draftStore,
    )

    private class InMemoryQualityPrefs : VideoExperimentalEnginePreference {
        private var external = true
        private var ditQuant = "q4_0"
        private var postEnhance = true
        private var hevc = false

        override fun isExternalEngineEnabled(): Boolean = external
        override fun setExternalEngineEnabled(enabled: Boolean) { external = enabled }
        override fun wan22DitQuant(): String = ditQuant
        override fun setWan22DitQuant(quant: String) { ditQuant = quant }
        override fun videoPostEnhanceEnabled(): Boolean = postEnhance
        override fun setVideoPostEnhanceEnabled(enabled: Boolean) { postEnhance = enabled }
        override fun preferHevcEncoding(): Boolean = hevc
        override fun setPreferHevcEncoding(enabled: Boolean) { hevc = enabled }
    }
}
