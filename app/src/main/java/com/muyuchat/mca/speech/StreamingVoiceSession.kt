package com.muyuchat.mca.speech

import android.media.AudioRecord
import android.os.Process
import android.util.Log
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineStream
import com.muyuchat.feature.chat.ChatVoiceInputNotice

/**
 * 一次「按住录音 → 流式识别」的会话。
 *
 * 与 [OfflineVoiceSession] 的区别只在识别侧：录音仍然按 200 ms 分块读，但每块立刻
 * `acceptWaveform` → `decode` → `getResult()`，把增长中的 partial 文本交回端口；松手后
 * `inputFinished()` 再解完最后一帧，交付最终文本。上滑取消不发任何结果。
 *
 * 线程归属：录音、native 会话与回调都在这一个 worker 线程上；投递到主线程与会话身份核对
 * 属于端口（`OfflineFirstVoiceInputPort` 的规则），这里不碰 UI 状态。
 *
 * native 生命周期：recognizer / stream 都是本次会话独占，`finally` 里一定释放；取消发生在
 * 模型加载或解码中途时同样走这条清理，因此不会把 native 实例留给下一次按键。
 */
internal class StreamingVoiceSession(
    private val plan: StreamingAsrPlan,
    private val onPartial: (String) -> Unit,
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

    /** 松手：结束录音、解完尾巴，仍会通过 [onPartial] / [onTranscript] 交付结果。 */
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
        var recognizer: OnlineRecognizer? = null
        var stream: OnlineStream? = null
        try {
            if (cancelRequested) return
            if (stopRequested) {
                // 极短的点按：还没开始就已松手，按“没听到话”处理（与系统路径的 NO_MATCH 同义）。
                onFailure(ChatVoiceInputNotice.NO_SPEECH)
                return
            }

            // 先加载模型再开麦：首次加载需要数百毫秒，先开麦会把开头那段话丢在缓冲区里。
            // 模型加载失败（配置被 native 拒绝 / 文件不可读）在这里变成可定位的失败。
            recognizer = StreamingAsrRecognizer.create(plan)
            stream = recognizer.createStream()
            if (cancelRequested) return

            audio = VoiceCapture.createRecorder()
            if (audio == null) {
                Log.e(TAG, "AudioRecord unavailable; streaming ASR cannot start")
                onFailure(ChatVoiceInputNotice.RECOGNIZER_ERROR)
                return
            }
            recorder = audio
            audio.startRecording()

            val chunk = ShortArray(StreamingAsrRecognizer.CHUNK_SAMPLES)
            var samplesSeen = 0
            var lastPartial = ""
            while (!stopRequested && !cancelRequested) {
                val read = try {
                    audio.read(chunk, 0, chunk.size)
                } catch (error: Exception) {
                    // 松手时 requestStop() 可能让阻塞读以异常结束；已经读到的不丢，交给收尾解码。
                    Log.w(TAG, "recording read ended: ${error.javaClass.simpleName}: ${error.message}")
                    break
                }
                if (read <= 0) break
                samplesSeen += read

                val samples = VoiceCapture.toSamples(chunk, read)
                stream.acceptWaveform(samples, StreamingAsrRecognizer.SAMPLE_RATE)
                StreamingAsrRecognizer.drain(recognizer, stream)
                val accepted = StreamingPartialGate.next(
                    previous = lastPartial,
                    raw = recognizer.getResult(stream).text
                )
                if (accepted != null) {
                    lastPartial = accepted
                    if (!cancelRequested) onPartial(accepted)
                }
            }

            // 先把麦克风还回去，再做收尾解码。
            runCatching { audio.stop() }
            runCatching { audio.release() }
            recorder = null
            audio = null

            if (cancelRequested) return
            if (samplesSeen < OfflineVoiceSignal.MIN_SAMPLES) {
                onFailure(ChatVoiceInputNotice.NO_SPEECH)
                return
            }

            stream.inputFinished()
            StreamingAsrRecognizer.drain(recognizer, stream)
            // 最终文本以收尾解码为准；极端情况下模型什么都没吐出来，就用最后一个 partial，
            // 避免“已经显示了半句却被判没听到”这种自相矛盾的体验。
            val finalText = recognizer.getResult(stream).text.trim().ifBlank { lastPartial }
            if (cancelRequested) return
            if (finalText.isBlank()) {
                onFailure(ChatVoiceInputNotice.NO_SPEECH)
            } else {
                onTranscript(finalText)
            }
        } catch (error: Exception) {
            // 包含配置被 native 拒绝（IllegalArgumentException）与内存不足。进程级 abort 无法
            // 捕获——但 config 只走文件路径，见 StreamingAsrRecognizer 的说明。
            Log.e(TAG, "streaming session failed: ${error.javaClass.simpleName}: ${error.message}")
            if (!cancelRequested) onFailure(ChatVoiceInputNotice.RECOGNIZER_ERROR)
        } finally {
            runCatching { stream?.release() }
            runCatching { recognizer?.release() }
            audio?.let { leftover ->
                runCatching { leftover.stop() }
                runCatching { leftover.release() }
            }
            recorder = null
            onFinished()
        }
    }

    private companion object {
        const val TAG = "MCA-StreamingAsr"
        const val THREAD_NAME = "mca-streaming-asr"
    }
}

/**
 * partial 文本的合并/去抖判据（纯函数，可单测）。
 *
 * 流式 recognizer 每个 200 ms 分块后都会给出“整句到目前为止”的文本；它与上一次完全相同
 * 时不刷新 UI，空串也不刷新。这样界面只在**真的多出内容**时重组，软键盘/输入区不会被
 * 每 200 ms 的重复赋值推一次。
 */
internal object StreamingPartialGate {

    /** @return 需要回调的新文本；null 表示空白或与上次相同，不刷新 UI。 */
    fun next(previous: String, raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (text == previous) return null
        return text
    }
}
