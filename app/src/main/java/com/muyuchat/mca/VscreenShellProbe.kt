package com.muyuchat.mca

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import com.muyuchat.mca.agent.tools.AgentVirtualScreenOutcome
import com.muyuchat.mca.agent.tools.AgentVirtualScreenTool
import com.muyuchat.mca.agent.tools.ShellAgentVirtualScreenPort
import kotlinx.coroutines.delay
import java.io.File
import java.io.FileOutputStream
import java.util.Base64

/**
 * 调试自检：走**真实端口**（[ShellAgentVirtualScreenPort]）跑一遍
 * `status → open → see → tap → see → close`，把每步结果打到 `McaVscreenShell`。
 *
 * 只在 debug 构建里由 [McaApplication] 触发；[ENABLED] 默认 false，需要复验时临时打开。
 */
internal object VscreenShellProbe {

    private const val TAG = "McaVscreenShell"

    /**
     * 运行时开关：探针会真的建一块屏并把设置启动上去，不适合每次启动都跑。
     *
     * 用 debug 构建下 `files/vscreen-probe` 这个标记文件控制，避免"改一行常量就得重装 950MB"：
     *
     * ```shell
     * adb shell run-as com.muyuchat.mca sh -c 'touch files/vscreen-probe'   # 打开
     * adb shell run-as com.muyuchat.mca rm files/vscreen-probe              # 关闭
     * ```
     *
     * 观察：`adb logcat -s McaVscreenShell`。
     */
    private const val MARKER_FILE = "vscreen-probe"

    suspend fun run(context: Context) {
        if (!BuildConfig.DEBUG) return
        if (!java.io.File(context.filesDir, MARKER_FILE).exists()) return
        val port = ShellAgentVirtualScreenPort(
            gatewayProvider = {
                VscreenShellClient.connect(context)?.let { service ->
                    com.muyuchat.mca.agent.tools.AidlShellDisplayGateway(service)
                }
            }
        )
        try {
            Log.i(TAG, "probe: status -> ${describe(context, port.status("probe-session"))}")
            Log.i(TAG, "probe: open   -> ${describe(context, port.open("probe-session", "com.android.settings", null, null, null, null))}")
            delay(2_500)
            Log.i(TAG, "probe: see#1  -> ${describe(context, port.see("probe-session", 3_000))}")
            Log.i(TAG, "probe: tap    -> ${describe(context, port.tap("probe-session", 360, 700))}")
            delay(1_500)
            Log.i(TAG, "probe: see#2  -> ${describe(context, port.see("probe-session", 3_000))}")
            Log.i(TAG, "probe: close  -> ${describe(context, port.close("probe-session"))}")
        } catch (failure: Throwable) {
            Log.w(TAG, "probe failed: ${failure.javaClass.simpleName} $failure")
        }
        runToolLevel(context)
    }

    /**
     * 工具层验证：直接调用 `device.virtual_screen` 的工具实现，打印模型会看到的
     * status / summary / dataJson —— 不需要配置模型就能确认这条链路的对外契约。
     */
    private suspend fun runToolLevel(context: Context) {
        val port = ShellAgentVirtualScreenPort(
            gatewayProvider = {
                VscreenShellClient.connect(context)?.let { service ->
                    com.muyuchat.mca.agent.tools.AidlShellDisplayGateway(service)
                }
            }
        )
        val tool = AgentVirtualScreenTool(port)
        val contextStub = com.muyuchat.core.agent.contract.AgentToolContext(
            taskId = "probe-task",
            workspaceId = "probe-workspace",
            runId = "probe-run",
            stepIndex = 0,
            runEpoch = 1L,
            policyVersion = 1L,
            workspaceReadGranted = false
        )
        var ordinal = 0
        suspend fun call(argumentsJson: String) {
            val command = com.muyuchat.core.agent.contract.FrozenToolCommand(
                invocationId = "probe-invocation-$ordinal",
                runId = "probe-run",
                stepId = "probe-step",
                callOrdinal = ordinal++,
                toolKey = AgentVirtualScreenTool.TOOL_KEY,
                toolVersion = tool.descriptor.version,
                schemaHash = tool.descriptor.schemaHash,
                normalizedArgumentsJson = argumentsJson,
                argumentsHash = sha256(argumentsJson),
                resourceFingerprint = "probe",
                runEpoch = 1L,
                policyVersion = 1L,
                expiresAtMillis = System.currentTimeMillis() + 120_000L
            )
            val result = runCatching { tool.execute(command, contextStub) }.getOrElse { failure ->
                Log.w(TAG, "tool[$argumentsJson] threw ${failure.javaClass.simpleName} $failure")
                return
            }
            Log.i(
                TAG,
                "tool[$argumentsJson] -> ${result.status} | ${result.summary} | " +
                    (result.dataJson ?: "no-data")
            )
        }

        call("{\"action\":\"status\"}")
        call("{\"action\":\"open\",\"pkg\":\"com.android.settings\"}")
        delay(2_000)
        call("{\"action\":\"see\",\"waitMs\":3000}")
        call("{\"action\":\"tap\",\"x\":360,\"y\":700}")
        delay(1_200)
        call("{\"action\":\"see\",\"waitMs\":3000}")
        call("{\"action\":\"key\",\"key\":\"BACK\"}")
        call("{\"action\":\"close\"}")
    }

    private fun sha256(value: String): String = runCatching {
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray())
            .joinToString("") { byte -> "%02x".format(byte) }
    }.getOrDefault("probe")

    private fun describe(context: Context, outcome: AgentVirtualScreenOutcome): String = when (outcome) {
        is AgentVirtualScreenOutcome.Status ->
            "Status(active=${outcome.active} id=${outcome.displayId} " +
                "${outcome.widthPx}x${outcome.heightPx} hostsTasks=${outcome.hostsTasks} " +
                "privilegeReady=${outcome.privilegeReady} ${outcome.detail})"

        is AgentVirtualScreenOutcome.Opened ->
            "Opened(id=${outcome.displayId} ${outcome.widthPx}x${outcome.heightPx} " +
                "launched=${outcome.launched} hostsTasks=${outcome.hostsTasks})"

        is AgentVirtualScreenOutcome.Seen -> {
            val saved = saveImage(context, outcome.imageDataUrl)
            "Seen(${outcome.widthPx}x${outcome.heightPx} image=${outcome.imageDataUrl != null} " +
                "saved=$saved text=${outcome.text})"
        }

        is AgentVirtualScreenOutcome.Done -> "Done(${outcome.detail})"
        is AgentVirtualScreenOutcome.Unavailable -> "Unavailable(${outcome.reason})"
        is AgentVirtualScreenOutcome.Failed -> "Failed(${outcome.code}: ${outcome.message})"
    }

    /** 把 `data:image/jpeg;base64,…` 落盘，便于拉出来看画面对不对。 */
    private fun saveImage(context: Context, dataUrl: String?): String {
        if (dataUrl == null) return "none"
        return runCatching {
            val payload = dataUrl.substringAfter("base64,", missingDelimiterValue = "")
            if (payload.isEmpty()) return "empty"
            val bytes = Base64.getDecoder().decode(payload)
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return "decode-failed"
            val target = File(context.cacheDir, "vscreen-frame.png")
            FileOutputStream(target).use { stream ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
            }
            bitmap.recycle()
            "${target.absolutePath}(${target.length()}B)"
        }.getOrElse { failure -> "save-failed:${failure.javaClass.simpleName}" }
    }
}
