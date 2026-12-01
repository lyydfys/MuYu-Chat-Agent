package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelStorage
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「设置里选的音色」→「朗读计划里的 sid」的端到端单测。
 *
 * ## 为什么要跨过 store 直接断言 plan
 *
 * 现有单测只证明了 store 能读写、preference 能归一化、`planFor(speakerId)` 能把一个 Int 塞进
 * plan 三件互不相连的事。真正用户可见的链路是：
 *
 * `SpeechVoiceStore::read`（生产由 `ChatSpeechHost` 注入）→ `OfflineTtsSpeaker.currentPlan()`
 * → `plan.speakerId` → `OfflineTts.generate(text, sid, speed)`。
 *
 * 中间任何一环断开（例如宿主忘了把 provider 传下去、或 plan 按整份配置相等判定而忽略音色），
 * 前面三层测试都会继续绿，而用户听到的还是默认声。验证设备 98a37aa7 不在 adb 上，不能靠试听
 * 补证据，所以这里在**交给 native 之前**断言最终 plan。
 *
 * ## 覆盖的三件事
 *
 * 1. store 写入 58（`zm_009`）→ 同一个 speaker 实例的下一次计划 `speakerId == 58`，且改选后
 *    不重建实例也生效；
 * 2. 读路径遇到坏值（`abc`）→ 计划落到 sid 3（`zf_001` 中文女声），**不是 0**（`af_maple`
 *    英文女声，旧实现的 bug）；
 * 3. 未安装 Kokoro → 计划为 null、`speak` 返回 false（交回系统 TTS），离线路径不会请求音频焦点，
 *    也不会用默认 sid 去合成。
 *
 * 纯 JVM：根目录用临时文件伪造官方布局（只建文件，不放权重），音频焦点用假实现。
 */
class SpeechVoiceOfflineTtsPlanTest {

    /** 内存版音色偏好缝；与 `SpeechVoiceStoreTest` 同一做法，不依赖 Android。 */
    private class FakeVoicePreferences : SpeechVoicePreferenceStore {
        val values = mutableMapOf<String, String?>()
        var writes = 0

        override fun read(key: String): String? = values[key]

        override fun write(key: String, value: String?) {
            values[key] = value
            writes += 1
        }
    }

    /**
     * 焦点假实现：只记录请求。
     *
     * 这里故意让 `request` 返回 `FAILED`：本测试不进入合成/播放；若某个实现把默认 sid 带着
     * 空计划走到出声前，焦点请求记录会暴露它。
     */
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

    private fun tempRoot(): File = Files.createTempDirectory("speech-voice-plan").toFile()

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

    /** 生产装配的同构：speaker 的音色 provider 就是 store 的读取入口。 */
    private fun speaker(
        root: File,
        store: SpeechVoiceStore,
        audioFocus: OfflineTtsAudioFocus = RecordingAudioFocus()
    ): OfflineTtsSpeaker = OfflineTtsSpeaker(
        root = root,
        audioFocus = audioFocus,
        speakerIdProvider = store::read
    )

    @Test
    fun theVoiceChosenInSettingsReachesTheNextSpeechPlan() {
        val root = tempRoot()
        fakeKokoroInstall(root)
        val preferences = FakeVoicePreferences()
        val store = SpeechVoiceStore(preferences)
        val focused = speaker(root, store)

        try {
            // 设置页点击 zm_009 chip 后落盘的就是 "58"（见 SettingsSpeechModelsCardUiTest）。
            store.write(58)
            val plan = focused.currentPlan()
            assertEquals("设置页写入的 sid 必须原样出现在朗读计划里", 58, plan?.speakerId)
            assertTrue("58 = zm_009 必须仍是中文音色", KokoroVoices.isChinese(58))
            assertTrue("完整目录必须让离线路径自认为可用", focused.hasUsableModel())

            // 同一个 speaker 实例、不重建 native：改选后下一次读取即生效（"下一次朗读生效"的契约）。
            store.write(10)
            assertEquals("音色切换不能要求重建 speaker", 10, focused.currentPlan()?.speakerId)
        } finally {
            focused.release()
        }
    }

    @Test
    fun aCorruptStoredVoiceFallsBackToSidThreeAndNeverToTheEnglishVoiceZero() {
        val root = tempRoot()
        fakeKokoroInstall(root)
        val preferences = FakeVoicePreferences()
        // 手改偏好/旧版本留下的坏值：读路径必须归一化，且不能落到 0。
        preferences.values[SpeechVoicePreference.KEY] = "abc"
        val store = SpeechVoiceStore(preferences)
        val focused = speaker(root, store)

        try {
            val plan = focused.currentPlan()
            assertEquals(
                "坏值必须回落默认中文女声 zf_001（sid 3）",
                KokoroVoices.DEFAULT_SPEAKER_ID,
                plan?.speakerId
            )
            assertNotEquals("坏值绝不能落到 sid 0（af_maple 英文女声）", 0, plan?.speakerId)
            assertTrue(KokoroVoices.isChinese(plan!!.speakerId))
        } finally {
            focused.release()
        }

        // 坏值还要就地修成规范值，否则每次启动都重复解析同一份坏数据。
        assertEquals("3", preferences.values[SpeechVoicePreference.KEY])
        assertEquals("只写一次修复", 1, preferences.writes)
    }

    @Test
    fun withoutKokoroThereIsNoPlanAndNoOfflineSynthesisWithTheDefaultSid() {
        val root = tempRoot() // 什么都没装
        val preferences = FakeVoicePreferences()
        // 即便用户选过音色，没有模型也不该产生计划。
        preferences.values[SpeechVoicePreference.KEY] = "58"
        val store = SpeechVoiceStore(preferences)
        val audioFocus = RecordingAudioFocus()
        val focused = speaker(root, store, audioFocus)

        try {
            assertNull("未安装 Kokoro 时必须回落系统 TTS", focused.currentPlan())
            assertFalse(focused.hasUsableModel())
            assertFalse(
                "没有模型时 speak 必须交回系统 TTS，不能进入离线合成（更不能拿默认 sid 硬合成）",
                focused.speak("你好")
            )
            assertTrue("离线路径不允许请求音频焦点：那是真正要出声的一步", audioFocus.requests.isEmpty())
        } finally {
            focused.release()
        }

        // 缺键时默认音色是 3，但依然没有计划：默认 sid 也不能凭空启动离线合成。
        val freshStore = SpeechVoiceStore(FakeVoicePreferences())
        val freshSpeaker = speaker(root, freshStore)
        try {
            assertEquals(KokoroVoices.DEFAULT_SPEAKER_ID, freshStore.read())
            assertNull(freshSpeaker.currentPlan())
            assertFalse(freshSpeaker.speak("你好"))
        } finally {
            freshSpeaker.release()
        }
    }
}
