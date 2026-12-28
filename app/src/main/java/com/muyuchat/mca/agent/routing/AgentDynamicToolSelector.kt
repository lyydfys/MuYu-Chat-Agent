package com.muyuchat.mca.agent.routing

import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import java.util.Locale

/**
 * Logical tool families used for capability-adaptive relevance ranking and lazy schema disclosure.
 * Complements `AgentLocalToolSelection.kt` and [AgentTaskRouter] without blocking any tool by
 * chipset, model name, or parameter size.
 */
enum class AgentToolGroup(val label: String) {
    CORE_DEVICE("core_device"), SCREEN_GUI("screen_gui"), VIRTUAL_SCREEN("virtual_screen"),
    WORKSPACE_FILES("workspace_files"), WEB_BROWSER("web_browser"),
    MEMORY_KNOWLEDGE("memory_knowledge"), UTILITY_WORKFLOW("utility_workflow")
}

/** Provenance tag ensuring estimated token counts are never conflated with real tokenizer counts. */
enum class TokenCountSource { REAL_TOKENIZER, ESTIMATED_UTF8_HEURISTIC }

data class TokenCount(val tokens: Int, val source: TokenCountSource)

/** Zero-PII telemetry record summarizing dynamic tool disclosure and token provenance. */
data class DynamicToolSelectionMetrics(
    val fullCatalogTools: Int, val expandedCount: Int, val stubCount: Int,
    val expandedTokens: Int, val stubTokens: Int, val fullCatalogTokens: Int,
    val tokenSource: TokenCountSource
) {
    val disclosedTokens: Int get() = expandedTokens + stubTokens
    val savedTokens: Int get() = (fullCatalogTokens - disclosedTokens).coerceAtLeast(0)
}

data class ToolSelectionRequest(
    val goal: String, val currentSubGoal: String = "",
    val routeTier: RouteTier = RouteTier.L3_GENERAL_PLAN, val surfacePreference: String? = null,
    val availableDescriptors: List<AgentToolDescriptor>,
    val recentlyUsedTools: List<String> = emptyList(),
    val requestedExpandedTools: Set<String> = emptySet(),
    val maxExpandedTools: Int = AgentDynamicToolSelector.DEFAULT_MAX_EXPANDED_TOOLS,
    val forceExpandAll: Boolean = false, val tokenizer: ((String) -> Int)? = null
)

data class ToolDisclosureEntry(
    val descriptor: AgentToolDescriptor, val group: AgentToolGroup,
    val expanded: Boolean, val relevanceScore: Int, val renderedText: String
)

data class DynamicToolSelectionResult(
    val expandedDescriptors: List<AgentToolDescriptor>, val stubDescriptors: List<AgentToolDescriptor>,
    val expandedEntries: List<ToolDisclosureEntry>, val stubEntries: List<ToolDisclosureEntry>,
    val groupCounts: Map<AgentToolGroup, Int>, val expandedTokens: TokenCount,
    val stubTokens: TokenCount, val fullCatalogTokens: TokenCount
) {
    /** Guarantees 100% reachability: every unique descriptor is present as full schema or stub. */
    val totalReachableTools: Int get() = expandedDescriptors.size + stubDescriptors.size

    /** Concise zero-PII metrics snapshot for logging and telemetry. */
    val metrics: DynamicToolSelectionMetrics
        get() = DynamicToolSelectionMetrics(
            fullCatalogTools = totalReachableTools,
            expandedCount = expandedDescriptors.size,
            stubCount = stubDescriptors.size,
            expandedTokens = expandedTokens.tokens,
            stubTokens = stubTokens.tokens,
            fullCatalogTokens = fullCatalogTokens.tokens,
            tokenSource = if (
                fullCatalogTokens.source == TokenCountSource.REAL_TOKENIZER &&
                (expandedEntries.isEmpty() || expandedTokens.source == TokenCountSource.REAL_TOKENIZER) &&
                (stubEntries.isEmpty() || stubTokens.source == TokenCountSource.REAL_TOKENIZER)
            ) {
                TokenCountSource.REAL_TOKENIZER
            } else {
                TokenCountSource.ESTIMATED_UTF8_HEURISTIC
            }
        )
}

data class StablePromptSections(
    val staticPrefix: String, val toolSection: String, val dynamicSuffix: String,
    val combinedPrompt: String, val stablePrefixTokens: TokenCount, val dynamicSuffixTokens: TokenCount
)

/**
 * Capability-adaptive dynamic tool selector, lazy schema discloser, and KV-prefix-friendly prompt
 * builder for local models — with zero model-name, parameter-size, or chipset gates.
 * Every tool remains 100% reachable as either a full JSON schema or a compact expandable stub.
 */
object AgentDynamicToolSelector {

    const val DEFAULT_MAX_EXPANDED_TOOLS: Int = 6
    private const val SURFACE_VIRTUAL = "virtual_screen"
    private const val SURFACE_MAIN = "main_screen"

    private data class ScoredDescriptor(
        val descriptor: AgentToolDescriptor, val group: AgentToolGroup,
        val score: Int, val hasSignal: Boolean
    )

    private val GROUP_KEYWORDS: Map<AgentToolGroup, List<String>> = mapOf(
        AgentToolGroup.CORE_DEVICE to listOf(
            "电量", "电池", "充电", "型号", "版本", "存储", "网络", "状态", "设备信息", "通知", "剪贴板",
            "battery", "charging", "model", "version", "storage", "network", "device info", "status", "clipboard", "notify"
        ),
        AgentToolGroup.SCREEN_GUI to listOf(
            "屏幕", "点击", "点开", "滑动", "滚动", "勾选", "截图", "设置页", "返回", "主屏", "打开", "启动",
            "screen", "tap", "click", "scroll", "swipe", "screenshot", "toggle", "open", "launch", "main screen"
        ),
        AgentToolGroup.VIRTUAL_SCREEN to listOf(
            "后台屏幕", "虚拟屏", "副屏", "后台操作", "后台打开", "分屏",
            "virtual screen", "virtual_screen", "background screen", "headless screen"
        ),
        AgentToolGroup.WORKSPACE_FILES to listOf(
            "文件", "目录", "文件夹", "读取", "写入", "保存", "编辑", "搜索文件", "文档", "路径", "日志",
            "file", "folder", "dir", "read", "write", "save", "edit", "workspace", "path", "document"
        ),
        AgentToolGroup.WEB_BROWSER to listOf(
            "网页", "网站", "搜索", "链接", "下载", "浏览", "http", "https", "url", "web", "browser", "fetch"
        ),
        AgentToolGroup.MEMORY_KNOWLEDGE to listOf(
            "记忆", "记住", "回忆", "知识", "笔记", "偏好", "之前说", "上次",
            "memory", "remember", "recall", "knowledge", "note", "preference"
        ),
        AgentToolGroup.UTILITY_WORKFLOW to listOf(
            "命令", "终端", "脚本", "计算", "定时", "工作流", "提醒", "工具", "产物",
            "command", "terminal", "shell", "script", "workflow", "calc", "timer", "mcp", "artifact"
        )
    )

    private val TOOL_INTENT_KEYWORDS: Map<String, List<String>> = mapOf(
        "device.status" to listOf("电量", "电池", "充电", "存储", "剩余空间", "网络", "battery", "charging", "storage", "network", "status"),
        "device.info" to listOf("型号", "系统版本", "安卓版本", "设备信息", "abi", "model", "android version", "sdk", "manufacturer"),
        "device.clipboard_write" to listOf("剪贴板", "复制", "clipboard", "copy"),
        "device.notify" to listOf("通知", "提醒", "notify", "notification"),
        "device.open_notification_settings" to listOf("通知设置", "notification settings"),
        "device.open_url" to listOf("打开链接", "打开网页", "open url", "http://", "https://"),
        "workspace.list" to listOf("列出", "有哪些文件", "目录", "list files", "show files"),
        "workspace.read_text" to listOf("读取", "读文件", "read file", "read text"),
        "workspace.write_text" to listOf("写入", "保存文件", "write file", "save file"),
        "workspace.edit_text" to listOf("编辑", "修改", "替换", "edit", "modify", "replace", "patch"),
        "workspace.search_text" to listOf("搜索文本", "查找文本", "search text", "grep", "find in files"),
        "artifact.write_text" to listOf("产物", "导出", "artifact", "export"),
        "terminal.exec" to listOf("终端", "命令", "shell", "terminal", "exec")
    )

    private val CANONICAL_ORDER: Comparator<AgentToolDescriptor> =
        compareBy<AgentToolDescriptor> { groupOf(it).ordinal }.thenBy { it.toolKey }

    private val EXPAND_RANK_ORDER: Comparator<ScoredDescriptor> =
        compareByDescending<ScoredDescriptor> { it.score }
            .thenBy { it.descriptor.sideEffect.ordinal }
            .thenBy { it.group.ordinal }
            .thenBy { it.descriptor.toolKey }

    fun groupOf(descriptor: AgentToolDescriptor): AgentToolGroup = groupOf(descriptor.toolKey)

    fun groupOf(toolKey: String): AgentToolGroup {
        val key = toolKey.lowercase(Locale.ROOT)
        return when {
            key.startsWith("device.virtual_screen") || key.startsWith("virtual_screen.") ->
                AgentToolGroup.VIRTUAL_SCREEN
            key.startsWith("device.screen") || key.startsWith("screen.") || key.startsWith("gui.") ->
                AgentToolGroup.SCREEN_GUI
            key.startsWith("device.") -> AgentToolGroup.CORE_DEVICE
            key.startsWith("workspace.") || key.startsWith("file.") || key.startsWith("files.") ->
                AgentToolGroup.WORKSPACE_FILES
            key.startsWith("web.") || key.startsWith("http.") || key.startsWith("browser.") ->
                AgentToolGroup.WEB_BROWSER
            key.startsWith("memory.") || key.startsWith("knowledge.") ->
                AgentToolGroup.MEMORY_KNOWLEDGE
            else -> AgentToolGroup.UTILITY_WORKFLOW
        }
    }

    /**
     * Pure step-level entry point suitable for `AgentPromptedLoopCoordinator`'s injectable
     * tool-selector seam. Never applies model-name, parameter-size, or chipset gates.
     */
    fun selectForStep(
        goal: String, currentSubGoal: String = "", routeTier: RouteTier? = null,
        surfacePreference: String? = null, catalog: List<AgentToolDescriptor>,
        recentlyUsedTools: List<String> = emptyList(), hadProtocolError: Boolean = false,
        modelSupportsFullExpansion: Boolean = true, protocolErrorHint: String? = null,
        maxExpandedTools: Int = DEFAULT_MAX_EXPANDED_TOOLS, tokenizer: ((String) -> Int)? = null
    ): DynamicToolSelectionResult {
        val catalogKeys = HashSet<String>(catalog.size * 2 + 1)
        for (descriptor in catalog) catalogKeys.add(descriptor.toolKey)
        val effectiveTier = routeTier ?: AgentTaskRouter.route(
            AgentRouteInput(goal = goal, explicitSurface = surfacePreference, availableToolKeys = catalogKeys)
        ).tier
        val requested = parseRequestedTools(protocolErrorHint, catalogKeys)
        return select(
            ToolSelectionRequest(
                goal = goal, currentSubGoal = currentSubGoal, routeTier = effectiveTier,
                surfacePreference = surfacePreference, availableDescriptors = catalog,
                recentlyUsedTools = recentlyUsedTools, requestedExpandedTools = requested,
                maxExpandedTools = maxExpandedTools,
                forceExpandAll = hadProtocolError && modelSupportsFullExpansion, tokenizer = tokenizer
            )
        )
    }

    /**
     * Trigger-aware 3-tier step selector handling Tier-3 dynamic expansion for explicit stub
     * requests, tool/protocol errors, repeated failures, and mid-run interjections while keeping
     * 100% of the authorized catalog reachable and ignoring any unknown tool key.
     */
    fun selectForStepWithTriggers(
        goal: String, currentSubGoal: String = "", routeTier: RouteTier? = null,
        surfacePreference: String? = null, catalog: List<AgentToolDescriptor>,
        recentlyUsedTools: List<String> = emptyList(), protocolErrorOccurred: Boolean = false,
        protocolErrorHint: String? = null, toolErrorOccurred: Boolean = false,
        interjectionClaimed: Boolean = false, repeatedFailureTools: Set<String> = emptySet(),
        requestedExpandedTools: Set<String> = emptySet(), forceExpandAll: Boolean = false,
        maxExpandedTools: Int = DEFAULT_MAX_EXPANDED_TOOLS, tokenizer: ((String) -> Int)? = null
    ): DynamicToolSelectionResult {
        val catalogKeys = HashSet<String>(catalog.size * 2 + 1)
        for (descriptor in catalog) catalogKeys.add(descriptor.toolKey)
        val effectiveRequested = LinkedHashSet<String>()
        effectiveRequested += AgentDynamicToolStubs.canonicalizeToCatalog(requestedExpandedTools, catalogKeys)
        effectiveRequested += parseRequestedTools(protocolErrorHint, catalogKeys)
        val validRepeated = AgentDynamicToolStubs.canonicalizeToCatalog(repeatedFailureTools, catalogKeys)
        effectiveRequested += validRepeated
        val validRecent = recentlyUsedTools.filter { it in catalogKeys }
        if (toolErrorOccurred && validRecent.isNotEmpty()) effectiveRequested += validRecent.takeLast(2)

        var effectiveTier = routeTier ?: AgentTaskRouter.route(
            AgentRouteInput(goal = goal, explicitSurface = surfacePreference, availableToolKeys = catalogKeys)
        ).tier
        if (interjectionClaimed && currentSubGoal.isNotBlank()) {
            val subGoalTier = routeTier ?: AgentTaskRouter.route(
                AgentRouteInput(goal = currentSubGoal, explicitSurface = surfacePreference, availableToolKeys = catalogKeys)
            ).tier
            if (effectiveTier == RouteTier.L0_DETERMINISTIC && subGoalTier != RouteTier.L0_DETERMINISTIC) {
                effectiveTier = subGoalTier
            }
            val subQuery = AgentDynamicToolStubs.normalize(currentSubGoal)
            val subTokens = AgentDynamicToolStubs.tokenizeForOverlap(subQuery)
            val surface = surfacePreference?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            catalog.asSequence()
                .distinctBy { it.toolKey }
                .mapNotNull { descriptor ->
                    val group = groupOf(descriptor)
                    val (score, hasSignal) = baseScoreDescriptor(
                        descriptor, group, subQuery, subTokens, surface, emptyMap(), emptySet()
                    )
                    if (hasSignal) ScoredDescriptor(descriptor, group, score, true) else null
                }
                .sortedWith(EXPAND_RANK_ORDER)
                .take(maxExpandedTools.coerceAtLeast(1))
                .forEach { effectiveRequested += it.descriptor.toolKey }
        }

        val expandAll = forceExpandAll || protocolErrorOccurred || validRepeated.size >= 2
        return select(
            ToolSelectionRequest(
                goal = goal, currentSubGoal = currentSubGoal, routeTier = effectiveTier,
                surfacePreference = surfacePreference, availableDescriptors = catalog,
                recentlyUsedTools = validRecent, requestedExpandedTools = effectiveRequested,
                maxExpandedTools = maxExpandedTools, forceExpandAll = expandAll, tokenizer = tokenizer
            )
        )
    }

    /**
     * Zero-regex parser extracting valid catalog tool keys mentioned in a `ProtocolError` hint
     * or assistant expansion message. Returns keys in canonical sorted order.
     */
    fun parseRequestedTools(hintText: String?, catalogToolKeys: Set<String>): Set<String> =
        AgentDynamicToolStubs.parseRequestedTools(hintText, catalogToolKeys)

    /** Selects expanded schemas + compact stubs while keeping 100% of catalog reachable. */
    fun select(request: ToolSelectionRequest): DynamicToolSelectionResult {
        val uniqueCatalog = LinkedHashMap<String, AgentToolDescriptor>(request.availableDescriptors.size)
        for (descriptor in request.availableDescriptors) uniqueCatalog.putIfAbsent(descriptor.toolKey, descriptor)
        val catalog = uniqueCatalog.values.sortedWith(CANONICAL_ORDER)
        if (catalog.isEmpty()) {
            val emptyCount = measureTokens("", request.tokenizer)
            return DynamicToolSelectionResult(
                emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(),
                emptyCount, emptyCount, emptyCount
            )
        }

        val groupCounts = LinkedHashMap<AgentToolGroup, Int>()
        for (desc in catalog) {
            val group = groupOf(desc)
            groupCounts[group] = (groupCounts[group] ?: 0) + 1
        }
        val queryText = AgentDynamicToolStubs.normalize("${request.goal}\n${request.currentSubGoal}")
        val queryTokens = AgentDynamicToolStubs.tokenizeForOverlap(queryText)
        val recentRank = AgentDynamicToolStubs.buildRecencyMap(request.recentlyUsedTools)
        val surface = request.surfacePreference?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

        val baseScored = catalog.map { descriptor ->
            val group = groupOf(descriptor)
            val (baseScore, hasSignal) = baseScoreDescriptor(
                descriptor, group, queryText, queryTokens, surface, recentRank, request.requestedExpandedTools
            )
            ScoredDescriptor(descriptor, group, baseScore, hasSignal)
        }
        val matchedGroups = HashSet<AgentToolGroup>()
        for (item in baseScored) if (item.hasSignal) matchedGroups.add(item.group)
        val scored = baseScored.map { item ->
            val routeBonus = routeTierBonus(item.group, request.routeTier, surface, matchedGroups)
            val guiTierSignal = request.routeTier == RouteTier.L2_BOUNDED_GUI && (
                (item.group == AgentToolGroup.VIRTUAL_SCREEN && surface != SURFACE_MAIN) ||
                    (item.group == AgentToolGroup.SCREEN_GUI && surface != SURFACE_VIRTUAL)
                )
            item.copy(score = item.score + routeBonus, hasSignal = item.hasSignal || guiTierSignal)
        }

        val budget = request.maxExpandedTools.coerceAtLeast(0)
        val expandedKeys = HashSet<String>(minOf(catalog.size, budget + request.requestedExpandedTools.size))
        if (request.forceExpandAll) {
            catalog.forEach { expandedKeys.add(it.toolKey) }
        } else {
            for (item in scored) {
                if (item.descriptor.toolKey in request.requestedExpandedTools) expandedKeys.add(item.descriptor.toolKey)
            }
            val remaining = (budget - expandedKeys.size).coerceAtLeast(0)
            if (remaining > 0 && request.routeTier != RouteTier.L0_DETERMINISTIC) {
                val signaledPool = scored.filter { it.descriptor.toolKey !in expandedKeys && it.hasSignal }
                val candidatePool = when {
                    signaledPool.isNotEmpty() -> signaledPool
                    request.routeTier == RouteTier.L1_SINGLE_TOOL -> emptyList()
                    else -> scored.filter { it.descriptor.toolKey !in expandedKeys }
                }
                if (candidatePool.isNotEmpty()) addWithGroupDiversity(candidatePool, remaining, expandedKeys)
                val stillRemaining = (budget - expandedKeys.size).coerceAtLeast(0)
                if (stillRemaining > 0 && request.routeTier == RouteTier.L2_BOUNDED_GUI) {
                    scored.asSequence()
                        .filter { it.descriptor.toolKey !in expandedKeys }
                        .sortedWith(EXPAND_RANK_ORDER)
                        .take(stillRemaining)
                        .forEach { expandedKeys.add(it.descriptor.toolKey) }
                }
            }
        }

        // Canonical output order keeps KV prefix stable whenever the selected set is unchanged.
        val expandedEntries = ArrayList<ToolDisclosureEntry>(expandedKeys.size)
        val stubEntries = ArrayList<ToolDisclosureEntry>((catalog.size - expandedKeys.size).coerceAtLeast(0))
        for (item in scored) {
            val isExpanded = item.descriptor.toolKey in expandedKeys
            val text = if (isExpanded) {
                AgentDynamicToolStubs.formatFullSchema(item.descriptor, item.group)
            } else {
                formatCompactStub(item.descriptor, item.group)
            }
            val entry = ToolDisclosureEntry(item.descriptor, item.group, isExpanded, item.score, text)
            if (isExpanded) expandedEntries += entry else stubEntries += entry
        }
        return DynamicToolSelectionResult(
            expandedDescriptors = expandedEntries.map { it.descriptor },
            stubDescriptors = stubEntries.map { it.descriptor },
            expandedEntries = expandedEntries,
            stubEntries = stubEntries,
            groupCounts = groupCounts,
            expandedTokens = measureTokens(expandedEntries.joinToString("\n") { it.renderedText }, request.tokenizer),
            stubTokens = measureTokens(AgentDynamicToolStubs.renderStubEntries(stubEntries), request.tokenizer),
            fullCatalogTokens = measureTokens(
                scored.joinToString("\n") { AgentDynamicToolStubs.formatFullSchema(it.descriptor, it.group) },
                request.tokenizer
            )
        )
    }

    /**
     * Renders Tier-2 compact stubs in canonical group+key order with a deterministic expansion
     * note so unselected authorized tools stay discoverable without bloating the prompt.
     */
    fun renderCompactStubSection(result: DynamicToolSelectionResult): String =
        AgentDynamicToolStubs.renderStubEntries(result.stubEntries)

    /**
     * Renders the full tool manifest (Tier-1 schemas followed by Tier-2 compact stubs) in
     * canonical group+key order so identical selections emit byte-identical prompt prefixes.
     */
    fun renderStableToolManifest(result: DynamicToolSelectionResult): String =
        AgentDynamicToolStubs.renderStableToolManifest(result)

    /**
     * Collapses consecutive identical observations with a repeat count tag while retaining the
     * latest unique runs (up to [maxKeepUnique]).
     */
    fun compactDuplicateObservations(observations: List<String>, maxKeepUnique: Int = 6): List<String> =
        AgentDynamicToolStubs.compactDuplicateObservations(observations, maxKeepUnique)

    /**
     * Replaces exact duplicate older `(toolKey, summary)` payloads with a compact reference to
     * the latest occurrence while preserving every tool key and the latest evidence intact.
     */
    fun deduplicateToolResultSummaries(entries: List<Pair<String, String>>): List<Pair<String, String>> =
        AgentDynamicToolStubs.deduplicateToolResultSummaries(entries)

    /**
     * Builds deterministic prompt sections separating immutable static rules and canonically
     * ordered tool declarations from per-turn dynamic state so KV prefix caches remain reusable.
     */
    fun buildStablePromptPrefix(
        staticRules: String, selection: DynamicToolSelectionResult,
        dynamicTurnState: String, tokenizer: ((String) -> Int)? = null
    ): StablePromptSections =
        AgentDynamicToolStubs.buildStablePromptPrefix(staticRules, selection, dynamicTurnState, tokenizer)

    /** Measures tokens via a real tokenizer only when it succeeds and returns >0; else estimates. */
    fun measureTokens(text: String, tokenizer: ((String) -> Int)? = null): TokenCount =
        AgentDynamicToolStubs.measureTokens(text, tokenizer)

    /** Formats a compact single-line signature for an unselected tool so it stays discoverable. */
    fun formatCompactStub(descriptor: AgentToolDescriptor, group: AgentToolGroup = groupOf(descriptor)): String =
        AgentDynamicToolStubs.formatCompactStub(descriptor, group)

    /** Picks top-1 tool per distinct matched group first, then fills remaining slots by score. */
    private fun addWithGroupDiversity(
        pool: List<ScoredDescriptor>, remaining: Int, expandedKeys: MutableSet<String>
    ) {
        val sorted = pool.sortedWith(EXPAND_RANK_ORDER)
        val chosenGroups = HashSet<AgentToolGroup>()
        var left = remaining
        for (item in sorted) {
            if (left <= 0) return
            if (chosenGroups.add(item.group) && expandedKeys.add(item.descriptor.toolKey)) left--
        }
        for (item in sorted) {
            if (left <= 0) return
            if (expandedKeys.add(item.descriptor.toolKey)) left--
        }
    }

    private fun baseScoreDescriptor(
        descriptor: AgentToolDescriptor, group: AgentToolGroup, queryText: String,
        queryTokens: Set<String>, surface: String?, recentRank: Map<String, Int>,
        requestedExpanded: Set<String>
    ): Pair<Int, Boolean> {
        var s = 0
        var hasSignal = false
        val keyLower = descriptor.toolKey.lowercase(Locale.ROOT)
        if (descriptor.toolKey in requestedExpanded) { s += 1000; hasSignal = true }
        if (queryText.indexOf(keyLower) >= 0) { s += 200; hasSignal = true }
        recentRank[descriptor.toolKey]?.let { s += 120 + it; hasSignal = true }
        if (surface == SURFACE_VIRTUAL && group == AgentToolGroup.VIRTUAL_SCREEN) { s += 90; hasSignal = true }
        if (surface == SURFACE_MAIN && group == AgentToolGroup.SCREEN_GUI) { s += 90; hasSignal = true }
        var hits = 0
        for (kw in GROUP_KEYWORDS[group].orEmpty()) if (queryText.indexOf(kw) >= 0 && ++hits >= 3) break
        if (hits > 0) { s += hits * 35; hasSignal = true }
        var toolHits = 0
        for (kw in TOOL_INTENT_KEYWORDS[keyLower].orEmpty()) if (queryText.indexOf(kw) >= 0 && ++toolHits >= 2) break
        if (toolHits > 0) { s += toolHits * 40; hasSignal = true }
        if (queryTokens.isNotEmpty()) {
            val descText = AgentDynamicToolStubs.normalize("${descriptor.displayName} ${descriptor.description}")
            var overlap = 0
            for (tok in queryTokens) if (descText.indexOf(tok) >= 0 && ++overlap >= 4) break
            if (overlap > 0) { s += overlap * 10; hasSignal = true }
        }
        return (if (descriptor.sideEffect == AgentToolSideEffect.READ_ONLY) s + 2 else s) to hasSignal
    }

    private fun routeTierBonus(
        group: AgentToolGroup, routeTier: RouteTier, surface: String?, matchedGroups: Set<AgentToolGroup>
    ): Int = when (routeTier) {
        RouteTier.L1_SINGLE_TOOL -> if (matchedGroups.isNotEmpty() && group !in matchedGroups) 0 else when (group) {
            AgentToolGroup.CORE_DEVICE, AgentToolGroup.WORKSPACE_FILES -> 45
            AgentToolGroup.VIRTUAL_SCREEN -> if (surface == SURFACE_VIRTUAL) 70 else 0
            AgentToolGroup.SCREEN_GUI -> if (surface == SURFACE_MAIN || surface == null) 50 else 0
            else -> 0
        }
        RouteTier.L2_BOUNDED_GUI -> when (group) {
            AgentToolGroup.VIRTUAL_SCREEN -> if (surface == SURFACE_MAIN) 20 else 95
            AgentToolGroup.SCREEN_GUI -> if (surface == SURFACE_VIRTUAL) 25 else 85
            else -> 0
        }
        RouteTier.L0_DETERMINISTIC, RouteTier.L3_GENERAL_PLAN -> 0
    }
}
