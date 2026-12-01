package com.muyuchat.mca.speech

import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

/**
 * 生产实现：OpenAI 兼容的云端语音，走 [okhttp3]。
 *
 * ## 请求形状（逐字段固定，可被 `OkHttpCloudSpeechClientTest` 的假 Call.Factory 断言）
 *
 * 转写 `POST {base}/audio/transcriptions`：
 * - 头：`Authorization: Bearer <apiKey>`；`Accept: application/json`
 * - `multipart/form-data`：`file`（文件名 `audio.wav`，`Content-Type: audio/wav`）、`model`、
 *   `language`（仅当有明确语种偏好时发送；`auto` 不发送，交给服务端判定）
 *
 * 朗读 `POST {base}/audio/speech`：
 * - 头：同上；`Content-Type: application/json`
 * - JSON：`model`、`input`、`voice`、`response_format: "wav"`
 *
 * ## 为什么 `response_format` 固定成 wav
 *
 * 播放侧用 `AudioTrack` 直接写 PCM：拿到 WAV 就能按响应自己声明的采样率/声道播放。若改成 mp3，
 * 就必须再挂一层 MediaCodec 解码，出错时既听不出是解码问题还是网关问题。代价是要求网关支持
 * `wav`（OpenAI 兼容实现普遍支持）；不支持的网关会返回 4xx，此时调用方回落 Kokoro/系统 TTS，
 * 并在设置页写明“云端朗读要求 wav 返回”。**不做“自动猜格式”**：猜错的后果是把 mp3 字节塞进
 * AudioTrack，用户听到白噪声。
 *
 * ## 超时
 *
 * 连接 15 s / 读 60 s / 写 60 s / 整体 60 s。整体上限是硬约束（≤60 s）：一次朗读卡住不能超过
 * 一分钟，否则用户既听不到声音也拿不回麦克风以外的资源。转写与朗读共用同一组上限。
 *
 * ## 失败分类
 *
 * 所有可预期的失败都转成 [CloudSpeechException] 子类（见该类型文案规则）；调用方据此回落，
 * 日志里保留接口地址与状态码，但不保留 Key。
 */
internal class OkHttpCloudSpeechClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val callFactory: Call.Factory = defaultCloudSpeechHttpClient()
) : CloudSpeechClient {

    override fun transcribe(wav: ByteArray, language: String?, model: String): String {
        val endpoint = CloudSpeechTarget.TRANSCRIPTION.urlFor(baseUrl)
        val info = WavPcm.infoOf(wav)
            ?: throw CloudSpeechException.EmptyInput(
                "transcribe needs a 16-bit PCM wav, got ${wav.size} byte(s) that do not parse as one"
            )
        // 头部合法但 PCM 为空（只有 44 字节的头）同样是“没有音频”：不发请求，也不算网络失败。
        if (info.dataLength <= 0) {
            throw CloudSpeechException.EmptyInput("wav carries no pcm samples")
        }

        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", WAV_FILENAME, wav.toRequestBody(WAV_MEDIA_TYPE))
            .addFormDataPart("model", model)
            .apply {
                // auto = 不发送该字段：让服务端自己判定，而不是硬塞一个可能不支持的语种码。
                if (!language.isNullOrBlank()) addFormDataPart("language", language)
            }
            .build()

        val request = baseRequest(endpoint)
            .post(multipart)
            .build()

        val bodyText = executeText(request, endpoint)
        val json = runCatching { JSONObject(bodyText) }.getOrNull()
            ?: throw CloudSpeechException.ResponseParse(
                endpoint,
                "response body is not a JSON object (${bodyText.sanitized().take(160)})"
            )
        if (!json.has("text")) {
            throw CloudSpeechException.ResponseParse(
                endpoint,
                "response JSON has no \"text\" field: ${bodyText.sanitized().take(160)}"
            )
        }
        // 空文本是合法响应（服务端认为这段音频没有可识别的语音）；调用方按“没听到话”处理。
        return json.optString("text", "").trim()
    }

    override fun synthesize(text: String, voice: String, model: String): ByteArray {
        val endpoint = CloudSpeechTarget.SPEECH.urlFor(baseUrl)
        if (text.isBlank()) {
            throw CloudSpeechException.EmptyInput("synthesize needs non-blank text")
        }
        val payload = JSONObject()
            .put("model", model)
            .put("input", text)
            .put("voice", voice)
            // 固定 wav：见类注释“为什么 response_format 固定成 wav”。
            .put("response_format", RESPONSE_FORMAT_WAV)
            .toString()
        val request = baseRequest(endpoint)
            .header("Content-Type", JSON_MEDIA_TYPE.toString())
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val bytes = executeBytes(request, endpoint)
        if (bytes.isEmpty()) {
            throw CloudSpeechException.ResponseParse(endpoint, "empty audio response body")
        }
        if (WavPcm.infoOf(bytes) == null) {
            throw CloudSpeechException.ResponseParse(
                endpoint,
                "response is not a 16-bit PCM wav (${bytes.size} bytes, starts with " +
                    "${bytes.take(4).joinToString(" ") { "$it" }}); " +
                    "cloud TTS requires response_format=wav"
            )
        }
        return bytes
    }

    private fun baseRequest(endpoint: String): Request.Builder =
        Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")

    private fun executeText(request: Request, endpoint: String): String {
        return execute(request, endpoint, callKind = "text") { response ->
            response.body?.string().orEmpty()
        }
    }

    private fun executeBytes(request: Request, endpoint: String): ByteArray {
        return execute(request, endpoint, callKind = "bytes") { response ->
            response.body?.bytes() ?: ByteArray(0)
        }
    }

    /**
     * 一次调用 + 状态码分流。
     *
     * @param read 只在 2xx 上调用；非 2xx 统一转成 [CloudSpeechException] 子类。
     */
    private fun <T> execute(
        request: Request,
        endpoint: String,
        callKind: String,
        read: (Response) -> T
    ): T {
        val call = try {
            callFactory.newCall(request)
        } catch (error: Exception) {
            throw CloudSpeechException.Network(endpoint, error)
        }
        val response = try {
            call.execute()
        } catch (io: IOException) {
            throw CloudSpeechException.Network(endpoint, io)
        } catch (error: Exception) {
            // OkHttp 对不可解析的 URL 抛 IllegalArgumentException；判据层已先拦住，这里兜底成网络类。
            throw CloudSpeechException.Network(endpoint, error)
        }
        response.use { result ->
            if (!result.isSuccessful) throw failureOf(result, endpoint, callKind)
            return runCatching { read(result) }.getOrElse { error ->
                throw CloudSpeechException.ResponseParse(
                    endpoint,
                    "failed to read $callKind body: ${error.javaClass.simpleName}: " +
                        error.message.orEmpty().take(160)
                )
            }
        }
    }

    private fun failureOf(
        response: Response,
        endpoint: String,
        callKind: String
    ): CloudSpeechException {
        val status = response.code
        val detail = runCatching { response.body?.string().orEmpty() }
            .getOrDefault("")
            .sanitized()
            .take(MAX_DETAIL_CHARS)
            .ifBlank { "<empty response body>" }
        val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
        // 分类映射与对话接口风格共用同一份（见 cloudSpeechFailure），状态码语义只有一处定义。
        return cloudSpeechFailure(endpoint, status, retryAfter, detail, callKind)
    }

    /**
     * 响应体摘要的脱敏与压平：单行、截断，且把可能回显的 Key 打码。
     *
     * 网关常见做法是在错误体里回显 `Authorization: Bearer sk-…`；直接透传会进日志和界面。
     */
    private fun String.sanitized(): String {
        val flattened = replace(Regex("\\s+"), " ").trim()
        if (apiKey.isBlank()) return flattened
        return flattened.replace(apiKey, MASKED_CREDENTIAL)
    }

    internal companion object {

        /** 上传文件名：固定值，测试按它断言 multipart 形状。 */
        const val WAV_FILENAME: String = "audio.wav"

        /** 转写上传的 part 的 Content-Type。 */
        val WAV_MEDIA_TYPE = "audio/wav".toMediaType()

        /** 朗读请求体的 Content-Type。 */
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /** 朗读请求固定的返回格式；与播放侧的 WAV 直写绑定（见类注释）。 */
        const val RESPONSE_FORMAT_WAV: String = "wav"

        /** 错误摘要的最大长度：够排查，又不至于把整页 HTML 灌进日志。 */
        const val MAX_DETAIL_CHARS: Int = 240

        /** Key 被打码后的占位符。 */
        const val MASKED_CREDENTIAL: String = "***"

        /** 整体调用上限：硬约束 ≤60 s。 */
        const val TIMEOUT_SECONDS: Long = 60

        /** 连接超时；比整体短，连接阶段卡住时能更早暴露网络问题。 */
        const val CONNECT_TIMEOUT_SECONDS: Long = 15

        /**
         * 生产 HTTP 客户端。
         *
         * 复用同一个实例（OkHttp 的连接池/线程池按实例共享）；超时是硬约束的一部分，
         * 单独暴露成函数是为了让单测能钉住“≤60 s”而不用真的发起请求。
         */
        fun defaultCloudSpeechHttpClient(): OkHttpClient = httpClient

        private val httpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                // 整体上限：单次调用（含重试与读 body）不超过 60 s。
                .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
        }
    }
}
