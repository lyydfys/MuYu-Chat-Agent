package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentEvent
import com.muyuchat.core.agent.contract.AgentEventTypes
import com.muyuchat.core.agent.contract.AgentJournal
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AppendEventsTransition
import com.muyuchat.core.agent.contract.FrozenToolCommand

/**
 * One writer for run audit events.
 *
 * Model loops and the workflow graph strategy both append events through this seam, so a tool node
 * produces the same `tool.proposed/approval_requested/started/result` facts regardless of which
 * execution strategy proposed it. It writes only events; invocation state remains in the ledger.
 */
interface AgentRunEventSink {
    suspend fun append(
        run: AgentRun,
        type: String,
        summary: String?,
        causationId: String?
    ): AgentRun

    suspend fun toolProposed(
        run: AgentRun,
        descriptor: AgentToolDescriptor,
        normalizedArgumentsJson: String
    ): AgentRun = append(
        run,
        AgentEventTypes.TOOL_PROPOSED,
        AgentToolLifecycle.proposedSummary(
            EVENT_CODEC,
            descriptor.toolKey,
            descriptor.sideEffect,
            normalizedArgumentsJson
        ),
        null
    )

    suspend fun approvalRequested(
        run: AgentRun,
        command: FrozenToolCommand,
        descriptor: AgentToolDescriptor,
        normalizedArgumentsJson: String
    ): AgentRun = append(
        run,
        AgentEventTypes.TOOL_APPROVAL_REQUESTED,
        AgentToolLifecycle.approvalRequestedSummary(
            EVENT_CODEC,
            command,
            descriptor,
            normalizedArgumentsJson
        ),
        null
    )

    suspend fun toolResult(
        run: AgentRun,
        toolKey: String,
        invocationId: String,
        result: AgentToolResult
    ): AgentRun = append(
        run,
        AgentEventTypes.TOOL_RESULT,
        AgentToolLifecycle.resultSummary(EVENT_CODEC, toolKey, result),
        invocationId
    )

}

private val EVENT_CODEC =
    com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec()

class AgentRunEventWriter(
    private val journal: AgentJournal,
    private val clock: AgentMonotonicClock,
    private val ids: AgentIdGenerator,
    /**
     * 落库时间戳用的墙钟。
     *
     * `clock` 是单调钟（`nanoTime`），只用于进程内超时；事件行会持久化并被界面读取，
     * 用单调钟写会让同一行的 `createdAt` 与 run 的墙钟 `updatedAt` 失去可比性
     * （见 `docs/verification/DEFECT_AGENT_DUAL_CLOCK_2026-11-12.md`）。
     * 默认取 [clock] 以保持既有测试夹具的取值不变，生产装配显式注入真实墙钟。
     */
    private val wallClockMillis: () -> Long = { clock.nowMillis() },
    /**
     * 单条事件的提交上限。
     *
     * 2026-11-12 真机：run `run-cbdf2647` 在第 8 次模型尝试前永久停住——诊断日志停在
     * `about to emit attempt_started` 之后再无下文。那次 `journal.commit` 从未返回；它经 Room
     * 事务，而事务排队等待没有上界，一次卡住的提交就把整条 run 永久静默（无错误、无终态）。
     * 加一个界，让"写不进去"变成可报告的失败。
     */
    private val commitTimeoutMillis: Long = COMMIT_TIMEOUT_MILLIS
) : AgentRunEventSink {

    override suspend fun append(
        run: AgentRun,
        type: String,
        summary: String?,
        causationId: String?
    ): AgentRun {
        val event = AgentEvent(
            eventId = ids.nextId("event"),
            runId = run.runId,
            sequence = run.lastSequence + 1L,
            type = type,
            createdAtMillis = wallClockMillis(),
            causationId = causationId,
            summary = summary
        )
        val spentToPersist = run.spentBudget.takeIf { spent ->
            spent.modelAttempts > 0 ||
                spent.toolInvocations > 0 ||
                spent.protocolRepairs > 0 ||
                spent.generatedTokens > 0 ||
                spent.modelWallTimeMillis > 0L ||
                spent.runActiveTimeMillis > 0L
        }
        val committed = try {
            kotlinx.coroutines.withTimeout(commitTimeoutMillis) {
                journal.commit(
                    AppendEventsTransition(
                        commandId = ids.nextId("cmd"),
                        runIdValue = run.runId,
                        events = listOf(event),
                        expectedRevision = run.revision,
                        spentBudget = spentToPersist
                    )
                )
            }
        } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
            // 把"提交没有返回"变成可报告的失败，而不是让它永久静默。
            throw AgentJournalAppendTimeout(
                "appending '" + event.type + "' to run '" + run.runId + "' did not complete within " +
                    commitTimeoutMillis + "ms; the journal write path is wedged."
            )
        }
        return run.copy(
            lastSequence = committed.eventSequences.lastOrNull() ?: event.sequence,
            revision = committed.runRevision ?: (run.revision + 1L)
        )
    }

    companion object {
        /** 单条事件的提交上限：远大于正常提交（毫秒级），又远小于用户能容忍的静默。 */
        internal const val COMMIT_TIMEOUT_MILLIS: Long = 30_000L
    }
}

/**
 * 事件提交没有在界内返回。
 *
 * 单独一个类型而不是复用泛化异常：owner 收到它时应当知道"这次是写入路径卡住"，
 * 与"模型失败""工具失败"区分开——诊断时这三种的处置完全不同。
 */
class AgentJournalAppendTimeout(message: String) : RuntimeException(message)
