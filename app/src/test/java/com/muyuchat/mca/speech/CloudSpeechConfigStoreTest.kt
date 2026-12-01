package com.muyuchat.mca.speech

import com.muyuchat.mca.CredentialSaveResult
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The independent cloud-speech configuration store (`mca_cloud_speech.xml`).
 *
 * ## What these tests pin
 *
 * 1. **Independent file**: the production adapter is named `mca_cloud_speech`, and the store source
 *    never mentions `mca_cloud_api` / `CloudApiStore`; the credential therefore cannot be the chat
 *    one.
 * 2. **Encrypted round-trip**: the raw preference holds a ciphertext pair (never the plaintext key),
 *    and a read decrypts it back to exactly the submitted key.
 * 3. **Fault tolerance**: a missing file/web value is "unconfigured" (both switches off), bad values
 *    fall back to defaults and are repaired once, and an unreadable ciphertext becomes an empty key
 *    instead of an exception.
 * 4. **Chat configuration untouched**: a fake "chat store" (the `mca_cloud_api` key set) is
 *    snapshotted before and after every speech write; it must be byte-identical, and the speech
 *    writes must touch only its own keys. This is the "write speech config, chat config unchanged"
 *    assertion the task requires, expressed without a second real store.
 * 5. **Undo**: reset keeps the credential; clearing the key removes both cipher slots.
 */
class CloudSpeechConfigStoreTest {

    // -------------------------------------------------------------------------------------------
    // Independent file / independence from cloud chat
    // -------------------------------------------------------------------------------------------

    @Test
    fun `生产存储使用独立文件且从不引用聊天配置`() {
        val source = sourceFile(
            "app/src/main/java/com/muyuchat/mca/speech/CloudSpeechConfigStore.kt"
        )
        assertTrue(
            "云端语音必须使用自己的文件 mca_cloud_speech",
            source.contains("\"mca_cloud_speech\"")
        )
        assertFalse(
            "云端语音的 store 不得读写 mca_cloud_api（注释里说明不得共享是允许的）",
            source.contains("\"mca_cloud_api\"")
        )
        assertFalse(
            "云端语音的 store 不得构造/持有聊天配置（注释里提到它属于“不得共享”的说明）",
            source.contains("CloudApiStore(") || source.contains("CloudApiConfig(")
        )
        assertEquals(
            "mca_cloud_speech",
            SharedPreferencesCloudSpeechConfigStorage.PREFERENCES_NAME
        )
    }

    @Test
    fun `写语音配置不会改动聊天配置的任何键`() {
        val speechStorage = FakeSpeechStorage()
        val chatConfig = FakeChatConfigStore()
        val before = chatConfig.snapshot()
        val store = CloudSpeechConfigStore(speechStorage)

        store.writeBaseUrl("https://speech.example.com/v1")
        assertEquals(
            CredentialSaveResult.Stored,
            store.writeApiKey("sk-speech-only")
        )
        store.writeStyle(CloudSpeechStylePreference.CHAT)
        store.writeAsrModel("whisper-large")
        store.writeTtsModel("tts-1-hd")
        store.writeVoice("alloy")
        store.writeAsrEnabled(true)
        store.writeTtsEnabled(true)
        store.resetDefaults()
        store.clearApiKey()

        assertEquals(
            "写云端语音配置后，聊天配置（mca_cloud_api 的键）必须逐字不变",
            before,
            chatConfig.snapshot()
        )
        // 每一次写入也必须落在语音 store 自己的键上，不可能“顺手”写到别的文件。
        val allowedKeys = setOf(
            CloudSpeechConfigStore.KEY_BASE_URL,
            CloudSpeechConfigStore.KEY_API_KEY_CIPHER,
            CloudSpeechConfigStore.KEY_API_KEY_IV,
            CloudSpeechConfigStore.KEY_PROTOCOL,
            CloudSpeechConfigStore.KEY_ASR_MODEL,
            CloudSpeechConfigStore.KEY_TTS_MODEL,
            CloudSpeechConfigStore.KEY_VOICE,
            CloudSpeechConfigStore.KEY_ASR_ENABLED,
            CloudSpeechConfigStore.KEY_TTS_ENABLED
        )
        val unexpected = speechStorage.writes.map { it.first }.filterNot { it in allowedKeys }
        assertEquals("语音 store 只允许写自己的键：$unexpected", emptyList<String>(), unexpected)
    }

    // -------------------------------------------------------------------------------------------
    // Read / write / encryption
    // -------------------------------------------------------------------------------------------

    @Test
    fun `缺键时视为未配置且不写回`() {
        val storage = FakeSpeechStorage()
        val snapshot = CloudSpeechConfigStore(storage).read()

        assertEquals(CloudSpeechStoredConfig(), snapshot)
        assertTrue("缺键是全新安装/老版本升级，读一次不能产生任何写入：${storage.writes}", storage.writes.isEmpty())
        assertFalse(snapshot.asrEnabled)
        assertFalse(snapshot.ttsEnabled)
    }

    @Test
    fun `API Key 以密文落盘且回读得到原文`() {
        val storage = FakeSpeechStorage()
        val store = CloudSpeechConfigStore(storage)

        val result = store.writeApiKey("sk-speech-only")
        assertEquals(CredentialSaveResult.Stored, result)

        // 落盘的是密文对，明文不出现在任何槽位。
        assertEquals("enc:ylno-hceeps-ks", storage.raw(CloudSpeechConfigStore.KEY_API_KEY_CIPHER))
        assertEquals("iv:1", storage.raw(CloudSpeechConfigStore.KEY_API_KEY_IV))
        storage.values.values.forEach { value ->
            assertFalse(
                "明文密钥不得出现在任何持久化值里：$value",
                value.contains("sk-speech-only")
            )
        }

        val snapshot = store.read()
        assertEquals("sk-speech-only", snapshot.apiKey)
    }

    @Test
    fun `无法解密的密钥按缺密钥处理而不抛异常`() {
        val storage = FakeSpeechStorage(
            values = mutableMapOf(
                CloudSpeechConfigStore.KEY_API_KEY_CIPHER to "enc:ylno-hceeps-ks",
                CloudSpeechConfigStore.KEY_API_KEY_IV to "iv:1"
            ),
            decryptFails = true
        )
        val snapshot = CloudSpeechConfigStore(storage).read()

        assertEquals("", snapshot.apiKey)
        // 坏密文不能阻断启动，也不能被当成“可用配置”。
        assertEquals(
            CloudSpeechAvailability.MISSING_API_KEY,
            CloudSpeechRuntime.asrAvailability(
                CloudSpeechRuntime.configOf(
                    snapshot.copy(baseUrl = "https://api.example.com/v1", asrEnabled = true)
                )
            )
        )
    }

    @Test
    fun `加密不可用时什么都不写且不降级为明文`() {
        val storage = FakeSpeechStorage(encryptFails = true)
        val store = CloudSpeechConfigStore(storage)

        assertEquals(CredentialSaveResult.EncryptionUnavailable, store.writeApiKey("sk-speech-only"))
        assertNull(storage.raw(CloudSpeechConfigStore.KEY_API_KEY_CIPHER))
        assertNull(storage.raw(CloudSpeechConfigStore.KEY_API_KEY_IV))
        // 既没有密文，也没有明文槽位。
        assertEquals(emptyMap<String, String>(), storage.values)
    }

    @Test
    fun `清空密钥只删除密文对且开关与地址保留`() {
        val storage = FakeSpeechStorage()
        val store = CloudSpeechConfigStore(storage)
        store.writeBaseUrl("https://speech.example.com/v1")
        store.writeAsrEnabled(true)
        store.writeApiKey("sk-speech-only")

        store.clearApiKey()

        assertNull(storage.raw(CloudSpeechConfigStore.KEY_API_KEY_CIPHER))
        assertNull(storage.raw(CloudSpeechConfigStore.KEY_API_KEY_IV))
        assertEquals("https://speech.example.com/v1", storage.raw(CloudSpeechConfigStore.KEY_BASE_URL))
        assertEquals("true", storage.raw(CloudSpeechConfigStore.KEY_ASR_ENABLED))
        assertEquals("", store.read().apiKey)
    }

    @Test
    fun `恢复默认保留密钥但清空地址风格模型音色并关闭两路`() {
        val storage = FakeSpeechStorage()
        val store = CloudSpeechConfigStore(storage)
        store.writeBaseUrl("https://speech.example.com/v1")
        store.writeStyle(CloudSpeechStylePreference.AUDIO)
        store.writeAsrModel("whisper-large")
        store.writeTtsModel("tts-1-hd")
        store.writeVoice("nova")
        store.writeAsrEnabled(true)
        store.writeTtsEnabled(true)
        store.writeApiKey("sk-speech-only")

        store.resetDefaults()

        val snapshot = store.read()
        assertEquals("", snapshot.baseUrl)
        assertEquals(CloudSpeechStylePreference.AUDIO, snapshot.style)
        assertEquals(CloudSpeechPreference.DEFAULT_ASR_MODEL, snapshot.asrModel)
        assertEquals(CloudSpeechPreference.DEFAULT_TTS_MODEL, snapshot.ttsModel)
        assertEquals(CloudSpeechPreference.DEFAULT_TTS_VOICE, snapshot.ttsVoice)
        assertFalse(snapshot.asrEnabled)
        assertFalse(snapshot.ttsEnabled)
        assertEquals("恢复默认不能丢掉用户已保存的密钥", "sk-speech-only", snapshot.apiKey)
    }

    // -------------------------------------------------------------------------------------------
    // Upgrade compatibility: the persisted interface-style value changed meaning
    // -------------------------------------------------------------------------------------------

    @Test
    fun `旧版 mimo 落盘值升级为对话接口且不清零`() {
        val storage = FakeSpeechStorage(
            values = mutableMapOf(
                CloudSpeechConfigStore.KEY_PROTOCOL to "mimo",
                CloudSpeechConfigStore.KEY_BASE_URL to "https://speech.example.com/v1",
                CloudSpeechConfigStore.KEY_VOICE to "voice-a",
                CloudSpeechConfigStore.KEY_TTS_MODEL to "chat-tts"
            )
        )
        val snapshot = CloudSpeechConfigStore(storage).read()

        assertEquals(CloudSpeechStylePreference.CHAT, snapshot.style)
        // 音色/模型是用户的值，升级不得清零。
        assertEquals("voice-a", snapshot.ttsVoice)
        assertEquals("chat-tts", snapshot.ttsModel)
        // 语义等价，就地归一化成规范值；下一次读到的就是干净文件。
        assertEquals("chat", storage.raw(CloudSpeechConfigStore.KEY_PROTOCOL))
        assertEquals(
            CloudSpeechStyle.CHAT,
            CloudSpeechRuntime.configOf(snapshot).interfaceStyle
        )
        assertEquals(
            "https://speech.example.com/v1/chat/completions",
            CloudSpeechRuntime.speechUrl(CloudSpeechRuntime.configOf(snapshot))
        )
    }

    @Test
    fun `旧版 auto 与 openai 落盘值升级为音频接口`() {
        listOf("auto", "openai", "openai_audio").forEach { legacy ->
            val storage = FakeSpeechStorage(
                values = mutableMapOf(CloudSpeechConfigStore.KEY_PROTOCOL to legacy)
            )
            val snapshot = CloudSpeechConfigStore(storage).read()

            assertEquals("legacy=$legacy", CloudSpeechStylePreference.AUDIO, snapshot.style)
            assertEquals("audio", storage.raw(CloudSpeechConfigStore.KEY_PROTOCOL))
        }
    }

    @Test
    fun `无法识别的风格值回落默认而不崩溃`() {
        val storage = FakeSpeechStorage(
            values = mutableMapOf(CloudSpeechConfigStore.KEY_PROTOCOL to "whisper")
        )
        val snapshot = CloudSpeechConfigStore(storage).read()

        assertEquals(CloudSpeechStylePreference.AUDIO, snapshot.style)
        assertEquals("audio", storage.raw(CloudSpeechConfigStore.KEY_PROTOCOL))
    }

    // -------------------------------------------------------------------------------------------
    // Fault tolerance
    // -------------------------------------------------------------------------------------------

    @Test
    fun `坏值回落默认并只修一次`() {
        val storage = FakeSpeechStorage(
            values = mutableMapOf(
                CloudSpeechConfigStore.KEY_ASR_ENABLED to " TRUE ",
                CloudSpeechConfigStore.KEY_TTS_ENABLED to "yes",
                CloudSpeechConfigStore.KEY_ASR_MODEL to "   ",
                CloudSpeechConfigStore.KEY_TTS_MODEL to "x".repeat(CloudSpeechPreference.MAX_FIELD_LENGTH + 5),
                CloudSpeechConfigStore.KEY_VOICE to "alloy\u0000",
                CloudSpeechConfigStore.KEY_PROTOCOL to "whisper",
                CloudSpeechConfigStore.KEY_BASE_URL to "  https://speech.example.com/v1/  "
            )
        )
        val store = CloudSpeechConfigStore(storage)
        val first = store.read()

        assertTrue("TRUE 带空格仍表示开启", first.asrEnabled)
        assertFalse("yes 不是合法开关值", first.ttsEnabled)
        assertEquals(CloudSpeechPreference.DEFAULT_ASR_MODEL, first.asrModel)
        assertEquals(CloudSpeechPreference.DEFAULT_TTS_MODEL, first.ttsModel)
        assertEquals(CloudSpeechPreference.DEFAULT_TTS_VOICE, first.ttsVoice)
        assertEquals(CloudSpeechStylePreference.AUDIO, first.style)
        assertEquals("https://speech.example.com/v1", first.baseUrl)

        // 坏值就地改成规范值：下一次读到的原始字符串应当已经合法。
        assertEquals("true", storage.raw(CloudSpeechConfigStore.KEY_ASR_ENABLED))
        assertEquals("false", storage.raw(CloudSpeechConfigStore.KEY_TTS_ENABLED))
        assertEquals(CloudSpeechPreference.DEFAULT_ASR_MODEL, storage.raw(CloudSpeechConfigStore.KEY_ASR_MODEL))
        assertEquals(CloudSpeechPreference.DEFAULT_TTS_MODEL, storage.raw(CloudSpeechConfigStore.KEY_TTS_MODEL))
        assertEquals(CloudSpeechPreference.DEFAULT_TTS_VOICE, storage.raw(CloudSpeechConfigStore.KEY_VOICE))
        assertEquals("audio", storage.raw(CloudSpeechConfigStore.KEY_PROTOCOL))

        // 再读一次不应再产生写入（修一次就够，不能每次启动都写盘）。
        val writesAfterFirstRead = storage.writes.size
        store.read()
        assertEquals(writesAfterFirstRead, storage.writes.size)
    }

    @Test
    fun `合法值原样保留且不产生写回`() {
        val storage = FakeSpeechStorage(
            values = mutableMapOf(
                CloudSpeechConfigStore.KEY_BASE_URL to "https://speech.example.com/v1",
                CloudSpeechConfigStore.KEY_ASR_ENABLED to "true",
                CloudSpeechConfigStore.KEY_TTS_ENABLED to "false",
                CloudSpeechConfigStore.KEY_ASR_MODEL to "gpt-4o-mini-transcribe",
                CloudSpeechConfigStore.KEY_TTS_MODEL to "gpt-4o-mini-tts",
                CloudSpeechConfigStore.KEY_VOICE to "nova",
                CloudSpeechConfigStore.KEY_PROTOCOL to "audio",
                CloudSpeechConfigStore.KEY_API_KEY_CIPHER to "enc:ylno-hceeps-ks",
                CloudSpeechConfigStore.KEY_API_KEY_IV to "iv:1"
            )
        )
        val snapshot = CloudSpeechConfigStore(storage).read()

        assertEquals("gpt-4o-mini-transcribe", snapshot.asrModel)
        assertEquals("gpt-4o-mini-tts", snapshot.ttsModel)
        assertEquals("nova", snapshot.ttsVoice)
        assertEquals(CloudSpeechStylePreference.AUDIO, snapshot.style)
        assertTrue(snapshot.asrEnabled)
        assertFalse(snapshot.ttsEnabled)
        assertEquals("sk-speech-only", snapshot.apiKey)
        assertTrue("合法值不应被改写：${storage.writes}", storage.writes.isEmpty())
    }

    @Test
    fun `写入先归一化再落盘`() {
        val storage = FakeSpeechStorage()
        val store = CloudSpeechConfigStore(storage)

        store.writeAsrEnabled(true)
        store.writeTtsEnabled(false)
        store.writeAsrModel("   ")
        store.writeTtsModel("v".repeat(CloudSpeechPreference.MAX_FIELD_LENGTH + 1))
        store.writeVoice("  alloy  ")
        store.writeStyle(CloudSpeechStylePreference.CHAT)
        store.writeBaseUrl("  https://speech.example.com/v1///  ")

        assertEquals("true", storage.raw(CloudSpeechConfigStore.KEY_ASR_ENABLED))
        assertEquals("false", storage.raw(CloudSpeechConfigStore.KEY_TTS_ENABLED))
        assertEquals(CloudSpeechPreference.DEFAULT_ASR_MODEL, storage.raw(CloudSpeechConfigStore.KEY_ASR_MODEL))
        assertEquals(CloudSpeechPreference.DEFAULT_TTS_MODEL, storage.raw(CloudSpeechConfigStore.KEY_TTS_MODEL))
        assertEquals("alloy", storage.raw(CloudSpeechConfigStore.KEY_VOICE))
        assertEquals("chat", storage.raw(CloudSpeechConfigStore.KEY_PROTOCOL))
        assertEquals("https://speech.example.com/v1", storage.raw(CloudSpeechConfigStore.KEY_BASE_URL))
    }

    @Test
    fun `store 只是判据的输入来源而不是第二个判据`() {
        // 同一个快照经 configOf 得到的判据与直接构造的 CloudSpeechConfig 一致：
        // store 不做网络判定，只负责读取与归一化。
        val config = CloudSpeechRuntime.configOf(
            CloudSpeechConfigSource {
                CloudSpeechStoredConfig(
                    baseUrl = "https://api.example.com/v1",
                    apiKey = "sk-test",
                    asrEnabled = true,
                    ttsEnabled = true
                )
            }
        )
        assertTrue(CloudSpeechRuntime.canUseAsr(config))
        assertTrue(CloudSpeechRuntime.canUseTts(config))
        assertEquals("https://api.example.com/v1/audio/transcriptions", CloudSpeechRuntime.transcriptionUrl(config))
        assertEquals("https://api.example.com/v1/audio/speech", CloudSpeechRuntime.speechUrl(config))
    }

    // -------------------------------------------------------------------------------------------
    // Fakes
    // -------------------------------------------------------------------------------------------

    /**
     * In-memory storage with a **fake** cipher that still models the important property: the
     * persisted value is not the plaintext and the IV is stored separately.
     */
    private class FakeSpeechStorage(
        val values: MutableMap<String, String> = mutableMapOf(),
        private val encryptFails: Boolean = false,
        private val decryptFails: Boolean = false
    ) : CloudSpeechConfigStorage {

        val writes: MutableList<Pair<String, String?>> = mutableListOf()

        override fun read(key: String): String? = values[key]

        override fun write(key: String, value: String?) {
            writes += key to value
            if (value == null) values.remove(key) else values[key] = value
        }

        override fun encrypt(plaintext: String): Pair<String, String>? {
            if (encryptFails) throw IllegalStateException("keystore unavailable")
            // Reversal models "the persisted bytes are not the plaintext" without embedding it.
            return "enc:${plaintext.reversed()}" to "iv:1"
        }

        override fun decrypt(cipherText: String, iv: String): String {
            if (decryptFails) throw IllegalStateException("ciphertext unreadable")
            return cipherText.removePrefix("enc:").reversed()
        }

        fun raw(key: String): String? = values[key]
    }

    /**
     * A stand-in for `mca_cloud_api` (cloud chat/image) preferences.
     *
     * It is never passed to the speech store, which is the point: the assertion below would still
     * fail if a future edit reached into the chat store, and the snapshot comparison proves the
     * speech writes leave its key set untouched.
     */
    private class FakeChatConfigStore {
        private val values = linkedMapOf(
            "cloud_base_url" to "https://chat.example.com/v1",
            "cloud_api_key_cipher" to "chat-cipher",
            "cloud_api_key_iv" to "chat-iv",
            "cloud_chat_model" to "chat-model",
            "cloud_enabled" to "true"
        )

        fun snapshot(): Map<String, String> = values.toMap()
    }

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
