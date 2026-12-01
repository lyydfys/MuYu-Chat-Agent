package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentBudget
import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentToolCatalog
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.contract.ToolInvocationStatus
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationLedger
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationUpdate
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout

/**
 * Execution half of the single tool-invocation pipeline (N03 stage 4).
 *
 * The proposal/freeze pipeline decides *whether* a frozen command may run; this class owns the
 * *execution lifecycle*: run/epoch/policy/expiry checks, persisted-command binding, catalog schema
 * freshness, RUNNING CAS, `tool.started`, executor invocation, terminal settlement and `tool.result`.
 * It still does not append events itself: the caller passes one emit callback, so the run journal
 * keeps a single writer.
 *
 * The lifecycle is split so a read-only batch can overlap only the executor calls (N06):
 *  * [begin] performs every check and the RUNNING CAS, writes `tool.started`, and returns the
 *    executor plus its context; it never invokes the executor.
 *  * [invoke] calls the executor and maps a crash to a typed UNKNOWN result. It writes nothing.
 *  * [settle] commits the terminal ledger row and `tool.result`; callers must run it on the single
 *    writer (serially and in input ordinal order).
 * [execute] keeps the historical single-call behavior by composing the three stages.
 */
class AgentToolExecutionPipeline(
    private val toolLedger: AgentToolInvocationLedger,
    private val clock: AgentMonotonicClock,
    private val codec: StrictJsonCodec = StrictAgentJsonCodec(),
    private val catalog: AgentToolCatalog,
    /**
     * 设备资源互斥锁（同一个 App 的屏幕操作串行）。
     *
     * ## 为什么默认值是**进程级共享**实例，而不是每个管线一把
     *
     * 要保护的是"这台设备的屏幕"，它是**进程级**资源，不是某个管线、某个 run 或某个 owner 的。
     * 早先这里写的是 `AgentDeviceResourceLock()`，而三处生产构造（`AgentPromptedLoopCoordinator`、
     * `AgentToolBatchExecution`、`AgentToolCallHandling`）都在**每次调用时新建管线**——于是每次
     * 都拿到一把全新的空锁，谁也挡不住谁，互斥形同不存在。默认共享同一个实例让这一层自动成立，
     * 不必要求每个调用点记得传。
     *
     * 测试要验证互斥本身时仍可注入自己的实例，那个用例需要一个可观察的锁。
     */
    private val deviceResources: AgentDeviceResourceLock = SHARED_DEVICE_RESOURCES,
    /**
     * 哪些工具键参与屏幕资源互斥。
     *
     * 默认 [AgentDeviceResourceKeyResolver.DEFAULT]（**空集合**，即不锁）。运行时不认识 app 的
     * 工具名，所以这是一个可注入的策略：真正的启用（`setOf(AgentScreenTool.TOOL_KEY)`）发生在
     * app 组合根，测试则可以传入自己的键集来验证互斥本身。
     */
    private val deviceResourceKeys: AgentDeviceResourceKeyResolver =
        AgentDeviceResourceKeyResolver.DEFAULT,
    /** 落库时间戳用的墙钟；`clock` 是单调钟，只用于超时。默认取 [clock] 保持测试取值不变。 */
    private val wallClockMillis: () -> Long = { clock.nowMillis() }
) {

    /** Outcome of the pre-execution stage: either the run may invoke the executor, or it is refused. */
    sealed interface Begin {
        data class Started(
            val run: AgentRun,
            val command: FrozenToolCommand,
            val executor: AgentToolExecutor,
            val context: AgentToolContext
        ) : Begin

        data class Refused(val outcome: AgentToolExecutionOutcome) : Begin
    }

    suspend fun execute(
        authorization: AuthorizedToolCommand,
        run: AgentRun,
        task: AgentTask,
        stepIndex: Int,
        emit: suspend (AgentRun, String, String?, String?) -> AgentRun,
        readRun: suspend (String) -> AgentRun?
    ): AgentToolExecutionOutcome {
        val began = begin(authorization, run, task, stepIndex, emit, readRun)
        if (began is Begin.Refused) return began.outcome
        val started = began as Begin.Started

        // 设备资源互斥：同一个 App 的屏幕操作串行化，避免两个并发工具互相打断对方。
        //
        // 拿不到锁时**不执行**工具，按 NOT_EXECUTED 结算（没有副作用，安全）；是否转
        // WAITING_RESOURCE 由上层决定。为什么不在这里排队等待：`invoke` 已经是"超时竞速"的
        // 结构，再叠一层阻塞等待会让停止路径变复杂，而"资源忙"本身就是可解释的终态。
        val resourceKey = deviceResourceKeys.resolve(
            started.command.toolKey,
            started.command.normalizedArgumentsJson
        )
        if (resourceKey != null) {
            // 锁的属主是**调用**（invocationId），不是 run。
            //
            // 用 runId 作属主会让同一 run 内的两个并发工具都命中"可重入"分支而全部放行——
            // 锁等于不存在（Round 23 的端到端测试正是这么抓出来的）。一个 run 内允许 ≤4 个
            // 工具重叠执行，所以并发调用必须彼此互斥；而同一调用不需要"重入"，
            // 重复释放由 release 的幂等性兜住。
            when (val acquire = deviceResources.acquire(resourceKey, started.command.invocationId)) {
                is AgentDeviceResourceLock.Acquire.Busy -> {
                    val busy = AgentToolResult(
                        status = AgentToolResultStatus.NOT_EXECUTED,
                        summary = "Resource is in use by another tool in the same app; nothing was done.",
                        errorCode = AgentErrorCodes.RESOURCE_BUSY
                    )
                    return settle(started, busy, started.run, emit, readRun)
                }
                // 拿到锁即执行；释放必须在 finally，含取消与异常路径。
                is AgentDeviceResourceLock.Acquire.Granted -> Unit
            }
        }
        try {
            // The run's own budget, not a constant: a policy may widen or tighten the tool deadline.
            val result = try {
                invoke(started, run.budget.toolTimeoutMillis)
            } catch (cancelled: CancellationException) {
                settleCancelled(started, started.run, emit)
                throw cancelled
            }
            return settle(started, result, started.run, emit, readRun)
        } finally {
            // 释放必须覆盖成功/失败/取消三条路径：漏释放会让该 App 的后续工具永远排队。
            if (resourceKey != null) deviceResources.release(resourceKey, started.command.invocationId)
        }
    }

    internal suspend fun begin(
        authorization: AuthorizedToolCommand,
        run: AgentRun,
        task: AgentTask,
        stepIndex: Int,
        emit: suspend (AgentRun, String, String?, String?) -> AgentRun,
        readRun: suspend (String) -> AgentRun?
    ): Begin {
        val command = authorization.command
        val now = clock.nowMillis()

        suspend fun refuse(errorCode: String, message: String): Begin {
            val persisted = toolLedger.readInvocation(command.invocationId)
            var runAfter = run
            // Only a row this attempt could have frozen itself is settled. WAITING_APPROVAL and
            // APPROVED belong to the approval transaction: a refused resume (expired/stale/foreign
            // command) must never cancel a pending approval or erase a durable dispatch intent.
            if (persisted != null &&
                (persisted.status == ToolInvocationStatus.PROPOSED ||
                    persisted.status == ToolInvocationStatus.VALIDATED)
            ) {
                withContext(NonCancellable) {
                    toolLedger.markTerminal(
                        invocationId = command.invocationId,
                        status = ToolInvocationStatus.NOT_EXECUTED,
                        possibleSideEffects = false,
                        resultRef = null,
                        atMillis = wallClockMillis()
                    )
                }
                runAfter = try {
                    emit(
                        run,
                        AgentEventTypes.TOOL_RESULT,
                        AgentToolLifecycle.notExecutedSummary(
                            codec,
                            command.toolKey,
                            AgentToolResultStatus.NOT_EXECUTED,
                            errorCode
                        ),
                        command.invocationId
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // The terminal invocation row is authoritative; the audit event is best effort.
                    run
                }
            }
            return Begin.Refused(
                AgentToolExecutionOutcome(
                    run = runAfter,
                    result = AgentToolResult(
                        status = AgentToolResultStatus.NOT_EXECUTED,
                        summary = message,
                        errorCode = errorCode
                    )
                )
            )
        }

        if (command.runId != run.runId ||
            command.runEpoch != run.epoch ||
            command.policyVersion != run.policy.policyVersion
        ) {
            return refuse(
                AgentErrorCodes.INTERNAL_INVARIANT,
                "The authorized command does not belong to this run."
            )
        }
        if (command.expiresAtMillis <= now) {
            return refuse(
                AgentErrorCodes.PERMISSION_EXPIRED,
                "The frozen tool command expired before execution."
            )
        }
        val persisted = toolLedger.readInvocation(command.invocationId) ?: return refuse(
            AgentErrorCodes.INTERNAL_INVARIANT,
            "The frozen tool invocation is not recorded."
        )
        if (!persisted.matchesFrozenCommand(command)) {
            return refuse(
                AgentErrorCodes.INTERNAL_INVARIANT,
                "The authorized command does not match the persisted invocation."
            )
        }
        val executor = catalog.find(command.toolKey) ?: return refuse(
            AgentErrorCodes.TOOL_NOT_FOUND,
            "The requested tool is not available in this run."
        )
        val descriptor = executor.descriptor
        if (descriptor.toolKey != command.toolKey ||
            descriptor.version != command.toolVersion ||
            descriptor.schemaHash != command.schemaHash
        ) {
            return refuse(
                AgentToolLifecycle.TOOL_SCHEMA_STALE,
                "The tool definition changed after this call was frozen."
            )
        }
        val running = toolLedger.markRunning(command.invocationId, now)
        if (running !is AgentToolInvocationUpdate.Updated) {
            return replayRefusal(command, run)
        }
        val startedRun = try {
            emit(
                run,
                AgentEventTypes.TOOL_STARTED,
                AgentToolLifecycle.startedSummary(codec, command),
                command.invocationId
            )
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { markExecutionNotStarted(command.invocationId) }
            throw cancelled
        } catch (rejected: Throwable) {
            withContext(NonCancellable) { markExecutionNotStarted(command.invocationId) }
            throw rejected
        }
        val context = AgentToolContext(
            taskId = task.taskId,
            workspaceId = task.workspaceId,
            runId = run.runId,
            stepIndex = stepIndex,
            runEpoch = run.epoch,
            policyVersion = run.policy.policyVersion,
            workspaceReadGranted = true
        )
        return Begin.Started(
            run = startedRun,
            command = command,
            executor = executor,
            context = context
        )
    }

    /**
     * Invokes exactly one executor. It touches no journal/ledger state, so several calls may run
     * concurrently; a crash becomes a typed UNKNOWN observation (possible side effects stay visible)
     * and only coroutine cancellation propagates.
     */
    /**
     * Calls the executor, bounded by the task's [AgentBudget.toolTimeoutMillis].
     *
     * ## Why a timeout is load-bearing here
 *
     * A built-in tool that talks to another Android service (the accessibility engine behind
     * `device.screen`) can suspend forever: the service is bound when the call starts and never
     * answers. Without a bound the pipeline stays inside `begin`'s `tool.started` and the run keeps
     * its `RUNNING` state indefinitely — no `tool.result`, no terminal event, and the journal stops
     * advancing. On a real device this froze three separate runs mid-step and looked exactly like
     * "the app is stuck", which is the defect this bound exists to prevent.
     *
     * A timeout is reported as `UNKNOWN` rather than `FAILED` on purpose: the tool was invoked, so
     * whatever it did to the phone before the deadline is not knowable from here. That is the same
     * honesty rule the crash branch follows, and it routes the run to the review path instead of
     * silently continuing as if nothing happened.
     *
     * `CancellationException` still propagates: a user stop or a superseded run is control flow, not
     * a tool outcome, and swallowing it would defeat the stop action.
     */
    internal suspend fun invoke(
        started: Begin.Started,
        timeoutMillis: Long = AgentBudget().toolTimeoutMillis
    ): AgentToolResult = try {
        // 诊断：工具执行阶段的可见性。
        //
        // 2026-11-13 真机出现过一个 run 停在 `tool.started` 达 15 分钟、`state` 仍是 RUNNING，
        // 而 logcat 里**没有任何工具错误**。要区分"工具没返回"与"结果没写回"，需要开始/结束两行。
        AgentToolTraceLog.begin(started.command.invocationId, started.command.toolKey, timeoutMillis)
        // A deadline that holds even when the tool cannot be cancelled.
        //
        // `withTimeout` alone is cooperative: it asks the tool's coroutine to stop and waits for it
        // to reach a suspension point. A tool that blocks *without ever suspending* — on device the
        // accessibility dump, a synchronous `getRootInActiveWindow()` IPC on the main thread —
        // never reaches one, so the timeout fired into the void: the run stayed at `tool.started`
        // with no `tool.result`, and because that run held the owner's single admission slot, every
        // later turn queued behind it. From the user's side the whole app looked frozen.
        //
        // Racing the work against a plain `delay` in a sibling coroutine makes the deadline win on
        // time rather than on the tool's willingness to cooperate. The abandoned call keeps running
        // on its own dispatcher; the run moves on with UNKNOWN side effects, which is the honest
        // answer for a tool that was cut off mid-flight.
        coroutineScope {
            val work = async { started.executor.execute(started.command, started.context) }
            val timer = async {
                kotlinx.coroutines.delay(timeoutMillis)
                true
            }
            val timedOut = kotlinx.coroutines.selects.select<Boolean> {
                work.onAwait { false }
                timer.onAwait { it }
            }
            // 必须取消竞速的**败者**，否则 coroutineScope 会等它自然结束。
            //
            // 2026-11-12 真机实测：每个工具调用都恰好耗时 30073~30082ms（`workspace.read_text` 读
            // 16 KiB 本地文件、`device.status` 读本机型号常量，两者都该是毫秒级），状态却都是
            // SUCCEEDED。原因就是这一行缺失：`select` 在工具瞬间完成时就返回 `false`，但那个
            // `timer` 子协程仍在执行 `delay(30_000)`，而 `coroutineScope` 要等**全部**子协程完成
            // 才返回——于是每个成功的工具调用都被陪跑整整一个超时时长。
            //
            // 工具确实完成了，所以结果正确、只是慢了 30 秒；这正是它几轮都没被当成 bug 的原因：
            // 没有失败、没有超时事件，只有"每一步都慢得可疑"。
            if (!timedOut) timer.cancel()
            if (!timedOut) {
                work.await().also {
                    AgentToolTraceLog.end(started.command.invocationId, it.status.name)
                }
            } else {
                AgentToolTraceLog.end(started.command.invocationId, "TIMEOUT")
                work.cancel()
                AgentToolResult(
                    status = AgentToolResultStatus.UNKNOWN,
                    summary = "Tool did not answer within ${timeoutMillis}ms; side effects are unknown.",
                    errorCode = AgentErrorCodes.TOOL_TIMEOUT,
                    possibleSideEffects = true
                )
            }
        }
    } catch (cancelled: CancellationException) {
        // A user stop or a superseded run is control flow, not a tool outcome: rethrow so the owner
        // settles the run as cancelled instead of reporting a completed tool result. The deadline is
        // handled by the race above, not by catching this exception type.
        throw cancelled
    } catch (_: Throwable) {
        AgentToolTraceLog.end(started.command.invocationId, "THREW")
        AgentToolResult(
            status = AgentToolResultStatus.UNKNOWN,
            summary = "Tool execution failed unexpectedly; side effects are unknown.",
            errorCode = AgentErrorCodes.TOOL_RESULT_UNKNOWN,
            possibleSideEffects = true
        )
    }

    internal suspend fun settle(
        started: Begin.Started,
        result: AgentToolResult,
        run: AgentRun,
        emit: suspend (AgentRun, String, String?, String?) -> AgentRun,
        readRun: suspend (String) -> AgentRun?
    ): AgentToolExecutionOutcome =
        completeExecution(run, started.command, result, emit, readRun)

    /**
     * Terminal settlement for a cancelled call: the row is closed and the audit event is bounded.
     *
     * Cancellation here always happens after the RUNNING gate, so the executor may have started and
     * produced effects. The row therefore records `possibleSideEffects=true`; claiming otherwise
     * would let a later recovery treat an uncertain cancellation as a clean no-op.
     *
     * [run] is the latest committed run revision; settlement must chain from it because several
     * batch calls may have been admitted after this call's own `tool.started` revision.
     */
    internal suspend fun settleCancelled(
        started: Begin.Started,
        run: AgentRun,
        emit: suspend (AgentRun, String, String?, String?) -> AgentRun
    ): AgentRun = withContext(NonCancellable) {
        toolLedger.markTerminal(
            invocationId = started.command.invocationId,
            status = ToolInvocationStatus.CANCELLED,
            possibleSideEffects = true,
            resultRef = null,
            atMillis = wallClockMillis()
        )
        runCatching {
            emit(
                run,
                AgentEventTypes.TOOL_RESULT,
                AgentToolLifecycle.notExecutedSummary(
                    codec,
                    started.command.toolKey,
                    AgentToolResultStatus.CANCELLED,
                    AgentErrorCodes.TOOL_FAILED
                ),
                started.command.invocationId
            )
        }.getOrDefault(run)
    }

    private suspend fun markExecutionNotStarted(invocationId: String) {
        toolLedger.markTerminal(
            invocationId = invocationId,
            status = ToolInvocationStatus.NOT_EXECUTED,
            possibleSideEffects = false,
            resultRef = null,
            atMillis = wallClockMillis()
        )
    }

    /**
     * A lost RUNNING CAS means another attempt owns the execution gate or the row already settled.
     * The row is the only evidence that the side effect may have happened, so this path never
     * rewrites it as NOT_EXECUTED and never dispatches again. Pre-execution rows keep the historical
     * fail-closed NOT_EXECUTED result; anything at/after the gate becomes typed UNKNOWN for review.
     */
    private suspend fun replayRefusal(command: FrozenToolCommand, run: AgentRun): Begin {
        val current = try {
            toolLedger.readInvocation(command.invocationId)
        } catch (_: Throwable) {
            null
        }
        val result = when (current?.status) {
            ToolInvocationStatus.RUNNING,
            ToolInvocationStatus.APPROVED,
            ToolInvocationStatus.UNKNOWN -> AgentToolResult(
                status = AgentToolResultStatus.UNKNOWN,
                summary = "The invocation was already dispatched and its effect cannot be proven.",
                errorCode = AgentErrorCodes.TOOL_RESULT_UNKNOWN,
                possibleSideEffects = true
            )
            ToolInvocationStatus.SUCCEEDED,
            ToolInvocationStatus.FAILED -> AgentToolResult(
                status = AgentToolResultStatus.UNKNOWN,
                summary = "The invocation already settled; this replay cannot reuse its stored result.",
                errorCode = AgentErrorCodes.TOOL_RESULT_UNKNOWN,
                possibleSideEffects = true
            )
            ToolInvocationStatus.DENIED -> AgentToolResult(
                status = AgentToolResultStatus.DENIED,
                summary = "The invocation was already settled as denied.",
                errorCode = AgentErrorCodes.PERMISSION_DENIED
            )
            ToolInvocationStatus.CANCELLED -> AgentToolResult(
                status = AgentToolResultStatus.CANCELLED,
                summary = "The invocation was already settled as cancelled.",
                errorCode = AgentErrorCodes.TOOL_FAILED
            )
            else -> AgentToolResult(
                status = AgentToolResultStatus.NOT_EXECUTED,
                summary = "The invocation cannot start execution because it is no longer executable.",
                errorCode = AgentErrorCodes.INTERNAL_INVARIANT
            )
        }
        return Begin.Refused(AgentToolExecutionOutcome(run = run, result = result))
    }

    private suspend fun completeExecution(
        run: AgentRun,
        command: FrozenToolCommand,
        result: AgentToolResult,
        emit: suspend (AgentRun, String, String?, String?) -> AgentRun,
        readRun: suspend (String) -> AgentRun?
    ): AgentToolExecutionOutcome {
        withContext(NonCancellable) {
            toolLedger.markTerminal(
                invocationId = command.invocationId,
                status = result.status.toInvocationStatus(),
                possibleSideEffects = result.possibleSideEffects,
                resultRef = result.fullResultRef,
                atMillis = wallClockMillis()
            )
        }
        val runAfter = try {
            emit(
                run,
                AgentEventTypes.TOOL_RESULT,
                AgentToolLifecycle.resultSummary(codec, command.toolKey, result),
                command.invocationId
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // The durable invocation row already holds the terminal result; a late revision conflict
            // on the audit event must not rewrite it. Continue from the latest run revision.
            readRun(run.runId) ?: run
        }
        return AgentToolExecutionOutcome(runAfter, result)
    }
    companion object {
        /**
         * 全进程共享的设备资源锁。
         *
         * 放在伴生对象里而不是每个实例一份：受保护的资源是"这台设备的屏幕"，整个进程只有一块。
         * 三处生产构造各自新建管线，如果每把管线自持一把锁，互斥就只剩形式（Round 29 实测确认
         * 过这个失效）。测试需要独立锁时显式注入。
         */
        val SHARED_DEVICE_RESOURCES = AgentDeviceResourceLock()
    }
}