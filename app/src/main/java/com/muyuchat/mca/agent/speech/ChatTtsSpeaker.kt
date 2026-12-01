package com.muyuchat.mca.agent.speech

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.muyuchat.mca.speech.AndroidOfflineTtsAudioFocus
import com.muyuchat.mca.speech.CloudTtsTier
import com.muyuchat.mca.speech.KokoroVoices
import com.muyuchat.mca.speech.OfflineTtsSpeed
import com.muyuchat.mca.speech.OfflineTtsSpeaker
import com.muyuchat.mca.speech.OfflineTtsTier
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 本地朗读（IRIDIS 有、MCA 此前没有的能力）。
 *
 * ## 为什么单独一个类
 *
 * `TextToSpeech` 的生命周期很难用对：构造即异步初始化、`speak` 只有在初始化完成后才有效、
 * 不 `shutdown` 会泄漏一个绑定服务、而引擎缺失时 `init` 会回调 **`ERROR`(-1)** 而不是抛异常。
 * 把这些收在一个类里，UI 侧只需要 `speak(text)` / `stop()` / `release()`。
 *
 * ## 多引擎回退（2026-11-13 真机驱动）
 *
 * 本机 `settings secure tts_default_synth` 指向 `com.xiaomi.mibrain.speech`，
 * 该服务声明公开可绑（不需要 `BIND_*` 权限），但 `TextToSpeech` 初始化仍稳定返回 **`-1`**；
 * 即使 `pm enable` 之后依旧如此。设备上也没有第二个引擎（无 Google TTS）。
 *
 * 与其只试默认引擎就放弃，这里改为：**初始化失败时枚举所有声明 TTS 服务的包，逐个尝试**。
 * 换一台装了可用引擎的设备（或之后装上）就能自动用上，不需要改代码。
 *
 * ## 失败要说出来
 *
 * 全试完仍失败时调用 [onUnavailable]。此前这条路径**完全静默** ——
 * 用户点了「朗读回答」什么都不会发生，看不出是没声音还是按钮坏了。
 *
 * ## 关键行为
 *
 * 1. **懒初始化**：第一次 `speak` 才建引擎 —— 绝大多数会话不会朗读，不该在启动时就绑服务；
 * 2. **初始化竞态**：未完成时收到的文本会排队，完成后立刻朗读**最新**那条；
 * 3. **引擎缺失不崩**：失败只回调、只记日志，UI 仍可用；
 * 4. **文本先经 [TtsTextPreparer]**：不念 Markdown 符号。
 *
 * ## 离线优先、系统兜底（2026-11-27 接入 Kokoro）
 *
 * 传入 [offlineTtsRoot] 后，每次 `speak` 先问离线实现（[OfflineTtsSpeaker]）：
 * - 盘上有完整、已验证配置的 Kokoro → 交给它合成播放（返回 `true`）；
 * - 没装 / 目录残缺 / 条目未验证 → **完全走下面这套系统 TTS 路径**，行为与接线前一致；
 * - 运行期（加载/合成/播放）失败 → 离线侧把**剩余文本**交回来，这里用系统 TTS 继续念，
 *   不会静默无声。初始化失败后该实例不再尝试离线，避免每次朗读都白等一次加载。
 * - 音频焦点：离线侧在第一次出声前请求 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`，读完 / `stop` /
 *   失败时释放；收到任何 LOSS 类回调就停止播放并释放（见 `OfflineTtsAudioFocusPolicy`），
 *   避免和来电或其它播放器叠加。
 * - 音色：离线侧 `sid` 由宿主以 provider 注入，默认 [KokoroVoices.DEFAULT_SPEAKER_ID]（官方映射
 *   中文女声 `zf_001`）；设置页切音色后下一次朗读生效（见 `SpeechVoiceStore`）。
 *
 * `offlineTtsRoot = null`（未接线宿主、debug 探针、单测）时连判定都不做，
 * 保证既有行为与开销不变。
 *
 * ## 云端优先（2026-11-29 SP-CLOUD）
 *
 * 注入 [cloudTts] 后，每次 `speak` 先问云端（OpenAI 兼容 `POST /audio/speech`）：
 * - **默认关闭**：开关未打开、或现有云端模型还没填 Base URL / API Key 时，`CloudTtsSpeaker`
 *   直接返回“不接”，下面“Kokoro → 系统 TTS”的每一步与接线云端前逐字一致；
 * - 云端接下时返回 `true`；合成/播放失败会把**剩余文本**回传，这里用 Kokoro 继续念，Kokoro 也
 *   接不住再交给系统 TTS——三级都不丢句子；
 * - 用户 `stop()` 或开始新一条朗读时，云端的合成/音轨与离线的一样被丢弃，不补念旧内容。
 *
 * 回放要求网关返回 `response_format=wav`（见 [CloudTtsSpeaker]）；不支持的网关会失败并回落，
 * 不会静默无声。
 */
internal class ChatTtsSpeaker(
    private val context: Context,
    private val languageTag: String = Locale.getDefault().toLanguageTag(),
    /** 所有引擎都不可用时回调一次（用于给用户可见的提示）。 */
    private val onUnavailable: () -> Unit = {},
    /** 离线 TTS 模型根目录（`filesDir/speech-models`）；null = 只用系统 TTS。 */
    offlineTtsRoot: File? = null,
    /**
     * 离线朗读音色的**读取入口**（Kokoro `sid`）。默认 [KokoroVoices.DEFAULT_SPEAKER_ID]（`zf_001`）。
     *
     * 传闭包而不是固定 Int：设置页切音色后，下一次朗读（含试听）会重新读取，不需要重建本实例
     * 或 native 引擎。无效值仍由 `OfflineTtsSpeaker` 归一化。生产注入 `SpeechVoiceStore::read`。
     */
    offlineSpeakerId: () -> Int = { KokoroVoices.DEFAULT_SPEAKER_ID },
    /**
     * 云端朗读实现；null = 未接线（既有行为）。
     *
     * 判据（开关 + Base URL + API Key + 模型名/音色）由 `CloudTtsSpeaker` 每次朗读前重新读，
     * **默认关闭**：未显式开启时它连线程都不会排，`speak` 原样走下面的离线优先路径。
     * 运行期失败回传**剩余文本**，由这里继续交给 Kokoro/系统 TTS（不丢句子、不静默）。
     */
    private val cloudTts: CloudTtsTier? = null,
    /**
     * 离线朗读能力；null = 按 [offlineTtsRoot] 构造生产实现（既有行为）。
     *
     * 单测注入假实现，覆盖「cloud / offline / system 三种忙碌与空闲的组合」；
     * 生产装配仍只传 `offlineTtsRoot`，不会多出第二套播放器。
     */
    private val offlineTts: OfflineTtsTier? = null
) {

    private val initialized = AtomicBoolean(false)
    private val exhausted = AtomicBoolean(false)
    private var tts: TextToSpeech? = null

    /**
     * 离线/云端失败回调要回到主线程用系统 TTS 继续念（TextToSpeech 的初始化/回调都在主线程）。
     *
     * 惰性创建：只有真的发生“云端/离线失败回落”时才需要 Handler。`isBusy()` 这类只读探针
     * （单测、播放中的轮询）因此不会在构造时触碰 Looper；Handler 仍然显式绑定主线程 Looper，
     * 从 worker 线程首次创建也安全。
     */
    private val mainHandler: Handler by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Handler(Looper.getMainLooper())
    }

    /** 停止代次：离线失败发生在 stop 之后时，不再补念旧内容。 */
    @Volatile
    private var stopEpoch = 0L

    /**
     * 系统 TTS 这一级是否正在念。
     *
     * 由两处维护：系统路径**接受**文本时先置 true（初始化排队期间用户就该看到停止入口），
     * [UtteranceProgressListener] 的 `onStart` 保持 true、`onDone`/`onError` 清 false。
     * `stop()` / `release()` 里立刻清，和云端/离线两级的行为一致。
     */
    @Volatile
    private var systemSpeaking = false

    /**
     * 当前系统 TTS utterance id。
     *
     * 用 id 过滤迟到的 `onDone`/`onError`：用户连续点两条回答时旧 utterance 的回调不能把
     * 新一条刚置上的忙碌标记清掉。为 null 表示已入队但引擎还在初始化（尚无 id）。
     */
    @Volatile
    private var systemUtteranceId: String? = null

    /**
     * 离线朗读实现；null = 未接线（既有行为）。
     *
     * 第一次 `speak` 才加载 native 权重（见 [OfflineTtsSpeaker]）；这里只持有实例，不在构造时读盘。
     * 失败回落走每次 `speak` 传入的回调（需要核对“这次朗读是否已被 stop”），不在这里固化。
     */
    private val offline: OfflineTtsTier? = offlineTts ?: offlineTtsRoot?.let { root ->
        OfflineTtsSpeaker(
            root = root,
            // AudioManager 由这个适配器持有；speaker 只看见接口，纯决策可单测。
            audioFocus = AndroidOfflineTtsAudioFocus(context),
            speakerIdProvider = offlineSpeakerId
        )
    }

    /** 初始化完成前收到的最后一条待朗读文本。 */
    private var pending: String? = null

    private var utteranceSeq = 0L

    /**
     * 语速倍数；由宿主按用户偏好写入。
     *
     * 存字段而不是只调一次引擎：引擎可能在第一次朗读时才建起来，初始化完成后要重新套用，
     * 否则"设置里调到 1.5 倍，实际还是 1.0"。
     */
    private var speechRate: Float = 1.0f

    /** 已发现的可尝试引擎包名；`null` 表示还没枚举过。 */
    private var enginePackages: List<String?>? = null

    /** 当前正在尝试第几个引擎。 */
    private var engineAttempt = 0

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            onSystemUtteranceStarted(utteranceId)
        }

        override fun onDone(utteranceId: String?) {
            onSystemUtteranceDone(utteranceId)
        }

        /**
         * 系统引擎主动停下（被别的播放器打断、引擎内部取消）也要回到空闲。
         * 旧一条因 `QUEUE_FLUSH` 被替换时它的 id 与当前 id 不同，不会把新读的那条标成空闲。
         */
        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            android.util.Log.w(
                TAG,
                "speak stop utterance=$utteranceId interrupted=$interrupted"
            )
            if (utteranceId != null && systemUtteranceId != null && systemUtteranceId != utteranceId) {
                return
            }
            systemUtteranceId = null
            systemSpeaking = false
        }

        @Deprecated("Required by the platform before API 21; kept for the base class contract.")
        override fun onError(utteranceId: String?) {
            onSystemUtteranceError(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            onSystemUtteranceError(utteranceId, errorCode)
        }
    }

    /**
     * `UtteranceProgressListener.onStart` 的落地：置忙碌标记。
     *
     * 可见性放宽到 `internal` 只为一件事：本模块单测要能在不绑定真实系统引擎的前提下模拟
     * “系统 TTS 开始/结束”回调，断言 [isBusy] 的三种来源组合。生产调用者只有 [listener]。
     */
    internal fun onSystemUtteranceStarted(utteranceId: String?) {
        android.util.Log.w(TAG, "speak start utterance=$utteranceId")
        if (utteranceId == null) return
        // 旧一条的迟到 onStart 不得覆盖新一条的代次。
        val current = systemUtteranceId
        if (current != null && current != utteranceId) return
        systemUtteranceId = utteranceId
        systemSpeaking = true
    }

    /** `UtteranceProgressListener.onDone` 的落地：只有当前 utterance 才能清忙碌标记。 */
    internal fun onSystemUtteranceDone(utteranceId: String?) {
        android.util.Log.w(TAG, "speak done utterance=$utteranceId")
        if (utteranceId != null && systemUtteranceId != null && systemUtteranceId != utteranceId) {
            return
        }
        systemUtteranceId = null
        systemSpeaking = false
    }

    /** `UtteranceProgressListener.onError` 的落地：错误同样意味着这一条不再发出声音。 */
    internal fun onSystemUtteranceError(utteranceId: String?, errorCode: Int? = null) {
        if (errorCode == null) {
            android.util.Log.w(TAG, "speak error utterance=$utteranceId")
        } else {
            android.util.Log.w(TAG, "speak error utterance=$utteranceId code=$errorCode")
        }
        if (utteranceId != null && systemUtteranceId != null && systemUtteranceId != utteranceId) {
            return
        }
        systemUtteranceId = null
        systemSpeaking = false
    }

    /**
     * 枚举所有声明 `android.intent.action.TTS_SERVICE` 的包。
     *
     * 返回的列表里**第一个元素是 `null`**，代表"让系统自己挑默认引擎"。
     * 之后才是具体包名 —— 默认引擎起不来时才有机会换一个。
     */
    private fun discoverEngines(): List<String?> {
        val declared = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager
                .queryIntentServices(Intent(INTENT_ACTION_TTS_SERVICE), 0)
                .mapNotNull { it.serviceInfo?.packageName }
                .distinct()
                .sorted()
        }.getOrDefault(emptyList())
        return buildList {
            add(null)
            declared.forEach(::add)
        }
    }

    private fun ensureEngine(): TextToSpeech? {
        if (exhausted.get()) return null
        if (initialized.get()) return tts
        synchronized(this) {
            if (exhausted.get()) return null
            if (initialized.get()) return tts
            if (enginePackages == null) enginePackages = discoverEngines()
            val packages = enginePackages.orEmpty()
            val target = packages.getOrNull(engineAttempt)
            android.util.Log.w(
                TAG,
                "init attempt=$engineAttempt engine=" + (target ?: "<system default>") +
                    " candidates=" + packages
            )
            val engine = if (target != null) {
                TextToSpeech(context.applicationContext, ::onInit, target)
            } else {
                TextToSpeech(context.applicationContext, ::onInit)
            }
            tts = engine
            return engine
        }
    }

    private fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val language = runCatching { tts?.setLanguage(Locale.forLanguageTag(languageTag)) }
                .getOrNull()
            val languageOk = language != null &&
                language != TextToSpeech.LANG_MISSING_DATA &&
                language != TextToSpeech.LANG_NOT_SUPPORTED
            android.util.Log.w(TAG, "init ok language=$languageTag supported=$languageOk")
            // 初始化前设置的语速在这里补上；失败只是保持引擎默认值，不该中断朗读。
            runCatching { tts?.setSpeechRate(speechRate) }
            initialized.set(true)
            pending?.let { queued ->
                pending = null
                // 这条已经在系统路径上被接受过，初始化完成后直接交给系统引擎，
                // 不再重新走“离线优先”分流（否则会在引擎初始化回调里二次判定）。
                // 先清掉“已入队”标记：真正的 idle→busy 由 speakWithSystemTts 的入队/回调维护，
                // 不把一次失败的 speak 留成永久的「停止朗读」。
                systemSpeaking = false
                systemUtteranceId = null
                speakWithSystemTts(queued)
            }
            return
        }

        // 这个引擎起不来：换下一个。
        val packages = enginePackages.orEmpty()
        val next = engineAttempt + 1
        android.util.Log.w(
            TAG,
            "init failed status=$status engineIndex=$engineAttempt of ${packages.size}"
        )
        runCatching { tts?.shutdown() }
        tts = null
        if (next < packages.size) {
            engineAttempt = next
            ensureEngine()
            return
        }
        // 全部失败：明确降级，并让宿主能提示用户。
        android.util.Log.w(TAG, "no usable TTS engine among ${packages.size} candidate(s)")
        exhausted.set(true)
        pending = null
        // 引擎全失败：排队等待的文本永远不会被念，忙碌标记必须同时清掉。
        systemSpeaking = false
        systemUtteranceId = null
        runCatching { onUnavailable() }
    }

    /**
     * 朗读 [rawText]（会先经 [TtsTextPreparer]）。
     *
     * 返回是否**已接受**：`false` 表示清理后没有可朗读的内容、已知所有引擎都不可用，
     * 或离线/系统两条路径都没接住。离线已接受时返回 `true`（后续合成在后台进行）；
     * 若离线随后失败，会通过回调改走系统 TTS。
     */
    fun speak(rawText: String): Boolean {
        val text = TtsTextPreparer.prepare(rawText)
        if (text.isEmpty()) {
            android.util.Log.w(TAG, "skip: nothing speakable after preparation")
            return false
        }
        // 云端优先（SP-CLOUD）：只有显式开启且判据通过时 `CloudTtsSpeaker` 才会接下这一段。
        // 判据不通过时它返回 false，下面这条离线优先路径与接线前逐字一致。
        val cloudSpeaker = cloudTts
        if (cloudSpeaker != null) {
            val epochAtSpeak = stopEpoch
            val accepted = cloudSpeaker.speak(text) { remainingText ->
                mainHandler.post {
                    // 用户已经按了停止/开始新一条：不要补念旧内容。
                    if (stopEpoch == epochAtSpeak) speakOfflineThenSystem(remainingText)
                }
            }
            if (accepted) {
                android.util.Log.w(TAG, "speak route=cloud chars=${text.length}")
                return true
            }
            android.util.Log.w(TAG, "speak route=offline/system (cloud not usable)")
        }
        return speakOfflineThenSystem(text)
    }

    /**
     * 离线优先（Kokoro）→ 系统 TTS；云端失败后也用同一条链继续念**剩余文本**。
     *
     * 这段逻辑就是接线云端之前的原实现，搬到这里只为了让云端失败时能复用它：
     * 顺序、判定、系统回落的每一步都没有改。
     */
    private fun speakOfflineThenSystem(text: String): Boolean {
        // 内置优先：只有完整且配置已验证的模型才会被 OfflineTtsSpeaker 接受。否则原样走系统 TTS。
        val offlineSpeaker = offline
        if (offlineSpeaker != null) {
            val epochAtSpeak = stopEpoch
            val accepted = offlineSpeaker.speak(text) { remainingText ->
                mainHandler.post {
                    // 用户已经按了停止/开始新一条：不要补念旧内容。
                    if (stopEpoch == epochAtSpeak) speakWithSystemTts(remainingText)
                }
            }
            if (accepted) {
                android.util.Log.w(TAG, "speak route=offline chars=${text.length}")
                return true
            }
            android.util.Log.w(TAG, "speak route=system (offline not usable)")
        }
        return speakWithSystemTts(text)
    }

    /** 系统 TTS 路径：即接线离线前的全部行为（懒初始化、引擎轮询、排队、失败回调）。 */
    private fun speakWithSystemTts(text: String): Boolean {
        if (exhausted.get()) return false
        val engine = ensureEngine() ?: return false
        if (!initialized.get()) {
            synchronized(this) { pending = text }
            // 引擎还在初始化：文本已排队，用户已经点了朗读，停止入口应当立刻出现。
            // 真正的 utterance id 在 onInit 成功后由下面这条 speak 路径补上。
            systemUtteranceId = null
            systemSpeaking = true
            android.util.Log.w(TAG, "queued until init completes chars=" + text.length)
            return true
        }
        val utteranceId = "mca-tts-" + (++utteranceSeq)
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        android.util.Log.w(
            TAG,
            "speak result=$result chars=${text.length} utterance=$utteranceId"
        )
        if (result == TextToSpeech.SUCCESS) {
            // onStart 通常很快回来；先置位避免 200–300 ms 的轮询窗口里按钮闪回「朗读回答」。
            systemUtteranceId = utteranceId
            systemSpeaking = true
        } else {
            systemUtteranceId = null
            systemSpeaking = false
        }
        return result == TextToSpeech.SUCCESS
    }

    /** 离线 TTS 现在是否真的可用（完整目录 + 已验证配置）；设置页的“不可用”提示据此消除。 */
    fun hasOfflineTtsAvailable(): Boolean = offline?.hasUsableModel() == true

    /** 云端朗读现在是否真的可用（判据通过）；与设置页投影同源，用来解释当前生效的那一级。 */
    fun hasCloudTtsAvailable(): Boolean = cloudTts?.hasUsableConfig() == true

    /**
     * 设置语速倍数（1.0 = 引擎默认）。
     *
     * 钳制/非有限值处理走唯一映射 [OfflineTtsSpeed.normalize]（0.5–2.0，NaN/Inf → 1.0），
     * 与离线 sherpa 的 `speed` 参数共用同一条规则；不改采样率，避免音调跑掉。
     *
     * 立即作用于已初始化的系统引擎；离线侧按 **生成速度参数** 映射（[OfflineTtsSpeaker.setSpeechRate]），
     * 下一次合成生效。引擎尚未就绪时只记下来，等 `onInit` 完成后补用。
     */
    fun setSpeechRate(rate: Float) {
        speechRate = OfflineTtsSpeed.normalize(rate)
        offline?.setSpeechRate(speechRate)
        runCatching { tts?.setSpeechRate(speechRate) }
    }

    /**
     * 当前是否真的在朗读。
     *
     * 三级各报各的忙碌标记：云端 [CloudTtsTier.isBusy]、离线 [OfflineTtsTier.isBusy]、
     * 系统 TTS 的 [systemSpeaking]。UI 只读这一个值，不按机型/后端分支判断。
     */
    fun isBusy(): Boolean =
        systemSpeaking || cloudTts?.isBusy() == true || offline?.isBusy() == true

    /** 停止当前朗读并清空队列（离线合成结果与云端音轨也会被丢弃）。 */
    fun stop() {
        stopEpoch++
        // 系统 TTS 的忙碌标记立刻清；引擎/回调的迟到收尾不会把它重新置回 true
        // （onDone/onError 见对应方法，id 不匹配时不会改标记）。
        systemSpeaking = false
        systemUtteranceId = null
        synchronized(this) { pending = null }
        cloudTts?.stop()
        offline?.stop()
        runCatching { tts?.stop() }
    }

    /** 释放引擎绑定与离线/云端 native 实例。必须由持有者（通常是 ViewModel.onCleared / 组合销毁）调用。 */
    fun release() {
        stopEpoch++
        systemSpeaking = false
        systemUtteranceId = null
        cloudTts?.release()
        offline?.release()
        synchronized(this) {
            pending = null
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
            initialized.set(false)
        }
    }

    private companion object {
        const val TAG = "MCA-TTS"

        /** 与 `PackageManager` 常量同名，避免直接依赖可空的 `TextToSpeech.Engine` 常量表。 */
        const val INTENT_ACTION_TTS_SERVICE = "android.intent.action.TTS_SERVICE"
    }
}
