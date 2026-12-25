package com.muyuchat.mca.video.cloud

import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoMode
import com.muyuchat.core.video.contract.CloudVideoProtocol
import com.muyuchat.core.video.contract.CloudVideoRequest
import com.muyuchat.core.video.contract.CloudVideoStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudVideoProtocolRegistryTest {

    @Test
    fun detectProtocol_matchesAllCommercialProvidersAndGatewayFallback() {
        assertEquals(
            CloudVideoProtocol.DASHSCOPE_WANX,
            CloudVideoProtocolRegistry.detectProtocol(CloudVideoProtocol.DASHSCOPE_WANX.defaultBaseUrl),
        )
        assertEquals(
            CloudVideoProtocol.VOLCENGINE_ARK,
            CloudVideoProtocolRegistry.detectProtocol(CloudVideoProtocol.VOLCENGINE_ARK.defaultBaseUrl),
        )
        assertEquals(
            CloudVideoProtocol.MINIMAX_HAILUO,
            CloudVideoProtocolRegistry.detectProtocol(CloudVideoProtocol.MINIMAX_HAILUO.defaultBaseUrl),
        )
        assertEquals(
            CloudVideoProtocol.KLING_AI,
            CloudVideoProtocolRegistry.detectProtocol(CloudVideoProtocol.KLING_AI.defaultBaseUrl),
        )
        assertEquals(
            CloudVideoProtocol.SILICONFLOW,
            CloudVideoProtocolRegistry.detectProtocol(CloudVideoProtocol.SILICONFLOW.defaultBaseUrl),
        )
        assertEquals(
            CloudVideoProtocol.GEMINI_VEO,
            CloudVideoProtocolRegistry.detectProtocol(CloudVideoProtocol.GEMINI_VEO.defaultBaseUrl),
        )
        assertEquals(
            CloudVideoProtocol.OPENAI_COMPATIBLE,
            CloudVideoProtocolRegistry.detectProtocol(CloudVideoProtocol.OPENAI_COMPATIBLE.defaultBaseUrl),
        )
    }

    @Test
    fun buildSubmitAndPollSpecs_coverAllEightProtocols() {
        val request = CloudVideoRequest(
            prompt = "A golden retriever running on a sunlit beach",
            mode = CloudVideoMode.TEXT_TO_VIDEO,
            aspectRatio = "16:9",
            resolution = "1080p",
            durationSec = 8,
            generateAudio = true,
        )
        val fallbackBase = CloudVideoProtocol.OPENAI_COMPATIBLE.defaultBaseUrl
        for (protocol in CloudVideoProtocol.entries) {
            val config = CloudVideoConfig(
                protocol = protocol,
                baseUrl = protocol.defaultBaseUrl.ifBlank { fallbackBase },
                apiKey = "test-key",
                modelId = protocol.defaultModelId.ifBlank { "custom-video-v1" },
                customSubmitPath = "/v1/jobs",
                customStatusPathTemplate = "/v1/jobs/{id}",
            )
            val submit = CloudVideoProtocolRegistry.buildSubmitSpec(config, request)
            assertEquals("POST", submit.method)
            assertTrue("Submit URL should start with https for $protocol", submit.url.startsWith("https"))
            assertNotNull("Submit body should not be null for $protocol", submit.jsonBody)

            val poll = CloudVideoProtocolRegistry.buildPollSpec(config, jobId = "job_123")
            assertTrue("Poll URL should start with https for $protocol", poll.url.startsWith("https"))
        }
    }

    @Test
    fun parseSubmitAndPollResponses_handleMajorProviderEnvelopes() {
        val sampleVideoUrl = CloudVideoProtocol.OPENAI_COMPATIBLE.defaultBaseUrl + "/files/out.mp4"

        val dashSubmit = CloudVideoProtocolRegistry.parseSubmitResponse("""{"output":{"task_id":"dash-001"}}""")
        assertEquals("dash-001", dashSubmit.jobId)
        val dashPoll = CloudVideoProtocolRegistry.parsePollResponse(
            """{"output":{"task_status":"SUCCEEDED","video_url":"$sampleVideoUrl"}}""",
        )
        assertEquals(CloudVideoStage.SUCCEEDED, dashPoll.stage)
        assertEquals(sampleVideoUrl, dashPoll.videoUrl)

        val veoRunning = CloudVideoProtocolRegistry.parsePollResponse("""{"name":"operations/op-1","done":false}""")
        assertEquals(CloudVideoStage.GENERATING, veoRunning.stage)
        val veoDone = CloudVideoProtocolRegistry.parsePollResponse(
            """{"name":"operations/op-1","done":true,"response":{"generateVideoResponse":{"generatedSamples":[{"video":{"uri":"$sampleVideoUrl"}}]}}}""",
        )
        assertEquals(CloudVideoStage.SUCCEEDED, veoDone.stage)
        assertEquals(sampleVideoUrl, veoDone.videoUrl)

        val mmPoll = CloudVideoProtocolRegistry.parsePollResponse("""{"status":"Success","file_id":"file_999"}""")
        assertEquals(CloudVideoStage.SUCCEEDED, mmPoll.stage)
        assertEquals("file_999", mmPoll.fileId)

        val arkPoll = CloudVideoProtocolRegistry.parsePollResponse(
            """{"status":"succeeded","content":{"video_url":"$sampleVideoUrl"}}""",
        )
        assertEquals(CloudVideoStage.SUCCEEDED, arkPoll.stage)
        assertEquals(sampleVideoUrl, arkPoll.videoUrl)
    }

    @Test
    fun parseModelsResponse_supportsOpenAiAndGeminiFormats() {
        val openai = CloudVideoProtocolRegistry.parseModelsResponse(
            """{"data":[{"id":"sora-2"},{"id":"veo-3.0-generate-preview"}]}""",
        )
        assertEquals(listOf("sora-2", "veo-3.0-generate-preview"), openai)

        val gemini = CloudVideoProtocolRegistry.parseModelsResponse(
            """{"models":[{"name":"models/veo-3.0-generate-preview"}]}""",
        )
        assertEquals(listOf("veo-3.0-generate-preview"), gemini)
    }
}
