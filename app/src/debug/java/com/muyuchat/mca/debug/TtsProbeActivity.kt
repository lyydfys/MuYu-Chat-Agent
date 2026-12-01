package com.muyuchat.mca.debug

import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaTheme
import java.util.Locale

/**
 * TTS 可用性探测：只用于真机取证，不参与产品流程。
 *
 * 这台机器只有一个系统语音引擎（`com.xiaomi.mibrain.speech`），此前的记录显示
 * `TextToSpeech` 初始化可能返回 `-1`。产品里的自动朗读只有在引擎可用时才会出声，所以
 * "到底能不能出声"必须实测，而不是从代码推断。
 *
 * 本 Activity 用**与生产同一套参数**（中文、语速 1.0）发起一次朗读，并把结果写在屏幕上：
 *
 * | 状态 | 含义 |
 * | --- | --- |
 * | INITIALIZING | 引擎还在初始化 |
 * | INIT_FAILED(status) | 初始化失败，返回码原样显示 |
 * | SPEAK_QUEUED | 已入队，等引擎开口 |
 * | SPEAK_STARTED | 引擎报告开始朗读（**能出声**） |
 * | SPEAK_DONE | 朗读结束 |
 * | SPEAK_ERROR(code) | 朗读失败 |
 *
 * 用法：`adb shell am start -W --user 999 -n com.muyuchat.mca/.debug.TtsProbeActivity`
 * 然后 `screencap` 看状态，日志标签 `MCA-TTS-PROBE`。
 */
class TtsProbeActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        var status by mutableStateOf("INITIALIZING")
        var engine by mutableStateOf("default")

        var engineRef: TextToSpeech? = null
        val tts = TextToSpeech(applicationContext) { code ->
            val handle = engineRef
            if (code == TextToSpeech.SUCCESS && handle != null) {
                engine = "default"
                val language = runCatching {
                    handle.setLanguage(Locale.SIMPLIFIED_CHINESE)
                }.getOrNull()
                val langOk = language != null &&
                    language != TextToSpeech.LANG_MISSING_DATA &&
                    language != TextToSpeech.LANG_NOT_SUPPORTED
                runCatching { handle.setSpeechRate(1.0f) }
                val queued = handle.speak(
                    "这是一次语音朗读测试。",
                    TextToSpeech.QUEUE_FLUSH,
                    null,
                    "mca-tts-probe"
                )
                status = "SPEAK_QUEUED result=$queued lang=$language langOk=$langOk"
                android.util.Log.w(TAG, status)
            } else {
                status = "INIT_FAILED($code)"
                android.util.Log.w(TAG, status)
            }
        }
        engineRef = tts
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                status = "SPEAK_STARTED"
                android.util.Log.w(TAG, status)
            }

            override fun onDone(utteranceId: String?) {
                status = "SPEAK_DONE"
                android.util.Log.w(TAG, status)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                status = "SPEAK_ERROR"
                android.util.Log.w(TAG, status)
            }
        })

        setContent {
            McaTheme {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("TTS 探测", style = MaterialTheme.typography.titleLarge)
                    Text("状态：$status", style = MaterialTheme.typography.bodyLarge)
                    Text("引擎：$engine", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "若状态停在 INIT_FAILED，说明本机系统 TTS 起不来；" +
                            "SPEAK_STARTED 表示引擎真的开始出声。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "期望文本：这是一次语音朗读测试。",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    val remembered = remember(tts) { true }
                    if (remembered) {
                        Text(
                            "提示：本页没有按钮，触发即探测。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "MCA-TTS-PROBE"
    }
}
