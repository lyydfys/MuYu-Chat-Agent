package com.muyuchat.mca

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.chat.ChatVoiceInputListener
import com.muyuchat.feature.chat.ChatVoiceInputNotice
import com.muyuchat.feature.chat.ChatVoiceInputPort
import com.muyuchat.feature.chat.ChatVoiceInputStart
import com.muyuchat.feature.chat.ChatVoiceInputUiState
import com.muyuchat.mca.speech.CloudFirstVoiceInputPort
import com.muyuchat.mca.speech.CloudSpeechConfigStore
import com.muyuchat.mca.speech.CloudSpeechRuntime
import com.muyuchat.mca.speech.CloudSpeechStoredConfig
import com.muyuchat.mca.speech.OfflineAsrRuntime
import com.muyuchat.mca.speech.OfflineVoiceSession
import com.muyuchat.mca.speech.QnnSpeechRuntime
import com.muyuchat.mca.speech.SPEECH_MODELS_DIR
import com.muyuchat.mca.speech.SpeechLanguageStore
import com.muyuchat.mca.speech.SpeechTierStore
import com.muyuchat.mca.speech.StreamingAsrRuntime
import com.muyuchat.mca.speech.StreamingFallbackHint
import com.muyuchat.mca.speech.StreamingVoiceSession
import com.muyuchat.mca.speech.recommendedQnnHtpArch
import java.io.File

/**
 * The platform speech recognizer behind [ChatVoiceInputPort].
 *
 * ## System STT first
 *
 * This starts on the recognizer the device already ships (the same service every keyboard uses), so
 * there is no model asset to download, license or keep updated. An offline engine can replace this
 * later behind the same port; nothing in `feature:chat` names the platform.
 *
 * ## One session, owned by an id
 *
 * A session is identified by the `inputId` the composer generated. Every delivered callback is
 * checked against the live id first, so a late result from a cancelled session is dropped here rather
 * than trusted at the UI. Calls arrive on the main thread (the composer's state is Compose state) and
 * platform calls are marshalled to the main looper, because `SpeechRecognizer` requires it.
 *
 * ## Permission is requested at the moment of use, never at startup
 *
 * A press on a host that has not granted RECORD_AUDIO raises the system dialog once (through the
 * Activity result launcher this composable owns) and answers
 * [ChatVoiceInputStart.NEEDS_PERMISSION]. The entry stays visible because the user can grant and
 * retry immediately; only a host with no recognizer at all reports [ChatVoiceInputStart.UNAVAILABLE]
 * and gets the hidden-entry behaviour.
 */
private class PlatformVoiceInputPort(
    private val context: Context,
    private val isPermissionGranted: () -> Boolean,
    private val requestPermission: () -> Unit
) : ChatVoiceInputPort {

    private val mainHandler = Handler(Looper.getMainLooper())

    /** The id of the session that owns the recognizer, or null when nothing is running. */
    private var activeInputId: String? = null
    private var listener: ChatVoiceInputListener? = null
    private var recognizer: SpeechRecognizer? = null

    override fun start(inputId: String, listener: ChatVoiceInputListener): ChatVoiceInputStart {
        if (inputId.isBlank()) return ChatVoiceInputStart.UNAVAILABLE
        if (!isPermissionGranted()) {
            // Only now, because this is the first moment voice input is actually wanted.
            requestPermission()
            return ChatVoiceInputStart.NEEDS_PERMISSION
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            return ChatVoiceInputStart.UNAVAILABLE
        }
        if (activeInputId == inputId) return ChatVoiceInputStart.STARTED
        if (activeInputId != null) return ChatVoiceInputStart.BUSY

        activeInputId = inputId
        this.listener = listener
        // Creation is main-thread-only, so the whole session is started through the looper.
        mainHandler.post {
            val speech = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = speech
            speech.setRecognitionListener(platformListener(inputId))
            speech.startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    // Partials make the listening caption move while the user speaks; the final
                    // result is still the only text that ever reaches the composer.
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
            )
        }
        return ChatVoiceInputStart.STARTED
    }

    override fun stop(inputId: String) {
        if (inputId != activeInputId) return
        // stopListening ends the capture but still delivers a final result, which is what makes
        // "release the finger" put the words in the box.
        mainHandler.post { recognizer?.stopListening() }
    }

    override fun cancel(inputId: String) {
        if (inputId != activeInputId) return
        val speech = recognizer
        activeInputId = null
        listener = null
        recognizer = null
        mainHandler.post {
            speech?.cancel()
            speech?.destroy()
        }
    }

    /**
     * Ends the session and releases the recognizer.
     *
     * The platform object is destroyed rather than reused: a retained recognizer holds a service
     * binding and a microphone claim between sessions, which is exactly the kind of long-lived
     * resource the composer must not keep.
     */
    private fun release(inputId: String) {
        if (inputId != activeInputId) return
        val speech = recognizer
        activeInputId = null
        listener = null
        recognizer = null
        mainHandler.post { speech?.destroy() }
    }

    private fun platformListener(inputId: String): RecognitionListener =
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onPartialResults(partialResults: Bundle?) {
                val text = partialResults?.bestTranscript() ?: return
                mainHandler.post { deliver(inputId) { it.onPartial(text) } }
            }

            override fun onResults(results: Bundle?) {
                val text = results?.bestTranscript().orEmpty()
                mainHandler.post {
                    deliver(inputId) { it.onFinal(text) }
                    // Release after delivering: the final result is the session's last message.
                    release(inputId)
                }
            }

            override fun onError(error: Int) {
                val notice = noticeOf(error)
                mainHandler.post {
                    deliver(inputId) { it.onFailure(notice) }
                    release(inputId)
                }
            }
        }

    /** Runs [block] for the listener only when [inputId] is still the live session. */
    private fun deliver(inputId: String, block: (ChatVoiceInputListener) -> Unit) {
        if (activeInputId != inputId) return
        listener?.let(block)
    }

    private fun Bundle.bestTranscript(): String? =
        getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            ?.takeIf { it.isNotBlank() }
                ?: getStringArrayList(RecognizerIntent.EXTRA_PARTIAL_RESULTS)
                    ?.firstOrNull()
                    ?.takeIf { it.isNotBlank() }

    /**
     * Maps a platform error code onto the typed notice the UI knows how to phrase.
     *
     * "Heard nothing" is deliberately [ChatVoiceInputNotice.NO_SPEECH] rather than a failure: a
     * short press is not an error, and telling the user "recognition failed" for silence would train
     * them to distrust a working microphone.
     */
    private fun noticeOf(error: Int): ChatVoiceInputNotice = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH,
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> ChatVoiceInputNotice.NO_SPEECH

        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> ChatVoiceInputNotice.PERMISSION_REQUIRED

        SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> ChatVoiceInputNotice.BUSY

        else -> ChatVoiceInputNotice.RECOGNIZER_ERROR
    }
}

/**
 * 流式优先、整段离线兜底、系统兜底。
 *
 * **每次按下重新判定**，不缓存“装没装”：刚下完模型下一次按键就能用，删掉模型立刻回落。
 * 顺序是：
 * 1. 装了完整、且**语种接受当前语言偏好**的流式模型（`SpeechLanguage.acceptsScope`）→
 *    [StreamingVoiceSession]：按住期间持续 `onPartial`，松手出最终文本；
 * 2. 否则走现有 [OfflineAsrRuntime.planForThisPress] → [OfflineVoiceSession]（松手后整段识别）；
 * 3. 两者都没有 → 原样委托 [PlatformVoiceInputPort]，权限时机、错误码、并发规则完全不变。
 *
 * 语言偏好为 `en` 时，只在中文上训练的流式 zipformer-ctc 会被第 1 步排除，因此路径落到
 * 第 2 步（多语种整段离线，例如 SenseVoice `language=en` 或自动判定的 Qwen3）或系统识别；
 * 不会出现“英文音频喂给中文 CTC”的垃圾输出。英文专用流式模型装齐后，`en` 会选中它，
 * 按住路径重新有 realtime partial。
 *
 * **没有实时字幕时要说出来。** 第 1 步判定为空、但第 2 步真的产出了整段计划时，端口通过
 * [ChatVoiceInputListener.onHint] 发一句由 `:app` 资源解析的提示（“流式模型未安装 / 当前
 * 语言没有匹配的流式模型，已使用整段识别”）。原因来自 [StreamingAsrRuntime.decideForThisPress]
 * ——与设置页同一份 [StreamingAsrSelection] 规则，不在 UI 里另判一次；两者都没有模型、
 * 只能回落系统识别时**不发提示**，避免“未装任何模型却说用了整段识别”的谎话。
 *
 * 第 1 步判定为空（未安装/目录残缺）时第 2、3 步的行为与加流式之前完全一致 —— 这正是
 * 「未安装流式模型不得让语音入口变差」的落点：没有新路径可用时，旧路径一行都没变。
 */
private class OfflineFirstVoiceInputPort(
    private val offline: OfflineAsrRuntime,
    private val streaming: StreamingAsrRuntime,
    private val platform: ChatVoiceInputPort,
    private val isPermissionGranted: () -> Boolean,
    private val requestPermission: () -> Unit,
    /** “流式模型未安装”提示文案；由 `:app` 资源解析后传入，feature:chat 不持有这句中文。 */
    private val streamingNotInstalledHint: String,
    /** “当前语言没有匹配的流式模型”提示文案；同上。 */
    private val streamingLanguageMismatchHint: String
) : ChatVoiceInputPort {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeInputId: String? = null
    private var listener: ChatVoiceInputListener? = null
    private var offlineSession: OfflineVoiceSession? = null
    private var streamingSession: StreamingVoiceSession? = null

    /** 当前会话是否交给了系统端口（流式与整段离线判定都为空时）。 */
    private var delegatedToPlatform = false

    override fun start(inputId: String, listener: ChatVoiceInputListener): ChatVoiceInputStart {
        if (inputId.isBlank()) return ChatVoiceInputStart.UNAVAILABLE
        if (!isPermissionGranted()) {
            // 与系统端口完全相同：第一次真正要用麦克风时才请求权限。
            requestPermission()
            return ChatVoiceInputStart.NEEDS_PERMISSION
        }
        if (activeInputId == inputId) return ChatVoiceInputStart.STARTED
        if (activeInputId != null) return ChatVoiceInputStart.BUSY

        delegatedToPlatform = false
        // 任何选择/文件异常都按“这条路径不可用”处理：宁可继续回落，也不让麦克风按钮失效。
        // 判定只调用一次 decideForThisPress：选择规则与“为什么没有”来自同一个
        // StreamingAsrSelection，端口不复制语言/安装/优先级判断。
        val streamingDecision = runCatching { streaming.decideForThisPress() }.getOrNull()
        val streamingPlan = streamingDecision?.plan
        val offlinePlan = if (streamingPlan == null) {
            runCatching { offline.planForThisPress() }.getOrNull()
        } else {
            null
        }
        if (streamingPlan == null && offlinePlan == null) {
            Log.i(TAG, "path=platform reason=no_streaming_no_offline_model")
            val result = platform.start(inputId, listener)
            delegatedToPlatform = result == ChatVoiceInputStart.STARTED
            return result
        }

        activeInputId = inputId
        this.listener = listener
        if (streamingPlan != null) {
            Log.i(TAG, "path=streaming entry=${streamingPlan.entryId}")
            val session = StreamingVoiceSession(
                plan = streamingPlan,
                // partial 只影响按住期间的提示文案；最终文本仍只由 onTranscript 交付。
                onPartial = { text -> mainHandler.post { deliverFor(inputId) { it.onPartial(text) } } },
                onTranscript = { text ->
                    mainHandler.post { deliverFor(inputId) { it.onFinal(text) } }
                },
                onFailure = { notice ->
                    mainHandler.post { deliverFor(inputId) { it.onFailure(notice) } }
                },
                onFinished = { mainHandler.post { releaseSession(inputId) } }
            )
            streamingSession = session
            session.start()
        } else {
            val offlinePlanResolved = requireNotNull(offlinePlan)
            Log.i(TAG, "path=offline entry=${offlinePlanResolved.entryId}")
            // 只有真的在用整段识别时才解释“为什么没有实时字幕”：没装任何模型（走
            // path=platform）不会发这句，避免“未装模型却说用了整段识别”。
            val hint = StreamingFallbackHint.text(
                reason = streamingDecision?.fallback,
                notInstalledText = streamingNotInstalledHint,
                languageMismatchText = streamingLanguageMismatchHint
            )
            if (hint.isNotBlank()) {
                Log.i(TAG, "path=offline streamingFallback=${streamingDecision?.fallback}")
                // 投递到主 looper：此时 UI 已在 start 返回后把会话置为 LISTENING，
                // 提示会落在“正在聆听”的 partial 占位上，而不是被 IDLE 状态丢掉。
                mainHandler.post { deliverFor(inputId) { it.onHint(hint) } }
            }
            val session = OfflineVoiceSession(
                plan = offlinePlanResolved,
                onTranscript = { text -> mainHandler.post { deliverFor(inputId) { it.onFinal(text) } } },
                onFailure = { notice ->
                    mainHandler.post { deliverFor(inputId) { it.onFailure(notice) } }
                },
                // 与系统端口一样：结果先交付，然后释放会话（同一个 looper 保证顺序）。
                onFinished = { mainHandler.post { releaseSession(inputId) } }
            )
            offlineSession = session
            session.start()
        }
        return ChatVoiceInputStart.STARTED
    }

    override fun stop(inputId: String) {
        if (delegatedToPlatform) {
            platform.stop(inputId)
            return
        }
        if (inputId != activeInputId) return
        // 松手：流式先收尾解出最终文本，否则走整段识别；最终结果仍由 onFinal 交付，
        // 与系统端口的松手语义一致。
        streamingSession?.requestStop() ?: offlineSession?.requestStop()
    }

    override fun cancel(inputId: String) {
        if (delegatedToPlatform) {
            platform.cancel(inputId)
            return
        }
        if (inputId != activeInputId) return
        // 取消不发 partial/最终结果；两条会话都会在 worker 的 finally 里释放 native 实例。
        streamingSession?.cancel() ?: offlineSession?.cancel()
        releaseSession(inputId)
    }

    /** 清空会话归属；幂等，晚到的回调会因为身份不符被丢弃。 */
    private fun releaseSession(inputId: String) {
        if (activeInputId != inputId) return
        activeInputId = null
        listener = null
        offlineSession = null
        streamingSession = null
        delegatedToPlatform = false
    }

    /** 只有 [inputId] 仍是当前会话时才把回调交给 UI。 */
    private fun deliverFor(inputId: String, block: (ChatVoiceInputListener) -> Unit) {
        if (activeInputId != inputId) return
        listener?.let(block)
    }
}

/**
 * The mic capability for this host, or [ChatVoiceInputUiState.Unavailable] when the device has no
 * recognition service.
 *
 * The permission launcher is owned here because only an Activity can register one; the port reads the
 * current grant through a lambda so a grant applied while the app is in the background is visible to
 * the next press. A denied request leaves the entry in place: the user can grant in system settings
 * and try again, and hiding it would make that impossible to discover.
 *
 * 离线语音：装好了完整且受支持的整段或流式模型时，麦克风入口不再依赖系统识别服务；
 * 一个都没装时仍然只在系统识别服务存在时出现——即“未安装模型的行为与现状完全一致”。
 *
 * 云端语音（SP-CLOUD-SEP）：**默认关闭**。只有用户在独立的云端语音设置页显式打开该路、且
 * 云端语音**自己的** Base URL 与 API Key 都已填写时，`CloudFirstVoiceInputPort` 才把这一次按键
 * 交给云端；否则委托给下面的离线优先端口，行为与接线前逐字一致。云端语音的配置与云端聊天/生图
 * 完全独立（`mca_cloud_speech.xml`），判据是纯函数（见 `CloudSpeechRuntime`），
 * 入口可见性在组合期只算一次，按键期由端口重新判定。
 */
@Composable
internal fun rememberMcaVoiceInputUiState(): ChatVoiceInputUiState {
    val context = LocalContext.current
    val recorderContext = context.applicationContext

    val tierStore = remember(recorderContext) { SpeechTierStore(recorderContext) }
    // 语言偏好与设置页共用同一个键；每次按下由运行时重新读取（此处只持有读入口）。
    val languageStore = remember(recorderContext) { SpeechLanguageStore(recorderContext) }
    val modelsRoot = remember(recorderContext) { File(recorderContext.filesDir, SPEECH_MODELS_DIR) }
    // QNN/HTP 后端：只做文件存在性判断；随包 native 是否编入 QNN 由第一次按键时的字节扫描确认。
    val preferredHtpArch = remember(recorderContext) { recommendedQnnHtpArch() }
    val qnn = remember(recorderContext, preferredHtpArch) { QnnSpeechRuntime.detect(recorderContext, preferredHtpArch) }
    val offline = remember(recorderContext, tierStore, languageStore, qnn, modelsRoot) {
        OfflineAsrRuntime(
            root = modelsRoot,
            tier = tierStore::read,
            qnn = qnn,
            preferredHtpArch = preferredHtpArch,
            language = languageStore::read
        )
    }
    // 语言也传进流式运行时：en 偏好下中文专用流式模型必须在**选择阶段**被排除。
    val streaming = remember(modelsRoot, languageStore) {
        StreamingAsrRuntime(root = modelsRoot, language = languageStore::read)
    }
    // chat 页面是常驻组合，磁盘判定只做一次；按键时仍会重新判定（上面的 planForThisPress）。
    val offlineReady = remember(offline) { offline.hasUsableModel() }
    val streamingReady = remember(streaming) { streaming.hasUsableModel() }

    // 云端语音：**判据每次按下重新读**（见下面的 cloudConfig），这里只算一次“入口要不要出现”。
    // 地址/密钥/开关/模型/协议全部属于云端语音**自己的**配置（mca_cloud_speech.xml，
    // CloudSpeechConfigStore）；与云端聊天/生图的凭据互不读写，因此这里不需要 CloudApiStore。
    val cloudConfigStore = remember(recorderContext) { CloudSpeechConfigStore(recorderContext) }
    val cloudConfig: () -> com.muyuchat.mca.speech.CloudSpeechConfig = remember(cloudConfigStore) {
        {
            // 任何读取失败都按“云端这一级不可用”处理：宁可回落系统/离线，也不让按键崩掉。
            runCatching { CloudSpeechRuntime.configOf(cloudConfigStore) }
                .getOrElse { CloudSpeechRuntime.configOf(CloudSpeechStoredConfig()) }
        }
    }
    // 入口可见性：打开了云端输入且地址/密钥齐全时，即使本机没有系统识别服务也该出现麦克风。
    // 只在这里判定一次（组合期），按键期由端口重新判定。
    val cloudReady = remember(cloudConfig) { CloudSpeechRuntime.canUseAsr(cloudConfig()) }

    // 装了流式模型也算“本机有离线语音能力”：系统识别服务不存在时麦克风入口仍然可见。
    if (!SpeechRecognizer.isRecognitionAvailable(recorderContext) &&
        !offlineReady &&
        !streamingReady &&
        !cloudReady
    ) {
        return ChatVoiceInputUiState.Unavailable
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* The result is re-read on the next press; nothing is cached here. */ }

    val isPermissionGranted = {
        ContextCompat.checkSelfPermission(
            recorderContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }
    val requestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }

    // 提示文案是 :app 的资源。在组合层解析后交给端口，feature:chat 只负责把字符串放到
    // 输入区的 partial 占位上；设置模块/聊天模块都不新增中文字面量。
    val streamingNotInstalledHint =
        stringResource(R.string.speech_models_streaming_not_installed_hint)
    val streamingLanguageMismatchHint =
        stringResource(R.string.speech_models_streaming_language_mismatch_hint)

    val port = remember(
        permissionLauncher,
        offline,
        streaming,
        cloudConfig,
        languageStore,
        streamingNotInstalledHint,
        streamingLanguageMismatchHint
    ) {
        // 新增的云端这一级包在**最外层**：判据不通过时原样委托，后面的顺序与提示一字未改。
        CloudFirstVoiceInputPort(
            delegate = OfflineFirstVoiceInputPort(
                offline = offline,
                streaming = streaming,
                platform = PlatformVoiceInputPort(
                    context = recorderContext,
                    // Read live on every press: a grant applied while the app was in the background
                    // becomes effective without recreating the port.
                    isPermissionGranted = isPermissionGranted,
                    requestPermission = requestPermission
                ),
                isPermissionGranted = isPermissionGranted,
                requestPermission = requestPermission,
                streamingNotInstalledHint = streamingNotInstalledHint,
                streamingLanguageMismatchHint = streamingLanguageMismatchHint
            ),
            cloudConfig = cloudConfig,
            language = languageStore::read,
            // 云端失败时复用同一段 PCM：与 delegate 内部是同一个运行时实例，判据同源。
            offline = offline,
            isPermissionGranted = isPermissionGranted,
            requestPermission = requestPermission
        )
    }

    return ChatVoiceInputUiState(port = port)
}

private const val TAG = "MCA-VoicePort"
