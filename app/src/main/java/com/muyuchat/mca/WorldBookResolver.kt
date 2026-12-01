package com.muyuchat.mca

import java.text.Normalizer
import kotlin.random.Random

/**
 * Selects the world-book entries a chat turn should carry, under a token budget.
 *
 * Split out of WorldBookStore.kt during P2. Same package, so no caller changed a single import and
 * the block itself is verbatim.
 *
 * ## What this file is, and what it still reaches
 *
 * It holds the selection algorithm plus the data classes only it needs. It is **not** a purely
 * functional helper: it calls `compileWorldBookRegex`, which stays in WorldBookStore.kt because
 * `WorldBookCodec` validates triggers with it too. That function was widened from `private` to
 * `internal` so both callers keep working, so the re2j dependency still exists on this path and is
 * stated here rather than implied by omission.
 *
 * ## Tavern semantics implemented here
 *
 *  * per-entry `scan_depth` (book-level default is 16, the pre-existing MCA window);
 *  * case-insensitive NFKC keyword matching and RE2/J regex triggers;
 *  * `match_whole_words` for ASCII triggers without changing CJK substring matching;
 *  * `exclude_keys` (any hit suppresses the entry);
 *  * `selective` with `selectiveLogic` AND_ANY / AND_ALL / NOT_ANY / NOT_ALL;
 *  * `probability` (rolled once per candidate activation, injectable for deterministic tests);
 *  * recursive activation from already-selected entry content, bounded to three rounds, honouring
 *    `prevent_recursion` / `exclude_recursion`;
 *  * `constant` entries always activate;
 *  * `sticky` keeps an entry active after its keyword stops matching, `cooldown` suppresses it for
 *    the configured number of turns afterwards, and `delay` suppresses first activation until the
 *    configured turn; the per-chat state arrives through [WorldBookActivation];
 *  * `@depth` entries are returned separately as [WorldBookDepthInjection] instead of being pasted
 *    into the system block;
 *  * explicit `before_character` / `after_character` positions are returned separately so the
 *    request builder can wrap the role card; legacy entries without a position stay in the generic
 *    system block.
 *
 * Vector/group scoring remains import metadata: the codec reports it as not executed instead of
 * pretending it works.
 */
object WorldBookResolver {
    private const val MAX_SCAN_CHARS = 24_576
    private const val MAX_RECURSION_ROUNDS = 3
    private const val MAX_SCAN_DEPTH = 128

    /** Pre-existing MCA window; a Tavern entry can override it with `scan_depth`. */
    internal const val DEFAULT_SCAN_DEPTH = 16

    fun select(
        books: List<WorldBookRecord>,
        messages: List<com.muyuchat.core.engine.ChatMessage>,
        assistantId: String,
        chatSessionId: String?,
        tokenBudget: Int,
        random: Random = Random.Default,
        defaultScanDepth: Int = DEFAULT_SCAN_DEPTH,
        activation: WorldBookActivation? = null
    ): WorldBookSelection {
        if (tokenBudget <= 0) return WorldBookSelection()
        val scopedEntries = books.asSequence()
            .filter { it.enabled && matchesScope(it, assistantId, chatSessionId) }
            .flatMap { book ->
                book.entries.asSequence()
                    .filter { it.enabled }
                    .map { entry -> ScopedEntry(book, entry) }
            }
            .toList()
        if (scopedEntries.isEmpty()) return WorldBookSelection()

        val scanMessages = messages
            .filter { it.role != com.muyuchat.core.engine.Role.SYSTEM }
        val scanTextByDepth = HashMap<Int, String>()
        fun scanTextFor(scoped: ScopedEntry): String {
            val depth = (scoped.entry.scanDepth ?: scoped.book.scanDepth ?: defaultScanDepth)
                .coerceIn(0, MAX_SCAN_DEPTH)
            return scanTextByDepth.getOrPut(depth) {
                if (depth == 0) {
                    ""
                } else {
                    boundedScanText(scanMessages.takeLast(depth).joinToString("\n") { it.content })
                }
            }
        }

        val active = LinkedHashMap<EntryKey, ActiveEntry>()
        val rejected = LinkedHashMap<EntryKey, String>()

        fun activatePrimary(scoped: ScopedEntry, text: String, reason: String): Boolean {
            val entry = scoped.entry
            if (entry.constant) {
                active[scoped.key] = ActiveEntry(scoped, "constant")
                return true
            }
            val stickyRemaining = activation?.stickyRemaining(scoped.book.id, entry.id) ?: 0
            if (stickyRemaining > 0) {
                active[scoped.key] = ActiveEntry(scoped, "sticky")
                return true
            }
            if (isExcluded(entry, text)) {
                rejected[scoped.key] = "exclude_key"
                return false
            }
            if (entry.keys.isEmpty() || entry.keys.none { matchesTrigger(it, entry, text) }) {
                return false
            }
            if (!secondaryMatches(entry, text)) {
                rejected[scoped.key] = "secondary"
                return false
            }
            if (activation != null) {
                if (activation.turnIndex < entry.delay) {
                    rejected[scoped.key] = "delay"
                    return false
                }
                if (activation.turnIndex < activation.cooldownUntil(scoped.book.id, entry.id)) {
                    rejected[scoped.key] = "cooldown"
                    return false
                }
            }
            if (!passesProbability(entry, random)) {
                rejected[scoped.key] = "probability"
                return false
            }
            active[scoped.key] = ActiveEntry(scoped, reason)
            activation?.activate(scoped.book.id, entry.id, entry.sticky, entry.cooldown)
            return true
        }

        // Primary pass: constant entries plus keyword/regex matches in the recent chat window.
        scopedEntries.forEach { scoped ->
            if (scoped.entry.constant) {
                active[scoped.key] = ActiveEntry(scoped, "constant")
            } else {
                activatePrimary(
                    scoped,
                    scanTextFor(scoped),
                    if (scoped.entry.useRegex) "regex" else "keyword"
                )
            }
        }

        // Recursive pass: selected entry text can trigger further entries, exactly like Tavern's
        // recursive scanning. Bounded rounds keep a cyclic book from expanding forever.
        if (active.isNotEmpty()) {
            var recursionText = active.values
                .filterNot { it.scoped.entry.excludeRecursion }
                .joinToString("\n\n") { it.scoped.entry.content }
            var round = 0
            while (recursionText.isNotBlank() && round < MAX_RECURSION_ROUNDS) {
                val activatedThisRound = mutableListOf<ActiveEntry>()
                scopedEntries.forEach { scoped ->
                    if (scoped.key in active || scoped.entry.constant || scoped.entry.preventRecursion) {
                        return@forEach
                    }
                    if (activatePrimary(scoped, boundedScanText(recursionText), "recursion")) {
                        activatedThisRound += requireNotNull(active[scoped.key])
                    }
                }
                if (activatedThisRound.isEmpty()) break
                recursionText = boundedScanText(
                    activatedThisRound
                        .filterNot { it.scoped.entry.excludeRecursion }
                        .joinToString("\n\n") { it.scoped.entry.content }
                )
                round += 1
            }
        }

        // Tavern groups are mutually exclusive: several triggered entries in one group must not
        // all enter the prompt. One member is chosen per group; `use_group_scoring` switches the
        // choice from uniform random to weight-proportional random.
        active.values
            .groupBy { it.scoped.entry.group }
            .filterKeys { it.isNotBlank() }
            .forEach { (_, members) ->
                if (members.size <= 1) return@forEach
                // Tavern picks one member per triggered group. With group scoring the choice is
                // weighted by `weight`; otherwise it is a uniform random pick.
                val winner = if (members.any { it.scoped.entry.useGroupScoring }) {
                    val totalWeight = members.sumOf { it.scoped.entry.weight.coerceAtLeast(1) }
                    var roll = random.nextInt(totalWeight)
                    members.first { member ->
                        roll -= member.scoped.entry.weight.coerceAtLeast(1)
                        roll < 0
                    }
                } else {
                    members[random.nextInt(members.size)]
                }
                members.forEach { member ->
                    if (member.scoped.key != winner.scoped.key) {
                        active.remove(member.scoped.key)
                        rejected[member.scoped.key] = "group_exclusion"
                    }
                }
            }

        val ordered = active.values.sortedWith(
            compareByDescending<ActiveEntry> { it.scoped.entry.constant }
                .thenByDescending { it.scoped.entry.priority }
                .thenBy { it.scoped.book.name }
                .thenBy { it.scoped.entry.id }
        )

        var usedTokens = 0
        val selected = mutableListOf<ActiveEntry>()
        val skipped = mutableListOf<Pair<ActiveEntry, String>>()
        ordered.forEach { candidate ->
            val entryTokens = estimateTokens(candidate.scoped.entry.content)
            if (entryTokens <= tokenBudget - usedTokens) {
                selected += candidate
                usedTokens += entryTokens
            } else {
                skipped += candidate to "budget"
            }
        }

        fun render(entries: List<ActiveEntry>): String = entries
            .takeIf { it.isNotEmpty() }
            ?.joinToString("\n\n") { it.scoped.entry.content }
            ?.let { "[World book]\n$it" }
            .orEmpty()

        // Tavern's default position is "before character". Entries explicitly placed before or
        // after the character are rendered around the card by the request builder instead of the
        // generic system block; @depth entries travel as request messages.
        val beforeCharacterContext = render(
            selected.filter { it.scoped.entry.position == WorldBookPosition.BEFORE_CHARACTER }
        )
        val afterCharacterContext = render(
            selected.filter { it.scoped.entry.position == WorldBookPosition.AFTER_CHARACTER }
        )
        val beforeAuthorNoteContext = render(
            selected.filter { it.scoped.entry.position == WorldBookPosition.BEFORE_AUTHOR_NOTE }
        )
        val afterAuthorNoteContext = render(
            selected.filter { it.scoped.entry.position == WorldBookPosition.AFTER_AUTHOR_NOTE }
        )
        val beforeExamplesContext = render(
            selected.filter { it.scoped.entry.position == WorldBookPosition.BEFORE_EXAMPLES }
        )
        val afterExamplesContext = render(
            selected.filter { it.scoped.entry.position == WorldBookPosition.AFTER_EXAMPLES }
        )
        val contextEntries = selected.filter {
            it.scoped.entry.position != WorldBookPosition.AT_DEPTH &&
                it.scoped.entry.position != WorldBookPosition.BEFORE_CHARACTER &&
                it.scoped.entry.position != WorldBookPosition.AFTER_CHARACTER &&
                it.scoped.entry.position != WorldBookPosition.BEFORE_AUTHOR_NOTE &&
                it.scoped.entry.position != WorldBookPosition.AFTER_AUTHOR_NOTE &&
                it.scoped.entry.position != WorldBookPosition.BEFORE_EXAMPLES &&
                it.scoped.entry.position != WorldBookPosition.AFTER_EXAMPLES
        }
        val context = render(contextEntries)

        val depthInjections = selected
            .filter { it.scoped.entry.position == WorldBookPosition.AT_DEPTH }
            .map { candidate ->
                WorldBookDepthInjection(
                    entryId = candidate.scoped.entry.id,
                    bookId = candidate.scoped.book.id,
                    content = candidate.scoped.entry.content,
                    role = candidate.scoped.entry.role,
                    depth = candidate.scoped.entry.depth
                )
            }

        return WorldBookSelection(
            context = context,
            selectedEntryIds = selected.map { it.scoped.entry.id },
            skippedEntryIds = skipped.map { it.first.scoped.entry.id } +
                rejected.map { it.key.entryId },
            estimatedTokens = usedTokens,
            selectedSources = selected.map { candidate ->
                val scoped = candidate.scoped
                WorldBookSource(
                    bookId = scoped.book.id,
                    entryId = scoped.entry.id,
                    scope = scoped.book.scope,
                    excerpt = scoped.entry.content,
                    estimatedTokens = estimateTokens(scoped.entry.content),
                    reason = candidate.reason,
                    bookName = scoped.book.name
                )
            },
            skippedSources = skipped.map { (candidate, reason) ->
                val scoped = candidate.scoped
                WorldBookSource(
                    bookId = scoped.book.id,
                    entryId = scoped.entry.id,
                    scope = scoped.book.scope,
                    excerpt = scoped.entry.content,
                    estimatedTokens = estimateTokens(scoped.entry.content),
                    reason = reason,
                    bookName = scoped.book.name
                )
            } + rejected.map { (key, reason) ->
                val scoped = requireNotNull(scopedEntries.firstOrNull { it.key == key })
                WorldBookSource(
                    bookId = scoped.book.id,
                    entryId = scoped.entry.id,
                    scope = scoped.book.scope,
                    excerpt = scoped.entry.content,
                    estimatedTokens = estimateTokens(scoped.entry.content),
                    reason = reason,
                    bookName = scoped.book.name
                )
            },
            depthInjections = depthInjections,
            beforeCharacterContext = beforeCharacterContext,
            afterCharacterContext = afterCharacterContext,
            beforeAuthorNoteContext = beforeAuthorNoteContext,
            afterAuthorNoteContext = afterAuthorNoteContext,
            beforeExamplesContext = beforeExamplesContext,
            afterExamplesContext = afterExamplesContext
        )
    }

    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        var cjk = 0
        var other = 0
        text.forEach { character ->
            if (character.isWhitespace()) return@forEach
            if (character.code in 0x2E80..0x9FFF || character.code in 0xAC00..0xD7AF ||
                character.code in 0x3040..0x30FF
            ) {
                cjk++
            } else {
                other++
            }
        }
        return (cjk + (other + 2) / 3).coerceAtLeast(1)
    }

    private fun matchesScope(
        book: WorldBookRecord,
        assistantId: String,
        chatSessionId: String?
    ): Boolean = when (book.scope) {
        WorldBookScope.GLOBAL -> true
        WorldBookScope.ASSISTANT -> book.assistantId == assistantId
        WorldBookScope.CHAT -> book.chatSessionId == chatSessionId
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase()

    private fun boundedScanText(value: String): String {
        if (value.length <= MAX_SCAN_CHARS) return value
        val half = MAX_SCAN_CHARS / 2
        return value.take(half) + "\n…\n" + value.takeLast(half)
    }

    private fun isExcluded(entry: WorldBookEntry, scanText: String): Boolean =
        entry.excludeKeys.any { matchesTrigger(it, entry, scanText) }

    private fun secondaryMatches(entry: WorldBookEntry, scanText: String): Boolean {
        if (!entry.selective || entry.secondaryKeys.isEmpty()) return true
        val matched = entry.secondaryKeys.count { matchesTrigger(it, entry, scanText) }
        return when (entry.selectiveLogic) {
            WorldBookSelectiveLogic.AND_ANY -> matched >= 1
            WorldBookSelectiveLogic.AND_ALL -> matched == entry.secondaryKeys.size
            WorldBookSelectiveLogic.NOT_ANY -> matched == 0
            WorldBookSelectiveLogic.NOT_ALL -> matched < entry.secondaryKeys.size
        }
    }

    private fun passesProbability(entry: WorldBookEntry, random: Random): Boolean {
        if (!entry.useProbability || entry.probability >= 100) return true
        if (entry.probability <= 0) return false
        return random.nextInt(100) < entry.probability
    }

    private fun matchesTrigger(
        trigger: String,
        entry: WorldBookEntry,
        scanText: String
    ): Boolean {
        if (trigger.isBlank()) return false
        if (entry.useRegex) {
            return compileWorldBookRegex(trigger, entry.caseSensitive)
                ?.matcher(scanText)?.find() == true
        }
        val normalizedTrigger = if (entry.caseSensitive) {
            Normalizer.normalize(trigger, Normalizer.Form.NFKC)
        } else {
            normalize(trigger)
        }
        val haystack = if (entry.caseSensitive) scanText else normalize(scanText)
        if (!entry.matchWholeWords || !triggerHasAsciiWordEdge(normalizedTrigger)) {
            return haystack.contains(normalizedTrigger)
        }
        var from = 0
        while (true) {
            val index = haystack.indexOf(normalizedTrigger, from)
            if (index < 0) return false
            val before = haystack.getOrNull(index - 1)
            val after = haystack.getOrNull(index + normalizedTrigger.length)
            val startOk = before == null || !isAsciiWordCharacter(before) ||
                !isAsciiWordCharacter(normalizedTrigger.first())
            val endOk = after == null || !isAsciiWordCharacter(after) ||
                !isAsciiWordCharacter(normalizedTrigger.last())
            if (startOk && endOk) return true
            from = index + 1
        }
    }

    private fun triggerHasAsciiWordEdge(value: String): Boolean =
        isAsciiWordCharacter(value.first()) || isAsciiWordCharacter(value.last())

    private fun isAsciiWordCharacter(value: Char): Boolean =
        value.code < 128 && (value.isLetterOrDigit() || value == '_')

    private data class ScopedEntry(val book: WorldBookRecord, val entry: WorldBookEntry) {
        val key: EntryKey = EntryKey(book.id, entry.id)
    }

    private data class ActiveEntry(val scoped: ScopedEntry, val reason: String)

    private data class EntryKey(val bookId: String, val entryId: String)
}
