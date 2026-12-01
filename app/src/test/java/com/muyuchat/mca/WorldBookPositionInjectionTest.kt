package com.muyuchat.mca

import com.muyuchat.core.engine.GenerationParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldBookPositionInjectionTest {

    @Test
    fun beforeAndAfterCharacterWrapTheRoleCardWithoutMutatingIt() {
        val original = GenerationParams(systemPrompt = "角色卡")

        val positioned = original.withWorldBookPositions(
            beforeCharacter = "[World book]\n角色前设定",
            afterCharacter = "[World book]\n角色后设定"
        )

        assertEquals(
            "[World book]\n角色前设定\n\n角色卡\n\n[World book]\n角色后设定",
            positioned.systemPrompt
        )
        assertEquals("角色卡", original.systemPrompt)
    }

    @Test
    fun examplesLoreIsInsertedInsideTheCardsExampleSection() {
        val original = GenerationParams(
            systemPrompt = "角色描述：\nA\n\n示例对话：\n用户：你好\n助手：在"
        )

        val positioned = original.withWorldBookPositions(
            beforeCharacter = "",
            afterCharacter = "",
            beforeExamples = "示例前设定",
            afterExamples = "示例后设定"
        )

        val text = positioned.systemPrompt
        assertTrue(text.indexOf("示例前设定") < text.indexOf("示例对话："))
        assertTrue(text.indexOf("示例后设定") > text.indexOf("助手：在"))
    }

    @Test
    fun afterExamplesUsesThePostHistoryAnchorWhenPresent() {
        val original = GenerationParams(
            systemPrompt = "角色描述\n\n示例对话：\n用户：你好\n助手：在\n\n后置指令：保持角色"
        )

        val positioned = original.withWorldBookPositions(
            beforeCharacter = "",
            afterCharacter = "",
            afterExamples = "示例后设定",
            postHistoryAnchor = "后置指令：保持角色"
        )

        val text = positioned.systemPrompt
        assertTrue(text.indexOf("示例后设定") > text.indexOf("助手：在"))
        assertTrue(text.indexOf("示例后设定") < text.indexOf("后置指令：保持角色"))
    }

    @Test
    fun examplesLoreFallsBackToCardBoundariesWithoutAnExampleLabel() {
        val original = GenerationParams(systemPrompt = "没有示例段的角色卡")

        val positioned = original.withWorldBookPositions(
            beforeCharacter = "",
            afterCharacter = "",
            beforeExamples = "示例前设定",
            afterExamples = "示例后设定"
        )

        assertEquals(
            "示例前设定\n\n没有示例段的角色卡\n\n示例后设定",
            positioned.systemPrompt
        )
    }

    @Test
    fun noPositionedEntriesReturnsTheSameParams() {
        val original = GenerationParams(systemPrompt = "角色卡")

        assertSame(original, original.withWorldBookPositions("", "   "))
    }
}
