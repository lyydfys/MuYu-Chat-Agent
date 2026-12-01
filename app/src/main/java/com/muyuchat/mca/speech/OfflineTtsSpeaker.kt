package com.muyuchat.mca.speech

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.muyuchat.core.modelstore.SpeechModelStorage
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * `ChatTtsSpeaker` 看到的离线朗读最小能力面。
 *
 * 与 [CloudTtsTier] 同一理由：`ChatTtsSpeaker.isBusy()` 需要把「Kokoro 这一级正在合成/播放」
 * 算进去，且这条判据必须能被 JVM 单测用假实现覆盖（真实现要加载数百 MB 权重）。
 * 生产实现只有 [OfflineTtsSpeaker]。
 */
internal interface OfflineTtsTier {

    fun speak(text: String, onFallback: ((remainingText: String) -> Unit)?): Boolean

    fun stop()

    /** 当前是否正在离线合成或播放；[stop] 后必须立刻为 false。 */
    fun isBusy(): Boolean

    fun release()

    /** 完整目录 + 已验证配置是否真的在盘上（设置页「不可用」提示据此消除）。 */
    fun hasUsableModel(): Boolean

    fun setSpeechRate(rate: Float)
}

/**
 * 生产朗读的离线实现：Kokoro（sherpa-onnx）合成 → AudioTrack 播放。
 *
 * ## 四条硬约束
 *
 * 1. **`OfflineTts(assetManager = null, config = …)`**：Kotlin 构造函数在 `assetManager == null`
 *    时走 native `newFromFile`；传 `AssetManager` 会把文件路径当 asset 打开，模型读不到时
 *    native 直接 abort —— 进程无声消失，没有 Java FATAL。与 ASR 同一个坑（2026-11-27 踩过）。
 * 2. **每次朗读前重新判定**：模型可能在本次进程里刚装好，也可能刚被删掉。判定与设置页同源
 *    （[OfflineTtsSelection] + [OfflineTtsLaunchPlan]），不缓存“已安装”标记。
 * 3. **失败必须回落**：初始化/合成/播放任何一步失败都通过 [speak] 的 `onFailure` 回传**剩余文本**，
 *    由宿主用系统 TTS 继续念；不允许静默无声。初始化失败后本实例停用离线路径（下一次 `speak`
 *    直接返回 false），避免每次点击都白等一次模型加载。
 * 4. **焦点不抢音**：第一次出声前请求 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`，读完 / 用户 stop /
 *    失败时释放；收到任何 LOSS 类回调就立刻停下并释放，不与来电或其它播放器叠加。
 *    决策是纯函数 [OfflineTtsAudioFocusPolicy]，Android 侧通过 [OfflineTtsAudioFocus] 注入。
 *
 * ## 音色
 *
 * 音色 id 由宿主以 **provider** 形式注入（默认 [KokoroVoices.DEFAULT_SPEAKER_ID] = 官方映射里的
 * 中文女声 `zf_001`）；每次朗读前读取一次，所以用户在设置里切音色后**下一次朗读**即生效。
 * 构造时归一化成模型支持的 0..102（[KokoroVoices.resolve]），无效值不会交给 native。
 *
 * 音色切换**不重建 native 引擎**：`sid` 只是 `generate()` 的参数。`ensureEngine` 只比较
 * [OfflineTtsPlan.hasSameNativeConfig]（路径/线程数），不比较 `speakerId`。
 *
 * ## 语言
 *
 * 语言**不是**一个运行期参数：sherpa-onnx v2.0.3 已忽略 `--kokoro-lang` 与 `--kokoro-data-dir`
 * （官方警告见 `docs/verification/offline-speech-phase-2-2026-11-27.md` §14），由
 * [OfflineTtsLaunchPlan.LEXICON_FILES]（中文 + 英文 lexicon）决定。配置里不再传这两个值，
 * 避免弃用警告和“改 lang 就能换语言”的误解。
 *
 * ## 生命周期与线程
 *
 * 一个实例 = 一个单线程 worker + 至多一个已加载的 [OfflineTts]。几何上它由
 * `ChatSpeechHost` 的 `remember` 创建、`DisposableEffect` 里 [release]，与系统 TTS 同生命周期。
 * 首次朗读才加载模型（约数百 MB 权重）；之后常驻，避免每条回复都重新加载（模拟器实测加载
 * 约 5 s）。[release] 把 native 释放投递到同一个 worker，杜绝“主线程 free、worker 正在 generate”。
 *
 * 文本按 [OfflineTtsTextChunker] 分块合成并顺序播放：Kokoro 是整段离线合成，一次喂 2000 字
 * 会先把全部音频算完才出声（RTF≈1 时等于等几分钟）。分块后首块出音即播，内存也有界。
 */
internal class OfflineTtsSpeaker(
    private val root: File,
    /**
     * 音频焦点注入点（生产实现是 [AndroidOfflineTtsAudioFocus]）。由宿主创建/注入，
     * 让纯决策可单测，也避免 speaker 直接依赖 `AudioManager`。
     */
    private val audioFocus: OfflineTtsAudioFocus,
    /**
     * 音色 id 的**读取入口**（sherpa `generate` 的 `sid`）。
     *
     * 生产宿主注入的是 `SpeechVoiceStore::read`：每次判定朗读计划时读一次，因此切音色后下一次
     * 朗读就换声，不需要重建 speaker/native 引擎。默认值 [KokoroVoices.DEFAULT_SPEAKER_ID]
     * （`zf_001`）让未接线的 debug 探针与单测行为不变。返回的无效值由 [KokoroVoices.resolve]
     * 归一化，绝不交给 native。
     */
    private val speakerIdProvider: () -> Int = { KokoroVoices.DEFAULT_SPEAKER_ID },
    /** 宿主的系统 TTS 回落入口；参数是**还没念到的剩余文本**，不是整段（否则会重念已播部分）。 */
    private val onFailure: ((remainingText: String) -> Unit)? = null,
    /**
     * worker 线程；默认单线程守护线程。
     *
     * 单测可注入一个只登记、不执行任务的 executor：`speak()` 仍会正常置忙碌，
     * 于是「已接受 → 忙碌 → `stop()` 立即空闲」可以在不加载 native 权重的前提下断言。
     */
    worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, THREAD_NAME).apply { isDaemon = true }
    }
) : OfflineTtsTier {

    /** 模型一定支持的 0..102；越界值回落到默认中文女声。每次朗读前重新读取（切音色即时生效）。 */
    private fun currentSpeakerId(): Int = KokoroVoices.resolve(speakerIdProvider())

    private val worker: ExecutorService = worker

    private val stateLock = Any()

    @Volatile
    private var released = false

    /** 模型初始化失败后本实例不再尝试离线（文件若被修好，重启进程/重建宿主后重新探测）。 */
    @Volatile
    private var disabledAfterInitFailure = false

    /** 朗读代次：`stop`/新 `speak`/`release` 都会自增，worker 用它在分块之间及时退出。 */
    @Volatile
    private var generation = 0L

    /**
     * 离线这一级是否正在合成/播放。
     *
     * `speak()` 接受时置 true，worker 的 `synthesizeAndPlay()` 收尾时清 false；`stop()` 与
     * `release()` 里立刻清（native 合成不可中断，但用户已经要求停止，菜单不能继续显示
     * 「停止朗读」）。与 [generation] 共用 [stateLock]，旧代次的迟到收尾不会清掉新朗读的标记。
     */
    @Volatile
    private var busy = false

    @Volatile
    private var speechRate = 1.0f

    /** 正在播放的音轨；[stop] 从任意线程调用它。 */
    @Volatile
    private var playingTrack: AudioTrack? = null

    /** 只在 worker 线程读写（[release] 也投递到 worker）。 */
    private var engine: OfflineTts? = null
    private var loadedPlan: OfflineTtsPlan? = null

    override fun isBusy(): Boolean = busy

    /** 与设置页同源的可用性判定：完整目录 + 已验证配置。 */
    override fun hasUsableModel(): Boolean = currentPlan() != null

    /**
     * 当前这一次朗读会用的计划；null = 这次朗读该原样回落系统 TTS。
     *
     * `hasUsableModel()` 与 [speak] 都从这里取「用哪个模型、哪个音色」，不存在第二条判定路径。
     * 可见性放宽到 `internal` 是为了让同模块单测能断言**音色偏好真的进了 plan**：`sid` 是
     * `generate()` 的参数，只在 native 日志里出现；端到端断言必须在交给 native 之前就有接缝，
     * 否则只能靠真机听声音，而验证设备不在 adb 上。函数本身不做任何 native 加载。
     */
    internal fun currentPlan(): OfflineTtsPlan? {
        if (released || disabledAfterInitFailure) return null
        return planForNow()
    }

    /** 语速倍数；下一次合成生效（映射为 sherpa 的生成速度参数，而不是改播采样率）。 */
    override fun setSpeechRate(rate: Float) {
        speechRate = OfflineTtsSpeed.normalize(rate)
    }

    /** 不收回落回调的重载：调用方不关心剩余文本时（探针/既有单测）保持一行调用的旧写法。 */
    fun speak(text: String): Boolean = speak(text, null)

    /**
     * 接受一段朗读文本（已由 `TtsTextPreparer` 清理）。
     *
     * @return true 表示**已接受**并会在 worker 上合成播放；false 表示这次该走系统 TTS
     *   （没有可用模型/已停用/线程池已关闭）。运行期失败不会改变返回值，而是通过 [onFallback]
     *   回传剩余文本，保证“要么离线出声、要么系统出声”。
     */
    override fun speak(text: String, onFallback: ((remainingText: String) -> Unit)?): Boolean {
        if (text.isBlank()) return false
        val plan = currentPlan() ?: return false
        // 「已接受」从入队这一刻开始算忙碌（worker 可能还在排队）；代次与标记同一把锁。
        val token = synchronized(stateLock) {
            busy = true
            ++generation
        }
        return try {
            worker.execute { synthesizeAndPlay(plan, text, token, onFallback) }
            Log.i(
                TAG,
                "stage=accept chars=${text.length} sid=${plan.speakerId} model=${plan.modelPath}"
            )
            true
        } catch (error: RejectedExecutionException) {
            synchronized(stateLock) { busy = false }
            Log.w(TAG, "offline speaker already closed; falling back to system TTS")
            false
        }
    }

    /** 停止当前朗读；正在合成的 native 调用不可中断，但结果会被丢弃、不会出声，焦点立即释放。 */
    override fun stop() {
        synchronized(stateLock) {
            generation++
            // 用户按下停止后菜单必须马上回到「朗读回答」，不等不可中断的 native 合成返回。
            busy = false
        }
        // 合成期间 native 不可中断，焦点必须在主线程立刻还回去，而不是等 worker 退出。
        audioFocus.abandonCurrent()
        playingTrack?.let { track -> runCatching { track.stop() } }
    }

    /** 释放 native 实例与线程池。必须由宿主在销毁时调用一次。 */
    override fun release() {
        if (released) return
        released = true
        synchronized(stateLock) {
            generation++
            busy = false
        }
        audioFocus.abandonCurrent()
        playingTrack?.let { track -> runCatching { track.stop() } }
        try {
            worker.execute { releaseEngine() }
        } catch (error: RejectedExecutionException) {
            releaseEngine()
        }
        worker.shutdown()
        Log.i(TAG, "stage=release")
    }

    // ---- worker 线程 ----------------------------------------------------------

    private fun synthesizeAndPlay(
        plan: OfflineTtsPlan,
        text: String,
        token: Long,
        onFailure: ((remainingText: String) -> Unit)?
    ) {
        // 只有当前代次可以宣称忙碌：该次朗读若已被 stop / 新一条抢先，旧任务迟到启动时
        // 绝不能把 stop 刚清掉的标记又置回 true（那会让菜单重新显示「停止朗读」）。
        val claimed = synchronized(stateLock) {
            if (released || generation != token) {
                false
            } else {
                busy = true
                true
            }
        }
        if (!claimed) return
        val chunks = OfflineTtsTextChunker.chunk(text)
        // 本段朗读是否持有焦点。读完 / 失败 / 丢焦点时在 finally 里释放（stop 也会即时释放）。
        var focusHeld = false
        try {
            if (chunks.isEmpty()) return
            for ((index, chunk) in chunks.withIndex()) {
                if (!isCurrent(token)) return
                // 焦点已被夺走：不要再为下一块做合成，直接收尾。
                if (focusHeld && audioFocus.lost) {
                    Log.w(TAG, "stage=focus lost; stop remaining chunks at index=$index")
                    return
                }
                val tts = try {
                    ensureEngine(plan)
                } catch (error: Throwable) {
                    // native 配置被拒绝 / OOM：本实例停用离线，交回系统 TTS（从当前块开始）。
                    Log.e(TAG, "stage=load FAIL ${error.javaClass.simpleName}: ${error.message}")
                    disabledAfterInitFailure = true
                    fallback(token, chunks, index, onFailure)
                    return
                }
                if (!isCurrent(token)) return
                val audio = try {
                    synthesize(tts, chunk, plan.speakerId)
                } catch (error: Throwable) {
                    Log.e(TAG, "stage=synth FAIL ${error.javaClass.simpleName}: ${error.message}")
                    fallback(token, chunks, index, onFailure)
                    return
                }
                if (!isCurrent(token)) return
                if (audio.samples.isEmpty()) {
                    Log.w(TAG, "stage=synth empty chunk=$index; falling back")
                    fallback(token, chunks, index, onFailure)
                    return
                }
                // 焦点只在**第一次出声前**请求：合成是后台工作，提前占住焦点的收益为零。
                // 请求失败/延迟授予时回落系统 TTS（系统 TTS 自己会申请焦点），不无焦点硬播。
                // owner = 本次朗读代次：两条朗读短暂重叠时，旧朗读的迟到释放不会掐掉新的焦点。
                if (!focusHeld) {
                    when (OfflineTtsAudioFocusPolicy.onRequestResult(audioFocus.request(token))) {
                        OfflineTtsStartDirective.START_OFFLINE -> focusHeld = true
                        OfflineTtsStartDirective.FALL_BACK_TO_SYSTEM -> {
                            Log.w(TAG, "stage=focus not granted; falling back to system TTS")
                            fallback(token, chunks, index, onFailure)
                            return
                        }
                    }
                }
                if (audioFocus.lost) {
                    Log.w(TAG, "stage=focus lost before playback; stop at index=$index")
                    return
                }
                try {
                    play(audio, token)
                } catch (error: Throwable) {
                    Log.e(TAG, "stage=playback FAIL ${error.javaClass.simpleName}: ${error.message}")
                    fallback(token, chunks, index, onFailure)
                    return
                }
            }
        } finally {
            // 正常读完、失败回落、丢焦点都要还焦点。带 owner 释放：旧朗读不会释放新朗读的焦点。
            // stop()/release() 可能已用 abandonCurrent() 释放过，这里是幂等空操作。
            if (focusHeld) audioFocus.abandon(token)
            // 代次已被 stop / 新一条改写时不得清标记：那可能是新朗读刚刚置上的 true。
            synchronized(stateLock) {
                if (generation == token) busy = false
            }
        }
    }

    private fun fallback(
        token: Long,
        chunks: List<String>,
        fromIndex: Int,
        onFailure: ((remainingText: String) -> Unit)?
    ) {
        // 用户已经 stop / 换了一条：不要再补念旧内容。
        if (!isCurrent(token)) return
        val remaining = chunks.drop(fromIndex).joinToString("").trim()
        if (remaining.isEmpty()) return
        Log.w(TAG, "stage=fallback chars=${remaining.length}")
        runCatching { onFailure?.invoke(remaining) }
    }

    private fun ensureEngine(plan: OfflineTtsPlan): OfflineTts {
        engine?.let { existing ->
            // 音色（sid）不参与加载：只比较路径/线程数，切音色不触发权重重载。
            if (loadedPlan?.hasSameNativeConfig(plan) == true) {
                loadedPlan = plan
                return existing
            }
        }
        releaseEngine()
        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = plan.modelPath,
                    voices = plan.voicesPath,
                    tokens = plan.tokensPath,
                    // 不传 dataDir / lang：sherpa-onnx v2.0.3 已忽略 --kokoro-data-dir 与
                    // --kokoro-lang（官方警告见验证文档 §14），语言由 lexicon 文件决定。
                    // 继续传会让日志每次都出现弃用警告，并误导后来者以为改它能换语言。
                    dictDir = plan.dictDirPath,
                    lexicon = plan.lexiconPaths.joinToString(",")
                ),
                numThreads = plan.threads,
                debug = false,
                provider = "cpu"
            )
        )
        val startedAt = SystemClock.elapsedRealtime()
        // 硬约束：只传 config，不传 AssetManager；改回 assets 会让进程无声退出。
        val created = OfflineTts(assetManager = null, config = config)
        engine = created
        loadedPlan = plan
        Log.i(
            TAG,
            "stage=load OK ms=${SystemClock.elapsedRealtime() - startedAt} " +
                "sampleRate=${created.sampleRate()} speakers=${created.numSpeakers()} " +
                "requested_sid=${plan.speakerId}"
        )
        return created
    }

    private fun synthesize(tts: OfflineTts, chunk: String, speakerId: Int): GeneratedAudio {
        val startedAt = SystemClock.elapsedRealtime()
        // 语速走唯一映射规则：钳制到 0.5..2.0 后作为 sherpa 的生成速度参数，不改采样率。
        val audio = tts.generate(chunk, speakerId, OfflineTtsSpeed.toSherpaSpeed(speechRate))
        val audioMs = if (audio.sampleRate > 0) {
            audio.samples.size * 1000L / audio.sampleRate
        } else {
            0L
        }
        val synthMs = SystemClock.elapsedRealtime() - startedAt
        val rtf = if (audioMs > 0) "%.3f".format(synthMs.toDouble() / audioMs.toDouble()) else "n/a"
        Log.i(
            TAG,
            "stage=synth OK sid=$speakerId chars=${chunk.length} ms=$synthMs " +
                "samples=${audio.samples.size} sample_rate=${audio.sampleRate} " +
                "audio_ms=$audioMs rtf=$rtf"
        )
        return audio
    }

    /**
     * 把 [audio] 写进 AudioTrack 并等它播完。
     *
     * 用非阻塞分块写而不是“一次阻塞 write 全部样本”：阻塞写期间 [stop] 没有可靠的中断点，
     * 用户点“停止”后会一直卡在当前回复上。分块写每次检查 [generation]，停止/换文本最多延迟
     * 一个重试间隔。写完还要等缓冲区放完（`write` 只代表“进了缓冲区”），否则尾音会被截掉。
     *
     * 焦点被夺走时同样要在写入/等待间隙退出：`audioFocus.lost` 与 `generation` 一起构成
     * 中断条件，最多延迟一个重试/轮询间隔（10–20 ms），不是等整块播完。
     */
    private fun play(audio: GeneratedAudio, token: Long) {
        val samples = ShortArray(audio.samples.size) { index ->
            (audio.samples[index].coerceIn(-1.0f, 1.0f) * 32767.0f).toInt().toShort()
        }
        val sampleRate = audio.sampleRate.takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferBytes = if (minBuffer > 0) {
            maxOf(minBuffer * 2, MIN_BUFFER_BYTES)
        } else {
            FALLBACK_BUFFER_BYTES
        }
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
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            throw IllegalStateException("AudioTrack not initialized")
        }
        playingTrack = track
        try {
            track.play()
            var written = 0
            var lastProgressAt = SystemClock.elapsedRealtime()
            while (written < samples.size && isCurrent(token) && !audioFocus.lost) {
                val count = minOf(WRITE_CHUNK_SAMPLES, samples.size - written)
                val accepted = try {
                    track.write(samples, written, count, AudioTrack.WRITE_NON_BLOCKING)
                } catch (error: Exception) {
                    Log.w(TAG, "stage=playback write ended: ${error.javaClass.simpleName}")
                    break
                }
                if (accepted > 0) {
                    written += accepted
                    lastProgressAt = SystemClock.elapsedRealtime()
                } else {
                    // 音轨坏掉时 write 可能永远返回 0：既不能卡死 worker，也不能假装播放成功。
                    if (SystemClock.elapsedRealtime() - lastProgressAt > WRITE_STALL_MS) {
                        Log.w(TAG, "stage=playback stalled at written=$written/${samples.size}")
                        break
                    }
                    Thread.sleep(WRITE_RETRY_MS)
                }
            }
            if (audioFocus.lost) {
                Log.w(TAG, "stage=playback interrupted by audio focus loss at " +
                    "written=$written/${samples.size}")
            }
            if (written > 0 && isCurrent(token) && !audioFocus.lost) {
                val audioMs = samples.size * 1000L / sampleRate
                val deadline = SystemClock.elapsedRealtime() + audioMs + PLAYBACK_GRACE_MS
                while (
                    isCurrent(token) &&
                    !audioFocus.lost &&
                    track.playbackHeadPosition < written &&
                    SystemClock.elapsedRealtime() < deadline
                ) {
                    Thread.sleep(PLAYBACK_POLL_MS)
                }
            }
            Log.i(
                TAG,
                "stage=playback written=$written/${samples.size} samples " +
                    "sample_rate=$sampleRate state=${track.state}"
            )
        } finally {
            playingTrack = null
            runCatching { track.stop() }
            runCatching { track.flush() }
            runCatching { track.release() }
        }
    }

    private fun releaseEngine() {
        runCatching { engine?.release() }
        engine = null
        loadedPlan = null
    }

    private fun planForNow(): OfflineTtsPlan? {
        // 尾随 lambda 会绑定到最后一个参数（entries），所以这里必须显式命名 installed。
        val decision = OfflineTtsSelection.decide(
            installed = { entry ->
                SpeechModelStorage.isInstalled(
                    root,
                    entry,
                    SpeechModelStorage.requiredFilesFor(entry)
                )
            }
        )
        return OfflineTtsLaunchPlan.planFor(decision, root, currentSpeakerId())
    }

    private fun isCurrent(token: Long): Boolean = !released && generation == token

    private companion object {
        const val TAG = "MCA-TTS-OFFLINE"
        const val THREAD_NAME = "mca-offline-tts"
        const val DEFAULT_SAMPLE_RATE = 24_000
        const val MIN_BUFFER_BYTES = 8_192
        const val FALLBACK_BUFFER_BYTES = 16_384

        /** 每次最多写 100 ms（24 kHz 单声道），让 stop 的响应足够细。 */
        const val WRITE_CHUNK_SAMPLES = 2_400
        const val WRITE_RETRY_MS = 10L

        /** 连续 5 s 写不进去就判定音轨异常，不让 worker 卡死。 */
        const val WRITE_STALL_MS = 5_000L
        const val PLAYBACK_POLL_MS = 20L
        const val PLAYBACK_GRACE_MS = 2_000L
    }
}

/**
 * 把一段（最多 2000 字的）朗读文本切成适合“整段离线合成”的小块。
 *
 * 为什么必须有：Kokoro 的 `generate` 会先把整段文本算成完整音频再返回。一次喂 2000 字，
 * 用户要等数分钟才听到第一个字（RTF≈1）。按句末标点切块后，首块出音即播，后续块顺序跟上，
 * 峰值内存也从“整段音频”降到“一块音频”。
 *
 * 纯函数，可单测。规则：
 * 1. 只在句末标点（中英标点、分号、换行）处切；
 * 2. 单句超过 [MAX_CHARS_PER_CHUNK] 时硬切（宁可句子中间停顿，也不能攒成一大块）；
 * 3. 只有标点的碎片丢掉（念标点没有意义），其余文字不丢失。
 */
internal object OfflineTtsTextChunker {

    /** 60 字 ≈ 12–15 s 语音；首块通常是一个短句，远小于这个上限。 */
    const val MAX_CHARS_PER_CHUNK: Int = 60

    private val TERMINATORS: Set<Char> = setOf('。', '！', '？', '；', '!', '?', ';', '\n', '\r')

    fun chunk(text: String, maxChars: Int = MAX_CHARS_PER_CHUNK): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val limit = maxChars.coerceAtLeast(1)
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        for (sentence in sentencesOf(trimmed)) {
            if (sentence.length > limit) {
                flush(current, chunks)
                splitHard(sentence, limit, chunks)
                continue
            }
            if (current.isNotEmpty() && current.length + sentence.length > limit) {
                flush(current, chunks)
            }
            current.append(sentence)
        }
        flush(current, chunks)
        return chunks
    }

    private fun sentencesOf(text: String): List<String> {
        val sentences = mutableListOf<String>()
        val buffer = StringBuilder()
        for (index in text.indices) {
            val ch = text[index]
            buffer.append(ch)
            val englishStop = ch == '.' && (index + 1 >= text.length || text[index + 1].isWhitespace())
            if (ch in TERMINATORS || englishStop) {
                emit(buffer, sentences)
            }
        }
        emit(buffer, sentences)
        return sentences
    }

    private fun emit(buffer: StringBuilder, out: MutableList<String>) {
        val piece = buffer.toString().trim()
        buffer.setLength(0)
        if (piece.isNotEmpty() && hasSpeakableContent(piece)) out += piece
    }

    private fun splitHard(sentence: String, maxChars: Int, out: MutableList<String>) {
        val size = maxChars.coerceAtLeast(1)
        var index = 0
        while (index < sentence.length) {
            val end = minOf(index + size, sentence.length)
            val piece = sentence.substring(index, end).trim()
            if (piece.isNotEmpty() && hasSpeakableContent(piece)) out += piece
            index = end
        }
    }

    private fun flush(current: StringBuilder, out: MutableList<String>) {
        if (current.isEmpty()) return
        val piece = current.toString().trim()
        current.setLength(0)
        if (piece.isNotEmpty() && hasSpeakableContent(piece)) out += piece
    }

    private fun hasSpeakableContent(piece: String): Boolean = piece.any { it.isLetterOrDigit() }
}
