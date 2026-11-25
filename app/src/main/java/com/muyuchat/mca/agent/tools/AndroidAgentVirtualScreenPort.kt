package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.vscreen.DshVscreenCreateRequest
import com.muyuchat.core.dsh.vscreen.DshVscreenFrameInfo
import com.muyuchat.core.dsh.vscreen.DshVscreenGeometry
import com.muyuchat.core.dsh.vscreen.DshVscreenKey
import com.muyuchat.core.dsh.vscreen.DshVscreenKeyRequest
import com.muyuchat.core.dsh.vscreen.DshVscreenLaunchRequest
import com.muyuchat.core.dsh.vscreen.DshVscreenOrientation
import com.muyuchat.core.dsh.vscreen.DshVscreenResult
import com.muyuchat.core.dsh.vscreen.DshVscreenSeeRequest
import com.muyuchat.core.dsh.vscreen.DshVscreenState
import com.muyuchat.core.dsh.vscreen.DshVscreenSwipeRequest
import com.muyuchat.core.dsh.vscreen.DshVscreenTapRequest
import com.muyuchat.core.dsh.vscreen.VirtualScreenOwner

/**
 * 把 `core:dsh-vscreen` 的 `VirtualScreenOwner` 接到 Agent 工具上。
 *
 * ## 为什么用 `ownerProvider` 而不是直接持有
 *
 * owner 的生命周期跟着特权通道（内置通道优先、Shizuku 后备）走：通道断开时它会被回收，
 * 重连后是**新的实例**。
 * 直接持有旧实例会让工具在断开后一直对着一个死对象操作。每次调用现取，拿不到就是
 * [AgentVirtualScreenOutcome.Unavailable] —— 文案同时说明"内置通道没启动"和"后备的 Shizuku
 * 没授权"，模型据此把用户引到正确的那个开关。
 *
 * ## 抓帧为什么要编码
 *
 * `see` 拿到的是**帧文件路径**。工具层要的是能进模型的东西：这里编码成
 * `data:image/jpeg;base64,…`，再由模型请求那一层转成附件（见 `AgentToolOutputImageExtraction`）。
 * 编码与读取都是可注入的，所以本类可以在 JVM 上测。
 */
/**
 * 旧的 MediaProjection 实现。
 *
 * 生产已改用 [ShellAgentVirtualScreenPort]；本类保留作为对照与回退路径。
 * 它的显示是**进程级单例**（一块屏），所以 `sessionKey` 在这里被忽略——
 * 这也正是它不能再作为并发默认实现的原因。
 */
class AndroidAgentVirtualScreenPort(
    private val ownerProvider: suspend () -> VirtualScreenOwner?,
    private val encodeImage: (ByteArray) -> String? = { bytes ->
        encodeScreenshotForModelWithin(bytes, AgentScreenTool.MAX_IMAGE_DATA_URL_BYTES)
    },
    private val readFrameBytes: (String) -> ByteArray? = { path ->
        runCatching { java.io.File(path).readBytes() }.getOrNull()
    },
    private val defaultGeometry: () -> DshVscreenGeometry = { DEFAULT_GEOMETRY }
) : AgentVirtualScreenPort {

    override suspend fun status(sessionKey: String): AgentVirtualScreenOutcome {
        val owner = ownerProvider() ?: return unavailable()
        return when (val result = owner.status()) {
            is DshVscreenResult.Failure -> failed(result)
            is DshVscreenResult.Success -> {
                val info = result.value
                val geometry = info.geometry
                AgentVirtualScreenOutcome.Status(
                    active = info.running &&
                        info.state != DshVscreenState.CLOSED &&
                        info.state != DshVscreenState.FAILED,
                    displayId = info.displayId,
                    widthPx = geometry?.width ?: 0,
                    heightPx = geometry?.height ?: 0,
                    privilegeReady = info.transport?.privileged == true,
                    hostsTasks = info.hostsTasks,
                    detail = "${info.state.name.lowercase()}" +
                        (if (info.hasFrame) "，已有画面" else "，还没有画面")
                )
            }
        }
    }

    override suspend fun open(
        sessionKey: String,
        packageName: String?,
        width: Int?,
        height: Int?,
        dpi: Int?,
        orientation: String?
    ): AgentVirtualScreenOutcome {
        val owner = ownerProvider() ?: return unavailable()
        val existing = owner.status()
        val activeDisplay = (existing as? DshVscreenResult.Success)?.value
            ?.takeIf { it.running && it.state != DshVscreenState.CLOSED }
        var displayId = 0
        var geometry = defaultGeometry()
        if (activeDisplay != null) {
            // 复用而不是重开：重建会先销毁用户可能正在依赖的会话。
            displayId = activeDisplay.displayId
            geometry = activeDisplay.geometry ?: defaultGeometry()
        } else {
            val requested = defaultGeometry().copy(
                width = width ?: defaultGeometry().width,
                height = height ?: defaultGeometry().height,
                dpi = dpi ?: defaultGeometry().dpi,
                orientation = when (orientation) {
                    "LANDSCAPE" -> DshVscreenOrientation.LANDSCAPE
                    "PORTRAIT" -> DshVscreenOrientation.PORTRAIT
                    else -> defaultGeometry().orientation
                }
            )
            when (val created = owner.create(
                DshVscreenCreateRequest(
                    geometry = requested,
                    explicitOrientation = orientation != null
                )
            )) {
                is DshVscreenResult.Failure -> return failed(created)
                is DshVscreenResult.Success -> {
                    displayId = created.value.displayId
                    geometry = created.value.geometry
                }
            }
        }
        // 以 launch 的返回为准：创建时能建屏不代表这个屏**能承载**被启动的应用。
        // Android 14+ 的 MediaProjection 虚拟屏 canHostTasks=false，`am start` 会"成功"
        // 但应用不会出现在这个屏上（真机 2026-11-15 实测）。
        var hostsTasks = false
        if (packageName != null) {
            when (val launched = owner.launch(DshVscreenLaunchRequest(packageName))) {
                is DshVscreenResult.Failure -> return failed(launched)
                is DshVscreenResult.Success -> hostsTasks = launched.value.hostsTasks
            }
        } else {
            hostsTasks = (owner.status() as? DshVscreenResult.Success)?.value?.hostsTasks == true
        }
        return AgentVirtualScreenOutcome.Opened(
            displayId = displayId,
            widthPx = geometry.width,
            heightPx = geometry.height,
            launched = packageName,
            hostsTasks = hostsTasks
        )
    }

    override suspend fun see(sessionKey: String, waitMs: Long): AgentVirtualScreenOutcome {
        val owner = ownerProvider() ?: return unavailable()
        return when (val result = owner.see(DshVscreenSeeRequest(waitMs = waitMs, grid = false))) {
            is DshVscreenResult.Failure -> failed(result)
            is DshVscreenResult.Success -> seen(result.value)
        }
    }

    override suspend fun tap(sessionKey: String, x: Int, y: Int): AgentVirtualScreenOutcome {
        val owner = ownerProvider() ?: return unavailable()
        return done(owner.tap(DshVscreenTapRequest(x = x, y = y)), "已在虚拟屏上点击 ($x, $y)。")
    }

    override suspend fun swipe(
        sessionKey: String,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int
    ): AgentVirtualScreenOutcome {
        val owner = ownerProvider() ?: return unavailable()
        return done(
            owner.swipe(
                DshVscreenSwipeRequest(
                    x1 = x1, y1 = y1, x2 = x2, y2 = y2, durationMillis = durationMs
                )
            ),
            "已在虚拟屏上滑动 ($x1,$y1) → ($x2,$y2)。"
        )
    }

    override suspend fun key(sessionKey: String, keyName: String): AgentVirtualScreenOutcome {
        val owner = ownerProvider() ?: return unavailable()
        val key = when (keyName) {
            "BACK" -> DshVscreenKey.BACK
            "HOME" -> DshVscreenKey.HOME
            "APP_SWITCH" -> DshVscreenKey.APP_SWITCH
            else -> DshVscreenKey.ENTER
        }
        return done(owner.key(DshVscreenKeyRequest(key)), "已向虚拟屏发送 $keyName。")
    }

    override suspend fun close(sessionKey: String): AgentVirtualScreenOutcome {
        val owner = ownerProvider() ?: return unavailable()
        return done(owner.close(), "已关闭虚拟屏。")
    }

    private fun seen(frame: DshVscreenFrameInfo): AgentVirtualScreenOutcome {
        val bytes = readFrameBytes(frame.path)
        val dataUrl = bytes?.let(encodeImage)
        val text = "虚拟屏画面 ${frame.screenWidth}x${frame.screenHeight}" +
            "（帧 ${frame.imageWidth}x${frame.imageHeight}）" +
            if (dataUrl == null) "，像素不可用，只能给出尺寸" else ""
        return AgentVirtualScreenOutcome.Seen(
            text = text,
            imageDataUrl = dataUrl,
            widthPx = frame.screenWidth,
            heightPx = frame.screenHeight
        )
    }

    private fun done(
        result: DshVscreenResult<Unit>,
        detail: String
    ): AgentVirtualScreenOutcome = when (result) {
        is DshVscreenResult.Failure -> failed(result)
        is DshVscreenResult.Success -> AgentVirtualScreenOutcome.Done(detail)
    }

    private fun failed(failure: DshVscreenResult.Failure): AgentVirtualScreenOutcome {
        // 截屏授权只能由用户完成，所以失败信息必须带上**具体去哪点**。
        // 只说 "consent has not been granted" 会让模型和用户都不知道下一步做什么。
        val whereToGrant = if (failure.code.name == "CONSENT_REQUIRED") {
            "；请让用户到「应用菜单 → DSH 工作区 → 授予屏幕捕获」完成一次授权" +
                "（系统会弹「开始录制/投放」确认框），授权后重试"
        } else {
            ""
        }
        return AgentVirtualScreenOutcome.Failed(
            code = failure.code.name,
            message = failure.message + (failure.hint?.let { "（$it）" } ?: "") + whereToGrant
        )
    }

    private fun unavailable(): AgentVirtualScreenOutcome =
        AgentVirtualScreenOutcome.Unavailable(
            "特权通道未就绪：内置通道未启动（在「Agent 配置」里按引导卡启动一次），" +
                "或作为后备的 Shizuku 未运行/未授权"
        )

    companion object {
        /** 16:9 竖屏，与真机常见分辨率接近；调用方可用 width/height/dpi 覆盖。 */
        val DEFAULT_GEOMETRY: DshVscreenGeometry = DshVscreenGeometry(
            width = 720,
            height = 1280,
            dpi = 320,
            orientation = DshVscreenOrientation.PORTRAIT
        )
    }
}
