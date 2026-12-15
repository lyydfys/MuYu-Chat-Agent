package com.muyuchat.mca

import java.util.UUID

/**
 * Tavern World Info entries are stored as data. Regex triggers use RE2/J's
 * bounded linear-time matcher; macros and executable extensions are not run.
 */
enum class WorldBookScope(val wireName: String) {
    GLOBAL("global"),
    ASSISTANT("assistant"),
    CHAT("chat");

    companion object {
        fun fromWireName(value: String?): WorldBookScope =
            entries.firstOrNull { it.wireName.equals(value?.trim(), ignoreCase = true) }
                ?: GLOBAL
    }
}

/** Tavern World Info insertion point. Wire values match the Tavern `world_info_position` format. */
enum class WorldBookPosition(val stValue: Int, val wireName: String) {
    BEFORE_CHARACTER(0, "before_character"),
    AFTER_CHARACTER(1, "after_character"),
    BEFORE_AUTHOR_NOTE(2, "before_author_note"),
    AFTER_AUTHOR_NOTE(3, "after_author_note"),
    AT_DEPTH(4, "at_depth"),
    BEFORE_EXAMPLES(5, "before_examples"),
    AFTER_EXAMPLES(6, "after_examples");

    companion object {
        fun fromStValue(value: Int): WorldBookPosition =
            entries.firstOrNull { it.stValue == value } ?: BEFORE_CHARACTER

        fun fromWireName(value: String?): WorldBookPosition =
            entries.firstOrNull { it.wireName.equals(value?.trim(), ignoreCase = true) }
                ?: BEFORE_CHARACTER
    }
}

/** Tavern secondary-key logic. Wire values match the Tavern `world_info_logic` format. */
enum class WorldBookSelectiveLogic(val stValue: Int, val wireName: String) {
    AND_ANY(0, "and_any"),
    NOT_ALL(1, "not_all"),
    NOT_ANY(2, "not_any"),
    AND_ALL(3, "and_all");

    companion object {
        fun fromStValue(value: Int): WorldBookSelectiveLogic =
            entries.firstOrNull { it.stValue == value } ?: AND_ANY

        fun fromWireName(value: String?): WorldBookSelectiveLogic =
            entries.firstOrNull { it.wireName.equals(value?.trim(), ignoreCase = true) }
                ?: AND_ANY
    }
}

/** One `@depth` entry, rendered into the request at chat position instead of the system block. */
data class WorldBookDepthInjection(
    val entryId: String,
    val bookId: String,
    val content: String,
    val role: String = "system",
    val depth: Int = 4
)

data class WorldBookEntry(
    val id: String = UUID.randomUUID().toString(),
    val keys: List<String> = emptyList(),
    val secondaryKeys: List<String> = emptyList(),
    val content: String,
    val enabled: Boolean = true,
    val constant: Boolean = false,
    val priority: Int = 0,
    val selective: Boolean = false,
    val useRegex: Boolean = false,
    val caseSensitive: Boolean = false,
    /** Tavern `comment`: a human label shown in the source trace, never sent to the model. */
    val title: String = "",
    /**
     * Tavern `position`; null means the entry predates position support (or the import omitted it)
     * and keeps the legacy MCA behavior of living in the generic system block. An explicit Tavern
     * 0 is [WorldBookPosition.BEFORE_CHARACTER] and is placed around the role card.
     */
    val position: WorldBookPosition? = null,
    val depth: Int = 4,
    val probability: Int = 100,
    val useProbability: Boolean = true,
    val sticky: Int = 0,
    val cooldown: Int = 0,
    val delay: Int = 0,
    val matchWholeWords: Boolean = false,
    val excludeKeys: List<String> = emptyList(),
    val selectiveLogic: WorldBookSelectiveLogic = WorldBookSelectiveLogic.AND_ANY,
    val group: String = "",
    val role: String = "system",
    /** Per-entry Tavern `scan_depth`; null keeps the book-level default. */
    val scanDepth: Int? = null,
    val preventRecursion: Boolean = false,
    val excludeRecursion: Boolean = false,
    /** Tavern group-scoring weight; only used when the entry opts into group scoring. */
    val weight: Int = 100,
    val useGroupScoring: Boolean = false
) {
    init {
        require(content.isNotBlank()) { "World book entry content is required." }
    }
}

data class WorldBookRecord(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val scope: WorldBookScope = WorldBookScope.GLOBAL,
    val assistantId: String? = null,
    val chatSessionId: String? = null,
    val entries: List<WorldBookEntry>,
    val enabled: Boolean = true,
    /** Tavern's book-level `scan_depth`; entries without their own depth inherit it. */
    val scanDepth: Int? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val originalJson: String? = null
) {
    init {
        require(name.isNotBlank()) { "World book name is required." }
        require(entries.isNotEmpty()) { "World book must contain at least one entry." }
        require(scope != WorldBookScope.ASSISTANT || !assistantId.isNullOrBlank()) {
            "Assistant world books require an assistant id."
        }
        require(scope != WorldBookScope.CHAT || !chatSessionId.isNullOrBlank()) {
            "Chat world books require a chat session id."
        }
        require(scanDepth == null || scanDepth > 0) { "World book scan depth must be positive." }
    }
}

data class WorldBookImportResult(
    val book: WorldBookRecord? = null,
    val error: String? = null,
    val warnings: List<String> = emptyList()
) {
    val isSuccess: Boolean
        get() = book != null && error == null
}

data class WorldBookSelection(
    val context: String = "",
    val selectedEntryIds: List<String> = emptyList(),
    val skippedEntryIds: List<String> = emptyList(),
    val estimatedTokens: Int = 0,
    val selectedSources: List<WorldBookSource> = emptyList(),
    val skippedSources: List<WorldBookSource> = emptyList(),
    /** Entries whose Tavern position is `@depth`; inserted into the request messages, not the system block. */
    val depthInjections: List<WorldBookDepthInjection> = emptyList(),
    /** Entries Tavern places immediately before the character definition. */
    val beforeCharacterContext: String = "",
    /** Entries Tavern places immediately after the character definition. */
    val afterCharacterContext: String = "",
    /**
     * Entries Tavern places before/after the author's note. MCA's author-note slot is the
     * long-term-memory block appended to the runtime system context.
     */
    val beforeAuthorNoteContext: String = "",
    val afterAuthorNoteContext: String = "",
    /** Entries Tavern places before/after the example-dialogue section, when the card has one. */
    val beforeExamplesContext: String = "",
    val afterExamplesContext: String = ""
)

data class WorldBookSource(
    val bookId: String,
    val entryId: String,
    val scope: WorldBookScope,
    val excerpt: String,
    val estimatedTokens: Int,
    val reason: String,
    /**
     * Human name of the book at selection time.
     *
     * Stored in the persisted context trace so the "上下文来源" panel can show "雨夜世界书（全局）"
     * instead of a raw UUID — and still does so after the book is deleted, which a live lookup alone
     * could not.
     */
    val bookName: String? = null
)
