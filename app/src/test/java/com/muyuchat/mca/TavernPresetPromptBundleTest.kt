package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TavernPresetPromptBundleTest {

    @Test
    fun parsesPromptOrderMarkersAndDisabledRows() {
        val bundle = requireNotNull(TavernPresetPromptBundleCodec.fromPresetRoot(tavernRoot()))
        val entries = bundle.entries

        assertEquals(listOf("main", "worldInfoBefore", "charDescription", "jailbreak"), entries.map { it.identifier })
        assertTrue(entries.filter { !it.marker }.all { it.enabled })
        assertTrue(entries.first { it.identifier == "worldInfoBefore" }.marker)
        assertTrue(entries.first { it.identifier == "charDescription" }.marker)
        assertEquals("系统提示", bundle.systemPrompt)
        assertEquals("越狱提示", bundle.jailbreakPrompt)
    }

    @Test
    fun useSyspromptIsParsedAndRoundTripped() {
        val bundle = requireNotNull(
            TavernPresetPromptBundleCodec.fromPresetRoot(
                JSONObject(
                    """{"use_sysprompt":false,"prompts":[{"identifier":"main","content":"主提示"}]}"""
                )
            )
        )

        assertFalse(bundle.useSysprompt)

        val restored = TavernPresetPromptBundleCodec.fromBundleJson(
            JSONObject(TavernPresetPromptBundleCodec.toJson(bundle))
        )
        assertFalse(requireNotNull(restored).useSysprompt)
    }

    @Test
    fun continuePrefillDefaultsOnAndRoundTrips() {
        val defaulted = requireNotNull(
            TavernPresetPromptBundleCodec.fromPresetRoot(
                JSONObject("""{"prompts":[{"identifier":"main","content":"主提示"}]}""")
            )
        )
        assertTrue(defaulted.continuePrefill)

        val off = requireNotNull(
            TavernPresetPromptBundleCodec.fromPresetRoot(
                JSONObject(
                    """{"continue_prefill":false,"prompts":[{"identifier":"main","content":"主提示"}]}"""
                )
            )
        )
        assertFalse(off.continuePrefill)
        assertFalse(
            requireNotNull(
                TavernPresetPromptBundleCodec.fromBundleJson(
                    JSONObject(TavernPresetPromptBundleCodec.toJson(off))
                )
            ).continuePrefill
        )
    }
    @Test
    fun systemPromptCanBeExcludedWhenTheCallerPlacesItBeforeTheCard() {
        val bundle = requireNotNull(TavernPresetPromptBundleCodec.fromPresetRoot(tavernRoot()))
        val plan = TavernPresetPromptPlan(
            presetName = "Tavern 预设",
            systemPrompt = bundle.systemPrompt,
            jailbreakPrompt = bundle.jailbreakPrompt,
            entries = bundle.entries
        )

        assertTrue(plan.render("", 10_000).text.contains("系统提示"))
        assertFalse(plan.render("", 10_000, includeSystemPrompt = false).text.contains("系统提示"))
        assertTrue(plan.render("", 10_000, includeSystemPrompt = false).text.contains("主提示"))
    }

    @Test
    fun disabledRowsAreRemovedAtImportTime() {
        val root = JSONObject(
            """
            {
              "prompts": [
                {"identifier": "main", "content": "主提示"},
                {"identifier": "off", "content": "禁用提示"}
              ],
              "prompt_order": [{"order": [
                {"identifier": "main", "enabled": true},
                {"identifier": "off", "enabled": false}
              ]}]
            }
            """.trimIndent()
        )

        val bundle = requireNotNull(TavernPresetPromptBundleCodec.fromPresetRoot(root))
        assertEquals(listOf("main"), bundle.entries.map { it.identifier })
        assertEquals(listOf("main"), bundle.entries.filter { it.enabled }.map { it.identifier })
    }

    @Test
    fun renderPlacesWorldBookAtItsAnchorExactlyOnce() {
        val bundle = requireNotNull(TavernPresetPromptBundleCodec.fromPresetRoot(tavernRoot()))
        val plan = TavernPresetPromptPlan(
            presetName = "Tavern 预设",
            systemPrompt = bundle.systemPrompt,
            jailbreakPrompt = bundle.jailbreakPrompt,
            entries = bundle.entries
        )

        val rendered = plan.render(worldBookContext = "【龙门设定】", maxChars = 10_000)
        val text = rendered.text

        assertTrue(rendered.includesWorldBook)
        assertEquals(1, Regex(Regex.escape("【龙门设定】")).findAll(text).count())
        val loreIndex = text.indexOf("【龙门设定】")
        val mainIndex = text.indexOf("主提示")
        val jailbreakIndex = text.indexOf("越狱提示")
        assertTrue(mainIndex in 0 until loreIndex)
        assertTrue(loreIndex < jailbreakIndex)
        assertFalse(text.contains("禁用提示"))
        assertFalse(text.contains("角色描述标记"))
    }

    @Test
    fun worldBookIsAppendedWhenThePresetHasNoAnchor() {
        val bundle = TavernPresetPromptBundle(
            entries = listOf(
                TavernPresetPromptBundleEntry(identifier = "main", content = "主提示")
            )
        )
        val plan = TavernPresetPromptPlan(
            presetName = "无锚点",
            systemPrompt = null,
            jailbreakPrompt = null,
            entries = bundle.entries
        )

        val rendered = plan.render("世界书", 10_000)
        assertTrue(rendered.includesWorldBook)
        assertTrue(rendered.text.endsWith("世界书"))
    }

    @Test
    fun paramsJsonRoundTripKeepsTheBundle() {
        val bundle = requireNotNull(TavernPresetPromptBundleCodec.fromPresetRoot(tavernRoot()))
        val params = JSONObject()
            .put(TavernPresetPromptBundleCodec.PARAMS_KEY, TavernPresetPromptBundleCodec.toJson(bundle))
            .toString()

        val parsed = requireNotNull(TavernPresetPromptBundleCodec.parseParamsJson(params))
        assertEquals(bundle.entries.map { it.identifier }, parsed.entries.map { it.identifier })
        assertEquals(bundle.systemPrompt, parsed.systemPrompt)
        assertEquals(bundle.jailbreakPrompt, parsed.jailbreakPrompt)
    }

    @Test
    fun legacyPromptAppendixBecomesARenderableBlock() {
        val bundle = requireNotNull(TavernPresetPromptBundleCodec.fromAppendix("旧版拍平提示"))
        val plan = TavernPresetPromptPlan("旧预设", null, null, bundle.entries)
        assertEquals("旧版拍平提示\n\n世界书", plan.render("世界书", 10_000).text)
    }

    @Test
    fun truncationIsVisibleAndBounded() {
        val bundle = TavernPresetPromptBundle(
            entries = listOf(
                TavernPresetPromptBundleEntry(identifier = "main", content = "长".repeat(5_000))
            )
        )
        val rendered = TavernPresetPromptPlan("长预设", null, null, bundle.entries)
            .render("", maxChars = 1_024)

        assertTrue(rendered.text.length <= 1_024 + "\n\n[预设提示已按上下文预算截断]".length)
        assertTrue(rendered.text.endsWith("[预设提示已按上下文预算截断]"))
    }

    @Test
    fun legacySystemPromptIdenticalToMainEntryIsNotSentTwice() {
        val root = JSONObject(
            """
            {
              "prompts": [
                {"identifier": "main", "content": "主提示"},
                {"identifier": "jailbreak", "content": "越狱提示"}
              ],
              "prompt_order": [{"order": [
                {"identifier": "main", "enabled": true},
                {"identifier": "jailbreak", "enabled": true}
              ]}],
              "system_prompt": "主提示",
              "jailbreak_prompt": "越狱提示"
            }
            """.trimIndent()
        )
        val bundle = requireNotNull(TavernPresetPromptBundleCodec.fromPresetRoot(root))
        val plan = TavernPresetPromptPlan("去重", bundle.systemPrompt, bundle.jailbreakPrompt, bundle.entries)

        assertNull(bundle.systemPrompt)
        assertNull(bundle.jailbreakPrompt)
        val text = plan.render("", 10_000).text
        assertEquals(1, Regex("主提示").findAll(text).count())
        assertEquals(1, Regex("越狱提示").findAll(text).count())
    }

    @Test
    fun absoluteDepthPromptsTravelAsMessagesInsteadOfSystemText() {
        val root = JSONObject(
            """
            {
              "prompts": [
                {"identifier": "main", "content": "主提示"},
                {"identifier": "deep", "content": "深度注入", "injection_position": 1, "injection_depth": 2, "role": "user"}
              ],
              "prompt_order": [{"order": [
                {"identifier": "main", "enabled": true},
                {"identifier": "deep", "enabled": true}
              ]}]
            }
            """.trimIndent()
        )
        val bundle = requireNotNull(TavernPresetPromptBundleCodec.fromPresetRoot(root))
        val plan = TavernPresetPromptPlan("深度", bundle.systemPrompt, bundle.jailbreakPrompt, bundle.entries)

        assertFalse(plan.render("", 10_000).text.contains("深度注入"))
        val injection = plan.depthInjections().single()
        assertEquals("深度注入", injection.content)
        assertEquals(2, injection.depth)
        assertEquals("user", injection.role)
    }

    @Test
    fun assistantPrefillIsParsedRoundTrippedAndAppendedAsATrailingTurn() {
        val root = JSONObject(
            """
            {
              "assistant_prefill": "继续：",
              "prompts": [{"identifier": "main", "content": "主提示"}],
              "prompt_order": [{"order": [{"identifier": "main", "enabled": true}]}]
            }
            """.trimIndent()
        )
        val bundle = requireNotNull(TavernPresetPromptBundleCodec.fromPresetRoot(root))
        assertEquals("继续：", bundle.assistantPrefill)

        val params = JSONObject()
            .put(TavernPresetPromptBundleCodec.PARAMS_KEY, TavernPresetPromptBundleCodec.toJson(bundle))
            .toString()
        assertEquals(
            "继续：",
            requireNotNull(TavernPresetPromptBundleCodec.parseParamsJson(params)).assistantPrefill
        )

        val original = listOf(ChatMessage(role = Role.USER, content = "你好"))
        val withPrefill = original.withAssistantPrefill("继续：")
        assertEquals(2, withPrefill.size)
        assertEquals(Role.ASSISTANT, withPrefill.last().role)
        assertEquals("继续：", withPrefill.last().content)
        assertEquals(1, original.size)
        assertEquals(1, original.withAssistantPrefill("   ").size)
    }

    @Test
    fun wrapInQuotesIsParsedRoundTrippedAndOnlyWrapsUserTurns() {
        val root = JSONObject(
            """
            {
              "wrap_in_quotes": true,
              "prompts": [{"identifier": "main", "content": "主提示"}],
              "prompt_order": [{"order": [{"identifier": "main", "enabled": true}]}]
            }
            """.trimIndent()
        )
        val bundle = requireNotNull(TavernPresetPromptBundleCodec.fromPresetRoot(root))
        assertTrue(bundle.wrapInQuotes)

        val params = JSONObject()
            .put(TavernPresetPromptBundleCodec.PARAMS_KEY, TavernPresetPromptBundleCodec.toJson(bundle))
            .toString()
        assertTrue(requireNotNull(TavernPresetPromptBundleCodec.parseParamsJson(params)).wrapInQuotes)

        val messages = listOf(
            ChatMessage(role = Role.USER, content = "你好"),
            ChatMessage(role = Role.ASSISTANT, content = "在")
        )
        val quoted = messages.withPresetUserQuotes(true)
        assertEquals("\"你好\"", quoted.first().content)
        assertEquals("在", quoted.last().content)
        assertEquals(messages, messages.withPresetUserQuotes(false))

        val alreadyQuoted = listOf(ChatMessage(role = Role.USER, content = "\"你好\""))
        assertEquals(alreadyQuoted, alreadyQuoted.withPresetUserQuotes(true))
    }

    private fun tavernRoot(): JSONObject = JSONObject(
        """
        {
          "prompts": [
            {"identifier": "main", "content": "主提示"},
            {"identifier": "worldInfoBefore", "content": "", "marker": true},
            {"identifier": "charDescription", "content": "角色描述标记", "marker": true},
            {"identifier": "jailbreak", "content": "越狱内容"},
            {"identifier": "disabled", "content": "禁用提示"}
          ],
          "prompt_order": [{"character_id": 100000, "order": [
            {"identifier": "main", "enabled": true},
            {"identifier": "worldInfoBefore", "enabled": true},
            {"identifier": "charDescription", "enabled": true},
            {"identifier": "jailbreak", "enabled": true},
            {"identifier": "disabled", "enabled": false}
          ]}],
          "system_prompt": "系统提示",
          "jailbreak_prompt": "越狱提示"
        }
        """.trimIndent()
    )
}
