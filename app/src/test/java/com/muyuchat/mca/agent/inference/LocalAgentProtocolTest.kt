package com.muyuchat.mca.agent.inference

import com.muyuchat.core.agent.contract.*
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.LocalChatRuntime
import com.muyuchat.mca.agent.data.AgentLocalImages
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalAgentProtocolTest {
    @get:Rule val files = TemporaryFolder()
    private val lite = agentRequest(
        binding = modelBinding("fp", "Gemma4", LocalChatRuntime.LITERT_LM.backendId),
        messages = listOf(AgentModelMessage("m", AgentTranscriptRole.USER, "列出文件")),
        tools = listOf(AgentToolDescriptor(
            toolKey = "workspace.list", version = "1", displayName = "列表", description = "List",
            schemaJson = """{"type":"object"}""", schemaHash = "a".repeat(64),
            sideEffect = AgentToolSideEffect.READ_ONLY, dataClass = AgentDataClass.PRIVATE
        ))
    )

    @Test fun firstTurnOnly() {
        val chat = mapAgentRequestToChatRequest(lite, GenerationParams())
        assertEquals("workspace.list", chat.tools.single().name)
        assertTrue(liteRtAgentDeclarations(lite.copy(attempt = attempt(ordinal = 2))).isEmpty())
        assertTrue(liteRtAgentDeclarations(lite.copy(binding = modelBinding("fp"))).isEmpty())
    }

    @Test fun fencedFinalOnly() {
        val final = """{"protocol":"mca.agent.v1","kind":"final","text":"ok","artifactIds":[]}"""
        val gemma = lite.copy(binding = modelBinding("fp", "gemma4"))
        fun fence(body: String) = "```json\r\n$body\r\n```"
        assertEquals(final, normalizeLocalAgentReply(gemma, fence(final)))
        val call = fence("""{"kind":"tool","name":"workspace.list","arguments":{}}""")
        assertEquals(call, normalizeLocalAgentReply(lite, call))
        assertEquals(fence(final), normalizeLocalAgentReply(lite.copy(binding = modelBinding("fp")), fence(final)))
    }

    @Test fun missingImageCannotBecomeTextOnly() {
        val store = AgentLocalImages(files.root)
        val source = files.newFile().apply { writeText("image") }
        store.save("ws", "task", listOf(source))
        val images = store.read("ws", "task")
        val chat = mapAgentRequestToChatRequest(lite, GenerationParams(), userImages = images)
        assertEquals(images, chat.messages.last().imageAttachments)
        assertTrue(File(images.single().uriString).delete())
        assertThrows(IllegalArgumentException::class.java) { store.read("ws", "task") }
    }
}
