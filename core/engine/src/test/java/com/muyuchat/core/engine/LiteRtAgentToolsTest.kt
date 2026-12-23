package com.muyuchat.core.engine

import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ToolCall
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalApi::class)
class LiteRtAgentToolsTest {
    private val request = ChatRequest(
        messages = listOf(ChatMessage(Role.USER, "test")),
        tools = listOf(ChatToolDefinition("workspace.list", "List", """{"type":"object"}"""))
    )

    private fun params(id: String = "agent:run:0:1") = JSONObject().apply {
        put("mcaAgentFunctions", "untrusted")
        attachAgentFunctions(request, LocalChatRuntime.LITERT_LM, id)
    }

    @Test fun ordinaryChatCannotInjectFunctions() {
        assertFalse(params("chat").has("mcaAgentFunctions"))
    }

    @Test fun sdkCallMapsBackOnlyAfterCompletion() {
        val bridge = LiteRtAgentTools(params())
        assertEquals(1, bridge.providers.size)
        bridge.accept(listOf(ToolCall("mca_0_workspace_list", mapOf("path" to "inputs"))))
        val result = JSONObject(bridge.finish(""))
        assertEquals("workspace.list", result.getString("name"))
        assertEquals("inputs", result.getJSONObject("arguments").getString("path"))
        assertEquals("native_call", bridge.status)
    }

    @Test fun mixedUnknownAndRepeatedCallsNeverExecute() {
        val call = ToolCall("mca_0_workspace_list", emptyMap())
        val bridge = LiteRtAgentTools(params())
        bridge.accept(listOf(call))
        assertEquals("{}", bridge.finish("explanation"))
        val repeated = LiteRtAgentTools(params())
        repeated.accept(listOf(call, call))
        assertEquals("{}", repeated.finish(""))
        val unknown = LiteRtAgentTools(params())
        unknown.accept(listOf(ToolCall("x", emptyMap())))
        assertEquals("{}", unknown.finish(""))
    }
}
