package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.mca.agent.security.AgentArgValue
import com.muyuchat.mca.agent.security.AgentArgumentsParse
import com.muyuchat.mca.agent.security.AgentCanonicalJson
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.mca.agent.live.AgentLiveController
import com.muyuchat.mca.agent.live.AgentTaskExecutionPolicy
import org.json.JSONArray
import org.json.JSONObject

/**
 * Agent 侧的**虚拟屏**工具：在一块隐藏显示上起应用、看画面、点按，全程不占用用户的屏幕。
 *
 * ## 为什么要有它
 *
 * `core:dsh-vscreen` 早就把"后台隐形屏"做完了（`VirtualScreenOwner`：创建显示、抓帧、
 * 点击/滑动/按键、启动应用、销毁），并且已在 DSH 能力桥上挂好路由。但 Agent 侧
 * `grep vscreen` 一直是零命中 —— 模型能读写文件、能看**用户正看着的**屏幕，
 * 却不能"在后台开一个 app 自己操作"。
 *
 * 体验上差别很直接：用 `device.screen` 操作会抢走用户的手机；虚拟屏让 Agent 在看不见的
 * 地方干活，用户继续用手机。
 *
 * ## 为什么一个工具 + action 判别式
 *
 * 与 `device.screen` 同理：模型面对的是"同一块屏"，一个 schema 让审批提示、作用域声明和
 * 错误码只有一套；拆成七个工具只会让权限矩阵各写七份。
 *
 * ## 诚实降级
 *
 * 虚拟屏需要设备侧的**特权通道**：App 内置通道优先（不需要装第二个 App），外部特权服务只是后备。
 * 不可用时本工具仍然在目录里，`status` 明确回答"不可用 + 为什么 + 下一步该怎么办"，
 * 由产生原因的那一层负责措辞，工具层只如实转述，避免把用户引去错误的开关。
 */
class AgentVirtualScreenTool(
    private val port: AgentVirtualScreenPort,
    private val preferVirtual: () -> Boolean? = { null },
    private val taskPolicy: () -> AgentTaskExecutionPolicy? = { null },
    /**
     * Per-run policy resolver so concurrent runs on one shared catalog never clobber each other's
     * frozen execution surface. Takes strict precedence over [taskPolicy] and [preferVirtual].
     */
    private val taskPolicyForRun: ((String) -> AgentTaskExecutionPolicy?)? = null,
    /** Reports whether the main-screen execution channel is currently ready for user-confirmed switch. */
    private val mainScreenReady: () -> Boolean = { true },
    /**
     * Optional callback invoked whenever a call fails with `EXECUTION_SURFACE_MISMATCH`, allowing
     * the host to publish the explicit 3-button confirmation prompt.
     */
    private val onSurfaceMismatch: ((
        runId: String,
        requestedSurface: String,
        reason: String,
        canOfferMainScreenSwitch: Boolean
    ) -> Unit)? = null
) : AgentToolExecutor,
    com.muyuchat.core.agent.runtime.run.AgentTypedScopeSource {

    override val descriptor: AgentToolDescriptor = DESCRIPTOR

    override fun scopePrecondition(): com.muyuchat.core.agent.contract.AgentScopePrecondition =
        com.muyuchat.core.agent.contract.AgentScopePrecondition(
            scopes = listOf(
                com.muyuchat.core.agent.contract.AgentResourceScope.Device(
                    operation = VIRTUAL_SCREEN_OPERATION,
                    // 虚拟屏没有稳定的"目标包"：一次 open 之后的 tap 不再携带包名。
                    targetPackage = null,
                    selectorHash = null,
                    userVisibleSummary = VIRTUAL_SCREEN_SCOPE_SUMMARY
                )
            ),
            effects = setOf(com.muyuchat.core.agent.contract.AgentEffectKind.DEVICE_ACTION)
        )

    override suspend fun execute(
        command: FrozenToolCommand,
        context: AgentToolContext
    ): AgentToolResult =
        runBuiltInTool(command, descriptor, context, requiresReadGrant = false) {
            val call = parseCall(command.normalizedArgumentsJson)
                ?: return@runBuiltInTool AgentToolResults.failure(
                    command,
                    descriptor,
                    ERROR_ARGUMENTS,
                    "The virtual screen tool needs a supported action and the fields that " +
                        "action requires."
                )
            val sessionKey = context.runId
            val frozenPolicy = resolvePolicy(sessionKey)
            val isVirtualPreferred = frozenPolicy?.preferVirtualScreen ?: preferVirtual()
            if (call.action != ACTION_STATUS && call.action != ACTION_CLOSE && isVirtualPreferred == false) {
                val reason = "Main screen selected. Use device.screen or ask the user to switch to the virtual screen."
                onSurfaceMismatch?.invoke(sessionKey, "main_screen", reason, false)
                return@runBuiltInTool surfaceMismatchFailure(
                    command = command,
                    descriptor = descriptor,
                    requestedSurface = "main_screen",
                    canOfferMainScreenSwitch = false,
                    reason = reason,
                    guiOutcome = GuiActionOutcome.TAKEOVER_REQUIRED.name
                )
            }
            when (call.action) {
                ACTION_OPEN -> AgentLiveController.notifyAgentAction(
                    sessionKey,
                    "正在后台虚拟屏启动 ${call.packageName ?: "会话"}…"
                )
                ACTION_SEE -> AgentLiveController.notifyAgentAction(sessionKey, "正在观察后台虚拟屏…")
                ACTION_TAP -> AgentLiveController.notifyAgentAction(
                    sessionKey,
                    "虚拟屏点击 (${call.x ?: 1}, ${call.y ?: 1})"
                )
                ACTION_SWIPE -> AgentLiveController.notifyAgentAction(sessionKey, "虚拟屏滑动中…")
                ACTION_KEY -> AgentLiveController.notifyAgentAction(
                    sessionKey,
                    "虚拟屏按键 ${call.keyName.orEmpty()}"
                )
                ACTION_CLOSE -> AgentLiveController.notifyAgentAction(sessionKey, "正在关闭后台虚拟屏…")
            }
            val outcome = when (call.action) {
                ACTION_STATUS -> port.status(sessionKey)
                ACTION_OPEN -> withTransientRetry(sessionKey) {
                    port.open(
                        sessionKey = sessionKey,
                        packageName = call.packageName,
                        width = call.width,
                        height = call.height,
                        dpi = call.dpi,
                        orientation = call.orientation
                    )
                }
                ACTION_SEE -> port.see(sessionKey, call.waitMs ?: DEFAULT_SEE_WAIT_MS)
                ACTION_TAP -> withTransientRetry(sessionKey) {
                    port.tap(sessionKey, call.x ?: 1, call.y ?: 1)
                }
                ACTION_SWIPE -> withTransientRetry(sessionKey) {
                    port.swipe(
                        sessionKey = sessionKey,
                        x1 = call.x ?: 1,
                        y1 = call.y ?: 1,
                        x2 = call.x2 ?: 1,
                        y2 = call.y2 ?: 1,
                        durationMs = call.durationMs ?: DEFAULT_SWIPE_MS
                    )
                }
                // parseCall 已保证 key 动作一定有合法的 keyName。
                ACTION_KEY -> withTransientRetry(sessionKey) {
                    port.key(sessionKey, call.keyName.orEmpty())
                }
                ACTION_CLOSE -> port.close(sessionKey)
                else -> return@runBuiltInTool AgentToolResults.failure(
                    command,
                    descriptor,
                    ERROR_ARGUMENTS,
                    "Unsupported virtual screen action."
                )
            }
            when (outcome) {
                is AgentVirtualScreenOutcome.Status -> AgentToolResults.success(
                    command = command,
                    descriptor = descriptor,
                    summary = if (outcome.active) {
                        "虚拟屏在使用中（${outcome.widthPx}x${outcome.heightPx}）。"
                    } else {
                        "当前没有虚拟屏。"
                    },
                    data = JSONObject()
                        .put("active", outcome.active)
                        .put("hostsTasks", outcome.hostsTasks)
                        // 模型据此判断"能不能 open"：false 时先解释特权通道缺失，
                        // 而不是先撞一次 PRIVILEGE_UNAVAILABLE。
                        .put("privilegeReady", outcome.privilegeReady)
                        .put("displayId", outcome.displayId)
                        .put("width", outcome.widthPx)
                        .put("height", outcome.heightPx)
                        .put(
                            "guiOutcome",
                            if (outcome.privilegeReady) {
                                GuiActionOutcome.SATISFIED.name
                            } else {
                                GuiActionOutcome.REPLAN_REQUIRED.name
                            }
                        )
                        .also { data -> outcome.detail?.let { data.put("detail", it) } }
                )

                is AgentVirtualScreenOutcome.Opened -> AgentToolResults.success(
                    command = command,
                    descriptor = descriptor,
                    // 启动命令发出去 ≠ 应用出现在那个屏上。当前端口用 shell 建屏，能承载任务；
                    // 但只要端口报告 hostsTasks=false（例如换回 MediaProjection 实现），
                    // 就必须当场说明，否则模型会基于"成功"编造它没见过的画面。
                    summary = if (outcome.hostsTasks) {
                        "已在虚拟屏上启动 ${outcome.launched ?: "会话"}。"
                    } else {
                        "已发出启动请求（${outcome.launched ?: "会话"}），但当前虚拟屏" +
                            "不能承载应用任务，系统会把它开在别处；画面不会反映该应用。"
                    },
                    data = JSONObject()
                        .put("displayId", outcome.displayId)
                        .put("width", outcome.widthPx)
                        .put("height", outcome.heightPx)
                        .put("hostsTasks", outcome.hostsTasks)
                        .put(
                            "guiOutcome",
                            if (outcome.hostsTasks) {
                                GuiActionOutcome.SATISFIED.name
                            } else {
                                GuiActionOutcome.UNSATISFIED.name
                            }
                        )
                        .also { data -> outcome.launched?.let { data.put("launched", it) } }
                )

                is AgentVirtualScreenOutcome.Seen -> {
                    val image = outcome.imageDataUrl?.takeIf { candidate ->
                        // 与 device.screen 同一条预算规则：装不下就明确告诉模型"没有图"，
                        // 而不是塞一张截断的图进去，把整条观察一起毁掉。
                        AgentToolJson.utf8Size(candidate) <= AgentScreenTool.MAX_IMAGE_DATA_URL_BYTES
                    }
                    val seeOutcome = if (outcome.text.isNotBlank() || image != null) {
                        GuiActionOutcome.SATISFIED
                    } else {
                        GuiActionOutcome.STALE_SCREEN
                    }
                    AgentToolResults.success(
                        command = command,
                        descriptor = descriptor,
                        summary = if (image == null) {
                            "已抓取虚拟屏画面（仅文字层）。"
                        } else {
                            "已抓取虚拟屏画面（含截图）。"
                        },
                        data = JSONObject().put("text", outcome.text).also { data ->
                            data.put("width", outcome.widthPx)
                                .put("height", outcome.heightPx)
                                .put("guiOutcome", seeOutcome.name)
                            if (image != null) {
                                data.put("imageDataUrl", image)
                            } else if (outcome.imageDataUrl != null) {
                                data.put("imageDropped", true)
                            }
                        },
                        shrink = { data ->
                            if (data.has("imageDataUrl")) {
                                data.remove("imageDataUrl")
                                data.put("imageDropped", true)
                                true
                            } else {
                                false
                            }
                        }
                    )
                }

                is AgentVirtualScreenOutcome.Done -> {
                    val isBlindInputAction = call.action == ACTION_TAP ||
                        call.action == ACTION_SWIPE ||
                        call.action == ACTION_KEY
                    AgentToolResults.success(
                        command = command,
                        descriptor = descriptor,
                        summary = outcome.detail,
                        data = JSONObject()
                            .put("ok", true)
                            // Blind tap/swipe/key cannot claim SATISFIED until verified via `see`.
                            .put(
                                "guiOutcome",
                                if (isBlindInputAction) {
                                    GuiActionOutcome.REPLAN_REQUIRED.name
                                } else {
                                    GuiActionOutcome.SATISFIED.name
                                }
                            )
                            .also { data ->
                                if (isBlindInputAction) {
                                    data.put("requiresObservation", true)
                                }
                            }
                    )
                }

                is AgentVirtualScreenOutcome.Unavailable -> {
                    val reason = "虚拟屏不可用：${outcome.reason} " +
                        "请把这段原因如实转述给用户，并按其中的下一步操作；不要自行推测别的原因。"
                    if (frozenPolicy?.preferVirtualScreen == true) {
                        val canOfferSwitch = mainScreenReady()
                        val fullReason = "$reason 未经用户确认不会自动切换到主屏。"
                        onSurfaceMismatch?.invoke(
                            sessionKey,
                            "virtual_screen",
                            fullReason,
                            canOfferSwitch
                        )
                        surfaceMismatchFailure(
                            command = command,
                            descriptor = descriptor,
                            requestedSurface = "virtual_screen",
                            canOfferMainScreenSwitch = canOfferSwitch,
                            reason = fullReason,
                            guiOutcome = GuiActionOutcome.TAKEOVER_REQUIRED.name
                        )
                    } else {
                        virtualScreenFailure(
                            command = command,
                            descriptor = descriptor,
                            errorCode = ERROR_UNAVAILABLE,
                            reason = reason,
                            guiOutcome = GuiActionOutcome.TAKEOVER_REQUIRED.name
                        )
                    }
                }

                is AgentVirtualScreenOutcome.Failed -> {
                    val isDisplayCreateFailure = outcome.code == "DISPLAY_CREATE_FAILED" ||
                        outcome.code == "VIRTUAL_SCREEN_UNAVAILABLE"
                    if (isDisplayCreateFailure && frozenPolicy?.preferVirtualScreen == true) {
                        val canOfferSwitch = mainScreenReady()
                        val fullReason = "${outcome.message} 未经用户确认不会自动切换到主屏。"
                        onSurfaceMismatch?.invoke(
                            sessionKey,
                            "virtual_screen",
                            fullReason,
                            canOfferSwitch
                        )
                        surfaceMismatchFailure(
                            command = command,
                            descriptor = descriptor,
                            requestedSurface = "virtual_screen",
                            canOfferMainScreenSwitch = canOfferSwitch,
                            reason = fullReason,
                            guiOutcome = GuiActionOutcome.TAKEOVER_REQUIRED.name
                        )
                    } else {
                        virtualScreenFailure(
                            command = command,
                            descriptor = descriptor,
                            errorCode = outcome.code,
                            reason = outcome.message,
                            guiOutcome = GuiActionOutcome.UNSATISFIED.name
                        )
                    }
                }
            }
        }

    /**
     * 对**瞬时**失败重试一次。
     *
     * MIUI 上 rish 子进程偶发"起来了但没输出"，于是同一次调用可能第一次说通道不可用、
     * 第二次就正常（真机 2026-11-14 反复出现过）。用户看到的是"刚授权过又说不可用"。
     *
     * 只重试**瞬时类**结果：`Unavailable` 与 `PRIVILEGE_UNAVAILABLE`。
     * 参数错误、坐标越界这类确定性失败重试一百次也一样，重试它们只会拖慢失败反馈。
     */
    private fun resolvePolicy(runId: String): AgentTaskExecutionPolicy? =
        taskPolicyForRun?.invoke(runId) ?: taskPolicy()

    private suspend fun withTransientRetry(
        runId: String,
        block: suspend () -> AgentVirtualScreenOutcome
    ): AgentVirtualScreenOutcome {
        val first = block()
        val transient = when (first) {
            is AgentVirtualScreenOutcome.Unavailable -> true
            is AgentVirtualScreenOutcome.Failed -> first.code == TRANSIENT_PRIVILEGE_CODE
            else -> false
        }
        if (!transient) return first
        var latest = first
        repeat(TRANSIENT_RETRY_ATTEMPTS) { attempt ->
            kotlinx.coroutines.delay(TRANSIENT_RETRY_DELAY_MILLIS * (attempt + 1))
            val isVirtualPreferred = resolvePolicy(runId)?.preferVirtualScreen ?: preferVirtual()
            if (isVirtualPreferred == false) {
                return AgentVirtualScreenOutcome.Failed(
                    "EXECUTION_SURFACE_MISMATCH", "Virtual screen retry cancelled after switching screens."
                )
            }
            latest = block()
            val stillTransient = when (latest) {
                is AgentVirtualScreenOutcome.Unavailable -> true
                is AgentVirtualScreenOutcome.Failed -> latest.code == TRANSIENT_PRIVILEGE_CODE
                else -> false
            }
            if (!stillTransient) return latest
        }
        return latest
    }

    companion object {
        const val TOOL_KEY: String = "device.virtual_screen"

        const val ERROR_ARGUMENTS: String = "VIRTUAL_SCREEN_ARGUMENTS_INVALID"
        const val ERROR_UNAVAILABLE: String = "VIRTUAL_SCREEN_UNAVAILABLE"

        const val ACTION_STATUS: String = "status"
        const val ACTION_OPEN: String = "open"
        const val ACTION_SEE: String = "see"
        const val ACTION_TAP: String = "tap"
        const val ACTION_SWIPE: String = "swipe"
        const val ACTION_KEY: String = "key"
        const val ACTION_CLOSE: String = "close"

        /** 虚拟屏特权层在瞬时抖动时返回的码（见 `DshVscreenErrorCode`）。 */
        const val TRANSIENT_PRIVILEGE_CODE: String = "PRIVILEGE_UNAVAILABLE"

        /** 瞬时失败后的重试间隔基数：每次退避递增（250/500/750ms）。 */
        const val TRANSIENT_RETRY_DELAY_MILLIS: Long = 250L

        /** 瞬时失败最多再试几次（含首次共 4 次），只针对特权层抖动。 */
        const val TRANSIENT_RETRY_ATTEMPTS: Int = 3

        const val DEFAULT_SEE_WAIT_MS: Long = 600L
        const val DEFAULT_SWIPE_MS: Int = 300
        const val MAX_WAIT_MS: Long = 5_000L
        const val MAX_SWIPE_MS: Int = 10_000
        const val MAX_PACKAGE_CHARS: Int = 200

        private val ACTIONS = setOf(
            ACTION_STATUS, ACTION_OPEN, ACTION_SEE, ACTION_TAP,
            ACTION_SWIPE, ACTION_KEY, ACTION_CLOSE
        )
        private val KEY_NAMES = setOf("BACK", "HOME", "APP_SWITCH", "ENTER")

        private val SCHEMA_JSON: String = AgentToolJson.canonical(
            JSONObject()
                .put("type", "object")
                .put("additionalProperties", false)
                .put("required", JSONArray().put("action"))
                .put(
                    "properties",
                    JSONObject()
                        .put(
                            "action",
                            JSONObject().put("type", "string").put(
                                "enum",
                                JSONArray()
                                    .put(ACTION_STATUS)
                                    .put(ACTION_OPEN)
                                    .put(ACTION_SEE)
                                    .put(ACTION_TAP)
                                    .put(ACTION_SWIPE)
                                    .put(ACTION_KEY)
                                    .put(ACTION_CLOSE)
                            )
                        )
                        .put(
                            "pkg",
                            JSONObject().put("type", "string")
                                .put("maxLength", MAX_PACKAGE_CHARS)
                        )
                        .put("x", JSONObject().put("type", "integer").put("minimum", 0))
                        .put("y", JSONObject().put("type", "integer").put("minimum", 0))
                        .put("x2", JSONObject().put("type", "integer").put("minimum", 0))
                        .put("y2", JSONObject().put("type", "integer").put("minimum", 0))
                        .put(
                            "durationMs",
                            JSONObject().put("type", "integer")
                                .put("minimum", 0).put("maximum", MAX_SWIPE_MS)
                        )
                        .put(
                            "key",
                            JSONObject().put("type", "string").put(
                                "enum",
                                JSONArray().put("BACK").put("HOME").put("APP_SWITCH").put("ENTER")
                            )
                        )
                        .put(
                            "waitMs",
                            JSONObject().put("type", "integer")
                                .put("minimum", 0).put("maximum", MAX_WAIT_MS.toInt())
                        )
                        .put("width", JSONObject().put("type", "integer").put("minimum", 1))
                        .put("height", JSONObject().put("type", "integer").put("minimum", 1))
                        .put("dpi", JSONObject().put("type", "integer").put("minimum", 1))
                        .put(
                            "orientation",
                            JSONObject().put("type", "string")
                                .put("enum", JSONArray().put("PORTRAIT").put("LANDSCAPE"))
                        )
                )
        )

        val DESCRIPTOR: AgentToolDescriptor = AgentToolDescriptor(
            toolKey = TOOL_KEY,
            version = "1",
            displayName = "Hidden Virtual Screen",
            description = "Drive a hidden virtual display instead of the phone's own screen. " +
            "status reports whether one is active; open starts an app on it (pkg is a " +
            "package id) and creates the display when needed; see returns what is drawn " +
            "there as text plus a data:image/jpeg screenshot when available; tap/swipe/key " +
            "act on it; close tears it down. Nothing here moves the user's foreground screen. " +
            "Requires a device privileged channel: the App's built-in one first, with the external privileged service " +
            "as a fallback; status reports which is available and, when neither is, why.\n\n" +
            "The display is created by a shell-side service, so apps launched with open really " +
            "run and render on it, and see shows that display's own content rather than a copy " +
            "of the user's screen. tap/swipe coordinates are in the display's own pixel space " +
            "(see reports width and height). Prefer this over device.screen whenever the user " +
            "does not need to watch: device.screen takes over their foreground screen.",
            schemaJson = SCHEMA_JSON,
            schemaHash = AgentToolJson.sha256Hex(SCHEMA_JSON),
            sideEffect = AgentToolSideEffect.EXTERNAL_SIDE_EFFECT,
            dataClass = AgentDataClass.PRIVATE
        )

        /**
         * 解析并**逐动作**校验参数。
         *
         * 任何不匹配都返回 null（工具层给出统一的参数错误）——不做"猜一个默认坐标"这类补救：
         * 猜错坐标等于在用户看不见的显示上乱点。
         */
        internal fun parseCall(argumentsJson: String): VirtualScreenCall? {
            val parsed = runCatching { AgentCanonicalJson.parseArguments(argumentsJson) }
                .getOrNull() as? AgentArgumentsParse.Parsed ?: return null
            val values = parsed.fields
            val action = (values["action"] as? AgentArgValue.Text)?.value ?: return null
            if (action !in ACTIONS) return null

            fun int(name: String): Int? =
                (values[name] as? AgentArgValue.Integer)?.value?.toInt()

            fun text(name: String): String? =
                (values[name] as? AgentArgValue.Text)?.value

            val packageName = text("pkg")
                ?.takeIf { it.isNotBlank() && it.length <= MAX_PACKAGE_CHARS }
            val orientation = text("orientation")
                ?.takeIf { it == "PORTRAIT" || it == "LANDSCAPE" }
            val keyName = text("key")?.takeIf { it in KEY_NAMES }
            val call = VirtualScreenCall(
                action = action,
                packageName = packageName,
                x = int("x"),
                y = int("y"),
                x2 = int("x2"),
                y2 = int("y2"),
                durationMs = int("durationMs"),
                waitMs = int("waitMs")?.toLong(),
                width = int("width"),
                height = int("height"),
                dpi = int("dpi"),
                orientation = orientation,
                keyName = keyName
            )
            val valid = when (action) {
                ACTION_STATUS, ACTION_CLOSE -> true
                ACTION_OPEN -> {
                    val sides = listOf(call.width, call.height, call.dpi)
                    sides.all { it == null } || sides.all { it != null && it > 0 }
                }
                ACTION_SEE -> call.waitMs == null || call.waitMs in 0..MAX_WAIT_MS
                ACTION_TAP -> call.x != null && call.y != null
                ACTION_SWIPE -> call.x != null && call.y != null &&
                    call.x2 != null && call.y2 != null &&
                    (call.durationMs == null || call.durationMs in 0..MAX_SWIPE_MS)
                ACTION_KEY -> call.keyName != null
                else -> false
            }
            return if (valid) call else null
        }
    }
}

/** 归一化后的调用。字段为 null 表示"没给"，由各动作自己判定是否必需。 */
internal data class VirtualScreenCall(
    val action: String,
    val packageName: String? = null,
    val x: Int? = null,
    val y: Int? = null,
    val x2: Int? = null,
    val y2: Int? = null,
    val durationMs: Int? = null,
    val waitMs: Long? = null,
    val width: Int? = null,
    val height: Int? = null,
    val dpi: Int? = null,
    val orientation: String? = null,
    val keyName: String? = null
)

internal const val VIRTUAL_SCREEN_OPERATION: String = "virtual_screen"

internal const val VIRTUAL_SCREEN_SCOPE_SUMMARY: String =
    "在隐藏的虚拟屏上启动应用并操作它（不动你正在看的屏幕）"

private fun virtualScreenFailure(
    command: FrozenToolCommand,
    descriptor: AgentToolDescriptor,
    errorCode: String,
    reason: String,
    guiOutcome: String
): AgentToolResult {
    val data = JSONObject().put("guiOutcome", guiOutcome)
    val envelope = JSONObject()
        .put("schemaVersion", AgentToolResults.TOOL_RESULT_SCHEMA_VERSION)
        .put("invocationId", command.invocationId)
        .put("toolKey", descriptor.toolKey)
        .put("toolVersion", descriptor.version)
        .put("ok", false)
        .put("status", com.muyuchat.core.agent.contract.AgentToolResultStatus.FAILED.name)
        .put("summary", reason)
        .put("data", data)
        .put("artifactRefs", JSONArray())
        .put("truncated", false)
        .put("errorCode", errorCode)
        .put("possibleSideEffects", false)
        .put("fullResultRef", JSONObject.NULL)
    return AgentToolResult(
        status = com.muyuchat.core.agent.contract.AgentToolResultStatus.FAILED,
        summary = reason,
        dataJson = AgentToolJson.canonical(envelope),
        artifactIds = emptyList(),
        truncated = false,
        errorCode = errorCode,
        possibleSideEffects = false,
        fullResultRef = null
    )
}
