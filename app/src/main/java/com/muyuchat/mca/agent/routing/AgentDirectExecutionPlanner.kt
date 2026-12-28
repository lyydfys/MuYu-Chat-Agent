package com.muyuchat.mca.agent.routing

import com.muyuchat.mca.agent.projection.AgentClockQuery
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.json.JSONObject

/**
 * Concrete direct-execution plan produced from a validated [RouteDecision].
 *
 * Strictly advisory-free: every [SingleTool] plan still flows through the real
 * `AgentToolInvocationPipeline` + `AgentToolExecutionPipeline` (freeze, permission, approval,
 * outbox, ledger, and post-execution verification). Returning `null` sends the task through the
 * normal L2/L3 model loop.
 */
sealed interface DirectExecutionPlan {
    val tier: RouteTier
    val reason: String

    /** Zero-LLM, zero-tool deterministic answer (local clock/date/countdown or safe arithmetic). */
    data class LocalAnswer(
        override val tier: RouteTier = RouteTier.L0_DETERMINISTIC,
        override val reason: String,
        val answer: String
    ) : DirectExecutionPlan

    /** Single deterministic tool invocation with real pipeline execution and result formatting. */
    data class SingleTool(
        override val tier: RouteTier = RouteTier.L1_SINGLE_TOOL,
        override val reason: String,
        val toolKey: String,
        val argumentsJson: String,
        val expectedOutcome: String,
        val formatSuccess: (summary: String, dataJson: String) -> String
    ) : DirectExecutionPlan
}

/**
 * Maps an incoming task goal + [RouteDecision] into an executable L0/L1 plan when unambiguous.
 *
 * Compound requests, attachments, selected templates, sensitive/auth markers, and ambiguous
 * targets always return `null` so the full L2/L3 loop handles them without truncating intent.
 */
internal object AgentDirectExecutionPlanner {

    private const val TOOL_DEVICE_STATUS = "device.status"
    private const val TOOL_DEVICE_INFO = "device.info"
    private const val TOOL_DEVICE_SCREEN = "device.screen"
    private const val TOOL_VIRTUAL_SCREEN = "device.virtual_screen"
    private const val TOOL_WORKSPACE_READ = "workspace.read_text"
    private const val TOOL_WORKSPACE_LIST = "workspace.list"

    private const val SURFACE_VIRTUAL = "virtual_screen"

    private val ZH_LIST_QUERIES = setOf(
        "列出文件", "查看文件列表", "工作区文件", "有哪些文件", "查看工作区", "列出工作区文件", "查看目录"
    )
    private val EN_LIST_QUERIES = setOf(
        "list files", "list workspace", "list workspace files", "show files", "what files are here"
    )
    private val ZH_LAUNCH_PREFIXES = listOf("打开", "启动")
    private val EN_LAUNCH_PREFIXES = listOf("open ", "launch ")
    private val ZH_FILE_READ_PREFIXES = listOf("读取文件", "查看文件", "读文件", "读取")
    private val EN_FILE_READ_PREFIXES = listOf("read file ", "read ")

    private val COMPOUND_ZH_MARKERS = listOf(
        "然后", "并且", "顺便", "同时", "再把", "并把", "以及", "还要", "另外",
        "再帮", "帮我再", "提醒", "闹钟", "发送", "发给", "发消息", "删除", "转账", "支付"
    )
    private val COMPOUND_EN_MARKERS = listOf(
        " and then ", " then ", " also ", " remind ", " alarm ", " send ", " delete ",
        " pay ", " transfer ", " and "
    )

    fun plan(
        goal: String,
        decision: RouteDecision,
        availableToolKeys: Set<String>,
        hasAttachments: Boolean = false,
        selectedTemplateId: String? = null,
        explicitSurface: String? = null,
        nowInstant: Instant = Instant.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): DirectExecutionPlan? {
        if (hasAttachments || !selectedTemplateId.isNullOrBlank()) return null
        val rawGoal = goal.trim()
        if (rawGoal.isEmpty()) return null
        val lower = rawGoal.lowercase(Locale.ROOT)
        val hasCompound = hasClauseSeparatorInside(rawGoal) ||
            COMPOUND_ZH_MARKERS.any { lower.contains(it) } ||
            COMPOUND_EN_MARKERS.any { " $lower ".contains(it) }

        // 1. L0 deterministic local clock/date/countdown or safe arithmetic.
        // AgentTaskRouter + AgentClockQuery already enforce strict anchored TIME/DATE/COUNTDOWN
        // grammars (including safe two-clause English " and " pairs like time + countdown to
        // tomorrow), so do not let the broader COMPOUND_EN_MARKERS check block an already-verified
        // L0 clock query.
        if (decision.tier == RouteTier.L0_DETERMINISTIC && decision.clockMatched) {
            AgentClockQuery.answer(rawGoal, nowInstant, zoneId)?.let { answer ->
                return DirectExecutionPlan.LocalAnswer(
                    tier = RouteTier.L0_DETERMINISTIC,
                    reason = "l0_clock_query",
                    answer = answer
                )
            }
        }
        if (!hasCompound && !decision.needsDisambiguation &&
            (decision.tier == RouteTier.L0_DETERMINISTIC || decision.tier == RouteTier.L3_GENERAL_PLAN)
        ) {
            AgentL0Calculator.evaluate(rawGoal)?.let { result ->
                val isZh = rawGoal.any { it.code in 0x4E00..0x9FFF }
                val text = if (isZh) "计算结果：$result" else "Result: $result"
                return DirectExecutionPlan.LocalAnswer(
                    tier = RouteTier.L0_DETERMINISTIC,
                    reason = "l0_deterministic_arithmetic",
                    answer = text
                )
            }
        }

        if (hasCompound || decision.needsDisambiguation) return null

        // 2. L1 single tool plans derived from the validated RouteDecision.
        if (decision.tier == RouteTier.L1_SINGLE_TOOL) {
            val primaryTool = decision.suggestedToolKeys.firstOrNull() ?: return null
            if (primaryTool !in availableToolKeys) return null
            return when (primaryTool) {
                TOOL_DEVICE_STATUS -> DirectExecutionPlan.SingleTool(
                    reason = decision.reason,
                    toolKey = TOOL_DEVICE_STATUS,
                    argumentsJson = "{}",
                    expectedOutcome = decision.expectedOutcome,
                    formatSuccess = ::formatDeviceStatus
                )
                TOOL_DEVICE_INFO -> DirectExecutionPlan.SingleTool(
                    reason = decision.reason,
                    toolKey = TOOL_DEVICE_INFO,
                    argumentsJson = "{}",
                    expectedOutcome = decision.expectedOutcome,
                    formatSuccess = ::formatDeviceInfo
                )
                TOOL_DEVICE_SCREEN -> {
                    if (explicitSurface == SURFACE_VIRTUAL) return null
                    val target = extractAppTarget(rawGoal) ?: return null
                    DirectExecutionPlan.SingleTool(
                        reason = decision.reason,
                        toolKey = TOOL_DEVICE_SCREEN,
                        argumentsJson = JSONObject()
                            .put("action", "launch")
                            .put("text", target)
                            .toString(),
                        expectedOutcome = "target_app_foreground",
                        formatSuccess = { summary, _ ->
                            summary.ifBlank { "已尝试启动 $target。" }
                        }
                    )
                }
                TOOL_VIRTUAL_SCREEN -> {
                    val target = extractAppTarget(rawGoal) ?: return null
                    // Virtual screen `open` strictly accepts a package id, never a fuzzy app label.
                    if (!isPackageLike(target)) return null
                    DirectExecutionPlan.SingleTool(
                        reason = decision.reason,
                        toolKey = TOOL_VIRTUAL_SCREEN,
                        argumentsJson = JSONObject()
                            .put("action", "open")
                            .put("pkg", target)
                            .toString(),
                        expectedOutcome = "virtual_screen_opened",
                        formatSuccess = { summary, _ ->
                            summary.ifBlank { "已在后台虚拟屏启动 $target。" }
                        }
                    )
                }
                TOOL_WORKSPACE_READ -> {
                    val path = extractSafeFilePath(rawGoal) ?: return null
                    DirectExecutionPlan.SingleTool(
                        reason = decision.reason,
                        toolKey = TOOL_WORKSPACE_READ,
                        argumentsJson = JSONObject().put("path", path).toString(),
                        expectedOutcome = "authorized_file_content",
                        formatSuccess = { summary, dataJson -> formatFileRead(path, summary, dataJson) }
                    )
                }
                else -> null
            }
        }

        // 3. Explicit unambiguous workspace listing (L1 single tool).
        val compact = stripTrailingPunct(rawGoal.filterNot(Char::isWhitespace).lowercase(Locale.ROOT))
        val strippedLower = stripTrailingPunct(lower)
        if ((compact in ZH_LIST_QUERIES || strippedLower in EN_LIST_QUERIES) &&
            TOOL_WORKSPACE_LIST in availableToolKeys
        ) {
            return DirectExecutionPlan.SingleTool(
                reason = "single_tool_workspace_list",
                toolKey = TOOL_WORKSPACE_LIST,
                argumentsJson = "{}",
                expectedOutcome = "authorized_workspace_entries",
                formatSuccess = ::formatWorkspaceList
            )
        }

        return null
    }

    internal fun formatDeviceStatus(summary: String, dataJson: String): String {
        val data = extractDataObject(dataJson) ?: return summary
        val parts = mutableListOf<String>()
        if (data.has("batteryPercent") && !data.isNull("batteryPercent")) {
            val pct = data.optInt("batteryPercent")
            val charging = if (data.has("charging") && !data.isNull("charging")) {
                if (data.optBoolean("charging")) "（正在充电）" else "（未充电）"
            } else ""
            parts += "当前电量 $pct%$charging"
        }
        val network = data.optString("networkType").takeIf { it.isNotBlank() && it != "null" }
        if (network != null) {
            parts += "网络：$network"
        }
        if (data.has("storageFreeBytes") && !data.isNull("storageFreeBytes") &&
            data.has("storageTotalBytes") && !data.isNull("storageTotalBytes")
        ) {
            val freeGb = data.optLong("storageFreeBytes") / (1024.0 * 1024.0 * 1024.0)
            val totalGb = data.optLong("storageTotalBytes") / (1024.0 * 1024.0 * 1024.0)
            parts += String.format(Locale.ROOT, "存储：可用 %.1f GB / 总计 %.1f GB", freeGb, totalGb)
        }
        return if (parts.isEmpty()) summary else parts.joinToString("，") + "。"
    }

    internal fun formatDeviceInfo(summary: String, dataJson: String): String {
        val data = extractDataObject(dataJson) ?: return summary
        val manufacturer = data.optString("manufacturer").trim()
        val model = data.optString("model").trim()
        val release = data.optString("androidRelease").trim()
        val sdk = data.optInt("sdkInt", -1)
        val abis = data.optJSONArray("supportedAbis")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
                .joinToString(", ")
        }.orEmpty()
        val parts = mutableListOf<String>()
        if (manufacturer.isNotEmpty() || model.isNotEmpty()) {
            parts += "设备：${listOf(manufacturer, model).filter(String::isNotEmpty).joinToString(" ")}"
        }
        if (release.isNotEmpty()) {
            parts += if (sdk > 0) "Android $release (SDK $sdk)" else "Android $release"
        }
        if (abis.isNotEmpty()) {
            parts += "ABI：$abis"
        }
        return if (parts.isEmpty()) summary else parts.joinToString("，") + "。"
    }

    internal fun formatFileRead(path: String, summary: String, dataJson: String): String {
        val data = extractDataObject(dataJson) ?: return summary
        val content = data.optString("content")
        val eof = data.optBoolean("eof", true)
        val totalBytes = data.optLong("totalBytes", -1L)
        val header = if (totalBytes >= 0L && !eof) {
            "已读取 $path（前部内容，共 $totalBytes 字节，未完）："
        } else {
            "已读取 $path："
        }
        return if (content.isEmpty()) "$header（空文件）" else "$header\n$content"
    }

    internal fun formatWorkspaceList(summary: String, dataJson: String): String {
        val data = extractDataObject(dataJson) ?: return summary
        val entries = data.optJSONArray("entries") ?: return summary
        val path = data.optString("path").ifBlank { "inputs" }
        if (entries.length() == 0) return "$path 目录下暂无文件。"
        val lines = (0 until minOf(entries.length(), 40)).mapNotNull { idx ->
            val obj = entries.optJSONObject(idx) ?: return@mapNotNull null
            val name = obj.optString("path").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val size = obj.optLong("sizeBytes", -1L)
            if (size >= 0L) "- $name ($size B)" else "- $name"
        }
        return "已列出 $path 目录（共 ${entries.length()} 项）：\n${lines.joinToString("\n")}"
    }

    private fun extractDataObject(dataJson: String): JSONObject? {
        val root = runCatching { JSONObject(dataJson) }.getOrNull() ?: return null
        return root.optJSONObject("data") ?: root
    }

    private fun extractAppTarget(rawGoal: String): String? {
        val zhClean = rawGoal.trim().removePrefix("请").removePrefix("帮我").trim()
        for (prefix in ZH_LAUNCH_PREFIXES) {
            if (zhClean.startsWith(prefix)) {
                return stripTrailingPunct(zhClean.removePrefix(prefix).trim()).takeIf { it.isNotEmpty() }
            }
        }
        val lower = rawGoal.trim().lowercase(Locale.ROOT).removePrefix("please ").trim()
        for (prefix in EN_LAUNCH_PREFIXES) {
            if (lower.startsWith(prefix)) {
                val orig = rawGoal.trim().let {
                    if (it.lowercase(Locale.ROOT).startsWith("please ")) it.substring(7).trim() else it
                }
                return stripTrailingPunct(orig.substring(prefix.length).trim()).takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun extractSafeFilePath(rawGoal: String): String? {
        val zhClean = rawGoal.trim().removePrefix("请").removePrefix("帮我").trim()
        val raw = run {
            for (prefix in ZH_FILE_READ_PREFIXES) {
                if (zhClean.startsWith(prefix)) return@run zhClean.removePrefix(prefix).trim()
            }
            val orig = rawGoal.trim().let {
                if (it.lowercase(Locale.ROOT).startsWith("please ")) it.substring(7).trim() else it
            }
            val lower = orig.lowercase(Locale.ROOT)
            for (prefix in EN_FILE_READ_PREFIXES) {
                if (lower.startsWith(prefix)) return@run orig.substring(prefix.length).trim()
            }
            return null
        }
        val path = stripTrailingPunct(raw).trim('"', '\'', '`')
        if (path.isEmpty() || path.startsWith('/') || path.startsWith('\\') || path.startsWith('~')) return null
        if (path.contains(':') || path.contains('\\') || path.any(Char::isWhitespace)) return null
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        val validChars = path.all { ch ->
            ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
                ch == '.' || ch == '_' || ch == '-' || ch == '/'
        }
        return path.takeIf { validChars }
    }

    private fun isPackageLike(target: String): Boolean {
        val segments = target.split('.')
        return segments.size >= 2 && segments.all { seg ->
            seg.isNotEmpty() && seg.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }
        }
    }

    private fun hasClauseSeparatorInside(raw: String): Boolean {
        val body = stripTrailingPunct(raw.trim())
        return body.any {
            it == ',' || it == '\uFF0C' || it == ';' || it == '\uFF1B' ||
                it == '?' || it == '\uFF1F' || it == '!' || it == '\uFF01' ||
                it == '\u3002' || it == '\n'
        }
    }

    private fun stripTrailingPunct(text: String): String =
        text.trimEnd {
            it == '?' || it == '\uFF1F' || it == '.' || it == '\u3002' ||
                it == '!' || it == '\uFF01' || it == ',' || it == '\uFF0C' ||
                it == ';' || it == '\uFF1B' || it.isWhitespace()
        }
}
