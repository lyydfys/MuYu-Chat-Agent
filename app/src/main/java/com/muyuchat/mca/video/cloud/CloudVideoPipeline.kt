package com.muyuchat.mca.video.cloud

import com.muyuchat.core.video.contract.CloudVideoExecutionResult
import com.muyuchat.core.video.contract.CloudVideoMode
import com.muyuchat.core.video.contract.CloudVideoRequest
import com.muyuchat.core.video.contract.VideoDagNodeSpec
import com.muyuchat.core.video.contract.VideoExecutionTarget
import com.muyuchat.core.video.contract.VideoNodeTypeId
import com.muyuchat.mca.video.dag.VideoHybridDagExecutor

/**
 * Provider APIs consume conditioning and return encoded media, never Wan latents.
 * Group sampling, decoding and encoding into a single billable operation. A fresh
 * executor per request prevents reusing another user's job or caching input images on disk.
 */
internal suspend fun executeCloudPipeline(
    request: CloudVideoRequest,
    encode: (String?) -> String?,
    generate: suspend (String?, String?) -> CloudVideoExecutionResult,
): CloudVideoExecutionResult {
    if (request.workflow.isNotEmpty()) return executeEditorGraph(request, encode, generate)
    val frames = buildMap {
        if (request.mode != CloudVideoMode.TEXT_TO_VIDEO) put("first", request.firstFrameUri)
        if (request.mode == CloudVideoMode.FIRST_LAST_FRAME) put("last", request.lastFrameUri)
    }
    val nodes = frames.keys.map { VideoDagNodeSpec(it, "prepare.$it", VideoExecutionTarget.LOCAL_NATIVE) } +
        VideoDagNodeSpec("generate", "cloud.video", VideoExecutionTarget.CLOUD_API, frames.keys.toList())
    var result: CloudVideoExecutionResult? = null
    val report = VideoHybridDagExecutor().execute(nodes, handler = { node, inputs ->
        if (node.target == VideoExecutionTarget.LOCAL_NATIVE) {
            val payload = requireNotNull(encode(frames[node.id])?.takeIf { it.isNotBlank() })
            VideoHybridDagExecutor.NodeOutput(node.id, "", metadata = mapOf("image" to payload))
        } else {
            val generated = generate(inputs["first"]?.metadata?.get("image"), inputs["last"]?.metadata?.get("image"))
            result = generated
            check(generated is CloudVideoExecutionResult.Succeeded)
            VideoHybridDagExecutor.NodeOutput(node.id, "", artifactPath = generated.localVideoPath)
        }
    })
    return result ?: CloudVideoExecutionResult.Failed(
        "CLOUD_PIPELINE", "Unable to process video stage: ${report.failedNodeId}",
    )
}

/** The provider performs conditioning, sampling, decoding and encoding in one paid operation.
 * Preserve editor dependencies and propagate its single verified output to the save node.
 */
private suspend fun executeEditorGraph(
    request: CloudVideoRequest,
    encode: (String?) -> String?,
    generate: suspend (String?, String?) -> CloudVideoExecutionResult,
): CloudVideoExecutionResult {
    val nodes = request.workflow
    val sampler = nodes.singleOrNull { it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId }
    val save = nodes.singleOrNull { it.typeId == VideoNodeTypeId.SAVE_ASSET.typeId }
    if (sampler?.target != VideoExecutionTarget.CLOUD_API || save == null ||
        nodes.distinctBy { it.id }.size != nodes.size) {
        return CloudVideoExecutionResult.Failed("INVALID_GRAPH", "Invalid cloud workflow")
    }
    var result: CloudVideoExecutionResult? = null
    val report = VideoHybridDagExecutor().execute(nodes, handler = { node, inputs ->
        val output = VideoHybridDagExecutor.NodeOutput(node.id, "")
        when (requireNotNull(VideoNodeTypeId.fromTypeId(node.typeId))) {
            VideoNodeTypeId.INPUT_IMAGE -> {
                val image = requireNotNull(encode(request.firstFrameUri)?.takeIf { it.isNotBlank() })
                output.copy(metadata = mapOf("image" to image))
            }
            VideoNodeTypeId.INPUT_TEXT, VideoNodeTypeId.WAN22_TI2V_5B_MODEL -> output
            VideoNodeTypeId.WAN_CONDITIONING -> {
                val payload = inputs.values.mapNotNull { it.metadata["image"] }.singleOrNull()
                require((payload != null) == (request.mode == CloudVideoMode.IMAGE_TO_VIDEO))
                output.copy(metadata = payload?.let { mapOf("image" to it) }.orEmpty())
            }
            VideoNodeTypeId.WAN_SAMPLER -> {
                val payload = inputs.values.mapNotNull { it.metadata["image"] }.singleOrNull()
                val response = generate(payload, null)
                result = response
                check(response is CloudVideoExecutionResult.Succeeded)
                output.copy(artifactPath = response.localVideoPath)
            }
            VideoNodeTypeId.WAN_DECODE, VideoNodeTypeId.ENCODE_MP4, VideoNodeTypeId.SAVE_ASSET ->
                output.copy(artifactPath = inputs.values.mapNotNull { it.artifactPath }.single())
        }
    })
    val outcome = result
    if (outcome != null && outcome !is CloudVideoExecutionResult.Succeeded) return outcome
    if (outcome is CloudVideoExecutionResult.Succeeded &&
        report.outputs[save.id]?.artifactPath == outcome.localVideoPath) return outcome
    return CloudVideoExecutionResult.Failed("CLOUD_PIPELINE", "Unable to complete workflow")
}
