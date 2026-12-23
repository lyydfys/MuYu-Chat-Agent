package com.muyuchat.mca.agent.inference

import com.muyuchat.core.agent.contract.AgentMessageAttachmentRef
import com.muyuchat.core.agent.contract.AgentModelMessage
import com.muyuchat.core.agent.contract.AgentTranscriptRole
import com.muyuchat.core.engine.GenerationParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 消息里的图片引用必须真的到达引擎。
 *
 * ## 为什么需要这条测试
 *
 * 视觉能力的链路曾经断在**两处**（R250 核实）：
 *
 * | 层 | 状态 |
 * | --- | --- |
 * | `ChatMessage.imageAttachments`（引擎契约） | ✅ 本来就有 |
 * | `LocalVisionInputPreparer`（实际处理：上限/去重/预处理/预算回收） | ✅ 本来就有 |
 * | `MNN` / `LLAMA_CPP` + `libmtmd` + `Qwen3-VL-4B`（原生多模态） | ✅ 已在 APK 里 |
 * | **`AgentModelMessage` 带图片字段** | ❌ 缺（R251 补上） |
 * | **`mapAgentRequestToChatRequest` 传递附件** | ❌ 缺（R251 补上） |
 *
 * 也就是"四层里三层已就绪，断在中间"。这条测试钉住补上的那两处，
 * 同时保证**空附件时行为完全不变**（既有工具行/文本行不受影响）。
 */
class AgentImageAttachmentMappingTest {

    private val sampling = GenerationParams()

    @Test
    fun `attachment refs reach the engine message`() {
        val request = agentRequest(
            binding = modelBinding("fp-1"),
            messages = listOf(
                AgentModelMessage(
                    messageId = "m-shot",
                    role = AgentTranscriptRole.USER,
                    content = "screenshot result",
                    attachments = listOf(
                        AgentMessageAttachmentRef(artifactId = "artifact-shot-1", mediaType = "image/png")
                    )
                )
            )
        )
        val chat = mapAgentRequestToChatRequest(request, sampling)
        // SYSTEM 一条 + 会话消息一条
        val user = chat.messages.last { it.role.name == "USER" }
        assertEquals("the ref must be carried as one attachment", 1, user.imageAttachments.size)
        assertEquals("artifact-shot-1", user.imageAttachments.single().name)
        assertEquals("image/png", user.imageAttachments.single().mimeType)
        // 引用形态：不内联 base64（内联一张图会吃掉一半工具结果预算）
        assertTrue(
            "an artifact ref must not inline pixel data",
            user.imageAttachments.single().dataBase64.isBlank()
        )
    }

    @Test
    fun `messages without attachments are unchanged`() {
        val request = agentRequest(
            binding = modelBinding("fp-2"),
            messages = listOf(
                AgentModelMessage("m-1", AgentTranscriptRole.USER, "hello"),
                AgentModelMessage("m-2", AgentTranscriptRole.ASSISTANT, "hi")
            )
        )
        val chat = mapAgentRequestToChatRequest(request, sampling)
        chat.messages.forEach { message ->
            assertTrue(
                "no attachment must appear when the source has none",
                message.imageAttachments.isEmpty()
            )
        }
    }

    @Test
    fun `several refs on one message are all carried, in order`() {
        val request = agentRequest(
            binding = modelBinding("fp-3"),
            messages = listOf(
                AgentModelMessage(
                    messageId = "m-multi",
                    role = AgentTranscriptRole.USER,
                    content = "two screenshots",
                    attachments = listOf(
                        AgentMessageAttachmentRef("artifact-a", "image/png"),
                        AgentMessageAttachmentRef("artifact-b", "image/jpeg")
                    )
                )
            )
        )
        val chat = mapAgentRequestToChatRequest(request, sampling)
        val user = chat.messages.last { it.role.name == "USER" }
        assertEquals(listOf("artifact-a", "artifact-b"), user.imageAttachments.map { it.name })
        assertEquals(listOf("image/png", "image/jpeg"), user.imageAttachments.map { it.mimeType })
    }

    @Test
    fun `local multi-step inline screenshots retain only the latest step image`() {
        val dataUrl1 = "data:image/jpeg;base64,AAAA"
        val dataUrl2 = "data:image/jpeg;base64,BBBB"
        val request = agentRequest(
            binding = modelBinding("fp-local", modelId = "qwen3-vl-4b", runtime = "mnn_cpu"),
            messages = listOf(
                AgentModelMessage(
                    messageId = "m-shot-1",
                    role = AgentTranscriptRole.USER,
                    content = """{"text":"step1","imageDataUrl":"$dataUrl1"}"""
                ),
                AgentModelMessage(
                    messageId = "m-reply-1",
                    role = AgentTranscriptRole.ASSISTANT,
                    content = """{"protocol":"mca.agent.v1","kind":"tool","name":"device.screen","arguments":{"action":"screenshot"}}"""
                ),
                AgentModelMessage(
                    messageId = "m-shot-2",
                    role = AgentTranscriptRole.USER,
                    content = """{"text":"step2","imageDataUrl":"$dataUrl2"}"""
                )
            )
        )

        val chat = mapAgentRequestToChatRequest(request, sampling)
        val firstShot = chat.messages.first { it.id == "m-shot-1" }
        val secondShot = chat.messages.first { it.id == "m-shot-2" }

        assertTrue("older local screenshot must be stripped", firstShot.imageAttachments.isEmpty())
        assertTrue(!firstShot.content.contains("base64,"))
        assertTrue(firstShot.content.contains("\"staleScreenshotOmitted\":true"))
        assertEquals(1, secondShot.imageAttachments.size)
        assertEquals(dataUrl2, secondShot.imageAttachments.single().dataBase64)
        assertTrue(secondShot.content.contains("\"imageAttached\":true"))
    }

    @Test
    fun `cloud multi-step inline screenshots retain up to two recent images`() {
        val dataUrl1 = "data:image/jpeg;base64,AAAA"
        val dataUrl2 = "data:image/jpeg;base64,BBBB"
        val dataUrl3 = "data:image/jpeg;base64,CCCC"
        val request = agentRequest(
            binding = com.muyuchat.core.agent.contract.AgentModelBinding(
                providerId = "cloud:rec-1",
                modelId = "gpt-4o",
                runtime = "CLOUD_OPENAI_COMPATIBLE",
                assetFingerprint = "fp-cloud",
                protocolMode = com.muyuchat.core.agent.contract.AgentProtocolMode.PROMPTED_V1,
                modelDisplayName = "GPT-4o"
            ),
            messages = listOf(
                AgentModelMessage("m-1", AgentTranscriptRole.USER, """{"text":"s1","imageDataUrl":"$dataUrl1"}"""),
                AgentModelMessage("m-2", AgentTranscriptRole.USER, """{"text":"s2","imageDataUrl":"$dataUrl2"}"""),
                AgentModelMessage("m-3", AgentTranscriptRole.USER, """{"text":"s3","imageDataUrl":"$dataUrl3"}""")
            )
        )

        val chat = mapAgentRequestToChatRequest(request, sampling)
        assertTrue(chat.messages.first { it.id == "m-1" }.imageAttachments.isEmpty())
        assertEquals(1, chat.messages.first { it.id == "m-2" }.imageAttachments.size)
        assertEquals(1, chat.messages.first { it.id == "m-3" }.imageAttachments.size)
    }
}
