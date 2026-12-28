package com.muyuchat.mca.agent.composition

import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.runtime.AgentJsonParseResult
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.AgentTranscriptEntry
import com.muyuchat.core.agent.runtime.run.AgentDirectExecutionContext
import com.muyuchat.mca.agent.gui.GuiObservationSnapshot
import com.muyuchat.mca.agent.routing.RouteDecision
import com.muyuchat.mca.agent.routing.RouteTier
import com.muyuchat.mca.agent.tools.AgentScreenPageTracker
import com.muyuchat.mca.agent.tools.ScreenPageSnapshot
import java.util.Locale
import org.json.JSONObject

/** Result of invoking the advisory L2 GUI planner or partial replanner model call. */
internal data class GuiPlanGenerationResult(
    val rawText: String?,
    val run: AgentRun,
    val spent: AgentSpentBudget,
    val failureReason: String? = null
)

/** Callback executing one bounded, cancellation-safe planning model attempt under the run owner. */
internal typealias GuiPlanGenerator = suspend (
    ctx: AgentDirectExecutionContext,
    currentRun: AgentRun,
    currentSpent: AgentSpentBudget,
    prompt: String,
    stepIndex: Int
) -> GuiPlanGenerationResult

/** Shared verification, handoff transcript pairing, observation, and eligibility helpers. */
internal object DirectExecutionVerification {

    private val NON_GUI_ONLY_MARKERS = listOf(
        "写代码", "重构", "翻译", "总结这段", "写一篇", "写邮件",
        "write code", "refactor", "translate", "write an essay"
    )
    private val GENERAL_GUI_ACTION_MARKERS = listOf(
        "打开", "进入", "查看", "检查", "点击", "点开", "设置", "选项", "页面", "滑动", "滚动",
        "查找", "搜索", "切换", "开启", "关闭", "显示", "亮度", "音量", "声音", "通知", "权限",
        "无障碍", "开发者", "语言", "深色", "暗黑", "存储", "wifi", "wi-fi", "蓝牙", "应用",
        "open ", "launch ", "go to ", "check ", "inspect ", "find ", "tap ", "scroll ",
        "settings", "display", "sound", "volume", "notification", "permission", "accessibility",
        "developer", "language", "dark mode", "storage", "bluetooth", "battery", "app "
    )
    private val CONTINUATION_OR_NEGATION = setOf(
        "继续", "接着", "下一步", "重试", "停止", "暂停", "取消", "算了",
        "continue", "resume", "next", "retry", "stop", "pause", "cancel"
    )

    fun isSimpleBatteryCompoundGoal(cleanGoal: String): Boolean {
        val norm = cleanGoal.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        if (norm.contains(',') || norm.contains('，') || norm.contains(';') || norm.contains('；')) return false
        if (norm.split(" and ").size > 2) return false
        val blocked = listOf(" then ", " also ", " remind ", " alarm ", "然后", "顺便", "提醒", "闹钟")
        return blocked.none { norm.contains(it) }
    }

    /**
     * Pure eligibility check determining whether a novel, non-skill task should request a single
     * structured advisory GUI plan before falling back to open-ended L3 reasoning.
     *
     * Never uses device/chipset/model allowlists or test-task templates.
     */
    fun shouldAttemptAutonomousGuiPlan(
        cleanGoal: String,
        decision: RouteDecision,
        availableTools: Set<String>,
        hasAttachments: Boolean,
        selectedTemplateId: String?,
        hasPlanGenerator: Boolean
    ): Boolean {
        if (!hasPlanGenerator || hasAttachments || !selectedTemplateId.isNullOrBlank()) return false
        val hasScreenTool = "device.screen" in availableTools || "device.virtual_screen" in availableTools
        if (!hasScreenTool) return false
        if (decision.needsDisambiguation) return false
        if (decision.tier == RouteTier.L2_BOUNDED_GUI) return true
        if (decision.tier != RouteTier.L3_GENERAL_PLAN) return false
        val norm = cleanGoal.trim().lowercase(Locale.ROOT)
        if (norm.length < 4 || norm in CONTINUATION_OR_NEGATION) return false
        if (NON_GUI_ONLY_MARKERS.any { norm.contains(it) }) return false
        return GENERAL_GUI_ACTION_MARKERS.any { norm.contains(it) }
    }

    fun pairedEntry(
        ctx: AgentDirectExecutionContext,
        invocationId: String,
        callHash: String,
        toolKey: String,
        argumentsJson: String,
        status: String,
        summary: String,
        dataJson: String?,
        errorCode: String?,
        possibleSideEffects: Boolean
    ): List<AgentTranscriptEntry> {
        val parsedArgs = (ctx.codec.parse(argumentsJson) as? AgentJsonParseResult.Parsed)?.value
            as? AgentJsonValue.Obj ?: AgentJsonValue.Obj(emptyList())
        val callEnvelope = ctx.codec.write(
            AgentJsonValue.Obj(
                listOf(
                    "protocol" to AgentJsonValue.Str("mca.agent.v1"),
                    "kind" to AgentJsonValue.Str("tool"),
                    "call" to AgentJsonValue.Obj(
                        listOf(
                            "name" to AgentJsonValue.Str(toolKey),
                            "arguments" to parsedArgs
                        )
                    )
                )
            )
        )
        val resultFields = ArrayList<Pair<String, AgentJsonValue>>(8)
        resultFields += "schemaVersion" to AgentJsonValue.Num("1")
        resultFields += "status" to AgentJsonValue.Str(status)
        resultFields += "ok" to AgentJsonValue.Bool(status == AgentToolResultStatus.SUCCEEDED.name)
        resultFields += "summary" to AgentJsonValue.Str(summary.take(400))
        resultFields += "artifactIds" to AgentJsonValue.Arr(emptyList())
        resultFields += "truncated" to AgentJsonValue.Bool(false)
        resultFields += "possibleSideEffects" to AgentJsonValue.Bool(possibleSideEffects)
        if (!dataJson.isNullOrBlank()) {
            when (val parsed = ctx.codec.parse(dataJson)) {
                is AgentJsonParseResult.Parsed -> resultFields += "data" to parsed.value
                is AgentJsonParseResult.Failed -> resultFields += "dataText" to AgentJsonValue.Str(dataJson.take(16 * 1024))
            }
        }
        errorCode?.takeIf { it.isNotBlank() }?.let { resultFields += "errorCode" to AgentJsonValue.Str(it) }
        return listOf(
            AgentTranscriptEntry.AssistantEnvelope(callEnvelope),
            AgentTranscriptEntry.ToolResult(
                invocationId = invocationId,
                callHash = callHash,
                toolKey = toolKey,
                result = AgentJsonValue.Obj(resultFields)
            )
        )
    }

    fun buildObservation(
        runId: String,
        dataJson: String,
        screenSnapshotProvider: ((String) -> GuiObservationSnapshot?)?
    ): GuiObservationSnapshot? {
        val base = screenSnapshotProvider?.invoke(runId)
        val root = runCatching { JSONObject(dataJson) }.getOrNull()
        val data = root?.optJSONObject("data") ?: root
        val text = data?.optString("text").orEmpty()
        val hostsTasks = if (data != null && data.has("hostsTasks")) data.optBoolean("hostsTasks", true) else true
        val widthPx = data?.optInt("width", 0) ?: 0
        val heightPx = data?.optInt("height", 0) ?: 0
        val pageSig = data?.optString("pageSignature").orEmpty()
        if (base != null) {
            return base.copy(
                rawText = if (text.isNotBlank()) text else base.rawText,
                hostsTasks = hostsTasks,
                pageSignature = pageSig.ifBlank {
                    base.pageSignature.ifBlank {
                        AgentScreenPageTracker.pageSignature(
                            ScreenPageSnapshot(
                                displayId = base.displayId,
                                sessionKey = base.sessionKey,
                                packageName = base.packageName,
                                generation = base.generation,
                                nodes = base.nodes,
                                windowId = base.windowId
                            ),
                            preserveTimeAndNumbers = false
                        )
                    }
                },
                widthPx = if (widthPx > 0) widthPx else base.widthPx,
                heightPx = if (heightPx > 0) heightPx else base.heightPx
            )
        }
        if (text.isBlank() && data == null) return null
        return GuiObservationSnapshot(
            sessionKey = runId,
            packageName = "",
            generation = 0L,
            rawText = text,
            hostsTasks = hostsTasks,
            pageSignature = pageSig,
            widthPx = widthPx,
            heightPx = heightPx
        )
    }
}
