package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldBookActivationTest {

    private val book = WorldBookRecord(
        name = "activation",
        entries = listOf(
            WorldBookEntry(
                id = "dragon",
                keys = listOf("dragon"),
                content = "龙 lore",
                sticky = 2,
                cooldown = 0
            )
        )
    )

    @Test
    fun stickyKeepsAnEntryForTheConfiguredNumberOfFollowingTurns() {
        val store = WorldBookActivationStore()
        fun select(turn: String, text: String): WorldBookSelection =
            store.select("session", turn) { activation ->
                WorldBookResolver.select(
                    books = listOf(book),
                    messages = listOf(userMessage(text, turn)),
                    assistantId = "assistant",
                    chatSessionId = "session",
                    tokenBudget = 10_000,
                    activation = activation
                )
            }

        assertTrue(select("t1", "dragon").selectedEntryIds.contains("dragon"))
        assertTrue(select("t2", "nothing").selectedEntryIds.contains("dragon"))
        assertTrue(select("t3", "nothing").selectedEntryIds.contains("dragon"))
        assertTrue(select("t4", "nothing").selectedEntryIds.isEmpty())
    }

    @Test
    fun cooldownSuppressesReactivationUntilItsWindowEnds() {
        val cooling = WorldBookRecord(
            name = "cooling",
            entries = listOf(
                WorldBookEntry(
                    id = "dragon",
                    keys = listOf("dragon"),
                    content = "龙 lore",
                    sticky = 0,
                    cooldown = 2
                )
            )
        )
        val store = WorldBookActivationStore()
        fun select(turn: String): WorldBookSelection =
            store.select("session", turn) { activation ->
                WorldBookResolver.select(
                    books = listOf(cooling),
                    messages = listOf(userMessage("dragon", turn)),
                    assistantId = "assistant",
                    chatSessionId = "session",
                    tokenBudget = 10_000,
                    activation = activation
                )
            }

        assertTrue(select("t1").selectedEntryIds.contains("dragon"))
        assertTrue(select("t2").selectedEntryIds.isEmpty())
        assertTrue(select("t3").selectedEntryIds.isEmpty())
        assertTrue(select("t4").selectedEntryIds.contains("dragon"))
        assertEquals("cooldown", select("t5").skippedSources.single().reason)
    }

    @Test
    fun delaySuppressesFirstActivationUntilTheConfiguredTurn() {
        val delayed = WorldBookRecord(
            name = "delayed",
            entries = listOf(
                WorldBookEntry(
                    id = "dragon",
                    keys = listOf("dragon"),
                    content = "龙 lore",
                    delay = 2
                )
            )
        )
        val store = WorldBookActivationStore()
        fun select(turn: String): WorldBookSelection =
            store.select("session", turn) { activation ->
                WorldBookResolver.select(
                    books = listOf(delayed),
                    messages = listOf(userMessage("dragon", turn)),
                    assistantId = "assistant",
                    chatSessionId = "session",
                    tokenBudget = 10_000,
                    activation = activation
                )
            }

        assertTrue(select("t1").selectedEntryIds.isEmpty())
        assertEquals("delay", select("t1").skippedSources.single().reason)
        assertTrue(select("t2").selectedEntryIds.contains("dragon"))
    }

    @Test
    fun sameTurnKeyReusesTheSelectionWithoutAdvancingStickyState() {
        val store = WorldBookActivationStore()
        fun select(turn: String, text: String): WorldBookSelection =
            store.select("session", turn) { activation ->
                WorldBookResolver.select(
                    books = listOf(book),
                    messages = listOf(userMessage(text, turn)),
                    assistantId = "assistant",
                    chatSessionId = "session",
                    tokenBudget = 10_000,
                    activation = activation
                )
            }

        val first = select("t1", "dragon")
        val repeat = select("t1", "dragon")
        assertSame(first, repeat)

        assertTrue(select("t2", "nothing").selectedEntryIds.contains("dragon"))
        assertTrue(select("t3", "nothing").selectedEntryIds.contains("dragon"))
        assertTrue(select("t4", "nothing").selectedEntryIds.isEmpty())
    }

    @Test
    fun stickyStateSurvivesStoreRecreationThroughPersistence() {
        val persistence = InMemoryActivationPersistence()
        fun select(store: WorldBookActivationStore, turn: String, text: String): WorldBookSelection =
            store.select("session", turn) { activation ->
                WorldBookResolver.select(
                    books = listOf(book),
                    messages = listOf(userMessage(text, turn)),
                    assistantId = "assistant",
                    chatSessionId = "session",
                    tokenBudget = 10_000,
                    activation = activation
                )
            }

        assertTrue(
            select(WorldBookActivationStore(persistence = persistence), "t1", "dragon")
                .selectedEntryIds.contains("dragon")
        )

        val recreated = WorldBookActivationStore(persistence = persistence)
        assertTrue(select(recreated, "t2", "nothing").selectedEntryIds.contains("dragon"))
        assertTrue(select(recreated, "t3", "nothing").selectedEntryIds.contains("dragon"))
        assertTrue(select(recreated, "t4", "nothing").selectedEntryIds.isEmpty())
    }

    @Test
    fun filePersistenceRoundTripsSessions() {
        val file = File.createTempFile("mca-world-book-activation", ".json")
        file.delete()
        try {
            WorldBookActivationFilePersistence(file).save(
                mapOf(
                    "session" to PersistedWorldBookActivationSession(
                        turnIndex = 7,
                        lastTurnKey = "t7",
                        entries = listOf(
                            PersistedWorldBookActivationEntry(
                                bookId = "book",
                                entryId = "dragon",
                                stickyRemaining = 2,
                                cooldownUntil = 9
                            )
                        )
                    )
                )
            )

            val loaded = WorldBookActivationFilePersistence(file).load()
            val session = requireNotNull(loaded["session"])
            assertEquals(7, session.turnIndex)
            assertEquals("t7", session.lastTurnKey)
            val entry = session.entries.single()
            assertEquals("book", entry.bookId)
            assertEquals("dragon", entry.entryId)
            assertEquals(2, entry.stickyRemaining)
            assertEquals(9, entry.cooldownUntil)
        } finally {
            file.delete()
        }
    }

    private class InMemoryActivationPersistence : WorldBookActivationPersistence {
        private var saved: Map<String, PersistedWorldBookActivationSession> = emptyMap()

        override fun load(): Map<String, PersistedWorldBookActivationSession> = saved

        override fun save(sessions: Map<String, PersistedWorldBookActivationSession>) {
            saved = sessions.toMap()
        }
    }

    private fun userMessage(content: String, turn: String): ChatMessage =
        ChatMessage(
            role = Role.USER,
            content = content,
            createdAt = turn.removePrefix("t").toLongOrNull() ?: 0L
        )
}
