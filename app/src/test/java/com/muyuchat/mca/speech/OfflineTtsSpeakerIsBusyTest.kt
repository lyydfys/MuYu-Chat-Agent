package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelStorage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [OfflineTtsSpeaker.isBusy] 的语义测试：**接受即忙、stop 立即空闲**。
 *
 * ## 为什么注入假 executor
 *
 * 真 worker 一启动就会加载 Kokoro native 权重（JVM 单测里必失败），忙碌状态会瞬间结束，
 * 「stop 前确实忙」就无法稳定断言。这里注入一个只登记、不执行任务的 [PendingExecutor]：
 *
 * - `speak()` 的接受路径（计划判定 + 入队）照常走生产代码，因此 busy 真的被置位；
 * - worker 不运行，不会触碰 native/audio；
 * - `stop()` 后断言立即回到 false，重复 stop 仍为空闲。
 *
 * 目录用临时文件伪造官方布局（与 `SpeechVoiceOfflineTtsPlanTest` 同一做法），不放权重。
 */
class OfflineTtsSpeakerIsBusyTest {

    /** 只登记任务、不执行；`shutdown` 后拒绝，行为和真实 executor 对齐。 */
    private class PendingExecutor : AbstractExecutorService() {
        private var shutdown = false
        val submitted = mutableListOf<Runnable>()

        override fun execute(command: Runnable) {
            if (shutdown) throw RejectedExecutionException("pending executor shut down")
            submitted += command
        }

        override fun shutdown() {
            shutdown = true
        }

        override fun shutdownNow(): MutableList<Runnable> {
            shutdown = true
            val pending = submitted.toMutableList()
            submitted.clear()
            return pending
        }

        override fun isShutdown(): Boolean = shutdown
        override fun isTerminated(): Boolean = shutdown
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
    }

    /** 焦点假实现：本测试不进入合成，任何请求都不该发生。 */
    private class RecordingAudioFocus : OfflineTtsAudioFocus {
        val requests = mutableListOf<Long>()
        override fun request(owner: Long): AudioFocusRequestResult {
            requests += owner
            return AudioFocusRequestResult.FAILED
        }
        override fun abandon(owner: Long) = Unit
        override fun abandonCurrent() = Unit
        override val lost: Boolean get() = false
    }

    private fun tempRoot(): File = Files.createTempDirectory("offline-tts-busy").toFile()

    /** 伪造一个官方布局的 Kokoro 目录：必需文件 + dict + 两个 lexicon；不复制权重。 */
    private fun fakeKokoroInstall(root: File) {
        val entry = SpeechModelCatalog.kokoroTts
        val dir = SpeechModelStorage.modelDir(root, entry)
        dir.mkdirs()
        SpeechModelStorage.requiredFilesFor(entry).forEach { name ->
            File(dir, name).writeText("fake")
        }
        File(dir, OfflineTtsLaunchPlan.DICT_DIR).mkdirs()
        OfflineTtsLaunchPlan.LEXICON_FILES.forEach { name ->
            File(dir, name).writeText("fake")
        }
    }

    @Test
    fun `busy is true after accept and false immediately after stop`() {
        val root = tempRoot()
        fakeKokoroInstall(root)
        val executor = PendingExecutor()
        val focus = RecordingAudioFocus()
        val speaker = OfflineTtsSpeaker(
            root = root,
            audioFocus = focus,
            worker = executor
        )

        try {
            assertFalse("空闲实例不能显示停止朗读", speaker.isBusy())
            assertTrue("完整模型目录必须让 speak 接受这次朗读", speaker.speak("这是一段离线朗读测试。"))
            assertTrue("已接受并在 worker 排队时必须显示停止朗读", speaker.isBusy())
            assertTrue("本测试不进入合成：不得请求音频焦点", focus.requests.isEmpty())

            speaker.stop()
            assertFalse("stop 必须立刻清忙碌标记，不等不可中断的 native 合成返回", speaker.isBusy())

            speaker.stop()
            assertFalse("重复停止必须保持空闲", speaker.isBusy())
        } finally {
            speaker.release()
            executor.shutdownNow()
        }
    }

    @Test
    fun `no model means no accept and no busy`() {
        val root = tempRoot() // 什么都没装
        val executor = PendingExecutor()
        val speaker = OfflineTtsSpeaker(
            root = root,
            audioFocus = RecordingAudioFocus(),
            worker = executor
        )
        try {
            assertFalse(speaker.isBusy())
            assertFalse("没有模型时必须回落到系统 TTS，不能置忙碌", speaker.speak("你好"))
            assertFalse(speaker.isBusy())
        } finally {
            speaker.release()
            executor.shutdownNow()
        }
    }
}
