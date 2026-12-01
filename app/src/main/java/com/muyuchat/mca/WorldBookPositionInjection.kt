package com.muyuchat.mca

import com.muyuchat.core.engine.GenerationParams

/**
 * Places world-book entries at Tavern's character-card positions.
 *
 * `before_character` becomes a prefix and `after_character` a suffix of the role card carried by
 * [GenerationParams.systemPrompt]. `before_examples` / `after_examples` are inserted around the
 * card's `示例对话：` section when that section exists; `after_examples` uses the captured
 * post-history text as its exact end anchor, falling back to the card tail for legacy cards.
 * `@depth` entries travel as request messages. The transformation is request-scoped: the persisted
 * role card is never rewritten.
 */
internal fun GenerationParams.withWorldBookPositions(
    beforeCharacter: String,
    afterCharacter: String,
    beforeExamples: String = "",
    afterExamples: String = "",
    postHistoryAnchor: String = ""
): GenerationParams {
    if (beforeCharacter.isBlank() && afterCharacter.isBlank() &&
        beforeExamples.isBlank() && afterExamples.isBlank()
    ) {
        return this
    }

    val prefix = mutableListOf<String>()
    if (beforeCharacter.isNotBlank()) prefix += beforeCharacter.trim()
    val suffix = mutableListOf<String>()
    if (afterCharacter.isNotBlank()) suffix += afterCharacter.trim()

    var card = systemPrompt.trim()
    val examplesAt = card.indexOf(EXAMPLES_LABEL)
    if (examplesAt >= 0) {
        // The example block is part of the card, so place its lore inside the card rather than at
        // the very front/back. `after_examples` currently lands at the card tail because the card
        // builder does not expose a separate post-history label; this is still closer to Tavern
        // than the generic runtime block.
        if (beforeExamples.isNotBlank()) {
            card = card.substring(0, examplesAt) + beforeExamples.trim() + "\n\n" +
                card.substring(examplesAt)
        }
        if (afterExamples.isNotBlank()) {
            val anchor = postHistoryAnchor.trim()
            val anchorAt = if (anchor.isNotBlank()) card.lastIndexOf(anchor) else -1
            card = if (anchorAt >= 0) {
                card.substring(0, anchorAt) + afterExamples.trim() + "\n\n" +
                    card.substring(anchorAt)
            } else {
                card.trimEnd() + "\n\n" + afterExamples.trim()
            }
        }
    } else {
        if (beforeExamples.isNotBlank()) prefix += beforeExamples.trim()
        if (afterExamples.isNotBlank()) suffix += afterExamples.trim()
    }

    val combined = (prefix + card + suffix)
        .filter { it.isNotBlank() }
        .joinToString("\n\n")
    return copy(systemPrompt = combined)
}

private const val EXAMPLES_LABEL = "示例对话："
