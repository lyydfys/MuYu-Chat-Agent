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

/**
 * 悬浮控制条专用的轻量实时语音插话采集器：
 * - 优先走离线流式 ASR（`sherpa-onnx` [StreamingVoiceSession]），本地零延迟；
 * - 未下载离线流式模型时自动降级到系统 [SpeechRecognizer]（带 `EXTRA_PARTIAL_RESULTS`），
 *   确保在任何安卓机型上点一下浮层麦克风就能立即开口纠偏或喊停。
 */
internal class AgentLiveVoiceSteeringController(
    context: Context,
    private val microphone: (Boolean) -> Boolean,
) {
    private var generation = 0L

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var streamingSession: StreamingVoiceSession? = null
    private var platformRecognizer: SpeechRecognizer? = null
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
            AgentLiveController.notifyAgentAction(null, "缺少录音权限，请在应用设置开启麦克风")
            return
        }

        if (!microphone(true)) return
        val token = ++generation
        val run = AgentLiveController.state.value.activeRunId
        fun valid() = generation == token
        fun publish(text: String) {
            if (AgentLiveController.state.value.activeRunId == run) {
                AgentLiveController.submitVoiceSteering(text, run)
            }
        }

        // 1. 优先尝试已安装的本地流式 sherpa-onnx 模型
        val modelsRoot = File(appContext.filesDir, SPEECH_MODELS_DIR)
        val plan = runCatching { StreamingAsrRuntime(
            modelsRoot, com.muyuchat.mca.speech.SpeechLanguageStore(appContext)::read,
        ).planForThisPress() }.getOrNull()
        if (plan != null) {
            listening = true
            AgentLiveController.updateVoiceListening(true, "正在聆听…")
            val session = StreamingVoiceSession(
                plan = plan,
                onPartial = { partial ->
                    mainHandler.post { if (valid()) AgentLiveController.updateVoiceListening(true, partial) }
                },
                onTranscript = { text ->
                    mainHandler.post { if (valid()) publish(text) }
                },
                onFailure = {
                    mainHandler.post { if (valid()) AgentLiveController.updateVoiceListening(false, "") }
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
            AgentLiveController.notifyAgentAction(null, "当前设备无可用语音识别服务")
            return
        }
        listening = true
        AgentLiveController.updateVoiceListening(true, "正在聆听…")
        mainHandler.post {
            if (!valid()) return@post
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
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotEmpty()) {
                        AgentLiveController.updateVoiceListening(true, partial)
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
                    publish(text)
                }

                override fun onError(error: Int) {
                    if (!valid()) return
                    cleanupPlatform()
                    AgentLiveController.updateVoiceListening(false, "")
                }
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            runCatching { recognizer.startListening(intent) }.onFailure {
                cleanupPlatform()
                AgentLiveController.updateVoiceListening(false, "")
            }
        }
    }

    fun stopAndCommit() {
        streamingSession?.requestStop()
        mainHandler.post {
            runCatching { platformRecognizer?.stopListening() }.onFailure { cleanupPlatform() }
        }
    }

    private fun finish() {
        generation++
        listening = false
        microphone(false)
        AgentLiveController.updateVoiceListening(false, "")
    }

    fun release() {
        generation++
        listening = false
        streamingSession?.cancel()
        streamingSession = null
        mainHandler.removeCallbacksAndMessages(null)
        cleanupPlatform(releasing = true)
        AgentLiveController.updateVoiceListening(false, "")
    }

    private fun cleanupPlatform(releasing: Boolean = false) {
        if (!releasing) finish()
        runCatching { platformRecognizer?.cancel() }
        runCatching { platformRecognizer?.destroy() }
        platformRecognizer = null
    }
}
