package com.muyuchat.mca.debug

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.muyuchat.mca.speech.ChatAudioCloudSpeechClient
import com.muyuchat.mca.speech.CloudSpeechPreference
import com.muyuchat.mca.speech.WavPcm
import java.io.File

/**
 * 云端语音（对话接口风格）真机探针。
 *
 * 为什么需要它：正式设置页里的云端语音配置使用独立的 `mca_cloud_speech.xml`，
 * 而这台设备上那份配置可能指向另一个服务。为了不动用户已有的配置，这里用
 * **intent extra** 直接构造生产的 [ChatAudioCloudSpeechClient]，跑一次真实的
 * 转写与合成，把结果写进日志与私有目录。音频接口风格由设置页与单测覆盖，不需要单独探针。
 *
 * 注意：**API Key 只作为 intent extra 传入，不写进任何文件、不落日志**。
 * 用法（模型/音色默认取随包默认建议，可用 extra 覆盖）：
 *   adb shell am start -n com.muyuchat.mca/.debug.CloudSpeechProbeActivity \
 *     --es base https://gateway.example.com/v1 \
 *     --es key  <你的 Key>
 */
class CloudSpeechProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val base = intent.getStringExtra(EXTRA_BASE)?.trim().orEmpty()
        val key = intent.getStringExtra(EXTRA_KEY)?.trim().orEmpty()
        val asrModel = intent.getStringExtra(EXTRA_ASR_MODEL)?.trim().orEmpty()
            .ifEmpty { CloudSpeechPreference.DEFAULT_ASR_MODEL }
        val ttsModel = intent.getStringExtra(EXTRA_TTS_MODEL)?.trim().orEmpty()
            .ifEmpty { CloudSpeechPreference.DEFAULT_TTS_MODEL }
        val voice = intent.getStringExtra(EXTRA_VOICE)?.trim().orEmpty()
            .ifEmpty { CloudSpeechPreference.DEFAULT_TTS_VOICE }

        Log.i(TAG, "stage=start base=${redact(base)} keyLength=${key.length} asr=$asrModel tts=$ttsModel voice=$voice")
        if (base.isEmpty() || key.isEmpty()) {
            Log.e(TAG, "stage=abort reason=missing base url or api key")
            finish()
            return
        }

        Thread {
            val client = ChatAudioCloudSpeechClient(baseUrl = base, apiKey = key)
            runCatching {
                val wave = readAssetWave("asr/zh.wav")
                Log.i(TAG, "stage=wave bytes=${wave.size} info=${WavPcm.infoOf(wave)}")
                val started = System.currentTimeMillis()
                val text = client.transcribe(wave, language = null, model = asrModel)
                val asrMs = System.currentTimeMillis() - started
                Log.i(TAG, "stage=asr OK ms=$asrMs chars=${text.length} text=[$text]")
            }.onFailure { e ->
                Log.e(TAG, "stage=asr FAIL ${e.javaClass.simpleName}: ${e.message}")
            }

            runCatching {
                val started = System.currentTimeMillis()
                val audio = client.synthesize("你好，这是云端语音合成测试。", voice = voice, model = ttsModel)
                val ttsMs = System.currentTimeMillis() - started
                val info = WavPcm.infoOf(audio)
                val out = File(filesDir, "cloud-tts-probe.wav")
                out.writeBytes(audio)
                Log.i(TAG, "stage=tts OK ms=$ttsMs bytes=${audio.size} info=$info saved=${out.absolutePath}")
            }.onFailure { e ->
                Log.e(TAG, "stage=tts FAIL ${e.javaClass.simpleName}: ${e.message}")
            }
            Log.i(TAG, "stage=done")
        }.start()
    }

    private fun readAssetWave(name: String): ByteArray =
        assets.open(name).use { it.readBytes() }

    /** 日志里只留域名，避免把地址里的路径参数写出来；Key 本身从不打印。 */
    private fun redact(base: String): String = runCatching {
        val uri = java.net.URI(base)
        "${uri.scheme}://${uri.host}${uri.path.orEmpty()}"
    }.getOrDefault("<unparsable>")

    private companion object {
        const val TAG = "MCA-CLOUD-PROBE"
        const val EXTRA_BASE = "base"
        const val EXTRA_KEY = "key"
        const val EXTRA_ASR_MODEL = "asrModel"
        const val EXTRA_TTS_MODEL = "ttsModel"
        const val EXTRA_VOICE = "voice"
    }
}
