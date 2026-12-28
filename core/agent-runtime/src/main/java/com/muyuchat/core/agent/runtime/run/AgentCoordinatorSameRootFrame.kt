package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentError
import com.muyuchat.core.agent.contract.AgentErrorCategory
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.agent.contract.AgentRun
import com.muyuchat.core.agent.contract.AgentTask
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import kotlinx.coroutines.CancellationException

/**
 * 协调器的「同根帧」入口。
 *
 * 从 `AgentPromptedLoopCoordinator.kt` 拆出来：那个文件曾经超过 800 行硬上限（Rule 4），
 * 而这块逻辑边界清晰、语义独立（只允许只读目录）。
 */

/**
 * S3b same-root frame: only a strictly [AgentToolSideEffect.READ_ONLY] catalog may run.
 *
 * A write/network/external tool could suspend for approval and this frame has no nested-approval
 * checkpoint, so such a catalog fails typed before the first model request, with no side effects.
 */
suspend fun AgentPromptedLoopCoordinator.executeSameRootFrame(
    run: AgentRun,
    task: AgentTask,
    resume: AgentLoopResume?,
    progress: AgentModelProgressSink
): AgentLoopResult {
    val catalog = try {
        catalogProvider.catalogFor(run, task)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Throwable) {
        return catalogUnavailableResult(run, failure)
    }
    val unsafe = catalog.snapshot().firstOrNull {
        it.sideEffect != AgentToolSideEffect.READ_ONLY
    }
    if (unsafe != null) {
        return AgentLoopResult.Failed(
            run = run,
            transcript = AgentLoopTranscript(
                entries = emptyList(),
                nextStepIndex = 0,
                repairsUsed = 0
            ),
            error = AgentError(
                code = "WF_FRAME_WRITE_TOOL_UNSUPPORTED",
                category = AgentErrorCategory.POLICY,
                retryability = AgentRetryability.AFTER_USER_ACTION,
                safeMessage = "The same-root frame cannot use '${unsafe.toolKey}': write, " +
                    "network and external tools need nested approval checkpointing.",
                correlationId = run.runId
            )
        )
    }
    return executeInternal(
        run = run,
        task = task,
        resume = resume,
        progress = progress,
        catalogOverride = catalog
    )
}
