package com.muyuchat.mca.agent.speech

import android.content.ContextWrapper
import com.muyuchat.mca.speech.CloudTtsTier
import com.muyuchat.mca.speech.OfflineTtsTier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ChatTtsSpeaker.isBusy] 的三级组合测试。
 *
 * ## 为什么是假 speaker 而不是真引擎
 *
 * 「正在读」的判据横跨三条完全不同的实现：云端 worker、Kokoro worker、系统 TTS 回调。
 * 真实现分别要网络、数百 MB 权重和一个能被绑定的系统引擎，都不适合 JVM 单测。
 * 这里用实现最小能力面的假 tier 直接驱动三个输入，证明 [ChatTtsSpeaker.isBusy] 是
 * **纯组合**（任一忙即忙），且 `stop()`/`release()` 会把系统那一级也清掉。
 *
 * 系统 TTS 的回调用 `onSystemUtteranceStarted/Done/Error`（生产由 `UtteranceProgressListener`
 * 调用的同一批方法）模拟；`internal` 可见性就是为这条断言留的接缝。
 *
 * 不构造 `TextToSpeech`、不发请求，也不碰 AudioFocus：`ContextWrapper(null)` 只用来满足
 * 构造参数；这里所有方法路径都不会解引用它。
 */
class ChatTtsSpeakerIsBusyTest {

    private class FakeCloudTier : CloudTtsTier {
        var busy = false
        override fun speak(text: String, onFallback: (remainingText: String) -> Unit): Boolean = false
        override fun stop() { busy = false }
        override fun isBusy(): Boolean = busy
        override fun release() { busy = false }
        override fun hasUsableConfig(): Boolean = false
    }

    private class FakeOfflineTier : OfflineTtsTier {
        var busy = false
        override fun speak(
            text: String,
            onFallback: ((remainingText: String) -> Unit)?
        ): Boolean = false
        override fun stop() { busy = false }
        override fun isBusy(): Boolean = busy
        override fun release() { busy = false }
        override fun hasUsableModel(): Boolean = false
        override fun setSpeechRate(rate: Float) = Unit
    }

    private fun speaker(
        cloud: FakeCloudTier? = null,
        offline: FakeOfflineTier? = null
    ): ChatTtsSpeaker = ChatTtsSpeaker(
        context = ContextWrapper(null),
        offlineTtsRoot = null,
        cloudTts = cloud,
        offlineTts = offline
    )

    @Test
    fun `all three tiers idle reports not busy`() {
        val speaker = speaker()
        assertFalse("没有任何一级在朗读时必须是空闲", speaker.isBusy())
    }

    @Test
    fun `cloud tier busy makes the speaker busy and stop clears it`() {
        val cloud = FakeCloudTier()
        val speaker = speaker(cloud = cloud)
        cloud.busy = true
        assertTrue("云端正在合成/播放时按钮必须是停止朗读", speaker.isBusy())

        speaker.stop()
        assertFalse("stop 之后云端这一级必须立刻空闲", cloud.busy)
        assertFalse("stop 之后 speaker 也必须立刻空闲", speaker.isBusy())
    }

    @Test
    fun `offline tier busy makes the speaker busy and stop clears it`() {
        val offline = FakeOfflineTier()
        val speaker = speaker(offline = offline)
        offline.busy = true
        assertTrue("Kokoro 正在合成/播放时按钮必须是停止朗读", speaker.isBusy())

        speaker.stop()
        assertFalse("stop 之后离线这一级必须立刻空闲", offline.busy)
        assertFalse("stop 之后 speaker 也必须立刻空闲", speaker.isBusy())
    }

    @Test
    fun `system tts start and done callbacks toggle busy`() {
        val speaker = speaker()
        assertFalse(speaker.isBusy())

        speaker.onSystemUtteranceStarted("mca-tts-1")
        assertTrue("系统 TTS onStart 后必须显示停止朗读", speaker.isBusy())

        speaker.onSystemUtteranceDone("mca-tts-1")
        assertFalse("系统 TTS onDone 后必须自动回到朗读回答", speaker.isBusy())
    }

    @Test
    fun `system tts error also clears busy`() {
        val speaker = speaker()
        speaker.onSystemUtteranceStarted("mca-tts-7")
        assertTrue(speaker.isBusy())

        speaker.onSystemUtteranceError("mca-tts-7", 3)
        assertFalse("系统 TTS onError 后必须自动回到朗读回答", speaker.isBusy())
    }

    @Test
    fun `late callback from a superseded utterance does not clear the current reading`() {
        val speaker = speaker()
        speaker.onSystemUtteranceStarted("mca-tts-new")
        assertTrue(speaker.isBusy())

        speaker.onSystemUtteranceDone("mca-tts-old")
        assertTrue("旧一条的迟到回调不得把新朗读标成空闲", speaker.isBusy())

        speaker.onSystemUtteranceDone("mca-tts-new")
        assertFalse(speaker.isBusy())
    }

    @Test
    fun `stop clears every tier and is idempotent`() {
        val cloud = FakeCloudTier().apply { busy = true }
        val offline = FakeOfflineTier().apply { busy = true }
        val speaker = speaker(cloud = cloud, offline = offline)
        speaker.onSystemUtteranceStarted("mca-tts-9")
        assertTrue(speaker.isBusy())

        speaker.stop()
        assertFalse("第一次停止后必须空闲", speaker.isBusy())
        // 重复点停止：不能崩，也不能把下一次朗读的标记弄乱（这里只断言仍为空闲）。
        speaker.stop()
        assertFalse("重复停止必须保持空闲", speaker.isBusy())
    }

    @Test
    fun `release clears system busy flag`() {
        val speaker = speaker()
        speaker.onSystemUtteranceStarted("mca-tts-1")
        assertTrue(speaker.isBusy())

        speaker.release()
        assertFalse("release 后必须回到空闲", speaker.isBusy())
    }
}
