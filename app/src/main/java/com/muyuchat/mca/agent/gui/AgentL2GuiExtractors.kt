package com.muyuchat.mca.agent.gui

import com.muyuchat.core.agent.contract.AgentEvidenceSourceKind
import com.muyuchat.core.agent.contract.AgentGoalEvidence
import com.muyuchat.core.agent.contract.AgentGoalSpec
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.mca.agent.tools.AgentScreenRegionAnalyzer
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenRegionKind
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Result of executing one [GuiActionKind.ExtractData] sub-goal. */
internal sealed interface GuiExtractOutcome {
    data class Done(val finalText: String, val evidence: List<String>) : GuiExtractOutcome
    data class Escalate(val reason: String) : GuiExtractOutcome
    data class Terminal(val result: GuiExecutionResult) : GuiExtractOutcome
}

internal data class GuiExtractCallResult(
    val outcome: GuiExtractOutcome,
    val llmCallsUsed: Int
)

/**
 * Data extraction and honest formatting helpers for [AgentL2GuiEngine].
 *
 * Extracted so both engine and extractors stay well under the 450 LOC cap.
 */
internal object AgentL2GuiExtractors {

    suspend fun run(
        kind: GuiActionKind.ExtractData,
        plan: GuiTaskPlan,
        initialObs: GuiObservationSnapshot?,
        latestToolDataJson: String,
        verifier: AgentSemanticPostconditionVerifier,
        optionalExtractFallback: (suspend (goal: String, rawScreenText: String) -> String?)?,
        baseStepIndex: Int,
        initialLlmCalls: Int,
        signatureOf: (GuiObservationSnapshot) -> String,
        scrollOnce: suspend (
            subGoalId: String,
            stepIndex: Int,
            current: GuiObservationSnapshot,
            targetHints: List<String>,
            regionHint: String?
        ) -> Result<GuiObservationSnapshot>,
        onTerminal: (GuiExecutionResult) -> GuiExtractOutcome.Terminal,
        onScrolled: (GuiObservationSnapshot) -> Unit,
        onStepDispatched: () -> Unit = {}
    ): GuiExtractCallResult {
        var llmCalls = initialLlmCalls
        var stepIdx = baseStepIndex
        return when (kind.kind) {
            GuiExtractionKind.BATTERY_LEVEL -> {
                val g = plan.goal.lowercase(Locale.ROOT)
                val asksBattery = listOf("battery", "power", "charge", "charging", "电量", "电池", "充电").any { g.contains(it) }
                if (!asksBattery) {
                    GuiExtractCallResult(GuiExtractOutcome.Escalate("wrong_extraction_kind:battery_level"), llmCalls)
                } else {
                    GuiExtractCallResult(GuiExtractOutcome.Done(formatBatteryStatus(latestToolDataJson), listOf("device.status")), llmCalls)
                }
            }

            GuiExtractionKind.STORAGE_SPACE -> {
                if (initialObs != null && initialObs.nodes.isNotEmpty()) {
                    val lines = verifier.extractStorageDetails(initialObs.nodes)
                    if (lines.isNotEmpty()) {
                        return GuiExtractCallResult(GuiExtractOutcome.Done("存储信息：\n" + lines.joinToString("\n"), lines), llmCalls)
                    }
                }
                GuiExtractCallResult(GuiExtractOutcome.Done(formatStorageStatus(latestToolDataJson), listOf("device.status")), llmCalls)
            }

            GuiExtractionKind.WORKSPACE_SUMMARY ->
                GuiExtractCallResult(GuiExtractOutcome.Done(formatWorkspaceSummary(latestToolDataJson), listOf("workspace.list")), llmCalls)

            GuiExtractionKind.TARGET_CONTENT -> {
                var current = initialObs ?: return GuiExtractCallResult(GuiExtractOutcome.Escalate("missing_screen"), llmCalls)
                val matched = LinkedHashSet<String>()
                matched += verifier.extractMatchingLines(current.nodes, kind.hints)
                var scrolls = 0
                while (matched.isEmpty() && scrolls < kind.maxScrolls && stepIdx < plan.maxSteps) {
                    scrolls += 1
                    onStepDispatched()
                    val out = scrollOnce("extract_target", stepIdx++, current, kind.hints, "main_content")
                    val next = out.getOrElse { err ->
                        if (err is NoScrollableSignalException) break
                        val terminal = (err as? TerminalSignalException)?.result
                            ?: GuiExecutionResult.EscalateToL3("scroll_failed", "", current.rawText.take(500))
                        return GuiExtractCallResult(onTerminal(terminal), llmCalls)
                    }
                    if (signatureOf(next) == signatureOf(current)) break
                    onScrolled(next)
                    current = next
                    matched += verifier.extractMatchingLines(current.nodes, kind.hints)
                }
                if (matched.isEmpty()) GuiExtractCallResult(GuiExtractOutcome.Escalate("target_content_not_found"), llmCalls)
                else GuiExtractCallResult(GuiExtractOutcome.Done(matched.joinToString("\n"), matched.toList()), llmCalls)
            }

            GuiExtractionKind.BATTERY_USAGE_RANKING -> {
                var current = initialObs ?: return GuiExtractCallResult(GuiExtractOutcome.Escalate("missing_battery_screen"), llmCalls)
                val requestedTopN = verifier.parseRequestedTopN(plan.goal, defaultWhenUnspecified = 3)
                val merged = LinkedHashMap<String, BatteryUsageEntry>()
                var restricted: String? = null
                fun absorb(obs: GuiObservationSnapshot) {
                    val parsed = verifier.extractBatteryUsageRanking(obs.nodes, obs.rawText)
                    if (restricted == null) restricted = parsed.restrictedNotice
                    verifier.mergeBatteryUsageFrame(merged, parsed.entries)
                }
                absorb(current)
                var scrolls = 0
                while (merged.size < requestedTopN && restricted == null && scrolls < kind.maxScrolls && stepIdx < plan.maxSteps) {
                    scrolls += 1
                    onStepDispatched()
                    val out = scrollOnce("extract_battery", stepIdx++, current, kind.hints, "main_content")
                    val next = out.getOrElse { err ->
                        if (err is NoScrollableSignalException) break
                        val terminal = (err as? TerminalSignalException)?.result
                            ?: GuiExecutionResult.EscalateToL3("scroll_failed", "", current.rawText.take(500))
                        return GuiExtractCallResult(onTerminal(terminal), llmCalls)
                    }
                    if (signatureOf(next) == signatureOf(current)) break
                    onScrolled(next)
                    current = next
                    absorb(current)
                }
                if (merged.isNotEmpty()) {
                    val ordered = verifier.sortBatteryEntries(merged.values)
                    val lines = ordered.take(requestedTopN).mapIndexed { i, e -> "${i + 1}. ${e.appName}：${e.metricText}" }
                    return GuiExtractCallResult(
                        GuiExtractOutcome.Done("当前可见应用耗电排行（实测界面读取）：\n" + lines.joinToString("\n"), lines),
                        llmCalls
                    )
                }
                val restrictionText = restricted
                if (restrictionText != null) {
                    return GuiExtractCallResult(
                        GuiExtractOutcome.Done("系统未提供可用的应用耗电排行数据（界面提示：$restrictionText）。", listOf(restrictionText)),
                        llmCalls
                    )
                }
                if (optionalExtractFallback != null && llmCalls < plan.maxLlmCalls && current.rawText.isNotBlank()) {
                    llmCalls += 1
                    val summary = optionalExtractFallback(plan.goal, current.rawText)
                    if (!summary.isNullOrBlank()) {
                        return GuiExtractCallResult(GuiExtractOutcome.Done(summary, listOf("llm_extract_fallback")), llmCalls)
                    }
                }
                GuiExtractCallResult(GuiExtractOutcome.Escalate("battery_ranking_unreadable"), llmCalls)
            }
        }
    }

    /**
     * Pure read-only post-navigation detail-pane extraction (zero clicks, toggles, or scrolls).
     *
     * Restricts extraction to the right/detail pane on two-pane layouts, rejects Settings home
     * summaries and header/chrome-only screens, preserves `false`/`0` node properties, and never
     * fabricates switch states from titles alone.
     */
    internal fun extractReadOnlyDetailEvidence(
        obs: GuiObservationSnapshot,
        spec: AgentGoalSpec,
        expectedPackage: String? = null,
        observedAtMillis: Long = 0L
    ): List<AgentGoalEvidence> {
        val visibleNodes = obs.nodes.filterNot { it.password || it.redacted }
        if (visibleNodes.isEmpty()) return emptyList()

        val analysis = AgentScreenRegionAnalyzer.analyze(
            nodes = visibleNodes,
            screenWidth = obs.widthPx,
            screenHeight = obs.heightPx
        )
        val detailNodes = if (analysis.isTwoPane) {
            visibleNodes.filter {
                AgentScreenRegionAnalyzer.paneKindForNode(it, analysis) == ScreenRegionKind.MAIN_CONTENT
            }
        } else {
            visibleNodes
        }
        if (detailNodes.isEmpty() || AgentGoalEvidenceVerifier.isSettingsHome(detailNodes)) return emptyList()
        val detailObs = obs.copy(nodes = detailNodes)
        val detailLines = buildReadOnlyDetailLines(detailNodes, analysis.screenHeight)

        // Delegate structured domain subjects directly so boolean switches (e.g. bluetooth.adapter)
        // never fabricate state from titles or unrelated labels.
        val domainEvidence = AgentGoalEvidenceVerifier.extractEvidence(
            spec = spec,
            obs = detailObs,
            extractedEvidence = detailLines.map { it.first },
            expectedPackage = expectedPackage,
            observedAtMillis = observedAtMillis
        )
        if (domainEvidence.isNotEmpty()) return domainEvidence

        if (spec.subject != "task.requested_fact" || detailLines.isEmpty()) {
            return emptyList()
        }
        val field = spec.requiredFields.firstOrNull() ?: return emptyList()
        val sourcePrefix = "d${obs.displayId}/w${obs.windowId}/g${obs.generation}"
        val firstNodeIdx = detailLines.first().second
        val combined = detailLines.take(8).joinToString(" | ") { it.first }.take(240)
        return listOf(
            AgentGoalEvidence(
                evidenceId = "ev-post-nav-detail",
                goalVersion = spec.goalVersion,
                subject = spec.subject,
                field = field,
                typedValue = combined,
                sourceKind = AgentEvidenceSourceKind.NODE_LIST,
                sourceRef = "$sourcePrefix/r$firstNodeIdx",
                observedAtMillis = observedAtMillis
            )
        )
    }

    private fun buildReadOnlyDetailLines(
        nodes: List<A11yNode>,
        screenHeight: Int
    ): List<Pair<String, Int>> {
        val nodesByIndex = nodes.associateBy { it.index }
        val seen = LinkedHashSet<String>()
        val out = ArrayList<Pair<String, Int>>(12)
        for (node in nodes) {
            if (node.password || node.redacted) continue
            if (AgentScreenTargetResolver.isHeaderOrTitleNode(node, nodesByIndex, screenHeight)) continue
            val label = node.text.trim().ifEmpty { node.desc.trim() }.replace(INLINE_WS_REGEX, " ")
            val state = formatNodePropertyTag(node)
            val display = when {
                label.isEmpty() && state.isEmpty() -> continue
                isDetailChromeNoise(label) -> continue
                label.isEmpty() -> state
                state.isEmpty() -> label.take(64)
                else -> "${label.take(48)} $state"
            }
            val key = display.lowercase(Locale.ROOT)
            if (!seen.add(key)) continue
            out += display to node.index
            if (out.size >= 12) break
        }
        return out
    }

    private fun formatNodePropertyTag(node: A11yNode): String {
        val tags = ArrayList<String>(3)
        if (node.checkable == true) {
            tags += if (node.checked) "[ON]" else "[OFF]"
        }
        node.stateDescription?.trim()?.takeIf { it.isNotEmpty() }?.let {
            tags += "[state=${it.take(24)}]"
        }
        val cur = node.rangeCurrent
        val min = node.rangeMin
        val max = node.rangeMax
        if (cur != null && min != null && max != null && cur.isFinite() && min.isFinite() && max.isFinite()) {
            val fmt = { v: Float ->
                if (v == v.toInt().toFloat()) v.toInt().toString() else String.format(Locale.ROOT, "%.1f", v)
            }
            tags += "[val=${fmt(cur)}/${fmt(min)}..${fmt(max)}]"
        } else if (cur != null && cur.isFinite()) {
            val fmtCur = if (cur == cur.toInt().toFloat()) cur.toInt().toString() else String.format(Locale.ROOT, "%.1f", cur)
            tags += "[val=$fmtCur]"
        }
        return tags.joinToString(" ")
    }

    private fun isDetailChromeNoise(label: String): Boolean {
        if (label.isEmpty()) return false
        val lower = label.lowercase(Locale.ROOT)
        return lower in DETAIL_CHROME_NOISE || lower.startsWith("搜索系统设置")
    }

    internal class TerminalSignalException(val result: GuiExecutionResult) : Exception()
    internal class NoScrollableSignalException : Exception()

    private val INLINE_WS_REGEX = Regex("""\s+""")
    private val DETAIL_CHROME_NOISE = setOf(
        "搜索", "search", "取消", "cancel", "返回", "back", "更多", "more"
    )

    private fun formatBatteryStatus(dataJson: String): String {
        val data = extractData(dataJson) ?: return "已读取设备状态。"
        val pct = if (data.has("batteryPercent") && !data.isNull("batteryPercent")) "${data.optInt("batteryPercent")}%" else "未知"
        val charging = when {
            !data.has("charging") || data.isNull("charging") -> "充电状态未知"
            data.optBoolean("charging") -> "正在充电"
            else -> "未充电"
        }
        return "当前电量 $pct（$charging）。"
    }

    private fun formatStorageStatus(dataJson: String): String {
        val data = extractData(dataJson) ?: return "已读取存储信息。"
        if (!data.has("storageFreeBytes") || data.isNull("storageFreeBytes") ||
            !data.has("storageTotalBytes") || data.isNull("storageTotalBytes")
        ) return "当前系统未返回存储容量。"
        val freeGb = data.optLong("storageFreeBytes") / (1024.0 * 1024.0 * 1024.0)
        val totalGb = data.optLong("storageTotalBytes") / (1024.0 * 1024.0 * 1024.0)
        return String.format(Locale.ROOT, "存储空间：可用 %.1f GB / 总计 %.1f GB。", freeGb, totalGb)
    }

    private fun formatWorkspaceSummary(dataJson: String): String {
        val data = extractData(dataJson) ?: return "已读取工作区列表。"
        val entries: JSONArray = data.optJSONArray("entries") ?: return "工作区暂无可用文件列表。"
        if (entries.length() == 0) return "当前工作区目录为空。"
        val items = (0 until minOf(entries.length(), 20)).mapNotNull { i ->
            val obj = entries.optJSONObject(i) ?: return@mapNotNull null
            val path = obj.optString("path").takeIf(String::isNotBlank) ?: return@mapNotNull null
            "- $path"
        }
        return "工作区文件摘要（共 ${entries.length()} 项）：\n${items.joinToString("\n")}"
    }

    private fun extractData(dataJson: String): JSONObject? {
        val root = runCatching { JSONObject(dataJson) }.getOrNull() ?: return null
        return root.optJSONObject("data") ?: root
    }
}
