package com.muyuchat.mca.speech

/**
 * 云端语音的两个调用。请求形状由 [CloudSpeechStyle] 选择，实现各管一种：
 *
 * - [CloudSpeechStyle.AUDIO]（默认，[OkHttpCloudSpeechClient]）：
 *   [transcribe] → `POST {base}/audio/transcriptions`，`multipart/form-data`（`file` + `model` + `language`）；
 *   [synthesize] → `POST {base}/audio/speech`，JSON（`model` + `input` + `voice` + `response_format`）。
 * - [CloudSpeechStyle.CHAT]（[ChatAudioCloudSpeechClient]）：两个调用都走
 *   `POST {base}/chat/completions`，靠请求形状区分（音频内容块 / `modalities`+`audio`）。
 *
 * 调用方按 [CloudSpeechConfig.interfaceStyle] 构造实现（见 [cloudSpeechClientFor]），**不在实现内部**
 * 再猜形状：猜错的表现是 404 或一个音色必然 400 的请求。
 *
 * ## 为什么接口只带这三样
 *
 * Base URL / API Key 属于“这一次请求用哪把凭据”，在构造实现时固定（见 `OkHttpCloudSpeechClient`），
 * 而不是每次调用再传一遍——传两遍就有两处可能拼错，也会让调用方误以为可以逐次换 Key。
 * 模型名/音色则是“这一次念/识别什么”，随调用走：用户在设置页改完，下一次朗读立刻生效。
 *
 * ## 失败必须能分类
 *
 * 实现抛 [CloudSpeechException] 的子类，调用方按“能不能重试”与“要不要回落”分流：
 * 网络失败与 5xx 可以回落，401/403 说明配置错了（回落并提示），429 说明被限流（回落并提示）。
 * 只写一句“失败”会让用户无法分辨“没网”“Key 错”“额度用完”。两套实现的分类映射共用
 * [cloudSpeechFailure]，状态码语义不允许各自解释。
 */
internal interface CloudSpeechClient {

    /**
     * 上传一段 WAV，返回识别文本（可能为空串：服务端认为这段音频没有可识别的语音）。
     *
     * @param language 语种提示（`zh`/`en`/…）；null 表示不发送该字段，让服务端自动判定。
     * @throws CloudSpeechException.EmptyInput 音频为空 / 不是有效的 16-bit PCM WAV。
     * @throws CloudSpeechException.Network 连接失败、超时、DNS、TLS。
     * @throws CloudSpeechException.Unauthorized 401/403。
     * @throws CloudSpeechException.RateLimited 429。
     * @throws CloudSpeechException.ClientError 其余 4xx。
     * @throws CloudSpeechException.ServerError 5xx。
     * @throws CloudSpeechException.ResponseParse 响应体不是预期结构/缺少字段。
     */
    @Throws(CloudSpeechException::class)
    fun transcribe(wav: ByteArray, language: String?, model: String): String

    /**
     * 合成一段语音，返回音频字节（要求 16-bit PCM WAV；见 [WavPcm.infoOf]）。
     *
     * @param text 待朗读文本；空白文本会被拒绝（不发起请求）。
     * @throws CloudSpeechException.EmptyInput 文本空白。
     * @throws CloudSpeechException 其余同上；响应体为空或不是 WAV 时报 [CloudSpeechException.ResponseParse]。
     */
    @Throws(CloudSpeechException::class)
    fun synthesize(text: String, voice: String, model: String): ByteArray
}

/**
 * 云端语音的可诊断失败。
 *
 * ## 文案规则
 *
 * 每条 message 必须能回答三个问题：**哪种失败**、**打到哪个地址**、**服务端说了什么**。
 * 因此 message 里带 HTTP 状态码、方法、规范化后的接口地址，以及被截断/压平后的响应体摘要。
 * 反之：**绝不**包含 API Key、Authorization 头或完整请求体（音频/文本），日志与界面都会读它。
 *
 * 分类维度与“回落”一致：网络/5xx 是可再试的暂时失败，401/403 是配置失败，429 是限流，
 * 4xx 是请求不被接受，[ResponseParse] 是协议不兼容（例如网关返回 HTML 登录页或 SSE）。
 */
internal sealed class CloudSpeechException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause) {

    /** 本地输入不合法（空音频/空文本）：**不发起请求**，也不算网络失败。 */
    class EmptyInput(detail: String) :
        CloudSpeechException("cloud speech input rejected: $detail")

    /** 连接失败 / 超时 / DNS / TLS。`endpoint` 已规范化，便于复制到浏览器复现。 */
    class Network(endpoint: String, cause: Throwable) : CloudSpeechException(
        "cloud speech network failure calling $endpoint: " +
            "${cause.javaClass.simpleName}: ${cause.message.orEmpty().take(200)}",
        cause
    )

    /** 401/403：Key 缺失、过期或没有该接口的权限。 */
    class Unauthorized(
        val endpoint: String,
        val statusCode: Int,
        val detail: String
    ) : CloudSpeechException(
        "cloud speech HTTP $statusCode unauthorized at $endpoint " +
            "(check the cloud API key and its permissions): $detail"
    )

    /** 429：被限流/超额。`retryAfterSeconds` 来自 `Retry-After`，缺失为 null。 */
    class RateLimited(
        val endpoint: String,
        val statusCode: Int,
        val retryAfterSeconds: Long?,
        val detail: String
    ) : CloudSpeechException(
        "cloud speech HTTP $statusCode rate limited at $endpoint" +
            (retryAfterSeconds?.let { " (retry after ${it}s)" }.orEmpty()) +
            ": $detail"
    )

    /** 其余 4xx：请求结构/模型名/参数不被接受。 */
    class ClientError(
        val endpoint: String,
        val statusCode: Int,
        val detail: String
    ) : CloudSpeechException("cloud speech HTTP $statusCode client error at $endpoint: $detail")

    /** 5xx：服务端当前不可用。 */
    class ServerError(
        val endpoint: String,
        val statusCode: Int,
        val detail: String
    ) : CloudSpeechException("cloud speech HTTP $statusCode server error at $endpoint: $detail")

    /** 200 但响应体不是协议约定的结构（缺字段、非 JSON、空音频）。 */
    class ResponseParse(endpoint: String, detail: String) :
        CloudSpeechException("cloud speech response parse failure at $endpoint: $detail")
}

/**
 * 16-bit PCM 的 WAV 读写，纯 Kotlin（不碰 Android）。
 *
 * ## 为什么必须自己做
 *
 * 上传要求“16 kHz / 单声道 / 16-bit PCM WAV”：OpenAI 兼容转写接口接受其它格式，但随包录音
 * 恰好就是这套参数，直接封装成 PCM WAV 既不依赖编码器也不产生有损压缩，服务端拿到的就是
 * 用户真实说的那 16 kHz 采样。
 *
 * 回放同理：朗读接口用 `response_format=wav`，返回的 PCM 参数（采样率/声道）由响应自己声明。
 * 播放前必须先按 [infoOf] 读到真实参数，再交给 `AudioTrack`；**不知道采样率就播放**会把 24 kHz
 * 的音频按 44.1 kHz 播成快进片。因此这里的解析是回放的前置条件，不是可选项。
 */
internal object WavPcm {

    /** WAV 头长度（RIFF + fmt + data 三段固定 44 字节）。 */
    const val HEADER_BYTES: Int = 44

    /** 录音采样率：与 [VoiceCapture.SAMPLE_RATE] / sherpa 离线模型同一个值。 */
    const val DEFAULT_SAMPLE_RATE: Int = 16_000

    /** 只支持 16-bit PCM（录音与 OpenAI 兼容 TTS 的默认 wav 输出都是它）。 */
    private const val BITS_PER_SAMPLE: Int = 16

    private const val FORMAT_PCM: Int = 1

    private const val CHUNK_HEADER_BYTES: Int = 8

    /**
     * 把 little-endian 的 16-bit PCM 封装成单声道/双声道的 WAV。
     *
     * @param pcm 已按 little-endian 排列的 16-bit 样本；空数组也会生成一个 0 数据的头（
     *   由调用方负责先拒绝“没有音频”，这一层不做业务判断）。
     */
    fun encode(
        pcm: ByteArray,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
        channels: Int = 1
    ): ByteArray {
        val channelCount = channels.coerceAtLeast(1)
        val byteRate = sampleRate * channelCount * BITS_PER_SAMPLE / 8
        val blockAlign = channelCount * BITS_PER_SAMPLE / 8
        val dataBytes = pcm.size
        val out = ByteArray(HEADER_BYTES + dataBytes)
        // RIFF 头
        putAscii(out, 0, "RIFF")
        putIntLe(out, 4, HEADER_BYTES - CHUNK_HEADER_BYTES + dataBytes)
        putAscii(out, 8, "WAVE")
        // fmt 子块（16 字节 PCM）
        putAscii(out, 12, "fmt ")
        putIntLe(out, 16, 16)
        putShortLe(out, 20, FORMAT_PCM)
        putShortLe(out, 22, channelCount)
        putIntLe(out, 24, sampleRate)
        putIntLe(out, 28, byteRate)
        putShortLe(out, 32, blockAlign)
        putShortLe(out, 34, BITS_PER_SAMPLE)
        // data 子块
        putAscii(out, 36, "data")
        putIntLe(out, 40, dataBytes)
        pcm.copyInto(out, HEADER_BYTES)
        return out
    }

    /**
     * 解析 WAV 的真实参数；不是 16-bit PCM WAV 时返回 null（调用方据此回落，绝不猜）。
     *
     * 按块遍历而不是假设“fmt 在 12、data 在 36”：真实网关可能插入 `LIST`/`fact` 块，
     * 硬编码偏移会把这类响应判成 0 采样率。
     */
    fun infoOf(wav: ByteArray): WavInfo? {
        if (wav.size < HEADER_BYTES) return null
        if (!wav.asciiAt(0, 4).equals("RIFF", ignoreCase = true)) return null
        if (!wav.asciiAt(8, 4).equals("WAVE", ignoreCase = true)) return null

        var sampleRate: Int? = null
        var channels: Int? = null
        var bitsPerSample: Int? = null
        var audioFormat: Int? = null
        var dataOffset = -1
        var dataLength = 0

        var cursor = 12
        while (cursor + CHUNK_HEADER_BYTES <= wav.size) {
            val chunkId = wav.asciiAt(cursor, 4)
            val chunkSize = wav.intLeAt(cursor + 4)
            val body = cursor + CHUNK_HEADER_BYTES
            when (chunkId) {
                "fmt " -> {
                    if (chunkSize < 16 || body + 16 > wav.size) return null
                    audioFormat = wav.shortLeAt(body)
                    channels = wav.shortLeAt(body + 2)
                    sampleRate = wav.intLeAt(body + 4)
                    bitsPerSample = wav.shortLeAt(body + 14)
                }

                "data" -> {
                    dataOffset = body
                    // 截断的响应：按实际可用字节数播放，不越界读。
                    dataLength = minOf(chunkSize, wav.size - body).coerceAtLeast(0)
                    // data 之后通常还有别的块；已经拿到了需要的东西就停。
                    if (sampleRate != null && channels != null && bitsPerSample != null) break
                }
            }
            if (chunkSize < 0) return null
            cursor = body + chunkSize
        }

        if (audioFormat != FORMAT_PCM) return null
        val rate = sampleRate?.takeIf { it in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE } ?: return null
        val channelCount = channels?.takeIf { it in 1..2 } ?: return null
        if (bitsPerSample != BITS_PER_SAMPLE) return null
        if (dataOffset < 0 || dataLength <= 0) return null
        if (dataOffset + dataLength > wav.size) return null
        return WavInfo(
            sampleRate = rate,
            channelCount = channelCount,
            dataOffset = dataOffset,
            dataLength = dataLength
        )
    }

    /** AudioTrack 能接受的采样率范围；超出范围说明这不是我们认识的 wav。 */
    private val MIN_SAMPLE_RATE = 8_000
    private val MAX_SAMPLE_RATE = 48_000

    /** 一段 16-bit PCM WAV 的可播放参数。 */
    data class WavInfo(
        val sampleRate: Int,
        val channelCount: Int,
        /** PCM 数据在字节数组中的起始偏移。 */
        val dataOffset: Int,
        /** PCM 数据的字节数。 */
        val dataLength: Int
    )

    private fun putAscii(out: ByteArray, offset: Int, text: String) {
        text.forEachIndexed { index, ch -> out[offset + index] = ch.code.toByte() }
    }

    private fun putShortLe(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun putIntLe(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value shr 8) and 0xFF).toByte()
        out[offset + 2] = ((value shr 16) and 0xFF).toByte()
        out[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun ByteArray.asciiAt(offset: Int, length: Int): String {
        if (offset + length > size) return ""
        val builder = StringBuilder(length)
        for (index in 0 until length) builder.append(this[offset + index].toInt().toChar())
        return builder.toString()
    }

    private fun ByteArray.shortLeAt(offset: Int): Int =
        (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

    private fun ByteArray.intLeAt(offset: Int): Int =
        (this[offset].toInt() and 0xFF) or
            ((this[offset + 1].toInt() and 0xFF) shl 8) or
            ((this[offset + 2].toInt() and 0xFF) shl 16) or
            ((this[offset + 3].toInt() and 0xFF) shl 24)
}

/**
 * 语言偏好 → 音频接口转写请求的 `language` 提示。
 *
 * `auto` 返回 null（**不发送**该字段，交给服务端自动判定）。这不改变离线侧的任何行为：
 * 离线用 [SpeechLanguage.senseVoiceLanguageCode]，云端用这个，两处各自对应各自协议的取值。
 *
 * 对话接口风格没有语言字段（请求体只有 `model` + `messages`），因此它的实现不使用这个提示，
 * 由服务端自动判定；调用方仍可照常传入，不会产生一个服务端不认识的参数。
 */
internal fun SpeechLanguage.cloudLanguageHint(): String? =
    if (this == SpeechLanguage.AUTO) null else wireName

