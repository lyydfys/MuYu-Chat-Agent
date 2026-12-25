package com.muyuchat.feature.video.workspace

import com.muyuchat.core.video.contract.VideoDagNodeSpec
import com.muyuchat.core.video.contract.VideoDagPlanResult
import com.muyuchat.core.video.contract.VideoDagPlanner
import com.muyuchat.core.video.contract.VideoExecutionTarget
import com.muyuchat.core.video.contract.VideoNodeTypeId
import com.muyuchat.core.video.contract.VideoWorkflowDocument

internal enum class AdvancedVideoRoute { LOCAL, CLOUD, UNSUPPORTED }

/** Only explicit sampler consent may upload inputs. Provider APIs do not exchange Wan latents. */
internal fun resolveVideoRoute(
    document: VideoWorkflowDocument,
    overrides: Map<String, VideoExecutionTarget>,
): AdvancedVideoRoute {
    if (overrides.values.all { it == VideoExecutionTarget.AUTO || it == VideoExecutionTarget.LOCAL_NATIVE }) {
        return AdvancedVideoRoute.LOCAL
    }
    return if (cloudTopology(document, overrides) != null) AdvancedVideoRoute.CLOUD else AdvancedVideoRoute.UNSUPPORTED
}

/** Validate port wiring, not just acyclicity. Never infer upload permission from an imported file. */
internal fun cloudTopology(
    document: VideoWorkflowDocument,
    overrides: Map<String, VideoExecutionTarget>,
): List<VideoDagNodeSpec>? {
    val ids = document.nodes.associate { it.nodeId to it.typeId }
    if (ids.size != document.nodes.size || ids.values.toSet().size != ids.size) return null
    val sampler = document.nodes.singleOrNull { it.typeId == VideoNodeTypeId.WAN_SAMPLER.typeId } ?: return null
    if (overrides[sampler.nodeId] != VideoExecutionTarget.CLOUD_API) return null
    val template = if (VideoNodeTypeId.INPUT_IMAGE.typeId in ids.values) {
        VideoWorkflowTemplates.imageToVideoTemplate()
    } else VideoWorkflowTemplates.textToVideoTemplate()
    fun signature(graph: VideoWorkflowDocument): List<List<String?>> {
        val types = graph.nodes.associate { it.nodeId to it.typeId }
        return graph.edges.map { listOf(types[it.fromNodeId], it.fromPort, types[it.toNodeId], it.toPort) }
    }
    val edges = signature(document)
    if (ids.values.toSet() != template.nodes.map { it.typeId }.toSet() ||
        edges.size != template.edges.size || edges.toSet() != signature(template).toSet()) return null
    val nodes = VideoDagPlanner.fromWorkflowDocument(document, overrides)
    if (VideoDagPlanner.planWaves(nodes) !is VideoDagPlanResult.Planned) return null
    val bundled = setOf(VideoNodeTypeId.WAN_CONDITIONING, VideoNodeTypeId.WAN_SAMPLER,
        VideoNodeTypeId.WAN_DECODE, VideoNodeTypeId.ENCODE_MP4)
    val compatible = nodes.all { node ->
        val type = VideoNodeTypeId.fromTypeId(node.typeId) ?: return@all false
        val expected = if (type in bundled) VideoExecutionTarget.CLOUD_API else VideoExecutionTarget.LOCAL_NATIVE
        node.target == VideoExecutionTarget.AUTO || node.target == expected
    }
    if (!compatible) return null
    return nodes.map { node ->
        val cloud = VideoNodeTypeId.fromTypeId(node.typeId) in bundled
        node.copy(
            target = if (cloud) VideoExecutionTarget.CLOUD_API else VideoExecutionTarget.LOCAL_NATIVE,
            params = emptyMap(),
        )
    }
}
