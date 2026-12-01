package com.muyuchat.core.agent.runtime.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Retraction of not-yet-drained interjections (T8).
 *
 * Scope: the buffer's own contract only. Delivery timing, pairing with tool calls and the owner's
 * command guards live in [AgentOwnerInterjectionCommandsTest] and are not claimed here.
 */
class AgentInterjectionRetractionTest {

    private fun queue() = AgentInterjectionQueue(SequentialAgentIdGenerator("q"))

    private fun acceptedId(result: AgentInterjectionEnqueue): String {
        assertTrue("expected an accepted enqueue, got $result", result is AgentInterjectionEnqueue.Accepted)
        return (result as AgentInterjectionEnqueue.Accepted).id
    }

    @Test
    fun `withdraw removes only the targeted entry and keeps arrival order`() {
        val queue = queue()
        val first = acceptedId(queue.enqueueEntry("先看日志", atMillis = 1))
        val second = acceptedId(queue.enqueueEntry("别改配置", atMillis = 2))
        val third = acceptedId(queue.enqueueEntry("顺便跑测试", atMillis = 3))

        assertEquals(AgentInterjectionMutation.Withdrawn(second), queue.withdraw(second))

        // Only the middle entry is gone; the other two keep their own ids and their arrival order.
        assertEquals(listOf(first, third), queue.pendingEntries().map { it.id })
        assertEquals(listOf("先看日志", "顺便跑测试"), queue.pending())
    }

    @Test
    fun `repeated withdraw of the same id is idempotent`() {
        val queue = queue()
        val id = acceptedId(queue.enqueueEntry("撤回我", atMillis = 1))

        assertEquals(AgentInterjectionMutation.Withdrawn(id), queue.withdraw(id))
        // A retried tap must not turn into an error, and must not withdraw anything else.
        assertEquals(AgentInterjectionMutation.Withdrawn(id), queue.withdraw(id))
        assertTrue(queue.isEmpty())
    }

    @Test
    fun `two identical texts are addressable independently`() {
        val queue = queue()
        val first = acceptedId(queue.enqueueEntry("重试这一步", atMillis = 1))
        val second = acceptedId(queue.enqueueEntry("重试这一步", atMillis = 2))

        queue.withdraw(second)

        // Text matching would have removed the wrong duplicate; id matching removes exactly one.
        assertEquals(listOf(first), queue.pendingEntries().map { it.id })
        assertEquals(listOf("重试这一步"), queue.pending())
    }

    @Test
    fun `edit keeps the id and the queue position`() {
        val queue = queue()
        val first = acceptedId(queue.enqueueEntry("先看日志", atMillis = 1))
        val second = acceptedId(queue.enqueueEntry("别改配置", atMillis = 2))
        val third = acceptedId(queue.enqueueEntry("顺便跑测试", atMillis = 3))

        assertEquals(AgentInterjectionMutation.Edited(second, "只改标题"), queue.edit(second, "只改标题"))

        // Same count, same ids, same order: an edited instruction is not a new instruction.
        assertEquals(listOf(first, second, third), queue.pendingEntries().map { it.id })
        assertEquals(listOf("先看日志", "只改标题", "顺便跑测试"), queue.pending())
        // And the edited text is what the step boundary hands to the loop.
        assertEquals(listOf("先看日志", "只改标题", "顺便跑测试"), queue.drainAtStepBoundary())
    }

    @Test
    fun `editing with the same text again succeeds`() {
        val queue = queue()
        val id = acceptedId(queue.enqueueEntry("原始文案", atMillis = 1))

        assertEquals(AgentInterjectionMutation.Edited(id, "新文案"), queue.edit(id, "新文案"))
        assertEquals(AgentInterjectionMutation.Edited(id, "新文案"), queue.edit(id, "新文案"))
    }

    @Test
    fun `withdraw after the step boundary is refused with a typed reason`() {
        val queue = queue()
        val id = acceptedId(queue.enqueueEntry("模型已经读走了", atMillis = 1))
        assertEquals(listOf("模型已经读走了"), queue.drainAtStepBoundary())

        val withdrawal = queue.withdraw(id)
        assertTrue("a drained entry must not be withdrawn", withdrawal is AgentInterjectionMutation.Rejected)
        assertEquals(
            AgentInterjectionRejectionReason.ALREADY_DELIVERED,
            (withdrawal as AgentInterjectionMutation.Rejected).reason
        )

        val edit = queue.edit(id, "改也来不及")
        assertEquals(
            AgentInterjectionRejectionReason.ALREADY_DELIVERED,
            (edit as AgentInterjectionMutation.Rejected).reason
        )
        // Nothing was resurrected into the buffer by either refusal.
        assertTrue(queue.isEmpty())
    }

    @Test
    fun `unknown id is distinguishable from a drained id`() {
        val queue = queue()
        val withdrawal = queue.withdraw("never-existed")

        assertEquals(
            AgentInterjectionRejectionReason.UNKNOWN,
            (withdrawal as AgentInterjectionMutation.Rejected).reason
        )
    }

    @Test
    fun `edit after withdraw reports the withdraw rather than an unknown id`() {
        val queue = queue()
        val id = acceptedId(queue.enqueueEntry("先撤回", atMillis = 1))
        queue.withdraw(id)

        val edit = queue.edit(id, "再编辑")
        assertEquals(
            AgentInterjectionRejectionReason.ALREADY_WITHDRAWN,
            (edit as AgentInterjectionMutation.Rejected).reason
        )
    }

    @Test
    fun `blank and over-long edits are refused and leave the entry untouched`() {
        val queue = queue()
        val id = acceptedId(queue.enqueueEntry("原始文案", atMillis = 1))

        listOf("", "   ", "\n\t").forEach { blank ->
            val edit = queue.edit(id, blank)
            assertEquals(
                AgentInterjectionRejectionReason.BLANK_TEXT,
                (edit as AgentInterjectionMutation.Rejected).reason
            )
        }
        val tooLong = queue.edit(id, "x".repeat(AgentInterjectionQueue.MAX_CHARS + 1))
        assertEquals(
            AgentInterjectionRejectionReason.TEXT_TOO_LONG,
            (tooLong as AgentInterjectionMutation.Rejected).reason
        )
        // A refused edit must not blank out or truncate the queued instruction.
        assertEquals(listOf("原始文案"), queue.pending())
    }

    @Test
    fun `enqueue reports rejection separately from eviction`() {
        val queue = queue()
        assertTrue(
            queue.enqueueEntry("", atMillis = 0) is AgentInterjectionEnqueue.Rejected
        )
        assertEquals(
            AgentInterjectionRejectionReason.BLANK_TEXT,
            (queue.enqueueEntry("   ", atMillis = 0) as AgentInterjectionEnqueue.Rejected).reason
        )
        assertEquals(
            AgentInterjectionRejectionReason.TEXT_TOO_LONG,
            (
                queue.enqueueEntry(
                    "x".repeat(AgentInterjectionQueue.MAX_CHARS + 1),
                    atMillis = 0
                ) as AgentInterjectionEnqueue.Rejected
            ).reason
        )
        // Accepted-but-evicting still returns the id: the newest instruction always survives.
        repeat(AgentInterjectionQueue.MAX_ENTRIES) { index ->
            assertFalse(
                (queue.enqueueEntry("m$index", atMillis = index.toLong())
                    as AgentInterjectionEnqueue.Accepted).evictedOldest
            )
        }
        val overflow = queue.enqueueEntry("newest", atMillis = 99)
        val overflowAccepted = overflow as AgentInterjectionEnqueue.Accepted
        assertTrue(overflowAccepted.evictedOldest)
        assertEquals(listOf("m1", "m2", "m3", "m4", "newest"), queue.pending())
    }

    @Test
    fun `concurrent withdraw and drain never both claim the same entry`() {
        val queue = queue()
        val id = acceptedId(queue.enqueueEntry("并发争用", atMillis = 1))
        var delivered = false
        var withdrawn = false
        val drained = Thread { delivered = queue.drainAtStepBoundary().isNotEmpty() }
        val retracted = Thread { withdrawn = queue.withdraw(id) is AgentInterjectionMutation.Withdrawn }

        drained.start()
        retracted.start()
        drained.join()
        retracted.join()

        // Exactly one of the two wins; the loser observes an empty buffer or a typed refusal.
        assertTrue("exactly one racer must win the entry", delivered != withdrawn)
        assertTrue(queue.isEmpty())
    }
}
