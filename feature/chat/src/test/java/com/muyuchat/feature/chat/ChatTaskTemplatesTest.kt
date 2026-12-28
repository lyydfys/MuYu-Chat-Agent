package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTaskTemplatesTest {

    private fun resolvedSample(fastGuiEnabled: Boolean = false): List<ResolvedAgentTaskTemplate> =
        agentTaskTemplates(fastGuiEnabled = fastGuiEnabled).map { spec ->
            val prompt = when (spec.id) {
                AgentTaskTemplateId.PARCELS -> "后台查一下最近收到的快递并整理"
                AgentTaskTemplateId.BATTERY -> "打开系统设置帮我检查耗电排行"
                AgentTaskTemplateId.FILES -> "整理当前工作区里最近的文件摘要"
            }
            val tag = when (spec.id) {
                AgentTaskTemplateId.PARCELS -> "虚拟屏"
                AgentTaskTemplateId.BATTERY -> if (fastGuiEnabled) "Fast GUI" else "耗电检查"
                AgentTaskTemplateId.FILES -> "文件整理"
            }
            ResolvedAgentTaskTemplate(spec = spec, prompt = prompt, tag = tag)
        }

    @Test
    fun `template specs expose stable ids, surfaces, and safety flags`() {
        val specs = agentTaskTemplates(fastGuiEnabled = false)
        assertEquals(
            listOf(
                AgentTaskTemplateId.PARCELS,
                AgentTaskTemplateId.BATTERY,
                AgentTaskTemplateId.FILES
            ),
            specs.map { it.id }
        )

        val parcels = specs[0]
        assertEquals(AgentTaskSuggestedSurface.VIRTUAL_SCREEN, parcels.suggestedSurface)
        assertTrue(parcels.readOnly)
        assertFalse(parcels.requiresFastGuiCheck)
        assertFalse(parcels.requiresAuthorizedWorkspace)

        val battery = specs[1]
        assertEquals(AgentTaskSuggestedSurface.CURRENT_SCREEN, battery.suggestedSurface)
        assertTrue(battery.readOnly)
        assertTrue(battery.requiresFastGuiCheck)
        assertEquals(R.string.chat_live_power_tag, battery.tagRes)

        val files = specs[2]
        assertEquals(AgentTaskSuggestedSurface.WORKSPACE, files.suggestedSurface)
        assertTrue(files.readOnly)
        assertTrue(files.requiresAuthorizedWorkspace)
    }

    @Test
    fun `battery template only advertises Fast GUI when enabled`() {
        val disabled = agentTaskTemplates(fastGuiEnabled = false)
            .first { it.id == AgentTaskTemplateId.BATTERY }
        val enabled = agentTaskTemplates(fastGuiEnabled = true)
            .first { it.id == AgentTaskTemplateId.BATTERY }

        assertEquals(R.string.chat_live_power_tag, disabled.tagRes)
        assertEquals(R.string.chat_live_fast, enabled.tagRes)
    }

    @Test
    fun `matchTemplateId re-evaluates cleanly on edit, clear, and switch`() {
        val templates = resolvedSample()

        assertEquals(
            AgentTaskTemplateId.PARCELS,
            matchTemplateId("后台查一下最近收到的快递并整理", templates)
        )
        assertEquals(
            AgentTaskTemplateId.BATTERY,
            matchTemplateId("  打开系统设置帮我检查耗电排行  ", templates)
        )
        assertEquals(
            AgentTaskTemplateId.FILES,
            matchTemplateId("整理当前工作区里最近的文件摘要", templates)
        )

        // Editing text, clearing, or switching to another conversation's custom draft unmatches.
        assertNull(matchTemplateId("后台查一下最近收到的快递并整理，顺便发微信", templates))
        assertNull(matchTemplateId("", templates))
        assertNull(matchTemplateId("   ", templates))
        assertNull(matchTemplateId("帮我总结今天的新闻", templates))
    }

    @Test
    fun `composer wires fastGuiEnabled, selectedTemplateId, onPickTemplate and matchTemplateId`() {
        val composer = readFile("feature/chat/src/main/java/com/muyuchat/feature/chat/ChatComposerScreens.kt")
        assertTrue(composer.contains("fastGuiEnabled = effectiveFastGui"))
        assertTrue(composer.contains("selectedTemplateId = selectedTemplateId"))
        assertTrue(composer.contains("onPickTemplate = {"))
        assertTrue(composer.contains("matchTemplateId(visibleInput, resolvedTemplates)"))
        assertTrue(composer.contains("matchTemplateId(visibleText, resolvedTemplates)"))
    }

    @Test
    fun `both locales declare matching chat_live and live_run_card keys without Chinese in English`() {
        assertLocalePair("chat_live.xml")
        assertLocalePair("strings_chat_agent_live_run_card.xml")
        assertLocalePair("strings_agent_live_run_status.xml")
    }

    private fun assertLocalePair(fileName: String) {
        val zh = readFile("feature/chat/src/main/res/values/$fileName")
        val en = readFile("feature/chat/src/main/res/values-en/$fileName")
        assertEquals("mismatched string keys in $fileName", stringKeys(zh), stringKeys(en))

        val cjkInEn = Regex("<string[^>]*>([^<]*)</string>")
            .findAll(en)
            .map { it.groupValues[1] }
            .filter { Regex("[\\u4e00-\\u9fff]").containsMatchIn(it) }
            .toList()
        assertTrue("English values in $fileName must not contain Chinese: $cjkInEn", cjkInEn.isEmpty())
    }

    private fun stringKeys(xml: String): Set<String> =
        Regex("""<string name="([a-z0-9_]+)">""").findAll(xml).map { it.groupValues[1] }.toSet()

    private fun readFile(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }
}
