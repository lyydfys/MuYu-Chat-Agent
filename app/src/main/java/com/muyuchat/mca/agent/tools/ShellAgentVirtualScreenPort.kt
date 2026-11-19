package com.muyuchat.mca.agent.tools

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.view.Surface
import com.muyuchat.mca.IVscreenShellService
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream

/**
 * shell 侧的最小能力面。
 *
 * 生产实现是 [AidlShellDisplayGateway]，包住 `IVscreenShellService`；抽这一层是为了让端口能在
 * **纯 JVM 单元测试**里跑（AIDL 的 `Stub` 依赖 Binder，JVM 上造不出来）。
 */
internal interface ShellDisplayGateway {
    /** [surface] 在本层是 `Any`：生产实现会把它转成 `android.view.Surface`。 */
    fun createDisplay(surface: Any, width: Int, height: Int, dpi: Int): Int

    fun startApp(displayId: Int, packageName: String, componentName: String): Int

    fun destroyDisplay(displayId: Int)

    fun runShellCommand(command: String): Int

    fun isAlive(): Boolean
}

/** 帧接收器：生产实现是 `ImageReader`，测试可以给一个只返回固定字节的假实现。 */
internal interface FrameSink {

    val surface: Any

    /** 取一帧 JPEG；没有新帧时返回 null。 */
    fun captureJpeg(): ByteArray?

    fun close()
}

/** 把 `IVscreenShellService` 适配成 [ShellDisplayGateway]。 */
internal class AidlShellDisplayGateway(
    private val service: IVscreenShellService
) : ShellDisplayGateway {

    override fun createDisplay(surface: Any, width: Int, height: Int, dpi: Int): Int =
        service.createDisplay(surface as Surface, width, height, dpi)

    override fun startApp(displayId: Int, packageName: String, componentName: String): Int =
        service.startApp(displayId, packageName, componentName)

    override fun destroyDisplay(displayId: Int) = service.destroyDisplay(displayId)

    override fun runShellCommand(command: String): Int = service.runShellCommand(command)

    override fun isAlive(): Boolean = service.isAlive()
}

/** 用 `ImageReader` 接住 shell 侧渲染过来的画面。 */
internal class ImageReaderFrameSink private constructor(
    private val reader: ImageReader
) : FrameSink {

    override val surface: Any get() = reader.surface

    override fun captureJpeg(): ByteArray? {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val width = image.width
            val height = image.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val rowStart = y * rowStride
                for (x in 0 until width) {
                    val offset = rowStart + x * pixelStride
                    val r = buffer.get(offset).toInt() and 0xff
                    val g = buffer.get(offset + 1).toInt() and 0xff
                    val b = buffer.get(offset + 2).toInt() and 0xff
                    val a = buffer.get(offset + 3).toInt() and 0xff
                    pixels[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
            ByteArrayOutputStream().use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, stream)
                bitmap.recycle()
                stream.toByteArray()
            }
        } finally {
            image.close()
        }
    }

    override fun close() {
        runCatching { reader.close() }
    }

    companion object {
        fun create(width: Int, height: Int): ImageReaderFrameSink? = runCatching {
            ImageReaderFrameSink(ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3))
        }.getOrNull()
    }
}

/**
 * 虚拟屏的**正确实现**：显示由常驻的 shell 服务创建，画面回收到本进程的帧接收器。
 *
 * ## 为什么不用 MediaProjection
 *
 * `MediaProjection.createVirtualDisplay` 建出来的显示带 `FLAG_PRESENTATION`，系统标记
 * `canHostTasks=false`：`am start --display N` 返回成功，应用却不会出现在那块屏上。
 * shell 进程用隐藏的 `DisplayManager.createVirtualDisplay(… OWN_CONTENT_ONLY …)` 建的屏才真正
 * 承载应用（真机证据见 `docs/verification` 的 AC / AE / AG 三节）。
 *
 * ## 为什么按 sessionKey 分块
 *
 * 并发放开之后，两条 run 必须各用**自己的**隐藏屏：共用一个 displayId 会让它们互相看到对方、
 * 互相点乱画面，正好是 per-App 互斥要避免的事。所以这里按 [sessionKey]（通常是 runId）
 * 保存每个会话自己的 displayId、帧接收器与几何尺寸，`close(sessionKey)` 只关自己那块。
 *
 * ## 为什么显示要常驻
 *
 * 虚拟显示的生命周期绑在**创建它的进程**上：进程一退，那块屏立刻从 `dumpsys display` 消失。
 * 所以 shell 侧是常驻服务，本类只复用同一条绑定。
 */
internal class ShellAgentVirtualScreenPort(
    /**
     * 生产环境传 `{ VscreenShellClient.connect(app)?.let(::AidlShellDisplayGateway) }`。
     * 单元测试传假实现；默认返回 null，等价于"特权通道不可用"。
     */
    private val gatewayProvider: suspend () -> ShellDisplayGateway? = { null },
    private val sinkFactory: (Int, Int) -> FrameSink? = { width, height ->
        ImageReaderFrameSink.create(width, height)
    },
    private val encodeImage: (ByteArray) -> String? = { bytes ->
        encodeScreenshotForModelWithin(bytes, AgentScreenTool.MAX_IMAGE_DATA_URL_BYTES)
    },
    private val clockDelay: suspend (Long) -> Unit = { millis -> delay(millis) }
) : AgentVirtualScreenPort {

    internal data class Geometry(val width: Int, val height: Int, val dpi: Int)

    /** 一个会话独占的显示资源。 */
    private class Session(
        val displayId: Int,
        val sink: FrameSink,
        val geometry: Geometry,
        var launchedPackage: String? = null
    )

    // 串行化所有会话操作：shell 侧是共享常驻服务，并发建屏/销毁时的顺序问题不值得赌。
    private val mutex = Mutex()
    private val sessions = HashMap<String, Session>()

    override suspend fun status(sessionKey: String): AgentVirtualScreenOutcome = mutex.withLock {
        val gateway = gatewayProvider() ?: return@withLock unavailable()
        if (!runCatching { gateway.isAlive() }.getOrDefault(false)) return@withLock unavailable()
        val session = sessions[sessionKey]
            ?: return@withLock AgentVirtualScreenOutcome.Status(
                active = false,
                displayId = 0,
                widthPx = 0,
                heightPx = 0,
                detail = "这个会话还没有建屏",
                hostsTasks = true,
                privilegeReady = true
            )
        AgentVirtualScreenOutcome.Status(
            active = true,
            displayId = session.displayId,
            widthPx = session.geometry.width,
            heightPx = session.geometry.height,
            detail = "shell 建屏，可承载应用" +
                (session.launchedPackage?.let { "，前台：$it" } ?: ""),
            // shell 用 OWN_CONTENT_ONLY 建的屏**真正**能承载任务，与 MediaProjection 那条路不同。
            hostsTasks = true,
            privilegeReady = true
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
        val gateway = gatewayProvider() ?: return@withLock unavailable()

        var session = sessions[sessionKey]
        if (session == null) {
            val requested = DEFAULT_GEOMETRY.let { base ->
                if (orientation == "LANDSCAPE" && base.width < base.height) {
                    base.copy(width = base.height, height = base.width)
                } else {
                    base
                }
            }.let { base ->
                base.copy(
                    width = width ?: base.width,
                    height = height ?: base.height,
                    dpi = dpi ?: base.dpi
                )
            }
            val created = sinkFactory(requested.width, requested.height)
                ?: return@withLock AgentVirtualScreenOutcome.Failed(
                    code = "FRAME_SINK_UNAVAILABLE",
                    message = "无法创建帧接收器"
                )
            val id = runCatching {
                gateway.createDisplay(created.surface, requested.width, requested.height, requested.dpi)
            }.getOrElse { failure ->
                created.close()
                return@withLock AgentVirtualScreenOutcome.Failed(
                    code = "DISPLAY_CREATE_FAILED",
                    message = "shell 建屏抛异常：${failure.javaClass.simpleName} ${failure.message.orEmpty()}"
                )
            }
            if (id < 0) {
                created.close()
                return@withLock AgentVirtualScreenOutcome.Failed(
                    code = "DISPLAY_CREATE_FAILED",
                    message = "shell 建屏被拒（code=$id）；请确认 Shizuku 正在运行且已授权本应用"
                )
            }
            session = Session(displayId = id, sink = created, geometry = requested)
            sessions[sessionKey] = session
        }

        if (packageName != null) {
            val code = runCatching { gateway.startApp(session.displayId, packageName, "") }
                .getOrElse { failure ->
                    return@withLock AgentVirtualScreenOutcome.Failed(
                        code = "LAUNCH_FAILED",
                        message = "启动 $packageName 抛异常：${failure.javaClass.simpleName}"
                    )
                }
            if (code != 0) {
                return@withLock AgentVirtualScreenOutcome.Failed(
                    code = "LAUNCH_FAILED",
                    message = "启动 $packageName 失败（am start 退出码 $code）"
                )
            }
            session.launchedPackage = packageName
        }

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

        // 画面没变化时不会产生新帧：等一会儿再来，直到 waitMs 用完。
        val deadline = System.currentTimeMillis() + waitMs.coerceAtLeast(0)
        var bytes = runCatching { session.sink.captureJpeg() }.getOrNull()
        while (bytes == null && System.currentTimeMillis() < deadline) {
            clockDelay(120)
            bytes = runCatching { session.sink.captureJpeg() }.getOrNull()
        }
        if (bytes == null) {
            return AgentVirtualScreenOutcome.Seen(
                text = "虚拟屏 ${session.geometry.width}x${session.geometry.height} 当前没有新帧" +
                    "（画面没变化时不会产生新帧，可先 open/tap 再抓）",
                imageDataUrl = null,
                widthPx = session.geometry.width,
                heightPx = session.geometry.height
            )
        }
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
        inject(sessionKey, "input -d %d tap $x $y") { "已在虚拟屏上点击 ($x, $y)。" }

    override suspend fun swipe(
        sessionKey: String,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int
    ): AgentVirtualScreenOutcome =
        inject(sessionKey, "input -d %d swipe $x1 $y1 $x2 $y2 $durationMs") {
            "已在虚拟屏上滑动 ($x1,$y1) → ($x2,$y2)。"
        }

    override suspend fun key(sessionKey: String, keyName: String): AgentVirtualScreenOutcome {
        val code = when (keyName) {
            "BACK" -> "KEYCODE_BACK"
            "HOME" -> "KEYCODE_HOME"
            "APP_SWITCH" -> "KEYCODE_APP_SWITCH"
            else -> "KEYCODE_ENTER"
        }
        return inject(sessionKey, "input -d %d keyevent $code") { "已向虚拟屏发送 $keyName。" }
    }

    override suspend fun close(sessionKey: String): AgentVirtualScreenOutcome = mutex.withLock {
        val session = sessions.remove(sessionKey)
            ?: return@withLock AgentVirtualScreenOutcome.Done("这个会话本来就没有在跑虚拟屏。")
        runCatching { session.sink.close() }
        gatewayProvider()?.let { gateway -> runCatching { gateway.destroyDisplay(session.displayId) } }
        AgentVirtualScreenOutcome.Done("已关闭虚拟屏。")
    }

    private suspend fun inject(
        sessionKey: String,
        template: String,
        success: () -> String
    ): AgentVirtualScreenOutcome = mutex.withLock {
        val session = sessions[sessionKey]
            ?: return@withLock AgentVirtualScreenOutcome.Failed(
                code = "NO_DISPLAY",
                message = "这个会话还没有虚拟屏；先 open 再注入输入"
            )
        val gateway = gatewayProvider() ?: return@withLock unavailable()
        val command = template.replace("%d", session.displayId.toString())
        val code = runCatching { gateway.runShellCommand(command) }.getOrElse { failure ->
            return@withLock AgentVirtualScreenOutcome.Failed(
                code = "PRIVILEGE_UNAVAILABLE",
                message = "注入失败：${failure.javaClass.simpleName}"
            )
        }
        if (code != 0) {
            return@withLock AgentVirtualScreenOutcome.Failed(
                code = "INPUT_INJECTION_FAILED",
                message = "`$command` 退出码 $code"
            )
        }
        AgentVirtualScreenOutcome.Done(success())
    }

    private fun unavailable(): AgentVirtualScreenOutcome =
        AgentVirtualScreenOutcome.Unavailable(
            "虚拟屏需要 Shizuku 常驻服务：请确认 Shizuku 正在运行并已授权本应用"
        )

    companion object {
        val DEFAULT_GEOMETRY = Geometry(width = 720, height = 1280, dpi = 320)
    }
}
