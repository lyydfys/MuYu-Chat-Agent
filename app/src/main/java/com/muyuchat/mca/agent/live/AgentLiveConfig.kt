package com.muyuchat.mca.agent.live

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 实时副驾 + 虚拟屏小窗 + Fast GUI 模式的持久化配置。
 */
data class AgentLiveSettings(
    /** 开启主屏实时浮层（顶部控制条 + 点击高亮涟漪标注 + 急停键）。 */
    val liveOverlayEnabled: Boolean = true,
    /** 后台虚拟屏启动时自动展开悬浮小窗；关闭时默认收起为控制条按钮，随时可手动点开。 */
    val virtualScreenPipAutoOpen: Boolean = true,
    /** Fast GUI 极速动作模式：无障碍语义树优先、按需截屏、精简推理输出以压低单步延迟。 */
    val fastGuiModeEnabled: Boolean = true,
    /** 实时语音插话纠偏：允许在 Agent 执行期间随时通过浮层麦克风插话改方向或喊停。 */
    val voiceSteeringEnabled: Boolean = true,
    /** 执行载体偏好：true = 优先后台虚拟屏（不占主屏），false = 优先当前主屏可见操作。 */
    val preferVirtualScreen: Boolean = true
)

internal object AgentLiveConfig {
    private const val PREFS_NAME = "mca_agent_live_prefs"
    private const val KEY_OVERLAY = "live_overlay_enabled"
    private const val KEY_VSCREEN_PIP_AUTO = "vscreen_pip_auto_open"
    private const val KEY_FAST_GUI = "fast_gui_mode_enabled"
    private const val KEY_VOICE_STEERING = "voice_steering_enabled"
    private const val KEY_PREFER_VSCREEN = "prefer_virtual_screen"

    @Volatile
    private var initialized = false

    private val _settings = MutableStateFlow(AgentLiveSettings())
    val settings: StateFlow<AgentLiveSettings> = _settings.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _settings.value = AgentLiveSettings(
                liveOverlayEnabled = prefs.getBoolean(KEY_OVERLAY, true),
                virtualScreenPipAutoOpen = prefs.getBoolean(KEY_VSCREEN_PIP_AUTO, true),
                fastGuiModeEnabled = prefs.getBoolean(KEY_FAST_GUI, true),
                voiceSteeringEnabled = prefs.getBoolean(KEY_VOICE_STEERING, true),
                preferVirtualScreen = prefs.getBoolean(KEY_PREFER_VSCREEN, true)
            )
            initialized = true
        }
    }

    @Synchronized
    fun update(context: Context, transform: (AgentLiveSettings) -> AgentLiveSettings) {
        init(context)
        val next = transform(_settings.value)
        _settings.value = next
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(KEY_OVERLAY, next.liveOverlayEnabled)
            .putBoolean(KEY_VSCREEN_PIP_AUTO, next.virtualScreenPipAutoOpen)
            .putBoolean(KEY_FAST_GUI, next.fastGuiModeEnabled)
            .putBoolean(KEY_VOICE_STEERING, next.voiceSteeringEnabled)
            .putBoolean(KEY_PREFER_VSCREEN, next.preferVirtualScreen)
            .apply()
    }
}
