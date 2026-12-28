package com.muyuchat.core.dsh.a11y.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yNodeDraft
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import com.muyuchat.core.dsh.a11y.policy.A11yTreePolicy

/**
 * One captured tree: the prompt-safe snapshot plus the live handles of the nodes that were
 * emitted, in the same order (so `snapshot.nodes[i].index == i` and `handles[i]` is the same
 * `AccessibilityNodeInfo`).
 */
internal class TreeCapture(
    val snapshot: com.muyuchat.core.dsh.a11y.policy.A11yTreeSnapshot,
    val handles: List<AccessibilityNodeInfo>
)

/**
 * Thin Android walk of `AccessibilityNodeInfo`. All decisions about caps, redaction and ordering
 * are delegated to [A11yTreePolicy]; this file only maps framework types and never exposes raw node
 * text to a caller that could log it.
 */
internal object DshA11yTreeReader {

    fun capture(service: AccessibilityService, generation: Long, windowId: Int): TreeCapture {
        val activeRoot = runCatching { service.rootInActiveWindow }.getOrNull()
        val roots = sameTaskRoots(service, activeRoot)
        val drafts = ArrayList<A11yNodeDraft>()
        val handles = ArrayList<AccessibilityNodeInfo>()
        var walkTruncated = false

        for (root in roots) {
            if (drafts.size >= A11yLimits.MAX_NODES) {
                walkTruncated = true
                break
            }
            val displayId = readDisplayId(root)
            walk(root, 0, parentIndex = -1, displayId = displayId, drafts, handles) {
                walkTruncated = true
            }
        }
        val packageName = activeRoot?.packageName?.toString()
            ?: roots.firstOrNull()?.packageName?.toString().orEmpty()
        val snapshot = A11yTreePolicy.buildSnapshot(
            generation = generation,
            packageName = packageName,
            windowId = windowId,
            drafts = drafts,
            walkTruncated = walkTruncated
        )
        return TreeCapture(snapshot, handles)
    }

    /**
     * Collects the active app window root plus compatible same-package, same-display sibling or
     * parent-child `TYPE_APPLICATION` panes by delegating to [DshA11yWindowResolver].
     *
     * Never crosses app package, displayId, or PiP boundaries, and never merges ambiguous
     * overlapping instances; falls back cleanly to `[activeRoot]` when `service.windows` is empty
     * or unavailable.
     */
    fun sameTaskRoots(
        service: AccessibilityService,
        activeRoot: AccessibilityNodeInfo? = runCatching { service.rootInActiveWindow }.getOrNull()
    ): List<AccessibilityNodeInfo> {
        val windowSnapshot = DshA11yWindowResolver.fromService(service, activeRoot)
        val selected = when (val resolution = windowSnapshot.resolution) {
            is WindowResolution.Resolved -> {
                resolution.windowIds
                    .mapNotNull { windowSnapshot.rootsByWindowId[it] }
                    .ifEmpty { listOfNotNull(activeRoot) }
            }

            is WindowResolution.Ambiguous -> {
                Log.w(
                    TAG,
                    "ambiguous app windows count=${resolution.candidateWindowIds.size} " +
                        "ids=${resolution.candidateWindowIds} reason=${resolution.reason}"
                )
                if (activeRoot != null &&
                    !runCatching { activeRoot.packageName?.toString() }.getOrNull().isNullOrBlank()
                ) {
                    listOf(activeRoot)
                } else {
                    emptyList()
                }
            }

            WindowResolution.None -> listOfNotNull(activeRoot)
        }
        if (Build.VERSION.SDK_INT < 33) {
            val retained = selected.toHashSet()
            windowSnapshot.rootsByWindowId.values.forEach { handle ->
                if (handle !== activeRoot && handle !in retained) {
                    runCatching { handle.recycle() }
                }
            }
        }
        return selected
    }

    /** Lifts framework node handles after an action; no-op on API 33+ where recycle is deprecated. */
    fun recycle(capture: TreeCapture) {
        if (Build.VERSION.SDK_INT >= 33) return
        capture.handles.asReversed().forEach { handle ->
            runCatching { handle.recycle() }
        }
    }

    /** Node count for `/status`; bounded so a pathological tree cannot stall the request. */
    fun countNodes(service: AccessibilityService): Int {
        val root = service.rootInActiveWindow ?: return 0
        var count = 0
        walkAll(root) {
            if (count < A11yLimits.MAX_STATUS_NODE_COUNT) count++
        }
        return count
    }

    /** Bounds of password fields, used to black them out in a screenshot. */
    fun passwordRects(service: AccessibilityService): List<A11yRect> {
        val root = service.rootInActiveWindow ?: return emptyList()
        val rects = ArrayList<A11yRect>(4)
        walkAll(root) { node ->
            if (rects.size >= MAX_PASSWORD_REGIONS) return@walkAll
            val isPassword = runCatching { node.isPassword }.getOrDefault(false)
            if (!isPassword) return@walkAll
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() > 0 && bounds.height() > 0) {
                rects += A11yRect(bounds.left, bounds.top, bounds.width(), bounds.height())
            }
        }
        return rects
    }

    private fun walk(
        node: AccessibilityNodeInfo,
        depth: Int,
        parentIndex: Int,
        displayId: Int,
        drafts: MutableList<A11yNodeDraft>,
        handles: MutableList<AccessibilityNodeInfo>,
        onTruncated: () -> Unit
    ) {
        if (depth > A11yLimits.MAX_DEPTH) {
            onTruncated()
            return
        }
        if (drafts.size >= A11yLimits.MAX_NODES) {
            onTruncated()
            return
        }
        val emittedIndex = appendDraft(node, depth, parentIndex, displayId, drafts, handles)
        val nextParentIndex = if (emittedIndex >= 0) emittedIndex else parentIndex

        val childCount = runCatching { node.childCount }.getOrDefault(0)
        for (index in 0 until childCount) {
            val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
            walk(child, depth + 1, nextParentIndex, displayId, drafts, handles, onTruncated)
        }
    }

    private fun appendDraft(
        node: AccessibilityNodeInfo,
        depth: Int,
        parentIndex: Int,
        displayId: Int,
        drafts: MutableList<A11yNodeDraft>,
        handles: MutableList<AccessibilityNodeInfo>
    ): Int {
        val password = runCatching { node.isPassword }.getOrDefault(false)
        val rawText = if (password) "" else runCatching { node.text?.toString().orEmpty() }.getOrDefault("").trim()
        val rawDesc = if (password) "" else runCatching { node.contentDescription?.toString().orEmpty() }.getOrDefault("").trim()
        val clickable = runCatching { node.isClickable }.getOrDefault(false)
        val editable = runCatching { node.isEditable }.getOrDefault(false)
        val className = runCatching { node.className?.toString().orEmpty() }.getOrDefault("")
        val input = editable || className == EDIT_TEXT_CLASS
        val scrollable = runCatching { node.isScrollable }.getOrDefault(false)
        val checkable = runCatching { node.isCheckable }.getOrNull()
        val stateDescription = if (password || Build.VERSION.SDK_INT < 30) {
            null
        } else {
            runCatching { node.stateDescription?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        val range = runCatching { node.rangeInfo }.getOrNull()
        if (rawText.isEmpty() && rawDesc.isEmpty() && !clickable && !input && !scrollable &&
            checkable != true && range == null && stateDescription == null
        ) {
            return -1
        }

        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (bounds.width() <= 0 || bounds.height() <= 0) return -1

        val resourceId = runCatching { node.viewIdResourceName }.getOrNull()?.takeIf { it.isNotBlank() }
        val emittedIndex = drafts.size
        drafts += A11yNodeDraft(
            depth = depth,
            text = rawText,
            desc = rawDesc,
            cls = className,
            rect = A11yRect(bounds.left, bounds.top, bounds.width(), bounds.height()),
            clickable = clickable,
            input = input,
            checked = runCatching { node.isChecked }.getOrDefault(false),
            selected = runCatching { node.isSelected }.getOrDefault(false),
            scrollable = scrollable,
            password = password,
            resourceId = resourceId,
            parentIndex = parentIndex,
            displayId = displayId,
            visible = runCatching { node.isVisibleToUser }.getOrNull(),
            enabled = runCatching { node.isEnabled }.getOrNull(),
            checkable = checkable,
            stateDescription = stateDescription,
            role = A11yTreePolicy.normalizeRole(className, input = input),
            actions = readActions(node),
            rangeMin = range?.min?.takeIf { it.isFinite() },
            rangeMax = range?.max?.takeIf { it.isFinite() },
            rangeCurrent = if (password) null else range?.current?.takeIf { it.isFinite() }
        )
        handles += node
        return emittedIndex
    }

    private fun readDisplayId(root: AccessibilityNodeInfo): Int {
        if (Build.VERSION.SDK_INT < 30) return 0
        val window = runCatching { root.window }.getOrNull() ?: return 0
        return try {
            runCatching { window.displayId }.getOrDefault(0).coerceAtLeast(0)
        } finally {
            if (Build.VERSION.SDK_INT < 33) {
                runCatching { window.recycle() }
            }
        }
    }

    private fun readActions(node: AccessibilityNodeInfo): List<String> {
        val rawActions = runCatching { node.actionList }.getOrNull().orEmpty()
        if (rawActions.isEmpty()) return emptyList()
        val result = LinkedHashSet<String>(minOf(rawActions.size, A11yTreePolicy.MAX_ACTIONS))
        for (action in rawActions) {
            val token = mapActionToken(action.id) ?: continue
            result.add(token)
            if (result.size >= A11yTreePolicy.MAX_ACTIONS) break
        }
        return if (result.isEmpty()) emptyList() else result.toList()
    }

    private fun mapActionToken(actionId: Int): String? = when (actionId) {
        AccessibilityNodeInfo.ACTION_CLICK -> "click"
        AccessibilityNodeInfo.ACTION_LONG_CLICK -> "long_click"
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> "scroll_forward"
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> "scroll_backward"
        AccessibilityNodeInfo.ACTION_SET_TEXT -> "set_text"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id -> "set_progress"
        AccessibilityNodeInfo.ACTION_FOCUS -> "focus"
        AccessibilityNodeInfo.ACTION_CLEAR_FOCUS -> "clear_focus"
        AccessibilityNodeInfo.ACTION_SELECT -> "select"
        AccessibilityNodeInfo.ACTION_EXPAND -> "expand"
        AccessibilityNodeInfo.ACTION_COLLAPSE -> "collapse"
        AccessibilityNodeInfo.ACTION_COPY -> "copy"
        AccessibilityNodeInfo.ACTION_PASTE -> "paste"
        AccessibilityNodeInfo.ACTION_CUT -> "cut"
        AccessibilityNodeInfo.ACTION_DISMISS -> "dismiss"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id -> "scroll_up"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id -> "scroll_down"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id -> "scroll_left"
        AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id -> "scroll_right"
        else -> null
    }

    private fun walkAll(node: AccessibilityNodeInfo, visitor: (AccessibilityNodeInfo) -> Unit) {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        val depth = ArrayDeque<Int>()
        stack.addLast(node)
        depth.addLast(0)
        var visited = 0
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val currentDepth = depth.removeLast()
            if (currentDepth > A11yLimits.MAX_DEPTH) continue
            visited++
            if (visited > A11yLimits.MAX_STATUS_NODE_COUNT * 4) return
            visitor(current)
            val childCount = runCatching { current.childCount }.getOrDefault(0)
            for (index in 0 until childCount) {
                val child = runCatching { current.getChild(index) }.getOrNull() ?: continue
                stack.addLast(child)
                depth.addLast(currentDepth + 1)
            }
        }
    }

    private const val TAG = "dsh-a11y"
    private const val EDIT_TEXT_CLASS = "android.widget.EditText"
    private const val MAX_PASSWORD_REGIONS = 32
}
