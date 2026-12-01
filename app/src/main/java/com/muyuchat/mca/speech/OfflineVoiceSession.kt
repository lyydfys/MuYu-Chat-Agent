package com.muyuchat.mca.speech

import android.media.AudioRecord
import android.os.Process
import android.util.Log
import com.muyuchat.feature.chat.ChatVoiceInputNotice

/**
 * 一次「整段录音 → 离线识别」的会话。
 *
 * 为什么是整段：SenseVoice / Qwen3-ASR 都是**非流式**模型；这里只负责“松手后一次性识别”。
 * 装齐了流式模型时端口会先走 [StreamingVoiceSession]，本类仍是未安装流式模型时的既有路径：
 * 按住期间只录音（没有 partial 文本），松手后整段识别。
 *
 * 线程归属：录音与本识别都在这一个 worker 线程上，回调也在该线程被调用；投递到主线程、
 * 会话身份核对属于端口（[PlatformVoiceInputPort] 的规则），这里不碰 UI 状态。
 */
internal class OfflineVoiceSession(
    private val plan: OfflineAsrPlan,
    private val onTranscript: (String) -> Unit,
    private val onFailure: (ChatVoiceInputNotice) -> Unit,
    private val onFinished: () -> Unit
) {

    @Volatile
    private var stopRequested = false

    @Volatile
    private var cancelRequested = false

    @Volatile
    private var recorder: AudioRecord? = null

    private var worker: Thread? = null

    fun start() {
        if (worker != null) return
        worker = Thread({ runSession() }, THREAD_NAME).also { it.start() }
    }

    /** 松手：结束录音并进入识别。仍会通过 [onTranscript] / [onFailure] 交付结果。 */
    fun requestStop() {
        stopRequested = true
        stopCapture()
    }

    /** 上滑取消：不交付任何结果，麦克风立即释放。 */
    fun cancel() {
        cancelRequested = true
        stopCapture()
    }

    private fun stopCapture() {
        // stop() 在未初始化/已释放时会抛 IllegalStateException；这里只需要“尽力停下”，
        // 真正的释放统一在 worker 的 finally 里做。
        runCatching { recorder?.stop() }
    }

    private fun runSession() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        var audio: AudioRecord? = null
        try {
            if (cancelRequested) return
            if (stopRequested) {
                // 极短的点按：还没开始录就已经松手，按“没听到话”处理，与系统路径的 NO_MATCH 同义。
                onFailure(ChatVoiceInputNotice.NO_SPEECH)
                return
            }
            audio = createRecorder()
            if (audio == null) {
                Log.e(TAG, "AudioRecord unavailable; offline ASR cannot start")
                onFailure(ChatVoiceInputNotice.RECOGNIZER_ERROR)
                return
            }
            recorder = audio
            audio.startRecording()
            val samples = capture(audio)

            // 先把麦克风还回去，再做（可能耗时的）模型加载与解码：录音期间不该被推理拖住。
            runCatching { audio.stop() }
            runCatching { audio.release() }
            recorder = null
            audio = null

            if (cancelRequested) return
            if (!OfflineVoiceSignal.hasAudibleSpeech(samples)) {
                onFailure(ChatVoiceInputNotice.NO_SPEECH)
                return
            }

            val text = try {
                OfflineAsrDecoder.decode(plan, samples)
            } catch (error: Throwable) {
                // 这里包含 native 配置被拒绝（IllegalArgumentException）与内存不足。
                // 进程级 abort 无法捕获——但 config 只走文件路径，见 OfflineAsrDecoder 的说明。
                Log.e(TAG, "offline decode failed: ${error.javaClass.simpleName}: ${error.message}")
                onFailure(ChatVoiceInputNotice.RECOGNIZER_ERROR)
                return
            }
            if (cancelRequested) return
            if (text.isBlank()) {
                onFailure(ChatVoiceInputNotice.NO_SPEECH)
            } else {
                onTranscript(text)
            }
        } catch (error: Exception) {
            Log.e(TAG, "offline session failed: ${error.javaClass.simpleName}: ${error.message}")
            onFailure(ChatVoiceInputNotice.RECOGNIZER_ERROR)
        } finally {
            audio?.let { leftover ->
                runCatching { leftover.stop() }
                runCatching { leftover.release() }
            }
            recorder = null
            onFinished()
        }
    }

    /** 平台录音配置与流式会话共用 [VoiceCapture]，避免两路各写一份 buffer/音源参数。 */
    private fun createRecorder(): AudioRecord? = VoiceCapture.createRecorder()

    /**
     * 分块读麦克风并转成归一化浮点样本。
     *
     * `AudioRecord.read` 每次阻塞到有一个分块的数据（这里 200 ms），所以松手后最迟一个分块就会
     * 退出循环，不会把会话挂在录音里。上限 [MAX_SAMPLES]（60 秒）是为了给按住不放的情况兜底：
     * 内存约 3.8 MB，而不是无限增长。
     */
    private fun capture(audio: AudioRecord): FloatArray {
        val chunk = ShortArray(CHUNK_SAMPLES)
        var samples = FloatArray(CHUNK_SAMPLES * 2)
        var count = 0
        while (!stopRequested && !cancelRequested && count < MAX_SAMPLES) {
            val read = try {
                audio.read(chunk, 0, chunk.size)
            } catch (error: Exception) {
                // 松手时 requestStop() 可能让这次阻塞读以异常结束；已经录到的样本仍然要识别，
                // 所以这里退出循环而不是把整段录音当成失败。
                Log.w(TAG, "recording read ended: ${error.javaClass.simpleName}: ${error.message}")
                break
            }
            if (read <= 0) break
            if (count + read > samples.size) {
                samples = samples.copyOf(maxOf(samples.size * 2, count + read))
            }
            for (index in 0 until read) {
                // 16-bit PCM → [-1, 1]；范围和符号都保留，不做 AGC 或归一化。
                samples[count + index] = chunk[index] / 32768.0f
            }
            count += read
        }
        return if (count == samples.size) samples else samples.copyOf(count)
    }

    private companion object {
        const val TAG = "MCA-OfflineAsr"
        const val THREAD_NAME = "mca-offline-asr"
        const val SAMPLE_RATE = VoiceCapture.SAMPLE_RATE

        /** 200 ms 一块：够短，松手后不会明显多录。 */
        const val CHUNK_SAMPLES = VoiceCapture.CHUNK_SAMPLES
        const val MAX_SAMPLES = SAMPLE_RATE * 60
    }
}

/**
 * 录到的是不是“有人在说话”。
 *
 * 只做保守的静音判定：所有样本的 RMS 低于 [SILENCE_RMS] 才判为静音，直接回复“没听到”，
 * 避免为一屋子安静支付一次模型加载。阈值取在数字静音 / 底噪附近（约 -60 dBFS），宁可在
 * 安静但很轻声的情况下多解一次，也不要把正常说话误判成静音。
 */
internal object OfflineVoiceSignal {

    /** 至少 150 ms：更短的一段本来就识别不出话。 */
    const val MIN_SAMPLES: Int = OfflineAsrDecoder.SAMPLE_RATE * 3 / 20
    const val SILENCE_RMS: Float = 0.001f

    fun hasAudibleSpeech(samples: FloatArray): Boolean {
        if (samples.size < MIN_SAMPLES) return false
        var sum = 0.0
        for (sample in samples) sum += sample.toDouble() * sample.toDouble()
        val rms = kotlin.math.sqrt(sum / samples.size)
        return rms >= SILENCE_RMS
    }
}
