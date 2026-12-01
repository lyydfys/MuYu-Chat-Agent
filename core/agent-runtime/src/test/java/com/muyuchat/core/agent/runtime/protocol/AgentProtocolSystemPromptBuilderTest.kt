package com.muyuchat.core.agent.runtime.protocol

import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.runtime.validation.AgentV1ToolSpecs
import com.muyuchat.core.agent.runtime.validation.SupportedToolSchemaValidator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentProtocolSystemPromptBuilderTest {

    private val descriptor = AgentV1ToolSpecs.descriptor(
        AgentV1ToolSpecs.WORKSPACE_READ_TEXT,
        SupportedToolSchemaValidator()
    )

    @Test
    fun nativePromptForbidsJsonEnvelopesAndDescribesFunctionCalling() {
        val prompt = AgentNativeSystemPromptBuilder().build(
            listOf(descriptor),
            policyVersion = 1,
            budgetSummaryJson = "{}",
            protocolMode = AgentProtocolMode.NATIVE
        )
        assertTrue(prompt.contains("NATIVE tool calls"))
        assertTrue(prompt.contains("Never print JSON control envelopes"))
        assertFalse("the native prompt must not teach the prompted envelope", prompt.contains("mca.agent.v1"))
        assertTrue(prompt.contains(descriptor.toolKey))
    }

    /**
     * 敏感操作要交还给人。
     *
     * 两个提示词构造器必须都说这件事：模型不知道该交回时，会去猜密码、跟验证码较劲，
     * 那既做不成事，又让用户觉得「我的手机在自己乱点」。
     */
    @Test
    fun bothPromptsTellTheModelToHandSensitiveStepsBackToTheUser() {
        val native = AgentNativeSystemPromptBuilder().build(
            listOf(descriptor),
            policyVersion = 1,
            budgetSummaryJson = "{}",
            protocolMode = AgentProtocolMode.NATIVE
        )
        val prompted = AgentProtocolSystemPromptBuilder().build(
            listOf(descriptor),
            policyVersion = 1,
            budgetSummaryJson = "{}",
            protocolMode = AgentProtocolMode.PROMPTED_V1
        )
        listOf("native" to native, "prompted" to prompted).forEach { (label, prompt) ->
            val lowered = prompt.lowercase()
            assertTrue(
                "$label prompt must tell the model to hand sign-in back to the user",
                lowered.contains("sign-in") || lowered.contains("sign in")
            )
            assertTrue(
                "$label prompt must forbid typing secrets",
                lowered.contains("never type") || lowered.contains("do not type")
            )
        }
    }

    @Test
    fun dispatcherSelectsPromptedForPromptedRuns() {
        val prompt = AgentProtocolSystemPromptBuilder().build(
            listOf(descriptor),
            policyVersion = 1,
            budgetSummaryJson = "{}",
            protocolMode = AgentProtocolMode.PROMPTED_V1
        )
        assertTrue(prompt.contains("mca.agent.v1"))
        assertFalse(prompt.contains("NATIVE tool calls"))
    }
}
