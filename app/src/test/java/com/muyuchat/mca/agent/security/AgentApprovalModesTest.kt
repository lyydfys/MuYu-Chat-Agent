package com.muyuchat.mca.agent.security

import com.muyuchat.core.agent.contract.AgentToolSideEffect
import com.muyuchat.feature.settings.AgentApprovalPresetUi
import com.muyuchat.mca.AgentApprovalPolicyPresets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentApprovalModesTest {
    private val store = InMemoryAgentApprovalStore()
    private val broker = AgentPermissionBroker(store, approvalIdFactory = { "prompt-1" })

    private suspend fun decide(
        preset: AgentApprovalPresetUi,
        key: String,
        effect: AgentToolSideEffect,
        id: String,
        revoked: Boolean = false
    ): AgentPermissionDecision {
        val descriptor = AgentSecurityFixtures.descriptor(toolKey = key, sideEffect = effect)
        val frozen = AgentSecurityFixtures.freezePassthrough(
            descriptor, invocationId = id,
            networkDestinations = if (effect == AgentToolSideEffect.NETWORK) listOf("https://api.example.com") else emptyList()
        )
        val saved = ToolApprovalPolicyCodec.encode(AgentApprovalPolicyPresets.policyFor(preset))
        return broker.decide(
            AgentSecurityFixtures.candidate(frozen, descriptor), AgentSecurityFixtures.policy(),
            AgentSecurityFixtures.grant(revoked = revoked), 1_000_000L, ToolApprovalPolicyCodec.decode(saved)
        )
    }

    @Test fun assistedWritesRunWithoutPromptsButExternalActionsWait() = runBlocking {
        val mode = AgentApprovalPresetUi.ASK_MONEY_ONLY
        repeat(3) {
            val allowed = decide(mode, "workspace.write_text", AgentToolSideEffect.WORKSPACE_WRITE, "write-$it")
            assertEquals(AgentPermissionBasis.POLICY_ALLOW, (allowed as AgentPermissionDecision.AllowForTask).basis)
        }
        assertEquals(0, store.size())
        val external = decide(mode, "device.screen", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT, "screen")
        assertTrue(external is AgentPermissionDecision.NeedsApproval)
        assertEquals(1, store.size())
    }

    @Test fun fullAccessSurvivesRoundTripAndCanBeTurnedOff() = runBlocking {
        val full = AgentApprovalPresetUi.AUTONOMOUS
        val external = AgentToolSideEffect.EXTERNAL_SIDE_EFFECT
        repeat(3) {
            assertTrue(decide(full, "device.screen", external, "screen-$it") is AgentPermissionDecision.AllowForTask)
        }
        assertEquals(0, store.size())
        val cautious = decide(AgentApprovalPresetUi.CAUTIOUS, "device.screen", external, "screen-4")
        assertTrue(cautious is AgentPermissionDecision.NeedsApproval)
        assertEquals(1, store.size())
    }

    @Test fun fullAccessRespectsOfflineAndRevocation() = runBlocking {
        val full = AgentApprovalPresetUi.AUTONOMOUS
        assertTrue(decide(full, "http.get", AgentToolSideEffect.NETWORK, "net") is AgentPermissionDecision.Denied)
        val revoked = decide(full, "workspace.write_text", AgentToolSideEffect.WORKSPACE_WRITE, "write", true)
        assertTrue(revoked is AgentPermissionDecision.Denied)
        assertEquals(0, store.size())
    }
}
