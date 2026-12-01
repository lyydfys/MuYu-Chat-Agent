package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 音频焦点决策的契约测试。
 *
 * 现在没有设备/无法听音，能证明的只有“决策表”：拿到焦点才走离线；任何 LOSS 一律停止并释放。
 * 这些断言是后续接真机时的预期行为说明书——尤其是“来电（LOSS_TRANSIENT）必须停”，
 * 否则离线朗读会在通话里继续念。
 */
class OfflineTtsAudioFocusPolicyTest {

    @Test
    fun aGrantedRequestKeepsTheOfflineRoute() {
        assertEquals(
            OfflineTtsStartDirective.START_OFFLINE,
            OfflineTtsAudioFocusPolicy.onRequestResult(AudioFocusRequestResult.GRANTED)
        )
    }

    @Test
    fun aFailedRequestFallsBackToTheSystemSpeaker() {
        assertEquals(
            "拿不到焦点不能无焦点硬播，必须交回自己会申请焦点的系统 TTS",
            OfflineTtsStartDirective.FALL_BACK_TO_SYSTEM,
            OfflineTtsAudioFocusPolicy.onRequestResult(AudioFocusRequestResult.FAILED)
        )
    }

    @Test
    fun aDelayedRequestAlsoFallsBackBecauseDelayedGainIsNotWired() {
        assertEquals(
            OfflineTtsStartDirective.FALL_BACK_TO_SYSTEM,
            OfflineTtsAudioFocusPolicy.onRequestResult(AudioFocusRequestResult.DELAYED)
        )
    }

    @Test
    fun everyRequestResultHasExactlyOneRoute() {
        AudioFocusRequestResult.entries.forEach { result ->
            val directive = OfflineTtsAudioFocusPolicy.onRequestResult(result)
            assertTrue("$result 必须有明确决策", directive in OfflineTtsStartDirective.entries)
        }
        assertEquals(
            listOf(
                OfflineTtsStartDirective.START_OFFLINE,
                OfflineTtsStartDirective.FALL_BACK_TO_SYSTEM,
                OfflineTtsStartDirective.FALL_BACK_TO_SYSTEM
            ),
            AudioFocusRequestResult.entries.map(OfflineTtsAudioFocusPolicy::onRequestResult)
        )
    }

    @Test
    fun gainEventsKeepPlaying() {
        listOf(
            AudioFocusChange.GAIN,
            AudioFocusChange.GAIN_TRANSIENT,
            AudioFocusChange.GAIN_TRANSIENT_MAY_DUCK,
            AudioFocusChange.GAIN_TRANSIENT_EXCLUSIVE
        ).forEach { change ->
            assertEquals(
                "获得/临时获得焦点不需要停",
                AudioFocusDirective.KEEP_PLAYING,
                OfflineTtsAudioFocusPolicy.onFocusChange(change)
            )
        }
    }

    @Test
    fun permanentLossStopsAndReleases() {
        assertEquals(
            "AUDIOFOCUS_LOSS 必须停止朗读并释放",
            AudioFocusDirective.STOP_AND_ABANDON,
            OfflineTtsAudioFocusPolicy.onFocusChange(AudioFocusChange.LOSS)
        )
    }

    @Test
    fun transientLossAlsoStopsSoACallIsNeverTalkedOver() {
        // 本切片没有暂停/恢复：若 transient loss 继续播，来电期间就会继续出声。
        assertEquals(
            AudioFocusDirective.STOP_AND_ABANDON,
            OfflineTtsAudioFocusPolicy.onFocusChange(AudioFocusChange.LOSS_TRANSIENT)
        )
    }

    @Test
    fun canDuckLossStopsTooBecauseDuckingIsNotImplemented() {
        assertEquals(
            "没有 duck 音量实现时，继续以全音量播放就是抢音",
            AudioFocusDirective.STOP_AND_ABANDON,
            OfflineTtsAudioFocusPolicy.onFocusChange(AudioFocusChange.LOSS_TRANSIENT_CAN_DUCK)
        )
    }

    @Test
    fun everyFocusChangeMapsToExactlyOneDirective() {
        assertEquals(
            AudioFocusChange.entries.size,
            AudioFocusChange.entries.count {
                OfflineTtsAudioFocusPolicy.onFocusChange(it) in AudioFocusDirective.entries
            }
        )
        assertEquals(
            "只有 4 个 GAIN 类事件可以继续，其余 3 个 LOSS 类必须停",
            4,
            AudioFocusChange.entries.count {
                OfflineTtsAudioFocusPolicy.onFocusChange(it) == AudioFocusDirective.KEEP_PLAYING
            }
        )
        assertEquals(
            3,
            AudioFocusChange.entries.count {
                OfflineTtsAudioFocusPolicy.onFocusChange(it) == AudioFocusDirective.STOP_AND_ABANDON
            }
        )
    }
}
