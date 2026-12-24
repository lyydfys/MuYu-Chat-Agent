package com.muyuchat.mca.priv

import com.muyuchat.mca.agent.live.AgentLiveController
import com.muyuchat.mca.agent.tools.AgentVirtualScreenOutcome
import com.muyuchat.mca.agent.tools.AgentVirtualScreenPort
import com.muyuchat.mca.agent.tools.AgentScreenTool
import com.muyuchat.mca.agent.tools.encodeScreenshotForModelWithin
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 一行协议命令 → 一条响应。抽出来是为了让端口能在 JVM 上用假实现测。 */
internal fun interface PrivCommandChannel {
    suspend fun command(line: String): PrivProtocol.Reply
}

/**
 * 内置通道版的虚拟屏端口：**不经过外部特权服务**。
 *
 * 与 [com.muyuchat.mca.agent.tools.ShellAgentVirtualScreenPort] 的分工一样（按 sessionKey 分会话、
 * 每个会话独占一块屏），区别只在下面这四件事由谁做：
 *
 * | 事情 | 外部特权服务版 | 本实现 |
 * | --- | --- | --- |
 * | 建屏 | `bindUserService` 里的 AIDL 服务 | 服务端 `VCREATE`（自带 ImageReader） |
 * | 上屏 | 服务端 `am start --display` | `VSTART`（包名自动解析 launcher 组件） |
 * | 取帧 | 本进程 ImageReader | `VFRAME` 返回 base64 JPEG |
 * | 注入 | shell 的 `input -d` | 同左，但走内置通道的 `EXEC` |
 *
 * 取帧直接拿 JPEG（不再自己从 RGBA 转码），代价是一次 base64 传输；换来的是「服务端在哪个进程
 * 都无所谓」，也就不用再把 Surface 传过进程边界。
 */
internal class EmbeddedVirtualScreenPort(
    private val channel: PrivCommandChannel,
    private val encodeImage: (ByteArray) -> String? = { bytes ->
        encodeScreenshotForModelWithin(bytes, AgentScreenTool.MAX_IMAGE_DATA_URL_BYTES)
    },
    private val clockDelay: suspend (Long) -> Unit = { millis -> delay(millis) }
) : AgentVirtualScreenPort {

    internal data class Geometry(val width: Int, val height: Int, val dpi: Int)

    private class Session(
        val displayId: Int,
        val geometry: Geometry,
        var launchedPackage: String? = null
    )

    private val mutex = Mutex()
    private val sessions = HashMap<String, Session>()

    override suspend fun status(sessionKey: String): AgentVirtualScreenOutcome = mutex.withLock {
        val session = sessions[sessionKey]
            ?: return@withLock AgentVirtualScreenOutcome.Unavailable(
                "这个会话还没有内置虚拟屏；先 open 再 see/tap。"
            )
        AgentVirtualScreenOutcome.Opened(
            displayId = session.displayId,
            widthPx = session.geometry.width,
            heightPx = session.geometry.height,
            launched = session.launchedPackage,
            hostsTasks = true
        )
    }

    override suspend fun open(
        sessionKey: String,
        packageName: String?,
        width: Int?,
        height: Int?,
        dpi: Int?,
        orientation: String?
    ): AgentVirtualScreenOutcome = mutex.withLock {
        var session = sessions[sessionKey]
        if (session == null) {
            val base = DEFAULT_GEOMETRY
            val oriented = if (orientation == "LANDSCAPE" && base.width < base.height) {
                base.copy(width = base.height, height = base.width)
            } else {
                base
            }
            val geometry = oriented.copy(
                width = width ?: oriented.width,
                height = height ?: oriented.height,
                dpi = dpi ?: oriented.dpi
            )
            val reply = channel.command("VCREATE ${geometry.width} ${geometry.height} ${geometry.dpi}")
            val id = (reply as? PrivProtocol.Reply.Ok)?.payload?.trim()?.toIntOrNull()
                ?: return@withLock AgentVirtualScreenOutcome.Failed(
                    code = "DISPLAY_CREATE_FAILED",
                    message = "内置通道建屏失败：${reasonOf(reply)}"
                )
            session = Session(displayId = id, geometry = geometry)
            sessions[sessionKey] = session
        }

        if (packageName != null) {
            val reply = channel.command("VSTART ${session.displayId} $packageName")
            val payload = (reply as? PrivProtocol.Reply.Ok)?.payload
                ?: return@withLock AgentVirtualScreenOutcome.Failed(
                    code = "LAUNCH_FAILED",
                    message = "启动 $packageName 失败：${reasonOf(reply)}"
                )
            val code = payload.trim().substringBefore(' ').toIntOrNull() ?: -1
            if (code != 0) {
                return@withLock AgentVirtualScreenOutcome.Failed(
                    code = "LAUNCH_FAILED",
                    message = "启动 $packageName 失败（am start 退出码 $code）"
                )
            }
            session.launchedPackage = packageName
        }

        AgentLiveController.publishVirtualScreenOpened(
            sessionKey = sessionKey,
            displayId = session.displayId,
            widthPx = session.geometry.width,
            heightPx = session.geometry.height,
            launchedPackage = session.launchedPackage ?: packageName
        )
        AgentVirtualScreenOutcome.Opened(
            displayId = session.displayId,
            widthPx = session.geometry.width,
            heightPx = session.geometry.height,
            launched = packageName,
            hostsTasks = true
        )
    }

    override suspend fun see(sessionKey: String, waitMs: Long): AgentVirtualScreenOutcome {
        val session = mutex.withLock { sessions[sessionKey] } ?: return unavailable()
        val deadline = System.currentTimeMillis() + waitMs.coerceAtLeast(0)
        var bytes = frameOf(session)
        while (bytes == null && System.currentTimeMillis() < deadline) {
            clockDelay(120)
            bytes = frameOf(session)
        }
        if (bytes == null) {
            return AgentVirtualScreenOutcome.Seen(
                text = "虚拟屏 ${session.geometry.width}x${session.geometry.height} 当前取不到画面" +
                    "（可先 open/tap 再抓）",
                imageDataUrl = null,
                widthPx = session.geometry.width,
                heightPx = session.geometry.height
            )
        }
        AgentLiveController.publishVirtualScreenFrame(sessionKey, bytes)
        val dataUrl = runCatching { encodeImage(bytes) }.getOrNull()
        return AgentVirtualScreenOutcome.Seen(
            text = "虚拟屏画面 ${session.geometry.width}x${session.geometry.height}" +
                if (dataUrl == null) "，像素不可用，只能给出尺寸" else "",
            imageDataUrl = dataUrl,
            widthPx = session.geometry.width,
            heightPx = session.geometry.height
        )
    }

    override suspend fun tap(sessionKey: String, x: Int, y: Int): AgentVirtualScreenOutcome =
        inject(sessionKey, "tap", listOf(x.toString(), y.toString())) { "已在虚拟屏上点击 ($x, $y)。" }

    override suspend fun swipe(
        sessionKey: String,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int
    ): AgentVirtualScreenOutcome =
        inject(sessionKey, "swipe", listOf("$x1", "$y1", "$x2", "$y2", durationMs.toString())) {
            "已在虚拟屏上滑动 ($x1,$y1) → ($x2,$y2)。"
        }

    override suspend fun key(sessionKey: String, keyName: String): AgentVirtualScreenOutcome {
        val code = when (keyName) {
            "BACK" -> "KEYCODE_BACK"
            "HOME" -> "KEYCODE_HOME"
            "APP_SWITCH" -> "KEYCODE_APP_SWITCH"
            else -> "KEYCODE_ENTER"
        }
        return inject(sessionKey, "keyevent", listOf(code)) { "已向虚拟屏发送 $keyName。" }
    }

    override suspend fun close(sessionKey: String): AgentVirtualScreenOutcome = mutex.withLock {
        val session = sessions.remove(sessionKey)
            ?: return@withLock AgentVirtualScreenOutcome.Done("这个会话本来就没有在跑虚拟屏。")
        AgentLiveController.publishVirtualScreenClosed(sessionKey)
        val reply = channel.command("VDESTROY ${session.displayId}")
        if (reply is PrivProtocol.Reply.Err) {
            return@withLock AgentVirtualScreenOutcome.Failed(
                code = "DISPLAY_DESTROY_FAILED",
                message = "关闭虚拟屏失败：${reply.reason}"
            )
        }
        AgentVirtualScreenOutcome.Done("已关闭内置虚拟屏。")
    }

    private suspend fun frameOf(session: Session): ByteArray? {
        val reply = channel.command("VFRAME ${session.displayId} 80") as? PrivProtocol.Reply.Ok ?: return null
        return runCatching { java.util.Base64.getDecoder().decode(reply.payload.trim()) }.getOrNull()
    }

    private suspend fun inject(
        sessionKey: String,
        action: String,
        args: List<String>,
        success: () -> String
    ): AgentVirtualScreenOutcome = mutex.withLock {
        val session = sessions[sessionKey] ?: return@withLock unavailable()
        val line = "EXEC " + java.util.Base64.getEncoder().encodeToString(
            PrivProtocol.jsonArray(listOf("input", "-d", session.displayId.toString(), action) + args)
                .toByteArray(Charsets.UTF_8)
        )
        val reply = channel.command(line)
        val payload = (reply as? PrivProtocol.Reply.Ok)?.payload
            ?: return@withLock AgentVirtualScreenOutcome.Failed(
                code = "INPUT_INJECTION_FAILED",
                message = "注入失败：${reasonOf(reply)}"
            )
        val result = PrivProtocol.decodeExec(payload)
            ?: return@withLock AgentVirtualScreenOutcome.Failed(
                code = "INPUT_INJECTION_FAILED",
                message = "注入响应无法解析"
            )
        if (result.code != 0) {
            return@withLock AgentVirtualScreenOutcome.Failed(
                code = "INPUT_INJECTION_FAILED",
                message = "input ${action} 退出码 ${result.code}：${result.stderr.take(120)}"
            )
        }
        val detail = success()
        AgentLiveController.notifyAgentAction(sessionKey, detail)
        AgentVirtualScreenOutcome.Done(detail)
    }

    private fun unavailable(): AgentVirtualScreenOutcome =
        AgentVirtualScreenOutcome.Unavailable(
            "内置特权通道当前不可用：在「Agent 配置」里执行一次启动命令后再试。"
        )

    private fun reasonOf(reply: PrivProtocol.Reply): String = when (reply) {
        is PrivProtocol.Reply.Ok -> "ok"
        is PrivProtocol.Reply.Err -> reply.reason
    }

    companion object {
        val DEFAULT_GEOMETRY = Geometry(width = 720, height = 1280, dpi = 320)
    }
}
