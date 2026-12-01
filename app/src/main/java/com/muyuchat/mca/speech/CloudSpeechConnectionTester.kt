package com.muyuchat.mca.speech

import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CancellationException

/**
 * The outcome of one settings-page connectivity probe, mapped to a user-facing result by the host.
 *
 * The probe result is data, not copy: the settings page shows the sentence the host resolves from
 * resources (`:feature:settings` never adds Chinese literals), and the classification keeps the two
 * probes distinguishable (transcription returns text, speech returns audio).
 */
internal sealed interface CloudSpeechTestResult {

    /** The transcription endpoint answered; [recognizedChars] is the length of the decoded text. */
    data class Transcribed(val recognizedChars: Int) : CloudSpeechTestResult

    /** The speech endpoint answered and returned playable 16-bit PCM WAV; [seconds] is its duration. */
    data class Synthesized(val seconds: Double) : CloudSpeechTestResult

    /**
     * The probe failed.
     *
     * [detail] is the diagnostic sentence produced by [CloudSpeechException] (endpoint + HTTP status
     * + server summary). It never contains the API key; see the exception contract. The caller still
     * truncates it before putting it on screen.
     */
    data class Failed(val detail: String) : CloudSpeechTestResult
}

/**
 * Runs the two settings-page connectivity tests against the real interface-style clients.
 *
 * ## What the tests actually prove
 *
 * They send a **real request** to the configured gateway and classify the outcome by the same
 * `CloudSpeechException` types a normal press/read would produce:
 *
 * - transcription: a locally generated 16 kHz/16-bit PCM WAV that carries a quiet tone — **not
 *   speech**. A 200 with any decoded text (including an empty one) proves the address, key, model
 *   and request shape are accepted; a 401/403/4xx/5xx is reported as that failure.
 * - speech: a short fixed utterance; the returned bytes must parse as playable 16-bit PCM WAV, which
 *   is exactly what the real `CloudTtsSpeaker` requires before it will play anything.
 *
 * The probe is deliberately not a "did the user's key work forever" claim: it is one request, and the
 * UI copy says so. It also never records the API key, the returned text or the synthesized audio.
 *
 * ## Why a separate object
 *
 * The host wiring runs these on `Dispatchers.IO` and writes the result into page state; keeping the
 * request/classification logic here lets it be unit tested with a fake [CloudSpeechClient] (no
 * network, no Robolectric, no device).
 */
internal class CloudSpeechConnectionTester(
    private val clientFactory: (CloudSpeechConfig) -> CloudSpeechClient = { config ->
        cloudSpeechClientFor(config)
    },
    /** The WAV uploaded by the transcription probe. Pluggable so a test never depends on the tone. */
    private val testAudio: () -> ByteArray = { sampleToneWav() }
) {

    /** Send one transcription request and classify the result. */
    fun testTranscribe(config: CloudSpeechConfig): CloudSpeechTestResult = try {
        val text = clientFactory(config).transcribe(
            wav = testAudio(),
            language = null,
            model = config.asrModel
        )
        CloudSpeechTestResult.Transcribed(recognizedChars = text.length)
    } catch (cancelled: CancellationException) {
        // Leaving the page must cancel the probe, not turn it into a failed result.
        throw cancelled
    } catch (error: Exception) {
        CloudSpeechTestResult.Failed(detailOf(error))
    }

    /**
     * Send one speech request for [text] and require a playable WAV back.
     *
     * Also reports [CloudSpeechTestResult.Failed] when the response is the wrong format: a real
     * playback would fall back at exactly that point, so a "success" here must mean the same thing.
     */
    fun testSynthesize(config: CloudSpeechConfig, text: String): CloudSpeechTestResult = try {
        val audio = clientFactory(config).synthesize(
            text = text,
            voice = config.ttsVoice,
            model = config.ttsModel
        )
        val info = WavPcm.infoOf(audio)
        if (info == null) {
            CloudSpeechTestResult.Failed(
                "response is not a playable 16-bit PCM wav (${audio.size} bytes)"
            )
        } else {
            val bytesPerSecond = info.sampleRate.toDouble() * info.channelCount * 2.0
            CloudSpeechTestResult.Synthesized(seconds = info.dataLength / bytesPerSecond)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        CloudSpeechTestResult.Failed(detailOf(error))
    }

    /** Diagnostics sentence: exception class + message, newlines flattened, never the key. */
    private fun detailOf(error: Exception): String {
        val message = error.message.orEmpty()
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .take(MAX_DETAIL_CHARS)
        return if (message.isEmpty()) {
            error.javaClass.simpleName
        } else {
            "${error.javaClass.simpleName}: $message"
        }
    }

    private companion object {
        const val MAX_DETAIL_CHARS = 240

        /** 0.5 s of a quiet 440 Hz tone at 16 kHz/mono/16-bit: a valid WAV for the upload path. */
        fun sampleToneWav(): ByteArray {
            val sampleRate = WavPcm.DEFAULT_SAMPLE_RATE
            val samples = sampleRate / 2
            val pcm = ByteArray(samples * 2)
            for (index in 0 until samples) {
                val amplitude = (sin(2.0 * PI * 440.0 * index / sampleRate) * 1200.0).toInt()
                pcm[index * 2] = (amplitude and 0xFF).toByte()
                pcm[index * 2 + 1] = ((amplitude shr 8) and 0xFF).toByte()
            }
            return WavPcm.encode(pcm, sampleRate, channels = 1)
        }
    }
}
