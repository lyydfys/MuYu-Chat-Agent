package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import com.muyuchat.core.engine.isContextMemoryMessage

/**
 * Applies the user's "history read limit" to the request messages only.
 *
 * The persisted conversation is never touched: this list is what the model is offered for one
 * turn, so a long role-play can stay responsive without deleting the transcript.
 *
 * Semantics:
 *  * `limit <= 0` keeps the previous behaviour (whole conversation, budget/compression decides).
 *  * Only ordinary history messages count toward [limit]; system messages, pinned messages,
 *    durable-memory messages and the newest user turn are always retained. They are what the
 *    compression/admission policy already treats as protected, so this window cannot quietly
 *    drop something the rest of the pipeline promised to keep.
 *  * If the oldest retained message is an assistant reply, its preceding user message is kept too.
 *    Starting a request with an orphan assistant turn is both confusing and wasted prefill.
 */
internal fun applyChatHistoryLimit(
    messages: List<ChatMessage>,
    limit: Int
): List<ChatMessage> {
    if (limit <= 0 || messages.isEmpty()) return messages

    val newestUserIndex = messages.indexOfLast { it.role == Role.USER }
    val keep = BooleanArray(messages.size)
    var retainedHistory = 0
    for (index in messages.indices.reversed()) {
        val message = messages[index]
        val protected = message.role == Role.SYSTEM ||
            message.pinned ||
            isContextMemoryMessage(message) ||
            index == newestUserIndex
        if (protected) {
            keep[index] = true
            continue
        }
        if (retainedHistory >= limit) continue
        keep[index] = true
        retainedHistory += 1
    }

    val firstKept = keep.indexOfFirst { it }
    if (firstKept >= 0 && messages[firstKept].role == Role.ASSISTANT) {
        for (index in firstKept - 1 downTo 0) {
            if (messages[index].role == Role.USER) {
                keep[index] = true
                break
            }
        }
    }

    if (keep.all { it }) return messages
    return messages.filterIndexed { index, _ -> keep[index] }
}
