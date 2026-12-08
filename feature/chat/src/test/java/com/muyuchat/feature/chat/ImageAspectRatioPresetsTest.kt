package com.muyuchat.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageAspectRatioPresetsTest {
    @Test
    fun `fixed size models emit no aspect ratio presets`() {
        val presets = computeImageAspectRatioPresets(
            defaultWidth = 512,
            defaultHeight = 512,
            minWidth = 512,
            maxWidth = 512,
            minHeight = 512,
            maxHeight = 512,
            widthMultiple = 64,
            heightMultiple = 64
        )
        assertTrue(presets.isEmpty())
    }

    @Test
    fun `512-base dynamic models emit aligned portrait landscape and square presets`() {
        val presets = computeImageAspectRatioPresets(
            defaultWidth = 512,
            defaultHeight = 512,
            minWidth = 256,
            maxWidth = 1_536,
            minHeight = 256,
            maxHeight = 1_536,
            widthMultiple = 64,
            heightMultiple = 64
        )
        assertEquals(listOf("1:1", "3:4", "4:3", "2:3", "3:2", "9:16", "16:9"), presets.map { it.label })
        assertEquals(512 to 512, presets.first { it.label == "1:1" }.let { it.width to it.height })
        presets.forEach { preset ->
            assertTrue(preset.width in 256..1_536 && preset.width % 64 == 0)
            assertTrue(preset.height in 256..1_536 && preset.height % 64 == 0)
        }
        assertTrue(presets.first { it.label == "9:16" }.let { it.width < it.height })
        assertTrue(presets.first { it.label == "16:9" }.let { it.width > it.height })
    }

    @Test
    fun `1024-base dynamic models anchor presets near 1MP within bounds`() {
        val presets = computeImageAspectRatioPresets(
            defaultWidth = 1_024,
            defaultHeight = 1_024,
            minWidth = 256,
            maxWidth = 1_536,
            minHeight = 256,
            maxHeight = 1_536,
            widthMultiple = 64,
            heightMultiple = 64
        )
        assertEquals(listOf("1:1", "3:4", "4:3", "2:3", "3:2", "9:16", "16:9"), presets.map { it.label })
        assertEquals(1_024 to 1_024, presets.first { it.label == "1:1" }.let { it.width to it.height })
        presets.forEach { preset ->
            assertTrue(preset.width in 256..1_536 && preset.width % 64 == 0)
            assertTrue(preset.height in 256..1_536 && preset.height % 64 == 0)
        }
        val portrait916 = presets.first { it.label == "9:16" }
        val landscape169 = presets.first { it.label == "16:9" }
        assertEquals(portrait916.height, landscape169.width)
        assertEquals(portrait916.width, landscape169.height)
    }

    @Test
    fun `sd webui cloud model unlocks parameter normalization while standard cloud stays bypassed`() {
        val sdWebUiModel = ChatModelChoice(
            id = "cloud:webui",
            displayName = "LAN Forge",
            cloud = true,
            supportsCloudImageGenerationParameters = true,
            supportsImageNegativePrompt = true,
            supportsImageClipSkip = true,
            supportedImageTaskModes = setOf(
                ImageGenerationUiTaskMode.TEXT_TO_IMAGE,
                ImageGenerationUiTaskMode.IMG2IMG,
                ImageGenerationUiTaskMode.INPAINT
            ),
            imageDefaultWidth = 1024,
            imageDefaultHeight = 1024,
            imageMinWidth = 256,
            imageMaxWidth = 2048,
            imageWidthMultiple = 8,
            imageMinHeight = 256,
            imageMaxHeight = 2048,
            imageHeightMultiple = 8,
            imageDefaultSteps = 24,
            imageMinSteps = 1,
            imageMaxSteps = 150,
            imageDefaultCfgScale = 7.0,
            imageMinCfgScale = 1.0,
            imageMaxCfgScale = 30.0,
            imageDefaultSampler = "dpm++2m_karras",
            imageSupportedSamplers = listOf("dpm++2m_karras", "euler_a")
        )
        val normalized = ImageGenerationUiParameterSnapshot(
            taskModeName = ImageGenerationUiTaskMode.TEXT_TO_IMAGE.name,
            strengthText = "0.75",
            controlStrengthText = "0.8",
            negativePrompt = "",
            disableModelNegativePrompt = false,
            clipSkipText = "2",
            vaeTilingEnabled = false,
            batchCount = 1,
            widthText = "835",
            heightText = "1219",
            stepsText = "200",
            cfgScaleText = "40.0",
            seedText = "",
            sampler = "unknown_sampler"
        ).normalizedForImageModel(sdWebUiModel)

        assertEquals("832", normalized.widthText)
        assertEquals("1216", normalized.heightText)
        assertEquals("150", normalized.stepsText)
        assertEquals("30", normalized.cfgScaleText)
        assertEquals("dpm++2m_karras", normalized.sampler)

        val standardCloudModel = ChatModelChoice(
            id = "cloud:openai",
            displayName = "OpenAI",
            cloud = true
        )
        val raw = ImageGenerationUiParameterSnapshot(
            taskModeName = ImageGenerationUiTaskMode.TEXT_TO_IMAGE.name,
            strengthText = "0.75",
            controlStrengthText = "0.8",
            negativePrompt = "",
            disableModelNegativePrompt = false,
            clipSkipText = "",
            vaeTilingEnabled = false,
            batchCount = 1,
            widthText = "835",
            heightText = "1219",
            stepsText = "200",
            cfgScaleText = "7.0",
            seedText = "",
            sampler = "euler"
        )
        assertEquals(raw, raw.normalizedForImageModel(standardCloudModel))
    }
}
