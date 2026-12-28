package com.muyuchat.mca.composition

import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.ContinueAgentTask
import com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue
import com.muyuchat.core.agent.runtime.run.AgentInterjectionRejectionReason
import com.muyuchat.mca.agent.composition.AgentRuntimeAssembly
import com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference
import com.muyuchat.mca.agent.live.AgentLiveController
import com.muyuchat.mca.agent.live.SteeringReceiptStatus
import com.muyuchat.mca.agent.live.SurfaceMismatchPrompt
import com.muyuchat.mca.agent.projection.AgentCommandFailureText
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Host-side coordinator between [AgentLiveController], virtual/main-screen surface recovery, and
 * the single [AgentRuntimeAssembly] owner. Extracted from `AgentHostAssembly` for clarity and
 * file-size hygiene.
 *
 * Guarantees for surface recovery commands:
 * - Anti-double-tap: at most one in-flight recovery command per `runId`.
 * - Honest confirmation: never emits "已继续执行" or "正在重新调度" until `continueTask` returns
 *   [AgentCommandResult.Accepted] and (for successor runs) reports the accepted identity.
 * - Explicit failure feedback: surfaces exact rejection reason on [AgentCommandResult.Rejected].
 * - Stale screen invalidation: closes the previous screen session before resuming on main screen so
 *   no stale coordinates carry across displays.
 */
internal object AgentLiveSurfaceWiring {

    private val inFlightRecoveries = ConcurrentHashMap.newKeySet<String>()
    private val inFlightMismatchStops = ConcurrentHashMap.newKeySet<String>()

    fun installSteeringGateway(runtimeProvider: () -> AgentRuntimeAssembly?) {
        AgentLiveController.setSteeringGateway { runId, chatId, commandId, text ->
            val runtime = runtimeProvider()
                ?: return@setSteeringGateway AgentLiveController.Steering.UNAVAILABLE
            when (
                val outcome = runtime.offerInterjection(
                    runId = runId,
                    commandId = commandId,
                    text = text,
                    chatSessionId = chatId
                )
            ) {
                null -> AgentLiveController.Steering.FULL
                is AgentInterjectionEnqueue.Accepted -> {
                    AgentLiveController.reportSteeringOutcome(
                        runId = runId,
                        commandId = outcome.commandId?.takeIf { it.isNotBlank() } ?: commandId,
                        status = SteeringReceiptStatus.QUEUED,
                        detail = "queued_v${outcome.version}"
                    )
                    AgentLiveController.Steering.ACCEPTED
                }
                is AgentInterjectionEnqueue.Rejected -> {
                    val mapped = when (outcome.reason) {
                        AgentInterjectionRejectionReason.QUEUE_FULL ->
                            AgentLiveController.Steering.FULL
                        AgentInterjectionRejectionReason.RUN_TERMINAL ->
                            AgentLiveController.Steering.STOPPING
                        AgentInterjectionRejectionReason.PERSISTENCE_FAILED ->
                            AgentLiveController.Steering.UNAVAILABLE
                        else -> AgentLiveController.Steering.INVALID
                    }
                    AgentLiveController.reportSteeringOutcome(
                        runId = runId,
                        commandId = commandId,
                        status = SteeringReceiptStatus.REJECTED,
                        detail = outcome.reason.name
                    )
                    mapped
                }
            }
        }
    }

    fun publishSurfaceMismatch(
        runId: String,
        requestedSurface: String,
        reason: String,
        canOfferMainScreenSwitch: Boolean
    ) {
        AgentLiveController.publishSurfaceMismatch(
            SurfaceMismatchPrompt(
                runId = runId,
                requestedSurface = requestedSurface,
                reason = reason,
                canOfferMainScreenSwitch = canOfferMainScreenSwitch
            )
        )
    }

    fun surfaceLabelFor(pref: AgentExecutionSurfacePreference?): String = when (pref) {
        AgentExecutionSurfacePreference.VIRTUAL_SCREEN -> "虚拟屏"
        AgentExecutionSurfacePreference.MAIN_SCREEN -> "主屏"
        null -> ""
    }

    fun syncRunCancelRegistration(
        run: AgentRun,
        liveChatId: String?,
        surfaceLabel: String,
        hasActiveProcessGuardRun: Boolean,
        scope: CoroutineScope,
        runtimeProvider: () -> AgentRuntimeAssembly?,
        stopById: suspend (String) -> Unit
    ) {
        when {
            run.state == AgentRunState.RUNNING ||
                run.state == AgentRunState.PAUSING ||
                run.state == AgentRunState.QUEUED -> {
                val isQueued = run.state == AgentRunState.QUEUED
                val statusHint = when (run.state) {
                    AgentRunState.QUEUED -> "排队中"
                    AgentRunState.PAUSING -> "正在暂停…"
                    else -> null
                }
                AgentLiveController.registerCancelHandler(
                    runId = run.runId,
                    chatId = liveChatId,
                    surfaceLabel = surfaceLabel,
                    taskId = run.taskId,
                    epoch = run.epoch,
                    revision = run.revision,
                    isQueued = isQueued,
                    statusText = statusHint
                ) {
                    scope.launch {
                        try {
                            val confirmed = withTimeoutOrNull(10_000L) {
                                stopById(run.runId)
                                runtimeProvider()?.queries?.observeRun(run.runId)
                                    ?.first { it.run.runId == run.runId && it.run.state.isTerminal } != null
                            }
                            if (confirmed == true) AgentLiveController.clearRun(run.runId)
                            else AgentLiveController.stopUnconfirmed(run.runId)
                        } catch (e: Exception) {
                            AgentLiveController.stopUnconfirmed(run.runId)
                            if (e is CancellationException) throw e
                        }
                    }
                }
            }
            run.state.isTerminal -> {
                AgentLiveController.clearSurfaceMismatch(run.runId)
                AgentLiveController.clearRun(run.runId)
            }
            run.state != AgentRunState.STOPPING -> {
                // Scoped strictly to run.runId, so clearing PAUSED/NEEDS_REVIEW/WAITING_* never
                // disturbs another active run holding the process guard; preserves surfaceMismatch
                // so switch/retry controls remain visible on the paused card.
                AgentLiveController.clearRun(run.runId, preserveSurfaceMismatch = true)
            }
        }
    }

    /**
     * Explicit user-confirmed switch from virtual screen to main screen.
     * Switches only this task's frozen policy, invalidates stale screen session state, and checks
     * `continueTask`'s [AgentCommandResult] before claiming recovery succeeded.
     */
    suspend fun switchRunToMainScreen(
        runId: String,
        runtime: AgentRuntimeAssembly?,
        closeScreenSession: (String) -> Unit
    ): Boolean {
        if (runtime == null) {
            AgentLiveController.notifyAgentAction(runId, "无法切换主屏：Agent 运行时未就绪")
            return false
        }
        if (!inFlightRecoveries.add(runId)) {
            AgentLiveController.notifyAgentAction(runId, "正在处理切换请求，请勿重复点击")
            return false
        }
        return try {
            val switched = runtime.switchTaskSurfaceToMainScreen(runId)
            if (!switched) {
                AgentLiveController.notifyAgentAction(runId, "切换主屏失败：未找到对应任务策略")
                return false
            }
            closeScreenSession(runId)
            val snapshot = runCatching { runtime.queries.observeRun(runId).first() }.getOrNull()
            if (snapshot == null || snapshot.run.runId != runId) {
                AgentLiveController.notifyAgentAction(runId, "已切换为主屏策略，但未能读取任务状态，请刷新后重试")
                return false
            }
            if (snapshot.run.state == AgentRunState.PAUSED ||
                snapshot.run.state == AgentRunState.NEEDS_REVIEW
            ) {
                when (
                    val result = runtime.continueTask(
                        ContinueAgentTask(
                            commandId = "switch-main-$runId-${snapshot.task.revision}",
                            taskId = snapshot.task.taskId,
                            expectedTaskRevision = snapshot.task.revision
                        )
                    )
                ) {
                    is AgentCommandResult.Accepted -> {
                        AgentLiveController.clearSurfaceMismatch(runId)
                        val successor = result.runId
                        if (!successor.isNullOrBlank()) {
                            AgentLiveController.notifyAgentAction(
                                successor,
                                "已切换为主屏并重新观察界面继续执行"
                            )
                        } else {
                            AgentLiveController.notifyAgentAction(runId, "已切换为主屏，恢复命令已接收")
                        }
                        true
                    }
                    is AgentCommandResult.Rejected -> {
                        val reason = AgentCommandFailureText.of(result.error)
                        AgentLiveController.notifyAgentAction(
                            runId,
                            "已切换为主屏策略，但继续执行被拒绝：$reason"
                        )
                        false
                    }
                }
            } else {
                AgentLiveController.clearSurfaceMismatch(runId)
                AgentLiveController.notifyAgentAction(
                    runId,
                    "已切换为主屏策略（当前状态：${snapshot.run.state.name}）"
                )
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            AgentLiveController.notifyAgentAction(
                runId,
                "切换主屏失败：${failure.message?.take(120) ?: failure.javaClass.simpleName}"
            )
            false
        } finally {
            inFlightRecoveries.remove(runId)
        }
    }

    /**
     * Retries virtual screen execution and checks `continueTask`'s [AgentCommandResult] before
     * clearing the prompt or reporting success.
     */
    suspend fun retryVirtualScreen(
        runId: String,
        runtime: AgentRuntimeAssembly?
    ): Boolean {
        if (runtime == null) {
            AgentLiveController.notifyAgentAction(runId, "无法重试虚拟屏：Agent 运行时未就绪")
            return false
        }
        if (!inFlightRecoveries.add(runId)) {
            AgentLiveController.notifyAgentAction(runId, "正在处理重试请求，请勿重复点击")
            return false
        }
        return try {
            val snapshot = runCatching { runtime.queries.observeRun(runId).first() }.getOrNull()
            if (snapshot == null || snapshot.run.runId != runId) {
                AgentLiveController.notifyAgentAction(runId, "无法重试虚拟屏：未找到对应运行记录")
                return false
            }
            if (snapshot.run.state == AgentRunState.PAUSED ||
                snapshot.run.state == AgentRunState.NEEDS_REVIEW
            ) {
                when (
                    val result = runtime.continueTask(
                        ContinueAgentTask(
                            commandId = "retry-vscreen-$runId-${snapshot.task.revision}",
                            taskId = snapshot.task.taskId,
                            expectedTaskRevision = snapshot.task.revision
                        )
                    )
                ) {
                    is AgentCommandResult.Accepted -> {
                        AgentLiveController.clearSurfaceMismatch(runId)
                        val targetRunId = result.runId?.takeIf { it.isNotBlank() } ?: runId
                        AgentLiveController.notifyAgentAction(targetRunId, "后台虚拟屏重试命令已接收，正在重新调度…")
                        true
                    }
                    is AgentCommandResult.Rejected -> {
                        val reason = AgentCommandFailureText.of(result.error)
                        AgentLiveController.notifyAgentAction(runId, "后台虚拟屏重试被拒绝：$reason")
                        false
                    }
                }
            } else {
                AgentLiveController.notifyAgentAction(
                    runId,
                    "当前任务状态（${snapshot.run.state.name}）不支持重新调度虚拟屏"
                )
                false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            AgentLiveController.notifyAgentAction(
                runId,
                "后台虚拟屏重试失败：${failure.message?.take(120) ?: failure.javaClass.simpleName}"
            )
            false
        } finally {
            inFlightRecoveries.remove(runId)
        }
    }

    /** Ends the run from the mismatch confirmation prompt with anti-double-tap and identity safety. */
    suspend fun endRunFromMismatch(
        runId: String,
        stopById: suspend (String) -> Unit
    ) {
        if (runId.isBlank()) return
        if (!inFlightMismatchStops.add(runId)) return
        try {
            stopById(runId)
            AgentLiveController.clearSurfaceMismatch(runId)
        } finally {
            inFlightMismatchStops.remove(runId)
        }
    }

    /**
     * Attempts owner-backed recovery/continue for a paused or review-parked run, verifying
     * [AgentCommandResult] and reporting rejections honestly.
     */
    suspend fun recoverRun(
        runId: String,
        runtime: AgentRuntimeAssembly?
    ): Boolean {
        if (runtime == null) {
            AgentLiveController.notifyAgentAction(runId, "无法恢复任务：Agent 运行时未就绪")
            return false
        }
        if (!inFlightRecoveries.add(runId)) {
            AgentLiveController.notifyAgentAction(runId, "正在处理恢复请求，请勿重复点击")
            return false
        }
        return try {
            val snapshot = runCatching { runtime.queries.observeRun(runId).first() }.getOrNull()
            if (snapshot == null || snapshot.run.runId != runId) {
                AgentLiveController.notifyAgentAction(runId, "无法恢复任务：未找到对应运行记录")
                return false
            }
            if (snapshot.run.state == AgentRunState.PAUSED ||
                snapshot.run.state == AgentRunState.NEEDS_REVIEW
            ) {
                when (
                    val result = runtime.continueTask(
                        ContinueAgentTask(
                            commandId = "recover-$runId-${snapshot.task.revision}",
                            taskId = snapshot.task.taskId,
                            expectedTaskRevision = snapshot.task.revision
                        )
                    )
                ) {
                    is AgentCommandResult.Accepted -> {
                        val targetRunId = result.runId?.takeIf { it.isNotBlank() } ?: runId
                        AgentLiveController.notifyAgentAction(targetRunId, "恢复命令已接收，正在重新检查现场并继续…")
                        true
                    }
                    is AgentCommandResult.Rejected -> {
                        val reason = AgentCommandFailureText.of(result.error)
                        AgentLiveController.notifyAgentAction(runId, "恢复任务被拒绝：$reason")
                        false
                    }
                }
            } else {
                AgentLiveController.notifyAgentAction(
                    runId,
                    "当前任务状态（${snapshot.run.state.name}）不可恢复"
                )
                false
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            AgentLiveController.notifyAgentAction(
                runId,
                "恢复任务失败：${failure.message?.take(120) ?: failure.javaClass.simpleName}"
            )
            false
        } finally {
            inFlightRecoveries.remove(runId)
        }
    }

    /** Clears any dangling recovery guard (used by unit tests and cleanup). */
    internal fun resetInFlightForTest() {
        inFlightRecoveries.clear()
        inFlightMismatchStops.clear()
    }
}
