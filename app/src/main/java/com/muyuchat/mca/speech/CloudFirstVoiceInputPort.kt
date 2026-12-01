package com.muyuchat.mca.speech

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.muyuchat.feature.chat.ChatVoiceInputListener
import com.muyuchat.feature.chat.ChatVoiceInputPort
import com.muyuchat.feature.chat.ChatVoiceInputStart

/**
 * 云端优先，其余原样委托：[云端 → 流式 → 整段离线 → 系统]。
 *
 * ## 为什么是一个包装端口，而不是在离线端口里加分支
 *
 * 离线端口（`OfflineFirstVoiceInputPort`）已经承担“流式 → 整段 → 系统”的判定与流式回退提示。
 * 把云端塞进它内部会让那个文件的职责从“离线优先”变成“全部语音路径”，也让“未显式开启云端时
 * 行为逐字一致”这条硬约束难以自查。包装器把新增的一级**放在最外层**：
 *
 * - 云端判据不通过（默认关闭 / 没配地址 / 没配 Key / 字段非法）→ `delegate.start(...)`，
 *   后面每一级的代码、顺序、提示文案**一行都没变**；
 * - 云端判据通过 → 本次会话交给 `CloudVoiceSession`（录音 + 上传 + 离线兜底），
 *   屏幕上的实时字幕、取消、失败语义与其它路径共用同一套端口契约。
 *
 * ## 判据每次按下重新读
 *
 * [cloudConfig] 是读取入口而不是快照：用户刚在设置里打开开关、刚填好 Key，下一次按键立刻生效；
 * 反过来关掉后也立刻回落。判据本身仍是纯函数 [CloudSpeechRuntime.canUseAsr]（不算设备、不发请求）。
 *
 * ## 停/取消的归属
 *
 * 会话一旦交给 delegate，后续 stop/cancel 也必须由 delegate 处理（否则会出现“包装器停了云端、
 * 系统识别还在听”的双会话）。因此这里用 [delegatedToDelegate] 而不是再猜一次判据。
 *
 * ## 云端失败后的短暂降级
 *
 * 云端那次会话失败时，`CloudVoiceSession` 已经用同一段 PCM 走过整段离线兜底（不重新录音）。
 * 若那一级也没给出文本，界面会拿到可见的识别失败提示（不静默）。**下一次**按键在
 * [CloudSpeechCooldown.DURATION_MS] 内直接走「流式 → 整段离线 → 系统识别」：同一次按键不可能
 * 重开麦克风，系统识别这一级只能这样触达；窗口结束后云端重新参与，不是永久降级。
 */
internal class CloudFirstVoiceInputPort(
    /** 未开启云端 / 判据不通过时原样委托的下一级；生产是离线优先端口。 */
    private val delegate: ChatVoiceInputPort,
    /** 每次按下重新读取判据用的快照（Base URL + API Key + 开关 + 模型名）。 */
    private val cloudConfig: () -> CloudSpeechConfig,
    /** 每次按下重新读语言偏好；与离线路径共用同一个键。 */
    private val language: () -> SpeechLanguage,
    /** 云端失败时用同一段 PCM 做整段离线的兜底入口（与 delegate 内部同一个运行时实例）。 */
    private val offline: OfflineAsrRuntime,
    /** 云端客户端的构造入口；按判据解析出的协议选实现，单测可注入假实现。 */
    private val clientFactory: (CloudSpeechConfig) -> CloudSpeechClient = { config ->
        cloudSpeechClientFor(config)
    },
    private val isPermissionGranted: () -> Boolean,
    private val requestPermission: () -> Unit
) : ChatVoiceInputPort {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeInputId: String? = null
    private var listener: ChatVoiceInputListener? = null
    private var cloudSession: CloudVoiceSession? = null

    /** 当前会话是否交给了下一级（云端不可用时）。 */
    private var delegatedToDelegate = false

    /**
     * 云端最近一次失败的时刻（`SystemClock.elapsedRealtime`，单调时钟）；null = 没有失败。
     *
     * 窗口内下一次按键直接走「流式 → 整段离线 → 系统识别」：同一次按键不可能重开麦克风，
     * 所以系统识别这一级只能靠“下一次按键跳过云端”才真正触达（判据见 [CloudSpeechCooldown]）。
     */
    @Volatile
    private var cloudFailedAtMs: Long? = null

    override fun start(inputId: String, listener: ChatVoiceInputListener): ChatVoiceInputStart {
        if (inputId.isBlank()) return ChatVoiceInputStart.UNAVAILABLE
        if (!isPermissionGranted()) {
            // 与系统端口完全相同：第一次真正要用麦克风时才请求权限。
            requestPermission()
            return ChatVoiceInputStart.NEEDS_PERMISSION
        }
        if (activeInputId == inputId) return ChatVoiceInputStart.STARTED
        if (activeInputId != null) return ChatVoiceInputStart.BUSY

        delegatedToDelegate = false
        // 判据/配置读取的任何异常都按“云端这一级不可用”处理：宁可回落，也不让麦克风按钮失效。
        val config = runCatching { cloudConfig() }.getOrNull()
        val coolingDown = CloudSpeechCooldown.isCoolingDown(
            nowMs = SystemClock.elapsedRealtime(),
            failedAtMs = cloudFailedAtMs
        )
        if (config == null || coolingDown || !CloudSpeechRuntime.canUseAsr(config)) {
            Log.i(
                TAG,
                "path=delegate cloud=" + when {
                    config == null -> "unreadable"
                    coolingDown -> "cooldown"
                    else -> CloudSpeechRuntime.asrAvailability(config).toString()
                }
            )
            val result = delegate.start(inputId, listener)
            delegatedToDelegate = result == ChatVoiceInputStart.STARTED
            return result
        }

        activeInputId = inputId
        this.listener = listener
        // 离线兜底计划在**按下时**判定一次：云端失败发生在松手之后，那时再读盘会多等一次 IO，
        // 而“本机有没有离线模型”在这次按键期间不会变。
        val offlinePlan = runCatching { offline.planForThisPress() }.getOrNull()
        val speechLanguage = runCatching { language() }.getOrDefault(SpeechLanguage.AUTO)
        Log.i(
            TAG,
            "path=cloud endpoint=${CloudSpeechRuntime.transcriptionUrl(config)} " +
                "style=${config.interfaceStyle.wireName} " +
                "model=${config.asrModel} language=${speechLanguage.wireName} " +
                "offlineFallback=${offlinePlan?.entryId ?: "none"}"
        )
        val session = CloudVoiceSession(
            config = config,
            client = clientFactory(config),
            language = speechLanguage,
            offlinePlan = offlinePlan,
            onTranscript = { text -> mainHandler.post { deliverFor(inputId) { it.onFinal(text) } } },
            onFailure = { notice -> mainHandler.post { deliverFor(inputId) { it.onFailure(notice) } } },
            onCloudFailure = {
                cloudFailedAtMs = SystemClock.elapsedRealtime()
                Log.w(TAG, "stage=cloud marked failed; next press skips cloud for ${CloudSpeechCooldown.DURATION_MS}ms")
            },
            onFinished = { mainHandler.post { releaseSession(inputId) } }
        )
        cloudSession = session
        session.start()
        return ChatVoiceInputStart.STARTED
    }

    override fun stop(inputId: String) {
        if (delegatedToDelegate) {
            delegate.stop(inputId)
            return
        }
        if (inputId != activeInputId) return
        // 松手：结束录音并上传；最终文本仍由 onFinal 交付，与其它路径的松手语义一致。
        cloudSession?.requestStop()
    }

    override fun cancel(inputId: String) {
        if (delegatedToDelegate) {
            delegate.cancel(inputId)
            return
        }
        if (inputId != activeInputId) return
        // 取消（上滑）不发 partial/最终结果；录音在会话的 finally 里释放。
        cloudSession?.cancel()
        releaseSession(inputId)
    }

    /** 清空会话归属；幂等，晚到的回调会因为身份不符被丢弃。 */
    private fun releaseSession(inputId: String) {
        if (activeInputId != inputId) return
        activeInputId = null
        listener = null
        cloudSession = null
        delegatedToDelegate = false
    }

    /** 只有 [inputId] 仍是当前会话时才把回调交给 UI。 */
    private fun deliverFor(inputId: String, block: (ChatVoiceInputListener) -> Unit) {
        if (activeInputId != inputId) return
        listener?.let(block)
    }

    private companion object {
        const val TAG = "MCA-VoicePort"
    }
}
