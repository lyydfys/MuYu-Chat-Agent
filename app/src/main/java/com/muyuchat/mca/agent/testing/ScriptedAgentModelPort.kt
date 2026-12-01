package com.muyuchat.mca.agent.testing

import android.content.Context
import com.muyuchat.core.agent.contract.AgentModelAttemptRef
import com.muyuchat.core.agent.contract.AgentModelPort
import com.muyuchat.core.agent.contract.AgentModelProgress
import com.muyuchat.core.agent.contract.AgentModelProgressSink
import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.contract.AgentModelResult
import com.muyuchat.core.agent.contract.AgentStopDispatch
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * 脚本化模型端口：没有真实模型时，也能在真机上跑完一整轮 Agent。
 *
 * ## 为什么需要它
 *
 * Agent 的行为（运行卡片、工具调用、暂停/继续、并发两轮、排队位置）**只能在真实 run 里观察**，
 * 而这些验证此前全部卡在"本机没有配置模型"上。一个按行返回协议信封的假模型把这一层解开：
 * 它不联网、不耗 token、行为完全确定。
 *
 * ## 安全边界
 *
 * 只在 **debug 构建** 且 `files/scripted-model` 这个标记文件存在时启用（与虚拟屏探针同一套开关）：
 *
 * ```shell
 * adb shell run-as com.muyuchat.mca sh -c 'echo "<信封JSON>" > files/scripted-model'
 * adb shell run-as com.muyuchat.mca rm files/scripted-model      # 关闭
 * ```
 *
 * 标记文件**每行是一个模型回复**，按调用顺序消费；用完后一律回 final 信封。发布包里
 * `BuildConfig.DEBUG` 为 false，本类不会被实例化。
 */
internal class ScriptedAgentModelPort(
    private val script: List<String>
) : AgentModelPort {

    /**
     * 每条 run 各自的脚标。
     *
     * 曾经是一个进程级计数：两条 run 并发时，第二条直接消费了脚本的第二行 ——
     * 于是"本该一起睡 180 秒"的第二个 run 瞬间完成，**并发验证的取证工具自己串了轴**
     * （真机证据见 FINAL_DELIVERY 的 BC4）。脚本必须按 run 独立推进。
     */
    private val ordinals = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()

    override suspend fun infer(
        request: AgentModelRequest,
        progress: AgentModelProgressSink
    ): AgentModelResult {
        val counter = ordinals.computeIfAbsent(request.attempt.runId) { AtomicInteger(0) }
        var index = counter.getAndIncrement()
        // `#sleep=<毫秒>` 让这一轮"想"久一点：并发、暂停/继续、排队这些行为都需要
        // run 活着才能观察，而脚本化模型的默认回复是瞬时返回的。
        while (true) {
            val line = script.getOrNull(index) ?: break
            val millis = SLEEP_PREFIX_MATCH.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()
                ?: break
            progress.onProgress(AgentModelProgress.Phase("脚本化模型：等待 ${millis}ms"))
            kotlinx.coroutines.delay(millis)
            index += 1
        }
        val envelope = script.getOrNull(index) ?: DEFAULT_FINAL_ENVELOPE
        progress.onProgress(AgentModelProgress.Phase("脚本化模型（第 ${index + 1} 次回复）"))
        return AgentModelResult.Success(visibleText = envelope)
    }

    override suspend fun requestStop(attempt: AgentModelAttemptRef): AgentStopDispatch =
        // 脚本化模型是瞬时返回的，没有可中断的在途请求。
        AgentStopDispatch(accepted = false, detail = "scripted model has no in-flight request")

    companion object {
        /** 没有脚本内容时的默认回复：直接给最终答案，让 run 以 SUCCEEDED 结束。 */
        const val DEFAULT_FINAL_ENVELOPE: String =
            """{"protocol":"mca.agent.v1","kind":"final","text":"脚本化模型已完成本次运行。"}"""

        /** 脚本里的延时指令：`#sleep=5000`。 */
        private val SLEEP_PREFIX_MATCH = Regex("^#sleep=(\\d+)$")
    }
}

/** 按标记文件决定是否把真实模型换成脚本化模型。 */
object ScriptedAgentModel {

    internal const val MARKER_FILE = "scripted-model"

    /**
     * 标记文件存在时置为 true。
     *
     * 聊天页在"没有可用模型"时会直接告诉用户去选模型、**不会创建 run** —— 那样脚本化端口永远
     * 没机会被调用。所以这里同时提供一份冻结绑定，让 `ChatWorkflowCoordinator` 在真实解析
     * 返回 null 时兜底。只在 debug + 标记文件下生效。
     */
    @Volatile
    internal var active: Boolean = false
        private set

    /** 无可用模型且脚本化模式启用时使用；其余情况返回 null，调用方的既有行为不变。 */
    fun fallbackBinding(): com.muyuchat.core.agent.contract.AgentModelBinding? {
        if (!active) return null
        return com.muyuchat.core.agent.contract.AgentModelBinding(
            providerId = "scripted",
            modelId = "scripted-agent",
            runtime = "scripted",
            assetFingerprint = "scripted-agent-fingerprint",
            protocolMode = com.muyuchat.core.agent.contract.AgentProtocolMode.PROMPTED_V1,
            modelDisplayName = "脚本化模型"
        )
    }

    /**
     * @return 标记文件存在且是 debug 构建时，返回脚本化端口；否则原样返回 [real]。
     */
    fun decorate(context: Context, real: AgentModelPort): AgentModelPort {
        if (!com.muyuchat.mca.BuildConfig.DEBUG) return real
        val marker = File(context.filesDir, MARKER_FILE)
        if (!marker.exists()) return real
        active = true
        val script = runCatching { marker.readLines() }
            .getOrDefault(emptyList())
            .map { it.trim() }
            // `#` 开头是注释；但 `#sleep=` 是指令，必须留下。
            .filter { it.isNotEmpty() && (!it.startsWith("#") || it.startsWith("#sleep=")) }
        return ScriptedAgentModelPort(script)
    }
}
