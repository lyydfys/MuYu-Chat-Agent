package com.muyuchat.mca.agent.live

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.muyuchat.mca.speech.SPEECH_MODELS_DIR
import com.muyuchat.mca.speech.StreamingAsrRuntime
import com.muyuchat.mca.speech.StreamingVoiceSession
import java.io.File
import java.util.Locale

/**
 * Identity pinned when voice listening starts so a late transcript can never steer or stop a
 * different run or conversation after a switch.
 */
internal data class PinnedVoiceTarget(
    val runId: String?,
    val chatId: String?
)

/**
 * Verifies that the currently active target still matches the exact run and chat pinned when
 * listening began. A blank runId never matches.
 */
internal fun matchesPinnedVoiceTarget(
    pinned: PinnedVoiceTarget,
    current: PinnedVoiceTarget
): Boolean {
    if (pinned.runId.isNullOrBlank()) return false
    if (current.runId != pinned.runId) return false
    if (pinned.chatId != current.chatId) return false
    return true
}

/**
 * Classifies whether a finalized voice transcript is a genuine urgent stop command.
 *
 * Rejects negations ("不要停止", "别停了，继续", "don't stop"), temporary hold/inspect phrases
 * ("停一下等我看看"), quoted/UI-label/meta mentions ("他说“停止”", "点击停止按钮"), and incidental
 * substrings ("停车场", "bus stop", "别点发送").
 */
internal fun classifyEmergencyStopIntent(transcript: String): Boolean {
    val trimmed = transcript.trim().lowercase(Locale.ROOT)
    if (trimmed.isEmpty()) return false
    if (hasQuotation(trimmed)) return false
    if (trimmed.endsWith('?') || trimmed.endsWith('？')) return false
    if (NON_COMMAND_MENTION_PHRASES.any { trimmed.contains(it) }) return false
    if (HOLD_OR_INSPECT_PHRASES.any { trimmed.contains(it) }) return false
    if (NEGATION_OR_CONTINUE_PHRASES.any { trimmed.contains(it) }) return false

    val clauses = trimmed.split(CLAUSE_SPLIT_REGEX)
        .map { normalizeStopClause(it) }
        .filter { it.isNotEmpty() }
    if (clauses.isEmpty()) return false
    return clauses.any { it in ZH_EXACT_STOP_COMMANDS || it in EN_EXACT_STOP_COMMANDS }
}

private fun hasQuotation(text: String): Boolean {
    if (text.any { it in QUOTE_CHARS }) return true
    for (index in text.indices) {
        if (text[index] == '\'') {
            val prevLetter = index > 0 && text[index - 1].isLetter()
            val nextLetter = index + 1 < text.length && text[index + 1].isLetter()
            if (!(prevLetter && nextLetter)) return true
        }
    }
    return false
}

private fun normalizeStopClause(raw: String): String {
    var text = raw.trim()
        .replace(EDGE_PUNCTUATION_REGEX, "")
        .replace(WHITESPACE_REGEX, " ")
        .trim()
    if (text.isEmpty()) return ""

    var changed = true
    while (changed && text.isNotEmpty()) {
        changed = false
        for (prefix in ZH_LEADING_FILLERS) {
            if (text.startsWith(prefix) && text.length > prefix.length) {
                text = text.removePrefix(prefix).trim()
                changed = true
            }
        }
        for (suffix in ZH_TRAILING_FILLERS) {
            if (text.endsWith(suffix) && text.length > suffix.length && text !in ZH_EXACT_STOP_COMMANDS) {
                text = text.removeSuffix(suffix).trim()
                changed = true
            }
        }
        for (prefix in EN_LEADING_FILLERS) {
            val token = "$prefix "
            if (text.startsWith(token)) {
                text = text.removePrefix(token).trim()
                changed = true
            }
        }
        for (suffix in EN_TRAILING_FILLERS) {
            val token = " $suffix"
            if (text.endsWith(token) && text !in EN_EXACT_STOP_COMMANDS) {
                text = text.removeSuffix(token).trim()
                changed = true
            }
        }
    }
    return text
}

private val QUOTE_CHARS = setOf('"', '“', '”', '「', '」', '『', '』', '`')
private val CLAUSE_SPLIT_REGEX = Regex("[,，。！!;；\\n]+")
private val EDGE_PUNCTUATION_REGEX = Regex("^[\\s:：、.。!！,，;；—~～]+|[\\s:：、.。!！,，;；—~～]+$")
private val WHITESPACE_REGEX = Regex("\\s+")

private val NON_COMMAND_MENTION_PHRASES = listOf(
    "按钮",
    "开关",
    "选项",
    "两个字",
    "字样",
    "文本",
    "文字",
    "标题",
    "写着",
    "上面写",
    "屏幕上",
    "他说",
    "她说",
    "搜索",
    "查找",
    "输入",
    "怎么停止",
    "如何停止",
    "为什么停止",
    "要不要停",
    "是不是要停",
    "button",
    "label",
    "labeled",
    "labelled",
    "he said",
    "she said",
    "says",
    "word ",
    "search ",
    "type ",
    "find ",
    "how to stop",
    "why stop",
    "should i stop",
    "bus stop",
    "pit stop",
    "non-stop",
    "nonstop",
    "stopword",
    "unstoppable",
    "doorstop"
)

private val HOLD_OR_INSPECT_PHRASES = listOf(
    "停一下",
    "等一下",
    "先停一停",
    "停一停",
    "暂停一下",
    "等我看看",
    "让我看看",
    "先等",
    "hold on",
    "wait a sec",
    "wait a second",
    "wait a minute",
    "let me look",
    "let me check",
    "pause for a"
)

private val NEGATION_OR_CONTINUE_PHRASES = listOf(
    "不要停",
    "别停",
    "不用停",
    "无需停",
    "不必停",
    "千万别停",
    "不停止",
    "没让你停",
    "谁让你停",
    "不是让你停",
    "别取消",
    "不要取消",
    "不用取消",
    "不取消",
    "别终止",
    "不要终止",
    "别中止",
    "不要中止",
    "继续",
    "不停",
    "don't stop",
    "dont stop",
    "do not stop",
    "never stop",
    "not stop",
    "no need to stop",
    "don't cancel",
    "dont cancel",
    "do not cancel",
    "don't abort",
    "do not abort",
    "keep going",
    "continue"
)

private val ZH_LEADING_FILLERS = listOf(
    "请你", "请", "帮我", "给我", "快点", "快", "立刻", "立即", "马上", "赶紧", "现在", "哎", "喂", "啊"
)
private val ZH_TRAILING_FILLERS = listOf("吧", "啊", "呀", "啦", "咯", "嘛")
private val EN_LEADING_FILLERS = listOf("please", "hey", "agent", "now", "immediately", "just", "ok", "okay")
private val EN_TRAILING_FILLERS = listOf("please", "right now", "now", "immediately", "the task", "this task", "task", "it", "that", "already")

private val ZH_EXACT_STOP_COMMANDS = setOf(
    "停",
    "停下",
    "停下来",
    "停下别动",
    "停住",
    "停止",
    "停止任务",
    "停止运行",
    "停止执行",
    "停止操作",
    "紧急停止",
    "别点了",
    "别再点了",
    "不要点了",
    "不要再点了",
    "别操作了",
    "不要操作了",
    "别动了",
    "取消任务",
    "取消执行",
    "终止任务",
    "终止",
    "中止任务",
    "中止"
)

private val EN_EXACT_STOP_COMMANDS = setOf(
    "stop",
    "stop task",
    "stop running",
    "stop now",
    "emergency stop",
    "abort",
    "abort task",
    "cancel",
    "cancel task",
    "stop tapping",
    "stop clicking",
    "don't tap",
    "dont tap",
    "do not tap",
    "halt"
)

/**
 * 悬浮控制条专用的轻量实时语音插话采集器：
 * - 优先走离线流式 ASR（`sherpa-onnx` [StreamingVoiceSession]），本地零延迟；
 * - 未下载离线流式模型时自动降级到系统 [SpeechRecognizer]（带 `EXTRA_PARTIAL_RESULTS`），
 *   确保在任何安卓机型上点一下浮层麦克风就能立即开口纠偏或喊停。
 *
 * S08 invariants:
 * - pins both `runId` and `chatId` when listening starts and re-checks both before delivering;
 * - never enqueues partial transcripts (UI caption callback only);
 * - releases microphone and recognizer cleanly on cancel, close, target switch, error, or release.
 */
internal class AgentLiveVoiceSteeringController(
    context: Context,
    private val microphone: (Boolean) -> Boolean,
    private val currentTargetProvider: () -> PinnedVoiceTarget = {
        PinnedVoiceTarget(
            runId = AgentLiveController.state.value.activeRunId,
            chatId = null
        )
    },
    private val onFinalTranscript: (transcript: String, target: PinnedVoiceTarget) -> Unit = { text, target ->
        if (classifyEmergencyStopIntent(text)) {
            AgentLiveController.emergencyStop(reason = "语音口令急停")
        } else {
            AgentLiveController.submitVoiceSteering(text, target.runId)
        }
    },
    private val onPartialTranscript: (Boolean, String) -> Unit = { listening, partial ->
        AgentLiveController.updateVoiceListening(listening, partial)
    },
    private val onNotice: (String) -> Unit = { message ->
        AgentLiveController.notifyAgentAction(null, message)
    }
) {
    private var generation = 0L

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var streamingSession: StreamingVoiceSession? = null
    private var platformRecognizer: SpeechRecognizer? = null
    private var pinnedTarget: PinnedVoiceTarget? = null
    private var micActive = false
    private var listening = false

    fun toggle() {
        if (listening) {
            stopAndCommit()
        } else {
            start()
        }
    }

    fun start() {
        if (listening) return
        val granted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            onNotice("缺少录音权限，请在应用设置开启麦克风")
            return
        }

        val pinned = currentTargetProvider()
        if (pinned.runId.isNullOrBlank()) {
            onNotice("当前无运行中任务")
            return
        }

        if (!microphone(true)) return
        micActive = true
        val token = ++generation
        pinnedTarget = pinned
        var finalDelivered = false
        fun valid() = generation == token
        fun publishFinal(text: String) {
            if (finalDelivered) return
            finalDelivered = true
            val normalized = text.trim()
            if (normalized.isEmpty()) return
            if (matchesPinnedVoiceTarget(pinned, currentTargetProvider())) {
                onFinalTranscript(normalized, pinned)
            }
        }

        // 1. 优先尝试已安装的本地流式 sherpa-onnx 模型
        val modelsRoot = File(appContext.filesDir, SPEECH_MODELS_DIR)
        val plan = runCatching { StreamingAsrRuntime(
            modelsRoot, com.muyuchat.mca.speech.SpeechLanguageStore(appContext)::read,
        ).planForThisPress() }.getOrNull()
        if (plan != null) {
            listening = true
            onPartialTranscript(true, "正在聆听…")
            val session = StreamingVoiceSession(
                plan = plan,
                onPartial = { partial ->
                    mainHandler.post {
                        if (!valid()) return@post
                        if (!matchesPinnedVoiceTarget(pinned, currentTargetProvider())) {
                            cancel()
                            return@post
                        }
                        // Partial transcripts update UI captions only and never enqueue steering.
                        onPartialTranscript(true, partial)
                    }
                },
                onTranscript = { text ->
                    mainHandler.post {
                        if (valid()) publishFinal(text)
                    }
                },
                onFailure = {
                    mainHandler.post {
                        if (valid()) {
                            streamingSession = null
                            finish()
                        }
                    }
                },
                onFinished = {
                    mainHandler.post {
                        if (valid()) {
                            streamingSession = null
                            finish()
                        }
                    }
                }
            )
            streamingSession = session
            try {
                session.start()
            } catch (_: RuntimeException) {
                streamingSession = null
                finish()
            }
            return
        }

        // 2. 降级到系统 SpeechRecognizer（主线程创建）
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            finish()
            onNotice("当前设备无可用语音识别服务")
            return
        }
        listening = true
        onPartialTranscript(true, "正在聆听…")
        mainHandler.post {
            if (!valid()) return@post
            if (!matchesPinnedVoiceTarget(pinned, currentTargetProvider())) {
                finish()
                return@post
            }
            val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(appContext) }.getOrNull()
            if (recognizer == null) {
                finish()
                return@post
            }
            platformRecognizer = recognizer
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onPartialResults(partialResults: Bundle?) {
                    if (!valid()) return
                    if (!matchesPinnedVoiceTarget(pinned, currentTargetProvider())) {
                        cancel()
                        return
                    }
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) {
                        // Partial transcripts update UI captions only and never enqueue steering.
                        onPartialTranscript(true, partial)
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (!valid()) return
                    val text = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    cleanupPlatform()
                    publishFinal(text)
                }

                override fun onError(error: Int) {
                    if (!valid()) return
                    cleanupPlatform()
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            runCatching { recognizer.startListening(intent) }.onFailure {
                cleanupPlatform()
            }
        }
    }

    fun stopAndCommit() {
        val activePinned = pinnedTarget
        if (activePinned != null && !matchesPinnedVoiceTarget(activePinned, currentTargetProvider())) {
            cancel()
            return
        }
        streamingSession?.requestStop()
        mainHandler.post {
            runCatching { platformRecognizer?.stopListening() }.onFailure { cleanupPlatform() }
        }
    }

    /** Cancels active listening without committing a transcript and releases the microphone. */
    fun cancel() {
        release()
    }

    private fun releaseMicrophoneIfActive() {
        if (micActive) {
            micActive = false
            runCatching { microphone(false) }
        }
    }

    private fun finish() {
        generation++
        listening = false
        pinnedTarget = null
        releaseMicrophoneIfActive()
        onPartialTranscript(false, "")
    }

    fun release() {
        generation++
        listening = false
        pinnedTarget = null
        streamingSession?.cancel()
        streamingSession = null
        mainHandler.removeCallbacksAndMessages(null)
        cleanupPlatform(releasing = true)
        releaseMicrophoneIfActive()
        onPartialTranscript(false, "")
    }

    private fun cleanupPlatform(releasing: Boolean = false) {
        if (!releasing) finish()
        runCatching { platformRecognizer?.cancel() }
        runCatching { platformRecognizer?.destroy() }
        platformRecognizer = null
    }
}
