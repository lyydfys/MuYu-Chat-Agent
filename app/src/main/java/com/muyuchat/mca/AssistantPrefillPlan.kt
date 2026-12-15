package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role

/**
 * How the trailing assistant prefill is decided for one request.
 *
 * [messages] are the messages that must be sent after this decision, [trailingPrefill] is the extra
 * assistant turn (if any) that still has to be appended by the caller.
 */
internal data class AssistantPrefillPlan(
    val messages: List<ChatMessage>,
    val trailingPrefill: String,
    val continuation: Boolean,
)

/**
 * Resolves Tavern `assistant_prefill` / `continue_prefill` against the request shape.
 *
 * Three cases exist and all three are observable:
 *
 *  1. **A normal turn** (request ends with the user): the preset prefill is appended as a trailing
 *     assistant turn, exactly as a Tavern preset sends it.
 *  2. **A continuation of a non-empty answer**: the partial assistant text already occupies the
 *     trailing turn, so nothing is appended. Appending the preset prefill would leave two
 *     consecutive assistant turns, which chat templates reject or silently merge.
 *  3. **A continuation of an empty answer** (`停止` before the first token): `continue_prefill`
 *     decides. True seeds the empty turn with the preset prefill so the model keeps writing that
 *     text; false leaves the turn empty and the model starts the answer on its own.
 */
internal fun planAssistantPrefillFor(
    messages: List<ChatMessage>,
    presetPrefill: String,
    continuePrefill: Boolean,
): AssistantPrefillPlan {
    val last = messages.lastOrNull()
    if (last == null || last.role != Role.ASSISTANT) {
        return AssistantPrefillPlan(
            messages = messages,
            trailingPrefill = presetPrefill,
            continuation = false
        )
    }
    if (last.content.isNotBlank()) {
        // The partial answer is the prefill; the preset prefill has nowhere to go.
        return AssistantPrefillPlan(messages = messages, trailingPrefill = "", continuation = true)
    }
    if (!continuePrefill || presetPrefill.isBlank()) {
        return AssistantPrefillPlan(messages = messages, trailingPrefill = "", continuation = true)
    }
    return AssistantPrefillPlan(
        messages = messages.dropLast(1) + last.copy(content = presetPrefill),
        trailingPrefill = "",
        continuation = true
    )
}
