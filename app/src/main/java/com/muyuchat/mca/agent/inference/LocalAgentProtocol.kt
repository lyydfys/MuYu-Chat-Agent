package com.muyuchat.mca.agent.inference

import com.muyuchat.core.agent.contract.AgentModelRequest
import com.muyuchat.core.agent.runtime.AgentJsonParseResult
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.protocol.StrictAgentJsonCodec
import com.muyuchat.core.engine.ChatToolDefinition
import com.muyuchat.core.engine.LocalChatRuntime

private fun AgentModelRequest.isLiteRt() = binding.runtime == LocalChatRuntime.LITERT_LM.backendId

private fun AgentModelRequest.isGemma() = sequenceOf(binding.modelId, binding.modelDisplayName)
    .any { it.contains("gemma", ignoreCase = true) }

/** Only try the SDK on the initial turn. Observations/repairs use the paired MCA transcript. */
internal fun liteRtAgentDeclarations(request: AgentModelRequest): List<ChatToolDefinition> {
    if (!request.isLiteRt() || request.attempt.stepIndex != 0 || request.attempt.ordinal != 1 ||
        request.conversationalMessages.size != 1) return emptyList()
    return request.tools.take(8).map {
        ChatToolDefinition(it.toolKey, it.toolKey + " " + it.description.take(150), it.schemaJson)
    }
}

internal fun localAgentPrompt(request: AgentModelRequest): String {
    val gemma = request.isGemma()
    if (!gemma && !request.isLiteRt()) return request.systemPrompt
    return buildString {
        append(request.systemPrompt)
        if (liteRtAgentDeclarations(request).isNotEmpty()) {
            append("\n若提供原生函数，可直接调用一个，不要混入正文。未提供时用上方 TOOL 格式。")
        }
        if (gemma) append("\n不要输出 <tool_call>、思考标签或代码围栏。收到工具结果后再回答，最终只发 FINAL 对象。")
        if (request.attempt.stepIndex > 0) append("\n若上轮格式错误，请根据 protocol_error 更正，勿重复已成功的动作。")
    }
}

/** Normalize only a complete, unambiguous, non-executable final answer. Tool calls stay strict. */
internal fun normalizeLocalAgentReply(request: AgentModelRequest, raw: String): String {
    if (!request.isLiteRt() && !request.isGemma()) return raw
    val text = raw.trim().replace("\r\n", "\n")
    if (!text.startsWith("```json\n") || !text.endsWith("\n```")) return raw
    val json = text.removePrefix("```json\n").removeSuffix("\n```").trim()
    val parsed = StrictAgentJsonCodec().parse(json) as? AgentJsonParseResult.Parsed ?: return raw
    val root = parsed.value as? AgentJsonValue.Obj ?: return raw
    return if (root.fields.singleOrNull { it.first == "kind" }?.second == AgentJsonValue.Str("final")) json else raw
}
