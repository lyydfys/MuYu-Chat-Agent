package com.muyuchat.mca.agent.composition

import com.muyuchat.core.agent.contract.AgentApproval
import com.muyuchat.core.agent.contract.AgentApprovalStatus
import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentModelBinding
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentPauseReason
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentRunPolicy
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentSpentBudget
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentTaskLifecycle
import com.muyuchat.core.agent.contract.AgentToolCatalog
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.runtime.journal.AgentFrozenInvocation
import com.muyuchat.core.agent.runtime.journal.AgentToolScope
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.core.agent.runtime.run.AgentBudgetPolicy
import com.muyuchat.core.agent.runtime.run.AgentDeviceResourceKeyResolver
import com.muyuchat.core.agent.runtime.run.AgentDirectExecutionContext
import com.muyuchat.core.agent.runtime.run.AgentDirectExecutionOutcome
import com.muyuchat.core.agent.runtime.run.AgentFrozenCommandDecision
import com.muyuchat.core.agent.runtime.run.AgentFrozenCommandHook
import com.muyuchat.core.agent.runtime.run.AgentInterjectionQueues
import com.muyuchat.core.agent.runtime.run.AgentLoopGuiGuard
import com.muyuchat.core.agent.runtime.run.AgentLoopResult
import com.muyuchat.core.agent.runtime.run.AgentRunEventWriter
import com.muyuchat.core.agent.runtime.run.AgentUnifiedDispatchGuard
import com.muyuchat.core.agent.runtime.run.GUI_DUPLICATE_SIDE_EFFECT_BLOCKED_ERROR_CODE
import com.muyuchat.core.agent.runtime.run.ManualAgentMonotonicClock
import com.muyuchat.core.agent.runtime.run.SequentialAgentIdGenerator
import com.muyuchat.core.agent.runtime.run.UnifiedDispatchBlockReason
import com.muyuchat.core.agent.runtime.run.UnifiedPreDispatchDecision
import com.muyuchat.core.agent.runtime.run.UnifiedPreDispatchRequest
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.mca.agent.gui.AgentGuiPathCache
import com.muyuchat.mca.agent.gui.GuiActionKind
import com.muyuchat.mca.agent.gui.GuiObservationSnapshot
import com.muyuchat.mca.agent.gui.GuiPostcondition
import com.muyuchat.mca.agent.gui.GuiRecoveryStrategy
import com.muyuchat.mca.agent.gui.GuiSubGoal
import com.muyuchat.mca.agent.gui.GuiTaskPlan
import com.muyuchat.mca.agent.routing.DirectExecutionPlan
import com.muyuchat.mca.agent.tools.AgentScreenTool
import com.muyuchat.mca.agent.tools.AgentVirtualScreenTool
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies P0-2 budget accounting consistency (exact `toolInvocations` / `modelAttempts` /
 * `protocolRepairs` separation and zero `modelAttempts` leakage into `repairsUsed`) and P0-3
 * semantic side-effect enforcement across L1 (`DirectExecutionSingleTool`) and L2
 * (`DirectExecutionGuiPlan`).
 */
class DirectExecutionBudgetTest {

    private val codec = StrictAgentJsonCodec()
    private val validator = SupportedToolSchemaValidator()

    private class Harness(
        val journal: InMemoryAgentJournal,
        val ctx: AgentDirectExecutionContext,
        val queues: AgentInterjectionQueues
    )

    private suspend fun buildHarness(
        initialSpent: AgentSpentBudget = AgentSpentBudget(),
        budget: AgentBudget = AgentBudget(modelAttempts = 10, toolInvocations = 16, protocolRepairs = 1),
        execHandler: suspend (FrozenToolCommand, AgentToolContext) -> AgentToolResult,
        waitApprovalOn: (FrozenToolCommand) -> Boolean = { false },
        virtualExecHandler: (suspend (FrozenToolCommand, AgentToolContext) -> AgentToolResult)? = null
    ): Harness {
        val journal = InMemoryAgentJournal()
        val clock = ManualAgentMonotonicClock(1_000_000L)
        val ids = SequentialAgentIdGenerator("btest")
        val queues = AgentInterjectionQueues(wallClockMillis = { 10_000L })
        val guiGuard = AgentLoopGuiGuard(codec)
        val dispatchGuard = AgentUnifiedDispatchGuard(queues, guiGuard, codec)
        val task = AgentTask(
            taskId = "task-budget",
            workspaceId = "ws-1",
            goal = "Verify budget and side-effect safety",
            lifecycle = AgentTaskLifecycle.ACTIVE,
            createdAtMillis = 10_000L,
            updatedAtMillis = 10_000L,
            displayStatus = AgentDisplayStatus.IDLE,
            lastRunId = null,
            revision = 0L
        )
        journal.commit(CreateTaskTransition(commandId = ids.nextId("cmd"), task = task))
        val run = AgentRun(
            runId = "run-budget",
            taskId = task.taskId,
            runOrdinal = 1L,
            state = AgentRunState.RUNNING,
            reason = AgentPauseReason.NONE,
            epoch = 1L,
            modelBinding = AgentModelBinding(
                providerId = "local",
                modelId = "fixture-model",
                runtime = "MNN_CPU",
                assetFingerprint = "sha256:fixture",
                protocolMode = AgentProtocolMode.PROMPTED_V1,
                modelDisplayName = "Fixture Model",
                contextWindowTokens = 8_192
            ),
            policy = AgentRunPolicy(),
            budget = budget,
            spentBudget = initialSpent,
            lastSequence = 0L,
            revision = 1L,
            createdAtMillis = 10_000L,
            updatedAtMillis = 10_000L
        )
        journal.commit(
            CreateRunTransition(
                commandId = ids.nextId("cmd"),
                run = run,
                taskRevision = task.revision,
                taskDisplay = AgentDisplayStatus.RUNNING
            )
        )
        val screenExec = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = AgentScreenTool.DESCRIPTOR
            override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult =
                execHandler(command, context)
        }
        val virtualExec = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = AgentVirtualScreenTool.DESCRIPTOR
            override suspend fun execute(command: FrozenToolCommand, context: AgentToolContext): AgentToolResult =
                virtualExecHandler?.invoke(command, context)
                    ?: AgentToolResult(
                        status = AgentToolResultStatus.SUCCEEDED,
                        summary = "virtual ok",
                        dataJson = envelope("""{"guiOutcome":"SATISFIED","pageSignature":"v-1"}""")
                    )
        }
        val catalog = object : AgentToolCatalog {
            override fun find(toolKey: String): AgentToolExecutor? = when (toolKey) {
                AgentScreenTool.TOOL_KEY -> screenExec
                AgentVirtualScreenTool.TOOL_KEY -> virtualExec
                else -> null
            }
            override fun snapshot(): List<AgentToolDescriptor> =
                listOf(screenExec.descriptor, virtualExec.descriptor)
        }
        val hook = AgentFrozenCommandHook { req ->
            val command = FrozenToolCommand(
                invocationId = req.invocationId,
                runId = req.run.runId,
                stepId = req.stepId,
                callOrdinal = req.callOrdinal,
                toolKey = req.descriptor.toolKey,
                toolVersion = req.descriptor.version,
                schemaHash = req.descriptor.schemaHash,
                normalizedArgumentsJson = req.normalizedArgumentsJson,
                argumentsHash = req.argumentsHash,
                resourceFingerprint = "device:screen",
                runEpoch = req.run.epoch,
                policyVersion = req.run.policy.policyVersion,
                expiresAtMillis = 9_000_000L,
                providerCallId = req.providerCallId
            )
            journal.recordFrozen(
                AgentFrozenInvocation(
                    command = command,
                    descriptor = req.descriptor,
                    scope = AgentToolScope(
                        taskRoot = "${req.task.workspaceId}/tasks/${req.task.taskId}",
                        logicalPaths = listOf("screen"),
                        expectedOldHash = null,
                        networkDestinations = emptyList()
                    ),
                    recordedAtMillis = 10_000L
                )
            )
            if (waitApprovalOn(command)) {
                AgentFrozenCommandDecision.WaitingApproval(
                    command = command,
                    approval = AgentApproval(
                        approvalId = ids.nextId("appr"),
                        invocationId = command.invocationId,
                        principal = "user",
                        argumentsHash = command.argumentsHash,
                        toolSchemaHash = command.schemaHash,
                        resourceFingerprint = command.resourceFingerprint,
                        policyVersion = command.policyVersion,
                        runEpoch = command.runEpoch,
                        expiresAtMillis = 9_000_000L,
                        status = AgentApprovalStatus.PENDING,
                        createdAtMillis = 10_000L
                    )
                )
            } else {
                AgentFrozenCommandDecision.ReadyToExecute(command)
            }
        }
        val eventWriter = AgentRunEventWriter(journal, clock, ids, wallClockMillis = { 10_000L })
        val ctx = AgentDirectExecutionContext(
            run = run,
            task = task,
            catalog = catalog,
            spent = initialSpent,
            resume = null,
            progress = AgentModelProgressSink { },
            emitEvent = { r, type, summary, cause -> eventWriter.append(r, type, summary, cause) },
            toolLedger = journal,
            commandHook = hook,
            budgetPolicy = AgentBudgetPolicy(clock),
            schemaValidator = validator,
            ids = ids,
            clock = clock,
            wallClockMillis = { 10_000L },
            deviceResourceKeys = AgentDeviceResourceKeyResolver.DEFAULT,
            codec = codec,
            journal = journal,
            interjectionQueues = queues,
            guiGuard = guiGuard,
            dispatchGuard = dispatchGuard
        )
        return Harness(journal, ctx, queues)
    }

    private fun envelope(dataInnerJson: String): String =
        """{"schemaVersion":1,"ok":true,"data":$dataInnerJson}"""

    private fun node(index: Int, text: String, y: Int = 100): A11yNode = A11yNode(
        index = index,
        depth = 1,
        text = text,
        desc = "",
        cls = "android.widget.TextView",
        rect = A11yRect(10, y, 200, 60),
        clickable = true,
        input = false,
        checked = false,
        selected = false,
        scrollable = false,
        password = false,
        redacted = false,
        ref = A11yNodeRef(generation = 1L, index = index)
    )

    private fun singleToolPlan(args: String = """{"action":"read"}"""): DirectExecutionPlan.SingleTool =
        DirectExecutionPlan.SingleTool(
            reason = "test_l1",
            toolKey = AgentScreenTool.TOOL_KEY,
            argumentsJson = args,
            expectedOutcome = "screen_read",
            formatSuccess = { summary, _ -> summary }
        )

    private fun twoStepPlan(): GuiTaskPlan = GuiTaskPlan(
        skillId = "test_skill",
        goal = "observe then back",
        subGoals = listOf(
            GuiSubGoal(
                id = "sg1",
                title = "Observe",
                actionKind = GuiActionKind.ObserveScreen,
                postcondition = GuiPostcondition.ToolSucceeded,
                expectedEvidence = "screen observed"
            ),
            GuiSubGoal(
                id = "sg2",
                title = "Back",
                actionKind = GuiActionKind.NavigateBack,
                postcondition = GuiPostcondition.ToolSucceeded,
                expectedEvidence = "navigated back"
            )
        )
    )

    // --- L1 DirectExecutionSingleTool budget preservation ---

    @Test
    fun l1CompletedFailedPausedNeedsReviewWaitingAndEscalatePreserveExactBudget() = runTest {
        val base = AgentSpentBudget(modelAttempts = 2, toolInvocations = 5, protocolRepairs = 0)

        // Completed
        val hOk = buildHarness(initialSpent = base, execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ok", envelope("""{"guiOutcome":"SATISFIED"}"""))
        })
        val completed = (DirectExecutionSingleTool.run(hOk.ctx, singleToolPlan()) as AgentDirectExecutionOutcome.Terminal)
            .result as AgentLoopResult.Completed
        assertEquals(6, completed.run.spentBudget.toolInvocations)
        assertEquals(2, completed.run.spentBudget.modelAttempts)
        assertEquals(0, completed.transcript.repairsUsed)

        // Failed
        val hFail = buildHarness(initialSpent = base, execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.FAILED, "disabled", errorCode = "SCREEN_SERVICE_DISABLED")
        })
        val failed = (DirectExecutionSingleTool.run(hFail.ctx, singleToolPlan()) as AgentDirectExecutionOutcome.Terminal)
            .result as AgentLoopResult.Failed
        assertEquals(6, failed.run.spentBudget.toolInvocations)
        assertEquals(2, failed.run.spentBudget.modelAttempts)
        assertEquals(0, failed.transcript.repairsUsed)

        // Paused (TAKEOVER_REQUIRED)
        val hPause = buildHarness(initialSpent = base, execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.SUCCEEDED, "takeover", envelope("""{"guiOutcome":"TAKEOVER_REQUIRED"}"""))
        })
        val paused = (DirectExecutionSingleTool.run(hPause.ctx, singleToolPlan()) as AgentDirectExecutionOutcome.Terminal)
            .result as AgentLoopResult.Paused
        assertEquals(6, paused.run.spentBudget.toolInvocations)
        assertEquals(2, paused.run.spentBudget.modelAttempts)
        assertEquals(0, paused.transcript.repairsUsed)

        // NeedsReview (UNKNOWN_SIDE_EFFECT)
        val hReview = buildHarness(initialSpent = base, execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.UNKNOWN, "unknown", possibleSideEffects = true)
        })
        val review = (DirectExecutionSingleTool.run(hReview.ctx, singleToolPlan()) as AgentDirectExecutionOutcome.Terminal)
            .result as AgentLoopResult.NeedsReview
        assertEquals(6, review.run.spentBudget.toolInvocations)
        assertEquals(2, review.run.spentBudget.modelAttempts)
        assertEquals(0, review.transcript.repairsUsed)

        // WaitingApproval (no tool executed -> preserves ctx.spent)
        val hWait = buildHarness(
            initialSpent = base,
            execHandler = { _, _ -> error("must not execute") },
            waitApprovalOn = { true }
        )
        val waiting = (DirectExecutionSingleTool.run(hWait.ctx, singleToolPlan()) as AgentDirectExecutionOutcome.Terminal)
            .result as AgentLoopResult.WaitingApproval
        assertEquals(5, waiting.run.spentBudget.toolInvocations)
        assertEquals(2, waiting.run.spentBudget.modelAttempts)
        assertEquals(0, waiting.transcript.repairsUsed)

        // EscalateToModel (UNSATISFIED)
        val hEsc = buildHarness(initialSpent = base, execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.SUCCEEDED, "unsat", envelope("""{"guiOutcome":"UNSATISFIED"}"""))
        })
        val escalated = DirectExecutionSingleTool.run(hEsc.ctx, singleToolPlan()) as AgentDirectExecutionOutcome.EscalateToModel
        assertEquals(6, escalated.handoff.spent.toolInvocations)
        assertEquals(6, escalated.handoff.run.spentBudget.toolInvocations)
        assertEquals(2, escalated.handoff.spent.modelAttempts)
        assertEquals(2, escalated.handoff.run.spentBudget.modelAttempts)
        assertEquals(0, escalated.handoff.repairsUsed)
    }

    // --- L2 DirectExecutionGuiPlan budget preservation & transcript repairsUsed separation ---

    @Test
    fun l2AllBranchesPreserveToolInvocationsAndNeverMixModelAttemptsIntoRepairsUsed() = runTest {
        val base = AgentSpentBudget(modelAttempts = 2, toolInvocations = 4, protocolRepairs = 0)
        val okObs = GuiObservationSnapshot(
            sessionKey = "run-budget",
            packageName = "com.android.settings",
            generation = 1L,
            nodes = listOf(node(0, "显示与亮度")),
            rawText = "显示与亮度",
            pageSignature = "settings-home"
        )

        // Completed: 4 + 2 steps = 6 toolInvocations, modelAttempts = 2, repairsUsed = 0.
        val hOk = buildHarness(initialSpent = base, execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ok", envelope("""{"guiOutcome":"SATISFIED","text":"显示与亮度","pageSignature":"settings-home"}"""))
        })
        val completed = (DirectExecutionGuiPlan.run(hOk.ctx, hOk.ctx.run, base, twoStepPlan(), AgentGuiPathCache(), { okObs })
            as AgentDirectExecutionOutcome.Terminal).result as AgentLoopResult.Completed
        assertEquals(6, completed.run.spentBudget.toolInvocations)
        assertEquals(2, completed.run.spentBudget.modelAttempts)
        assertEquals(0, completed.transcript.repairsUsed)

        // Paused (TARGET_AMBIGUOUS on step 1 -> 5 toolInvocations, modelAttempts = 2, repairsUsed = 0).
        val hPause = buildHarness(initialSpent = base, execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ambig", envelope("""{"guiOutcome":"TARGET_AMBIGUOUS","pageSignature":"settings-home"}"""))
        })
        val paused = (DirectExecutionGuiPlan.run(hPause.ctx, hPause.ctx.run, base, twoStepPlan(), AgentGuiPathCache(), { okObs })
            as AgentDirectExecutionOutcome.Terminal).result as AgentLoopResult.Paused
        assertEquals(5, paused.run.spentBudget.toolInvocations)
        assertEquals(2, paused.run.spentBudget.modelAttempts)
        assertEquals(0, paused.transcript.repairsUsed)

        // Failed
        val hFail = buildHarness(initialSpent = base, execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.FAILED, "disabled", errorCode = "SCREEN_SERVICE_DISABLED")
        })
        val failed = (DirectExecutionGuiPlan.run(hFail.ctx, hFail.ctx.run, base, twoStepPlan(), AgentGuiPathCache(), { okObs })
            as AgentDirectExecutionOutcome.Terminal).result as AgentLoopResult.Failed
        assertEquals(5, failed.run.spentBudget.toolInvocations)
        assertEquals(2, failed.run.spentBudget.modelAttempts)
        assertEquals(0, failed.transcript.repairsUsed)

        // NeedsReview
        val hReview = buildHarness(initialSpent = base, execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.UNKNOWN, "unknown", possibleSideEffects = true)
        })
        val review = (DirectExecutionGuiPlan.run(hReview.ctx, hReview.ctx.run, base, twoStepPlan(), AgentGuiPathCache(), { okObs })
            as AgentDirectExecutionOutcome.Terminal).result as AgentLoopResult.NeedsReview
        assertEquals(5, review.run.spentBudget.toolInvocations)
        assertEquals(2, review.run.spentBudget.modelAttempts)
        assertEquals(0, review.transcript.repairsUsed)

        // WaitingApproval on step 2 (step 1 already charged -> 5 toolInvocations, 2 transcript entries).
        var callCount = 0
        val hWait = buildHarness(
            initialSpent = base,
            execHandler = { _, _ ->
                callCount += 1
                AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ok", envelope("""{"guiOutcome":"SATISFIED","text":"ok","pageSignature":"settings-home"}"""))
            },
            waitApprovalOn = { it.normalizedArgumentsJson.contains("\"back\"") }
        )
        val waiting = (DirectExecutionGuiPlan.run(hWait.ctx, hWait.ctx.run, base, twoStepPlan(), AgentGuiPathCache(), { okObs })
            as AgentDirectExecutionOutcome.Terminal).result as AgentLoopResult.WaitingApproval
        assertEquals(1, callCount)
        assertEquals(5, waiting.run.spentBudget.toolInvocations)
        assertEquals(2, waiting.run.spentBudget.modelAttempts)
        assertEquals(0, waiting.transcript.repairsUsed)
        assertEquals(2, waiting.transcript.entries.size)

        // EscalateToModel (target_not_found on step 2)
        val missingPlan = GuiTaskPlan(
            skillId = "escalate_test",
            goal = "find missing control",
            subGoals = listOf(
                GuiSubGoal("sg1", "Observe", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs"),
                GuiSubGoal(
                    "sg2",
                    "Tap Missing",
                    GuiActionKind.TapTarget(listOf("完全不存在的按钮")),
                    postcondition = GuiPostcondition.ToolSucceeded,
                    expectedEvidence = "tapped",
                    recoveryStrategy = GuiRecoveryStrategy.ESCALATE_L3
                )
            )
        )
        val hEsc = buildHarness(initialSpent = base, execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ok", envelope("""{"guiOutcome":"SATISFIED","text":"显示与亮度","pageSignature":"settings-home"}"""))
        })
        val escalated = DirectExecutionGuiPlan.run(hEsc.ctx, hEsc.ctx.run, base, missingPlan, AgentGuiPathCache(), { okObs })
            as AgentDirectExecutionOutcome.EscalateToModel
        assertEquals(5, escalated.handoff.spent.toolInvocations)
        assertEquals(5, escalated.handoff.run.spentBudget.toolInvocations)
        assertEquals(2, escalated.handoff.spent.modelAttempts)
        assertEquals(2, escalated.handoff.run.spentBudget.modelAttempts)
        assertEquals(0, escalated.handoff.repairsUsed)

        // EscalateToModel via INTERJECTED after step 1
        lateinit var hIj: Harness
        hIj = buildHarness(initialSpent = base, execHandler = { _, _ ->
            hIj.queues.offerEntryWithMetadata("run-budget", "cmd-ij", "stop now", 10_001L, taskId = "task-budget")
            AgentToolResult(AgentToolResultStatus.SUCCEEDED, "ok", envelope("""{"guiOutcome":"SATISFIED","text":"ok","pageSignature":"settings-home"}"""))
        })
        val interjected = DirectExecutionGuiPlan.run(hIj.ctx, hIj.ctx.run, base, twoStepPlan(), AgentGuiPathCache(), { okObs })
            as AgentDirectExecutionOutcome.EscalateToModel
        assertEquals("l2_interjected", interjected.handoff.reason)
        assertEquals(5, interjected.handoff.spent.toolInvocations)
        assertEquals(5, interjected.handoff.run.spentBudget.toolInvocations)
        assertEquals(2, interjected.handoff.spent.modelAttempts)
        assertEquals(2, interjected.handoff.run.spentBudget.modelAttempts)
        assertEquals(0, interjected.handoff.repairsUsed)
    }

    // --- L2 semantic side-effect enforcement ---

    @Test
    fun l2AllowsRepeatedReadScrollBackAndNavTapWhileBlockingDuplicateInputAndCommitTap() = runTest {
        val navObs = GuiObservationSnapshot(
            sessionKey = "run-budget",
            packageName = "com.android.settings",
            generation = 1L,
            nodes = listOf(node(0, "省电与电池")),
            rawText = "省电与电池",
            pageSignature = "settings-home"
        )
        val batteryObs = GuiObservationSnapshot(
            sessionKey = "run-budget",
            packageName = "com.miui.securitycenter",
            generation = 2L,
            nodes = listOf(node(0, "电池电量 85%")),
            rawText = "电池电量 85%",
            pageSignature = "battery-page"
        )
        var currentObs = navObs
        val hNav = buildHarness(execHandler = { cmd, _ ->
            if (cmd.normalizedArgumentsJson.contains("省电与电池")) {
                currentObs = batteryObs
                AgentToolResult(
                    AgentToolResultStatus.SUCCEEDED,
                    "tapped",
                    envelope("""{"guiOutcome":"SATISFIED","text":"电池电量 85%","pageSignature":"battery-page"}""")
                )
            } else {
                AgentToolResult(
                    AgentToolResultStatus.SUCCEEDED,
                    "ok",
                    envelope("""{"guiOutcome":"SATISFIED","text":"${currentObs.rawText}","pageSignature":"${currentObs.pageSignature}"}""")
                )
            }
        })
        val repeatReadAndNavPlan = GuiTaskPlan(
            skillId = "repeat_nav",
            goal = "repeat read scroll back and tap battery",
            subGoals = listOf(
                GuiSubGoal("o1", "Read 1", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok"),
                GuiSubGoal("s1", "Scroll 1", GuiActionKind.Scroll(true), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok"),
                GuiSubGoal("b1", "Back 1", GuiActionKind.NavigateBack, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok"),
                GuiSubGoal("o2", "Read 2", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok"),
                GuiSubGoal("s2", "Scroll 2", GuiActionKind.Scroll(true), postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok"),
                GuiSubGoal("b2", "Back 2", GuiActionKind.NavigateBack, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "ok"),
                GuiSubGoal("t1", "Tap Battery", GuiActionKind.TapTarget(listOf("省电与电池")), postcondition = GuiPostcondition.BatteryPageReached(), expectedEvidence = "battery")
            )
        )
        val navOutcome = DirectExecutionGuiPlan.run(
            ctx = hNav.ctx,
            initialRun = hNav.ctx.run,
            initialSpent = AgentSpentBudget(),
            plan = repeatReadAndNavPlan,
            pathCache = AgentGuiPathCache(),
            screenSnapshotProvider = { currentObs }
        )
        assertTrue("Expected Completed, got $navOutcome", navOutcome is AgentDirectExecutionOutcome.Terminal && navOutcome.result is AgentLoopResult.Completed)
        val navCompleted = (navOutcome as AgentDirectExecutionOutcome.Terminal).result as AgentLoopResult.Completed
        assertEquals(7, navCompleted.run.spentBudget.toolInvocations)

        // Duplicate `input` on same page must be blocked even when subGoal.isSideEffecting = false.
        val formObs = GuiObservationSnapshot(
            sessionKey = "run-budget",
            packageName = "com.example.form",
            generation = 1L,
            nodes = listOf(node(0, "确认提交")),
            rawText = "确认提交",
            pageSignature = "form-v1"
        )
        var inputExecCount = 0
        val hInput = buildHarness(execHandler = { cmd, _ ->
            if (cmd.normalizedArgumentsJson.contains("\"input\"")) inputExecCount += 1
            AgentToolResult(
                AgentToolResultStatus.SUCCEEDED,
                "ok",
                envelope("""{"guiOutcome":"SATISFIED","text":"确认提交","pageSignature":"form-v1"}""")
            )
        })
        val dupInputPlan = GuiTaskPlan(
            skillId = "dup_input",
            goal = "block duplicate input",
            subGoals = listOf(
                GuiSubGoal("o1", "Observe", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs"),
                GuiSubGoal("i1", "Input 1", GuiActionKind.InputText("hello"), isSideEffecting = false, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "typed"),
                GuiSubGoal("i2", "Input 2", GuiActionKind.InputText("hello"), isSideEffecting = false, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "typed")
            )
        )
        val inputOutcome = DirectExecutionGuiPlan.run(hInput.ctx, hInput.ctx.run, AgentSpentBudget(), dupInputPlan, AgentGuiPathCache(), { formObs })
        assertEquals(1, inputExecCount)
        val inputPaused = (inputOutcome as AgentDirectExecutionOutcome.Terminal).result as AgentLoopResult.Paused
        assertEquals(GUI_DUPLICATE_SIDE_EFFECT_BLOCKED_ERROR_CODE, inputPaused.error?.code)
        // ISS-V26-11: pre-dispatch blocked call is NOT executed and must not charge toolInvocations.
        assertEquals(2, inputPaused.run.spentBudget.toolInvocations)

        // Duplicate commit `tap "确认提交"` on same page must be blocked even when subGoal.isSideEffecting = false.
        var tapExecCount = 0
        val hTap = buildHarness(execHandler = { cmd, _ ->
            if (cmd.normalizedArgumentsJson.contains("\"tap\"")) tapExecCount += 1
            AgentToolResult(
                AgentToolResultStatus.SUCCEEDED,
                "ok",
                envelope("""{"guiOutcome":"SATISFIED","text":"确认提交","pageSignature":"form-v1"}""")
            )
        })
        val dupTapPlan = GuiTaskPlan(
            skillId = "dup_tap",
            goal = "block duplicate commit tap",
            subGoals = listOf(
                GuiSubGoal("o1", "Observe", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs"),
                GuiSubGoal("t1", "Tap 1", GuiActionKind.TapTarget(listOf("确认提交")), isSideEffecting = false, postcondition = GuiPostcondition.AnyTextPresent(listOf("确认提交")), expectedEvidence = "tapped"),
                GuiSubGoal("t2", "Tap 2", GuiActionKind.TapTarget(listOf("确认提交")), isSideEffecting = false, postcondition = GuiPostcondition.AnyTextPresent(listOf("确认提交")), expectedEvidence = "tapped")
            )
        )
        val tapOutcome = DirectExecutionGuiPlan.run(hTap.ctx, hTap.ctx.run, AgentSpentBudget(), dupTapPlan, AgentGuiPathCache(), { formObs })
        assertEquals(1, tapExecCount)
        val tapPaused = (tapOutcome as AgentDirectExecutionOutcome.Terminal).result as AgentLoopResult.Paused
        assertEquals(GUI_DUPLICATE_SIDE_EFFECT_BLOCKED_ERROR_CODE, tapPaused.error?.code)
        // ISS-V26-11: pre-dispatch blocked call is NOT executed and must not charge toolInvocations.
        assertEquals(2, tapPaused.run.spentBudget.toolInvocations)

        // L1 virtual screen key=ENTER is classified side-effecting and blocked on duplicate.
        val hKey = buildHarness(execHandler = { _, _ ->
            AgentToolResult(AgentToolResultStatus.SUCCEEDED, "unused")
        })
        // Seed pageSignature v-1 before the first dispatch so preDispatchPageSignature matches v-1.
        hKey.ctx.dispatchGuard.recordPostDispatch(
            runId = "run-budget",
            toolKey = AgentVirtualScreenTool.TOOL_KEY,
            normalizedArgumentsJson = """{"action":"see"}""",
            result = AgentToolResult(
                status = AgentToolResultStatus.SUCCEEDED,
                summary = "seen",
                dataJson = envelope("""{"guiOutcome":"SATISFIED","pageSignature":"v-1"}""")
            ),
            sideEffecting = false
        )
        val enterPlan = DirectExecutionPlan.SingleTool(
            reason = "test_enter",
            toolKey = AgentVirtualScreenTool.TOOL_KEY,
            argumentsJson = """{"action":"key","key":"ENTER"}""",
            expectedOutcome = "enter_pressed",
            formatSuccess = { s, _ -> s }
        )
        val firstKey = DirectExecutionSingleTool.run(hKey.ctx, enterPlan)
        assertTrue(firstKey is AgentDirectExecutionOutcome.Terminal && firstKey.result is AgentLoopResult.Completed)
        val firstCompleted = (firstKey as AgentDirectExecutionOutcome.Terminal).result as AgentLoopResult.Completed
        assertEquals(1, firstCompleted.run.spentBudget.toolInvocations)
        val dupGate = hKey.ctx.dispatchGuard.checkPreDispatch(
            UnifiedPreDispatchRequest(
                runId = firstCompleted.run.runId,
                taskId = hKey.ctx.task.taskId,
                expectedRevision = firstCompleted.run.revision,
                toolKey = AgentVirtualScreenTool.TOOL_KEY,
                normalizedArgumentsJson = """{"action":"key","key":"ENTER"}""",
                sideEffecting = true,
                expectedEpoch = firstCompleted.run.epoch
            ),
            readRun = { id -> hKey.journal.readRun(id)?.run }
        )
        assertTrue("Expected key=ENTER duplicate to be blocked, got $dupGate", dupGate is UnifiedPreDispatchDecision.Block)
        assertEquals(
            UnifiedDispatchBlockReason.DUPLICATE_SIDE_EFFECT,
            (dupGate as UnifiedPreDispatchDecision.Block).reason
        )
    }
}
