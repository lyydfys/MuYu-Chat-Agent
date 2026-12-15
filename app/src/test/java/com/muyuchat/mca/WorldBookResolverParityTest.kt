package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldBookResolverParityTest {

    @Test
    fun matchWholeWordsDoesNotTriggerInsideLatinWords() {
        val book = worldBook(
            entry("cat", listOf("cat"), "猫的设定", matchWholeWords = true)
        )

        assertTrue(select(book, "concatenate").selectedEntryIds.isEmpty())
        assertEquals(listOf("cat"), select(book, "a cat sat").selectedEntryIds)
    }

    @Test
    fun excludeKeysSuppressAnOtherwiseMatchingEntry() {
        val book = worldBook(
            entry("dragon", listOf("dragon"), "龙的设定", excludeKeys = listOf("dead"))
        )

        val excluded = select(book, "the dragon is dead")
        assertTrue(excluded.selectedEntryIds.isEmpty())
        assertEquals(listOf("exclude_key"), excluded.skippedSources.map { it.reason })

        assertEquals(listOf("dragon"), select(book, "the dragon lives").selectedEntryIds)
    }

    @Test
    fun selectiveLogicSupportsAndAllAndNotAny() {
        val andAll = worldBook(
            entry(
                "all",
                listOf("aaa"),
                "全部命中",
                selective = true,
                secondaryKeys = listOf("bbb", "ccc"),
                selectiveLogic = WorldBookSelectiveLogic.AND_ALL
            )
        )
        assertTrue(select(andAll, "aaa bbb").selectedEntryIds.isEmpty())
        assertEquals(listOf("all"), select(andAll, "aaa bbb ccc").selectedEntryIds)

        val notAny = worldBook(
            entry(
                "none",
                listOf("aaa"),
                "排除命中",
                selective = true,
                secondaryKeys = listOf("bbb"),
                selectiveLogic = WorldBookSelectiveLogic.NOT_ANY
            )
        )
        assertEquals(listOf("none"), select(notAny, "aaa").selectedEntryIds)
        assertTrue(select(notAny, "aaa bbb").selectedEntryIds.isEmpty())
    }

    @Test
    fun probabilityZeroNeverActivatesAndHundredAlwaysDoes() {
        val never = worldBook(
            entry("never", listOf("dragon"), "不会触发", probability = 0, useProbability = true)
        )
        val always = worldBook(
            entry("always", listOf("dragon"), "一定触发", probability = 100, useProbability = true)
        )

        assertTrue(select(never, "dragon", random = Random(1)).selectedEntryIds.isEmpty())
        assertEquals(listOf("always"), select(always, "dragon", random = Random(1)).selectedEntryIds)
    }

    @Test
    fun recursionActivatesEntriesFoundInSelectedContentUnlessPrevented() {
        val book = worldBook(
            entry("dragon", listOf("dragon"), "巨龙统治着龙门。"),
            entry("longmen", listOf("龙门"), "龙门是一座城。")
        )
        assertEquals(setOf("dragon", "longmen"), select(book, "dragon").selectedEntryIds.toSet())

        val prevented = worldBook(
            entry("dragon", listOf("dragon"), "巨龙统治着龙门。"),
            entry("longmen", listOf("龙门"), "龙门是一座城。", preventRecursion = true)
        )
        assertEquals(listOf("dragon"), select(prevented, "dragon").selectedEntryIds)
    }

    @Test
    fun depthEntriesAreReturnedSeparatelyFromTheSystemBlock() {
        val book = worldBook(
            entry(
                "deep",
                listOf("dragon"),
                "深层设定：龙怕水。",
                position = WorldBookPosition.AT_DEPTH,
                depth = 2,
                role = "user"
            )
        )

        val selection = select(book, "dragon")
        assertEquals(listOf("deep"), selection.selectedEntryIds)
        assertFalse(selection.context.contains("深层设定"))
        assertEquals(1, selection.depthInjections.size)
        assertEquals("user", selection.depthInjections.single().role)
        assertEquals(2, selection.depthInjections.single().depth)
    }

    @Test
    fun perEntryScanDepthLimitsTheWindow() {
        val book = worldBook(entry("city", listOf("杭州"), "杭州设定", scanDepth = 1))
        val messages = listOf(
            ChatMessage(Role.USER, "杭州有什么好玩的"),
            ChatMessage(Role.ASSISTANT, "很多。"),
            ChatMessage(Role.USER, "继续说")
        )

        assertTrue(select(book, messages).selectedEntryIds.isEmpty())

        val unbounded = worldBook(entry("city", listOf("杭州"), "杭州设定"))
        assertEquals(listOf("city"), select(unbounded, messages).selectedEntryIds)
    }

    @Test
    fun budgetRejectionIsReportedWithTheBudgetReason() {
        val book = worldBook(
            entry("long", listOf("dragon"), "龙".repeat(500))
        )
        val selection = WorldBookResolver.select(
            books = listOf(book),
            messages = listOf(ChatMessage(Role.USER, "dragon")),
            assistantId = "assistant",
            chatSessionId = "chat",
            tokenBudget = 10
        )

        assertTrue(selection.selectedEntryIds.isEmpty())
        assertEquals(listOf("budget"), selection.skippedSources.map { it.reason })
    }

    @Test
    fun codecImportsTavernPositionProbabilityAndReportsUnappliedFields() {
        val parsed = WorldBookCodec.parse(
            rawJson = """
                {
                  "name": "Tavern 世界书",
                  "entries": [
                    {
                      "uid": "deep",
                      "key": ["龙门"],
                      "comment": "龙门城",
                      "content": "龙门是一座城。",
                      "position": 4,
                      "depth": 6,
                      "probability": 35,
                      "useProbability": true,
                      "match_whole_words": true,
                      "exclude_keys": ["废墟"],
                      "selective": true,
                      "keysecondary": ["客栈"],
                      "selectiveLogic": 3,
                      "role": 1,
                      "scan_depth": 8,
                      "sticky": 3,
                      "vectorized": true,
                      "group": "龙门组"
                    }
                  ]
                }
            """.trimIndent(),
            scope = WorldBookScope.GLOBAL
        )

        assertTrue(parsed.isSuccess)
        val entry = requireNotNull(parsed.book).entries.single()
        assertEquals("龙门城", entry.title)
        assertEquals(WorldBookPosition.AT_DEPTH, entry.position)
        assertEquals(6, entry.depth)
        assertEquals(35, entry.probability)
        assertTrue(entry.useProbability)
        assertTrue(entry.matchWholeWords)
        assertEquals(listOf("废墟"), entry.excludeKeys)
        assertEquals(WorldBookSelectiveLogic.AND_ALL, entry.selectiveLogic)
        assertEquals("user", entry.role)
        assertEquals(8, entry.scanDepth)
        assertTrue(parsed.warnings.any { it.contains("vectorized") })
        assertFalse(parsed.warnings.any { it.contains("sticky") })
    }

    @Test
    fun explicitPositionsSplitAroundTheCharacterAndDepth() {
        val book = worldBook(
            entry("before", listOf("龙门"), "角色前设定", position = WorldBookPosition.BEFORE_CHARACTER),
            entry("after", listOf("龙门"), "角色后设定", position = WorldBookPosition.AFTER_CHARACTER),
            entry("beforeNote", listOf("龙门"), "作者注前设定", position = WorldBookPosition.BEFORE_AUTHOR_NOTE),
            entry("afterNote", listOf("龙门"), "作者注后设定", position = WorldBookPosition.AFTER_AUTHOR_NOTE),
            entry("beforeEx", listOf("龙门"), "示例前设定", position = WorldBookPosition.BEFORE_EXAMPLES),
            entry("afterEx", listOf("龙门"), "示例后设定", position = WorldBookPosition.AFTER_EXAMPLES),
            entry("deep", listOf("龙门"), "深度设定", position = WorldBookPosition.AT_DEPTH, depth = 2),
            entry("legacy", listOf("龙门"), "旧条目设定")
        )

        val selection = select(book, "龙门")

        assertTrue(selection.beforeCharacterContext.contains("角色前设定"))
        assertTrue(selection.afterCharacterContext.contains("角色后设定"))
        assertTrue(selection.beforeAuthorNoteContext.contains("作者注前设定"))
        assertTrue(selection.afterAuthorNoteContext.contains("作者注后设定"))
        assertTrue(selection.beforeExamplesContext.contains("示例前设定"))
        assertTrue(selection.afterExamplesContext.contains("示例后设定"))
        assertTrue(selection.context.contains("旧条目设定"))
        assertFalse(selection.context.contains("角色前设定"))
        assertFalse(selection.context.contains("角色后设定"))
        assertFalse(selection.context.contains("作者注前设定"))
        assertFalse(selection.context.contains("作者注后设定"))
        assertFalse(selection.context.contains("示例前设定"))
        assertFalse(selection.context.contains("示例后设定"))
        assertEquals(1, selection.depthInjections.size)
        assertEquals("深度设定", selection.depthInjections.single().content)
    }

    private fun select(
        book: WorldBookRecord,
        text: String,
        random: Random = Random(7)
    ): WorldBookSelection = select(book, listOf(ChatMessage(Role.USER, text)), random)

    private fun select(
        book: WorldBookRecord,
        messages: List<ChatMessage>,
        random: Random = Random(7)
    ): WorldBookSelection = WorldBookResolver.select(
        books = listOf(book),
        messages = messages,
        assistantId = "assistant",
        chatSessionId = "chat",
        tokenBudget = 4_096,
        random = random
    )

    @Test
    fun aTriggeredGroupActivatesExactlyOneMember() {
        val book = worldBook(
            entry("low", listOf("龙门"), "低优先级设定", priority = 1, group = "龙门组"),
            entry("high", listOf("龙门"), "高优先级设定", priority = 10, group = "龙门组")
        )

        val selected = select(book, "龙门").selectedEntryIds

        assertEquals(1, selected.size)
        assertTrue(selected.single() in setOf("low", "high"))
    }

    @Test
    fun groupScoringFavoursTheHigherWeight() {
        val book = worldBook(
            entry("low", listOf("龙门"), "低权重设定", group = "龙门组", weight = 1, useGroupScoring = true),
            entry("high", listOf("龙门"), "高权重设定", group = "龙门组", weight = 1_000, useGroupScoring = true)
        )

        val highWins = (0 until 40).count { seed ->
            select(book, "龙门", Random(seed)).selectedEntryIds == listOf("high")
        }

        assertTrue(highWins >= 35)
    }

    @Test
    fun bookLevelScanDepthAppliesWhenTheEntryHasNoOwnDepth() {
        val messages = listOf(
            ChatMessage(Role.USER, "dragon 出现"),
            ChatMessage(Role.ASSISTANT, "它看向你"),
            ChatMessage(Role.USER, "无关的新问题")
        )

        val shallow = worldBook(
            entry("dragon", listOf("dragon"), "龙的设定"),
            scanDepth = 1
        )
        val deep = worldBook(
            entry("dragon", listOf("dragon"), "龙的设定"),
            scanDepth = 3
        )

        assertTrue(select(shallow, messages).selectedEntryIds.isEmpty())
        assertEquals(listOf("dragon"), select(deep, messages).selectedEntryIds)
    }

    private fun worldBook(
        vararg entries: WorldBookEntry,
        scanDepth: Int? = null
    ): WorldBookRecord = WorldBookRecord(
        name = "parity",
        scope = WorldBookScope.CHAT,
        chatSessionId = "chat",
        entries = entries.toList(),
        scanDepth = scanDepth
    )

    private fun entry(
        id: String,
        keys: List<String>,
        content: String,
        constant: Boolean = false,
        selective: Boolean = false,
        secondaryKeys: List<String> = emptyList(),
        selectiveLogic: WorldBookSelectiveLogic = WorldBookSelectiveLogic.AND_ANY,
        matchWholeWords: Boolean = false,
        excludeKeys: List<String> = emptyList(),
        position: WorldBookPosition? = null,
        depth: Int = 4,
        priority: Int = 0,
        group: String = "",
        weight: Int = 100,
        useGroupScoring: Boolean = false,
        probability: Int = 100,
        useProbability: Boolean = false,
        role: String = "system",
        scanDepth: Int? = null,
        preventRecursion: Boolean = false,
        excludeRecursion: Boolean = false
    ): WorldBookEntry = WorldBookEntry(
        id = id,
        keys = keys,
        secondaryKeys = secondaryKeys,
        content = content,
        constant = constant,
        selective = selective,
        selectiveLogic = selectiveLogic,
        matchWholeWords = matchWholeWords,
        excludeKeys = excludeKeys,
        position = position,
        depth = depth,
        priority = priority,
        group = group,
        weight = weight,
        useGroupScoring = useGroupScoring,
        probability = probability,
        useProbability = useProbability,
        role = role,
        scanDepth = scanDepth,
        preventRecursion = preventRecursion,
        excludeRecursion = excludeRecursion
    )
}
