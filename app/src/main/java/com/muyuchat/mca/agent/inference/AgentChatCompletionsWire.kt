package com.muyuchat.mca.agent.inference

import com.muyuchat.core.agent.contract.AgentErrorCodes
import com.muyuchat.core.agent.contract.AgentModelUsage
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.core.engine.ChatRequest
import com.muyuchat.mca.CloudApiConfig
import com.muyuchat.mca.addCloudApiKeyHeaders
import com.muyuchat.mca.agent.inference.BoundedSseReader.Companion.MAX_ATTEMPT_CHARS
import com.muyuchat.mca.agent.inference.BoundedSseReader.Companion.MAX_SSE_EVENT_CHARS
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Prompted wire for OpenAI-compatible `chat/completions` (typed adapter for OPENAI_COMPATIBLE).
 *
 * The Agent prompt already carries the whole transcript and tool catalog, so this wire sends no
 * tool declarations and no native call items: the assistant message is the prompted envelope that
 * [promptedToolText] and the prompted loop decode. Strict terminal rules match the Responses
 * adapter: success requires `[DONE]` or a chunk that states `finish_reason`; a truncated
 * (`length`) or filtered turn is a typed failure, and EOF before a terminal is never success. An
 * idle provider stream fails at the same bounded window as the Responses transport.
 */
internal class OpenAiChatCompletionsBoundedTransport(
    client: OkHttpClient,
    private val idleTimeoutMillis: Long = DEFAULT_CLOUD_STREAM_IDLE_TIMEOUT_MILLIS
) : AgentCloudStreamTransport {
    private val streamClient: OkHttpClient = client.withStreamIdleTimeout(idleTimeoutMillis)

    override suspend fun stream(
        request: AgentCloudStreamRequest,
        onCall: (AgentCloudCallHandle) -> Unit,
        onVisibleDelta: (String) -> Unit
    ): AgentCloudStreamTerminal = withContext(Dispatchers.IO) {
        val call = streamClient.newCall(
            agentChatCompletionsHttpRequest(
                config = request.config,
                chatRequest = request.chatRequest,
                promptedJson = request.promptedJson
            )
        )
        onCall(AgentCloudCallHandle { call.cancel() })
        try {
            call.execute().use { response ->
                // 诊断第一层：请求真的发出去了吗？服务端回的是什么？
                // 有了这一行，"EofBeforeTerminal" 才能被区分为
                //   (a) 根本没拿到 2xx / 200，
                //   (b) 拿到了但内容类型不是事件流，
                //   (c) 确实是流本身没有终态。
                android.util.Log.w(
                    "MCA-CLOUD",
                    "http response: code=" + response.code +
                        " contentType=" + response.header("Content-Type") +
                        " transfer=" + response.header("Transfer-Encoding") +
                        " url=" + response.request.url.host + response.request.url.encodedPath
                )
                val body = response.body
                    ?: return@withContext AgentCloudStreamTerminal.Failed(
                        AgentErrorCodes.MODEL_TERMINAL_UNVERIFIED,
                        "云端 chat/completions 接口没有返回内容。"
                    )
                if (!response.isSuccessful) {
                    val errorText = runCatching {
                        BoundedSseReader(
                            body.charStream().buffered(),
                            MAX_SSE_EVENT_CHARS,
                            MAX_ATTEMPT_CHARS
                        ).readAllBounded()
                    }.getOrDefault("")
                    return@withContext AgentCloudStreamTerminal.Failed(
                        AgentErrorCodes.MODEL_PROTOCOL_ERROR,
                        "云端 chat/completions 接口错误 ${response.code}: ${errorText.take(200)}",
                        AgentRetryability.AFTER_USER_ACTION
                    )
                }
                val reader = BoundedSseReader(
                    body.charStream().buffered(),
                    request.maxSseEventChars,
                    request.maxAttemptChars
                )
                val decoder = AgentChatCompletionsStreamDecoder()
                if (!request.config.streaming) {
                    val fullJson = try {
                        reader.readAllBounded()
                    } catch (limit: AgentStreamLimitExceeded) {
                        return@withContext AgentCloudStreamTerminal.Failed(
                            AgentErrorCodes.MODEL_PROTOCOL_ERROR,
                            limit.message ?: "云端响应超过 Agent 接收上限。",
                            AgentRetryability.NEVER
                        )
                    }
                    decoder.accept(AgentSseEvent("", fullJson))
                    decoder.drainVisible(onVisibleDelta)
                    return@withContext decoder.terminal()
                }
                // 诊断：数出实际读到的 SSE 帧数，并留下最后一帧的头部。
                //
                // 这个数字决定 `EofBeforeTerminal` 的两种完全不同的含义：
                //   - 读到很多帧却没有终态 -> 解析/判据问题；
                //   - 几乎没读到帧        -> 连接被提前关闭（Accept 头 / 压缩 / HTTP 版本）。
                var framesRead = 0
                var lastFrameHead = ""
                try {
                    while (!decoder.finished) {
                        currentCoroutineContext().ensureActive()
                        val event = reader.nextEvent() ?: break
                        framesRead++
                        if (event.data.length > 0) lastFrameHead = event.data.take(80)
                        decoder.accept(event)
                        decoder.drainVisible(onVisibleDelta)
                    }
                } catch (limit: AgentStreamLimitExceeded) {
                    return@withContext AgentCloudStreamTerminal.Failed(
                        AgentErrorCodes.MODEL_PROTOCOL_ERROR,
                        limit.message ?: "云端响应超过 Agent 接收上限。",
                        AgentRetryability.NEVER
                    )
                } finally {
                    // 放在 finally 里：本轮之前把它写在 try 末尾，结果连一条都没打出来——
                    // 说明这条路径是经由**异常/取消**离开循环的（`ensureActive` 或上游取消），
                    // 正常退出那条分支根本没走到。帧数是区分"读不到数据"与"判据不对"的唯一依据，
                    // 所以它必须在任何退出路径上都可见。
                    android.util.Log.w(
                        "MCA-CLOUD",
                        "sse framesRead=" + framesRead + " lastFrame=[" + lastFrameHead + "]"
                    )
                }
                decoder.terminal()
            }
        } catch (timeout: java.net.SocketTimeoutException) {
            if (call.isCanceled()) {
                AgentCloudStreamTerminal.Cancelled
            } else {
                AgentCloudStreamTerminal.Failed(
                    AgentErrorCodes.MODEL_TERMINAL_UNVERIFIED,
                    "云端 chat/completions 在 ${idleTimeoutMillis / 1000} 秒内没有发送任何数据，未取得终止事件。",
                    AgentRetryability.SAFE_RETRY
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IOException) {
            if (call.isCanceled()) {
                AgentCloudStreamTerminal.Cancelled
            } else {
                // 这里原本把**网络 IO 异常**伪装成 `EofBeforeTerminal("")`，两者排查方向完全不同：
                //   - EofBeforeTerminal：怀疑服务端不守 SSE 约定（没发 [DONE] / finish_reason）；
                //   - IOException      ：怀疑连接被中途掐断（TLS / 代理 / 网关限流 / 读超时）。
                // 2026-11-13 在自建网关上连续三次看到 `EofBeforeTerminal`，日志里没有任何异常类型，
                // 于是排查一直偏向"服务端不守约定"这个方向。现在把它显式记录下来。
                android.util.Log.w(
                    "MCA-CLOUD",
                    "chat-completions stream IOException: " + failure.javaClass.simpleName +
                        " msg=" + (failure.message ?: "null").take(160)
                )
                AgentCloudStreamTerminal.Failed(
                    AgentErrorCodes.MODEL_TERMINAL_UNVERIFIED,
                    "云端事件流读取中断（" + failure.javaClass.simpleName + "）。",
                    AgentRetryability.SAFE_RETRY
                )
            }
        }
    }
}

/**
 * Accumulates one chat/completions SSE stream into exactly one terminal.
 *
 * Only `delta.content` reaches the prompted decoder; reasoning channels are ignored by contract.
 * A chunk that cannot be parsed is skipped: the prompted envelope is the single authority on what
 * the turn means, and providers legitimately interleave keep-alive frames.
 */
internal class AgentChatCompletionsStreamDecoder {
    private val visible = StringBuilder()
    private var emittedChars = 0

    /**
     * 仅用于诊断：累计 `reasoning_content` 的字符数。
     *
     * 推理型模型（DeepSeek-R1 系、Qwen thinking 等）**先把内容放进 `reasoning_content`**，
     * 之后才写 `content`。2026-11-13 实测一个自建网关上的 `deepseek-v4.1-flash`：
     * 前 30+ 个 chunk 全是 `delta: {}` 或 `reasoning_content`，`content` 只在末尾出现一次。
     * 若只看 `content`，这条流看起来"几乎没有数据"，很容易被误判成空响应或断流。
     */
    private var reasoningChars = 0
    private var usage: AgentModelUsage? = null
    private var finishReason: String? = null
    private var failure: AgentCloudStreamTerminal.Failed? = null
    private var sawDone = false

    /** True once no further input can change the terminal. */
    val finished: Boolean
        get() = sawDone || failure != null

    fun accept(event: AgentSseEvent) {
        if (finished) return
        val data = event.data.trim()
        if (data.isEmpty()) return
        if (data == "[DONE]") {
            sawDone = true
            return
        }
        val root = runCatching { JSONObject(data) }.getOrNull() ?: return
        root.optJSONObject("error")?.let { error ->
            failure = AgentCloudStreamTerminal.Failed(
                AgentErrorCodes.MODEL_PROTOCOL_ERROR,
                (error.optString("message").ifBlank { "云端返回错误" }).take(200),
                AgentRetryability.SAFE_RETRY
            )
            return
        }
        usage = parseUsage(root.optJSONObject("usage")) ?: usage
        val choice = root.optJSONArray("choices")?.optJSONObject(0) ?: return
        val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message")
        val text = delta?.opt("content")
        if (text is String && text.isNotEmpty()) visible.append(text)
        // 诊断：把 reasoning 的长度记下来，用于区分"模型只思考没作答"与"模型没回话"。
        val reasoning = delta?.opt("reasoning_content")
        if (reasoning is String && reasoning.isNotEmpty()) reasoningChars += reasoning.length
        choice.optString("finish_reason").takeIf { it.isNotBlank() }?.let { reason ->
            finishReason = reason
            // 一到终态就把两路内容量记录下来：这是"模型到底回了什么"的唯一直接证据。
            android.util.Log.w(
                "MCA-CLOUD",
                "sse terminal: finish=" + reason + " contentChars=" + visible.length +
                    " reasoningChars=" + reasoningChars
            )
        }
    }

    /** Hands each newly appended character to the sink exactly once. */
    fun drainVisible(onVisibleDelta: (String) -> Unit) {
        if (visible.length <= emittedChars) return
        val delta = visible.substring(emittedChars)
        emittedChars = visible.length
        if (delta.isNotEmpty()) onVisibleDelta(delta)
    }

    fun terminal(): AgentCloudStreamTerminal {
        failure?.let { return it }
        val text = visible.toString()
        return when {
            finishReason == "length" -> AgentCloudStreamTerminal.Failed(
                AgentErrorCodes.MODEL_TERMINAL_UNVERIFIED,
                "云端回答被长度上限截断，不授权后续动作。",
                AgentRetryability.SAFE_RETRY
            )

            finishReason == "content_filter" -> AgentCloudStreamTerminal.Failed(
                AgentErrorCodes.MODEL_TERMINAL_UNVERIFIED,
                "云端回答被内容策略中断。",
                AgentRetryability.AFTER_USER_ACTION
            )

            finishReason != null || sawDone -> AgentCloudStreamTerminal.Completed(text, usage)

            else -> AgentCloudStreamTerminal.EofBeforeTerminal(text)
        }
    }

    private fun parseUsage(raw: JSONObject?): AgentModelUsage? {
        if (raw == null) return null
        val input = raw.optInt("prompt_tokens", -1).takeIf { it >= 0 }
        val output = raw.optInt("completion_tokens", -1).takeIf { it >= 0 }
        if (input == null && output == null) return null
        return AgentModelUsage(
            inputTokens = input,
            outputTokens = output,
            estimated = input == null || output == null
        )
    }
}

/**
 * Exact chat/completions request for one Agent attempt.
 *
 * `stream` and `include_usage` are unconditional: this wire only exists for the streaming Agent
 * path, and usage must arrive on the same terminal. [promptedJson] asks for a JSON object because
 * the prompted envelope is exactly one root object.
 */
internal fun agentChatCompletionsHttpRequest(
    config: CloudApiConfig,
    chatRequest: ChatRequest,
    promptedJson: Boolean
): Request {
    val params = chatRequest.params
    val hasImages = chatRequest.messages.any { it.imageAttachments.isNotEmpty() }
    val body = JSONObject()
        .put("model", config.chatModel.trim())
        // 有图片附件时才切到多模态编码。
        //
        // 这里原本写死 `multimodal = false`，而 `messagesJson` 在该模式下**直接忽略
        // imageAttachments** —— 于是 Agent 的视觉永远不生效：截图明明产出了附件，
        // 到这一行被静默丢掉，模型只能读文字层，并对屏幕内容凭空作答
        // （真机实测：一张白底截图，它答"深色主题"）。
        // 用"确有附件才开"而不是无条件 true：没有附件时输出与改动前完全一致。
        .put(
            "messages",
            org.json.JSONArray(
                chatRequest.messagesJson(
                    multimodal = hasImages,
                    // 有图时不带 `id`/`created_at`：网关见到这两个非标准字段会把图片部件丢掉
                    // （真机二分：同一张图带字段答"深色"，不带字段答"浅色"）。
                    includeMetadata = !hasImages
                )
            )
        )
        .put("stream", config.streaming)
        .also { root ->
            if (config.streaming) {
                root.put("stream_options", JSONObject().put("include_usage", true))
            }
        }
        .put("temperature", params.temperature.toDouble())
        .put("top_p", params.topP.toDouble())
        .put("max_tokens", params.effectiveNPredict().coerceIn(1, 32768))
        .also { root ->
            // 不再强制 `response_format`：它只是**加固**，不是 PROMPTED_V1 的前提。
            // 信封的约束由系统提示词（"EXACTLY ONE complete JSON object"）与
            // `PromptedV1Decoder` 的严格校验共同保证；`promptedJson` 仍保留在签名里，
            // 因为它同时决定 SSE 与超时的处理方式。
            //
            // 2026-11-13 实测：自建 OpenAI 兼容网关对 `response_format` 直接返回 **HTTP 400**，
            // 于是每个 attempt 都 `terminal=FAILED`——看起来像"模型不会写信封"，
            // 实际是请求在协议层就被拒。同一网关上 `stream` / `tools` / `system+user`
            // 全部正常，**只有这一个字段导致 400**。
            if (params.stopWords.isNotEmpty()) {
                root.put("stop", org.json.JSONArray(params.stopWords))
            }
        }
    return Request.Builder()
        .url(agentChatCompletionsUrl(config.baseUrl))
        .addHeader("Accept", if (config.streaming) "text/event-stream" else "application/json")
        .addCloudApiKeyHeaders(config)
        .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
        .build()
}

internal fun agentChatCompletionsUrl(baseUrl: String): String {
    val base = baseUrl.trim().trimEnd('/')
    if (base.endsWith("/chat/completions")) return base
    // 兼容"只填了主机"的 Base URL。
    //
    // 2026-11-13 实测：把 Base URL 填成 `https://mac-api.xyz`（缺 `/v1`）时，
    // 请求会落到 `https://mac-api.xyz/chat/completions`，而该路径返回的是
    // **`text/html`**（一个普通网页），不是 `text/event-stream`。
    // 于是 SSE 解码器读到 4 个「帧」却拿不到 `[DONE]`/`finish_reason`，
    // 最终表现为 `EofBeforeTerminal` —— 与"服务端不守 SSE 约定"的排查方向完全不同。
    //
    // 绝大多数 OpenAI 兼容网关的聊天端点都在 `/v1/chat/completions`，
    // 所以这里在**缺少 `/v1` 时补上**；已经带 `/v1`（或自定义前缀）的照旧拼接，
    // 不改变既有行为（`AgentChatCompletionsWireTest` 的既有断言全部保持）。
    val needsV1 = !base.substringAfter("://").contains("/v1")
    val withVersion = if (needsV1) "$base/v1" else base
    return "$withVersion/chat/completions"
}

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
