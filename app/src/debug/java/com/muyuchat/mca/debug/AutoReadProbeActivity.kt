package com.muyuchat.mca.debug

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaChatReading
import com.muyuchat.core.designsystem.McaChatReading
import com.muyuchat.core.designsystem.McaTheme
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearance
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearance
import com.muyuchat.feature.chat.AutoReadAloudProbe
import com.muyuchat.feature.chat.ChatSpeech
import com.muyuchat.feature.chat.LocalChatSpeech
import com.muyuchat.feature.chat.ReadAloudMenuProbe
import com.muyuchat.mca.agent.speech.ChatTtsSpeaker
import com.muyuchat.mca.appearance.AppearanceController
import com.muyuchat.mca.appearance.AppearancePreferences
import com.muyuchat.mca.appearance.SharedPreferencesAppearanceStore
import com.muyuchat.mca.speech.SPEECH_MODELS_DIR
import java.io.File

/**
 * 自动朗读 + 偏好落盘的端到端探测（仅 debug 变体）。
 *
 * 两件事一次跑完，证据看 logcat：
 *
 * 1. **自动朗读链路**：用生产 `AutoReadAloudEffect`，宿主提供真 `ChatTtsSpeaker`。
 *    `MCA-TTS: speak result=0` 与引擎回调 `MCA-TTS-PROBE` 类日志说明真的出声。
 * 2. **偏好落盘**：`AppearanceController.setChatTextScale(1.35)` 后立刻从同一个
 *    `SharedPreferencesAppearanceStore` 重新读回，打印 `1.35` 即为真机往返成功。
 *
 * 这两条正是"拖动滑杆"与"回复生成结束"在真机上最终触达的代码路径；交互事件本身到不了
 * XSpace 窗口，但路径可以被真机执行。
 */
class AutoReadProbeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val appContext = applicationContext
        // SP-TTS-STOP 的干净取证模式：显式启动时带 `--ez stop_probe_only true`。
        // 该模式只跑「speak → 800 ms → stop」与菜单预览，不挂自动朗读 effect ——
        // 否则 `AutoReadAloudEffect` 在首帧（isComplete=false）会按“新一轮开始”先 stop 一次，
        // 污染「stop 之前一直 busy」的证据。
        val stopProbeOnly = intent?.getBooleanExtra(EXTRA_STOP_PROBE_ONLY, false) == true
        // 与生产宿主同一路径：装了完整 Kokoro 时这里会走离线朗读，否则完全走系统 TTS。
        // 证据看 logcat 的 `MCA-TTS speak route=offline|system` 与 `MCA-TTS-OFFLINE stage=…`。
        //
        // 2026-11-30 修正：本探针原先**只**注入 offlineTtsRoot，所以即使云端语音已就绪，
        // 日志也只会显示 route=offline —— 那是探针缺口，不是生产行为。生产 `ChatSpeechHost`
        // 同时注入 cloudTts（来源是独立的 mca_cloud_speech.xml），这里补齐同样的注入。
        val cloudConfigStore = com.muyuchat.mca.speech.CloudSpeechConfigStore(appContext)
        val cloudTts = com.muyuchat.mca.speech.CloudTtsSpeaker(
            configReader = {
                runCatching {
                    com.muyuchat.mca.speech.CloudSpeechRuntime.configOf(cloudConfigStore)
                }.getOrElse {
                    com.muyuchat.mca.speech.CloudSpeechRuntime.configOf(
                        com.muyuchat.mca.speech.CloudSpeechStoredConfig()
                    )
                }
            },
            audioFocus = com.muyuchat.mca.speech.AndroidOfflineTtsAudioFocus(appContext)
        )
        val speaker = ChatTtsSpeaker(
            context = appContext,
            offlineTtsRoot = File(appContext.filesDir, SPEECH_MODELS_DIR),
            cloudTts = cloudTts,
            onUnavailable = { Log.w(TAG, "tts engine unavailable") }
        )
        val speech = object : ChatSpeech {
            override fun speak(text: String): Boolean {
                val accepted = speaker.speak(text)
                Log.w(TAG, "speech.speak accepted=$accepted chars=${text.length}")
                return accepted
            }

            override fun stop() {
                speaker.stop()
            }
        }

        // SP-TTS-STOP 真机取证：真的开始一次朗读，800 ms 后调用生产 stop()，
        // 把 stop 前后的 isBusy() 写进日志。断言方式（logcat）：
        //   stop-probe speak accepted=true isBusy=true
        //   stop-probe stop called isBusy=false
        val probeHandler = android.os.Handler(android.os.Looper.getMainLooper())
        Log.w(TAG, "stop-probe mode stopOnly=$stopProbeOnly before speak isBusy=${speaker.isBusy()}")
        val stopProbeAccepted = speaker.speak("这是一次停止朗读验证，八百毫秒后会被停止。")
        Log.w(TAG, "stop-probe speak accepted=$stopProbeAccepted isBusy=${speaker.isBusy()}")
        probeHandler.postDelayed({
            speaker.stop()
            Log.w(TAG, "stop-probe stop called isBusy=${speaker.isBusy()}")
        }, 800L)

        // 落盘往返：写入前后各读一次，证明值真的进了 SharedPreferences。
        // 干净 stop 取证模式不碰用户偏好，避免探针副作用干扰同一会话里的其它验证。
        val preferences = AppearancePreferences(SharedPreferencesAppearanceStore(appContext))
        val before = preferences.loadChatTextAppearance()
        val after = if (!stopProbeOnly) {
            preferences.saveChatTextAppearance(
                McaChatTextAppearance(scale = 1.35f, textColorArgb = 0xFF1A73E8.toInt())
            )
            preferences.loadChatTextAppearance().also { saved ->
                Log.w(
                    TAG,
                    "scale before=${before.normalizedScale} after=${saved.normalizedScale} " +
                        "colorAfter=${saved.textColorArgb}"
                )
            }
        } else {
            before
        }
        if (!stopProbeOnly) {
            // 探测用的值不留在用户偏好里：2 秒后恢复默认（1.0、跟随主题），并把恢复结果记进日志。
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                preferences.saveChatTextAppearance(McaChatTextAppearance.Default)
                val restored = preferences.loadChatTextAppearance()
                Log.w(
                    TAG,
                    "restored scale=${restored.normalizedScale} color=${restored.textColorArgb} " +
                        "isDefault=${restored.isDefault}"
                )
            }, 2_000L)
        }

        val completedState = androidx.compose.runtime.mutableStateOf(stopProbeOnly)
        if (!stopProbeOnly) {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                completedState.value = true
            }, 1_500L)
        }
        setContent {
            McaTheme {
                CompositionLocalProvider(
                    LocalChatSpeech provides speech,
                    LocalMcaChatReading provides McaChatReading(autoReadAloud = true, speechRate = 1.0f),
                    LocalMcaChatTextAppearance provides after
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            if (stopProbeOnly) "朗读停止探测" else "自动朗读 + 落盘探测",
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            if (stopProbeOnly) {
                                "仅取证 speak → 800 ms → stop；isBusy 前后值在 logcat。"
                            } else {
                                "落盘：写入 1.35 后读回 ${after.normalizedScale}；" +
                                    "颜色 ${after.textColorArgb}"
                            },
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (!stopProbeOnly) {
                            Text(
                                "自动朗读：开启，文本完成即触发；证据在 logcat 的 MCA-TTS / MCA-AUTOREAD。",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            // 生产同一条效果：先以"生成中"渲染 1.5 秒，再翻成"完成"，模拟真实的
                            // 流式收尾那一帧（首帧就完成的历史消息不会念，见 AutoReadAloudEffect）。
                            AutoReadAloudProbe(
                                text = "这是一次自动朗读测试，回复已完成。",
                                isComplete = completedState.value
                            )
                        }
                        // SP-TTS-STOP 菜单截图：生产 AssistantActionRow + 生产朗读菜单项，
                        // 朗读端口固定 speaking=true。点右侧「更多消息操作」后菜单显示「停止朗读」。
                        androidx.compose.material3.Text(
                            "朗读菜单预览（点右侧更多按钮应看到「停止朗读」）",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        ReadAloudMenuProbe()
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "MCA-AUTOREAD-PROBE"

        /** `--ez stop_probe_only true`：只跑 stop 取证，不挂自动朗读 effect。 */
        const val EXTRA_STOP_PROBE_ONLY = "stop_probe_only"
    }
}
