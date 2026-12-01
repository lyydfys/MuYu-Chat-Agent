package com.muyuchat.mca.speech

import java.io.IOException
import java.util.Base64
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

/**
 * 生产实现：**对话接口风格**的云端语音，两个调用都走 `POST {base}/chat/completions`。
 *
 * ## 为什么会有第二种请求形状
 *
 * 音频接口风格要求网关提供 `POST /audio/transcriptions` 与 `POST /audio/speech`；有些渠道不提供
 * 这两条路径，而是把语音放进对话接口：识别是“把音频作为一个 `input_audio` 内容块发过去”，
 * 朗读是“让对话生成一条音频回答”。这不是某一家渠道的专属能力——任何实现了这套通用形状的渠道
 * 都能用；风格由用户在设置页选择（见 [CloudSpeechStyle.CHAT]）。
 *
 * 请求形状（与真实渠道交互验证过的结构，不靠猜）：
 *
 * 识别（200，`choices[0].message.content` 就是文本）：
 * ```json
 * {"model":"<asr model>","messages":[{"role":"user","content":[
 *   {"type":"input_audio","input_audio":{"data":"<base64 wav>","format":"wav"}}]}]}
 * ```
 *
 * 朗读（200，`choices[0].message.audio.data` 是 base64 WAV，`UklGRg` 开头即 RIFF）：
 * ```json
 * {"model":"<tts model>","modalities":["text","audio"],
 *  "audio":{"voice":"<voice>","format":"wav"},
 *  "messages":[{"role":"user","content":"请朗读下面这段话。"},
 *              {"role":"assistant","content":"<要朗读的文本>"}]}
 * ```
 *
 * **硬约束**：朗读请求的 `messages` 必须包含 `assistant` 角色，否则服务端会以 400 拒绝
 * （对话式语音接口普遍要求待朗读文本放在 assistant 消息里）。因此 [synthesize] 永远拼两条消息，
 * 文本放在 `assistant`，`user` 那条只是“请朗读”的指令。
 *
 * ## 音色
 *
 * 音色由渠道定义，代码里没有白名单（避免与设置页出现第二份清单）：设置页可以直接编辑音色，
 * 也可以点「获取音色」从渠道动态读取（见 [CloudVoiceCatalogLoader]）。即使真的传了渠道不认识
 * 的值，服务端的 `error.message` 也会原样透出到异常文案里（见 [errorDetailOf]）。
 *
 * ## 失败分类
 *
 * 全部转成 [CloudSpeechException] 子类，状态码映射共用 [cloudSpeechFailure]：网络失败、401/403、
 * 429、其余 4xx、5xx、协议不兼容各自可区分。响应体在进入文案前先脱敏（抹掉 API Key）并截断。
 * 服务端的结构化 `error.message` 优先于原始 JSON 文本，因为用户需要看到“可用音色清单”这类
 * 具体原因；两者都没有时才用 `<empty response body>`。
 *
 * ## 超时
 *
 * 复用 [OkHttpCloudSpeechClient.defaultCloudSpeechHttpClient]：整体 ≤60 s、连接 15 s，
 * 与音频接口风格同一组硬约束（一次朗读卡住不能超过一分钟）。
 */
internal class ChatAudioCloudSpeechClient(
    private val baseUrl: String,
    private val apiKey: String,
    private val callFactory: Call.Factory = OkHttpCloudSpeechClient.defaultCloudSpeechHttpClient()
) : CloudSpeechClient {

    override fun transcribe(wav: ByteArray, language: String?, model: String): String {
        val endpoint = CloudSpeechTarget.CHAT_COMPLETIONS.urlFor(baseUrl)
        // 与音频接口风格同一判据：只有“合法的 16-bit PCM WAV”才值得上传；其余情况不发请求。
        val info = WavPcm.infoOf(wav)
            ?: throw CloudSpeechException.EmptyInput(
                "chat-style transcribe needs a 16-bit PCM wav, got ${wav.size} byte(s) " +
                    "that do not parse as one"
            )
        if (info.dataLength <= 0) {
            throw CloudSpeechException.EmptyInput("chat-style wav carries no pcm samples")
        }
        // 对话接口风格的识别请求没有 language 字段，语种由服务端判定。保留接口形参是为了与
        // 音频接口风格共用调用方；这里刻意不发送该字段。
        val payload = JSONObject()
            .put("model", model)
            .put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", ROLE_USER)
                        .put(
                            "content",
                            JSONArray().put(
                                JSONObject()
                                    .put("type", AUDIO_CONTENT_TYPE)
                                    .put(
                                        "input_audio",
                                        JSONObject()
                                            .put("data", Base64.getEncoder().encodeToString(wav))
                                            .put("format", AUDIO_FORMAT_WAV)
                                    )
                            )
                        )
                )
            )
            .toString()

        val bodyText = executeText(postJson(endpoint, payload), endpoint)
        val json = parseJsonObject(endpoint, bodyText)
        throwIfServerErrorEndedWith200(endpoint, json, bodyText)
        return messageText(choicesMessage(json, endpoint, bodyText))
    }

    override fun synthesize(text: String, voice: String, model: String): ByteArray {
        val endpoint = CloudSpeechTarget.CHAT_COMPLETIONS.urlFor(baseUrl)
        if (text.isBlank()) {
            throw CloudSpeechException.EmptyInput("chat-style synthesize needs non-blank text")
        }
        val payload = JSONObject()
            .put("model", model)
            .put("modalities", JSONArray().put(MODALITY_TEXT).put(MODALITY_AUDIO))
            .put(
                "audio",
                JSONObject()
                    .put("voice", voice)
                    // 固定 wav：回放侧直接按响应声明的采样率/声道写 AudioTrack（见 WavPcm）。
                    .put("format", AUDIO_FORMAT_WAV)
            )
            .put(
                "messages",
                JSONArray()
                    // assistant 角色是硬约束：缺了它服务端直接 400（见类注释）。
                    .put(JSONObject().put("role", ROLE_USER).put("content", TTS_INSTRUCTION))
                    .put(JSONObject().put("role", ROLE_ASSISTANT).put("content", text))
            )
            .toString()

        val bodyText = executeText(postJson(endpoint, payload), endpoint)
        val json = parseJsonObject(endpoint, bodyText)
        throwIfServerErrorEndedWith200(endpoint, json, bodyText)
        val message = choicesMessage(json, endpoint, bodyText)
        val audio = message.optJSONObject("audio")
            ?: throw CloudSpeechException.ResponseParse(
                endpoint,
                "response has no choices[0].message.audio payload " +
                    "(chat-style TTS must answer with modalities=text+audio): " +
                    bodyText.sanitized().take(160)
            )
        val data = audio.optString("data", "")
        if (data.isBlank()) {
            throw CloudSpeechException.ResponseParse(
                endpoint,
                "response choices[0].message.audio.data is empty " +
                    "(no base64 wav to play): ${bodyText.sanitized().take(160)}"
            )
        }
        val bytes = decodeBase64Audio(data)
            ?: throw CloudSpeechException.ResponseParse(
                endpoint,
                "choices[0].message.audio.data is not valid base64 (${data.length} chars)"
            )
        if (bytes.isEmpty()) {
            throw CloudSpeechException.ResponseParse(endpoint, "audio.data decoded to 0 bytes")
        }
        if (WavPcm.infoOf(bytes) == null) {
            throw CloudSpeechException.ResponseParse(
                endpoint,
                "audio.data is not a 16-bit PCM wav (${bytes.size} bytes, starts with " +
                    "${bytes.take(4).joinToString(" ") { "$it" }}); " +
                    "chat-style TTS must return format=wav"
            )
        }
        return bytes
    }

    // -------------------------------------------------------------------------------------------
    // 请求
    // -------------------------------------------------------------------------------------------

    private fun postJson(endpoint: String, payload: String): Request =
        Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .header("Content-Type", JSON_MEDIA_TYPE.toString())
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

    /**
     * 一次调用 + 状态码分流；本实现的所有响应都是 JSON，因此只提供文本读取。
     *
     * @throws CloudSpeechException.Network 连接失败/超时/DNS/TLS。
     * @throws CloudSpeechException 其余状态码由 [cloudSpeechFailure] 分类。
     */
    private fun executeText(request: Request, endpoint: String): String {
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
            // 不可解析的 URL 等：判据层已先拦住，这里兜底成网络类，不让 runtime 异常穿透 worker。
            throw CloudSpeechException.Network(endpoint, error)
        }
        response.use { result ->
            if (!result.isSuccessful) throw failureOf(result, endpoint)
            return runCatching { result.body?.string().orEmpty() }.getOrElse { error ->
                throw CloudSpeechException.ResponseParse(
                    endpoint,
                    "failed to read text body: ${error.javaClass.simpleName}: " +
                        error.message.orEmpty().take(160)
                )
            }
        }
    }

    private fun failureOf(response: Response, endpoint: String): CloudSpeechException {
        val status = response.code
        val bodyText = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
        val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
        return cloudSpeechFailure(
            endpoint = endpoint,
            statusCode = status,
            retryAfterSeconds = retryAfter,
            detail = errorDetailOf(bodyText),
            callKind = CALL_KIND_TEXT
        )
    }

    // -------------------------------------------------------------------------------------------
    // 响应
    // -------------------------------------------------------------------------------------------

    private fun parseJsonObject(endpoint: String, bodyText: String): JSONObject =
        runCatching { JSONObject(bodyText) }.getOrNull()
            ?: throw CloudSpeechException.ResponseParse(
                endpoint,
                "response body is not a JSON object (${bodyText.sanitized().take(160)})"
            )

    /**
     * 200 却带 `error` 对象：部分网关这样返回失败。不能当成功，也不能假装“没有文本”回落——
     * 那会把服务端的原因（例如额度用尽）静默丢掉。按协议不兼容记录，并把 `error.message` 透出。
     */
    private fun throwIfServerErrorEndedWith200(
        endpoint: String,
        json: JSONObject,
        bodyText: String
    ) {
        // 有些实现会带 `"error": null` 表示没有错误；那是成功响应，不能被误判成失败。
        if (!json.has("error") || json.isNull("error")) return
        val message = errorMessageOf(json)?.sanitized()
            ?: bodyText.sanitized().take(OkHttpCloudSpeechClient.MAX_DETAIL_CHARS)
        throw CloudSpeechException.ResponseParse(
            endpoint,
            "server returned an error object with HTTP 200: $message"
        )
    }

    /**
     * `choices[0].message`。
     *
     * `choices` 缺失/为空、`choices[0]` 不是对象、`message` 缺失都是**协议不兼容**，要报可排查的
     * 错误；只有“内容为空”是合法结果（服务端认为这段音频没有可识别的语音），由调用方回落。
     */
    private fun choicesMessage(
        json: JSONObject,
        endpoint: String,
        bodyText: String
    ): JSONObject {
        val choices = json.optJSONArray("choices")
        if (choices == null || choices.length() == 0) {
            throw CloudSpeechException.ResponseParse(
                endpoint,
                "response JSON has no choices[0] " +
                    "(empty or missing \"choices\"): ${bodyText.sanitized().take(160)}"
            )
        }
        val choice = choices.optJSONObject(0)
            ?: throw CloudSpeechException.ResponseParse(
                endpoint,
                "response choices[0] is not a JSON object: ${bodyText.sanitized().take(160)}"
            )
        return choice.optJSONObject("message")
            ?: throw CloudSpeechException.ResponseParse(
                endpoint,
                "response choices[0] has no message object: ${bodyText.sanitized().take(160)}"
            )
    }

    /**
     * `message.content` → 文本。
     *
     * 兼容三种服务端写法：字符串、内容块数组（`[{"type":"text","text":"…"}]`）、对象
     * （`{"text":"…"}`）。`content` 为 null / `JSONObject.NULL` / 空串时返回 `""`：这是“没识别
     * 出语音”的合法结果，不是异常（上层会据此回落到整段离线识别）。
     */
    private fun messageText(message: JSONObject): String =
        when (val content = message.opt("content")) {
            is String -> content.trim()
            is JSONArray -> buildString {
                for (index in 0 until content.length()) {
                    val part = content.optJSONObject(index)
                    val text = when {
                        part != null -> part.optString("text", "")
                        else -> content.optString(index, "")
                    }
                    append(text)
                }
            }.trim()

            is JSONObject -> content.optString("text", "").trim()
            else -> ""
        }

    /** `error.message`（`error` 也可能是字符串）；没有可读消息时返回 null。 */
    private fun errorMessageOf(json: JSONObject): String? =
        when (val error = json.opt("error")) {
            is String -> error.trim().ifBlank { null }
            is JSONObject -> error.optString("message", "").trim().ifBlank { null }
            else -> null
        }

    /**
     * 非 2xx 的 `detail`：优先结构化 `error.message`（例如音色清单），其次脱敏后的原始响应体。
     *
     * 服务端把可用音色直接列在 `error.message` 里，只透出原始 JSON 会让用户看不到那条关键信息；
     * 但完全没有 JSON 结构（HTML 登录页、纯文本）时仍保留原文摘要，便于排查。
     */
    private fun errorDetailOf(bodyText: String): String {
        val raw = bodyText.sanitized().take(OkHttpCloudSpeechClient.MAX_DETAIL_CHARS)
        // `error.message` 也必须脱敏：网关可能把收到的 Authorization 回显在 message 里，
        // 只对原始 JSON 脱敏会让这条“更可读”的分支反而把 Key 泄进日志与界面。
        val message = runCatching { JSONObject(bodyText) }.getOrNull()
            ?.let { errorMessageOf(it) }
            ?.sanitized()
        return (message ?: raw).take(OkHttpCloudSpeechClient.MAX_DETAIL_CHARS)
            .ifBlank { "<empty response body>" }
    }

    /**
     * base64 → 字节。
     *
     * 用 MIME 解码器：容忍换行/空白（部分网关会折行），但仍要求合法的 base64 字符集。
     * 兼容 `data:audio/wav;base64,<…>` 这种前缀写法（实测响应没有前缀，但这是常见变体）。
     */
    private fun decodeBase64Audio(data: String): ByteArray? {
        val payload = data.trim().let { value ->
            if (value.startsWith(DATA_URL_PREFIX, ignoreCase = true) && value.contains(',')) {
                value.substringAfter(',')
            } else {
                value
            }
        }
        if (payload.isBlank()) return null
        return runCatching { Base64.getMimeDecoder().decode(payload) }.getOrNull()
    }

    /**
     * 响应体摘要的脱敏与压平：单行、截断，且把可能回显的 Key 打码。
     *
     * 与音频接口风格同一条规则：网关可能在错误体里回显 `Authorization: Bearer sk-…`，
     * 直接透传会进日志和用户界面。
     */
    private fun String.sanitized(): String {
        val flattened = replace(Regex("\\s+"), " ").trim()
        if (apiKey.isBlank()) return flattened
        return flattened.replace(apiKey, OkHttpCloudSpeechClient.MASKED_CREDENTIAL)
    }

    internal companion object {

        /** 识别请求里音频内容块的 `type`。 */
        const val AUDIO_CONTENT_TYPE: String = "input_audio"

        /** 音频编码格式；对话接口风格接受 `wav`。 */
        const val AUDIO_FORMAT_WAV: String = "wav"

        /** 朗读请求的 `modalities` 取值；两个都要带，否则响应里没有音频。 */
        const val MODALITY_TEXT: String = "text"

        /** 朗读请求的 `modalities` 取值（音频）。 */
        const val MODALITY_AUDIO: String = "audio"

        /** 角色名：assistant 是 TTS 的硬约束（见类注释）。 */
        const val ROLE_USER: String = "user"

        /** 角色名：文本放进 assistant 消息里朗读。 */
        const val ROLE_ASSISTANT: String = "assistant"

        /**
         * 朗读请求的 user 消息；与已验证通过的请求逐字一致。
         *
         * 它是协议指令，不是界面文案，因此留在实现里，不进入 `:app` 的资源表。
         */
        const val TTS_INSTRUCTION: String = "请朗读下面这段话。"

        /** 请求体 Content-Type。 */
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private const val CALL_KIND_TEXT = "text"

        /** `data:` URL 前缀（解码前剥掉）。 */
        private const val DATA_URL_PREFIX = "data:"
    }
}
