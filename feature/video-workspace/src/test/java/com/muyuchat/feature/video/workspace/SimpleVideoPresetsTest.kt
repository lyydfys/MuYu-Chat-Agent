package com.muyuchat.feature.video.workspace

import com.muyuchat.core.video.contract.WAN_GEOMETRY_MULTIPLE
import com.muyuchat.core.video.contract.isWanAlignedFrameCount
import com.muyuchat.core.video.contract.validateVideoWorkflow
import com.muyuchat.core.video.contract.VideoNodeTypeId
import com.muyuchat.core.video.contract.VideoNodeValue
import com.muyuchat.feature.video.workspace.editor.VideoGraphEditorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleVideoPresetsTest {

    @Test
    fun `every aspect ratio preset is Wan-aligned and uniquely matchable`() {
        VideoAspectRatioPreset.entries.forEach { preset ->
            assertEquals(0L, preset.width % WAN_GEOMETRY_MULTIPLE)
            assertEquals(0L, preset.height % WAN_GEOMETRY_MULTIPLE)
            assertEquals(preset, VideoAspectRatioPreset.matching(preset.width, preset.height))
        }
    }

    @Test
    fun `every resolution tier and aspect ratio stays Wan-aligned and matches by orientation`() {
        VideoResolutionTier.entries.forEach { tier ->
            VideoAspectRatioPreset.entries.forEach { aspect ->
                val (w, h) = tier.dimensionsFor(aspect)
                assertEquals(0L, w % WAN_GEOMETRY_MULTIPLE)
                assertEquals(0L, h % WAN_GEOMETRY_MULTIPLE)
                assertEquals(tier, VideoResolutionTier.matching(w, h))
                assertEquals(aspect, VideoAspectRatioPreset.matching(w, h))
            }
        }
        assertEquals(320L to 576L, VideoResolutionTier.DRAFT_320P.dimensionsFor(VideoAspectRatioPreset.PORTRAIT_9_16))
        assertEquals(576L to 320L, VideoResolutionTier.DRAFT_320P.dimensionsFor(VideoAspectRatioPreset.LANDSCAPE_16_9))
        assertEquals(320L to 320L, VideoResolutionTier.DRAFT_320P.dimensionsFor(VideoAspectRatioPreset.SQUARE_1_1))
    }

    @Test
    fun `every duration preset is 4k+1 aligned and reports real duration at 24fps`() {
        VideoDurationPreset.entries.forEach { preset ->
            assertTrue(isWanAlignedFrameCount(preset.frames))
            assertEquals(preset, VideoDurationPreset.matching(preset.frames))
        }
        assertEquals("0.2", VideoDurationPreset.QUICK_PREVIEW.formattedSecondsAt(24L))
        assertEquals("1.4", VideoDurationPreset.STANDARD.formattedSecondsAt(24L))
        assertEquals("3.4", VideoDurationPreset.LONG.formattedSecondsAt(24L))
    }

    @Test
    fun `quality presets map deterministically onto external engine and decode flags`() {
        assertEquals(
            VideoQualitySpeedPreset.FAST_TURBO,
            VideoQualitySpeedPreset.matching(externalEngineEnabled = true, fullVaeDecode = false, steps = 4L),
        )
        assertEquals(
            VideoQualitySpeedPreset.BALANCED_TURBO_6,
            VideoQualitySpeedPreset.matching(externalEngineEnabled = true, fullVaeDecode = false, steps = 6L),
        )
        assertEquals(
            VideoQualitySpeedPreset.QUALITY_FULL_VAE,
            VideoQualitySpeedPreset.matching(externalEngineEnabled = true, fullVaeDecode = true, steps = 4L),
        )
        assertEquals(
            null,
            VideoQualitySpeedPreset.matching(externalEngineEnabled = false, fullVaeDecode = false, steps = 4L),
        )
    }

    @Test
    fun `interpolation presets compute exact output frame counts`() {
        assertEquals(17L, VideoInterpolationPreset.OFF.outputFrames(17L))
        assertEquals(33L, VideoInterpolationPreset.X2.outputFrames(17L))
        assertEquals(49L, VideoInterpolationPreset.X3.outputFrames(17L))
        assertEquals(1L, VideoInterpolationPreset.X2.outputFrames(1L))
        assertEquals(VideoInterpolationPreset.OFF, VideoInterpolationPreset.matching(1))
        assertEquals(VideoInterpolationPreset.X2, VideoInterpolationPreset.matching(2))
        assertEquals(VideoInterpolationPreset.X3, VideoInterpolationPreset.matching(3))
        assertEquals(VideoInterpolationPreset.OFF, VideoInterpolationPreset.matching(99))
    }

    @Test
    fun `sampler presets map deterministically onto external sampler names`() {
        assertEquals(VideoSamplerPreset.LCM, VideoSamplerPreset.matching("lcm"))
        assertEquals(VideoSamplerPreset.LCM, VideoSamplerPreset.matching(" LCM "))
        assertEquals(VideoSamplerPreset.DPM_PP_2M, VideoSamplerPreset.matching("dpm++2m"))
        assertEquals(VideoSamplerPreset.EULER, VideoSamplerPreset.matching("euler"))
        assertEquals(null, VideoSamplerPreset.matching("unknown_sampler"))
    }

    @Test
    fun `applying presets produces valid executable Wan workflows`() {
        val editor = VideoGraphEditorState(VideoWorkflowTemplates.textToVideoTemplate(prompt = "cats"))
        val condId = editor.document.nodes.first { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }.nodeId
        val samplerId = editor.document.nodes.first { it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId }.nodeId
        VideoAspectRatioPreset.entries.forEach { aspect ->
            VideoDurationPreset.entries.forEach { duration ->
                editor.setParam(condId, "width", VideoNodeValue.LongValue(aspect.width))
                editor.setParam(condId, "height", VideoNodeValue.LongValue(aspect.height))
                editor.setParam(condId, "frames", VideoNodeValue.LongValue(duration.frames))
                editor.setParam(samplerId, "steps", VideoNodeValue.LongValue(VideoQualitySpeedPreset.FAST_TURBO.steps))
                assertTrue(
                    "preset ${aspect.name}/${duration.name} must validate cleanly: ${editor.issues}",
                    validateVideoWorkflow(editor.document).isEmpty(),
                )
            }
        }
    }
}
