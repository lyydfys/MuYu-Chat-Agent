package com.muyuchat.feature.settings

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaSoftGlassPageScope
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaSoftGlassPageCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import com.muyuchat.core.designsystem.rememberMcaHaptics
import com.muyuchat.feature.settings.R
import com.muyuchat.feature.settings.search.SettingsSearchEntry
import com.muyuchat.feature.settings.search.SettingsSearchGroupKind
import com.muyuchat.feature.settings.search.SettingsSearchHit
import com.muyuchat.feature.settings.search.searchSettings

/**
 * One result group: the heading rendered above the rows that share [group].
 *
 * The heading is the index's own [SettingsSearchGroupKind] - the page heading a row lives under -
 * and the visible text is that kind's `headingRes` resolved at composition time, so the list can
 * never invent a heading the user cannot find on the page itself, and an English UI renders the
 * English heading instead of a Chinese literal that only happened to work in one locale.
 */
internal data class SettingsSearchGroup(
    val group: SettingsSearchGroupKind,
    val hits: List<SettingsSearchHit>
) {
    /** String resource of the heading this group renders; resolved by the caller's composition. */
    val headingRes: Int get() = group.headingRes
}

/**
 * Rows rendered for [query], strongest match first.
 *
 * A blank query deliberately returns **nothing** rather than the whole index: the dashboard already
 * shows every section as a card, so a full dump would only repeat it as 54 unranked rows and invite
 * taps that land on a section instead of the row the user picked. The page renders a hint instead.
 *
 * Pure and synchronous: no network, no coroutine, no I/O, so the field can filter on every keystroke.
 */
internal fun settingsSearchResults(query: String): List<SettingsSearchHit> =
    if (query.isBlank()) emptyList() else searchSettings(query)

/**
 * The same search, with the dashboard entries' titles resolved from resources.
 *
 * The eight hub entries store a resource id rather than a literal (one declaration in
 * `SettingsSection`), so matching them by title needs a resolver. Compose supplies
 * `stringResource`; the pure overload above keeps working for tests that have no `Context`.
 */
internal fun settingsSearchResults(
    query: String,
    titleOf: (SettingsSearchEntry) -> String
): List<SettingsSearchHit> =
    if (query.isBlank()) emptyList() else searchSettings(query, titleOf = titleOf)

/**
 * Groups [hits] by their index group, preserving the matcher's ordering inside each group and the
 * first-appearance order of the groups themselves, so the rendered list is reproducible for an
 * unchanged query and [hits] is never reordered or dropped (every hit appears exactly once).
 */
internal fun settingsSearchGroups(hits: List<SettingsSearchHit>): List<SettingsSearchGroup> =
    hits.groupBy { it.entry.group }
        .map { (group, groupHits) -> SettingsSearchGroup(group, groupHits) }

/**
 * The dashboard's search affordance.
 *
 * Built from the shared [McaTextField] so it carries the exact field metrics, placeholder and icon
 * slot every other field in the app uses; no bespoke search-bar styling is introduced here.
 *
 * The field is read-only and a transparent tap layer sits on top: a read-only Material field still
 * claims its own pointer input to take focus, which would swallow the first tap. Typing happens on
 * [SettingsSearchPage], where the field is editable.
 */
@Composable
internal fun SettingsSearchEntryField(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Both lookups happen here, not in the modifier chain: `Modifier.clickable` takes a plain
    // String for its accessibility label, so `stringResource` is illegal inside it.
    val title = stringResource(R.string.settings_search_page_title)
    val openLabel = stringResource(R.string.settings_search_page_open_label, title)
    Box(modifier.fillMaxWidth()) {
        McaTextField(
            value = "",
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            showClearButton = false,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(title) },
            leadingIcon = { Icon(McaIcons.Search, contentDescription = null) }
        )
        Box(
            Modifier
                .matchParentSize()
                .clickable(
                    role = Role.Button,
                    onClickLabel = openLabel,
                    onClick = onClick
                )
        )
    }
}

/**
 * Settings search results.
 *
 * **Jump semantics are row-level where the owning page supports it.** Pressing a result reports the
 * whole [SettingsSearchEntry]; the host opens `entry.section` and asks that page to reveal
 * `entry.spotId` (scroll + brief ring, see `SettingsReveal.kt`). Rows listed in
 * `SettingsRevealDegradation` still resolve to their section page only - each one is named there with
 * the reason, so a partial jump is never presented as a full one.
 */
@Composable
internal fun SettingsSearchPage(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    onOpenSection: (SettingsSearchEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = rememberMcaHaptics()
    // Labels are resolved once at the top of the composition: the two notices are rendered from a
    // `when` branch, the back affordance from a plain String parameter, and the field hint from a
    // lambda, so no single site can own a `stringResource` call of its own.
    val title = stringResource(R.string.settings_search_page_title)
    val fieldHint = stringResource(R.string.settings_search_page_field_hint)
    val blankHint = stringResource(R.string.settings_search_page_blank_hint)
    val noMatchHint = stringResource(R.string.settings_search_page_no_match_hint)
    val backLabel = stringResource(R.string.settings_screens_detail_back_to_hub)
    // Hub entries carry a resource id, so their titles are resolved here. The context is read outside
    // the memo block because `LocalContext.current` is composition-scoped; a locale change rebuilds
    // this composition, which is why keying the memo on `query` alone is still correct.
    val context = LocalContext.current
    val groups = remember(query, context) {
        settingsSearchGroups(
            settingsSearchResults(query, titleOf = { entry ->
                entry.titleRes?.let(context::getString) ?: entry.title
            })
        )
    }
    McaSoftGlassPageScope(resetBackdrop = true, canvasOwned = true) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .mcaSoftGlassPageCanvas()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                McaIconButton(contentDescription = backLabel, onClick = onClose) {
                    Icon(McaIcons.Back, contentDescription = null)
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
                )
            }
            McaTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                placeholder = { Text(fieldHint) },
                leadingIcon = { Icon(McaIcons.Search, contentDescription = null) }
            )
            Spacer(Modifier.height(10.dp))
            when {
                query.isBlank() -> SearchNotice(blankHint)
                groups.isEmpty() -> SearchNotice(noMatchHint)
                else -> {
                    val listState = rememberLazyListState()
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .mcaTopScrollEdgeFade(scrolled = listState.canScrollBackward, fadeHeight = 16.dp),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        groups.forEach { group ->
                            // Keyed by the enum's stable wire name, not by the localized heading: a locale
                            // change must rename the header, not rekey the list item.
                            item(key = "group-${group.group.wireName}") {
                                Text(
                                    text = stringResource(group.headingRes),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp, start = 2.dp)
                                )
                            }
                            items(group.hits, key = { it.entry.spotId }) { hit ->
                                SettingsSearchHitRow(
                                    hit = hit,
                                    onClick = {
                                        haptics.tick()
                                        onOpenSection(hit.entry)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A quiet, full-width line for the two non-list states (blank query, no match). */
@Composable
private fun SearchNotice(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
    )
}

/**
 * One result row: the row title plus the section it belongs to, because a hit's group heading is the
 * page and the section name is the card the user came from. Unified 14dp soft-glass row, hairline
 * border, section icon plate and tactile press feedback.
 */
@Composable
private fun SettingsSearchHitRow(
    hit: SettingsSearchHit,
    onClick: () -> Unit
) {
    val dark = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val shape = RoundedCornerShape(14.dp)
    val interaction = remember { MutableInteractionSource() }
    val surfaceColor = if (softGlass && dark) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        MaterialTheme.colorScheme.surface
    }
    // Resolved before the modifier chain: `Modifier.clickable` takes a plain String label, and the
    // row reuses the section title for its subtitle, so one lookup serves both.
    val sectionTitle = stringResource(hit.entry.section.title)
    val openLabel = stringResource(R.string.settings_section_open, sectionTitle)
    // 条目标题可能来自资源（titleRes）而不是字面量；只读 title 会让那些行渲染成空。
    val rowTitle = hit.entry.titleRes?.let { stringResource(it) } ?: hit.entry.title
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .mcaPressScale(interaction)
            .mcaSoftGlass(shape, McaSoftGlassTier.Regular, sampleBackdrop = false)
            .clip(shape)
            .background(surfaceColor)
            .border(
                McaHairline.Width,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (dark) 0.74f else 0.56f),
                shape
            )
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.Button,
                onClickLabel = openLabel,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RuntimeIconPlate(icon = hit.entry.section.sectionIcon())
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = rowTitle,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = sectionTitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            imageVector = McaIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
    }
}
