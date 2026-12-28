package com.muyuchat.mca

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentCommandResult
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentNetworkPolicy
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.CreateAgentTask
import com.muyuchat.core.agent.contract.StartAgentRun
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.mca.agent.live.AgentLiveController
import kotlinx.coroutines.flow.first
import com.muyuchat.mca.agent.live.AgentLiveController.Steering

/**
 * Hands one chat turn to the agent instead of the chat model.
 *
 * Lives outside [MainViewModel] because that class is at its 1,000-line ceiling (Rule 4) and this is a
 * self-contained decision, not chat state-machine logic. A null result means the turn was accepted by
 * the agent; a non-null one is the message to show the user.
 *
 * ## Why the command carries the conversation id
 *
 * The runtime has no notion of a conversation; `CreateAgentTask.chatSessionId` is the only way it
 * learns one. The app persists that as a task -> conversation binding, and the binding is what lets
 * the finished run's summary land back in this conversation. An unbound run's summary is silently
 * dropped, which is the failure this change exists to remove, so the id is passed explicitly rather
 * than recovered later from ambient state.
 *
 * ## Why the binding is resolved here
 *
 * [binding] comes from [com.muyuchat.mca.agent.inference.ChatAgentModelBinding], which maps the
 * conversation's selected model (local engine or cloud record) onto the agent contract. Resolving it in
 * the caller keeps this function a pure "create the task" step and makes the model decision testable on
 * its own.
 */
internal suspend fun MainViewModel.submitAgentTurn(
    input: String,
    sessionId: String?,
    displayTitle: String,
    binding: AgentModelBinding?,
    history: List<ChatMessage> = emptyList(),
    seedFileName: String = "chat-history.txt",
    turnCommandNonce: String = java.util.UUID.randomUUID().toString(),
    unresolvedModelReason: String? = null,
    images: List<com.muyuchat.core.engine.ChatImageAttachment> = emptyList(),
    expectedRun: String?,
    onTaskCreatedAccepted: (suspend () -> Unit)? = null,
    onLocalL0Answer: (suspend (answer: String) -> Unit)? = null
): AgentTurnSubmission {
    val goal = input.trim()
    if (goal.isEmpty()) return AgentTurnSubmission(failure = null)

    when (AgentLiveController.steerChat(sessionId, goal, images.isNotEmpty(), expectedRun)) {
        Steering.OTHER_CHAT -> Unit
        Steering.CHANGED -> return AgentTurnSubmission("任务状态已改变，请确认后重发。")
        Steering.ACCEPTED -> {
            onTaskCreatedAccepted?.invoke()
            return AgentTurnSubmission()
        }
        Steering.ATTACHMENT -> return AgentTurnSubmission("实时插话仅支持文字，请移除图片或等待任务结束。")
        Steering.STOPPING -> return AgentTurnSubmission("任务正在停止，请稍后重试。")
        Steering.FULL -> return AgentTurnSubmission("插话队列已满，请稍后重试。")
        Steering.INVALID -> return AgentTurnSubmission("插话内容不能为空或超过 2000 字。")
        Steering.UNAVAILABLE -> return AgentTurnSubmission("插话通道暂不可用，请稍后重试。")
    }

    // ISS-V26-18: PAUSED runs are removed from registeredTargets, so steerChat returns OTHER_CHAT.
    // Route plain-text follow-ups in that session onto the paused run's durable interjection store
    // instead of spawning a new RUNNING run that hides the Continue button.
    if (images.isEmpty() && !sessionId.isNullOrBlank()) {
        val pausedCandidateId = expectedRun
            ?: liveAgentRunFor(sessionId)
            ?: recoverLiveAgentRunFor(sessionId)
        val pausedRun = pausedCandidateId?.let { runId ->
            runCatching {
                agentWorkspacePorts.runtime.queries.observeRun(runId).first()?.run
            }.getOrNull()
        }
        if (pausedRun != null && pausedRun.state == com.muyuchat.core.agent.contract.AgentRunState.PAUSED) {
            val cmdId = "paused-steer-$turnCommandNonce"
            return when (
                val enqueued = agentWorkspacePorts.runtime.offerPausedInterjection(
                    runId = pausedRun.runId,
                    commandId = cmdId,
                    text = goal,
                    chatSessionId = sessionId
                )
            ) {
                is com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Accepted -> {
                    AgentLiveController.reportSteeringOutcome(
                        runId = pausedRun.runId,
                        commandId = cmdId,
                        status = com.muyuchat.mca.agent.live.SteeringReceiptStatus.QUEUED,
                        detail = "paused_queued"
                    )
                    onTaskCreatedAccepted?.invoke()
                    AgentTurnSubmission()
                }
                is com.muyuchat.core.agent.runtime.run.AgentInterjectionEnqueue.Rejected -> {
                    val msg = when (enqueued.reason) {
                        com.muyuchat.core.agent.runtime.run.AgentInterjectionRejectionReason.QUEUE_FULL ->
                            "插话队列已满，请稍后重试。"
                        com.muyuchat.core.agent.runtime.run.AgentInterjectionRejectionReason.PERSISTENCE_FAILED ->
                            "插话保存失败，请稍后重试。"
                        else -> "已暂停任务暂时无法接收补充指令，请点击「继续」或「停止」。"
                    }
                    AgentTurnSubmission(failure = msg)
                }
            }
        }
    }

    val routeStartNanos = System.nanoTime()
    val surfacePref = if (com.muyuchat.mca.agent.live.AgentLiveConfig.settings.value.preferVirtualScreen) {
        com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference.VIRTUAL_SCREEN
    } else {
        com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference.MAIN_SCREEN
    }
    val selectedTemplateId = runCatching { agentWorkspacePorts.selectedTemplateId() }.getOrNull()
    val routeDecision = com.muyuchat.mca.agent.kernel.AgentKernelOperators.routeTask(
        com.muyuchat.mca.agent.routing.AgentRouteInput(
            goal = goal,
            hasAttachments = images.isNotEmpty(),
            isActiveInterjection = false,
            hasPendingQuestion = false,
            selectedTemplateId = selectedTemplateId,
            explicitSurface = if (com.muyuchat.mca.agent.projection.AgentClockQuery.matches(goal)) {
                null
            } else if (surfacePref == com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference.VIRTUAL_SCREEN) {
                "virtual_screen"
            } else {
                "main_screen"
            },
            availableToolKeys = setOf("device.info", "device.status", "device.screen", "device.virtual_screen", "workspace.read_text", "workspace.list", "workspace.search_text"),
            modelSupportsVision = binding != null && agentBindingAcceptsImages(binding),
            offlineForced = binding != null && !binding.isCloud,
            isCloud = binding != null && binding.isCloud
        )
    )
    val routeMicros = (System.nanoTime() - routeStartNanos) / 1_000L
    android.util.Log.i(
        "MCA-ROUTE",
        "tier=${routeDecision.tier} reason=${routeDecision.reason} clock=${routeDecision.clockMatched} latencyUs=$routeMicros"
    )

    if (binding == null) {
        if (images.isEmpty() && selectedTemplateId.isNullOrBlank() && onLocalL0Answer != null) {
            val localPlan = com.muyuchat.mca.agent.routing.AgentDirectExecutionPlanner.plan(
                goal = goal,
                decision = routeDecision,
                availableToolKeys = emptySet(),
                hasAttachments = false,
                selectedTemplateId = null
            )
            if (localPlan is com.muyuchat.mca.agent.routing.DirectExecutionPlan.LocalAnswer) {
                android.util.Log.i(
                    "MCA-ROUTE-DIRECT",
                    "hit tier=L0 reason=${localPlan.reason} llm_calls=0 no_model=true"
                )
                onTaskCreatedAccepted?.invoke()
                onLocalL0Answer.invoke(localPlan.answer)
                return AgentTurnSubmission(failure = null, runId = null)
            }
        }
        return AgentTurnSubmission(
            failure = unresolvedModelReason
                ?: ("请先选择一个可用于 Agent 的模型。" + NO_AGENT_MODEL_HINT)
        )
    }
    val turnKey = stableAgentTurnId(goal, sessionId.orEmpty(), turnCommandNonce)
    val command = CreateAgentTask(
        commandId = "chat-agent-$turnKey",
        goal = goal,
        displayTitle = displayTitle.take(MAX_AGENT_TITLE_CHARS),
        modelBinding = if (images.isEmpty()) binding else binding.copy(
            capabilityEvidenceVersion = com.muyuchat.mca.agent.data.AGENT_LOCAL_IMAGES
        ),
        // The policy default is LOCAL_ONLY/offlineForced, which is right for the standalone Agent page
        // and wrong here: this turn uses the conversation's own model, and a cloud model cannot run
        // offline. The invariant in AgentRunPolicy requires the two to move together.
        policy = AgentRunPolicy(
            networkPolicy = if (binding.isCloud) {
                AgentNetworkPolicy.NETWORK_ENABLED
            } else {
                AgentNetworkPolicy.LOCAL_ONLY
            },
            offlineForced = !binding.isCloud
        ),
        // 视觉 run 申请更大的工具结果预算：截图是几十 KB 量级的图片，16 KiB 顶不住，
        // 图片会被整段丢弃、模型只能读文字层（真机实测过）。支持视觉的云端与本地模型均启用。
        budget = if (agentBindingAcceptsImages(binding)) {
            AgentBudget(
                toolResultToModelBytes =
                    com.muyuchat.core.agent.contract.AgentContract
                        .MAX_TOOL_RESULT_TO_MODEL_BYTES_WITH_IMAGES
            )
        } else {
            AgentBudget()
        },
        chatSessionId = sessionId
    )
    // The history travels beside the goal, not inside it: the goal is capped at 8 KiB and the runtime
    // has no context channel. The seed is written only after the task exists, because a workspace path
    // needs a task id.
    val temporary = mutableListOf<java.io.File>()
    val created = try {
        if (images.isNotEmpty()) {
            require(!binding.isCloud && images.size <= MAX_CHAT_IMAGES_PER_MESSAGE)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                images.forEach { it.compressedForLocalVision(visionAttachmentPort, temporary) }
            }
        }
        agentWorkspacePorts.runtime.createTaskFromConversation(
            command = command,
            history = history,
            seedFileName = seedFileName,
            localImages = temporary,
            clockRouteMatched = routeDecision.tier == com.muyuchat.mca.agent.routing.RouteTier.L0_DETERMINISTIC &&
                routeDecision.clockMatched,
            routeDecision = routeDecision,
            selectedTemplateId = selectedTemplateId
        )
    } finally {
        temporary.forEach { it.delete() }
    }
    if (created is AgentCommandResult.Rejected) {
        // 不直接把 `safeMessage` 抛给用户：那是内部措辞（英文 + 命令 id），
        // 真机上曾把 "command chat-agent-… was already applied with different content" 原样念给用户。
        return AgentTurnSubmission(
            failure = com.muyuchat.mca.agent.projection.AgentCommandFailureText.of(created.error)
        )
    }
    created as AgentCommandResult.Accepted

    // `CreateAgentTask` deliberately does not start a run (its contract says so), so a created task
    // sits idle until this second command. Without it the user's turn is accepted into the database
    // and nothing ever happens — the exact failure seen on device.
    val receipt = created.creationReceipt
        ?: return AgentTurnSubmission(
            failure = "Agent 任务已创建，但拿不到任务锚点，无法启动执行。"
        )
    val templateSuggestion = when (selectedTemplateId) {
        "BATTERY" -> com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference.VIRTUAL_SCREEN
        "PARCELS" -> com.muyuchat.mca.agent.live.AgentExecutionSurfacePreference.VIRTUAL_SCREEN
        "FILES" -> null
        else -> null
    }
    agentWorkspacePorts.runtime.freezeTaskPolicy(
        taskId = receipt.taskId,
        policy = com.muyuchat.mca.agent.live.AgentFastGuiPolicy.freezeForTask(
            explicitUserChoice = surfacePref,
            templateSuggestion = templateSuggestion,
            frozenAtMillis = System.currentTimeMillis()
        )
    )
    onTaskCreatedAccepted?.invoke()
    return when (
        val started = agentWorkspacePorts.runtime.startRun(
            StartAgentRun(
                commandId = "chat-agent-start-$turnKey",
                taskId = receipt.taskId,
                expectedTaskRevision = receipt.appliedRevision
            )
        )
    ) {
        // The run id is what the transcript needs to show the turn working; without it the chat is
        // silent until the summary lands, which reads as a frozen screen.
        is AgentCommandResult.Accepted -> AgentTurnSubmission(
            failure = null,
            runId = started.runId
        )

        is AgentCommandResult.Rejected -> AgentTurnSubmission(
            failure = com.muyuchat.mca.agent.projection.AgentCommandFailureText.of(started.error)
        )
    }
}

/**
 * Outcome of handing one chat turn to the agent.
 *
 * [runId] is null when the turn never started (a rejection or a blank input); [failure] is null when
 * it did. Both null means "nothing to do" — a blank input.
 */
internal data class AgentTurnSubmission(
    val failure: String? = null,
    val runId: String? = null
)

/**
 * Deterministic command id for one (input, session) pair.
 *
 * The command id is the runtime's idempotency key, so retrying the same send must not create a second
 * task. Hashing rather than counting means a process restart re-derives the same id from the same input,
 * which is what makes a retried send safe after a crash.
 */
internal fun stableAgentTurnId(
    goal: String,
    sessionId: String,
    turnNonce: String = ""
): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest("$sessionId\u0000$goal\u0000$turnNonce".toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { byte -> "%02x".format(byte) }.take(24)
}

internal const val MAX_AGENT_TITLE_CHARS = 60

/** Narrows a model-selection failure to the one action that fixes it. */
internal const val NO_AGENT_MODEL_HINT = "已加载的本地模型或已配置的云端对话模型都可以使用。"

/**
 * True when this binding targets a cloud provider.
 *
 * The agent contract has no is-cloud bit; the provider id is the only signal, and it is the same
 * `cloud:` prefix the model picker writes. A local engine id never starts with that prefix, so the
 * test is exact rather than heuristic.
 */
internal val AgentModelBinding.isCloud: Boolean
    get() = providerId.startsWith("cloud:")

/**
 * 当前云端模型是否接受图片。
 *
 * 与 `AndroidAgentScreenPort.modelAcceptsImages` 读的是**同一份**配置
 * （`CloudApiStore.supportsVision`），保证"给预算"和"产图"两个判断不会互相矛盾 ——
 * 那种矛盾的表现是：预算给了但没图，或者有图但预算装不下。
 */
internal fun MainViewModel.cloudModelAcceptsImages(): Boolean =
    runCatching { cloudApiStore.load().supportsVision }.getOrDefault(false)

/**
 * Checks whether the resolved Agent model binding (either a configured cloud record or the loaded
 * local multimodal engine) accepts screen-capture images so the run gets the 64 KiB tool budget.
 */
internal suspend fun MainViewModel.agentBindingAcceptsImages(binding: AgentModelBinding): Boolean =
    if (binding.isCloud) {
        val recordId = com.muyuchat.mca.agent.inference.cloudModelRecordId(binding.providerId)
        runCatching {
            com.muyuchat.mca.agent.inference.AgentRunVisionSupport.recordSupportsVision(
                records = cloudApiStore.loadModels(),
                fallbackStoreSupportsVision = cloudApiStore.load().supportsVision,
                recordId = recordId
            )
        }.getOrDefault(false)
    } else {
        runCatching { isLocalVisionRunnerAvailable(visionAttachmentPort) }.getOrDefault(false)
    }
