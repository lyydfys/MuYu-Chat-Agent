package com.muyuchat.feature.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.settings.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.muyuchat.feature.settings.search.SettingsSearchEntries
import kotlinx.coroutines.delay

/**
 * Settings **row-level** reveal: the missing half of the search jump.
 *
 * Settings search used to end at "open the owning section", because the index carries a stable
 * `spotId` per row but no page knew where that row was. This contract closes the gap: the caller
 * requests a `spotId`, the owning page scrolls to that row, and the row draws a brief ring around
 * itself so the eye can land on it.
 *
 * Contract, in three parts:
 *
 * 1. [SettingsRevealState] is the request channel. It is created by the settings host, not by a page,
 *    because the request arrives from the search page and must survive the page transition. It holds
 *    at most one request: revealing a second row supersedes the first, which is what a user pressing
 *    a second search result expects.
 * 2. A page declares where its rows live and feeds that to [RevealScrollEffect]. There are two
 *    declarations because the pages differ in a way that matters:
 *    - [SettingsRevealOrder] is a plain item order (one entry per `LazyColumn` item, heading first),
 *      used by pages whose items are all present (Runtime, About).
 *    - [SettingsRevealLayout] maps a row to the item index that renders it, for pages whose items are
 *      inserted at runtime or whose item groups several rows (logs, search, privacy, experiments,
 *      appearance, device). Those layouts are rebuilt from the same state conditions that decide
 *      whether the item is emitted, so a runtime-inserted item cannot shift the target row.
 *    Rows hidden inside a controlled expander are listed in [SettingsRevealGroups]; the page opens
 *    that group before scrolling via [RevealExpandsGroup] and never closes it again.
 *    Pages that scroll instead of lazy-listing (About) need no item math at all: every row is
 *    composed, so the row brings itself into view.
 * 3. A row attaches [settingsRevealSpot]. While its `spotId` is the active request the row brings
 *    itself into view and draws a fading ring, then clears the request. The ring is **time-boxed**
 *    ([HIGHLIGHT_MILLIS]) and always clears, so no row stays highlighted after the reveal.
 *
 * Accessibility: colour alone would be the only signal for sighted users and none at all for a
 * screen reader, so the host also renders [SettingsRevealBanner] — a short text line naming the
 * located row, marked as a polite live region so TalkBack announces it. Both the ring and the banner
 * disappear together; nothing persistent is left behind.
 *
 * **Not every `spotId` can be revealed yet.** See [SettingsRevealDegradation]: every row that cannot
 * be located this round is listed there with its reason, and `SettingsRevealContractTest` fails if an
 * index entry is neither revealable nor explicitly degraded — a new row cannot silently fall through.
 */
internal object SettingsReveal {

    /** How long a located row stays marked before the request clears itself. */
    const val HIGHLIGHT_MILLIS: Long = 1800L
}

/**
 * One reveal request. [token] distinguishes two consecutive requests for the same row: without it,
 * searching the same setting twice would not re-fire the effect because the state value is equal.
 *
 * Public only because [SettingsRevealState] is a public type (the section pages that accept the
 * channel are public), and a public property cannot expose an `internal` type. Nothing outside this
 * module constructs one.
 */
data class SettingsRevealRequest(
    val spotId: String,
    val token: Long
)

/**
 * The single request channel between the search page and the settings pages.
 *
 * State is page-scoped (owned by the settings host via `rememberSettingsRevealState`), never global:
 * it must not outlive the settings surface, and it must not become a second writer of any setting.
 *
 * The type is public because the section pages that accept it are public; the **constructor is
 * internal**, so only this module can create the channel and nothing outside can become a second
 * owner of the reveal state.
 */
@Stable
class SettingsRevealState internal constructor() {

    var request: SettingsRevealRequest? by mutableStateOf(null)
        private set

    private var lastToken: Long = 0L

    /** Ask the owning page to scroll to [spotId] and mark it briefly. */
    fun revealTo(spotId: String) {
        lastToken += 1L
        request = SettingsRevealRequest(spotId = spotId, token = lastToken)
    }

    /** Drop the current request; used when the user navigates away. */
    fun clear() {
        request = null
    }

    /**
     * End the request that produced [token], but only if it is still the active one. A row that
     * finishes its own highlight must not cancel a newer request for a different row.
     */
    internal fun consume(spotId: String, token: Long) {
        val active = request ?: return
        if (active.spotId == spotId && active.token == token) request = null
    }
}

/** Creates the reveal channel owned by the settings host. */
@Composable
internal fun rememberSettingsRevealState(): SettingsRevealState = remember { SettingsRevealState() }

/**
 * Item order of the pages that reveal rows, as the page actually renders them.
 *
 * The first entry is the page heading (`null`), so a list index *is* the `LazyColumn` item index and
 * [RevealScrollEffect] needs no offset arithmetic. Keep this list in sync with the page: the contract
 * test reads the page source and fails when a listed id has no `settingsRevealSpot(...)` marker.
 */
internal object SettingsRevealOrder {

    /**
     * `SettingsAboutScreen` rows in render order. The page scrolls with `verticalScroll` instead of a
     * lazy list, so every row is composed and brings itself into view: the order is not used for index
     * math, it is the audited list of what the page can reveal.
     */
    val about: List<String> = listOf(
        // The update card moved here from the runtime page, so the About row order starts with it.
        "runtime.app_update",
        "about.check_update",
        "about.update_history",
        "about.author",
        "about.repository",
        "about.sponsor",
        "about.feedback",
        "about.version_info"
    )

    /** `RuntimeScreen` items: section eyebrow, then the six core runtime & translation cards. */
    val runtime: List<String?> = listOf(
        null, // "运行状态" eyebrow
        "runtime.model",
        "runtime.performance",
        "runtime.memory",
        "runtime.load",
        "runtime.diagnostic",
        "runtime.offline_translation"
    )

    /** The item index of [spotId] in [order], or null when the page does not own that row. */
    fun itemIndexOf(order: List<String?>, spotId: String): Int? =
        order.indexOf(spotId).takeIf { it >= 0 }
}

/**
 * Rows that currently resolve to their **section page only** (no scroll, no ring).
 *
 * Every entry is a real index `spotId` that this round deliberately does not reach, with the concrete
 * reason. This table exists so the gap is auditable instead of implicit: the contract test requires
 * each index entry to be either revealable or listed here, so adding an index row without a reveal
 * path is a test failure, not a silent downgrade.
 *
 * **It is currently empty, and that is the point.** Everything that used to be listed here was not
 * actually blocked by the platform:
 *
 * - rows inside a collapsed expander needed their controlled flag opened ([SettingsRevealGroups]);
 * - rows inside runtime-inserted items needed an item index derived from the current state
 *   ([SettingsRevealLayout]) instead of a static order table;
 * - the three appearance rows needed the design-system section to accept a per-row modifier;
 * - the two device rows moved to the device page and are located there.
 *
 * A degraded entry must name the exact API or mechanism that blocks the row, not "costly".
 */
internal val SettingsRevealDegradation: Map<String, String> = emptyMap()

/**
 * Scrolls [state] to the row that [SettingsRevealOrder] maps to the active request.
 *
 * Runs once per request token: `animateScrollToItem` is animated, and re-triggering it on every
 * recomposition would fight the user's own scrolling for as long as the ring is visible.
 */
@Composable
internal fun RevealScrollEffect(
    state: LazyListState,
    reveal: SettingsRevealState?,
    order: List<String?>
) {
    val request = reveal?.request ?: return
    LaunchedEffect(request.token) {
        val index = SettingsRevealOrder.itemIndexOf(order, request.spotId) ?: return@LaunchedEffect
        state.animateScrollToItem(index)
    }
}

/**
 * Marks the row that owns [spotId] while it is the active reveal target.
 *
 * While active the row brings itself into view (needed for scrolling pages such as About, and a cheap
 * correction after a lazy list lands the item at the viewport edge) and draws a ring that fades out
 * over [SettingsReveal.HIGHLIGHT_MILLIS]. When the fade finishes the request is cleared, so the row
 * returns to its untouched appearance and the next search can re-trigger it.
 *
 * The ring is drawn behind the content with `drawBehind`, so attaching this modifier cannot change a
 * single measurement, padding or colour of the frozen layout.
 */
@Composable
internal fun Modifier.settingsRevealSpot(
    spotId: String,
    reveal: SettingsRevealState?
): Modifier {
    val request = reveal?.request?.takeIf { it.spotId == spotId } ?: return this
    val alpha = remember(spotId) { Animatable(0f) }
    val bringIntoView = remember(spotId) { BringIntoViewRequester() }
    val ring = MaterialTheme.colorScheme.primary
    val radiusPx = with(LocalDensity.current) { 12.dp.toPx() }
    val strokePx = with(LocalDensity.current) { 2.dp.toPx() }

    LaunchedEffect(request.token) {
        // Scrolling pages (About) need this; a lazy list may also land the row at the viewport edge.
        bringIntoView.bringIntoView()
        alpha.snapTo(1f)
        alpha.animateTo(0f, animationSpec = tween(durationMillis = SettingsReveal.HIGHLIGHT_MILLIS.toInt()))
        reveal.consume(spotId, request.token)
    }

    return this
        .bringIntoViewRequester(bringIntoView)
        .drawBehind {
        if (alpha.value > 0f) {
            drawRoundRect(
                color = ring.copy(alpha = alpha.value),
                cornerRadius = CornerRadius(radiusPx, radiusPx),
                style = Stroke(width = strokePx)
            )
        }
    }
}

/**
 * The accessible half of the reveal: one short line naming the located row.
 *
 * It is a polite live region, so a screen reader announces it when it appears, and it disappears with
 * the request — the highlight is not colour-only and leaves no persistent state. The row text comes
 * from the search index (never a second copy), so the banner cannot drift from what search showed.
 */
@Composable
internal fun SettingsRevealBanner(
    reveal: SettingsRevealState?,
    modifier: Modifier = Modifier
) {
    val request = reveal?.request ?: return
    // The index stores a resource id for hub cards and a literal for row entries, so it has to be
    // resolved here, in composition, rather than read as a String inside the data table.
    val entry = remember(request.spotId) {
        SettingsSearchEntries.firstOrNull { it.spotId == request.spotId }
    } ?: return
    val title = entry.titleRes?.let { stringResource(it) } ?: entry.title
    Text(
        text = stringResource(R.string.settings_reveal_located, title),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}

/** One-frame settle before bringing a row into view, so layout has measured the target row. */
internal const val REVEAL_SETTLE_MILLIS: Long = 16L

/** Suspends briefly; split out so the reveal effect stays readable. */
internal suspend fun revealSettle() = delay(REVEAL_SETTLE_MILLIS)

/**
 * The controlled expanders that hide rows until they are opened.
 *
 * `ExpandableSettingsCard` and `ExpandableSettingsInlineSection` are already **controlled**
 * components (`expanded: Boolean` + `onExpandedChange`), so "expand on reveal" is a caller-side state
 * push, not a new component mode. What was missing is the link between a `spotId` and the flag that
 * hides it; this table is that link, and it is the only place that knows it.
 *
 * Reveal never collapses a group again: the user was just sent to a row inside it, so closing it
 * would hide the very thing the ring points at.
 */
internal object SettingsRevealGroups {

    /** The advanced-settings container of the search page; it hides [SEARCH_HIDDEN_ROWS]. */
    const val SEARCH_ADVANCED: String = "search.advanced"

    private val groupOfSpotId: Map<String, String> = mapOf(
        "search.trigger_mode" to SEARCH_ADVANCED,
        "search.research_mode" to SEARCH_ADVANCED
    )

    /** The container [spotId] lives in, or null when the row is always composed. */
    fun groupOf(spotId: String): String? = groupOfSpotId[spotId]

    /** Whether locating [spotId] means opening [group]. */
    fun isHiddenIn(group: String, spotId: String): Boolean = groupOfSpotId[spotId] == group

    /** Every row that needs [group] open before it exists. */
    fun rowsOf(group: String): List<String> =
        groupOfSpotId.filterValues { it == group }.keys.sorted()

    /** Every spotId in the table, for the coverage audit. */
    val rows: Set<String> get() = groupOfSpotId.keys

    /** Rows hidden inside [SEARCH_ADVANCED], kept as a name used by the KDoc above. */
    private val SEARCH_HIDDEN_ROWS: List<String> = listOf("search.trigger_mode", "search.research_mode")
}

/**
 * Opens [group] while the active reveal request targets a row inside it.
 *
 * Runs once per request token. The page keeps owning the flag (`rememberSaveable`), so the user can
 * still collapse the group afterwards and the reveal has no lasting effect on the expanded state.
 */
@Composable
internal fun RevealExpandsGroup(
    reveal: SettingsRevealState?,
    group: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit
) {
    val request = reveal?.request ?: return
    LaunchedEffect(request.token, group) {
        if (!expanded && SettingsRevealGroups.isHiddenIn(group, request.spotId)) {
            onExpandedChange(true)
        }
    }
}

/**
 * Where one page's revealable rows live: the `LazyColumn` item index that renders each of them.
 *
 * A static "one id per item, in render order" table is not enough for two shapes this surface really
 * has:
 *
 * - **Runtime-inserted items.** The logs page emits the diagnostics card only when a report exists and
 *   the record headings only when records exist. A static index would point at whatever item happens
 *   to sit at that offset now, which is why reveal used to give up on those rows. Layouts are rebuilt
 *   from the same conditions that decide emission, so the index is exact for the state composed.
 * - **Groups of rows inside one item.** The search page renders nine distinct rows inside a single
 *   `LazyColumn` item (the settings form card), so several ids legitimately share one item index.
 *
 * Pages that assert `spacedBy` spacing cannot pad the gap with placeholder items to stabilise an
 * index: that would add visible spacing and change the frozen layout.
 */
internal class SettingsRevealLayout(private val itemIndexOfRow: Map<String, Int>) {

    /** The item index that renders [spotId], or null when this page does not own that row. */
    fun itemIndexOf(spotId: String): Int? = itemIndexOfRow[spotId]

    /** Every row this page can locate; the contract test audits these against the search index. */
    val spotIds: Set<String> get() = itemIndexOfRow.keys

    /** Shifts indices by -1 when the standalone page heading at slot 0 is suppressed by a detail header. */
    fun withoutStandaloneTitle(): SettingsRevealLayout =
        SettingsRevealLayout(itemIndexOfRow.mapValues { (_, index) -> (index - 1).coerceAtLeast(0) })

    companion object {
        /** Builds a layout from one slot per emitted item; the slot position is the item index. */
        fun ofSlots(slots: List<String?>): SettingsRevealLayout {
            val index = LinkedHashMap<String, Int>(slots.size)
            slots.forEachIndexed { position, spotId ->
                if (spotId != null) index[spotId] = position
            }
            return SettingsRevealLayout(index)
        }
    }
}

/**
 * Item order of the logs page, derived from the state that decides which items exist.
 *
 * Every parameter mirrors one emission condition in `LogsApiScreen`; keeping them as arguments (rather
 * than reading `SettingsUiState` here) keeps this a pure function the contract test can drive.
 */
internal fun logsRevealSlots(
    runtimeLogCount: Int,
    agentLogCount: Int,
    hasDiagnosticReport: Boolean,
    showsEmptyState: Boolean,
    hasStandaloneTitle: Boolean = true
): List<String?> = buildList {
    if (hasStandaloneTitle) add(null) // page heading
    add(null) // refresh / generate diagnostics
    add("logs.diagnostic_report") // copy / export the report
    if (showsEmptyState) add(null)
    if (hasDiagnosticReport) add(null)
    add("logs.backup")
    if (runtimeLogCount > 0) {
        add("logs.runtime_records")
        repeat(runtimeLogCount) { add(null) }
    }
    if (agentLogCount > 0) {
        add("logs.agent_records")
        repeat(agentLogCount) { add(null) }
    }
}

/** Every row the logs page can locate, independent of the runtime-dependent item offsets. */
internal val logsRevealRows: Set<String> = setOf(
    "logs.diagnostic_report",
    "logs.backup",
    "logs.runtime_records",
    "logs.agent_records"
)

/**
 * Row-to-item maps of the settings pages that reveal rows, one per page.
 *
 * The numbers are `LazyColumn` item indices of the page as it renders them, including the page heading
 * at zero. They are the audited counterpart of the `settingsRevealSpot(...)` markers in the pages; the
 * contract test cross-checks both directions so neither can drift silently.
 */
internal object SettingsRevealLayouts {

    /** Settings form card of the search page; it renders nine of the thirteen search rows. */
    private const val SEARCH_FORM_CARD: Int = 3

    /** Search page (`SearchSettingsScreen`): heading, work mode, help, form card, testing, recent. */
    val search: SettingsRevealLayout = SettingsRevealLayout(
        mapOf(
            "search.work_mode" to 1,
            "search.usage_help" to 2,
            "search.enable" to SEARCH_FORM_CARD,
            "search.advanced" to SEARCH_FORM_CARD,
            "search.trigger_mode" to SEARCH_FORM_CARD,
            "search.research_mode" to SEARCH_FORM_CARD,
            "search.endpoint" to SEARCH_FORM_CARD,
            "search.api_key" to SEARCH_FORM_CARD,
            "search.backup_providers" to SEARCH_FORM_CARD,
            "search.max_results" to SEARCH_FORM_CARD,
            "search.fetch_page" to SEARCH_FORM_CARD,
            "search.testing" to 4,
            "search.recent" to 5
        )
    )

    fun search(hasStandaloneTitle: Boolean): SettingsRevealLayout =
        if (hasStandaloneTitle) search else search.withoutStandaloneTitle()

    /** Privacy page: heading plus five fixed cards, so the indices are stable. */
    val privacy: SettingsRevealLayout = SettingsRevealLayout(
        mapOf(
            "privacy.memory" to 1,
            "privacy.local_data" to 2,
            "privacy.file_index" to 3,
            "privacy.prefix_cache" to 4,
            "privacy.cleanup" to 5
        )
    )

    fun privacy(hasStandaloneTitle: Boolean): SettingsRevealLayout =
        if (hasStandaloneTitle) privacy else privacy.withoutStandaloneTitle()

    /**
     * Experiments page: heading, five cards, the approval card (no index row of its own), and the
     * MCP card. The approval card keeps its slot so the following index stays honest.
     */
    val experiments: SettingsRevealLayout = SettingsRevealLayout(
        mapOf(
            "experiments.image_gen" to 1,
            "experiments.multimodal" to 2,
            "experiments.web_search" to 3,
            "experiments.local_tools" to 4,
            "experiments.rich_blocks" to 5,
            "experiments.tools_mcp" to 7
        )
    )

    fun experiments(hasStandaloneTitle: Boolean): SettingsRevealLayout =
        if (hasStandaloneTitle) experiments else experiments.withoutStandaloneTitle()

    /** Appearance page: the four theme rows all live in the section's first item. */
    val appearance: SettingsRevealLayout = SettingsRevealLayout(
        mapOf(
            "appearance.theme.system" to 0,
            "appearance.theme.light" to 0,
            "appearance.theme.dark" to 0,
            "appearance.theme.soft_glass" to 0
        )
    )

    /** Device page: both capability rows are inside the single authorisation item. */
    val device: SettingsRevealLayout = SettingsRevealLayout(
        mapOf(
            "privacy.device_access" to 1,
            "privacy.sms" to 1
        )
    )

    fun device(hasStandaloneTitle: Boolean): SettingsRevealLayout =
        if (hasStandaloneTitle) device else device.withoutStandaloneTitle()

    /** Layout of the logs page for the current runtime state; see [logsRevealSlots]. */
    fun logs(
        runtimeLogCount: Int,
        agentLogCount: Int,
        hasDiagnosticReport: Boolean,
        showsEmptyState: Boolean,
        hasStandaloneTitle: Boolean = true
    ): SettingsRevealLayout = SettingsRevealLayout.ofSlots(
        logsRevealSlots(runtimeLogCount, agentLogCount, hasDiagnosticReport, showsEmptyState, hasStandaloneTitle)
    )

    /** Layouts whose indices do not depend on runtime state, for the coverage audit. */
    val static: List<SettingsRevealLayout> = listOf(search, privacy, experiments, appearance, device)

    /** Every row this package can locate, across all pages. */
    val rows: Set<String> = static.flatMap { it.spotIds }.toSet() + logsRevealRows
}

/**
 * Bounded attempts at landing on a row whose item may not be emitted on the first frame.
 *
 * Eight frames is deliberately short: past that, the state is not "not composed yet" but "this page
 * will never emit that item", and retrying forever would fight the user's own scrolling.
 */
internal const val REVEAL_SCROLL_ATTEMPTS: Int = 8

/**
 * Scrolls to the item of [layout] that owns the active request.
 *
 * Runs once per request token: `animateScrollToItem` is animated, and re-triggering it on every
 * recomposition would fight the user's own scrolling while the ring is visible.
 *
 * The layout is re-read on every attempt (`rememberUpdatedState`) rather than captured once: the page
 * rebuilds it from its current state, so a record that streams in between the request and the retry is
 * found instead of being missed against a stale index.
 */
@Composable
internal fun RevealScrollEffect(
    state: LazyListState,
    reveal: SettingsRevealState?,
    layout: SettingsRevealLayout
) {
    val request = reveal?.request ?: return
    val latestLayout by rememberUpdatedState(layout)
    LaunchedEffect(request.token) {
        repeat(REVEAL_SCROLL_ATTEMPTS) {
            val index = latestLayout.itemIndexOf(request.spotId)
            if (index != null) {
                state.animateScrollToItem(index)
                return@LaunchedEffect
            }
            revealSettle()
        }
    }
}
