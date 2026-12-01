package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role

/**
 * Renders Tavern `@depth` world-book entries into the request message list.
 *
 * Tavern inserts an `@depth` entry at a chat position counted from the newest message (depth 0 is
 * the newest message, depth 4 is four messages back). MCA keeps that meaning but never inserts
 * after the newest user turn: a request must still end with the user's prompt, otherwise local chat
 * templates treat the injected lore as something the user just said.
 *
 * The persisted transcript is untouched; these messages only exist for one request.
 */
internal fun applyWorldBookDepthInjections(
    messages: List<ChatMessage>,
    injections: List<WorldBookDepthInjection>
): List<ChatMessage> {
    if (injections.isEmpty() || messages.isEmpty()) return messages
    val newestUserIndex = messages.indexOfLast { it.role == Role.USER }
        .takeIf { it >= 0 }
        ?: messages.lastIndex

    // Group by the final insertion index. A larger depth is further from the end and is inserted
    // first so entries keep their relative order when several target the same position.
    val byIndex = injections
        .map { injection ->
            val depth = injection.depth.coerceAtLeast(0)
            val index = (messages.lastIndex - depth).coerceIn(0, newestUserIndex)
            index to injection
        }
        .groupBy({ it.first }, { it.second })
        .toSortedMap()

    val result = ArrayList<ChatMessage>(messages.size + injections.size)
    messages.forEachIndexed { index, message ->
        byIndex[index]?.forEach { injection ->
            result += ChatMessage(
                role = when (injection.role.lowercase()) {
                    "user" -> Role.USER
                    "assistant" -> Role.ASSISTANT
                    else -> Role.SYSTEM
                },
                content = injection.content
            )
        }
        result += message
    }
    return result
}
