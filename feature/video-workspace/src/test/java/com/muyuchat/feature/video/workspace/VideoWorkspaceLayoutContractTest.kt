package com.muyuchat.feature.video.workspace

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards against the double status-bar inset bug where `MainActivity`'s root `Scaffold` applies
 * top status-bar padding without marking it consumed, causing nested `Scaffold` + `TopAppBar`
 * screens (Video Workspace, Video Library dialog, Agent settings / Skills / MCP) to reserve a
 * second ~42dp blank void at the top of the screen.
 */
class VideoWorkspaceLayoutContractTest {

    @Test
    fun `root activity consumes top status bar inset applied by outer scaffold`() {
        val mainActivity = repoFile("app/src/main/java/com/muyuchat/mca/MainActivity.kt")
        assertTrue(
            "MainActivity root Box must consume the top inset already applied by Scaffold padding",
            mainActivity.contains(".consumeWindowInsets(PaddingValues(top = padding.calculateTopPadding()))"),
        )
    }

    @Test
    fun `video workspace and library clear nested scaffold and top bar insets and wire soft glass`() {
        val workspace = repoFile(
            "feature/video-workspace/src/main/java/com/muyuchat/feature/video/workspace/ui/VideoWorkspaceScreen.kt",
        )
        assertTrue(workspace.contains("contentWindowInsets = WindowInsets(0, 0, 0, 0)"))
        assertTrue(workspace.contains("windowInsets = WindowInsets(0, 0, 0, 0)"))
        assertTrue(workspace.contains("expandedHeight = 52.dp"))
        assertTrue(workspace.contains("McaSoftGlassPageScope"))
        assertTrue(workspace.contains(".mcaSoftGlassPageCanvas()"))
        assertTrue(workspace.contains(".mcaTopScrollEdgeFade("))

        val library = repoFile(
            "feature/video-workspace/src/main/java/com/muyuchat/feature/video/workspace/ui/VideoLibraryOverlay.kt",
        )
        assertTrue(library.contains("contentWindowInsets = WindowInsets(0, 0, 0, 0)"))
        assertTrue(library.contains("windowInsets = WindowInsets(0, 0, 0, 0)"))
        assertTrue(library.contains("expandedHeight = 52.dp"))
    }

    @Test
    fun `nested agent settings top bars clear duplicate insets and match compact height`() {
        val dir = "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui"
        val shell = repoFile("$dir/AgentSettingsScaffold.kt")
        assertTrue("Shared scaffold must clear nested insets", shell.contains("contentWindowInsets = WindowInsets(0, 0, 0, 0)"))
        assertTrue("Shared top bar must clear nested insets", shell.contains("windowInsets = WindowInsets(0, 0, 0, 0)"))
        assertTrue("Shared top bar must stay compact", shell.contains("expandedHeight = 52.dp"))
        listOf("Skills", "Mcp", "Memory", "ToolPackages", "Workflows").forEach { page ->
            val source = repoFile("$dir/Agent${page}Screen.kt")
            assertTrue("$page must use the shared shell", source.contains("AgentSettingsScaffold("))
            assertTrue("$page must not add nested bars", !Regex("""\b(Scaffold|TopAppBar)\s*\(""").containsMatchIn(source))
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
