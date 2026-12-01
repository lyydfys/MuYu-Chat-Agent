package com.muyuchat.mca.speech

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong

/**
 * `ChatTtsSpeaker` 看到的云端朗读最小能力面。
 *
 * 抽成接口只为一件事：`ChatTtsSpeaker.isBusy()` 需要把「云端这一级正在合成/播放」算进去，
 * 而那条判据必须能被 JVM 单测用**假实现**覆盖（真实现要网络、AudioTrack 与系统 TTS）。
 * 生产实现只有 [CloudTtsSpeaker]，方法签名与实现逐字一致，没有第二套播放器。
 */
internal interface CloudTtsTier {

    fun speak(text: String, onFallback: (remainingText: String) -> Unit): Boolean

    fun stop()

    /** 当前是否正在云端合成或播放；[stop] 后必须立刻为 false。 */
    fun isBusy(): Boolean

    fun release()

    /** 判据是否通过（设置页「不可用」提示据此消除）。 */
    fun hasUsableConfig(): Boolean
}

/**
 * 云端朗读实现：`POST {base}/audio/speech` 合成 → 直接写 `AudioTrack`。
 *
 * ## 为什么是 WAV + AudioTrack，而不是 mp3 + MediaCodec
 *
 * 播放侧只需要“把 PCM 写进音轨”。WAV 响应自带采样率/声道声明，[WavPcm.infoOf] 读出来就能播；
 * 换成 mp3 就要再挂一层 `MediaCodec` 解码，解码失败与网关失败的日志几乎无法区分。代价是要求
 * 网关支持 `response_format=wav`（OpenAI 兼容实现普遍支持）。不支持的网关返回的是 4xx 或非 WAV
 * 字节，这里都会**回落 Kokoro/系统 TTS**，并在设置页写明“云端朗读要求 wav 返回”。
 * 绝不“猜格式”：把 mp3 字节塞进 AudioTrack，用户听到的是白噪声。
 *
 * ## 失败必须把**剩余文本**交回去
 *
 * 文本按 [OfflineTtsTextChunker] 切块（与离线路径同一套规则），逐块合成播放。第 i 块失败时回传
 * `chunks.drop(i).joinToString("")`——已经念过的句子不重念，还没念的一句不丢。整段失败则回传全文。
 * 这与 [OfflineTtsSpeaker] 的契约一致，因此 `ChatTtsSpeaker` 可以用同一段“剩余文本”逻辑串起
 * 云端 → Kokoro → 系统三级。
 *
 * ## 焦点与打断
 *
 * 出声前请求 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`（与离线朗读同一个 [OfflineTtsAudioFocus] 注入点
 * 与同一条纯决策 [OfflineTtsAudioFocusPolicy]）：拿不到焦点就**不硬播**，直接回落到下一级；
 * 播放期间任何 LOSS 类回调立刻停下并释放。用户 `stop()` / 开始新一条会自增代次，worker 在两块
 * 音频之间立即退出，不会把上一句念完才停。
 *
 * ## 线程
 *
 * 一个实例 = 一个单线程 worker（网络合成与音轨写入都在这里，主线程只做状态切换）。
 * [release] 关闭 worker；实例由 `ChatSpeechHost` 的 `remember` 创建、`DisposableEffect` 释放，
 * 与系统 TTS 同生命周期。
 */
internal class CloudTtsSpeaker(
    /** 每次朗读前重新读取判据快照；用户刚在设置页改完，下一条朗读立刻生效。 */
    private val configReader: () -> CloudSpeechConfig,    /**
     * 客户端构造入口。Base URL / API Key 在构造时固定，来自云端语音**自己的**配置
     * （`mca_cloud_speech.xml`，与云端聊天/生图互不覆盖）。按判据解析出的接口风格选实现
     * （音频接口 / 对话接口），单测可注入假实现。
     */
    private val clientFactory: (CloudSpeechConfig) -> CloudSpeechClient = { config ->
        cloudSpeechClientFor(config)
    },
    /** 音频焦点注入点；生产实现由宿主创建（`AndroidOfflineTtsAudioFocus`）。 */
    private val audioFocus: OfflineTtsAudioFocus
) : CloudTtsTier {

    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, THREAD_NAME).apply { isDaemon = true }
    }

    /** 朗读代次：`stop` / 新 `speak` / `release` 都会自增，worker 在块间检查它。 */
    private val token = AtomicLong(0L)

    /**
     * 代次与忙碌标记的同一个锁。
     *
     * `stop()` 与 worker 的「开始/收尾」可能并发改写 [busy]；只用 `@Volatile` 会出现
     * “stop 先清 false、worker 后置 true”的窗口，菜单就会一直停在「停止朗读」。
     * 把 token 变更和 busy 变更放进同一把锁，`isBusy()` 只需要读到这两个字段的最终一致值。
     */
    private val stateLock = Any()

    /**
     * 云端这一级是否正在合成/播放。
     *
     * `speak()` 成功入队时置 true（用户在合成开始前就应看到「停止朗读」），worker 的
     * `run()` 开始时再次置 true、`finally` 收尾时置 false；`stop()` 里立刻置 false，
     * 不等 worker 退出（合成请求不可中断，但用户已经要求停止）。
     */
    @Volatile
    private var busy = false

    @Volatile
    private var released = false

    @Volatile
    private var playingTrack: AudioTrack? = null

    override fun isBusy(): Boolean = busy

    /** 云端朗读现在是否真的可用（判据通过）；设置页与朗读侧同源。 */
    override fun hasUsableConfig(): Boolean = availabilityReason() == CloudSpeechAvailability.READY

    /**
     * 接受一段朗读文本（已由 `TtsTextPreparer` 清理）。
     *
     * @return true 表示已接受并在 worker 上合成播放；false 表示这一级不接（判据不通过、没有可念
     *   内容、worker 已关闭），调用方应原样回落下一级。运行期失败不改变返回值，而是通过
     *   [onFallback] 回传**剩余文本**。
     */
    override fun speak(text: String, onFallback: (remainingText: String) -> Unit): Boolean {
        if (released) return false
        val config = runCatching { configReader() }.getOrNull()
        if (config == null) {
            Log.w(TAG, "stage=skip config unreadable")
            return false
        }
        val availability = CloudSpeechRuntime.ttsAvailability(config)
        if (availability != CloudSpeechAvailability.READY) {
            // 默认关闭就在这一句落下：判据不通过时连线程都不排，行为与接线前一致。
            Log.i(TAG, "stage=skip availability=$availability")
            return false
        }
        val chunks = OfflineTtsTextChunker.chunk(text)
        if (chunks.isEmpty()) {
            Log.i(TAG, "stage=skip nothing speakable")
            return false
        }
        val client = clientFactory(config)
        // 「已接受」从入队这一刻开始算忙碌：worker 线程可能排队，但用户已经点了朗读，
        // 停止入口不该等第一块音频真正开始才出现。
        val mine = synchronized(stateLock) {
            busy = true
            token.incrementAndGet()
        }
        return try {
            worker.execute { run(mine, chunks, text, config, client, onFallback) }
            true
        } catch (rejected: RejectedExecutionException) {
            synchronized(stateLock) { busy = false }
            Log.w(TAG, "stage=skip worker rejected: ${rejected.message}")
            false
        }
    }

    /**
     * 停止当前朗读并释放焦点；合成中/播放中的 worker 会在下一个检查点退出。
     *
     * 忙碌标记在这里**立刻**清掉（和代次自增同一把锁）：用户按下停止后菜单必须马上回到
     * 「朗读回答」，而不是等不可中断的合成请求返回。
     */
    override fun stop() {
        synchronized(stateLock) {
            token.incrementAndGet()
            busy = false
        }
        audioFocus.abandonCurrent()
        val track = playingTrack
        playingTrack = null
        runCatching { track?.stop() }
        runCatching { track?.release() }
    }

    /** 释放 worker 与当前音轨。由持有者（`ChatSpeechHost` 的 DisposableEffect）调用。 */
    override fun release() {
        released = true
        stop()
        worker.shutdownNow()
    }

    private fun availabilityReason(): CloudSpeechAvailability {
        if (released) return CloudSpeechAvailability.DISABLED
        val config = runCatching { configReader() }.getOrNull() ?: return CloudSpeechAvailability.DISABLED
        return CloudSpeechRuntime.ttsAvailability(config)
    }

    /**
     * worker 主流程：逐块合成 + 播放；任一环节失败就把剩余文本交回宿主。
     *
     * 焦点请求失败、网络失败、响应不是 WAV、音轨建不起来都走同一条回落；用户 `stop()` 或新一条
     * 朗读抢先时**不回落**（那不是失败，是用户的选择）。
     */
    private fun run(
        mine: Long,
        chunks: List<String>,
        text: String,
        config: CloudSpeechConfig,
        client: CloudSpeechClient,
        onFallback: (remainingText: String) -> Unit
    ) {
        // 只有当前代次可以宣称忙碌：该次朗读已经被 stop / 新一条抢先时直接退出，
        // 绝不能把 stop 刚清掉的标记又置回 true（那会让菜单重新显示「停止朗读」）。
        val claimed = synchronized(stateLock) {
            if (released || token.get() != mine) {
                false
            } else {
                busy = true
                true
            }
        }
        if (!claimed) return
        // 日志用判据解析后的真实地址：对话接口风格的朗读与识别同为 `chat/completions`，
        // 写死 `/audio/speech` 会让排查时对着一个不存在的端点找问题。
        val endpoint = CloudSpeechRuntime.speechUrl(config)
        try {
            // 焦点决策是唯一入口：拿不到就不硬播（见 OfflineTtsAudioFocusPolicy）。
            val focus = runCatching { audioFocus.request(mine) }
                .getOrDefault(AudioFocusRequestResult.FAILED)
            if (OfflineTtsAudioFocusPolicy.onRequestResult(focus) != OfflineTtsStartDirective.START_OFFLINE) {
                Log.i(TAG, "stage=focus denied result=$focus -> fallback")
                fallback(mine, chunks, 0, onFallback)
                return
            }
            var playedAll = true
            for (index in chunks.indices) {
                if (!isCurrent(mine) || audioFocus.lost) {
                    // 用户 stop / 换一条 / 焦点被夺走：不是失败，不补念旧内容。
                    playedAll = false
                    break
                }
                val startedAt = SystemClock.elapsedRealtime()
                val audio = try {
                    client.synthesize(chunks[index], config.ttsVoice, config.ttsModel)
                } catch (error: Exception) {
                    // 分类与状态码只进日志：界面给的是“这一级失败”，可排查信息留在 logcat。
                    Log.w(TAG, "stage=synth failed index=$index endpoint=$endpoint: " +
                        "${error.javaClass.simpleName}: ${error.message}")
                    fallback(mine, chunks, index, onFallback)
                    return
                }
                val info = WavPcm.infoOf(audio)
                if (info == null) {
                    Log.w(TAG, "stage=synth not a playable wav index=$index bytes=${audio.size}")
                    fallback(mine, chunks, index, onFallback)
                    return
                }
                Log.i(
                    TAG,
                    "stage=synth OK entry=$endpoint chars=${chunks[index].length} bytes=${audio.size} " +
                        "sample_rate=${info.sampleRate} channels=${info.channelCount} " +
                        "ms=${SystemClock.elapsedRealtime() - startedAt}"
                )
                val played = playWav(audio, info, mine)
                if (!played) {
                    // 播放失败：区分“用户停了/焦点被夺走”（不回落）与“音轨真的出错”（回落）。
                    if (!isCurrent(mine)) return
                    if (audioFocus.lost) {
                        Log.i(TAG, "stage=play stop focus lost index=$index")
                        return
                    }
                    fallback(mine, chunks, index, onFallback)
                    return
                }
            }
            if (playedAll) Log.i(TAG, "stage=done chunks=${chunks.size} chars=${text.length}")
        } catch (error: Exception) {
            // 兜底：worker 不能因为一次意外异常把朗读静默吞掉。
            Log.e(TAG, "stage=run crashed: ${error.javaClass.simpleName}: ${error.message}")
            fallback(mine, chunks, 0, onFallback)
        } finally {
            audioFocus.abandon(mine)
            // 代次已被 stop / 新一条改写时不得清标记：那可能是新朗读刚刚置上的 true。
            synchronized(stateLock) {
                if (token.get() == mine) busy = false
            }
        }
    }

    /** 第 [fromIndex] 块起还没念的文本交回宿主；用户已 stop/换条时不补念。 */
    private fun fallback(
        mine: Long,
        chunks: List<String>,
        fromIndex: Int,
        onFallback: (remainingText: String) -> Unit
    ) {
        if (!isCurrent(mine)) return
        val remaining = chunks.drop(fromIndex).joinToString("").trim()
        if (remaining.isEmpty()) return
        Log.w(TAG, "stage=fallback from=$fromIndex chars=${remaining.length}")
        runCatching { onFallback(remaining) }
    }

    /**
     * 把 WAV 的 PCM 数据写进 AudioTrack 并等它播完。
     *
     * 分块非阻塞写而不是“一次阻塞写全部”：阻塞写期间 [stop] 没有可靠中断点。写完还要等缓冲区
     * 放完（`write` 只代表“进了缓冲区”），否则尾音会被截掉——与离线朗读 [OfflineTtsSpeaker] 同一套做法。
     */
    private fun playWav(wav: ByteArray, info: WavPcm.WavInfo, mine: Long): Boolean {
        val channelMask = if (info.channelCount == 2) {
            AudioFormat.CHANNEL_OUT_STEREO
        } else {
            AudioFormat.CHANNEL_OUT_MONO
        }
        val minBuffer = AudioTrack.getMinBufferSize(
            info.sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferBytes = if (minBuffer > 0) maxOf(minBuffer * 2, MIN_BUFFER_BYTES) else FALLBACK_BUFFER_BYTES
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(info.sampleRate)
                    .setChannelMask(channelMask)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            Log.w(TAG, "stage=play AudioTrack not initialized rate=${info.sampleRate}")
            return false
        }
        playingTrack = track
        try {
            track.play()
            var offset = info.dataOffset
            val end = info.dataOffset + info.dataLength
            var lastProgressAt = SystemClock.elapsedRealtime()
            while (offset < end && isCurrent(mine) && !audioFocus.lost) {
                val count = minOf(WRITE_CHUNK_BYTES, end - offset)
                val accepted = try {
                    track.write(wav, offset, count, AudioTrack.WRITE_NON_BLOCKING)
                } catch (error: Exception) {
                    Log.w(TAG, "stage=play write ended: ${error.javaClass.simpleName}")
                    break
                }
                if (accepted > 0) {
                    offset += accepted
                    lastProgressAt = SystemClock.elapsedRealtime()
                } else {
                    // 音轨坏掉时 write 可能永远返回 0：既不能卡死 worker，也不能假装播放成功。
                    if (SystemClock.elapsedRealtime() - lastProgressAt > WRITE_STALL_MS) {
                        Log.w(TAG, "stage=play stalled at ${offset - info.dataOffset}/${info.dataLength}")
                        break
                    }
                    Thread.sleep(WRITE_RETRY_MS)
                }
            }
            val writtenBytes = offset - info.dataOffset
            if (writtenBytes <= 0) return false
            if (isCurrent(mine) && !audioFocus.lost) {
                val bytesPerFrame = 2 * info.channelCount
                val writtenFrames = writtenBytes / bytesPerFrame
                val audioMs = writtenFrames * 1000L / info.sampleRate
                val deadline = SystemClock.elapsedRealtime() + audioMs + PLAYBACK_GRACE_MS
                while (
                    isCurrent(mine) &&
                    !audioFocus.lost &&
                    track.playbackHeadPosition < writtenFrames &&
                    SystemClock.elapsedRealtime() < deadline
                ) {
                    Thread.sleep(PLAYBACK_POLL_MS)
                }
            }
            Log.i(
                TAG,
                "stage=play written=$writtenBytes/${info.dataLength} bytes " +
                    "sample_rate=${info.sampleRate} state=${track.state}"
            )
            return true
        } finally {
            playingTrack = null
            runCatching { track.stop() }
            runCatching { track.flush() }
            runCatching { track.release() }
        }
    }

    private fun isCurrent(mine: Long): Boolean = !released && token.get() == mine

    private companion object {
        const val TAG = "MCA-CloudTts"
        const val THREAD_NAME = "mca-cloud-tts"

        const val MIN_BUFFER_BYTES = 8_192
        const val FALLBACK_BUFFER_BYTES = 16_384

        /** 每次最多写 100 ms 的音频（48 kHz 双声道下约 19.2 KB），让 stop 的响应足够细。 */
        const val WRITE_CHUNK_BYTES = 19_200
        const val WRITE_RETRY_MS = 10L

        /** 连续 5 s 写不进去就判定音轨异常，不让 worker 卡死。 */
        const val WRITE_STALL_MS = 5_000L
        const val PLAYBACK_POLL_MS = 20L
        const val PLAYBACK_GRACE_MS = 2_000L
    }
}
