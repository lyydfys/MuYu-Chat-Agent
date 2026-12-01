package com.muyuchat.mca.speech

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 接口风格（SP-CLOUD-GEN）的判定、升级兼容与“通用化”约束（纯函数，不发请求、不看设备）。
 *
 * 四件事在这里钉住：
 * 1. 两种风格各自对应哪一条请求路径（`/audio/transcriptions`、`/audio/speech` 与 `/chat/completions`）；
 * 2. 旧版本落盘取值（`auto`/`openai`/`mimo`）升级后**不报错、不清零**，语义保持；
 * 3. 风格只由用户选择决定，Base URL 不再参与判定（没有按域名判厂商的规则）；
 * 4. 界面与实现里不出现厂商名，音色只是可编辑的建议 / 渠道清单。
 */
class CloudSpeechStyleTest {

    // -------------------------------------------------------------------------------------------
    // 风格 ↔ 请求路径
    // -------------------------------------------------------------------------------------------

    @Test
    fun `两种接口风格各自对应固定的请求路径`() {
        val audio = CloudSpeechConfig(
            baseUrl = "https://speech.example.com/v1",
            apiKey = "sk-test",
            stylePreference = CloudSpeechStylePreference.AUDIO,
            interfaceStyle = CloudSpeechStyle.AUDIO
        )
        assertEquals(
            "https://speech.example.com/v1/audio/transcriptions",
            CloudSpeechRuntime.transcriptionUrl(audio)
        )
        assertEquals(
            "https://speech.example.com/v1/audio/speech",
            CloudSpeechRuntime.speechUrl(audio)
        )

        val chat = audio.copy(
            stylePreference = CloudSpeechStylePreference.CHAT,
            interfaceStyle = CloudSpeechStyle.CHAT
        )
        assertEquals(
            "https://speech.example.com/v1/chat/completions",
            CloudSpeechRuntime.transcriptionUrl(chat)
        )
        assertEquals(
            "https://speech.example.com/v1/chat/completions",
            CloudSpeechRuntime.speechUrl(chat)
        )
    }

    @Test
    fun `判据解析出的风格决定使用哪个客户端实现`() {
        // 客户端选择集中在一处（cloudSpeechClientFor）：朗读侧与语音输入侧都按这个结果构造，
        // 不会出现“界面是音频接口、请求却打到对话接口”的分裂。
        val audio = CloudSpeechRuntime.configOf(
            CloudSpeechStoredConfig(
                baseUrl = "https://speech.example.com/v1",
                apiKey = "sk-test"
            )
        )
        assertEquals(CloudSpeechStyle.AUDIO, audio.interfaceStyle)
        assertTrue(cloudSpeechClientFor(audio) is OkHttpCloudSpeechClient)

        val chat = CloudSpeechRuntime.configOf(
            CloudSpeechStoredConfig(
                baseUrl = "https://speech.example.com/v1",
                apiKey = "sk-test",
                style = CloudSpeechStylePreference.CHAT
            )
        )
        assertEquals(CloudSpeechStyle.CHAT, chat.interfaceStyle)
        assertTrue(cloudSpeechClientFor(chat) is ChatAudioCloudSpeechClient)
    }

    @Test
    fun `枚举只有两种风格且落盘值是中性短名`() {
        assertEquals(
            listOf("audio", "chat"),
            CloudSpeechStyle.entries.map { it.wireName }
        )
        assertEquals(listOf("audio", "chat"), CloudSpeechStylePreference.entries.map { it.wireName })
    }

    // -------------------------------------------------------------------------------------------
    // 默认与升级兼容
    // -------------------------------------------------------------------------------------------

    @Test
    fun `默认风格是音频接口`() {
        assertEquals(CloudSpeechStylePreference.AUDIO, CloudSpeechStylePreference.default)
        assertEquals(
            CloudSpeechStyle.AUDIO,
            CloudSpeechStylePreference.default.style
        )
        // 全新安装（缺键）落回默认：既有实现只认音频接口那两条路径，行为逐字不变。
        val fresh = CloudSpeechRuntime.configOf(CloudSpeechStoredConfig())
        assertEquals(CloudSpeechStyle.AUDIO, fresh.interfaceStyle)
        assertEquals(CloudSpeechStylePreference.AUDIO, fresh.stylePreference)
    }

    @Test
    fun `旧版 mimo 偏好升级为对话接口且不崩溃`() {
        // 上一轮落盘过 mimo 的用户：升级后必须仍是“对话接口”，不能报错、不能清零、不能改道。
        listOf("mimo", "MIMO", "  mimo  ", "mimo_chat", "MIMO_CHAT", "mimo-chat", "chat_completions")
            .forEach { raw ->
                assertEquals(
                    "raw=$raw",
                    CloudSpeechStylePreference.CHAT,
                    CloudSpeechStylePreference.fromWire(raw)
                )
            }
        val upgraded = CloudSpeechRuntime.configOf(
            CloudSpeechStoredConfig(
                baseUrl = "https://speech.example.com/v1",
                apiKey = "sk-test",
                ttsVoice = "voice-a",
                style = CloudSpeechStylePreference.fromWire("mimo")
            )
        )
        assertEquals(CloudSpeechStyle.CHAT, upgraded.interfaceStyle)
        assertEquals(CloudSpeechStylePreference.CHAT, upgraded.stylePreference)
        // 音色不清零：它不是按风格白名单改写，用户存下的值原样保留。
        assertEquals("voice-a", upgraded.ttsVoice)
        assertEquals(
            "https://speech.example.com/v1/chat/completions",
            CloudSpeechRuntime.speechUrl(upgraded)
        )
    }

    @Test
    fun `旧版 auto 与 openai 偏好升级为音频接口`() {
        listOf("auto", "AUTO", "  auto  ", "openai", "openai_audio", "openai-audio").forEach { raw ->
            assertEquals(
                "raw=$raw",
                CloudSpeechStylePreference.AUDIO,
                CloudSpeechStylePreference.fromWire(raw)
            )
        }
    }

    @Test
    fun `坏偏好回落默认而不抛异常`() {
        listOf(null, "", "   ", "whisper", "mimo_chat_v2", "chat_v2", "0", "true").forEach { raw ->
            assertEquals(
                "raw=$raw 应回落默认（音频接口）",
                CloudSpeechStylePreference.AUDIO,
                CloudSpeechStylePreference.fromWire(raw)
            )
        }
    }

    @Test
    fun `落盘编码只写规范值`() {
        assertEquals("audio", CloudSpeechStylePreference.toWire(CloudSpeechStylePreference.AUDIO))
        assertEquals("chat", CloudSpeechStylePreference.toWire(CloudSpeechStylePreference.CHAT))
    }

    // -------------------------------------------------------------------------------------------
    // 不按地址判定
    // -------------------------------------------------------------------------------------------

    @Test
    fun `风格只由用户选择决定与地址无关`() {
        // 没有“按主机名判厂商”的规则：同一份存量偏好下，任何地址都得到同一个风格；
        // 只有用户显式选择 CHAT 时才会走对话接口。
        listOf(
            "https://speech.example.com/v1",
            "https://api.example.com/v1",
            "http://192.168.1.9:8080/v1",
            "https://speech.corporate-gateway.internal:8443/api",
            "https://example.com/audio-proxy/v1"
        ).forEach { base ->
            val audio = CloudSpeechRuntime.configOf(
                CloudSpeechStoredConfig(baseUrl = base, apiKey = "sk-test")
            )
            assertEquals("baseUrl=$base", CloudSpeechStyle.AUDIO, audio.interfaceStyle)
            assertEquals(
                "baseUrl=$base",
                "$base/audio/transcriptions",
                CloudSpeechRuntime.transcriptionUrl(audio)
            )
        }
    }

    // -------------------------------------------------------------------------------------------
    // 音色：建议清单 + 字段级归一化
    // -------------------------------------------------------------------------------------------

    @Test
    fun `默认音色建议是一份可编辑清单而不是合法性白名单`() {
        assertEquals(
            listOf("alloy", "echo", "fable", "nova", "onyx", "shimmer"),
            CloudSpeechStyles.DEFAULT_VOICES
        )
        // 设置页投影的清单与这里同源，不能各存一份。
        assertEquals(CloudSpeechStyles.DEFAULT_VOICES, CloudSpeechSettingsProjection.VOICES)
    }

    @Test
    fun `换风格不改写音色而非法音色仍回落默认`() {
        // 渠道音色由渠道定义：换风格后旧音色仍是用户的取值，不能带着“必然 400”的假设把它清零。
        val chat = CloudSpeechRuntime.configOf(
            CloudSpeechStoredConfig(
                baseUrl = "https://speech.example.com/v1",
                apiKey = "sk-test",
                ttsVoice = "voice-a",
                style = CloudSpeechStylePreference.CHAT
            )
        )
        assertEquals("voice-a", chat.ttsVoice)

        val custom = CloudSpeechRuntime.configOf(
            CloudSpeechStoredConfig(
                baseUrl = "https://speech.example.com/v1",
                apiKey = "sk-test",
                ttsVoice = "custom-voice-9",
                style = CloudSpeechStylePreference.CHAT
            )
        )
        assertEquals("custom-voice-9", custom.ttsVoice)

        // 字段本身非法（控制字符）仍回落默认建议值：这是字段合法性，不是风格白名单。
        val illegal = CloudSpeechRuntime.configOf(
            CloudSpeechStoredConfig(
                baseUrl = "https://speech.example.com/v1",
                apiKey = "sk-test",
                ttsVoice = "voice\u0000name"
            )
        )
        assertEquals(CloudSpeechPreference.DEFAULT_TTS_VOICE, illegal.ttsVoice)
    }

    // -------------------------------------------------------------------------------------------
    // 通用化：界面与实现里不再出现厂商名
    // -------------------------------------------------------------------------------------------

    @Test
    fun `设置页与云端语音界面层不出现任何厂商名`() {
        // 只扫“会决定用户可见文案”的文件与资源：判据与编码层允许在升级兼容说明里出现历史取值。
        val sources = listOf(
            "app/src/main/java/com/muyuchat/mca/speech/CloudSpeechSettingsProjection.kt",
            "app/src/main/java/com/muyuchat/mca/composition/McaCloudSpeechSettingsWiring.kt",
            "feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsCloudSpeechScreen.kt",
            "app/src/main/res/values/strings_app_speech_models.xml",
            "app/src/main/res/values-en/strings_app_speech_models.xml"
        )
        sources.forEach { path ->
            val text = sourceFile(path).lowercase()
            listOf("mimo", "xiaomimimo", "openai").forEach { vendor ->
                assertFalse(
                    "$path 的界面文案不得出现 $vendor",
                    text.contains(vendor)
                )
            }
        }
    }

    /** Reads a repository file relative to the project root (same helper style as the store test). */
    private fun sourceFile(relativePath: String): String {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            val candidate = File(directory, relativePath)
            if (candidate.isFile) return candidate.readText()
            directory = directory.parentFile
        }
        error("Unable to locate $relativePath from ${System.getProperty("user.dir")}")
    }
}
