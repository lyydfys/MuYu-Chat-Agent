package com.muyuchat.core.dsh.a11y.policy

/**
 * Pure tree policy: caps, truncation, password redaction and node lookup.
 *
 * The Android adapter only walks the real `AccessibilityNodeInfo` tree and produces
 * [A11yNodeDraft]s; every decision that a reviewer might question (how much text is kept, what a
 * password field exposes, which node a text/point/ref resolves to) lives here and is unit-tested
 * on the JVM.
 */
object A11yTreePolicy {

    const val MAX_RESOURCE_ID_CHARS = 128
    const val MAX_STATE_DESCRIPTION_CHARS = 160
    const val MAX_ROLE_CHARS = 32
    const val MAX_ACTIONS = 12
    const val MAX_ACTION_TOKEN_CHARS = 32

    /** Shown when the readable tree is empty; the reference uses the same guidance. */
    const val EMPTY_SCREEN_HINT =
        "当前界面没有可读控件（常见于 Unity/游戏/自绘界面）。请改用 android_see 截屏看图，" +
            "并优先用分数坐标（fx/fy，0~1）点击/滑动——截图会被模型查看器缩放，绝对像素坐标会点偏。"

    /**
     * Applies the node/depth/text caps and password redaction.
     *
     * Nodes are emitted in DFS order, and the emitted list is always a prefix of [drafts], so
     * `node.index` keeps pointing at the same `AccessibilityNodeInfo` handle the adapter captured.
     * When the global text budget is exhausted the remaining nodes are not listed and
     * [A11yTreeSnapshot.truncated] / [A11yTreeSnapshot.textTruncated] say so.
     */
    fun buildSnapshot(
        generation: Long,
        packageName: String,
        windowId: Int,
        drafts: List<A11yNodeDraft>,
        walkTruncated: Boolean
    ): A11yTreeSnapshot {
        val nodes = ArrayList<A11yNode>(minOf(drafts.size, A11yLimits.MAX_NODES))
        val emittedIndices = HashSet<Int>(minOf(drafts.size, A11yLimits.MAX_NODES))
        var nodeCapReached = false
        var depthCapReached = false
        var textCapReached = false
        var budget = A11yLimits.MAX_SCREEN_TEXT_CHARS
        var redactedCount = 0

        for ((position, draft) in drafts.withIndex()) {
            if (position >= A11yLimits.MAX_NODES) {
                nodeCapReached = true
                break
            }
            if (draft.depth > A11yLimits.MAX_DEPTH) {
                depthCapReached = true
                continue
            }
            val password = draft.password
            val text = if (password) "" else truncate(draft.text)
            val desc = if (password) "" else truncate(draft.desc)
            val stateDescription = if (password) null else sanitizeSingleLine(draft.stateDescription, MAX_STATE_DESCRIPTION_CHARS)
            val resourceId = sanitizeIdentifier(draft.resourceId, MAX_RESOURCE_ID_CHARS)
            val role = sanitizeToken(draft.role, MAX_ROLE_CHARS)
            val actions = sanitizeActions(draft.actions)
            val parentIndex = if (draft.parentIndex in 0 until position && draft.parentIndex in emittedIndices) {
                draft.parentIndex
            } else {
                -1
            }
            val displayId = draft.displayId.coerceAtLeast(0)
            val rangeMin = draft.rangeMin?.takeIf { it.isFinite() }
            val rangeMax = draft.rangeMax?.takeIf { it.isFinite() }
            val rangeCurrent = if (password) null else draft.rangeCurrent?.takeIf { it.isFinite() }
            if (password) redactedCount++
            val cost = text.length + desc.length + (stateDescription?.length ?: 0)
            if (cost > budget) {
                textCapReached = true
                break
            }
            budget -= cost
            emittedIndices.add(position)
            nodes += A11yNode(
                index = position,
                depth = draft.depth,
                text = text,
                desc = desc,
                cls = draft.cls,
                rect = draft.rect,
                clickable = draft.clickable,
                input = draft.input,
                checked = draft.checked,
                selected = draft.selected,
                scrollable = draft.scrollable,
                password = password,
                redacted = password,
                ref = A11yNodeRef(generation, position),
                resourceId = resourceId,
                parentIndex = parentIndex,
                displayId = displayId,
                visible = draft.visible,
                enabled = draft.enabled,
                checkable = draft.checkable,
                stateDescription = stateDescription,
                role = role,
                actions = actions,
                rangeMin = rangeMin,
                rangeMax = rangeMax,
                rangeCurrent = rangeCurrent
            )
        }

        val truncated = walkTruncated || nodeCapReached || depthCapReached || textCapReached
        return A11yTreeSnapshot(
            generation = generation,
            packageName = packageName,
            windowId = windowId,
            nodes = nodes,
            truncated = truncated,
            textTruncated = textCapReached,
            redactedCount = redactedCount
        )
    }

    /** Caps one node label at [A11yLimits.MAX_NODE_TEXT_CHARS] with the reference's ellipsis. */
    fun truncate(value: String): String {
        val trimmed = value.trim()
        if (trimmed.length <= A11yLimits.MAX_NODE_TEXT_CHARS) return trimmed
        return trimmed.take(A11yLimits.MAX_NODE_TEXT_CHARS) + "…"
    }

    /**
     * Derives a normalized semantic role from widget class metadata and honest flags.
     * Returns `null` for generic or unknown containers rather than guessing.
     */
    fun normalizeRole(className: String, input: Boolean = false): String? {
        val simple = className.substringAfterLast('.').trim().lowercase()
        val role = when {
            simple.isEmpty() -> null
            "switch" in simple || simple == "togglebutton" -> "switch"
            "checkbox" in simple || simple == "checkedtextview" -> "checkbox"
            "radiobutton" in simple -> "radio"
            "seekbar" in simple || simple == "slider" -> "slider"
            "progressbar" in simple || "ratingbar" in simple -> "progress"
            "edittext" in simple -> "edit"
            "spinner" in simple -> "dropdown"
            "imagebutton" in simple || simple == "button" || simple.endsWith("button") -> "button"
            simple == "recyclerview" || simple == "listview" || simple == "gridview" ||
                simple.endsWith("listview") -> "list"
            simple == "scrollview" || simple.endsWith("scrollview") -> "scroll"
            simple == "tabwidget" || simple == "tabview" || simple.endsWith("tabview") ||
                simple == "tab" -> "tab"
            "webview" in simple -> "webview"
            "imageview" in simple -> "image"
            "textview" in simple -> "text"
            else -> null
        }
        return role ?: if (input) "edit" else null
    }

    /** Strips control characters and enforces [maxChars]; returns `null` when blank. */
    fun sanitizeIdentifier(raw: String?, maxChars: Int = MAX_RESOURCE_ID_CHARS): String? {
        if (raw == null || maxChars <= 0) return null
        val cleaned = buildString(minOf(raw.length, maxChars)) {
            for (ch in raw.trim()) {
                if (ch.code <= 0x1F || ch.code in 0x7F..0x9F) continue
                append(ch)
                if (length >= maxChars) break
            }
        }.trim()
        return cleaned.ifEmpty { null }
    }

    private fun sanitizeSingleLine(raw: String?, maxChars: Int): String? {
        if (raw == null || maxChars <= 0) return null
        val normalized = buildString(minOf(raw.length, maxChars)) {
            var lastWasSpace = true
            for (ch in raw) {
                val mapped = when {
                    ch == '\r' || ch == '\n' || ch == '\t' || ch.isWhitespace() -> ' '
                    ch.code <= 0x1F || ch.code in 0x7F..0x9F -> continue
                    else -> ch
                }
                if (mapped == ' ') {
                    if (lastWasSpace) continue
                    lastWasSpace = true
                } else {
                    lastWasSpace = false
                }
                append(mapped)
                if (length >= maxChars) break
            }
        }.trim()
        return normalized.ifEmpty { null }
    }

    private fun sanitizeToken(raw: String?, maxChars: Int): String? =
        sanitizeIdentifier(raw, maxChars)?.lowercase()

    private fun sanitizeActions(raw: List<String>): List<String> {
        if (raw.isEmpty()) return emptyList()
        val seen = LinkedHashSet<String>(minOf(raw.size, MAX_ACTIONS))
        for (entry in raw) {
            val token = sanitizeToken(entry, MAX_ACTION_TOKEN_CHARS) ?: continue
            seen.add(token)
            if (seen.size >= MAX_ACTIONS) break
        }
        return if (seen.isEmpty()) emptyList() else seen.toList()
    }

    /**
     * Best text/description match for `/tap`.
     *
     * Rank mirrors the reference service: exact+clickable (4) > partial+clickable (3) > exact (2) >
     * partial (1). Ties keep DFS order, so the result is deterministic.
     */
    fun findBestMatch(snapshot: A11yTreeSnapshot, needle: String?): A11yNode? {
        val target = needle?.trim()?.lowercase().orEmpty()
        if (target.isEmpty()) return null
        var best: A11yNode? = null
        var bestRank = 0
        for (node in snapshot.nodes) {
            if (node.password) continue
            val text = node.text.lowercase()
            val desc = node.desc.lowercase()
            val exact = text == target || desc == target
            val partial = !exact && (text.contains(target) || desc.contains(target))
            if (!exact && !partial) continue
            val rank = when {
                exact && node.clickable -> 4
                partial && node.clickable -> 3
                exact -> 2
                else -> 1
            }
            if (rank > bestRank) {
                bestRank = rank
                best = node
            }
        }
        return best
    }

    /** Deepest node containing [point]; the deepest clickable node wins when one exists. */
    fun nodeAtPoint(snapshot: A11yTreeSnapshot, point: A11yPoint): A11yNode? {
        var deepest: A11yNode? = null
        var clickable: A11yNode? = null
        for (node in snapshot.nodes) {
            if (!node.rect.contains(point)) continue
            if (deepest == null || node.depth >= deepest.depth) deepest = node
            if (node.clickable && (clickable == null || node.depth >= clickable.depth)) clickable = node
        }
        return clickable ?: deepest
    }

    /** True when a freshly captured node still is the node a stored reference pointed at. */
    fun matchesIdentity(previous: A11yNode, fresh: A11yNode): Boolean =
        previous.index == fresh.index &&
            previous.rect == fresh.rect &&
            previous.text == fresh.text &&
            previous.desc == fresh.desc &&
            previous.cls == fresh.cls
}
