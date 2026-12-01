package com.muyuchat.mca

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.feature.chat.ChatSpeech
import com.muyuchat.feature.chat.LocalChatSpeech
import com.muyuchat.mca.agent.speech.ChatTtsSpeaker
import com.muyuchat.mca.speech.SPEECH_MODELS_DIR
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * 把平台 TTS 接到聊天页的「朗读回答」上。
 *
 * ## 为什么是一个独立的宿主
 *
 * `feature:chat` 不能依赖 `app`，所以朗读实现只能从上层注入；中间要穿过
 * `app → 会话屏 → 消息列表 → 气泡 → 操作行` 五层。用 `CompositionLocal` 注入，
 * **中间层一行都不用改**，只有这一处提供、操作行一处取用。
 *
 * ## 生命周期
 *
 * `TextToSpeech` 会绑定一个系统服务，必须在离开组合时 `shutdown`，否则泄漏。
 * 这里用 `DisposableEffect` 精确跟着宿主节点走。
 *
 * ## 引擎缺失时**要说出来**
 *
 * 2026-11-13 真机：本机只有一个引擎（`com.xiaomi.mibrain.speech/.tts.TtsService`），
 * 服务声明公开可绑、包也已 `pm enable`，但 `TextToSpeech` 初始化仍稳定返回 `-1`；
 * 设备上没有第二个引擎可回退。
 *
 * 此前这条路径完全静默 —— 用户点了「朗读回答」毫无反应，无法判断是没声音还是点坏了。
 * 现在 [ChatTtsSpeaker] 会枚举所有引擎逐个尝试，全部失败时回调 `onUnavailable`，
 * 由这里弹一条可见提示。
 *
 * ## 离线优先（Kokoro）
 *
 * 根目录指向 `filesDir/speech-models`：[ChatTtsSpeaker] 每次朗读前重新判定磁盘，
 * 装了完整 Kokoro 就走进离线合成，否则**一行都不改**地走上面的系统路径。
 * 进入组合时先在 IO 线程读一次判定：系统 TTS 起不来但离线可用时，可用性置 `true`，
 * 设置页不会继续显示「本机没有可用语音引擎」（真正能否出声仍以 speak 回执为准）。
 *
 * 音色由 [SpeechVoiceStore] 持有；这里把它的读取入口注入 [ChatTtsSpeaker]，所以设置页切音色后
 * **下一次朗读**（聊天朗读或试听）立即换声，不需要重建本 composer 或 native 引擎。
 * 设置页的「试听」复用同一个 `ChatSpeech` 端口（`LocalChatSpeech`），不另起一套播放器。
 */
@Composable
internal fun ChatSpeechHost(content: @Composable () -> Unit) {
    val context = LocalContext.current
    // 主线程投递：TTS 回调线程不能直接改 Compose 状态或发反馈。
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val notify = com.muyuchat.core.designsystem.rememberMcaNotify()
    val unavailableLabel = androidx.compose.ui.res.stringResource(
        com.muyuchat.mca.R.string.chat_speech_unavailable
    )
    // 音色偏好的唯一读写入口；与档位共用 mca_speech.xml（见 SpeechVoiceStore）。
    val voiceStore = remember(context) { com.muyuchat.mca.speech.SpeechVoiceStore(context) }
    // 云端朗读（SP-CLOUD-SEP）：地址、密钥、开关、模型与音色全部在云端语音**自己的**配置
    // （mca_cloud_speech.xml，CloudSpeechConfigStore）；不再读云端聊天/生图的 mca_cloud_api。
    // 判据每次朗读前重新读，默认关闭时完全不参与。
    val cloudConfigStore = remember(context) {
        com.muyuchat.mca.speech.CloudSpeechConfigStore(context)
    }
    val cloudSpeaker = remember(context, cloudConfigStore) {
        com.muyuchat.mca.speech.CloudTtsSpeaker(
            configReader = {
                runCatching {
                    com.muyuchat.mca.speech.CloudSpeechRuntime.configOf(cloudConfigStore)
                }.getOrElse {
                    com.muyuchat.mca.speech.CloudSpeechRuntime.configOf(
                        com.muyuchat.mca.speech.CloudSpeechStoredConfig()
                    )
                }
            },
            audioFocus = com.muyuchat.mca.speech.AndroidOfflineTtsAudioFocus(context)
        )
    }
    // 懒初始化：ChatTtsSpeaker 直到第一次 speak 才真正建引擎，
    // 所以这里持有实例不会在启动时绑定系统服务。
    // 引擎可用性：null=还没试过，false=全部引擎起不来。设置页据此显示常驻提示（不只弹一次 Toast）。
    val engineAvailableState = remember { androidx.compose.runtime.mutableStateOf<Boolean?>(null) }
    val engineAvailable: Boolean? = engineAvailableState.value
    val speaker = remember(context, voiceStore, cloudSpeaker) {
        ChatTtsSpeaker(
            context = context,
            offlineTtsRoot = File(context.filesDir, SPEECH_MODELS_DIR),
            // 音色：每次朗读前读偏好；默认 zf_001，无效值由 OfflineTtsSpeaker 归一化。
            offlineSpeakerId = voiceStore::read,
            // 云端只借用现有云端模型的地址与密钥；判据不通过时完全不参与（默认关闭）。
            cloudTts = cloudSpeaker,
            // 走应用自己的反馈层（`McaFeedbackLayer` 在 FirstRunHost 里已装好），不再用平台 Toast：
            // design-system 的 visual-debt ratchet 把整个工作区的 Toast 调用基线钉在 0，
            // 一条 Toast 就会让 `McaVisualDebtRatchetContractTest` 失败（2026-12-01 全量测试踩到）。
            // `onUnavailable` 来自 TTS 回调线程，所以先切回主线程再投递。
            onUnavailable = {
                engineAvailableState.value = false
                mainHandler.post { notify(unavailableLabel) }
            }
        )
    }
    DisposableEffect(speaker) {
        onDispose { speaker.release() }
    }
    // 朗读中状态：整条链路唯一的 UI 投影，气泡菜单只读它来决定显示「朗读回答」还是「停止朗读」。
    // 三级引擎的忙碌判据在 speaker 内部（云端/离线 worker + 系统 TTS 回调），这里每 250 ms
    // 只读一次 `isBusy()`；LaunchedEffect 跟随组合生命周期取消，不新增线程、不阻塞主线程。
    val speakingState = remember { mutableStateOf(false) }
    LaunchedEffect(speaker) {
        while (isActive) {
            speakingState.value = speaker.isBusy()
            delay(SPEAKING_POLL_INTERVAL_MILLIS)
        }
    }
    // 系统 TTS 不可用但离线朗读/云端朗读可用时，不得继续显示「不可用」：判据放 IO 线程，
    // 命中才把可用性置 true；都没配好时这次 effect 什么都不做（与接线前一致）。
    LaunchedEffect(speaker, voiceStore, cloudSpeaker, cloudConfigStore) {
        val ready = withContext(Dispatchers.IO) {
            // 预热偏好（首次读盘不在朗读时的主线程上）并读一次可用性；坏值会被就地规范化。
            voiceStore.read()
            // 云端配置也要预热：首次朗读读盘不能落主线程（与离线音色同一条规则）。
            com.muyuchat.mca.speech.CloudSpeechRuntime.configOf(cloudConfigStore)
            speaker.hasOfflineTtsAvailable() || speaker.hasCloudTtsAvailable()
        }
        if (ready) {
            engineAvailableState.value = true
            android.util.Log.i(TAG, "offline/cloud TTS usable; speech availability no longer depends on system TTS")
        }
    }
    // 语速来自外观页的朗读偏好；变化时立即作用到已建好的引擎，尚未建好则记下等初始化后补用。
    val reading = com.muyuchat.core.designsystem.LocalMcaChatReading.current
    LaunchedEffect(speaker, reading.normalizedSpeechRate) {
        speaker.setSpeechRate(reading.normalizedSpeechRate)
    }
    val speech = remember(speaker, speakingState) {
        object : ChatSpeech {
            override val speaking: State<Boolean> = speakingState

            override fun speak(text: String): Boolean {
                val accepted = speaker.speak(text)
                if (accepted) {
                    engineAvailableState.value = true
                    // 入队成功就先置 true，避免轮询间隔里菜单还显示「朗读回答」而错过停止入口。
                    speakingState.value = true
                }
                return accepted
            }

            override fun stop() {
                speaker.stop()
                // 停止是幂等的：重复点只会再次停掉一个已经空闲的引擎，状态直接落回 false。
                speakingState.value = false
            }
        }
    }
    CompositionLocalProvider(
        LocalChatSpeech provides speech,
        com.muyuchat.core.designsystem.LocalMcaSpeechEngineAvailable provides engineAvailable
    ) {
        content()
    }
}

private const val TAG = "MCA-TTS"

/**
 * `isBusy()` 的轮询间隔。
 *
 * 200–300 ms 足以让「播完自动变回朗读回答」看起来是即时的，又不会把主线程拖进忙轮询：
 * 每次只读一个 volatile 标记，然后 [delay] 让出线程。
 */
private const val SPEAKING_POLL_INTERVAL_MILLIS = 250L
