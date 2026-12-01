package com.muyuchat.feature.agent.workspace

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Names stay on the existing callback-owned switches; runtime TalkBack verification is separate.
 *
 * The visible name is resolved from `stringResource` now, so the guards follow the resource key
 * and the label it resolves to instead of the literals the migration removed.
 */
class AgentSwitchAccessibilityContractTest {
    @Test
    fun `model network switch keeps its callback and gains its visible action name`() {
        val source = source("AgentModelPickerSheet.kt")
        assertTrue(
            Regex(
                """McaSwitch\(\s*checked = models\.networkEnabled,\s*""" +
                    """onCheckedChange = onNetworkEnabledChange,\s*""" +
                    """contentDescription = networkToggleLabel\s*\)"""
            ).containsMatchIn(source)
        )
        assertTrue(
            source.contains(
                "val networkToggleLabel = " +
                    "stringResource(R.string.agent_model_picker_sheet_network_toggle_label)"
            )
        )
        // TalkBack and sighted users must read the same name for the same callback-owned switch.
        assertTrue(source.contains("text = networkToggleLabel"))
        assertEquals(
            "允许联网",
            AgentStringResourceSource.declaredInBothLocales(
                "agent_model_picker_sheet_network_toggle_label"
            )
        )
    }

    @Test
    fun `local server switch keeps busy gating and names the existing action node`() {
        val source = source("AgentMcpScreen.kt")
        // The semantic name, the busy gate, the 48 dp target and the test tag stay on one node.
        assertTrue(
            Regex(
                """McaSwitch\(\s*checked = draft\.allowLocal,\s*onCheckedChange = onAllowLocalChange,\s*""" +
                    """enabled = !busy,\s*contentDescription = localServerLabel,\s*modifier = Modifier\s*""" +
                    """\.heightIn\(min = 48\.dp\)\s*\.testTag\("mcp\.add\.local"\)"""
            ).containsMatchIn(source)
        )
        assertTrue(
            source.contains(
                "val localServerLabel = " +
                    "stringResource(R.string.agent_mcp_screen_label_local_server)"
            )
        )
        // The named node and its visible row text must not drift apart.
        assertTrue(source.contains("text = localServerLabel"))
        assertTrue(source.contains("testTag(\"mcp.add.local\")"))
        assertEquals(
            "本地服务器",
            AgentStringResourceSource.declaredInBothLocales("agent_mcp_screen_label_local_server")
        )
    }

    private fun source(fileName: String): String {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            val file = File(
                directory,
                "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/$fileName"
            )
            if (file.isFile) return file.readText(Charsets.UTF_8)
            directory = directory.parentFile
        }
        error("Unable to locate Agent switch source: $fileName")
    }
}
