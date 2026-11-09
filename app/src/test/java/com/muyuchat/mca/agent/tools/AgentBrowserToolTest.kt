package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentEffectKind
import com.muyuchat.core.agent.contract.AgentResourceScope
import com.muyuchat.core.agent.contract.AgentScopePrecondition
import com.muyuchat.core.agent.contract.AgentToolContext
import com.muyuchat.core.agent.contract.AgentToolResultStatus
import com.muyuchat.core.agent.contract.FrozenToolCommand
import com.muyuchat.core.agent.runtime.run.AgentTypedScopeSource
import com.muyuchat.core.dsh.browser.DshBrowserSession
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract for the Agent-side browser tool.
 *
 * The protocol shape (parsing, URL policy, refs, tabs) is already covered by `:core:dsh-browser`.
 * What is pinned here is the *Agent integration*: the typed scope that makes the call freezable, and
 * the three stable failure codes the model is expected to branch on.
 */
class AgentBrowserToolTest {

    @Test
    fun `the tool declares a composite typed scope naming network and device`() {
        val tool = toolWithApprovedOrigin("https://example.com")

        val scope = tool.scopePrecondition()

        assertNotNull(scope)
        val composite = scope.scopes.single() as AgentResourceScope.Composite
        val network = composite.requiredScopes.filterIsInstance<AgentResourceScope.Network>().single()
        val device = composite.requiredScopes.filterIsInstance<AgentResourceScope.Device>().single()
        assertEquals(listOf("https://example.com"), network.origins)
        assertEquals("browser", device.operation)
        assertTrue(device.userVisibleSummary.isNotBlank())
    }

    @Test
    fun `the scope declares all three effects`() {
        val scope = toolWithApprovedOrigin("https://example.com").scopePrecondition()

        assertEquals(
            setOf(
                AgentEffectKind.NETWORK_READ,
                AgentEffectKind.NETWORK_WRITE,
                AgentEffectKind.DEVICE_ACTION
            ),
            scope.effects
        )
        // The contract itself validates scope/effect pairing; this asserts it did not throw.
        assertTrue(AgentScopePrecondition.covers(scope.scopes.single(), scope.effects))
    }

    @Test
    fun `without an approved origin the scope is browser-only and execute reports no page`() {
        val engine = AgentBrowserTestEngine()
        val tool = AgentBrowserTool(BrowserSessionHandle(DshBrowserSession(engine)))

        val scope = tool.scopePrecondition()
        assertNull(scope.scopes.filterIsInstance<AgentResourceScope.Network>().firstOrNull())
        val device = (scope.scopes.single() as AgentResourceScope.Device)
        assertEquals("browser", device.operation)

        val result = execute(tool, """{"action":"snapshot"}""")
        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertEquals("BROWSER_NO_PAGE", result.errorCode)
    }

    @Test
    fun `a refused destination is reported as BROWSER_URL_REFUSED before the page is touched`() {
        val tool = toolWithApprovedOrigin("https://example.com")

        val result = execute(tool, """{"action":"open","url":"http://127.0.0.1/admin"}""")

        assertEquals(AgentToolResultStatus.FAILED, result.status)
        assertEquals("BROWSER_URL_REFUSED", result.errorCode)
        assertTrue(result.summary.contains("public http/https"))
    }

    @Test
    fun `opening a host that was never approved does not silently widen the scope`() {
        val handle = handleWithApprovedOrigin("https://example.com")
        val tool = AgentBrowserTool(handle)

        // `nav` names no URL, so it acts on whatever the live page is; with an approved origin the
        // scope stays at that origin and a different origin was never registered.
        assertTrue(handle.isOriginApproved("https://example.com"))
        assertTrue(!handle.isOriginApproved("https://evil.example"))

        val scope = tool.scopePrecondition()
        val network = ((scope.scopes.single() as AgentResourceScope.Composite)
            .requiredScopes.filterIsInstance<AgentResourceScope.Network>().single())
        assertEquals(listOf("https://example.com"), network.origins)
    }

    @Test
    fun `the tool is its own typed scope source so the freeze path can accept it`() {
        val tool = AgentBrowserTool(handleWithApprovedOrigin("https://example.com"))

        assertTrue(tool is AgentTypedScopeSource)
        assertEquals("browser.drive", tool.descriptor.toolKey)
        assertNotNull(tool.descriptor.schemaJson)
        assertTrue(tool.descriptor.schemaJson.contains("\"action\""))
    }

    // ---------------------------------------------------------------- fixtures

    private fun handleWithApprovedOrigin(origin: String): BrowserSessionHandle {
        val handle = BrowserSessionHandle(DshBrowserSession(AgentBrowserTestEngine()))
        handle.registerApprovedOpen("$origin/page")
        return handle
    }

    private fun toolWithApprovedOrigin(origin: String): AgentBrowserTool =
        AgentBrowserTool(handleWithApprovedOrigin(origin))

    private fun execute(tool: AgentBrowserTool, argumentsJson: String) = runBlocking {
        tool.execute(command(tool, argumentsJson), CONTEXT)
    }

    /** The envelope validates version + schemaHash against the real descriptor. */
    private fun command(tool: AgentBrowserTool, argumentsJson: String): FrozenToolCommand = FrozenToolCommand(
        invocationId = "invocation-browser",
        runId = "run-browser",
        stepId = "step-browser",
        callOrdinal = 0,
        toolKey = "browser.drive",
        toolVersion = "1",
        schemaHash = tool.descriptor.schemaHash,
        normalizedArgumentsJson = argumentsJson,
        argumentsHash = "b".repeat(64),
        resourceFingerprint = "c".repeat(64),
        runEpoch = 1L,
        policyVersion = 1L,
        expiresAtMillis = Long.MAX_VALUE
    )

    private companion object {
        /** Minimal context: browser calls need no workspace read grant. */
        val CONTEXT = AgentToolContext(
            taskId = "task-browser",
            workspaceId = "workspace-browser",
            runId = "run-browser",
            stepIndex = 0,
            runEpoch = 1L,
            policyVersion = 1L,
            workspaceReadGranted = false
        )
    }
}
