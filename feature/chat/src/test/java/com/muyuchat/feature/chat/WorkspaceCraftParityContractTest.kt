package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression contract locking 4-theme craft parity across the remaining workspaces and secondary
 * surfaces (Image Creation Workspace, Agent & Tuning Ecosystem, History Drawer, Chat Secondary
 * Slide-in Pages, and DSH Shell/Console).
 */
class WorkspaceCraftParityContractTest {

    @Test
    fun `image creation workspace inherits soft glass canvas and feathers scroll viewports`() {
        val workspace = repoFile("feature/chat/src/main/java/com/muyuchat/feature/chat/ImageWorkspaceScreens.kt")
        assertTrue(workspace.contains(".mcaSoftGlassCanvas()"))
        assertFalse(
            "ImageCreationWorkspace must not hardcode a Color.White root canvas",
            workspace.contains("else Color.White"),
        )

        val promptBar = repoFile("feature/chat/src/main/java/com/muyuchat/feature/chat/ImagePromptBarScreens.kt")
        assertTrue(promptBar.contains("LocalMcaSoftGlassTheme"))
        assertTrue(promptBar.contains("McaSoftGlassTier.Elevated"))

        val gallery = repoFile("feature/chat/src/main/java/com/muyuchat/feature/chat/ImageGalleryHome.kt")
        assertTrue(gallery.contains(".mcaTopScrollEdgeFade("))

        val result = repoFile("feature/chat/src/main/java/com/muyuchat/feature/chat/ImageGenerationResultScreens.kt")
        assertTrue(result.contains(".mcaTopScrollEdgeFade("))
        assertTrue(result.contains("McaSoftGlassTier.Pill"))
    }

    @Test
    fun `agent tuning and admin surfaces wire soft glass page scopes and unified card craft`() {
        // These pages delegate the background. Check both the caller and the shared implementation.
        val admin = "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui"
        val scaffold = repoFile("$admin/AgentSettingsScaffold.kt")
        val scope = scaffold.indexOf("McaSoftGlassPageScope {")
        val canvas = scaffold.indexOf(".mcaSoftGlassPageCanvas()")
        assertTrue(scope >= 0 && canvas > scope && scaffold.indexOf("Scaffold(", canvas) > canvas)
        listOf("AgentSkillsScreen", "AgentMcpScreen", "AgentToolPackagesScreen", "AgentWorkflowsScreen",
            "AgentMemoryScreen").forEach { screen ->
            val page = repoFile("$admin/$screen.kt")
            assertTrue("$screen must use the shared page canvas", page.contains("AgentSettingsScaffold("))
            assertFalse("$screen must not draw a second canvas", page.contains(".mcaSoftGlassPageCanvas()"))
        }
        listOf(
            "feature/agent/src/main/java/com/muyuchat/feature/agent/AgentScreen.kt",
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/AgentSettingsScaffold.kt",
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/AgentTaskDetailScreen.kt",
            "app/src/main/java/com/muyuchat/mca/McaAgentSettingsScreen.kt",
            "feature/dsh-workspace/src/main/java/com/muyuchat/feature/dsh/workspace/ui/DshWorkspaceScreen.kt",
            "feature/dsh-workspace/src/main/java/com/muyuchat/feature/dsh/workspace/ui/DshConsoleScreen.kt",
        ).forEach { relative ->
            val source = repoFile(relative)
            assertTrue("$relative must provide McaSoftGlassPageScope", source.contains("McaSoftGlassPageScope"))
            assertTrue("$relative must render mcaSoftGlassPageCanvas", source.contains(".mcaSoftGlassPageCanvas()"))
        }

        listOf(
            "feature/agent/src/main/java/com/muyuchat/feature/agent/AgentDebugAndHardwareCards.kt",
            "feature/agent/src/main/java/com/muyuchat/feature/agent/AgentTuningCards.kt",
            "feature/agent/src/main/java/com/muyuchat/feature/agent/AgentAdvancedParams.kt",
        ).forEach { relative ->
            val source = repoFile(relative)
            assertTrue("$relative must use shared AgentSurfaceCard", source.contains("AgentSurfaceCard("))
            assertFalse(
                "$relative must not compose legacy 8dp M3 Card wrappers",
                Regex("""(?<!\w)Card\(""").containsMatchIn(source),
            )
        }

        val capabilityPanel = repoFile("app/src/main/java/com/muyuchat/mca/McaAgentCapabilityPanel.kt")
        assertTrue(capabilityPanel.contains(".mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false)"))
    }

    @Test
    fun `drawer and chat secondary slide in pages inherit soft glass canvas and feather scroll edges`() {
        listOf(
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatAgentTaskListPage.kt",
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ContextLibraryPage.kt",
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatFileLibraryScreens.kt",
            "feature/chat/src/main/java/com/muyuchat/feature/chat/AssistantEditorPage.kt",
            "feature/chat/src/main/java/com/muyuchat/feature/chat/AssistantImportPage.kt",
            "core/designsystem/src/main/java/com/muyuchat/core/designsystem/appearance/McaChatBackgroundSettingsPage.kt",
        ).forEach { relative ->
            val source = repoFile(relative)
            assertTrue("$relative must inherit soft glass canvas", source.contains(".mcaSoftGlassCanvas()"))
            assertFalse(
                "$relative must not cover SwipeBackPage with opaque MaterialTheme.colorScheme.background",
                source.contains(".background(MaterialTheme.colorScheme.background)"),
            )
        }

        listOf(
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatHistoryDrawerScreens.kt",
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatAgentTaskListPage.kt",
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ContextLibraryPage.kt",
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatFileLibraryScreens.kt",
            "feature/chat/src/main/java/com/muyuchat/feature/chat/AssistantEditorPage.kt",
            "core/designsystem/src/main/java/com/muyuchat/core/designsystem/appearance/McaChatBackgroundSettingsPage.kt",
            "feature/dsh-workspace/src/main/java/com/muyuchat/feature/dsh/workspace/ui/DshConsoleScreen.kt",
        ).forEach { relative ->
            val source = repoFile(relative)
            assertTrue("$relative must feather top scroll edge", source.contains(".mcaTopScrollEdgeFade("))
        }
    }

    private fun repoFile(relativePath: String): String {
        var dir: File? = File(requireNotNull(System.getProperty("user.dir"))).canonicalFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText(Charsets.UTF_8)
            dir = dir.parentFile
        }
        error("Unable to locate $relativePath from ${System.getProperty("user.dir")}")
    }
}
