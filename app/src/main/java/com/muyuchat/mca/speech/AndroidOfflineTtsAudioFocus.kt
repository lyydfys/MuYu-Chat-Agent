package com.muyuchat.mca.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [OfflineTtsAudioFocus] 的生产实现：真正的 `AudioManager` 焦点请求/释放与回调。
 *
 * 从 [com.muyuchat.mca.speech.OfflineTtsSpeaker] 注入（构造参数），因此 speaker 本身不直接依赖
 * `AudioManager`；纯决策 [OfflineTtsAudioFocusPolicy] 与这个适配器分开，单测不需要 Robolectric。
 *
 * ## 生命周期
 *
 * 一次 `speak` 里：第一次出声前 [request]（把焦点记在该次朗读的 owner 名下），
 * 读完/失败时 [abandon]（带 owner，过期 owner 不误放别人的焦点）；用户 `stop()` / `release()`
 * 走 [abandonCurrent] 立即释放。[request] 会把 [lost] 重置为 false；一旦收到任何 LOSS 类回调，
 * 先置 `lost` 再立即释放焦点——不把焦点占到来电或其它播放器结束之后，worker 在下一个
 * 写入间隙看到 `lost` 就会停下。
 *
 * 回调通过主线程 Handler 投递（`AudioFocusRequest` 不传 Handler 时绑定调用线程的 Looper，
 * 而 `request()` 在 worker 线程上调用），所以这里显式指定 main looper。
 */
internal class AndroidOfflineTtsAudioFocus(context: Context) : OfflineTtsAudioFocus {

    private val audioManager: AudioManager? =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val lostFlag = AtomicBoolean(false)

    /** 谁申请就谁释放；两条朗读短暂重叠时旧朗读的迟到释放不得掐掉新朗读的焦点。 */
    private val ownership = AudioFocusOwnership()

    private val listener = AudioManager.OnAudioFocusChangeListener { changeCode ->
        val change = changeOf(changeCode) ?: return@OnAudioFocusChangeListener
        when (OfflineTtsAudioFocusPolicy.onFocusChange(change)) {
            AudioFocusDirective.STOP_AND_ABANDON -> {
                lostFlag.set(true)
                // 先置 lost 再释放：worker 与回调都看到“这次朗读已作废”。
                abandonCurrent()
                Log.i(TAG, "stage=focus change=${change.name} -> stop & abandon")
            }

            AudioFocusDirective.KEEP_PLAYING ->
                Log.i(TAG, "stage=focus change=${change.name} -> keep playing")
        }
    }

    private val focusRequest: AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            // 本切片不实现 delayed gain：拿不到就回落系统 TTS（见纯决策）。
            .setAcceptsDelayedFocusGain(false)
            // 不实现 duck 音量：任何 LOSS 都直接停，不靠“被 duck 时暂停”。
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(listener, Handler(Looper.getMainLooper()))
            .build()

    override fun request(owner: Long): AudioFocusRequestResult {
        lostFlag.set(false)
        ownership.claim(owner)
        val manager = audioManager ?: run {
            ownership.release(owner)
            Log.w(TAG, "stage=focus unavailable: no AudioManager")
            return AudioFocusRequestResult.FAILED
        }
        val result = manager.requestAudioFocus(focusRequest)
        Log.i(TAG, "stage=focus request owner=$owner result=$result")
        return when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> AudioFocusRequestResult.GRANTED
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                // 本切片不接 delayed gain：本次朗读不会走离线，账本清空。
                ownership.release(owner)
                AudioFocusRequestResult.DELAYED
            }

            else -> {
                ownership.release(owner)
                AudioFocusRequestResult.FAILED
            }
        }
    }

    override fun abandon(owner: Long) {
        // 过期 owner（已被新朗读接手）必须空操作，否则会掐掉新朗读刚申请的焦点。
        if (!ownership.release(owner)) {
            Log.i(TAG, "stage=focus abandon owner=$owner ignored (superseded)")
            return
        }
        audioManager?.abandonAudioFocusRequest(focusRequest)
        Log.i(TAG, "stage=focus abandon owner=$owner")
    }

    override fun abandonCurrent() {
        if (!ownership.releaseCurrent()) return
        audioManager?.abandonAudioFocusRequest(focusRequest)
        Log.i(TAG, "stage=focus abandon current")
    }

    override val lost: Boolean get() = lostFlag.get()

    private fun changeOf(changeCode: Int): AudioFocusChange? = when (changeCode) {
        AudioManager.AUDIOFOCUS_GAIN -> AudioFocusChange.GAIN
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT -> AudioFocusChange.GAIN_TRANSIENT
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK -> AudioFocusChange.GAIN_TRANSIENT_MAY_DUCK
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE ->
            AudioFocusChange.GAIN_TRANSIENT_EXCLUSIVE
        AudioManager.AUDIOFOCUS_LOSS -> AudioFocusChange.LOSS
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusChange.LOSS_TRANSIENT
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> AudioFocusChange.LOSS_TRANSIENT_CAN_DUCK
        // 平台新增的未知码：不猜语义，交给纯决策之外的保守路径（不改变播放）。
        else -> null
    }

    private companion object {
        const val TAG = "MCA-TTS-OFFLINE"
    }
}
