package com.muyuchat.mca.agent.routing

import com.muyuchat.core.agent.contract.AgentDataClass
import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.core.agent.contract.AgentToolSideEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentDynamicToolSelectorTest {

    private fun tool(
        key: String,
        desc: String,
        sideEffect: AgentToolSideEffect = AgentToolSideEffect.READ_ONLY,
        props: List<String> = listOf("query")
    ): AgentToolDescriptor {
        val propertiesJson = props.joinToString(",") { "\"$it\":{\"type\":\"string\",\"description\":\"param $it\"}" }
        val schema = """{"type":"object","properties":{$propertiesJson},"additionalProperties":false}"""
        return AgentToolDescriptor(
            toolKey = key,
            version = "1.0",
            displayName = key,
            description = desc,
            schemaJson = schema,
            schemaHash = "hash-$key",
            sideEffect = sideEffect,
            dataClass = AgentDataClass.LOCAL_ONLY
        )
    }

    private fun fullCatalog(): List<AgentToolDescriptor> = listOf(
        tool("device.info", "Read phone model and OS version", props = emptyList()),
        tool("device.status", "Read battery level, charging state, and storage", props = emptyList()),
        tool("device.screen", "Inspect and tap controls on the main screen", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT, listOf("action", "target", "x", "y")),
        tool("device.virtual_screen", "Inspect and operate apps on the background virtual screen", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT, listOf("action", "target", "packageName")),
        tool("workspace.list", "List files in the authorized workspace directory", props = listOf("path")),
        tool("workspace.read_text", "Read UTF-8 text from an authorized workspace file", props = listOf("path", "offset", "limit")),
        tool("workspace.write_text", "Write text to a workspace file", AgentToolSideEffect.WORKSPACE_WRITE, listOf("path", "content")),
        tool("web.fetch", "Fetch webpage text from an HTTP URL", AgentToolSideEffect.NETWORK, listOf("url")),
        tool("http.get", "Perform HTTP GET request", AgentToolSideEffect.NETWORK, listOf("url", "headers")),
        tool("memory.search", "Search saved local user memories and notes", props = listOf("query", "topK")),
        tool("knowledge.query", "Query indexed knowledge chunks", props = listOf("query")),
        tool("mcp:local-calc:evaluate", "Evaluate arithmetic expressions via MCP", props = listOf("expression"))
    )

    /** Mirrors MCA's real 15-tool catalog for realistic token reduction and routing verification. */
    private fun mca15Catalog(): List<AgentToolDescriptor> = listOf(
        tool("artifact.write_text", "Write generated text artifact output file", AgentToolSideEffect.WORKSPACE_WRITE, listOf("name", "content", "mimeType")),
        tool("device.clipboard_write", "Write plain text into the system clipboard", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT, listOf("text")),
        tool("device.info", "Read phone model, manufacturer, and Android OS version", props = emptyList()),
        tool("device.notify", "Show a local device notification message", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT, listOf("title", "body")),
        tool("device.open_notification_settings", "Open app notification settings screen", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT, emptyList()),
        tool("device.open_url", "Open an HTTP or HTTPS URL in the system browser", AgentToolSideEffect.NETWORK, listOf("url")),
        tool("device.screen", "Inspect, tap, swipe, and scroll on the main screen", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT, listOf("action", "target", "x", "y", "text")),
        tool("device.status", "Read battery level, charging state, network, and storage", props = emptyList()),
        tool("device.virtual_screen", "Inspect and operate apps on the background virtual screen", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT, listOf("action", "target", "packageName", "text")),
        tool("terminal.exec", "Execute bounded shell command inside sandbox terminal", AgentToolSideEffect.EXTERNAL_SIDE_EFFECT, listOf("command", "cwd", "timeoutMs")),
        tool("workspace.edit_text", "Replace or patch text inside a workspace file", AgentToolSideEffect.WORKSPACE_WRITE, listOf("path", "oldText", "newText")),
        tool("workspace.list", "List files and folders in the authorized workspace", props = listOf("path", "recursive")),
        tool("workspace.read_text", "Read UTF-8 text lines from an authorized workspace file", props = listOf("path", "offset", "limit")),
        tool("workspace.search_text", "Search text patterns across workspace files", props = listOf("query", "path", "maxResults")),
        tool("workspace.write_text", "Write UTF-8 text content to a workspace file", AgentToolSideEffect.WORKSPACE_WRITE, listOf("path", "content", "overwrite"))
    )

    /** Realistic 16-tool catalog spanning core device, screen, workspace, utility, and memory. */
    private fun mca16Catalog(): List<AgentToolDescriptor> = mca15Catalog() +
        tool("memory.search", "Search saved local user memories and notes", props = listOf("query", "topK"))

    @Test
    fun `classifies tools into all 7 canonical groups`() {
        assertEquals(AgentToolGroup.CORE_DEVICE, AgentDynamicToolSelector.groupOf("device.info"))
        assertEquals(AgentToolGroup.SCREEN_GUI, AgentDynamicToolSelector.groupOf("device.screen"))
        assertEquals(AgentToolGroup.VIRTUAL_SCREEN, AgentDynamicToolSelector.groupOf("device.virtual_screen"))
        assertEquals(AgentToolGroup.WORKSPACE_FILES, AgentDynamicToolSelector.groupOf("workspace.read_text"))
        assertEquals(AgentToolGroup.WEB_BROWSER, AgentDynamicToolSelector.groupOf("web.fetch"))
        assertEquals(AgentToolGroup.MEMORY_KNOWLEDGE, AgentDynamicToolSelector.groupOf("memory.search"))
        assertEquals(AgentToolGroup.UTILITY_WORKFLOW, AgentDynamicToolSelector.groupOf("mcp:local-calc:evaluate"))
    }

    @Test
    fun `clock query expands zero unnecessary tools while keeping full catalog reachable as stubs`() {
        val catalog = mca15Catalog()
        val result = AgentDynamicToolSelector.selectForStep(
            goal = "现在几点了？",
            catalog = catalog,
            maxExpandedTools = 6
        )
        assertTrue(result.expandedDescriptors.isEmpty())
        assertEquals(catalog.size, result.stubDescriptors.size)
        assertEquals(catalog.size, result.totalReachableTools)
        assertTrue(result.metrics.disclosedTokens < result.metrics.fullCatalogTokens)
        assertTrue(result.metrics.savedTokens > 0)
    }

    @Test
    fun `battery query prioritizes CORE_DEVICE and drops unrelated file and web tools to stubs`() {
        val catalog = fullCatalog()
        val result = AgentDynamicToolSelector.selectForStep(
            goal = "查电量",
            catalog = catalog,
            maxExpandedTools = 6
        )
        val expandedKeys = result.expandedDescriptors.map { it.toolKey }.toSet()
        val stubKeys = result.stubDescriptors.map { it.toolKey }.toSet()
        assertTrue("device.status" in expandedKeys)
        assertTrue(expandedKeys.all { AgentDynamicToolSelector.groupOf(it) == AgentToolGroup.CORE_DEVICE })
        assertTrue("workspace.read_text" in stubKeys)
        assertTrue("workspace.write_text" in stubKeys)
        assertTrue("web.fetch" in stubKeys)
        assertTrue("http.get" in stubKeys)
        assertEquals(catalog.size, result.totalReachableTools)
    }

    @Test
    fun `ranks virtual screen and gui tools higher for L2 virtual surface while keeping 100 percent reachable`() {
        val catalog = fullCatalog()
        val result = AgentDynamicToolSelector.select(
            ToolSelectionRequest(
                goal = "在后台屏幕打开设置并检查蓝牙",
                currentSubGoal = "点击蓝牙设置项",
                routeTier = RouteTier.L2_BOUNDED_GUI,
                surfacePreference = "virtual_screen",
                availableDescriptors = catalog,
                maxExpandedTools = 3
            )
        )
        assertEquals(catalog.size, result.totalReachableTools)
        assertEquals(3, result.expandedDescriptors.size)
        assertEquals(catalog.size - 3, result.stubDescriptors.size)
        val expandedKeys = result.expandedDescriptors.map { it.toolKey }.toSet()
        val stubKeys = result.stubDescriptors.map { it.toolKey }.toSet()
        assertTrue("device.virtual_screen" in expandedKeys)
        assertTrue("device.screen" in expandedKeys)
        assertEquals(catalog.map { it.toolKey }.toSet(), expandedKeys + stubKeys)
        assertTrue((expandedKeys intersect stubKeys).isEmpty())
    }

    @Test
    fun `gui task prefers frozen main screen surface over virtual screen on mca15 catalog`() {
        val catalog = mca15Catalog()
        val result = AgentDynamicToolSelector.selectForStep(
            goal = "点击设置页并截图",
            routeTier = RouteTier.L2_BOUNDED_GUI,
            surfacePreference = "main_screen",
            catalog = catalog,
            maxExpandedTools = 2
        )
        val mainEntry = result.expandedEntries.first { it.descriptor.toolKey == "device.screen" }
        assertTrue(result.expandedDescriptors.any { it.toolKey == "device.screen" })
        val virtualScore = (result.expandedEntries + result.stubEntries)
            .first { it.descriptor.toolKey == "device.virtual_screen" }.relevanceScore
        assertTrue(mainEntry.relevanceScore > virtualScore)
        assertEquals(catalog.size, result.totalReachableTools)
    }

    @Test
    fun `file workspace task prioritizes WORKSPACE_FILES and demotes unrelated screen tools to stubs`() {
        val catalog = mca15Catalog()
        val result = AgentDynamicToolSelector.selectForStep(
            goal = "读取 workspace/notes.md 并修改内容",
            routeTier = RouteTier.L3_GENERAL_PLAN,
            catalog = catalog,
            maxExpandedTools = 6
        )
        val expandedKeys = result.expandedDescriptors.map { it.toolKey }.toSet()
        val stubKeys = result.stubDescriptors.map { it.toolKey }.toSet()
        assertTrue("workspace.read_text" in expandedKeys)
        assertTrue("workspace.edit_text" in expandedKeys)
        assertTrue(expandedKeys.all { AgentDynamicToolSelector.groupOf(it) == AgentToolGroup.WORKSPACE_FILES })
        assertTrue("device.screen" in stubKeys)
        assertTrue("device.virtual_screen" in stubKeys)
        assertTrue("device.status" in stubKeys)
        assertTrue(result.metrics.disclosedTokens < result.metrics.fullCatalogTokens)
    }

    @Test
    fun `cross-app complex task dynamically expands multi-group tools within budget`() {
        val catalog = mca15Catalog()
        val result = AgentDynamicToolSelector.selectForStep(
            goal = "在后台屏幕打开微信查看消息，把结果写入 workspace/summary.md，并查看当前电量",
            routeTier = RouteTier.L3_GENERAL_PLAN,
            catalog = catalog,
            maxExpandedTools = 6
        )
        assertEquals(6, result.expandedDescriptors.size)
        val expandedKeys = result.expandedDescriptors.map { it.toolKey }.toSet()
        val expandedGroups = expandedKeys.map(AgentDynamicToolSelector::groupOf).toSet()
        assertTrue(AgentToolGroup.VIRTUAL_SCREEN in expandedGroups)
        assertTrue(AgentToolGroup.CORE_DEVICE in expandedGroups)
        assertTrue(AgentToolGroup.WORKSPACE_FILES in expandedGroups)
        assertTrue("device.virtual_screen" in expandedKeys)
        assertTrue("device.status" in expandedKeys)
        assertTrue("workspace.write_text" in expandedKeys)
        assertEquals(catalog.size, result.totalReachableTools)
    }

    @Test
    fun `recently used and explicitly requested stub tools are promoted to full schemas`() {
        val catalog = fullCatalog()
        val result = AgentDynamicToolSelector.select(
            ToolSelectionRequest(
                goal = "帮我查一下电量",
                routeTier = RouteTier.L1_SINGLE_TOOL,
                availableDescriptors = catalog,
                recentlyUsedTools = listOf("memory.search"),
                requestedExpandedTools = setOf("mcp:local-calc:evaluate"),
                maxExpandedTools = 3
            )
        )
        val expandedKeys = result.expandedDescriptors.map { it.toolKey }.toSet()
        assertTrue("mcp:local-calc:evaluate" in expandedKeys)
        assertTrue("memory.search" in expandedKeys)
        assertTrue("device.status" in expandedKeys)
        assertEquals(catalog.size, result.totalReachableTools)
    }

    @Test
    fun `parses requested tool keys from protocol errors and avoids partial substring false positives`() {
        val catalog = mca15Catalog() + tool("mcp:local-calc:evaluate", "MCP calc")
        val keys = catalog.map { it.toolKey }.toSet()
        val hint = """{"error":"unknown_tool","message":"Expand tool:device.status and 'workspace.search_text', also `mcp:local-calc:evaluate`. Ignore device.status_extra and bogus.tool."}"""
        val parsed = AgentDynamicToolSelector.parseRequestedTools(hint, keys)
        assertEquals(
            listOf("device.status", "mcp:local-calc:evaluate", "workspace.search_text"),
            parsed.toList()
        )
    }

    @Test
    fun `protocol error expands all when supported or only requested omitted tools when compact`() {
        val catalog = mca15Catalog()
        val expandedAll = AgentDynamicToolSelector.selectForStep(
            goal = "查电量",
            catalog = catalog,
            hadProtocolError = true,
            modelSupportsFullExpansion = true,
            maxExpandedTools = 3
        )
        assertEquals(catalog.size, expandedAll.expandedDescriptors.size)
        assertTrue(expandedAll.stubDescriptors.isEmpty())

        val targeted = AgentDynamicToolSelector.selectForStep(
            goal = "查电量",
            catalog = catalog,
            hadProtocolError = true,
            modelSupportsFullExpansion = false,
            protocolErrorHint = """{"missingTool":"terminal.exec"}""",
            maxExpandedTools = 3
        )
        val expandedKeys = targeted.expandedDescriptors.map { it.toolKey }.toSet()
        assertTrue("terminal.exec" in expandedKeys)
        assertTrue("device.status" in expandedKeys)
        assertTrue(targeted.stubDescriptors.isNotEmpty())
        assertEquals(catalog.size, targeted.totalReachableTools)
    }

    @Test
    fun `forceExpandAll exposes every full schema with zero stubs`() {
        val catalog = fullCatalog()
        val result = AgentDynamicToolSelector.select(
            ToolSelectionRequest(
                goal = "repair protocol",
                availableDescriptors = catalog,
                maxExpandedTools = 2,
                forceExpandAll = true
            )
        )
        assertEquals(catalog.size, result.expandedDescriptors.size)
        assertTrue(result.stubDescriptors.isEmpty())
    }

    @Test
    fun `stable prompt prefix stays byte-identical across shuffled catalogs and dynamic turn changes`() {
        val catalog = mca15Catalog()
        val reqA = ToolSelectionRequest(
            goal = "读取 workspace/notes.md 并总结",
            routeTier = RouteTier.L1_SINGLE_TOOL,
            availableDescriptors = catalog,
            maxExpandedTools = 4
        )
        val reqB = reqA.copy(availableDescriptors = catalog.reversed())
        val selA = AgentDynamicToolSelector.select(reqA)
        val selB = AgentDynamicToolSelector.select(reqB)

        val promptA = AgentDynamicToolSelector.buildStablePromptPrefix(
            staticRules = "Rule 1: Always emit strict JSON.\r\nRule 2: Respect user scope.",
            selection = selA,
            dynamicTurnState = "time=12:00 step=1"
        )
        val promptB = AgentDynamicToolSelector.buildStablePromptPrefix(
            staticRules = "Rule 1: Always emit strict JSON.\nRule 2: Respect user scope.",
            selection = selB,
            dynamicTurnState = "time=12:05 step=2"
        )
        assertEquals(promptA.staticPrefix, promptB.staticPrefix)
        assertEquals(promptA.toolSection, promptB.toolSection)
        assertFalse(promptA.combinedPrompt.contains("\r"))
        assertTrue(promptA.combinedPrompt.indexOf(promptA.toolSection) < promptA.combinedPrompt.indexOf("[TURN_STATE]"))
    }

    @Test
    fun `token telemetry and metrics distinguish real tokenizer counts and show reduction on mca15`() {
        val catalog = mca15Catalog()
        val estimated = AgentDynamicToolSelector.select(
            ToolSelectionRequest(
                goal = "search workspace files",
                availableDescriptors = catalog,
                maxExpandedTools = 4
            )
        )
        assertEquals(TokenCountSource.ESTIMATED_UTF8_HEURISTIC, estimated.expandedTokens.source)
        assertEquals(TokenCountSource.ESTIMATED_UTF8_HEURISTIC, estimated.stubTokens.source)
        assertEquals(TokenCountSource.ESTIMATED_UTF8_HEURISTIC, estimated.fullCatalogTokens.source)
        val estMetrics = estimated.metrics
        assertEquals(15, estMetrics.fullCatalogTools)
        assertEquals(estimated.expandedDescriptors.size, estMetrics.expandedCount)
        assertEquals(estimated.stubDescriptors.size, estMetrics.stubCount)
        assertEquals(TokenCountSource.ESTIMATED_UTF8_HEURISTIC, estMetrics.tokenSource)
        assertEquals(estimated.expandedTokens.tokens, estMetrics.expandedTokens)
        assertEquals(estimated.stubTokens.tokens, estMetrics.stubTokens)
        assertEquals(estimated.fullCatalogTokens.tokens, estMetrics.fullCatalogTokens)
        assertTrue(estMetrics.disclosedTokens < estMetrics.fullCatalogTokens)
        assertTrue(estMetrics.savedTokens > 0)

        val real = AgentDynamicToolSelector.select(
            ToolSelectionRequest(
                goal = "search workspace files",
                availableDescriptors = catalog,
                maxExpandedTools = 4,
                tokenizer = { text -> text.length / 2 }
            )
        )
        assertEquals(TokenCountSource.REAL_TOKENIZER, real.expandedTokens.source)
        assertEquals(TokenCountSource.REAL_TOKENIZER, real.stubTokens.source)
        assertEquals(TokenCountSource.REAL_TOKENIZER, real.fullCatalogTokens.source)
        assertEquals(TokenCountSource.REAL_TOKENIZER, real.metrics.tokenSource)
        assertTrue(real.metrics.disclosedTokens < real.metrics.fullCatalogTokens)
    }

    @Test
    fun `compact stub includes top-level arg names without full JSON schema noise`() {
        val desc = tool("workspace.read_text", "Read UTF-8 text from file", props = listOf("path", "offset", "limit"))
        val stub = AgentDynamicToolSelector.formatCompactStub(desc)
        assertTrue(stub.contains("workspace.read_text"))
        assertTrue(stub.contains("[workspace_files|ro]"))
        assertTrue(stub.contains("args(path,offset,limit)"))
        assertTrue(stub.length < desc.schemaJson.length)
    }

    @Test
    fun `16-tool catalog keeps 100 percent reachability and reduces estimated tokens by at least 30 percent`() {
        val catalog = mca16Catalog()
        assertEquals(16, catalog.size)
        for (goal in listOf("查看当前电量", "读取工作区 README")) {
            val result = AgentDynamicToolSelector.selectForStepWithTriggers(
                goal = goal,
                catalog = catalog,
                maxExpandedTools = AgentDynamicToolSelector.DEFAULT_MAX_EXPANDED_TOOLS
            )
            val expandedKeys = result.expandedDescriptors.map { it.toolKey }.toSet()
            val stubKeys = result.stubDescriptors.map { it.toolKey }.toSet()
            assertEquals(16, expandedKeys.size + stubKeys.size)
            assertEquals(catalog.map { it.toolKey }.toSet(), expandedKeys + stubKeys)
            assertTrue((expandedKeys intersect stubKeys).isEmpty())
            val stubSection = AgentDynamicToolSelector.renderCompactStubSection(result)
            assertTrue(stubSection.isNotEmpty())
            for (stubKey in stubKeys) {
                assertTrue("missing stub key $stubKey for goal=$goal", stubSection.contains(stubKey))
                val entry = result.stubEntries.first { it.descriptor.toolKey == stubKey }
                assertTrue(stubSection.contains(entry.descriptor.description.take(24)))
            }
            assertTrue(stubSection.contains("agent.expand_tools"))
            val reductionPct = (result.metrics.savedTokens * 100.0) / result.metrics.fullCatalogTokens
            assertTrue(
                "expected >=30% reduction for goal=$goal, got $reductionPct% (${result.metrics})",
                reductionPct >= 30.0
            )
        }
        val battery = AgentDynamicToolSelector.selectForStepWithTriggers(goal = "查看当前电量", catalog = catalog)
        assertTrue(battery.expandedDescriptors.any { it.toolKey == "device.status" })
        val readme = AgentDynamicToolSelector.selectForStepWithTriggers(goal = "读取工作区 README", catalog = catalog)
        assertTrue(readme.expandedDescriptors.any { it.toolKey == "workspace.read_text" })
    }

    @Test
    fun `honest token provenance falls back when tokenizer is missing throws or returns non-positive`() {
        val catalog = mca16Catalog()
        val noTokenizer = AgentDynamicToolSelector.selectForStepWithTriggers(goal = "查看当前电量", catalog = catalog)
        assertEquals(TokenCountSource.ESTIMATED_UTF8_HEURISTIC, noTokenizer.metrics.tokenSource)

        val throwing = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "查看当前电量", catalog = catalog, tokenizer = { error("tokenizer unavailable") }
        )
        assertEquals(TokenCountSource.ESTIMATED_UTF8_HEURISTIC, throwing.metrics.tokenSource)

        val zeroTok = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "查看当前电量", catalog = catalog, tokenizer = { 0 }
        )
        assertEquals(TokenCountSource.ESTIMATED_UTF8_HEURISTIC, zeroTok.metrics.tokenSource)

        val real = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "查看当前电量", catalog = catalog, tokenizer = { text -> if (text.isEmpty()) 0 else (text.length + 3) / 4 }
        )
        assertEquals(TokenCountSource.REAL_TOKENIZER, real.metrics.tokenSource)

        val clockReal = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "现在几点了？", catalog = catalog, tokenizer = { text -> if (text.isEmpty()) 0 else (text.length + 3) / 4 }
        )
        assertTrue(clockReal.expandedDescriptors.isEmpty())
        assertEquals(TokenCountSource.REAL_TOKENIZER, clockReal.metrics.tokenSource)
    }

    @Test
    fun `trigger-based tier-3 expansion handles explicit request tool error protocol error repeated failures interjection and forceExpandAll`() {
        val catalog = mca16Catalog()
        val catalogKeys = catalog.map { it.toolKey }.toSet()

        val explicit = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "查看当前电量", catalog = catalog,
            requestedExpandedTools = setOf("terminal.exec", "unauthorized.ghost_tool"), maxExpandedTools = 3
        )
        val explicitKeys = explicit.expandedDescriptors.map { it.toolKey }.toSet()
        assertTrue("terminal.exec" in explicitKeys)
        assertFalse("unauthorized.ghost_tool" in explicitKeys)
        assertTrue(explicit.stubDescriptors.none { it.toolKey == "unauthorized.ghost_tool" })
        assertEquals(catalogKeys, explicitKeys + explicit.stubDescriptors.map { it.toolKey }.toSet())

        val toolErr = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "查看当前电量", catalog = catalog,
            recentlyUsedTools = listOf("workspace.edit_text"), toolErrorOccurred = true, maxExpandedTools = 1
        )
        assertTrue(toolErr.expandedDescriptors.any { it.toolKey == "workspace.edit_text" })
        assertTrue(toolErr.stubDescriptors.isNotEmpty())

        val protoErr = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "查看当前电量", catalog = catalog, protocolErrorOccurred = true, maxExpandedTools = 2
        )
        assertEquals(catalog.size, protoErr.expandedDescriptors.size)
        assertEquals("", AgentDynamicToolSelector.renderCompactStubSection(protoErr))

        val singleRepeat = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "查看当前电量", catalog = catalog,
            repeatedFailureTools = setOf("terminal.exec", "unknown.fake1", "unknown.fake2"), maxExpandedTools = 2
        )
        assertTrue(singleRepeat.expandedDescriptors.any { it.toolKey == "terminal.exec" })
        assertTrue(singleRepeat.stubDescriptors.isNotEmpty())

        val multiRepeat = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "查看当前电量", catalog = catalog,
            repeatedFailureTools = setOf("terminal.exec", "workspace.write_text"), maxExpandedTools = 2
        )
        assertEquals(catalog.size, multiRepeat.expandedDescriptors.size)
        assertTrue(multiRepeat.stubDescriptors.isEmpty())

        val interjected = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "读取 workspace/notes.md", currentSubGoal = "点击设置页并截图",
            catalog = catalog, interjectionClaimed = true, maxExpandedTools = 6
        )
        val interjectedKeys = interjected.expandedDescriptors.map { it.toolKey }.toSet()
        assertTrue("device.screen" in interjectedKeys)
        assertTrue("workspace.read_text" in interjectedKeys)

        val clockInterjected = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "现在几点了？", currentSubGoal = "查看屏幕截图",
            catalog = catalog, interjectionClaimed = true, maxExpandedTools = 4
        )
        assertTrue(clockInterjected.expandedDescriptors.any { it.toolKey == "device.screen" })

        val forced = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "查看当前电量", catalog = catalog, forceExpandAll = true, maxExpandedTools = 1
        )
        assertEquals(catalog.size, forced.expandedDescriptors.size)
        assertEquals("", AgentDynamicToolSelector.renderCompactStubSection(forced))
    }

    @Test
    fun `canonical manifest and stub ordering stay byte-identical across shuffled catalogs`() {
        val catalog = mca16Catalog()
        val a = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "读取 workspace/notes.md", catalog = catalog, maxExpandedTools = 4
        )
        val b = AgentDynamicToolSelector.selectForStepWithTriggers(
            goal = "读取 workspace/notes.md", catalog = catalog.reversed(), maxExpandedTools = 4
        )
        assertEquals(
            AgentDynamicToolSelector.renderCompactStubSection(a),
            AgentDynamicToolSelector.renderCompactStubSection(b)
        )
        assertEquals(
            AgentDynamicToolSelector.renderStableToolManifest(a),
            AgentDynamicToolSelector.renderStableToolManifest(b)
        )
    }

    @Test
    fun `context compaction helpers collapse duplicates while keeping latest evidence intact`() {
        val collapsed = AgentDynamicToolSelector.compactDuplicateObservations(
            listOf("s1", "s2", "s2", "s2", "s3", "s3", "s4"),
            maxKeepUnique = 3
        )
        assertEquals(listOf("s2 [x3]", "s3 [x2]", "s4"), collapsed)
        assertTrue(AgentDynamicToolSelector.compactDuplicateObservations(emptyList()).isEmpty())

        val deduped = AgentDynamicToolSelector.deduplicateToolResultSummaries(
            listOf(
                "device.status" to "battery=80%",
                "workspace.list" to "README.md",
                "other.tool" to "battery=80%",
                "device.status" to "battery=80%"
            )
        )
        assertEquals(
            listOf(
                "device.status" to "[dup:#4]",
                "workspace.list" to "README.md",
                "other.tool" to "battery=80%",
                "device.status" to "battery=80%"
            ),
            deduped
        )
        assertEquals(deduped, AgentDynamicToolSelector.deduplicateToolResultSummaries(deduped))
    }
}
