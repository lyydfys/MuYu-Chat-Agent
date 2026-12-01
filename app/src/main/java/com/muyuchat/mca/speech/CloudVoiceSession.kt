package com.muyuchat.mca.speech

import android.media.AudioRecord
import android.os.Process
import android.util.Log
import com.muyuchat.feature.chat.ChatVoiceInputNotice

/**
 * 一次「按住录音 → 上传云端转写」的会话。
 *
 * ## 与离线会话的差别只在传输
 *
 * 录音配置与离线两条会话共用 [VoiceCapture]（16 kHz / 单声道 / 16-bit PCM、200 ms 一块），
 * 因此“按住说话”的手感不变；差别在松手之后：这里把这段 PCM 封装成 WAV 上传，而不是交给 sherpa。
 *
 * ## 失败按“已经录到的音频”回落
 *
 * 云端失败**不重新录音**：同一段 PCM 直接交给整段离线模型（[OfflineAsrDecoder]）再识别一次。
 * 重新录一次意味着用户要再说一遍，且松手后的麦克风已经归还——那不是回落，是把失败转嫁给用户。
 * 整段离线也失败（或本机没有离线模型）时，如实交付 [ChatVoiceInputNotice.RECOGNIZER_ERROR]：
 * 界面有可见错误，**不会静默无声**。
 *
 * 系统识别不在这一级回落链里：它需要**重新**开一次麦克风，而松手后的会话已经结束。它仍是
 * “本次按键一开始就不能用云端”时的最后一级（见 `CloudFirstVoiceInputPort`）。
 *
 * ## 严格判定“有人在说话”
 *
 * 上传前复用 [OfflineVoiceSignal.hasAudibleSpeech]：安静环境下的短按不该为一次注定空结果
 * 支付一次网络往返。判据与离线路径同源，避免“离线判静音、云端却上传”的分裂。
 *
 * ## 身份、取消与资源
 *
 * 取消（上滑）不交付任何结果，录音立即释放；会话结束统一走 `finally` → [onFinished]，
 * 由端口清空归属并丢弃晚到回调。录音上限 60 s（约 1.9 MB PCM），内存有界。
 */
internal class CloudVoiceSession(
    /** 按下那一刻的判据快照（地址/密钥/模型名）。会话期间设置被改也不影响这一次。 */
    private val config: CloudSpeechConfig,
    private val client: CloudSpeechClient,
    /** 语种提示；[SpeechLanguage.AUTO] 时不发送该字段，让服务端自动判定。 */
    private val language: SpeechLanguage,
    /** 云端失败时复用同一段 PCM 的整段离线兜底；null = 本机没有可用离线计划。 */
    private val offlinePlan: OfflineAsrPlan?,
    private val onTranscript: (String) -> Unit,
    private val onFailure: (ChatVoiceInputNotice) -> Unit,
    /**
     * 云端这一级刚刚失败（网络/4xx/5xx/空文本）。
     *
     * 端口用它打开短暂的“跳过云端”窗口：**下一次**按键直接走流式/整段离线/系统识别，
     * 而不是立刻再撞一次同一个坏端点。这是回落链最后一级（系统识别）能真正被触达的唯一方式
     * ——松手后的会话已经结束，不可能在同一次按键里重新开麦。
     */
    private val onCloudFailure: () -> Unit = {},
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

    /** 松手：结束录音并开始上传/回落。仍会通过 [onTranscript] / [onFailure] 交付结果。 */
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
            audio = VoiceCapture.createRecorder()
            if (audio == null) {
                Log.e(TAG, "stage=record AudioRecord unavailable; cloud ASR cannot start")
                onFailure(ChatVoiceInputNotice.RECOGNIZER_ERROR)
                return
            }
            recorder = audio
            audio.startRecording()
            val pcm = capture(audio)

            // 先把麦克风还回去，再上传/回落：录音期间不该被网络或模型加载拖住。
            runCatching { audio.stop() }
            runCatching { audio.release() }
            recorder = null
            audio = null

            if (cancelRequested) return
            val samples = VoiceCapture.toSamples(pcm, pcm.size)
            if (!OfflineVoiceSignal.hasAudibleSpeech(samples)) {
                onFailure(ChatVoiceInputNotice.NO_SPEECH)
                return
            }

            val text = transcribeWithFallback(pcm, samples)
            if (cancelRequested) return
            if (text.isNullOrEmpty()) {
                onFailure(ChatVoiceInputNotice.NO_SPEECH)
            } else {
                onTranscript(text)
            }
        } catch (error: Exception) {
            Log.e(TAG, "stage=session failed: ${error.javaClass.simpleName}: ${error.message}")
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

    /**
     * 云端优先、整段离线兜底。返回 null 表示两级都没给出可用文本。
     *
     * 云端返回空文本时**也**尝试离线：能通过 [OfflineVoiceSignal.hasAudibleSpeech] 说明录到的
     * 确实有声音，此时网关回了一个空的 `text` 往往意味着它没识别出来（而不是用户没说话），
     * 让离线再试一次比直接告诉用户“没听到”更接近事实。
     */
    private fun transcribeWithFallback(pcm: ShortArray, samples: FloatArray): String? {
        val cloudText = try {
            val wav = WavPcm.encode(pcm16(pcm), VoiceCapture.SAMPLE_RATE, channels = 1)
            Log.i(
                TAG,
                "stage=cloud upload bytes=${wav.size} endpoint=" +
                    CloudSpeechRuntime.transcriptionUrl(config) +
                    " style=${config.interfaceStyle.wireName} " +
                    "model=${config.asrModel} language=${language.wireName}"
            )
            client.transcribe(wav, language.cloudLanguageHint(), config.asrModel)
        } catch (error: CloudSpeechException) {
            // 分类与状态码只在日志里：界面给的是“识别失败/没听到”，可排查信息留在 logcat。
            Log.w(TAG, "stage=cloud transcribe failed: ${error.javaClass.simpleName}: ${error.message}")
            runCatching { onCloudFailure() }
            null
        } catch (error: Exception) {
            Log.w(TAG, "stage=cloud transcribe crashed: ${error.javaClass.simpleName}: ${error.message}")
            runCatching { onCloudFailure() }
            null
        }

        val trimmedCloud = cloudText?.trim().orEmpty()
        if (trimmedCloud.isNotEmpty()) {
            Log.i(TAG, "stage=cloud done chars=${trimmedCloud.length}")
            return trimmedCloud
        }
        // 有声音却拿到空文本：网关这一级不可信，同样进入“下次跳过云端”的窗口。
        runCatching { onCloudFailure() }
        Log.i(TAG, "stage=cloud no transcript -> offline fallback")

        val offline = offlineFallback(samples)
        if (offline != null) {
            Log.i(TAG, "stage=offline fallback done chars=${offline.length}")
            return offline
        }
        Log.w(TAG, "stage=fallback exhausted (no offline plan or offline decode produced nothing)")
        return null
    }

    /**
     * 用同一段已录到的 PCM 做整段离线识别。
     *
     * 放在 try/catch 里：native 配置被拒绝会抛 `IllegalArgumentException`，不能让它把“云端失败”
     * 升级成“进程内未捕获异常”。真正的 native abort 无法在这里兜住（见 `OfflineAsrDecoder` 的说明）。
     */
    private fun offlineFallback(samples: FloatArray): String? {
        val plan = offlinePlan ?: return null
        return try {
            OfflineAsrDecoder.decode(plan, samples).trim().takeIf { it.isNotEmpty() }
        } catch (error: Throwable) {
            Log.e(TAG, "stage=offline fallback failed: ${error.javaClass.simpleName}: ${error.message}")
            null
        }
    }

    /** 截断到 60 s 的录音；与整段离线会话同一套分块读取与上限。 */
    private fun capture(audio: AudioRecord): ShortArray {
        val chunk = ShortArray(CHUNK_SAMPLES)
        var samples = ShortArray(CHUNK_SAMPLES * 2)
        var count = 0
        while (!stopRequested && !cancelRequested && count < MAX_SAMPLES) {
            val read = try {
                audio.read(chunk, 0, chunk.size)
            } catch (error: Exception) {
                // 松手时 requestStop() 可能让这次阻塞读以异常结束；已经录到的样本仍然要提交。
                Log.w(TAG, "stage=record read ended: ${error.javaClass.simpleName}: ${error.message}")
                break
            }
            if (read <= 0) break
            if (count + read > samples.size) {
                samples = samples.copyOf(maxOf(samples.size * 2, count + read))
            }
            chunk.copyInto(samples, count, 0, read)
            count += read
        }
        return if (count == samples.size) samples else samples.copyOf(count)
    }

    /** 16-bit PCM → little-endian 字节（WAV 的 data 段格式）。 */
    private fun pcm16(samples: ShortArray): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        samples.forEachIndexed { index, sample ->
            val value = sample.toInt()
            bytes[index * 2] = (value and 0xFF).toByte()
            bytes[index * 2 + 1] = ((value shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    private companion object {
        const val TAG = "MCA-CloudAsr"
        const val THREAD_NAME = "mca-cloud-asr"
        const val SAMPLE_RATE = VoiceCapture.SAMPLE_RATE
        const val CHUNK_SAMPLES = VoiceCapture.CHUNK_SAMPLES
        const val MAX_SAMPLES = SAMPLE_RATE * 60
    }
}
