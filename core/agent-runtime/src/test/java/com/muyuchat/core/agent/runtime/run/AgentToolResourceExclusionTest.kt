package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentDisplayStatus
import com.muyuchat.core.agent.contract.AgentRunState
import com.muyuchat.core.agent.contract.AgentToolCatalog
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolExecutor
import com.muyuchat.core.agent.contract.AgentToolResult
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.runtime.journal.AgentToolScope
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.runtime.journal.AgentFrozenInvocation
import com.muyuchat.core.agent.runtime.journal.AgentToolInvocationRecord
import com.muyuchat.core.agent.runtime.journal.AgentToolProposal
import com.muyuchat.core.agent.contract.CreateRunTransition
import com.muyuchat.core.agent.contract.CreateTaskTransition
import com.muyuchat.core.agent.runtime.journal.InMemoryAgentJournal
import com.muyuchat.core.agent.runtime.testing.AgentRuntimeFixtures
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import com.muyuchat.core.agent.runtime.validation.AgentV1ToolSpecs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * 执行链上的设备资源互斥（键推导 → 锁 → `execute` 三层的端到端验证）。
 *
 * ## 为什么用工作区工具冒充"屏幕工具"
 *
 * 运行时**不认识** `device.screen`（那是 app 层的工具，descriptor 不在这个模块里）。硬编码
 * 工具名会让这条路径永远无法在本模块验证——这正是 Round 22 卡住的原因。
 *
 * 现在 resolver 的工具键集是**可注入**的，所以这里把 `workspace.read_text` 注入成"屏幕资源"
 * 来验证机制本身：互斥、释放、不同键并行、崩溃后释放。验证的是**机制**，不是某个具体工具。
 */
class AgentToolResourceExclusionTest {

    @Test
    fun `a second action on the same resource is refused while the first is running`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val executor = countingExecutor(calls, gate)

        val first = async { runCommand(build("inv-1", """{"path":"inputs/brief.txt"}"""), executor) }
        while (calls.get() == 0) yield()

        val second = runCommand(build("inv-2", """{"path":"inputs/brief.txt"}"""), executor)

        assertEquals("the second call must not reach the tool", 1, calls.get())
        assertEquals(AgentToolResultStatus.NOT_EXECUTED, second.result.status)
        assertEquals("the refusal must name the actionable reason", "RESOURCE_BUSY", second.result.errorCode)

        gate.complete(Unit)
        first.await()
        Unit
    }

    @Test
    fun `the resource is released after a successful run`() = runBlocking {
        val calls = AtomicInteger(0)
        val executor = countingExecutor(calls)

        runCommand(build("inv-1", """{"path":"inputs/brief.txt"}"""), executor)
        val second = runCommand(build("inv-2", """{"path":"inputs/brief.txt"}"""), executor)

        assertEquals("the second call must run once the first settled", 2, calls.get())
        assertEquals(AgentToolResultStatus.SUCCEEDED, second.result.status)
    }

    @Test
    fun `the resource is released even when the tool throws`() = runBlocking {
        val calls = AtomicInteger(0)
        val executor = object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = descriptor()
            override suspend fun execute(
                command: FrozenToolCommand,
                context: AgentToolContext
            ): AgentToolResult {
                if (calls.incrementAndGet() == 1) error("boom")
                return ok()
            }
        }

        val failed = runCommand(build("inv-1", """{"path":"inputs/brief.txt"}"""), executor)
        assertEquals("a crash is not success", AgentToolResultStatus.UNKNOWN, failed.result.status)

        val next = runCommand(build("inv-2", """{"path":"inputs/brief.txt"}"""), executor)
        assertEquals("the next call must not be wedged behind a crashed one", 2, calls.get())
        assertTrue(next.result.status == AgentToolResultStatus.SUCCEEDED)
    }

    /**
     * 目标不同也**必须**互斥。
     *
     * 物理屏只有一块：两条调用点的是同一个屏幕，只是"想点哪个 App"不同。早先按包名建键，
     * 让它们并行跑；真实后果是第二条的点击落在第一条刚切过去的界面上 —— 谁也做不成。
     * 所以这条从"可以并行"改成了"必须排队"。
     */
    @Test
    fun `different targets still share the one physical screen`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val executor = countingExecutor(calls, gate)

        val first = async { runCommand(build("inv-1", """{"text":"QQ"}"""), executor) }
        while (calls.get() == 0) yield()
        val second = async { runCommand(build("inv-2", """{"text":"WeChat"}"""), executor) }
        // 第二条拿不到锁时会立刻结算成 NOT_EXECUTED，不会卡在这里等 —— 这正是"不阻塞等待"的设计。
        val secondOutcome = second.await()

        assertEquals("the second call must not reach the tool", 1, calls.get())
        assertEquals(AgentToolResultStatus.NOT_EXECUTED, secondOutcome.result.status)
        assertEquals("RESOURCE_BUSY", secondOutcome.result.errorCode)

        gate.complete(Unit)
        first.await()
        Unit
    }

    // ---- harness --------------------------------------------------------------------------

    private fun descriptor(): AgentToolDescriptor =
        AgentV1ToolSpecs.descriptor(AgentV1ToolSpecs.WORKSPACE_READ_TEXT, SupportedToolSchemaValidator())

    private fun countingExecutor(calls: AtomicInteger, gate: CompletableDeferred<Unit>? = null) =
        object : AgentToolExecutor {
            override val descriptor: AgentToolDescriptor = descriptor()
            override suspend fun execute(
                command: FrozenToolCommand,
                context: AgentToolContext
            ): AgentToolResult {
                calls.incrementAndGet()
                gate?.await()
                return ok()
            }
        }

    private fun ok() = AgentToolResult(status = AgentToolResultStatus.SUCCEEDED, summary = "ok")

    /**
     * 把 `workspace.read_text` 注入成"屏幕资源"的 resolver。
     *
     * 目标取自参数里的 `text`（存在时），否则落到通配键——与被测机制一致。
     */
    private fun screenResolver() =
        AgentDeviceResourceKeyResolver(screenToolKeys = setOf(AgentV1ToolSpecs.WORKSPACE_READ_TEXT))

    private fun catalogFor(executor: AgentToolExecutor): AgentToolCatalog = object : AgentToolCatalog {
        override fun find(toolKey: String): AgentToolExecutor =
            if (toolKey == AgentV1ToolSpecs.WORKSPACE_READ_TEXT) executor else executor
        override fun snapshot(): List<AgentToolDescriptor> = listOf(descriptor())
    }

    private suspend fun build(invocationId: String, argumentsJson: String): Prepared {
        val journal = InMemoryAgentJournal()
        val task = AgentRuntimeFixtures.task()
        val run = AgentRuntimeFixtures.run(state = AgentRunState.RUNNING)
        journal.commit(CreateTaskTransition("t-$invocationId", task))
        journal.commit(
            CreateRunTransition(
                commandId = "r-$invocationId",
                run = run,
                taskRevision = task.revision,
                taskDisplay = AgentDisplayStatus.RUNNING
            )
        )
        val descriptor = descriptor()
        val proposal = AgentToolProposal(
            invocationId = invocationId,
            runId = run.runId,
            taskId = task.taskId,
            stepId = "step-$invocationId",
            stepIndex = 0,
            callOrdinal = 0,
            toolKey = descriptor.toolKey,
            toolVersion = descriptor.version,
            schemaHash = descriptor.schemaHash,
            argumentsHash = "a".repeat(64),
            proposedAtMillis = WALL_SCALE_NOW - 999000
        )
        val recorded = journal.recordProposed(proposal) as AgentToolInvocationRecord.Recorded
        val command = FrozenToolCommand(
            invocationId = recorded.invocation.invocationId,
            runId = run.runId,
            stepId = recorded.invocation.stepId,
            callOrdinal = 0,
            toolKey = descriptor.toolKey,
            toolVersion = descriptor.version,
            schemaHash = descriptor.schemaHash,
            normalizedArgumentsJson = argumentsJson,
            argumentsHash = "a".repeat(64),
            resourceFingerprint = "res-$invocationId",
            runEpoch = run.epoch,
            policyVersion = run.policy.policyVersion,
            // 固定时钟是 1_500ms（见 pipeline 构造），所以截止时间必须晚于它。
            expiresAtMillis = WALL_SCALE_NOW + 8000000
        )
        journal.recordFrozen(
            AgentFrozenInvocation(
                command = command,
                descriptor = descriptor,
                scope = AgentToolScope(
                    taskRoot = "${task.workspaceId}/tasks/${task.taskId}",
                    logicalPaths = listOf("inputs/brief.txt"),
                    expectedOldHash = null,
                    networkDestinations = emptyList()
                ),
                recordedAtMillis = WALL_SCALE_NOW - 998900
            )
        )
        return Prepared(journal, task, run, command)
    }

    private data class Prepared(
        val journal: InMemoryAgentJournal,
        val task: com.muyuchat.core.agent.contract.AgentTask,
        val run: com.muyuchat.core.agent.contract.AgentRun,
        val command: FrozenToolCommand
    )

    /**
     * 每个调用各自一份 journal 与 pipeline：两次调用必须竞争**同一把锁**，所以锁实例在
     * [runCommand] 之外共享（这里通过 `sharedResources` 单例字段实现）。
     */
    private val sharedResources = AgentDeviceResourceLock()

    private suspend fun runCommand(
        prepared: Prepared,
        executor: AgentToolExecutor
    ): AgentToolExecutionOutcome {
        val pipeline = AgentToolExecutionPipeline(
            toolLedger = prepared.journal,
            clock = AgentMonotonicClock { 1_500L },
            catalog = catalogFor(executor),
            deviceResources = sharedResources,
            deviceResourceKeys = screenResolver()
        )
        return pipeline.execute(
            authorization = AuthorizedToolCommand(
                command = prepared.command,
                approvalId = null,
                basis = AgentToolAuthorizationBasis.WORKSPACE_READ_GRANT
            ),
            run = prepared.run,
            task = prepared.task,
            stepIndex = 0,
            emit = { run, _, _, _ -> run },
            readRun = { prepared.run }
        )
    }
}

/** 夹具的"现在"，取墙钟量级，使未来/过去的相对关系在任何时钟下都成立。 */
private const val WALL_SCALE_NOW: Long = 1_794_000_000_000L
