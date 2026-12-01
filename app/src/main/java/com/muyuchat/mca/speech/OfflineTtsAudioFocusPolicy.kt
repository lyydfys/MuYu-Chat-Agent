package com.muyuchat.mca.speech

/**
 * 离线朗读的音频焦点决策：**只做判定，不碰 Android 类型**，因此可以被 JVM 单测直接覆盖。
 *
 * ## 为什么需要焦点
 *
 * 离线路径直接写 `AudioTrack`，不经过系统 TTS，平台不会替我们管理混音与打断。不申请焦点时，
 * 朗读会和来电、导航播报、其它播放器叠加。期望行为是：开始出声前拿
 * `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`，读完 / 用户 stop / 失败时释放；焦点被夺走就停下。
 *
 * ## 决策规则（纯函数）
 *
 * 1. **请求结果**：`GRANTED` → 继续走离线；`FAILED` / `DELAYED` → **回落系统 TTS**。
 *    拿不到焦点就不出声，没有“无焦点硬播”的选项；系统 TTS 自己会申请焦点，交回它是正确兜底。
 *    （`DELAYED` 需要额外接线 delayed-gain 回调，本切片不实现，因此也回落。）
 * 2. **焦点变化**：任何 `LOSS` / `LOSS_TRANSIENT` / `LOSS_TRANSIENT_CAN_DUCK` → 停止播放并释放焦点。
 *    - 本切片没有实现暂停/恢复，也没有实现 duck 音量；继续播就是和来电/其它播放器抢音。
 *    - `LOSS_TRANSIENT_CAN_DUCK` 理论上可以降低音量继续，但“降低多少、何时恢复”需要音量控制与
 *      真机听感验证；在无设备的环境里做半套 duck 比停下更糟，所以统一按“停”处理。
 * 3. `GAIN*` → 保持当前播放；真正的“丢过焦点就不再恢复”由持有方的 lost 标记保证
 *    （见 [OfflineTtsAudioFocus.lost]），不靠这个纯函数保存状态。
 */
enum class AudioFocusRequestResult {
    /** 已获得焦点。 */
    GRANTED,

    /** 请求被拒绝（例如其它应用持有独占焦点）。 */
    FAILED,

    /** 请求被延迟授予（本切片没有 delayed-gain 接线，按失败处理）。 */
    DELAYED
}

/** 朗读期间可能收到的焦点变化，一一对应 `AudioManager.AUDIOFOCUS_*`。 */
enum class AudioFocusChange {
    /** 永久获得焦点。 */
    GAIN,

    /** 临时获得焦点。 */
    GAIN_TRANSIENT,

    /** 临时获得焦点且允许 duck 其它音频。 */
    GAIN_TRANSIENT_MAY_DUCK,

    /** 临时独占获得焦点。 */
    GAIN_TRANSIENT_EXCLUSIVE,

    /** 永久失去焦点。 */
    LOSS,

    /** 临时失去焦点（典型：来电、导航播报）。 */
    LOSS_TRANSIENT,

    /** 临时失去焦点，允许当前持有方降低音量继续。 */
    LOSS_TRANSIENT_CAN_DUCK
}

/** 这一次 `speak` 还能不能继续走离线路径。 */
enum class OfflineTtsStartDirective {
    /** 继续离线合成播放。 */
    START_OFFLINE,

    /** 原样回落系统 TTS。 */
    FALL_BACK_TO_SYSTEM
}

/** 收到焦点变化后对当前朗读的处理。 */
enum class AudioFocusDirective {
    /** 保持播放（可能只是别人把焦点还给了我们）。 */
    KEEP_PLAYING,

    /** 立即停止播放并释放焦点。 */
    STOP_AND_ABANDON
}

/** [OfflineTtsAudioFocusPolicy] 的决策入口；纯函数，无 Android 依赖、无状态。 */
object OfflineTtsAudioFocusPolicy {

    /** 请求焦点之后：拿到才播，拿不到交回系统 TTS。 */
    fun onRequestResult(result: AudioFocusRequestResult): OfflineTtsStartDirective =
        when (result) {
            AudioFocusRequestResult.GRANTED -> OfflineTtsStartDirective.START_OFFLINE
            AudioFocusRequestResult.FAILED,
            AudioFocusRequestResult.DELAYED -> OfflineTtsStartDirective.FALL_BACK_TO_SYSTEM
        }

    /** 收到焦点变化之后：只有真正的 GAIN 类事件可以继续，任何 LOSS 类事件都必须停。 */
    fun onFocusChange(change: AudioFocusChange): AudioFocusDirective =
        when (change) {
            AudioFocusChange.GAIN,
            AudioFocusChange.GAIN_TRANSIENT,
            AudioFocusChange.GAIN_TRANSIENT_MAY_DUCK,
            AudioFocusChange.GAIN_TRANSIENT_EXCLUSIVE -> AudioFocusDirective.KEEP_PLAYING

            AudioFocusChange.LOSS,
            AudioFocusChange.LOSS_TRANSIENT,
            AudioFocusChange.LOSS_TRANSIENT_CAN_DUCK ->
                AudioFocusDirective.STOP_AND_ABANDON
        }
}

/**
 * 焦点能力的注入点：生产实现包 `AudioManager`，单测/纯逻辑不依赖 Android。
 *
 * 实现必须是线程安全的：`request()` 在 worker 线程调用，`abandon()` / `abandonCurrent()`
 * 可能来自主线程的焦点回调或用户的 `stop()`，`lost` 会被写入循环高频读取。
 *
 * ## owner（朗读代次）
 *
 * 每次 `speak` 有一个递增的 owner；两次朗读可能短暂重叠，旧朗读迟到收尾时**不得**释放
 * 新朗读持有的焦点。所以释放必须带 owner，由实现按 [AudioFocusOwnership] 的规则判定。
 */
internal interface OfflineTtsAudioFocus {

    /**
     * 请求 `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`，并把焦点记在 [owner] 名下。
     * 每次朗读重新请求（上一次结束已释放），[lost] 会同时重置为 false。
     */
    fun request(owner: Long): AudioFocusRequestResult

    /** 释放 [owner] 持有的焦点；owner 已过期（被新朗读接手）时是空操作，绝不误放别人的焦点。 */
    fun abandon(owner: Long)

    /** 释放当前仍持有的焦点；给 `stop()` / `release()` 用（它们不知道具体 owner 代次）。 */
    fun abandonCurrent()

    /**
     * 是否已经被夺走焦点。为 true 时 worker 必须停止写入，即使 `generation` 没变。
     * [request] 会把它重置为 false（新一次朗读重新开始）。
     */
    val lost: Boolean
}
