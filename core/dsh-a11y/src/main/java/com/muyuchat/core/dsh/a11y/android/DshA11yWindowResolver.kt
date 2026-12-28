package com.muyuchat.core.dsh.a11y.android

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Pure JVM snapshot of one accessibility window using public SDK attributes only.
 *
 * Never uses hidden APIs (such as `AccessibilityWindowInfo.taskId`).
 */
data class WindowDescriptor(
    val windowId: Int,
    val type: Int,
    val displayId: Int,
    val packageName: String,
    val isActive: Boolean,
    val isFocused: Boolean,
    val isPiP: Boolean,
    val layer: Int,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val parentWindowId: Int = -1
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

/** Result of resolving which same-package, same-display application windows belong together. */
sealed interface WindowResolution {
    data class Resolved(
        val windowIds: List<Int>,
        val primaryWindowId: Int,
        val isSplitPane: Boolean,
        val reason: String
    ) : WindowResolution

    data class Ambiguous(
        val candidateWindowIds: List<Int>,
        val reason: String
    ) : WindowResolution

    data object None : WindowResolution
}

/** Resolved policy output plus live root handles collected in a single `service.windows` pass. */
internal class ServiceWindowSnapshot(
    val resolution: WindowResolution,
    val rootsByWindowId: Map<Int, AccessibilityNodeInfo>
)

/**
 * Pure multi-window selection policy for Activity Embedding / split-pane tablets and multi-instance
 * safety.
 *
 * Invariants:
 * - Strictly same `packageName`, same `displayId`, `TYPE_APPLICATION`, non-PiP, and pane size >= 200px.
 * - Prefers parent-child linked panes and non-overlapping sibling panes, ordered left-to-right then
 *   primary-first, capped at [MAX_SAME_TASK_WINDOWS].
 * - Returns [WindowResolution.Ambiguous] rather than guessing when multiple overlapping instances of
 *   the same package lack both parent-child linkage and a uniquely focused/active primary window.
 */
object DshA11yWindowResolver {

    const val TYPE_APPLICATION: Int = 1
    const val MAX_SAME_TASK_WINDOWS: Int = 4
    const val MIN_PANE_DIM_PX: Int = 200
    private const val MAX_SIBLING_OVERLAP_RATIO: Double = 0.15

    fun selectWindows(
        windows: List<WindowDescriptor>,
        activeWindowId: Int = -1,
        activePackage: String = ""
    ): WindowResolution {
        val eligible = windows.filter {
            it.type == TYPE_APPLICATION &&
                !it.isPiP &&
                it.packageName.isNotBlank() &&
                it.width >= MIN_PANE_DIM_PX &&
                it.height >= MIN_PANE_DIM_PX
        }
        if (eligible.isEmpty()) return WindowResolution.None

        val anchor = pickAnchor(eligible, activeWindowId, activePackage) ?: return WindowResolution.None
        val sameGroup = eligible.filter {
            it.packageName == anchor.packageName && it.displayId == anchor.displayId
        }
        if (sameGroup.isEmpty()) return WindowResolution.None
        if (sameGroup.size == 1) {
            val only = sameGroup.first()
            return WindowResolution.Resolved(
                windowIds = listOf(only.windowId),
                primaryWindowId = only.windowId,
                isSplitPane = false,
                reason = "single-window"
            )
        }

        val byId = sameGroup.associateBy { it.windowId }
        val focused = sameGroup.filter { it.isFocused }
        val active = sameGroup.filter { it.isActive }
        val uniquePrimary = focused.singleOrNull() ?: active.singleOrNull()

        // Detect overlapping distinct instances that have no parent-child link.
        val overlappingUnlinked = ArrayList<WindowDescriptor>()
        for (i in sameGroup.indices) {
            for (j in i + 1 until sameGroup.size) {
                val a = sameGroup[i]
                val b = sameGroup[j]
                if (!areParentChildLinked(a, b, byId) &&
                    overlapRatioOfSmaller(a, b) > MAX_SIBLING_OVERLAP_RATIO
                ) {
                    if (overlappingUnlinked.none { it.windowId == a.windowId }) overlappingUnlinked.add(a)
                    if (overlappingUnlinked.none { it.windowId == b.windowId }) overlappingUnlinked.add(b)
                }
            }
        }

        if (overlappingUnlinked.isNotEmpty() && uniquePrimary == null) {
            val candidateIds = overlappingUnlinked
                .sortedWith(compareByDescending<WindowDescriptor> { it.layer }.thenBy { it.left }.thenBy { it.windowId })
                .map { it.windowId }
            return WindowResolution.Ambiguous(
                candidateWindowIds = candidateIds,
                reason = "overlapping-same-package-windows-without-unique-primary"
            )
        }

        val primary = uniquePrimary
            ?: sameGroup.firstOrNull { it.windowId == activeWindowId }
            ?: anchor

        val selected = ArrayList<WindowDescriptor>(minOf(sameGroup.size, MAX_SAME_TASK_WINDOWS))
        selected.add(primary)

        // First attach parent-child linked windows in the same connected family as primary.
        val parentChildFamily = sameGroup
            .filter { it.windowId != primary.windowId && areParentChildLinked(primary, it, byId) }
            .sortedWith(compareBy<WindowDescriptor> { it.left }.thenByDescending { it.layer }.thenBy { it.windowId })
        for (candidate in parentChildFamily) {
            if (selected.size >= MAX_SAME_TASK_WINDOWS) break
            selected.add(candidate)
        }

        // Then attach non-overlapping sibling panes (e.g., tablet Activity Embedding).
        val siblings = sameGroup
            .filter { candidate -> selected.none { it.windowId == candidate.windowId } }
            .sortedWith(compareBy<WindowDescriptor> { it.left }.thenByDescending { it.layer }.thenBy { it.windowId })
        for (candidate in siblings) {
            if (selected.size >= MAX_SAME_TASK_WINDOWS) break
            val overlapsSelected = selected.any { existing ->
                !areParentChildLinked(existing, candidate, byId) &&
                    overlapRatioOfSmaller(existing, candidate) > MAX_SIBLING_OVERLAP_RATIO
            }
            if (!overlapsSelected) {
                selected.add(candidate)
            }
        }

        val ordered = selected.sortedWith(
            compareBy<WindowDescriptor> { it.left }
                .thenByDescending { it.windowId == primary.windowId }
                .thenByDescending { it.layer }
                .thenBy { it.windowId }
        )

        val hasNonOverlappingPair = ordered.indices.any { i ->
            (i + 1 until ordered.size).any { j ->
                overlapRatioOfSmaller(ordered[i], ordered[j]) <= MAX_SIBLING_OVERLAP_RATIO
            }
        }
        val reason = when {
            ordered.size == 1 && overlappingUnlinked.isNotEmpty() -> "primary-focused-overlapping-excluded"
            ordered.size == 1 -> "single-window"
            hasNonOverlappingPair -> "split-pane-siblings"
            else -> "parent-child-linked"
        }

        return WindowResolution.Resolved(
            windowIds = ordered.map { it.windowId },
            primaryWindowId = primary.windowId,
            isSplitPane = ordered.size > 1 && hasNonOverlappingPair,
            reason = reason
        )
    }

    /** Maps live `AccessibilityService.windows` using public Android SDK APIs only. */
    internal fun fromService(
        service: AccessibilityService,
        activeRoot: AccessibilityNodeInfo?
    ): ServiceWindowSnapshot {
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        if (windows.isEmpty()) {
            val roots = if (activeRoot != null) mapOf(activeRoot.windowId to activeRoot) else emptyMap()
            return ServiceWindowSnapshot(WindowResolution.None, roots)
        }

        val rootsByWindowId = LinkedHashMap<Int, AccessibilityNodeInfo>(windows.size)
        val descriptors = ArrayList<WindowDescriptor>(windows.size)
        val activeWindowId = activeRoot?.let { runCatching { it.windowId }.getOrDefault(-1) } ?: -1
        val activePackage = activeRoot?.let { runCatching { it.packageName?.toString() }.getOrNull() }.orEmpty()

        for (window in windows) {
            val windowId = runCatching { window.id }.getOrDefault(-1)
            val type = runCatching { window.type }.getOrDefault(-1)
            if (type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val isPiP = runCatching { window.isInPictureInPictureMode }.getOrDefault(false)
            if (isPiP) continue

            val bounds = Rect()
            runCatching { window.getBoundsInScreen(bounds) }
            val width = (bounds.right - bounds.left).coerceAtLeast(0)
            val height = (bounds.bottom - bounds.top).coerceAtLeast(0)
            if (width < MIN_PANE_DIM_PX || height < MIN_PANE_DIM_PX) continue

            val root = if (activeRoot != null && windowId == activeWindowId) {
                activeRoot
            } else {
                runCatching { window.root }.getOrNull()
            } ?: continue
            val pkg = runCatching { root.packageName?.toString() }.getOrNull().orEmpty()
            if (pkg.isBlank()) {
                if (root !== activeRoot && Build.VERSION.SDK_INT < 33) {
                    runCatching { root.recycle() }
                }
                continue
            }
            rootsByWindowId[windowId] = root

            val displayId = if (Build.VERSION.SDK_INT >= 30) {
                runCatching { window.displayId }.getOrDefault(0)
            } else {
                0
            }
            val parentId = runCatching { window.parent?.id }.getOrNull() ?: -1
            descriptors.add(
                WindowDescriptor(
                    windowId = windowId,
                    type = type,
                    displayId = displayId,
                    packageName = pkg,
                    isActive = runCatching { window.isActive }.getOrDefault(false),
                    isFocused = runCatching { window.isFocused }.getOrDefault(false),
                    isPiP = false,
                    layer = runCatching { window.layer }.getOrDefault(0),
                    left = bounds.left,
                    top = bounds.top,
                    right = bounds.right,
                    bottom = bounds.bottom,
                    parentWindowId = parentId
                )
            )
        }

        val resolution = selectWindows(
            windows = descriptors,
            activeWindowId = activeWindowId,
            activePackage = activePackage
        )
        return ServiceWindowSnapshot(resolution, rootsByWindowId)
    }

    private fun pickAnchor(
        eligible: List<WindowDescriptor>,
        activeWindowId: Int,
        activePackage: String
    ): WindowDescriptor? {
        if (activeWindowId >= 0) {
            val matched = eligible.firstOrNull { it.windowId == activeWindowId }
            if (matched != null && (activePackage.isBlank() || matched.packageName == activePackage)) {
                return matched
            }
        }
        val scoped = if (activePackage.isNotBlank()) {
            eligible.filter { it.packageName == activePackage }
        } else {
            eligible
        }
        if (scoped.isEmpty()) return null
        val focused = scoped.filter { it.isFocused }
        if (focused.size == 1) return focused.first()
        val active = scoped.filter { it.isActive }
        if (active.size == 1) return active.first()
        return scoped.maxWithOrNull(
            compareBy<WindowDescriptor> { it.isFocused }
                .thenBy { it.isActive }
                .thenBy { it.layer }
                .thenBy { -it.left }
        )
    }

    private fun areParentChildLinked(
        a: WindowDescriptor,
        b: WindowDescriptor,
        byId: Map<Int, WindowDescriptor>
    ): Boolean {
        if (a.windowId == b.windowId) return true
        return isAncestorOf(a, b, byId) || isAncestorOf(b, a, byId)
    }

    private fun isAncestorOf(
        possibleAncestor: WindowDescriptor,
        node: WindowDescriptor,
        byId: Map<Int, WindowDescriptor>
    ): Boolean {
        var currentParentId = node.parentWindowId
        var guard = 0
        while (currentParentId >= 0 && guard < byId.size + 1) {
            if (currentParentId == possibleAncestor.windowId) return true
            currentParentId = byId[currentParentId]?.parentWindowId ?: return false
            guard++
        }
        return false
    }

    private fun overlapRatioOfSmaller(a: WindowDescriptor, b: WindowDescriptor): Double {
        val interLeft = maxOf(a.left, b.left)
        val interTop = maxOf(a.top, b.top)
        val interRight = minOf(a.right, b.right)
        val interBottom = minOf(a.bottom, b.bottom)
        if (interRight <= interLeft || interBottom <= interTop) return 0.0
        val interArea = (interRight - interLeft).toLong() * (interBottom - interTop).toLong()
        val smallerArea = minOf(
            a.width.toLong() * a.height.toLong(),
            b.width.toLong() * b.height.toLong()
        ).coerceAtLeast(1L)
        return interArea.toDouble() / smallerArea.toDouble()
    }
}
