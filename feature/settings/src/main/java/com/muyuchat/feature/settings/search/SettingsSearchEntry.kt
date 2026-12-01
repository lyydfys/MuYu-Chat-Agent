package com.muyuchat.feature.settings.search

import androidx.annotation.StringRes
import com.muyuchat.feature.settings.SettingsSection

/**
 * One searchable row of the settings surface: the "index" side of "the row and the index come from
 * the same constant table".
 *
 * [spotId] is the jump anchor. After a hit, the settings UI opens [section] and scrolls to, then
 * highlights, the row carrying this id. It is a stable ASCII identifier and is treated as a
 * persisted contract, not as a convenience key:
 *
 * - **Never reuse an id.** A retired id may still sit in a saved quick-search, a bug report or a
 *   log line; handing it to a different row would silently point a reader at the wrong place.
 * - **Never rename an id.** To every reader that stored it, a rename is indistinguishable from a
 *   deletion, so the old name must keep resolving for the lifetime of the schema.
 * - **Retire by deletion.** Removing a row deletes its id from [SettingsSearchEntries]; that id is
 *   then burnt and must never be assigned again.
 *
 * [title] is the string the user actually reads on that row. [keywords] carries synonyms, English
 * terms, old names and abbreviations that should find the row even though they are not printed on
 * screen. [group] is the closed [SettingsSearchGroupKind] the row is listed under: it decides the
 * grouping, the list key and the matcher's group tier, while the heading the user reads is that
 * group's `headingRes` resolved by the page. The heading is deliberately *not* a field here - a
 * localized string in this slot would be both rendered copy and group identity again.
 *
 * [section] is the dashboard's own [SettingsSection] - the enum that decides render order and the
 * card a hit opens. Search does not define a mirror: one enum means the hub card list and the index
 * group list cannot drift apart.
 */
internal data class SettingsSearchEntry(
    /** Stable jump anchor. See the contract above before adding, changing or removing one. */
    val spotId: String,
    /** Owning dashboard section. */
    val section: SettingsSection,
    /**
     * The visible row title, for rows whose copy is still a literal in this module.
     *
     * Empty when [titleRes] is set: a hub entry's title *is* the section's own resource, and writing
     * a second copy here would be exactly the duplication the "row and index come from one table"
     * contract forbids.
     */
    val title: String,
    /** Synonyms, aliases, English terms and retired names used for matching only. */
    val keywords: List<String>,
    /**
     * Result-group heading, as the closed [SettingsSearchGroupKind] rather than a string.
     *
     * Typed as the enum on purpose: the grouping key, the LazyColumn item key and the matcher's
     * group tier must not depend on the language the heading happens to be rendered in, and the
     * headings themselves are `@StringRes` values translated in `values-en`.
     */
    val group: SettingsSearchGroupKind,
    /**
     * Resource id of the visible title, for the eight dashboard cards.
     *
     * Null for the row entries, whose titles are still literals here. The distinction exists so the
     * index stays pure data (a dozen tests read it as a plain list, and an index that needed a
     * `Context` could not be asserted on without Robolectric) while the card titles still come from
     * one declaration - the `SettingsSection` enum.
     */
    @StringRes val titleRes: Int? = null
)

/**
 * The text to show for this entry's title.
 *
 * Takes a resolver rather than a `Context` so the index keeps working in plain JUnit, and so the
 * search matcher can be tested with a fixed table instead of real resources. Not `inline`: the
 * caller's resolver is usually `stringResource`, which is composable, and an inline function could
 * not accept a composable lambda.
 */
internal fun SettingsSearchEntry.resolvedTitle(resolve: (Int) -> String): String =
    titleRes?.let(resolve) ?: title
