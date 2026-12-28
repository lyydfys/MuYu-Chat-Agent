package com.muyuchat.mca.agent.live

/**
 * Frozen execution-surface preference captured per task (S06).
 *
 * Precedence at task submission time:
 * explicit user choice > template suggestion > global default.
 */
enum class AgentExecutionSurfacePreference {
    VIRTUAL_SCREEN,
    MAIN_SCREEN
}

/** Records where a task's frozen [AgentExecutionSurfacePreference] came from. */
enum class AgentSurfaceSource {
    GLOBAL_DEFAULT,
    TEMPLATE_SUGGESTION,
    EXPLICIT_USER_CHOICE,
    LEGACY_SNAPSHOT
}

/**
 * Immutable per-task execution policy frozen when a task is submitted.
 *
 * Subsequent changes to [AgentLiveConfig.settings] affect only newly submitted tasks and never
 * mutate an already running or suspended task's surface or Fast GUI choice.
 */
data class AgentTaskExecutionPolicy(
    val fastGuiEnabled: Boolean,
    val surfacePreference: AgentExecutionSurfacePreference,
    val surfaceSource: AgentSurfaceSource,
    val frozenAtMillis: Long
) {
    val preferVirtualScreen: Boolean
        get() = surfacePreference == AgentExecutionSurfacePreference.VIRTUAL_SCREEN

    companion object {
        fun freeze(
            globalSettings: AgentLiveSettings,
            explicitUserChoice: AgentExecutionSurfacePreference? = null,
            templateSuggestion: AgentExecutionSurfacePreference? = null,
            frozenAtMillis: Long
        ): AgentTaskExecutionPolicy {
            val (surface, source) = when {
                explicitUserChoice != null ->
                    explicitUserChoice to AgentSurfaceSource.EXPLICIT_USER_CHOICE
                templateSuggestion != null ->
                    templateSuggestion to AgentSurfaceSource.TEMPLATE_SUGGESTION
                else -> {
                    val pref = if (globalSettings.preferVirtualScreen) {
                        AgentExecutionSurfacePreference.VIRTUAL_SCREEN
                    } else {
                        AgentExecutionSurfacePreference.MAIN_SCREEN
                    }
                    pref to AgentSurfaceSource.GLOBAL_DEFAULT
                }
            }
            return AgentTaskExecutionPolicy(
                fastGuiEnabled = globalSettings.fastGuiModeEnabled,
                surfacePreference = surface,
                surfaceSource = source,
                frozenAtMillis = frozenAtMillis
            )
        }

        /**
         * Compatibility snapshot for pre-S06 tasks that lack frozen policy fields.
         * Reads the current settings once and marks [surfaceSource] as [AgentSurfaceSource.LEGACY_SNAPSHOT].
         */
        fun legacySnapshot(
            globalSettings: AgentLiveSettings,
            frozenAtMillis: Long
        ): AgentTaskExecutionPolicy = AgentTaskExecutionPolicy(
            fastGuiEnabled = globalSettings.fastGuiModeEnabled,
            surfacePreference = if (globalSettings.preferVirtualScreen) {
                AgentExecutionSurfacePreference.VIRTUAL_SCREEN
            } else {
                AgentExecutionSurfacePreference.MAIN_SCREEN
            },
            surfaceSource = AgentSurfaceSource.LEGACY_SNAPSHOT,
            frozenAtMillis = frozenAtMillis
        )
    }
}

/**
 * Separates floating-overlay display permission from screen-execution capability.
 *
 * Missing overlay permission only affects floating UI presentation and must NEVER block
 * main-screen or virtual-screen execution.
 */
data class AgentScreenCapabilityState(
    val overlayPermissionGranted: Boolean,
    val mainScreenExecutionReady: Boolean,
    val virtualScreenExecutionReady: Boolean,
    val unavailableReason: String? = null
) {
    val canDisplayOverlay: Boolean
        get() = overlayPermissionGranted

    fun canExecuteOn(surface: AgentExecutionSurfacePreference): Boolean = when (surface) {
        AgentExecutionSurfacePreference.MAIN_SCREEN -> mainScreenExecutionReady
        AgentExecutionSurfacePreference.VIRTUAL_SCREEN -> virtualScreenExecutionReady
    }
}

/** Result of checking whether a task's frozen surface can execute right now. */
sealed interface AgentSurfaceCheckResult {
    data class Ready(
        val surface: AgentExecutionSurfacePreference,
        val overlayAvailable: Boolean
    ) : AgentSurfaceCheckResult

    data class Unavailable(
        val requestedSurface: AgentExecutionSurfacePreference,
        val reason: String,
        val canOfferMainScreenSwitch: Boolean
    ) : AgentSurfaceCheckResult
}

/**
 * AndroidAgentScreenPort already returns text for read actions. Other ports can
 * supply both representations. Keep the image unless we have usable action labels.
 */
internal object AgentFastGuiPolicy {

    private const val MIN_RICH_A11Y_CHARS = 60

    fun isEnabled(): Boolean = AgentLiveConfig.settings.value.fastGuiModeEnabled

    fun isEnabled(policy: AgentTaskExecutionPolicy): Boolean = policy.fastGuiEnabled

    fun freezeForTask(
        explicitUserChoice: AgentExecutionSurfacePreference? = null,
        templateSuggestion: AgentExecutionSurfacePreference? = null,
        frozenAtMillis: Long
    ): AgentTaskExecutionPolicy = AgentTaskExecutionPolicy.freeze(
        globalSettings = AgentLiveConfig.settings.value,
        explicitUserChoice = explicitUserChoice,
        templateSuggestion = templateSuggestion,
        frozenAtMillis = frozenAtMillis
    )

    /**
     * 当处于 Fast GUI 模式且无障碍树文本足够丰富时，跳过自动兜底截屏（显式 `screenshot` 动作不受影响）。
     */
    fun shouldSkipFallbackScreenshot(a11yText: String): Boolean =
        shouldSkipFallbackScreenshot(a11yText = a11yText, fastGuiEnabled = isEnabled())

    /**
     * Frozen per-task policy overload: never reads mutable global settings mid-task.
     */
    fun shouldSkipFallbackScreenshot(
        a11yText: String,
        policy: AgentTaskExecutionPolicy
    ): Boolean = shouldSkipFallbackScreenshot(a11yText = a11yText, fastGuiEnabled = policy.fastGuiEnabled)

    private fun shouldSkipFallbackScreenshot(a11yText: String, fastGuiEnabled: Boolean): Boolean {
        if (!fastGuiEnabled) return false
        val meaningfulChars = a11yText.count { !it.isWhitespace() }
        if (meaningfulChars < MIN_RICH_A11Y_CHARS) return false
        return a11yText.lineSequence().count { line ->
            line.any(Char::isLetterOrDigit) && line.any(Char::isLetter)
        } >= 2
    }

    /**
     * Verifies whether the task's frozen surface is currently ready without silently switching surfaces.
     * Overlay permission is reported independently via [AgentSurfaceCheckResult.Ready.overlayAvailable].
     */
    fun evaluateSurface(
        policy: AgentTaskExecutionPolicy,
        capabilities: AgentScreenCapabilityState
    ): AgentSurfaceCheckResult = when (policy.surfacePreference) {
        AgentExecutionSurfacePreference.VIRTUAL_SCREEN -> {
            if (capabilities.virtualScreenExecutionReady) {
                AgentSurfaceCheckResult.Ready(
                    surface = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
                    overlayAvailable = capabilities.overlayPermissionGranted
                )
            } else {
                AgentSurfaceCheckResult.Unavailable(
                    requestedSurface = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
                    reason = capabilities.unavailableReason?.takeIf { it.isNotBlank() }
                        ?: "后台虚拟屏执行通道当前不可用；未经用户确认禁止自动切换到主屏。",
                    canOfferMainScreenSwitch = capabilities.mainScreenExecutionReady
                )
            }
        }

        AgentExecutionSurfacePreference.MAIN_SCREEN -> {
            if (capabilities.mainScreenExecutionReady) {
                AgentSurfaceCheckResult.Ready(
                    surface = AgentExecutionSurfacePreference.MAIN_SCREEN,
                    overlayAvailable = capabilities.overlayPermissionGranted
                )
            } else {
                AgentSurfaceCheckResult.Unavailable(
                    requestedSurface = AgentExecutionSurfacePreference.MAIN_SCREEN,
                    reason = capabilities.unavailableReason?.takeIf { it.isNotBlank() }
                        ?: "主屏无障碍执行通道当前不可用。",
                    canOfferMainScreenSwitch = false
                )
            }
        }
    }

    /** 追加在系统提示词末尾（不破坏 prefix cache）的极速 GUI 操作指令。 */
    const val FAST_GUI_PROMPT_DIRECTIVE: String =
        "\n\n[Fast GUI 极速模式] 在用户选择当前主屏时，优先使用无障碍语义树（device.screen read）定位控件，" +
            "仅在自绘界面或无法识别时才截图；直接输出下一步工具调用，不要写冗长解释；" +
            "若收到用户实时插话，立即按最新指令调整方向。"

    fun fastGuiPromptDirective(policy: AgentTaskExecutionPolicy): String =
        if (policy.fastGuiEnabled) FAST_GUI_PROMPT_DIRECTIVE else ""

    /** 根据用户在底栏「任务」胶囊旁选定的执行载体生成系统偏好提示。 */
    fun executionSurfaceDirective(): String = executionSurfaceDirective(
        if (AgentLiveConfig.settings.value.preferVirtualScreen) {
            AgentExecutionSurfacePreference.VIRTUAL_SCREEN
        } else {
            AgentExecutionSurfacePreference.MAIN_SCREEN
        }
    )

    /** Frozen per-task policy overload for prompt generation. */
    fun executionSurfaceDirective(policy: AgentTaskExecutionPolicy): String =
        executionSurfaceDirective(policy.surfacePreference)

    fun executionSurfaceDirective(surface: AgentExecutionSurfacePreference): String =
        when (surface) {
            AgentExecutionSurfacePreference.VIRTUAL_SCREEN ->
                "[执行载体偏好] 用户当前选择了「后台虚拟屏」优先：需要操作手机应用时，优先使用 " +
                    "device.virtual_screen 在后台执行（不打断用户当前主屏），虚拟屏不可用时请用户手动切换到主屏，禁止自行降级。"

            AgentExecutionSurfacePreference.MAIN_SCREEN ->
                "[执行载体偏好] 用户当前选择了「当前主屏」操作：需要操作手机界面时直接使用 " +
                    "device.screen，便于用户在主屏实时查看点击高亮与交互。"
        }
}
