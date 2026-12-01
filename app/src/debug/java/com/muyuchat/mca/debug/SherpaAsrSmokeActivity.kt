package com.muyuchat.mca.debug

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelInstallProgress
import com.muyuchat.core.modelstore.SpeechModelInstaller
import com.muyuchat.core.modelstore.SpeechModelStorage
import java.io.File
import kotlin.concurrent.thread

/**
 * 离线语音输入（ASR）端到端冒烟：**下载 → 解包 → 落盘 → 真的识别一句话**。
 *
 * 这条链路是产品要走的那条，不是测试专用捷径：App 自己从官方 Release 下载 `.tar.bz2`，
 * 自己解包到内部私有目录，再用内置 sherpa-onnx 推理。模型目录因此不依赖 adb 注入
 * （真机上 `/Android/data` 的应用视图与 adb 视图不一致，外部注入在 MIUI 上不可用）。
 *
 * 音频来自 debug assets 里的 `asr/zh.wav`（官方示例音频），文本应在日志里与
 * “开饭时间早上九点至下午五点” 接近，供人工比对。
 */
class SherpaAsrSmokeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "start")
        thread(name = "sherpa-asr-smoke") {
            runCatching { installThenRecognize() }.fold(
                onSuccess = { Log.i(TAG, "done") },
                onFailure = { error -> Log.e(TAG, "stage=abort ${error.javaClass.simpleName}: ${error.message}") }
            )
            runOnUiThread { finish() }
        }
    }

    private fun installThenRecognize() {
        val entry = SpeechModelCatalog.senseVoice
        val root = File(filesDir, "speech-models")
        Log.i(TAG, "stage=install begin id=${entry.id} root=${root.absolutePath}")

        val installed = SpeechModelInstaller().install(root, entry) { progress ->
            when (progress.phase) {
                SpeechModelInstallProgress.Phase.DOWNLOAD ->
                    Log.i(TAG, "stage=download ${progress.downloadedBytes}/${progress.totalBytes}")
                SpeechModelInstallProgress.Phase.EXTRACT -> Log.i(TAG, "stage=extract")
                SpeechModelInstallProgress.Phase.DONE -> Log.i(TAG, "stage=install done")
            }
        }
        Log.i(TAG, "stage=install OK dir=${installed.directory.absolutePath} files=${installed.fileCount} bytes=${installed.bytes}")

        val required = SpeechModelStorage.requiredFilesFor(entry)
        val model = File(installed.directory, "model.int8.onnx")
        val tokens = File(installed.directory, "tokens.txt")
        Log.i(TAG, "stage=files model=${model.length()} tokens=${tokens.length()} required=${required.joinToString()}")

        val samples = assets.open("asr/zh.wav").use { readWaveSamples(it.readBytes()) }
        Log.i(TAG, "stage=wave samples=${samples.size}")

        val config = OfflineRecognizerConfig().let { base ->
            base.copy(
                modelConfig = base.modelConfig.copy(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        model = model.absolutePath,
                        language = "zh",
                        useInverseTextNormalization = true
                    ),
                    tokens = tokens.absolutePath,
                    numThreads = 2
                )
            )
        }

        // 关键：**必须走文件路径**。Kotlin 构造函数在 assetManager == null 时调用 native 的
        // `newFromFile`，否则调用 `newFromAsset` 把模型当 asset 打开。我们是把模型下到私有目录，
        // 传 assets 会让 native 侧直接 abort（表现为进程无声消失，连 Java FATAL 都没有）。
        val recognizer = OfflineRecognizer(config = config)
        val started = System.currentTimeMillis()
        try {
            val stream = recognizer.createStream()
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            val text = recognizer.getResult(stream).text
            stream.release()
            Log.i(
                TAG,
                "stage=decode OK ms=${System.currentTimeMillis() - started} chars=${text.length} text=$text"
            )
        } finally {
            recognizer.release()
        }
    }

    /**
     * 16-bit PCM 单声道 wav → 归一化浮点样本。
     *
     * 自己解 RIFF 而不依赖示例代码里的 WaveReader：那个类属于 sherpa 的示例包，不在 AAR 的
     * classes.jar 里，冒烟活动不应该为了一个 44 字节的头去引第三方代码。
     */
    private fun readWaveSamples(bytes: ByteArray): FloatArray {
        require(bytes.size > 44) { "wav too small" }
        val channels = (bytes[22].toInt() and 0xFF) or ((bytes[23].toInt() and 0xFF) shl 8)
        require(channels == 1) { "only mono is supported, got channels=$channels" }
        val bitsPerSample = (bytes[34].toInt() and 0xFF) or ((bytes[35].toInt() and 0xFF) shl 8)
        require(bitsPerSample == 16) { "only 16-bit PCM is supported, got bits=$bitsPerSample" }

        // 找 `data` 块而不是假设它紧跟 44 字节头：真实 wav 常带 LIST/fact 等附加块。
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = (bytes[offset + 4].toInt() and 0xFF) or
                ((bytes[offset + 5].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 6].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 7].toInt() and 0xFF) shl 24)
            if (id == "data") {
                val start = offset + 8
                val end = minOf(bytes.size, start + size)
                val count = (end - start) / 2
                return FloatArray(count) { index ->
                    val lo = bytes[start + index * 2].toInt() and 0xFF
                    val hi = bytes[start + index * 2 + 1].toInt()
                    ((hi shl 8) or lo) / 32768.0f
                }
            }
            offset += 8 + size + (size and 1)
        }
        error("no data chunk found")
    }

    private companion object {
        const val TAG = "MCA-SHERPA-ASR"
        const val SAMPLE_RATE = 16_000
    }
}
