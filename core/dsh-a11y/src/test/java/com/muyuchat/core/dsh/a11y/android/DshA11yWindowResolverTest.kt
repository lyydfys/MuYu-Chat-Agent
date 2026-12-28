package com.muyuchat.core.dsh.a11y.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DshA11yWindowResolverTest {

    @Test
    fun `resolves tablet split-pane siblings ordered left-to-right`() {
        val rightContent = window(
            id = 2,
            pkg = "com.example.tablet",
            left = 600,
            top = 0,
            right = 2000,
            bottom = 1200,
            isFocused = true,
            isActive = true,
            layer = 2
        )
        val leftNav = window(
            id = 1,
            pkg = "com.example.tablet",
            left = 0,
            top = 0,
            right = 600,
            bottom = 1200,
            isFocused = false,
            isActive = true,
            layer = 1
        )

        val resolution = DshA11yWindowResolver.selectWindows(
            windows = listOf(rightContent, leftNav),
            activeWindowId = 2,
            activePackage = "com.example.tablet"
        )

        assertTrue(resolution is WindowResolution.Resolved)
        val resolved = resolution as WindowResolution.Resolved
        assertEquals(listOf(1, 2), resolved.windowIds)
        assertEquals(2, resolved.primaryWindowId)
        assertTrue(resolved.isSplitPane)
    }

    @Test
    fun `flags overlapping multi-instance same-package windows without unique primary as Ambiguous`() {
        val instanceA = window(
            id = 11,
            pkg = "com.example.browser",
            left = 0,
            top = 0,
            right = 1080,
            bottom = 2400,
            isFocused = false,
            isActive = true,
            layer = 2
        )
        val instanceB = window(
            id = 12,
            pkg = "com.example.browser",
            left = 20,
            top = 20,
            right = 1080,
            bottom = 2400,
            isFocused = false,
            isActive = true,
            layer = 1
        )

        val resolution = DshA11yWindowResolver.selectWindows(
            windows = listOf(instanceA, instanceB),
            activeWindowId = 11,
            activePackage = "com.example.browser"
        )

        assertTrue(resolution is WindowResolution.Ambiguous)
        val ambiguous = resolution as WindowResolution.Ambiguous
        assertEquals(listOf(11, 12), ambiguous.candidateWindowIds)
    }

    @Test
    fun `resolves uniquely focused overlapping window without merging background instance`() {
        val foreground = window(
            id = 21,
            pkg = "com.example.browser",
            left = 0,
            top = 0,
            right = 1080,
            bottom = 2400,
            isFocused = true,
            isActive = true,
            layer = 2
        )
        val background = window(
            id = 22,
            pkg = "com.example.browser",
            left = 0,
            top = 0,
            right = 1080,
            bottom = 2400,
            isFocused = false,
            isActive = false,
            layer = 1
        )

        val resolution = DshA11yWindowResolver.selectWindows(
            windows = listOf(foreground, background),
            activeWindowId = 21,
            activePackage = "com.example.browser"
        )

        assertTrue(resolution is WindowResolution.Resolved)
        val resolved = resolution as WindowResolution.Resolved
        assertEquals(listOf(21), resolved.windowIds)
        assertEquals(21, resolved.primaryWindowId)
        assertFalse(resolved.isSplitPane)
    }

    @Test
    fun `allows overlapping parent-child windows from the same package`() {
        val parent = window(
            id = 30,
            pkg = "com.example.app",
            left = 0,
            top = 0,
            right = 1080,
            bottom = 2400,
            isFocused = false,
            isActive = true,
            layer = 1
        )
        val childDialog = window(
            id = 31,
            pkg = "com.example.app",
            left = 100,
            top = 600,
            right = 980,
            bottom = 1600,
            isFocused = true,
            isActive = true,
            layer = 2,
            parentWindowId = 30
        )

        val resolution = DshA11yWindowResolver.selectWindows(
            windows = listOf(parent, childDialog),
            activeWindowId = 31,
            activePackage = "com.example.app"
        )

        assertTrue(resolution is WindowResolution.Resolved)
        val resolved = resolution as WindowResolution.Resolved
        assertEquals(listOf(30, 31), resolved.windowIds)
        assertEquals(31, resolved.primaryWindowId)
        assertFalse(resolved.isSplitPane)
    }

    @Test
    fun `excludes cross-package split-screen, cross-display, PiP, non-app, and tiny windows`() {
        val active = window(
            id = 1,
            pkg = "com.example.main",
            left = 0,
            top = 0,
            right = 600,
            bottom = 1200,
            displayId = 0,
            isFocused = true,
            isActive = true
        )
        val otherPackage = window(
            id = 2,
            pkg = "com.example.other",
            left = 600,
            top = 0,
            right = 1200,
            bottom = 1200,
            displayId = 0
        )
        val otherDisplay = window(
            id = 3,
            pkg = "com.example.main",
            left = 600,
            top = 0,
            right = 1200,
            bottom = 1200,
            displayId = 1
        )
        val pipWindow = window(
            id = 4,
            pkg = "com.example.main",
            left = 800,
            top = 800,
            right = 1150,
            bottom = 1150,
            displayId = 0,
            isPiP = true
        )
        val imeWindow = window(
            id = 5,
            pkg = "com.example.main",
            left = 0,
            top = 800,
            right = 1200,
            bottom = 1200,
            type = 2
        )
        val tinyOverlay = window(
            id = 6,
            pkg = "com.example.main",
            left = 700,
            top = 0,
            right = 850,
            bottom = 400
        )

        val resolution = DshA11yWindowResolver.selectWindows(
            windows = listOf(active, otherPackage, otherDisplay, pipWindow, imeWindow, tinyOverlay),
            activeWindowId = 1,
            activePackage = "com.example.main"
        )

        assertTrue(resolution is WindowResolution.Resolved)
        val resolved = resolution as WindowResolution.Resolved
        assertEquals(listOf(1), resolved.windowIds)
        assertEquals(1, resolved.primaryWindowId)
        assertFalse(resolved.isSplitPane)
    }

    @Test
    fun `caps sibling panes at MAX_SAME_TASK_WINDOWS while keeping primary`() {
        val panes = (0 until 6).map { idx ->
            window(
                id = idx + 1,
                pkg = "com.example.grid",
                left = idx * 300,
                top = 0,
                right = (idx + 1) * 300,
                bottom = 800,
                isFocused = idx == 5,
                isActive = idx == 5
            )
        }

        val resolution = DshA11yWindowResolver.selectWindows(
            windows = panes,
            activeWindowId = 6,
            activePackage = "com.example.grid"
        )

        assertTrue(resolution is WindowResolution.Resolved)
        val resolved = resolution as WindowResolution.Resolved
        assertEquals(DshA11yWindowResolver.MAX_SAME_TASK_WINDOWS, resolved.windowIds.size)
        assertTrue(resolved.windowIds.contains(6))
        assertEquals(6, resolved.primaryWindowId)
        assertTrue(resolved.isSplitPane)
        // Left-to-right ordering preserved.
        assertEquals(listOf(1, 2, 3, 6), resolved.windowIds)
    }

    @Test
    fun `returns None when no eligible application windows remain`() {
        val onlyPip = window(
            id = 1,
            pkg = "com.example.pip",
            left = 0,
            top = 0,
            right = 400,
            bottom = 400,
            isPiP = true
        )
        assertEquals(WindowResolution.None, DshA11yWindowResolver.selectWindows(listOf(onlyPip)))
        assertEquals(WindowResolution.None, DshA11yWindowResolver.selectWindows(emptyList()))
    }

    private fun window(
        id: Int,
        pkg: String,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        type: Int = DshA11yWindowResolver.TYPE_APPLICATION,
        displayId: Int = 0,
        isActive: Boolean = false,
        isFocused: Boolean = false,
        isPiP: Boolean = false,
        layer: Int = 0,
        parentWindowId: Int = -1
    ): WindowDescriptor = WindowDescriptor(
        windowId = id,
        type = type,
        displayId = displayId,
        packageName = pkg,
        isActive = isActive,
        isFocused = isFocused,
        isPiP = isPiP,
        layer = layer,
        left = left,
        top = top,
        right = right,
        bottom = bottom,
        parentWindowId = parentWindowId
    )
}
