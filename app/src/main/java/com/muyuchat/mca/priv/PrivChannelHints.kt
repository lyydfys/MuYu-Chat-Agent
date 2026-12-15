package com.muyuchat.mca.priv

/**
 * 把通道状态翻译成「接下来该做什么」。
 *
 * UI 不直接读 `PrivChannelState`：它需要的是**一句动作**（去执行哪条命令 / 去哪开什么 /
 * 已经就绪什么都不用做）。把这段语义独立出来，就能在 JVM 上把四种状态 × 是否装过外部特权服务
 * 的组合全部钉住，而不必为了改一句文案去真机点一遍。
 */
internal object PrivChannelHints {

    /** 用户可理解的动作类型。UI 按它选按钮，不靠字符串匹配。 */
    enum class Action {
        /** 通道已就绪，无需操作。 */
        NONE,
        /** 需要用户执行一次启动脚本。 */
        RUN_SCRIPT,
        /** 安装包里的服务端缺失，属于构建/安装问题。 */
        REPORT_ASSET_MISSING,
        /** 通道返回了具体错误（例如 token 不匹配）。 */
        RETRY_OR_CHECK
    }

    data class Hint(
        val action: Action,
        /** 需要展示/复制给用户的脚本路径；只有 [Action.RUN_SCRIPT] 才有。 */
        val scriptPath: String?,
        /** 给 UI 的稳定原因码（i18n 层按它取文案）。 */
        val reasonCode: String
    )

    fun of(state: PrivChannelState): Hint = when (state) {
        PrivChannelState.Probing -> Hint(Action.NONE, null, "probing")
        PrivChannelState.Ready -> Hint(Action.NONE, null, "ready")
        PrivChannelState.NotStaged -> Hint(Action.REPORT_ASSET_MISSING, null, "asset-missing")
        is PrivChannelState.AwaitingStart ->
            Hint(Action.RUN_SCRIPT, state.scriptPath, "awaiting-start")
        is PrivChannelState.Failed ->
            Hint(Action.RETRY_OR_CHECK, null, state.reason.ifBlank { "unknown" })
    }

    /**
     * 面板要不要把这行算进「已就绪」。
     *
     * 内置通道就绪**或** 外部特权服务已授权，都算这一项完成 —— 两者是同一能力的两条实现路径，
     * 不是两个能力。把任何一个算成"缺一项"，用户就永远看到 2/3。
     */
    fun satisfied(state: PrivChannelState, externalPrivilegeAuthorized: Boolean): Boolean =
        externalPrivilegeAuthorized || state == PrivChannelState.Ready
}
