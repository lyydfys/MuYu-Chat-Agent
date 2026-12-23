package com.muyuchat.core.engine

import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool
import org.json.JSONArray
import org.json.JSONObject

private const val AGENT_FUNCTIONS = "mcaAgentFunctions"

/** Only the trusted Agent request path can install declarations. Never accept them from advancedJson. */
internal fun JSONObject.attachAgentFunctions(request: ChatRequest, runtime: LocalChatRuntime, requestId: String) {
    remove(AGENT_FUNCTIONS)
    if (runtime != LocalChatRuntime.LITERT_LM || !requestId.startsWith("agent:") || request.tools.isEmpty()) return
    val definitions = JSONArray()
    request.tools.forEach {
        definitions.put(JSONObject().put("name", it.name).put("description", it.description)
            .put("parameters", JSONObject(it.parametersJson)))
    }
    if (definitions.toString().toByteArray().size <= 32 * 1024) put(AGENT_FUNCTIONS, definitions)
}

@OptIn(ExperimentalApi::class)
internal class LiteRtAgentTools(params: JSONObject) {
    private val names = linkedMapOf<String, String>()
    val providers: List<ToolProvider> = buildList {
        val definitions = params.optJSONArray(AGENT_FUNCTIONS) ?: return@buildList
        for (index in 0 until definitions.length()) {
            val definition = definitions.getJSONObject(index)
            val key = definition.getString("name")
            val alias = "mca_" + index + "_" + key.replace(Regex("[^A-Za-z0-9_]"), "_").take(48)
            names[alias] = key
            val json = JSONObject(definition.toString()).put("name", alias).toString()
            add(tool(object : OpenApiTool {
                override fun getToolDescriptionJsonString(): String = json
                override fun execute(paramsJsonString: String): String = error("Tool execution belongs to the Agent broker")
            }))
        }
    }

    private var call: String? = null
    private var invalid = false

    fun accept(calls: List<ToolCall>) {
        for (item in calls) {
            val key = names[item.name]
            if (call != null || key == null) {
                invalid = true
                continue
            }
            call = runCatching {
                JSONObject().put("protocol", "mca.agent.v1").put("kind", "tool")
                    .put("name", key).put("arguments", JSONObject(item.arguments)).toString()
            }.getOrElse { invalid = true; null }
        }
    }

    val status: String get() = when {
        invalid -> "ambiguous"
        call != null -> "native_call"
        else -> "text_only_turn"
    }

    /** Publish only after SDK Done. Ambiguous output must go through bounded protocol repair. */
    fun finish(text: String): String = when {
        invalid || (call != null && text.isNotBlank()) -> { invalid = true; "{}" }
        else -> call ?: text
    }
}
