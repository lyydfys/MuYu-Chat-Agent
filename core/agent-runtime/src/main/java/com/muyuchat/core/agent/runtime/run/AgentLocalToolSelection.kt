package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry

/**
 * Presentation-only trigger token referenced by Tier-2 compact stubs so models can request a
 * stub's full schema on the next step. Parsing this key is purely presentational and never grants
 * tool authorization or modifies the run's frozen catalog.
 */
const val EXPAND_TOOLS_TOOL_KEY: String = "agent.expand_tools"

/** Input bundle passed to an injectable [AgentToolSelector] or [AgentToolDiscloser] per step. */
data class AgentToolSelectionRequest(
    val binding: AgentModelBinding,
    val goal: String,
    val entries: List<AgentTranscriptEntry>,
    val catalog: List<AgentToolDescriptor>,
    val protocolErrorOccurred: Boolean = false,
    val toolErrorOccurred: Boolean = false,
    val interjectionClaimed: Boolean = false,
    val repeatedFailureTools: Set<String> = emptySet(),
    val requestedExpandTools: Set<String> = emptySet(),
    val forceExpandAll: Boolean = false,
    val currentSubGoal: String = "",
    val surfacePreference: String? = null
)

/**
 * Three-tier presentation-only tool disclosure bundle for one step: Tier-1 full schemas plus a
 * Tier-2 compact stub section for every remaining authorized tool so 100% of the frozen catalog
 * stays discoverable, alongside honest token-count provenance.
 */
data class AgentToolDisclosure(
    val expandedDescriptors: List<AgentToolDescriptor>,
    val compactStubSection: String = "",
    val stubToolKeys: Set<String> = emptySet(),
    val forceExpandedAll: Boolean = false,
    val metricsSummary: String = "",
    val expandedTokens: Int = 0,
    val stubTokens: Int = 0,
    val fullCatalogTokens: Int = 0,
    val tokenSourceLabel: String = "ESTIMATED_UTF8_HEURISTIC"
)

/**
 * Pure presentation-only tool selector seam. The frozen run catalog and broker stay authoritative
 * regardless of which subset is surfaced to the model for a step.
 */
fun interface AgentToolSelector {
    fun select(request: AgentToolSelectionRequest): List<AgentToolDescriptor>
}

/**
 * Pure presentation-only 3-tier tool discloser seam returning Tier-1 full schemas together with
 * Tier-2 compact stubs for every remaining authorized tool.
 */
fun interface AgentToolDiscloser {
    fun disclose(request: AgentToolSelectionRequest): AgentToolDisclosure
}

/** Presentation only. The frozen catalog and broker remain authoritative throughout a run. */
internal fun selectAgentTools(
    binding: AgentModelBinding,
    goal: String,
    entries: List<AgentTranscriptEntry>,
    catalog: List<AgentToolDescriptor>
): List<AgentToolDescriptor> {
    if (binding.providerId != "local" || catalog.size <= 8) return catalog
    // On repair expose the full catalog again, so omitted tools remain reachable.
    if (entries.lastOrNull() is AgentTranscriptEntry.ProtocolError) return catalog
    val query = goal.lowercase()
    val recent = entries.filterIsInstance<AgentTranscriptEntry.ToolResult>().takeLast(2).map { it.toolKey }
    val families = listOf(
        "workspace" to listOf("文件", "目录", "读取", "写入", "保存", "file", "folder", "read", "write"),
        "device" to listOf("屏幕", "手机", "点击", "打开", "应用", "截图", "screen", "tap", "app"),
        "terminal" to listOf("命令", "终端", "脚本", "shell", "command", "terminal"),
        "web" to listOf("网页", "搜索", "查找", "search", "http", "网站"),
        "http" to listOf("请求", "网址", "http", "下载"),
        "memory" to listOf("记忆", "记住", "回忆", "memory", "remember")
    ).filter { (_, words) -> words.any(query::contains) }.map { it.first }
    fun score(key: String): Int = when {
        query.contains(key.lowercase()) -> 100
        key in recent -> 80
        key.substringBefore('.') in families -> 60
        key.startsWith("workspace.") -> 20
        else -> 0
    }
    val ranked = catalog.sortedByDescending { score(it.toolKey) }
    if (score(ranked.first().toolKey) == 0 || (families.isEmpty() && recent.isEmpty() &&
            score(ranked.first().toolKey) < 100)) return catalog
    return ranked.take(maxOf(8, ranked.count { score(it.toolKey) >= 60 }))
}
