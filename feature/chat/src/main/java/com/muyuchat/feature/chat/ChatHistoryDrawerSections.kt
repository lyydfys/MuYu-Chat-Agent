package com.muyuchat.feature.chat

import androidx.annotation.StringRes
import java.util.Calendar

/**
 * Stable identity of one conversation group in the history drawer.
 *
 * The declaration order is the established top-to-bottom order of the drawer: pinned, today,
 * yesterday, the last seven days, then everything older. [historySections] sorts by [ordinal],
 * so the order never depends on a localized string; renaming or translating a header cannot
 * reshuffle the list. [SEARCH] is the single group shown while a query is active and never
 * competes with the calendar groups, so it is declared last only to keep the order table whole.
 *
 * The header is a resource id rather than prose: an enum constructor runs outside composition
 * and cannot call `stringResource`, so the call site (ChatHistoryDrawerScreens) resolves
 * [titleRes]. The copy lives in `strings_chat_chat_history_drawer_sections.xml` under both
 * `values` and `values-en`.
 */
internal enum class HistorySectionKind(@StringRes val titleRes: Int) {
    PINNED(R.string.chat_history_drawer_section_pinned),
    TODAY(R.string.chat_history_drawer_section_today),
    YESTERDAY(R.string.chat_history_drawer_section_yesterday),
    LAST_7_DAYS(R.string.chat_history_drawer_section_last_7_days),
    EARLIER(R.string.chat_history_drawer_section_earlier),
    SEARCH(R.string.chat_history_drawer_section_search_results)
}

internal data class HistorySection(
    val kind: HistorySectionKind,
    val items: List<ChatHistoryItem>
) {
    /** Resource id of this group header; render it with `stringResource(section.titleRes)`. */
    @get:StringRes
    val titleRes: Int get() = kind.titleRes
}

internal fun filterHistoryItems(
    items: List<ChatHistoryItem>,
    query: String
): List<ChatHistoryItem> {
    val keyword = query.trim()
    return if (keyword.isBlank()) {
        items
    } else {
        items.filter { item ->
            item.title.contains(keyword, ignoreCase = true) ||
                item.displayName.contains(keyword, ignoreCase = true) ||
                item.summary.contains(keyword, ignoreCase = true) ||
                item.updatedAtText.contains(keyword, ignoreCase = true)
        }
    }
}

internal fun historySections(items: List<ChatHistoryItem>, query: String): List<HistorySection> {
    if (query.trim().isNotEmpty()) {
        return listOf(HistorySection(HistorySectionKind.SEARCH, items))
    }
    return items
        .groupBy { historySectionKind(it) }
        .map { (kind, sectionItems) -> HistorySection(kind, sectionItems) }
        .sortedBy { section -> section.kind.ordinal }
}

private fun historySectionKind(item: ChatHistoryItem): HistorySectionKind {
    if (item.pinned) return HistorySectionKind.PINNED
    val now = Calendar.getInstance()
    val updated = Calendar.getInstance().apply { timeInMillis = item.updatedAtMillis }
    if (sameDay(now, updated)) return HistorySectionKind.TODAY

    val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
    if (sameDay(yesterday, updated)) return HistorySectionKind.YESTERDAY

    val sevenDaysAgo = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -7) }
    return if (updated.after(sevenDaysAgo)) {
        HistorySectionKind.LAST_7_DAYS
    } else {
        HistorySectionKind.EARLIER
    }
}

private fun sameDay(a: Calendar, b: Calendar): Boolean =
    a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
        a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
