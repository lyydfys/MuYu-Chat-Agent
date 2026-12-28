package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.a11y.policy.A11yNode

/**
 * One screen's worth of candidate controls, described the three ways a UI can identify a control.
 *
 * [byText] is the visible label, [byDescription] the accessibility description, [byId] the
 * view's real `viewIdResourceName` (`A11yNode.resourceId`, never `cls`), and [byLegacyClass] an
 * explicit opt-in class-name selector kept only for backwards compatibility.
 */
data class ScreenTarget(
    val byText: List<String> = emptyList(),
    val byId: List<String> = emptyList(),
    val byDescription: List<String> = emptyList(),
    val byLegacyClass: List<String> = emptyList(),
    val targetRole: String? = null,
    val preferredDisplayId: Int? = null,
    val preferredRowLabel: String? = null
) {
    val isEmpty: Boolean
        get() = byText.isEmpty() && byId.isEmpty() && byDescription.isEmpty() && byLegacyClass.isEmpty()
}

/** How well a node matched; ordered worst-to-best so the natural enum order is the ranking. */
enum class ScreenMatchKind {
    /** One label contains the other, e.g. needle "搜索" inside label "搜索联系人". */
    CONTAINS,

    /** Label equals the needle after normalisation. */
    EXACT
}

/** Which route produced a candidate. [ID] strictly matches real `resourceId`, never `cls`. */
enum class ScreenMatchRoute { TEXT, ID, DESCRIPTION, LEGACY_CLASS }

/** Result of deterministic G02 6-factor weighted scoring for one candidate node. */
data class WeightedScreenCandidate(
    val candidate: ScreenCandidate,
    val score: Double,
    val evidenceCount: Int,
    val featureCoverage: Double,
    val breakdown: Map<String, Double>
)

/** Outcome of G02 weighted disambiguation (threshold >= 0.80, margin >= 0.15, >= 2 evidences). */
sealed interface WeightedTargetResolution {
    data class Confident(val winner: WeightedScreenCandidate) : WeightedTargetResolution
    data class LowConfidence(
        val candidates: List<WeightedScreenCandidate>,
        val reason: String
    ) : WeightedTargetResolution
    data object NotFound : WeightedTargetResolution
    data class SensitiveFiltered(val filteredCount: Int) : WeightedTargetResolution
}

/** One ranked candidate: the node plus why it matched, for [AgentScreenTargetResolver.describeCandidates]. */
data class ScreenCandidate(
    val node: A11yNode,
    val kind: ScreenMatchKind,
    val route: ScreenMatchRoute,
    /** The needle that matched, so a model can see which of its words landed. */
    val needle: String
)

/**
 * Pure disambiguation result for S07 safe targeting.
 *
 * Callers must NEVER blindly tap when the outcome is [NotFound], [Ambiguous], or [SensitiveFiltered].
 */
sealed interface TargetResolutionResult {
    data class Unique(val candidate: ScreenCandidate) : TargetResolutionResult
    data class Ambiguous(val candidates: List<ScreenCandidate>) : TargetResolutionResult
    data object NotFound : TargetResolutionResult
    data class SensitiveFiltered(val filteredCount: Int) : TargetResolutionResult
}

/**
 * When `device.screen` tap-by-text finds nothing, work out *what the model probably meant*.
 *
 * The accessibility engine already has an exact-match reader (`A11yTreePolicy.findBestMatch`), and
 * that stays the authoritative hit path: a tap that resolves exactly never reaches this file. This
 * resolver exists for the miss case — the model asked for a control the tree cannot match verbatim
 * (a partial label, a differently-cased word, a self-drawn row whose only desc is a fragment) and
 * would otherwise have to guess coordinates. Instead it returns a short ranked list the model can
 * choose from, or act on with a coordinate tap.
 *
 * Matching rules, deliberately simple and explainable:
 *  - **Normalised, case- and whitespace-insensitive.** Labels and needles are trimmed, lower-cased
 *    and have inner whitespace collapsed, so `"  搜索  联系人 "` and `"搜索 联系人"` are the same.
 *  - **Bidirectional containment.** Either the label contains the needle *or* the needle contains
 *    the label. The second direction is what makes a natural-language goal work: the goal
 *    "帮我点开搜索按钮" contains the node label "搜索", which is exactly the intended control.
 *  - **Short labels never match by containment.** A one-character container label would otherwise
 *    match every sentence; containment requires the contained side to be at least
 *    [AgentScreenTargetResolver.MIN_CONTAINMENT_CHARS] characters.
 *  - **No fuzzy grade, on purpose.** A near-miss guess ("登陆" for "登录") and an unrelated neighbour
 *    ("搜图" vs "搜索") measure identically under character overlap, so no threshold separates them.
 *    Offering a wrong control is worse than offering none, so a miss returns an empty list and the
 *    model is told to try a different word.
 *  - **Password nodes are never candidates.** The reader redacts their text; offering an empty
 *    redacted row as "the closest match" would invite a blind tap into a credential field.
 *  - **Ranked, capped, deterministic.** EXACT > CONTAINS; inside a kind, actionable nodes
 *    (clickable or input) first, then text-route hits, then shallower depth, then capture order.
 *    At most [AgentScreenTargetResolver.MAX_CANDIDATES] are returned, so a model's prompt stays
 *    bounded and the same tree always yields the same list.
 */
object AgentScreenTargetResolver {

    /** How many candidates a model is offered; enough to disambiguate, short enough to read. */
    const val MAX_CANDIDATES: Int = 5

    /** Smallest label/needle that may match by containment, in characters. */
    const val MIN_CONTAINMENT_CHARS: Int = 2

    /** Needles shorter than this are dropped: a single character matches half a screen. */
    private const val MIN_NEEDLE_CHARS: Int = 2

    /**
     * Candidates for a natural-language [goal], e.g. the text the model passed to `tap`.
     *
     * The goal is split into needles (see [needlesOf]); every node is then matched against every
     * needle on all three routes. This is the entry point the screen tool calls after an exact tap
     * miss.
     */
    fun resolve(goal: String, nodes: List<A11yNode>): List<A11yNode> {
        // A goal is not a field: the same needles are offered to both the text and the description
        // route so an icon-only row (empty text, named only by its description) stays reachable.
        val needles = needlesOf(goal)
        return candidates(ScreenTarget(byText = needles, byDescription = needles), nodes)
            .map { it.node }
    }

    /** Candidates for an explicit [target]; the route a needle came from is part of the ranking. */
    fun resolve(target: ScreenTarget, nodes: List<A11yNode>): List<A11yNode> =
        candidates(target, nodes).map { it.node }

    /** Ranked candidates with their match reason; empty when nothing resembles the target. */
    fun candidates(target: ScreenTarget, nodes: List<A11yNode>): List<ScreenCandidate> =
        scoreAll(target, nodes).scored.take(MAX_CANDIDATES)

    /**
     * Pure disambiguation over [goal] so callers never blindly tap 0 or >=2 equivalent controls.
     */
    fun disambiguate(goal: String, nodes: List<A11yNode>): TargetResolutionResult {
        val needles = needlesOf(goal)
        return disambiguate(ScreenTarget(byText = needles, byDescription = needles), nodes)
    }

    /**
     * Pure disambiguation over an explicit [target].
     *
     * Distinguishes [TargetResolutionResult.Unique], [TargetResolutionResult.Ambiguous],
     * [TargetResolutionResult.NotFound], and [TargetResolutionResult.SensitiveFiltered] without
     * ever exposing password or redacted nodes.
     */
    fun disambiguate(target: ScreenTarget, nodes: List<A11yNode>): TargetResolutionResult {
        if (target.isEmpty || nodes.isEmpty()) return TargetResolutionResult.NotFound
        val (scoredRaw, sensitiveMatchedCount) = scoreAll(target, nodes)
        if (scoredRaw.isEmpty()) {
            return if (sensitiveMatchedCount > 0) {
                TargetResolutionResult.SensitiveFiltered(sensitiveMatchedCount)
            } else {
                TargetResolutionResult.NotFound
            }
        }
        val nodesByIndex = nodes.associateBy { it.index }
        val inferredHeight = nodes.maxOfOrNull { it.rect.y + it.rect.h } ?: 0
        val scored = collapseNestedSameLabelDuplicates(scoredRaw, nodesByIndex, inferredHeight)
        if (scored.size == 1) {
            return TargetResolutionResult.Unique(scored[0])
        }
        val topKind = scored[0].kind
        val topTier = scored.filter { it.kind == topKind }
        if (topTier.size == 1) {
            return TargetResolutionResult.Unique(topTier[0])
        }
        val effectivelyActionable = topTier.filter {
            effectiveActionableContainer(it.node, nodesByIndex, inferredHeight) != null
        }
        if (effectivelyActionable.size == 1) {
            return TargetResolutionResult.Unique(effectivelyActionable[0])
        }
        if (effectivelyActionable.size > 1) {
            val distinctContainers = effectivelyActionable.mapNotNull { cand ->
                val container = effectiveActionableContainer(cand.node, nodesByIndex, inferredHeight)
                container?.let { cand.node.displayId to it }
            }.distinct()
            return if (distinctContainers.size == 1) {
                TargetResolutionResult.Unique(effectivelyActionable[0])
            } else {
                TargetResolutionResult.Ambiguous(scored.take(MAX_CANDIDATES))
            }
        }
        val nonHeaders = topTier.filterNot { isHeaderOrTitleNode(it.node, nodesByIndex, inferredHeight) }
        return if (nonHeaders.size == 1) {
            TargetResolutionResult.Unique(nonHeaders[0])
        } else {
            TargetResolutionResult.Ambiguous(scored.take(MAX_CANDIDATES))
        }
    }

    /**
     * The model-facing list of [candidates].
     *
     * Every line carries the capture index (which `tap` accepts as a pixel-free reference), the
     * label, the identifier, the pixel bounds and the match reason. Bounds are not decoration: they
     * are how the model decides between two identically-labelled rows, and how it can fall back to a
     * coordinate tap on the rectangle it picked. Returns `""` for an empty list so a caller can
     * concatenate it unconditionally.
     */
    fun describeCandidates(candidates: List<ScreenCandidate>): String {
        if (candidates.isEmpty()) return ""
        val builder = StringBuilder()
        candidates.forEachIndexed { position, candidate ->
            if (builder.isNotEmpty()) builder.append('\n')
            val node = candidate.node
            builder.append(position).append(". ")
                .append("index=").append(node.index).append(' ')
                .append("bounds=")
                .append(node.rect.x).append(',').append(node.rect.y)
                .append(' ').append(node.rect.w).append('x').append(node.rect.h)
            val label = labelOf(node)
            if (label.isNotEmpty()) builder.append(" text=\"").append(label).append('"')
            builder.append(" id=").append(node.resourceId?.takeIf { it.isNotBlank() } ?: "(none)")
            if (node.cls.isNotBlank()) builder.append(" cls=").append(node.cls)
            node.role?.takeIf { it.isNotBlank() }?.let { builder.append(" role=").append(it) }
            val flags = buildList {
                if (node.clickable) add("tap")
                if (node.input) add("input")
                if (node.scrollable) add("scroll")
                if (node.checkable == true) add(if (node.checked) "checked=true" else "checked=false")
                if (node.enabled == false) add("disabled")
            }
            if (flags.isNotEmpty()) builder.append(" (").append(flags.joinToString(",")).append(')')
            builder.append(" match=").append(candidate.kind.name.lowercase())
                .append('/').append(candidate.route.name.lowercase())
        }
        return builder.toString()
    }

    /** Convenience: [describeCandidates] over [resolve], for the tool's "no exact match" result. */
    fun describeCandidatesOf(goal: String, nodes: List<A11yNode>): String {
        val needles = needlesOf(goal)
        return describeCandidates(candidates(ScreenTarget(byText = needles, byDescription = needles), nodes))
    }

    // ------------------------------------------------------------------ matching

    private data class ScoreSummary(
        val scored: List<ScreenCandidate>,
        val sensitiveMatchedCount: Int
    )

    private fun scoreAll(target: ScreenTarget, nodes: List<A11yNode>): ScoreSummary {
        if (target.isEmpty || nodes.isEmpty()) return ScoreSummary(emptyList(), 0)
        val scored = ArrayList<ScreenCandidate>()
        var sensitiveMatched = 0
        for (node in nodes) {
            // A redacted password row has no readable label and must never be offered as a hit.
            if (node.password || node.redacted) {
                if (bestMatchFor(node, target) != null) sensitiveMatched += 1
                continue
            }
            // G02 hard exclusion: never select explicitly hidden, disabled, wrong-display, or
            // zero-area nodes (null means unknown on legacy trees and stays permitted).
            if (node.visible == false || node.enabled == false) continue
            if (target.preferredDisplayId != null && node.displayId != target.preferredDisplayId) continue
            if (node.rect.w <= 0 || node.rect.h <= 0) continue
            bestMatchFor(node, target)?.let(scored::add)
        }
        val sorted = scored.sortedWith(
            compareByDescending<ScreenCandidate> { it.kind.ordinal }
                .thenByDescending { it.node.clickable || it.node.input }
                .thenBy { it.route.ordinal }
                .thenBy { it.node.depth }
                .thenBy { it.node.index }
        )
        return ScoreSummary(sorted, sensitiveMatched)
    }

    /**
     * G02 6-factor weighted deterministic scorer (`0.30/0.20/0.15/0.15/0.10/0.10`).
     * Missing features contribute 0.0 (never free positive credit). For read-only navigation,
     * [WeightedTargetResolution.Confident] requires normalized score >= 0.80, margin >= 0.15,
     * and >= 2 independent evidences. Dangerous actions remain governed by policy, never score.
     */
    fun disambiguateWeighted(
        target: ScreenTarget,
        nodes: List<A11yNode>,
        requireActionable: Boolean = false
    ): WeightedTargetResolution {
        if (target.isEmpty || nodes.isEmpty()) return WeightedTargetResolution.NotFound
        val (scoredRaw, sensitiveCount) = scoreAll(target, nodes)
        if (scoredRaw.isEmpty()) {
            return if (sensitiveCount > 0) {
                WeightedTargetResolution.SensitiveFiltered(sensitiveCount)
            } else {
                WeightedTargetResolution.NotFound
            }
        }
        val nodesByIndex = nodes.associateBy { it.index }
        val inferredHeight = nodes.maxOfOrNull { it.rect.y + it.rect.h } ?: 0
        val deduped = collapseNestedSameLabelDuplicates(scoredRaw, nodesByIndex, inferredHeight)
            .filter { !requireActionable || it.node.clickable || it.node.input || it.node.actions.isNotEmpty() }
        if (deduped.isEmpty()) return WeightedTargetResolution.NotFound

        val weighted = deduped.map { candidate ->
            val node = candidate.node
            val breakdown = LinkedHashMap<String, Double>(6)
            var evidence = 0
            var availableWeight = 0.0

            // 30% semantic (text/description)
            val hasSemanticField = node.text.isNotBlank() || node.desc.isNotBlank()
            if (hasSemanticField) availableWeight += WEIGHT_SEMANTIC
            val semanticScore = when (candidate.route) {
                ScreenMatchRoute.TEXT, ScreenMatchRoute.DESCRIPTION ->
                    if (candidate.kind == ScreenMatchKind.EXACT) WEIGHT_SEMANTIC else WEIGHT_SEMANTIC * 0.67
                else -> 0.0
            }
            if (semanticScore > 0.0) evidence += 1
            breakdown["semantic"] = semanticScore

            // 20% target role (missing role gives 0)
            val wantedRole = target.targetRole?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            val hasRoleField = !node.role.isNullOrBlank() || node.checkable != null
            if (wantedRole != null && hasRoleField) availableWeight += WEIGHT_ROLE
            val roleScore = if (wantedRole != null) {
                val matchesRole = node.role?.lowercase() == wantedRole ||
                    (wantedRole == "switch" && node.checkable == true) ||
                    (wantedRole == "edit" && node.input)
                if (matchesRole) WEIGHT_ROLE else 0.0
            } else {
                0.0
            }
            if (roleScore > 0.0) evidence += 1
            breakdown["role"] = roleScore

            // 15% real resourceId (never cls!)
            val hasResId = !node.resourceId.isNullOrBlank()
            if (hasResId) availableWeight += WEIGHT_RESOURCE_ID
            val resIdScore = if (hasResId && target.byId.isNotEmpty()) {
                val normId = node.resourceId!!.normalize()
                when {
                    target.byId.any { normId == it.normalize() } -> WEIGHT_RESOURCE_ID
                    target.byId.any { it.normalize().length >= MIN_CONTAINMENT_CHARS && normId.contains(it.normalize()) } ->
                        WEIGHT_RESOURCE_ID * 0.67
                    else -> 0.0
                }
            } else {
                0.0
            }
            if (resIdScore > 0.0) evidence += 1
            breakdown["resourceId"] = resIdScore

            // 15% row/region association via shared parent sibling label
            val rowHint = target.preferredRowLabel?.normalize()?.takeIf { it.length >= MIN_CONTAINMENT_CHARS }
            val hasParent = node.parentIndex >= 0
            if (hasParent && rowHint != null) availableWeight += WEIGHT_ROW_REGION
            val rowMatched = if (hasParent && rowHint != null) {
                nodesByIndex.values.any { sibling ->
                    sibling.index != node.index &&
                        !sibling.password &&
                        !sibling.redacted &&
                        sibling.parentIndex == node.parentIndex &&
                        sibling.displayId == node.displayId &&
                        (sibling.text.normalize().contains(rowHint) || sibling.desc.normalize().contains(rowHint))
                }
            } else {
                false
            }
            val rowScore = if (rowMatched) WEIGHT_ROW_REGION else 0.0
            if (rowScore > 0.0) evidence += 1
            breakdown["rowRegion"] = rowScore

            // 10% action capability
            val hasActionMeta = node.clickable || node.input || node.scrollable || node.actions.isNotEmpty()
            if (hasActionMeta) availableWeight += WEIGHT_ACTION
            val actionScore = if (node.clickable || node.input || node.actions.any { it == "click" || it == "set_text" }) {
                WEIGHT_ACTION
            } else if (node.scrollable) {
                WEIGHT_ACTION * 0.5
            } else {
                0.0
            }
            if (actionScore > 0.0) evidence += 1
            breakdown["action"] = actionScore

            // 10% context path (explicit visible/enabled/state/display alignment)
            val hasContextMeta = node.visible != null || node.enabled != null || !node.stateDescription.isNullOrBlank()
            if (hasContextMeta) availableWeight += WEIGHT_CONTEXT
            val contextScore = if (node.visible == true && node.enabled == true) {
                WEIGHT_CONTEXT
            } else if (node.visible == true || node.enabled == true) {
                WEIGHT_CONTEXT * 0.5
            } else {
                0.0
            }
            if (contextScore > 0.0) evidence += 1
            breakdown["context"] = contextScore

            val total = breakdown.values.sum()
            val coverage = (availableWeight / 1.0).coerceIn(0.0, 1.0)
            WeightedScreenCandidate(
                candidate = candidate,
                score = total,
                evidenceCount = evidence,
                featureCoverage = coverage,
                breakdown = breakdown
            )
        }.sortedWith(
            compareByDescending<WeightedScreenCandidate> { it.score }
                .thenByDescending { it.evidenceCount }
                .thenBy { it.candidate.node.depth }
                .thenBy { it.candidate.node.index }
        )

        val top = weighted[0]
        val second = weighted.getOrNull(1)
        val marginOk = second == null || (top.score - second.score) >= WEIGHTED_MIN_MARGIN
        return when {
            top.score < WEIGHTED_CONFIDENT_THRESHOLD ->
                WeightedTargetResolution.LowConfidence(weighted.take(MAX_CANDIDATES), "below_threshold")
            top.evidenceCount < WEIGHTED_MIN_EVIDENCE ->
                WeightedTargetResolution.LowConfidence(weighted.take(MAX_CANDIDATES), "insufficient_evidence")
            !marginOk ->
                WeightedTargetResolution.LowConfidence(weighted.take(MAX_CANDIDATES), "insufficient_margin")
            else -> WeightedTargetResolution.Confident(top)
        }
    }

    /**
     * Binds a row-level `(label -> sibling control)` pair sharing the same non-negative
     * `parentIndex` and `displayId`, returning `null` when absent or ambiguous (G02.2).
     */
    fun findUniqueRowSiblingControl(
        rowLabel: String,
        nodes: List<A11yNode>,
        requireCheckable: Boolean = false,
        requiredRole: String? = null
    ): A11yNode? {
        val needle = rowLabel.normalize()
        if (needle.length < MIN_CONTAINMENT_CHARS) return null
        val matchedParents = nodes.filter { n ->
            !n.password && !n.redacted && n.visible != false &&
                n.parentIndex >= 0 &&
                (n.text.normalize() == needle || n.desc.normalize() == needle)
        }.map { it.parentIndex to it.displayId }.distinct()
        if (matchedParents.size != 1) return null
        val (parentIdx, displayId) = matchedParents.single()
        val siblings = nodes.filter { n ->
            !n.password && !n.redacted && n.visible != false && n.enabled != false &&
                n.parentIndex == parentIdx &&
                n.displayId == displayId &&
                (!requireCheckable || n.checkable == true) &&
                (requiredRole == null || n.role?.equals(requiredRole, ignoreCase = true) == true)
        }
        return siblings.singleOrNull()
    }

    private fun bestMatchFor(node: A11yNode, target: ScreenTarget): ScreenCandidate? {
        var best: ScreenCandidate? = null
        for ((route, routeNeedles) in routesOf(target)) {
            val haystack = when (route) {
                ScreenMatchRoute.TEXT -> node.text.normalize()
                ScreenMatchRoute.DESCRIPTION -> node.desc.normalize()
                ScreenMatchRoute.ID -> node.resourceId?.normalize().orEmpty()
                ScreenMatchRoute.LEGACY_CLASS -> node.cls.normalize()
            }
            if (haystack.isEmpty()) continue
            for (needle in routeNeedles) {
                val kind = kindOf(haystack, needle) ?: continue
                val current = best
                if (current == null || kind.ordinal > current.kind.ordinal) {
                    best = ScreenCandidate(node, kind, route, needle)
                }
            }
        }
        return best
    }

    private fun routesOf(target: ScreenTarget): List<Pair<ScreenMatchRoute, List<String>>> = listOf(
        ScreenMatchRoute.TEXT to target.byText,
        ScreenMatchRoute.DESCRIPTION to target.byDescription,
        ScreenMatchRoute.ID to target.byId,
        ScreenMatchRoute.LEGACY_CLASS to target.byLegacyClass
    )

    /** Compared label: text, falling back to the description so an icon-only row still has a name. */
    private fun labelOf(node: A11yNode): String = node.text.trim().ifEmpty { node.desc.trim() }

    /**
     * Collapses nested parent+child duplicates and nodes backed by the exact same clickable
     * container on the same `displayId` emitted by Android/OEM accessibility trees for a single
     * control (e.g. a header `ViewGroup` carrying `content-desc="显示与亮度"` strictly enclosing
     * its child `TextView`, or a clickable row wrapping its title `TextView`). Distinct clickable
     * containers and equal-bounds siblings with different parents are never collapsed.
     */
    private fun collapseNestedSameLabelDuplicates(
        scored: List<ScreenCandidate>,
        nodesByIndex: Map<Int, A11yNode>,
        inferredHeight: Int
    ): List<ScreenCandidate> {
        if (scored.size <= 1) return scored
        val kept = ArrayList<ScreenCandidate>(scored.size)
        for (candidate in scored) {
            val label = labelOf(candidate.node).normalize()
            val candidateContainer = effectiveActionableContainer(candidate.node, nodesByIndex, inferredHeight)
            val dup = label.isNotEmpty() && kept.any { existing ->
                val existingLabel = labelOf(existing.node).normalize()
                if (existingLabel != label ||
                    existing.kind != candidate.kind ||
                    existing.node.displayId != candidate.node.displayId
                ) {
                    return@any false
                }
                if (isStrictlyNested(existing.node.rect, candidate.node.rect)) {
                    return@any true
                }
                val existingContainer = effectiveActionableContainer(existing.node, nodesByIndex, inferredHeight)
                existingContainer != null && existingContainer == candidateContainer
            }
            if (!dup) {
                kept += candidate
            }
        }
        return kept
    }

    /**
     * Returns true when [node] represents a non-list header, action-bar, or toolbar title rather
     * than a selectable navigation or content row. Stops ancestor inspection before page-level
     * `action_bar_overlay_layout` roots so body controls are never misclassified as headers.
     */
    internal fun isHeaderOrTitleNode(
        node: A11yNode,
        nodesByIndex: Map<Int, A11yNode>,
        screenHeight: Int = 0
    ): Boolean {
        val role = node.role?.trim()?.lowercase()
        if (role == "heading" || role == "title") return true
        val resName = resourceEntryName(node.resourceId)
        if (isExplicitHeaderTitleId(resName)) return true
        if (resName in ACTION_BAR_CONTAINER_IDS) return true
        val ancestorIsActionBar = hasActionBarAncestor(node, nodesByIndex)
        if (ancestorIsActionBar && !(node.clickable || node.input)) return true
        if (screenHeight >= HEADER_HEURISTIC_MIN_SCREEN_HEIGHT &&
            node.rect.y + node.rect.h <= (screenHeight * HEADER_MAX_BOTTOM_RATIO).toInt() &&
            !node.clickable &&
            !node.input &&
            clickableAncestorIndex(node, nodesByIndex) == null
        ) {
            return true
        }
        return false
    }

    /**
     * Finds the nearest clickable/input non-header ancestor index on the same `displayId`,
     * stopping at scrollable lists and action-bar containers so `action_bar_container` or a
     * `RecyclerView` never confers false clickability to a child label.
     */
    internal fun clickableAncestorIndex(
        node: A11yNode,
        nodesByIndex: Map<Int, A11yNode>
    ): Int? {
        var currentParent = node.parentIndex
        var depth = 0
        val visited = HashSet<Int>(8)
        while (currentParent >= 0 && depth < MAX_ANCESTOR_WALK_DEPTH && visited.add(currentParent)) {
            val parent = nodesByIndex[currentParent] ?: return null
            if (parent.displayId != node.displayId) return null
            val parentRes = resourceEntryName(parent.resourceId)
            if (parentRes in ACTION_BAR_CONTAINER_IDS || parent.scrollable || isListContainerClass(parent.cls)) {
                return null
            }
            if (parent.clickable || parent.input) return parent.index
            currentParent = parent.parentIndex
            depth += 1
        }
        return null
    }

    private fun effectiveActionableContainer(
        node: A11yNode,
        nodesByIndex: Map<Int, A11yNode>,
        screenHeight: Int
    ): Int? {
        if (isHeaderOrTitleNode(node, nodesByIndex, screenHeight)) return null
        if (node.clickable || node.input) return node.index
        return clickableAncestorIndex(node, nodesByIndex)
    }

    private fun hasActionBarAncestor(node: A11yNode, nodesByIndex: Map<Int, A11yNode>): Boolean {
        var currentParent = node.parentIndex
        var depth = 0
        val visited = HashSet<Int>(8)
        while (currentParent >= 0 && depth < MAX_ANCESTOR_WALK_DEPTH && visited.add(currentParent)) {
            val parent = nodesByIndex[currentParent] ?: return false
            if (parent.displayId != node.displayId) return false
            val parentRes = resourceEntryName(parent.resourceId)
            if (parentRes in ACTION_BAR_CONTAINER_IDS) return true
            if (parent.scrollable || isListContainerClass(parent.cls)) return false
            currentParent = parent.parentIndex
            depth += 1
        }
        return false
    }

    private fun resourceEntryName(rawId: String?): String =
        rawId?.trim()?.lowercase()?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()

    private fun isExplicitHeaderTitleId(entryName: String): Boolean =
        entryName.isNotEmpty() && (
            entryName == "action_bar_title" ||
                entryName == "action_bar_title_expand" ||
                entryName == "action_bar_subtitle" ||
                entryName == "toolbar_title" ||
                entryName == "header_title" ||
                entryName == "miuix_appcompat_action_bar_title" ||
                entryName == "collapsing_toolbar" ||
                entryName.endsWith("action_bar_title") ||
                entryName.endsWith("toolbar_title") ||
                entryName.endsWith("header_title")
            )

    private fun isListContainerClass(cls: String): Boolean {
        val lower = cls.lowercase()
        return LIST_CONTAINER_MARKERS.any { lower.contains(it) }
    }

    private fun isStrictlyNested(a: com.muyuchat.core.dsh.a11y.policy.A11yRect, b: com.muyuchat.core.dsh.a11y.policy.A11yRect): Boolean {
        if (a.w <= 0 || a.h <= 0 || b.w <= 0 || b.h <= 0) return false
        val areaA = a.w.toLong() * a.h.toLong()
        val areaB = b.w.toLong() * b.h.toLong()
        if (areaA == areaB) return false
        val big = if (areaA > areaB) a else b
        val small = if (areaA > areaB) b else a
        val tol = 2
        return big.x <= small.x + tol &&
            big.y <= small.y + tol &&
            big.x + big.w >= small.x + small.w - tol &&
            big.y + big.h >= small.y + small.h - tol
    }

    /**
     * How [haystack] matches [needle], or `null`.
     *
     * Two grades only, deliberately. A third "fuzzy" grade was prototyped and removed: character
     * overlap cannot separate a genuine near-miss ("登陆" for "登录") from an unrelated neighbour
     * ("搜图" vs "搜索") — both measure identically — so any threshold that accepts the first also
     * accepts the second. Offering a wrong control is worse than offering none, so a miss returns
     * an empty list and the model is told to try a different word or a coordinate.
     *
     * Bidirectional containment is what makes a goal-shaped needle work, but it is also the rule
     * most able to produce nonsense, so the contained side must reach [MIN_CONTAINMENT_CHARS].
     */
    private fun kindOf(rawHaystack: String, rawNeedle: String): ScreenMatchKind? {
        val haystack = rawHaystack.normalize()
        val needle = rawNeedle.normalize()
        if (haystack.isEmpty() || needle.isEmpty()) return null
        if (haystack == needle) return ScreenMatchKind.EXACT
        val shorterIsLongEnough = minOf(haystack.length, needle.length) >= MIN_CONTAINMENT_CHARS
        if (shorterIsLongEnough && (haystack.contains(needle) || needle.contains(haystack))) {
            return ScreenMatchKind.CONTAINS
        }
        return null
    }

    // ------------------------------------------------------------------ needles

    /**
     * Splits a goal into searchable needles.
     *
     * A goal is a sentence, not a label: "帮我点开「搜索」按钮" must yield "搜索". The split is on
     * whitespace and the punctuation a chat model actually emits, and each piece is then also split
     * where a Latin word meets a CJK run, so "打开WeChat" produces both "wechat" and the surrounding
     * runs. Pieces shorter than [MIN_NEEDLE_CHARS] are dropped.
     */
    internal fun needlesOf(goal: String): List<String> {
        val trimmed = goal.trim()
        if (trimmed.isEmpty()) return emptyList()
        val pieces = trimmed.split(*NEEDLE_SEPARATORS)
        val needles = LinkedHashSet<String>()
        for (piece in pieces) {
            for (part in splitByScript(piece)) {
                val normalizedPart = part.normalize()
                if (normalizedPart.length >= MIN_NEEDLE_CHARS) needles += normalizedPart
            }
        }
        // The whole goal is also a needle: a node whose label equals the entire request is the most
        // precise hit possible, and losing it to tokenisation would be surprising.
        val whole = trimmed.normalize()
        if (whole.length >= MIN_NEEDLE_CHARS && !whole.contains(' ')) needles += whole
        return needles.toList()
    }

    /**
     * Splits at Latin/CJK boundaries so "打开WeChat" becomes "打开" and "WeChat".
     *
     * The real needles are unchanged apart from the shared punctuation split; this only stops one
     * glued token from being unmatchable.
     */
    private fun splitByScript(piece: String): List<String> {
        if (piece.length < 2) return listOf(piece)
        val out = ArrayList<String>(2)
        val current = StringBuilder()
        var currentIsLatin: Boolean? = null
        for (character in piece) {
            val latin = character.isLatinOrDigit()
            if (currentIsLatin != null && latin != currentIsLatin) {
                out += current.toString()
                current.setLength(0)
            }
            currentIsLatin = latin
            current.append(character)
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    private fun Char.isLatinOrDigit(): Boolean =
        (this in 'a'..'z') || (this in 'A'..'Z') || (this in '0'..'9')

    /**
     * Characters a model uses to separate a label from the rest of its sentence.
     *
     * Written as escapes rather than literal CJK punctuation so this list survives a toolchain that
     * rewrites the file in another encoding: a corrupted `'，'` silently becomes a two-character
     * literal and the file stops compiling.
     */
    const val WEIGHT_SEMANTIC: Double = 0.30
    const val WEIGHT_ROLE: Double = 0.20
    const val WEIGHT_RESOURCE_ID: Double = 0.15
    const val WEIGHT_ROW_REGION: Double = 0.15
    const val WEIGHT_ACTION: Double = 0.10
    const val WEIGHT_CONTEXT: Double = 0.10
    const val WEIGHTED_CONFIDENT_THRESHOLD: Double = 0.80
    const val WEIGHTED_MIN_MARGIN: Double = 0.15
    const val WEIGHTED_MIN_EVIDENCE: Int = 2
    private const val MAX_ANCESTOR_WALK_DEPTH: Int = 16
    private const val HEADER_HEURISTIC_MIN_SCREEN_HEIGHT: Int = 400
    private const val HEADER_MAX_BOTTOM_RATIO: Double = 0.14
    private val ACTION_BAR_CONTAINER_IDS: Set<String> = setOf(
        "action_bar",
        "action_bar_container",
        "action_bar_collapse_container",
        "action_bar_movable_container",
        "toolbar",
        "appbar",
        "collapsing_toolbar"
    )
    private val LIST_CONTAINER_MARKERS: List<String> = listOf(
        "recyclerview",
        "listview",
        "scrollview",
        "gridview",
        "viewpager",
        "lazycolumn"
    )

    private val NEEDLE_SEPARATORS: CharArray = charArrayOf(
        ' ', '\t', '\n', '\r', ',', '.', ';', ':', '!', '?',
        '\uFF0C', '\u3002', '\u3001', '\uFF1B', '\uFF1A', '\uFF01', '\uFF1F',
        '\u300C', '\u300D', '\u300E', '\u300F',
        '\u201C', '\u201D', '\u2018', '\u2019',
        '(', ')', '\uFF08', '\uFF09',
        '[', ']', '\u3010', '\u3011',
        '/', '\\', '-', '_', '*', '#', '@', '\'', '"'
    )
}

/** Trim, lower-case, collapse inner whitespace; the one normalisation every comparison uses. */
internal fun String.normalize(): String {
    val builder = StringBuilder(length)
    var pendingSpace = false
    for (character in trim().lowercase()) {
        if (character.isWhitespace()) {
            pendingSpace = builder.isNotEmpty()
        } else {
            if (pendingSpace) builder.append(' ')
            pendingSpace = false
            builder.append(character)
        }
    }
    return builder.toString()
}
