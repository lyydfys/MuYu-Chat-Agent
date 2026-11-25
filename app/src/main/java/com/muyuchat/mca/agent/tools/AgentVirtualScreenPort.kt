package com.muyuchat.mca.agent.tools

/**
 * 虚拟屏的 Agent 侧端口。
 *
 * ## 为什么要有这一层
 *
 * 生产实现转发到 `core:dsh-vscreen` 的 `VirtualScreenOwner`，那是个 Android 特权通道相关
 * 的单例；直接把 `DshVscreen*` 类型漏进工具层，会让工具无法在 JVM 上测，也会把"虚拟屏协议"
 * 的演进绑到工具契约上。这一层只保留**工具真正需要的六个动作**和四种结果。
 *
 * ## 为什么每个方法都返回同一个结果类型
 *
 * 工具对"成功/不可用/失败"的处理是统一的（不可用要给出可执行的原因，失败要带错误码），
 * 让每个方法各自返回不同形状只会让工具里的分支翻倍。
 */
interface AgentVirtualScreenPort {

    /**
     * 虚拟屏当前是否在用；不可用时返回 [AgentVirtualScreenOutcome.Unavailable]。
     *
     * [sessionKey] 标识"谁在用这块屏"。它通常是 runId：并发放开后，
     * 两条 run 各自要一块**独立的**隐藏屏，否则它们会互相看到、互相点乱对方的画面。
     * 同一个 key 的动作落在同一块屏上；`close(sessionKey)` 只关自己那块。
     */
    suspend fun status(sessionKey: String): AgentVirtualScreenOutcome

    /**
     * 确保有一块虚拟屏，并在其上启动 [packageName]。
     *
     * 已经有一块时**复用**而不重建（重建会先销毁用户可能正在依赖的会话），
     * 因此 [packageName] 为空时只是"确保存在"。
     */
    suspend fun open(
        sessionKey: String,
        packageName: String?,
        width: Int?,
        height: Int?,
        dpi: Int?,
        orientation: String?
    ): AgentVirtualScreenOutcome

    /** 抓取当前画面。[waitMs] 是等待首帧的上限。 */
    suspend fun see(sessionKey: String, waitMs: Long): AgentVirtualScreenOutcome

    suspend fun tap(sessionKey: String, x: Int, y: Int): AgentVirtualScreenOutcome

    suspend fun swipe(
        sessionKey: String,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Int
    ): AgentVirtualScreenOutcome

    /** [keyName] 是 `BACK` / `HOME` / `APP_SWITCH` / `ENTER` 之一（工具层已校验）。 */
    suspend fun key(sessionKey: String, keyName: String): AgentVirtualScreenOutcome

    /** 销毁 sessionKey 的虚拟屏；幂等。 */
    suspend fun close(sessionKey: String): AgentVirtualScreenOutcome
}

/** 虚拟屏动作的结果。 */
sealed interface AgentVirtualScreenOutcome {

    data class Status(
        val active: Boolean,
        val displayId: Int,
        val widthPx: Int,
        val heightPx: Int,
        val detail: String?,
        /**
         * 这个虚拟显示能否承载被启动的应用。
         *
         * Android 14+ 上由 `MediaProjection` 建的显示被系统标记为不能承载任务：
         * `am start --display N` 会返回成功，但应用不会出现在那个屏上，投影仍在镜像主屏。
         * 为 false 时，`open` 的"已启动"是假的，模型不该据此描述画面。
         */
        val hostsTasks: Boolean = true,
        /**
         * 特权通道（内置通道优先、Shizuku 后备）当前是否可用。
         *
         * 为 false 时 `open/tap/swipe/key` **必然**失败（在隐藏显示上启动应用与注入输入都走特权 shell），
         * 而 `see` 仍可能成功（它只依赖截屏授权）。把这件事放进 status，模型就能先说明原因，
         * 而不是先撞一次 `PRIVILEGE_UNAVAILABLE` 再解释。
         */
        val privilegeReady: Boolean = false
    ) : AgentVirtualScreenOutcome

    data class Opened(
        val displayId: Int,
        val widthPx: Int,
        val heightPx: Int,
        val launched: String?,
        /** 见 [Status.hostsTasks]：false 表示"启动了但不会显示在这个屏上"。 */
        val hostsTasks: Boolean = true
    ) : AgentVirtualScreenOutcome

    /**
     * 一帧画面。
     *
     * [text] 是**对这块屏的可读描述**（虚拟屏上没有无障碍控件树，所以这里给的是帧元信息）；
     * [imageDataUrl] 是像素，视觉可用时才有。两者都不许为空时编造内容。
     */
    data class Seen(
        val text: String,
        val imageDataUrl: String?,
        val widthPx: Int,
        val heightPx: Int
    ) : AgentVirtualScreenOutcome

    data class Done(val detail: String) : AgentVirtualScreenOutcome

    /** 设备/环境根本不支持：说得越具体，模型越能告诉用户该做什么。 */
    data class Unavailable(val reason: String) : AgentVirtualScreenOutcome

    data class Failed(val code: String, val message: String) : AgentVirtualScreenOutcome
}
