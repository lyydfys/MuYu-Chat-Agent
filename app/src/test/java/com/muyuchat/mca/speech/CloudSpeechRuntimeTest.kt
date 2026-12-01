package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `CloudSpeechRuntime` 的纯判据：**只看开关 + Base URL + API Key + 字段合法性**。
 *
 * 这些用例刻意不构造任何 Android 对象、不发一次请求：判据一旦依赖设备/网络/UI 状态，
 * “设置页说可用、按键却回落”这类分裂就只能靠真机发现。
 *
 * SP-CLOUD-SEP / SP-CLOUD-GEN：判据输入只有云端语音**自己的**存储快照
 * [CloudSpeechStoredConfig]（生产来自 `mca_cloud_speech.xml`），与云端聊天/生图的配置完全无关；
 * 请求形状只由用户的接口风格选择决定，Base URL **不参与**判定（没有按域名判厂商的规则）。
 */
class CloudSpeechRuntimeTest {

    private val configured = CloudSpeechConfig(
        baseUrl = "https://api.example.com/v1",
        apiKey = "sk-test",
        asrEnabled = true,
        ttsEnabled = true
    )

    /** 一份“地址/密钥都在、两路都开”的独立存储快照。 */
    private val storedReady = CloudSpeechStoredConfig(
        baseUrl = "  https://api.example.com/v1/  ",
        apiKey = "sk-speech-only",
        asrEnabled = true,
        ttsEnabled = true
    )

    @Test
    fun `开关打开且地址密钥齐全时可用`() {
        assertTrue(CloudSpeechRuntime.canUseAsr(configured))
        assertTrue(CloudSpeechRuntime.canUseTts(configured))
    }

    @Test
    fun `开关关闭时即便配置齐全也不可用`() {
        val asrOff = configured.copy(asrEnabled = false)
        val ttsOff = configured.copy(ttsEnabled = false)

        assertFalse(CloudSpeechRuntime.canUseAsr(asrOff))
        assertEquals(CloudSpeechAvailability.DISABLED, CloudSpeechRuntime.asrAvailability(asrOff))
        // 两路互不牵连：关掉朗读不能顺带关掉输入。
        assertTrue(CloudSpeechRuntime.canUseTts(asrOff))

        assertFalse(CloudSpeechRuntime.canUseTts(ttsOff))
        assertEquals(CloudSpeechAvailability.DISABLED, CloudSpeechRuntime.ttsAvailability(ttsOff))
        assertTrue(CloudSpeechRuntime.canUseAsr(ttsOff))
    }

    @Test
    fun `缺 Base URL 时不可用且原因是缺地址`() {
        listOf(
            "",
            "   ",
            "api.example.com/v1",
            "//api.example.com",
            "ftp://api.example.com"
        ).forEach { base ->
            val config = configured.copy(baseUrl = base)
            assertFalse("baseUrl=\"$base\" 不该被判成可用", CloudSpeechRuntime.canUseAsr(config))
            assertEquals(
                "baseUrl=\"$base\" 的原因",
                CloudSpeechAvailability.MISSING_BASE_URL,
                CloudSpeechRuntime.asrAvailability(config)
            )
            assertFalse(CloudSpeechRuntime.canUseTts(config))
            assertEquals(
                CloudSpeechAvailability.MISSING_BASE_URL,
                CloudSpeechRuntime.ttsAvailability(config)
            )
        }
    }

    @Test
    fun `缺 API Key 时不可用且原因是缺密钥`() {
        listOf("", "   ").forEach { key ->
            val config = configured.copy(apiKey = key)
            assertFalse(CloudSpeechRuntime.canUseAsr(config))
            assertEquals(
                CloudSpeechAvailability.MISSING_API_KEY,
                CloudSpeechRuntime.asrAvailability(config)
            )
            assertFalse(CloudSpeechRuntime.canUseTts(config))
            assertEquals(
                CloudSpeechAvailability.MISSING_API_KEY,
                CloudSpeechRuntime.ttsAvailability(config)
            )
        }
    }

    @Test
    fun `开启但模型名为空或非法时不可用`() {
        val blankModel = configured.copy(asrModel = "  ")
        assertFalse(CloudSpeechRuntime.canUseAsr(blankModel))
        assertEquals(CloudSpeechAvailability.INVALID_MODEL, CloudSpeechRuntime.asrAvailability(blankModel))

        val tooLong = configured.copy(asrModel = "m".repeat(CloudSpeechPreference.MAX_FIELD_LENGTH + 1))
        assertFalse(CloudSpeechRuntime.canUseAsr(tooLong))
        assertEquals(CloudSpeechAvailability.INVALID_MODEL, CloudSpeechRuntime.asrAvailability(tooLong))

        val controlChar = configured.copy(asrModel = "whisper-1\n")
        assertFalse(CloudSpeechRuntime.canUseAsr(controlChar))
        assertEquals(CloudSpeechAvailability.INVALID_MODEL, CloudSpeechRuntime.asrAvailability(controlChar))
    }

    @Test
    fun `朗读音色非法时只有朗读不可用`() {
        val badVoice = configured.copy(ttsVoice = "")
        assertFalse(CloudSpeechRuntime.canUseTts(badVoice))
        assertEquals(CloudSpeechAvailability.INVALID_VOICE, CloudSpeechRuntime.ttsAvailability(badVoice))
        // 输入这条路不看音色，不能被朗读配置拖垮。
        assertTrue(CloudSpeechRuntime.canUseAsr(badVoice))
    }

    @Test
    fun `isConfigured 只看地址与密钥不看开关`() {
        val switchesOff = configured.copy(asrEnabled = false, ttsEnabled = false)
        assertTrue(
            "地址与密钥都在时，配置就算已完成（开关与否是另一条判据）",
            CloudSpeechRuntime.isConfigured(switchesOff)
        )
        assertFalse(CloudSpeechRuntime.isConfigured(configured.copy(apiKey = "")))
        assertFalse(CloudSpeechRuntime.isConfigured(configured.copy(baseUrl = "")))
    }

    @Test
    fun `测试按钮的判据不看开关但看地址密钥与字段`() {
        // 用户想先测试连通性再决定是否启用，因此 canTest* 与 canUse* 唯一差别是开关。
        val off = configured.copy(asrEnabled = false, ttsEnabled = false)
        assertTrue(CloudSpeechRuntime.canTestAsr(off))
        assertTrue(CloudSpeechRuntime.canTestTts(off))
        assertFalse(CloudSpeechRuntime.canTestAsr(off.copy(baseUrl = "")))
        assertFalse(CloudSpeechRuntime.canTestAsr(off.copy(apiKey = "")))
        assertFalse(CloudSpeechRuntime.canTestAsr(off.copy(asrModel = "  ")))
        assertFalse(CloudSpeechRuntime.canTestTts(off.copy(ttsVoice = "\u0000")))
    }

    @Test
    fun `请求地址按音频接口路径拼接且去掉末尾斜杠`() {
        assertEquals(
            "https://api.example.com/v1/audio/transcriptions",
            CloudSpeechRuntime.transcriptionUrl(configured)
        )
        assertEquals(
            "https://api.example.com/v1/audio/speech",
            CloudSpeechRuntime.speechUrl(configured)
        )
        // 末尾多余的 `/` 与首尾空白都要被吃掉，否则会拼出 `//audio/speech`。
        val trailing = configured.copy(baseUrl = "  https://api.example.com/v1///  ")
        assertEquals("https://api.example.com/v1/audio/speech", CloudSpeechRuntime.speechUrl(trailing))
        assertEquals(
            "https://api.example.com/v1/audio/transcriptions",
            CloudSpeechRuntime.transcriptionUrl(trailing)
        )
        // Base URL 只有主机时也能拼出合法地址：不替用户补 `/v1`，也不猜。
        val hostOnly = configured.copy(baseUrl = "http://192.168.1.9:8080")
        assertEquals("http://192.168.1.9:8080/audio/speech", CloudSpeechRuntime.speechUrl(hostOnly))
    }

    @Test
    fun `由云端语音自己的存储快照合成判据`() {
        val config = CloudSpeechRuntime.configOf(storedReady)

        assertEquals("  https://api.example.com/v1/  ", config.baseUrl)
        assertEquals("https://api.example.com/v1", config.normalizedBaseUrl)
        assertEquals("sk-speech-only", config.apiKey)
        assertTrue(CloudSpeechRuntime.canUseAsr(config))
        assertTrue(CloudSpeechRuntime.canUseTts(config))
    }

    @Test
    fun `存储未配置时按缺地址处理且默认关闭`() {
        val config = CloudSpeechRuntime.configOf(CloudSpeechStoredConfig())

        assertEquals("", config.baseUrl)
        assertEquals("", config.apiKey)
        assertFalse("默认必须关闭", config.asrEnabled)
        assertFalse("默认必须关闭", config.ttsEnabled)
        assertFalse(CloudSpeechRuntime.canUseAsr(config))
        assertFalse(CloudSpeechRuntime.canUseTts(config))
        // 开关关闭优先于“缺地址”：未配置的默认快照两路都是 DISABLED。
        assertEquals(CloudSpeechAvailability.DISABLED, CloudSpeechRuntime.asrAvailability(config))
        // 用户若把开关打开而地址/密钥仍空，原因才是缺地址。
        assertEquals(
            CloudSpeechAvailability.MISSING_BASE_URL,
            CloudSpeechRuntime.asrAvailability(config.copy(asrEnabled = true))
        )
        assertEquals(
            CloudSpeechAvailability.MISSING_API_KEY,
            CloudSpeechRuntime.asrAvailability(
                config.copy(baseUrl = "https://api.example.com/v1", asrEnabled = true)
            )
        )
    }

    @Test
    fun `configOf 只读语音 store 而不读聊天配置`() {
        // Fake source 就是 store 的接缝：判据拿不到聊天配置的任何字段/开关。
        val source = CloudSpeechConfigSource { storedReady }
        val config = CloudSpeechRuntime.configOf(source)
        assertEquals(storedReady.baseUrl, config.baseUrl)
        assertEquals(storedReady.apiKey, config.apiKey)
        assertTrue(CloudSpeechRuntime.canUseAsr(config))
    }

    // -------------------------------------------------------------------------------------------
    // 接口风格与音色归一化（SP-CLOUD-GEN）
    // -------------------------------------------------------------------------------------------

    @Test
    fun `对话接口风格走 chat completions 而不是音频路径`() {
        val stored = storedReady.copy(
            baseUrl = "https://speech.example.com/v1",
            ttsVoice = "voice-a",
            style = CloudSpeechStylePreference.CHAT
        )
        val config = CloudSpeechRuntime.configOf(stored)

        assertEquals(CloudSpeechStyle.CHAT, config.interfaceStyle)
        assertEquals(CloudSpeechStylePreference.CHAT, config.stylePreference)
        assertEquals(
            "https://speech.example.com/v1/chat/completions",
            CloudSpeechRuntime.transcriptionUrl(config)
        )
        assertEquals(
            "https://speech.example.com/v1/chat/completions",
            CloudSpeechRuntime.speechUrl(config)
        )
        // 风格本身不影响判据：地址/密钥/字段都在，朗读仍可用。
        assertTrue(CloudSpeechRuntime.canUseTts(config))
    }

    @Test
    fun `未选择风格的存量快照仍按音频接口且不按地址改道`() {
        listOf(
            "https://api.example.com/v1",
            "https://speech.corporate-gateway.internal:8443/api",
            "http://192.168.1.9:8080/v1",
            "https://example.com/audio-proxy/v1"
        ).forEach { base ->
            val config = CloudSpeechRuntime.configOf(storedReady.copy(baseUrl = base))
            assertEquals("baseUrl=\"$base\"", CloudSpeechStyle.AUDIO, config.interfaceStyle)
            assertEquals(
                "$base/audio/speech",
                CloudSpeechRuntime.speechUrl(config)
            )
            assertTrue(CloudSpeechRuntime.canUseAsr(config))
        }
    }

    @Test
    fun `自定义音色在两种风格下都原样保留`() {
        val audio = CloudSpeechRuntime.configOf(
            storedReady.copy(baseUrl = "https://api.example.com/v1", ttsVoice = "custom-voice-9")
        )
        assertEquals(CloudSpeechStyle.AUDIO, audio.interfaceStyle)
        assertEquals("custom-voice-9", audio.ttsVoice)
        assertEquals(
            "https://api.example.com/v1/audio/transcriptions",
            CloudSpeechRuntime.transcriptionUrl(audio)
        )
        assertEquals("https://api.example.com/v1/audio/speech", CloudSpeechRuntime.speechUrl(audio))

        // 同一份音色在对话接口风格下也不被改写：音色由渠道定义，没有按风格的清单。
        val chat = CloudSpeechRuntime.configOf(
            storedReady.copy(
                baseUrl = "https://api.example.com/v1",
                ttsVoice = "custom-voice-9",
                style = CloudSpeechStylePreference.CHAT
            )
        )
        assertEquals("custom-voice-9", chat.ttsVoice)
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            CloudSpeechRuntime.speechUrl(chat)
        )
    }
}
