package com.muyuchat.mca.speech

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [CloudTtsSpeaker.isBusy] 的语义测试：**入队即忙、stop 立即空闲**。
 *
 * 用注入的假客户端把 worker 卡在“合成中”：真实现这时会等网络，正是用户需要停止入口的
 * 最长窗口。假客户端不发任何请求；焦点注入也返回 GRANTED，避免在音轨/native 上绕路。
 */
class CloudTtsSpeakerIsBusyTest {

    private class FakeAudioFocus : OfflineTtsAudioFocus {
        override fun request(owner: Long): AudioFocusRequestResult = AudioFocusRequestResult.GRANTED
        override fun abandon(owner: Long) = Unit
        override fun abandonCurrent() = Unit
        override val lost: Boolean get() = false
    }

    /**
     * 合成一直阻塞到测试放行或线程被中断；两种情况都抛出普通异常（等价于“这次合成失败”）。
     * 抛出发生在 stop 之后，所以回落回调必须被 `isCurrent(mine)` 拦掉，不会补念。
     */
    private class BlockingClient(
        private val entered: CountDownLatch,
        private val release: CountDownLatch
    ) : CloudSpeechClient {
        override fun transcribe(wav: ByteArray, language: String?, model: String): String = ""

        override fun synthesize(text: String, voice: String, model: String): ByteArray {
            entered.countDown()
            release.await()
            throw IllegalStateException("fake cloud synthesis stopped by test")
        }
    }

    private fun readyConfig(): CloudSpeechConfig = CloudSpeechConfig(
        baseUrl = "https://example.invalid/v1",
        apiKey = "unit-test-placeholder",
        ttsEnabled = true
    )

    @Test
    fun `busy is true while synthesizing and false immediately after stop`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val speaker = CloudTtsSpeaker(
            configReader = { readyConfig() },
            clientFactory = { _ -> BlockingClient(entered, release) },
            audioFocus = FakeAudioFocus()
        )

        try {
            assertFalse("空闲实例不能显示停止朗读", speaker.isBusy())
            assertTrue(
                "判据通过且请求已入队",
                speaker.speak("这是一段云端朗读测试。") { }
            )
            assertTrue("worker 必须真的进入合成路径", entered.await(3, TimeUnit.SECONDS))
            assertTrue("云端合成中必须显示停止朗读", speaker.isBusy())

            speaker.stop()
            assertFalse("stop 必须立刻清忙碌标记，不等不可中断的合成返回", speaker.isBusy())

            // 幂等：重复停止不会崩，也不会把状态翻回忙碌。
            speaker.stop()
            assertFalse(speaker.isBusy())
        } finally {
            release.countDown()
            speaker.release()
        }
    }

    @Test
    fun `a speaker that never spoke is idle`() {
        val speaker = CloudTtsSpeaker(
            configReader = { readyConfig() },
            clientFactory = { _ -> BlockingClient(CountDownLatch(1), CountDownLatch(1)) },
            audioFocus = FakeAudioFocus()
        )
        try {
            assertFalse(speaker.isBusy())
        } finally {
            speaker.release()
        }
    }
}
