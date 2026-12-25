package com.muyuchat.mca.video.cloud

import com.muyuchat.core.video.contract.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class CloudVideoSafetyTest {
    private val config = CloudVideoConfig(CloudVideoProtocol.GEMINI_VEO, apiKey = "test-only")
    private fun key(url: String) = CloudVideoTransport.downloadRequest(config, url.toHttpUrl())
        .header("x-goog-api-key")

    @Test fun redirectsRebuildCredentialsFromOrigin() {
        assertEquals(config.apiKey, key(config.baseUrl))
        assertNull(key("https://generativelanguage.googleapis.com.example.org/file"))
        assertNull(key("https://generativelanguage.googleapis.com:444/file"))
        assertThrows(IllegalArgumentException::class.java) { key("http://example.org/file") }
        assertFalse(config.toString().contains(config.apiKey))
    }

    @Test fun chunkedBodyCannotExceedLimit() {
        val target = ByteArrayOutputStream()
        assertThrows(IllegalStateException::class.java) {
            CloudVideoTransport.copyBounded(ByteArray(4097).inputStream(), target, 4096)
        }
        assertTrue(target.size() <= 4096)
    }

    @Test fun editorGraphPreparesImageAndSubmitsExactlyOnce() = runBlocking {
        fun node(id: String, type: VideoNodeTypeId, vararg deps: String) =
            VideoDagNodeSpec(id, type.typeId, if (type == VideoNodeTypeId.WAN_SAMPLER)
                VideoExecutionTarget.CLOUD_API else VideoExecutionTarget.AUTO, deps.toList())
        val nodes = listOf(
            node("pic", VideoNodeTypeId.INPUT_IMAGE),
            node("input", VideoNodeTypeId.INPUT_TEXT),
            node("model", VideoNodeTypeId.WAN22_TI2V_5B_MODEL),
            node("conditioning", VideoNodeTypeId.WAN_CONDITIONING, "input", "pic", "model"),
            node("sample", VideoNodeTypeId.WAN_SAMPLER, "conditioning", "model"),
            node("decode", VideoNodeTypeId.WAN_DECODE, "sample", "model"),
            node("encode", VideoNodeTypeId.ENCODE_MP4, "decode"),
            node("save", VideoNodeTypeId.SAVE_ASSET, "encode"),
        )
        val request = CloudVideoRequest("test", mode = CloudVideoMode.IMAGE_TO_VIDEO,
            firstFrameUri = "local", workflow = nodes.reversed())
        var calls = 0
        val result = executeCloudPipeline(request, { "encoded-$it" }) { first, last ->
            calls++
            assertEquals("encoded-local", first)
            assertNull(last)
            CloudVideoExecutionResult.Succeeded("result.mp4", providerJobId = "ok")
        }
        assertTrue(result is CloudVideoExecutionResult.Succeeded)
        assertEquals(1, calls)
    }

    @Test fun missingFrameNeverSubmits() = runBlocking {
        var submits = 0
        val result = executeCloudPipeline(
            CloudVideoRequest("test", mode = CloudVideoMode.FIRST_LAST_FRAME, firstFrameUri = "image"),
            { it },
        ) { _, _ -> submits++; CloudVideoExecutionResult.Canceled() }
        assertEquals(0, submits)
        assertTrue(result is CloudVideoExecutionResult.Failed)
    }

    @Test fun cancellationEscapesGraph() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                executeCloudPipeline(CloudVideoRequest("test"), { null }) { _, _ -> throw CancellationException() }
            }
        }
    }

    @Test fun customGatewayDiscoveryDoesNotRedirectToDefaultProvider() {
        val gateway = CloudVideoConfig(CloudVideoProtocol.DASHSCOPE_WANX,
            baseUrl = "https://custom.example/v1", apiKey = "fixture")
        val request = checkNotNull(CloudVideoProtocolRegistry.buildModelsListSpec(gateway))
        assertEquals("https://custom.example/v1/models", request.url)
    }

    @Test fun twoFramesReachOneBillableCallInOrder() = runBlocking {
        var count = 0
        val result = executeCloudPipeline(
            CloudVideoRequest("test", mode = CloudVideoMode.FIRST_LAST_FRAME,
                firstFrameUri = "A", lastFrameUri = "B"),
            { "encoded-$it" },
        ) { first, last ->
            assertEquals("encoded-A", first)
            assertEquals("encoded-B", last)
            count++
            CloudVideoExecutionResult.Succeeded("/output.mp4", providerJobId = "test")
        }
        assertEquals(1, count)
        assertTrue(result is CloudVideoExecutionResult.Succeeded)
    }

    @Test fun agnesUsesVideoIdAndOmitsAspectRatioForKeyframes() {
        val settings = CloudVideoConfig(baseUrl = "https://api.agnes-ai.cn/v1/videos", modelId = AgnesFlash.MODEL)
        val registry = CloudVideoProtocolRegistry
        val request = CloudVideoRequest("dance", mode = CloudVideoMode.IMAGE_TO_VIDEO, firstFrameUri = "https://example.org/frame")
        val spec = registry.buildSubmitSpec(settings, request)
        assertEquals(settings.baseUrl, spec.url)
        val payload = org.json.JSONObject(spec.jsonBody!!)
        assertEquals("keyframe", payload.getString("mode"))
        assertEquals("720P", payload.getString("size"))
        assertFalse(payload.has("aspect_ratio"))
        assertFalse(payload.has("input_reference"))
        val parsed = registry.parseSubmitResponse("""{"id":"other","video_id":"v&1"}""", settings)
        val poll = registry.buildPollSpec(settings, parsed.jobId!!).url.toHttpUrl()
        assertEquals("/agnesapi", poll.encodedPath)
        assertEquals("v&1", poll.queryParameter("video_id"))
        assertEquals(AgnesFlash.MODEL, poll.queryParameter("model_name"))
    }
}
