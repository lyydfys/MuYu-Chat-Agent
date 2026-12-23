package com.muyuchat.mca.agent.inference

import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.engine.LocalChatRuntime
import com.muyuchat.core.engine.liteRtVisionInputAvailable
import com.muyuchat.mca.CloudModelRecord
import org.json.JSONObject

/**
 * Per-run vision admission helpers for Agent screen tools (`device.screen` / budget sizing).
 *
 * Keeps the decision aligned with the **active run's frozen [AgentModelBinding]** rather than
 * checking only the global cloud setting: a local multimodal model can receive screenshots when
 * its loaded backend reports vision readiness, while a local text-only run never receives inline
 * base64 data even if a cloud profile elsewhere has `supportsVision = true`.
 */
internal object AgentRunVisionSupport {

    fun modelAcceptsImages(
        binding: AgentModelBinding?,
        cloudRecordSupportsVision: (recordId: String?) -> Boolean,
        localEngineVisionReady: () -> Boolean
    ): Boolean {
        if (binding == null) {
            return cloudRecordSupportsVision(null)
        }
        return when (agentModelRouteFor(binding)) {
            AgentModelRoute.CLOUD -> cloudRecordSupportsVision(cloudModelRecordId(binding.providerId))
            AgentModelRoute.LOCAL -> localEngineVisionReady()
        }
    }

    fun recordSupportsVision(
        records: List<CloudModelRecord>,
        fallbackStoreSupportsVision: Boolean,
        recordId: String?
    ): Boolean {
        if (recordId != null) {
            return records.firstOrNull { it.id == recordId }?.supportsVision == true
        }
        return fallbackStoreSupportsVision
    }

    fun isLocalEngineStatsVisionReady(
        runtime: LocalChatRuntime?,
        loaded: Boolean,
        nativeStatsJson: String
    ): Boolean {
        if (!loaded || runtime == null) return false
        val stats = runCatching { JSONObject(nativeStatsJson) }.getOrNull() ?: return false
        if (!stats.optBoolean("loaded", false)) return false
        return if (runtime == LocalChatRuntime.LITERT_LM) {
            liteRtVisionInputAvailable(nativeStatsJson)
        } else {
            stats.optBoolean("visionReady", false)
        }
    }
}
