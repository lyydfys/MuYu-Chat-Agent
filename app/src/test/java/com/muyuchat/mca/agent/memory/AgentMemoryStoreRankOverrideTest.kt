package com.muyuchat.mca.agent.memory

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentMemoryStoreRankOverrideTest {

    @Test
    fun validRankOverrideIsAdoptedDirectlyWithoutRegressingScope() = runBlocking {
        val persistence = InMemoryAgentMemoryPersistence()
        persistence.seedSpace("space-1")
        persistence.seedItem("mem-1", "space-1", "alpha beta item one")
        persistence.seedItem("mem-2", "space-1", "alpha beta beta item two")
        var overrideCalls = 0
        val store = AgentMemoryStore(
            persistence = persistence,
            clock = { AgentMemoryTestFixtures.NOW },
            idFactory = AgentMemoryTestFixtures.sequentialIds(),
            rankOverride = { _, _, candidates, _ ->
                overrideCalls += 1
                candidates.reversed().mapIndexed { idx, chunk ->
                    AgentMemoryLexicalRanker.Ranked(chunk, score = 100 - idx)
                }
            }
        )
        val grant = AgentMemoryReadGrant(taskId = "t1", spaceIds = listOf("space-1"))
        val found = store.search(grant, requestedSpaceId = null, query = "alpha", maxItems = 5) as AgentMemorySearchOutcome.Found
        assertEquals(1, overrideCalls)
        assertEquals(2, found.result.citations.size)
        assertEquals(100, found.result.citations.first().score)
    }

    @Test
    fun foreignOrDuplicateChunkInRankOverrideFallsBackToKotlinRanker() = runBlocking {
        val persistence = InMemoryAgentMemoryPersistence()
        persistence.seedSpace("space-1")
        persistence.seedItem("mem-1", "space-1", "alpha valid note")
        val foreignChunk = AgentMemoryChunkRecord(
            chunkId = "foreign-chunk",
            memoryId = "foreign-item",
            spaceId = "other-space",
            position = 0,
            text = "alpha secret",
            contentHash = "h",
            estimatedTokens = 2,
            sourceHash = "s"
        )
        val store = AgentMemoryStore(
            persistence = persistence,
            clock = { AgentMemoryTestFixtures.NOW },
            idFactory = AgentMemoryTestFixtures.sequentialIds(),
            rankOverride = { _, _, _, _ ->
                listOf(AgentMemoryLexicalRanker.Ranked(foreignChunk, score = 999))
            }
        )
        val grant = AgentMemoryReadGrant(taskId = "t1", spaceIds = listOf("space-1"))
        val found = store.search(grant, requestedSpaceId = null, query = "alpha", maxItems = 5) as AgentMemorySearchOutcome.Found
        assertEquals(1, found.result.citations.size)
        assertTrue(found.result.citations.all { it.spaceId == "space-1" })
        assertTrue(found.result.citations.none { it.chunkId == "foreign-chunk" })
    }
}
