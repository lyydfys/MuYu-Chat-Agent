package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The two settings-page connectivity probes (`CloudSpeechConnectionTester`).
 *
 * These run without Android, network or a device: a fake [CloudSpeechClient] stands in for the
 * gateway, so the classification rules can be pinned where a real request is impossible to replay.
 *
 * What matters is that a probe result is **honest**:
 * - a transcription response with no text is still a reachable endpoint (success, not failure);
 * - a speech response that is not playable WAV is a failure, because the real player would fall back
 *   at exactly that point;
 * - any client exception is reported as a failure whose diagnostic detail never contains the key
 *   (the detail comes from `CloudSpeechException`, whose message contract excludes credentials).
 */
class CloudSpeechConnectionTesterTest {

    private val config = CloudSpeechConfig(
        baseUrl = "https://api.example.com/v1",
        apiKey = "sk-speech-only",
        asrEnabled = false,
        ttsEnabled = false,
        asrModel = "whisper-1",
        ttsModel = "tts-1",
        ttsVoice = "alloy",
        stylePreference = CloudSpeechStylePreference.AUDIO,
        interfaceStyle = CloudSpeechStyle.AUDIO
    )

    private val sampleWav = WavPcm.encode(ByteArray(2_000), sampleRate = 16_000, channels = 1)

    @Test
    fun `转写成功返回字符数且空文本仍算连通`() {
        val transcribed = CloudSpeechConnectionTester(clientFactory = {
            FakeClient(transcribeResult = "hello world")
        }).testTranscribe(config)

        assertEquals(CloudSpeechTestResult.Transcribed(11), transcribed)

        val empty = CloudSpeechConnectionTester(clientFactory = {
            FakeClient(transcribeResult = "")
        }).testTranscribe(config)
        assertEquals(CloudSpeechTestResult.Transcribed(0), empty)
    }

    @Test
    fun `转写请求使用配置里的模型与本地合成音频`() {
        val client = FakeClient(transcribeResult = "ok")
        val audio = sampleWav
        CloudSpeechConnectionTester(
            clientFactory = { client },
            testAudio = { audio }
        ).testTranscribe(config)

        assertEquals("whisper-1", client.lastTranscribeModel)
        assertEquals(audio, client.lastTranscribeWav)
        assertEquals("上传的 WAV 必须能被播放侧的解析器识别", 1, WavPcm.infoOf(audio)?.channelCount)
    }

    @Test
    fun `朗读成功返回可播放 WAV 的秒数`() {
        // 1 秒双声道 16 kHz 的 PCM：16000 帧 * 2 声道 * 2 字节 = 64000 字节。
        val oneSecond = WavPcm.encode(
            ByteArray(16_000 * 2 * 2),
            sampleRate = 16_000,
            channels = 2
        )
        val result = CloudSpeechConnectionTester(clientFactory = {
            FakeClient(synthesizeResult = oneSecond)
        }).testSynthesize(config, "MCA cloud speech test")

        assertTrue(result is CloudSpeechTestResult.Synthesized)
        assertEquals(1.0, (result as CloudSpeechTestResult.Synthesized).seconds, 0.01)
    }

    @Test
    fun `朗读返回非 WAV 时是失败而不是成功`() {
        val result = CloudSpeechConnectionTester(clientFactory = {
            FakeClient(synthesizeResult = "not a wav".toByteArray())
        }).testSynthesize(config, "MCA cloud speech test")

        assertTrue(result is CloudSpeechTestResult.Failed)
        assertTrue(result.toString().contains("wav"))
    }

    @Test
    fun `客户端异常被报告为失败且诊断不含密钥`() {
        val failure = CloudSpeechException.Unauthorized(
            endpoint = "https://api.example.com/v1/audio/transcriptions",
            statusCode = 401,
            detail = "invalid api key"
        )
        val result = CloudSpeechConnectionTester(clientFactory = {
            FakeClient(transcribeFailure = failure)
        }).testTranscribe(config)

        assertTrue(result is CloudSpeechTestResult.Failed)
        val detail = (result as CloudSpeechTestResult.Failed).detail
        assertTrue("诊断应带状态码与端点：$detail", detail.contains("401"))
        assertTrue(detail.contains("audio/transcriptions"))
        assertTrue("诊断绝不能含 API Key：$detail", !detail.contains("sk-speech-only"))
    }

    @Test
    fun `请求前的本地非法输入同样归类为失败`() {
        // 客户端抛 EmptyInput（比如音频不合法）时不发请求，但测试仍如实报告失败。
        val result = CloudSpeechConnectionTester(clientFactory = {
            FakeClient(transcribeFailure = CloudSpeechException.EmptyInput("no pcm samples"))
        }).testTranscribe(config)

        assertTrue(result is CloudSpeechTestResult.Failed)
        assertEquals(
            "cloud speech input rejected: no pcm samples",
            (result as CloudSpeechTestResult.Failed).detail.substringAfter("EmptyInput: ")
        )
    }

    /** One fake protocol client; only the fields each test needs are set. */
    private class FakeClient(
        private val transcribeResult: String? = null,
        private val synthesizeResult: ByteArray? = null,
        private val transcribeFailure: Exception? = null,
        private val synthesizeFailure: Exception? = null
    ) : CloudSpeechClient {

        var lastTranscribeModel: String? = null
        var lastTranscribeWav: ByteArray? = null

        override fun transcribe(wav: ByteArray, language: String?, model: String): String {
            lastTranscribeModel = model
            lastTranscribeWav = wav
            transcribeFailure?.let { throw it }
            return transcribeResult.orEmpty()
        }

        override fun synthesize(text: String, voice: String, model: String): ByteArray {
            synthesizeFailure?.let { throw it }
            return synthesizeResult ?: ByteArray(0)
        }
    }
}
