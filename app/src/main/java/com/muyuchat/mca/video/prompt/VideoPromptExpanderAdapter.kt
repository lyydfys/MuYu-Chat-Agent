package com.muyuchat.mca.video.prompt

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatRequest
import com.muyuchat.core.engine.GenerateEvent
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.LocalChatExecutionContext
import com.muyuchat.core.engine.McaInferenceService
import com.muyuchat.core.engine.Role
import com.muyuchat.core.video.contract.VideoPromptExpandResult
import com.muyuchat.core.video.contract.VideoPromptExpanderPort
import com.muyuchat.mca.CloudApiConfig
import com.muyuchat.mca.CloudApiStore
import com.muyuchat.mca.CloudModelKind
import com.muyuchat.mca.OpenAiCompatibleChatProvider
import com.muyuchat.mca.facade.ChatExecutionFacade
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Reuses MCA's existing chat LLM infrastructure (loaded local model via [ChatExecutionFacade], or
 * configured cloud chat model via [OpenAiCompatibleChatProvider]) to expand brief video prompts.
 *
 * Never constructs a second inference runtime and never fabricates results when no chat model is
 * loaded or configured.
 */
internal class VideoPromptExpanderAdapter(
    private val isLocalModelLoaded: () -> Boolean,
    private val streamLocal: (ChatRequest, LocalChatExecutionContext) -> Flow<GenerateEvent>,
    private val resolveCloudConfig: () -> CloudApiConfig?,
    private val streamCloud: (CloudApiConfig, ChatRequest) -> Flow<GenerateEvent>,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : VideoPromptExpanderPort {

    constructor(
        engine: McaInferenceService,
        chatExecutionFacade: () -> ChatExecutionFacade,
        cloudApiStore: CloudApiStore,
        cloudChatProvider: OpenAiCompatibleChatProvider,
    ) : this(
        isLocalModelLoaded = { engine.stats.value.loaded },
        streamLocal = { request, context -> chatExecutionFacade().streamChat(request, context) },
        resolveCloudConfig = {
            cloudApiStore.loadModels()
                .firstOrNull { it.kind == CloudModelKind.CHAT }
                ?.toChatConfig()
                ?.takeIf { it.configured }
                ?: cloudApiStore.load().takeIf { it.configured }
        },
        streamCloud = { config, request -> cloudChatProvider.streamChat(config, request) },
    )

    override suspend fun expand(rawPrompt: String): VideoPromptExpandResult {
        val cleaned = rawPrompt.trim()
        if (cleaned.isEmpty()) {
            return VideoPromptExpandResult.Failed("请先输入简短的视频画面描述")
        }
        val request = buildExpandRequest(cleaned)
        return withContext(Dispatchers.IO) {
            if (isLocalModelLoaded()) {
                return@withContext collectExpansion(
                    providerLabel = "local",
                    flow = streamLocal(
                        request,
                        LocalChatExecutionContext(
                            requestId = "video-prompt-expand-${UUID.randomUUID()}",
                            includeDeviceClockContext = false,
                        ),
                    ),
                )
            }
            val cloudConfig = runCatching { resolveCloudConfig() }.getOrNull()
            if (cloudConfig != null && cloudConfig.configured) {
                return@withContext collectExpansion(
                    providerLabel = cloudConfig.safeDisplayName(),
                    flow = streamCloud(cloudConfig, request),
                )
            }
            VideoPromptExpandResult.Unavailable(UNAVAILABLE_REASON)
        }
    }

    private suspend fun collectExpansion(
        providerLabel: String,
        flow: Flow<GenerateEvent>,
    ): VideoPromptExpandResult {
        val buffer = StringBuilder()
        var streamError: String? = null
        val completed = try {
            withTimeoutOrNull(timeoutMs) {
                flow.collect { event ->
                    when (event) {
                        is GenerateEvent.Chunk -> {
                            if (event.text.isNotEmpty() && buffer.length < MAX_OUTPUT_CHARS) {
                                buffer.append(event.text)
                            }
                        }

                        is GenerateEvent.Error -> {
                            streamError = event.message.ifBlank { "对话模型扩写失败" }
                        }

                        is GenerateEvent.Done,
                        is GenerateEvent.Phase,
                        is GenerateEvent.Persist,
                        -> Unit
                    }
                }
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return VideoPromptExpandResult.Failed(
                failure.message?.takeIf { it.isNotBlank() } ?: "对话模型扩写异常",
            )
        }
        if (completed == null) {
            return VideoPromptExpandResult.Failed("提示词扩写超时，请稍后重试")
        }
        streamError?.let { err ->
            return VideoPromptExpandResult.Failed(err)
        }
        val normalized = normalizeExpandedPrompt(buffer.toString())
        if (normalized.isEmpty()) {
            return VideoPromptExpandResult.Failed("模型未返回有效扩写内容，请稍后重试")
        }
        return VideoPromptExpandResult.Expanded(
            prompt = normalized,
            providerLabel = providerLabel,
        )
    }

    internal companion object {
        const val DEFAULT_TIMEOUT_MS = 45_000L
        private const val MAX_OUTPUT_CHARS = 1_500
        const val UNAVAILABLE_REASON =
            "当前未加载本地对话模型，也未配置可用云端对话模型。请先在「模型」中加载本地模型或在「设置」中配置云端模型后再使用一键扩写。"

        private const val SYSTEM_PROMPT =
            "You are a video prompt director. Expand the user's short idea into ONE concise, " +
                "vivid single-shot video generation prompt with concrete camera movement, framing, " +
                "lighting, subject motion, and atmosphere. Keep it realistic for a 3-5 second continuous " +
                "shot (no multi-cut edits). Output ONLY the expanded prompt text with no quotes, " +
                "markdown, labels, or explanations."

        fun buildExpandRequest(rawPrompt: String): ChatRequest = ChatRequest(
            messages = listOf(
                ChatMessage(role = Role.SYSTEM, content = SYSTEM_PROMPT),
                ChatMessage(
                    role = Role.USER,
                    content = "Expand this video idea into a detailed single-shot video prompt:\n$rawPrompt",
                ),
            ),
            params = GenerationParams(
                temperature = 0.7f,
                topP = 0.9f,
                nPredict = 256,
            ),
            appendReasoningInstruction = false,
        )

        fun normalizeExpandedPrompt(raw: String): String =
            raw.replace(Regex("<think>[\\s\\S]*?</think>"), "")
                .trim()
                .removePrefix("\"")
                .removeSuffix("\"")
                .removePrefix("“")
                .removeSuffix("”")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(800)
    }
}
