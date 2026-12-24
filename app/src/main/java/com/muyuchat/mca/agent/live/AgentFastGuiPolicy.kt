package com.muyuchat.mca.agent.live

/**
 * AndroidAgentScreenPort already returns text for read actions. Other ports can
 * supply both representations. Keep the image unless we have usable action labels.
 */
internal object AgentFastGuiPolicy {

    private const val MIN_RICH_A11Y_CHARS = 60

    fun isEnabled(): Boolean = AgentLiveConfig.settings.value.fastGuiModeEnabled

    /**
     * 当处于 Fast GUI 模式且无障碍树文本足够丰富时，跳过自动兜底截屏（显式 `screenshot` 动作不受影响）。
     */
    fun shouldSkipFallbackScreenshot(a11yText: String): Boolean {
        if (!isEnabled()) return false
        val meaningfulChars = a11yText.count { !it.isWhitespace() }
        if (meaningfulChars < MIN_RICH_A11Y_CHARS) return false
        return a11yText.lineSequence().count { line ->
            line.any(Char::isLetterOrDigit) && line.any(Char::isLetter)
        } >= 2
    }

    /** 追加在系统提示词末尾（不破坏 prefix cache）的极速 GUI 操作指令。 */
    const val FAST_GUI_PROMPT_DIRECTIVE: String =
        "\n\n[Fast GUI 极速模式] 在用户选择当前主屏时，优先使用无障碍语义树（device.screen read）定位控件，" +
            "仅在自绘界面或无法识别时才截图；直接输出下一步工具调用，不要写冗长解释；" +
            "若收到用户实时插话，立即按最新指令调整方向。"

    /** 根据用户在底栏「任务」胶囊旁选定的执行载体生成系统偏好提示。 */
    fun executionSurfaceDirective(): String =
        if (AgentLiveConfig.settings.value.preferVirtualScreen) {
            "[执行载体偏好] 用户当前选择了「后台虚拟屏」优先：需要操作手机应用时，优先使用 " +
                "device.virtual_screen 在后台执行（不打断用户当前主屏），虚拟屏不可用时请用户手动切换到主屏，禁止自行降级。"
        } else {
            "[执行载体偏好] 用户当前选择了「当前主屏」操作：需要操作手机界面时直接使用 " +
                "device.screen，便于用户在主屏实时查看点击高亮与交互。"
        }
}
