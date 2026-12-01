package com.muyuchat.mca.debug

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.muyuchat.mca.speech.CloudSpeechConfigStore
import com.muyuchat.mca.speech.CloudSpeechConnectionTester
import com.muyuchat.mca.speech.CloudSpeechRuntime
import com.muyuchat.mca.speech.CloudVoiceCatalogLoader
import com.muyuchat.mca.speech.CloudSpeechStylePreference
import com.muyuchat.mca.CredentialSaveResult
import java.io.File

/**
 * 云端语音「配置 + 连通性测试」真机探针。
 *
 * 为什么需要它：设置页的输入框在 adb 注入下焦点/提交都很别扭（`input text` 进不去 Compose
 * 密码框、ENTER 也不一定触发提交），而验证又必须经过**生产的 store 与 tester**。
 * 这里直接调用生产的 [CloudSpeechConfigStore] / [CloudSpeechRuntime] / [CloudSpeechConnectionTester]，
 * 把配置写进独立的 `mca_cloud_speech.xml`，再发一次真实请求。
 *
 * **API Key 只作为 intent extra 传入**：写进 store 时走生产加密路径；日志只打长度与结果，绝不打明文。
 *
 * 用法：
 *   adb shell am start -n com.muyuchat.mca/.debug.CloudSpeechConfigProbeActivity \
 *     --es base https://api.xiaomimimo.com/v1 --es key <KEY> \
 *     --es asr mimo-v2.5-asr --es tts mimo-v2.5-tts --es voice mimo_default --es style audio
 */
class CloudSpeechConfigProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val base = intent.getStringExtra(EXTRA_BASE)?.trim().orEmpty()
        val key = intent.getStringExtra(EXTRA_KEY)?.trim().orEmpty()
        val asr = intent.getStringExtra(EXTRA_ASR)?.trim().orEmpty().ifEmpty { "whisper-1" }
        val tts = intent.getStringExtra(EXTRA_TTS)?.trim().orEmpty().ifEmpty { "tts-1" }
        val voice = intent.getStringExtra(EXTRA_VOICE)?.trim().orEmpty().ifEmpty { "alloy" }
        val style = intent.getStringExtra(EXTRA_STYLE)?.trim().orEmpty().ifEmpty { "audio" }

        Log.i(TAG, "stage=start base=$base asr=$asr tts=$tts voice=$voice style=$style keyLength=${key.length}")
        if (base.isEmpty() || key.isEmpty()) {
            Log.e(TAG, "stage=abort reason=missing base or key")
            finish()
            return
        }

        Thread {
            runCatching {
                val store = CloudSpeechConfigStore(this)
                store.writeBaseUrl(base)
                store.writeStyle(
                    if (style.equals("chat", ignoreCase = true)) {
                        CloudSpeechStylePreference.CHAT
                    } else {
                        CloudSpeechStylePreference.AUDIO
                    }
                )
                store.writeAsrModel(asr)
                store.writeTtsModel(tts)
                store.writeVoice(voice)
                val saved = store.writeApiKey(key)
                Log.i(TAG, "stage=store saved=$saved base=${store.read().baseUrl} style=${store.read().style}")

                // 开两路开关，让「生产判据」认这份配置（否则 tester 的 canTest* 之外的门控会显示未启用）
                store.writeAsrEnabled(true)
                store.writeTtsEnabled(true)

                val config = CloudSpeechRuntime.configOf(store)
                Log.i(TAG, "stage=config style=${config.interfaceStyle} asrEnabled=${config.asrEnabled} ttsEnabled=${config.ttsEnabled} keyLength=${config.apiKey.length}")

                val tester = CloudSpeechConnectionTester()
                when (val result = tester.testTranscribe(config)) {
                    is com.muyuchat.mca.speech.CloudSpeechTestResult.Transcribed ->
                        Log.i(TAG, "stage=testTranscribe OK chars=${result.recognizedChars}")
                    is com.muyuchat.mca.speech.CloudSpeechTestResult.Failed ->
                        Log.e(TAG, "stage=testTranscribe FAIL ${result.detail}")
                    else -> Log.i(TAG, "stage=testTranscribe other=$result")
                }
                when (val result = tester.testSynthesize(config, "你好，这是云端语音联动测试。")) {
                    is com.muyuchat.mca.speech.CloudSpeechTestResult.Synthesized ->
                        Log.i(TAG, "stage=testSynthesize OK seconds=${result.seconds}")
                    is com.muyuchat.mca.speech.CloudSpeechTestResult.Failed ->
                        Log.e(TAG, "stage=testSynthesize FAIL ${result.detail}")
                    else -> Log.i(TAG, "stage=testSynthesize other=$result")
                }

                // 「获取音色」的真实结果：直接调用生产 loader，不依赖 UI 焦点注入。
                when (val catalog = CloudVoiceCatalogLoader().load(config.baseUrl, config.apiKey)) {
                    is com.muyuchat.mca.speech.VoiceCatalogResult.Success ->
                        Log.i(TAG, "stage=voices OK source=${catalog.source} count=${catalog.voices.size} voices=${catalog.voices}")
                    is com.muyuchat.mca.speech.VoiceCatalogResult.Unsupported ->
                        Log.i(TAG, "stage=voices UNSUPPORTED attempts=${catalog.attempts.map { "${it.source}=${it.outcome}" }}")
                    is com.muyuchat.mca.speech.VoiceCatalogResult.Failure ->
                        Log.e(TAG, "stage=voices FAIL kind=${catalog.kind} detail=${catalog.detail}")
                }
                // 配置快照（不含密钥明文），便于事后核对独立存储确实写到了自己的文件
                val prefs = File(filesDir, "../shared_prefs/mca_cloud_speech.xml")
                Log.i(TAG, "stage=done prefs=${prefs.absolutePath} exists=${prefs.exists()}")
            }.onFailure { e ->
                Log.e(TAG, "stage=probe FAIL ${e.javaClass.simpleName}: ${e.message}")
            }
        }.start()
    }

    private companion object {
        const val TAG = "MCA-CLOUD-PROBE"
        const val EXTRA_BASE = "base"
        const val EXTRA_KEY = "key"
        const val EXTRA_ASR = "asr"
        const val EXTRA_TTS = "tts"
        const val EXTRA_VOICE = "voice"
        const val EXTRA_STYLE = "style"
    }
}
