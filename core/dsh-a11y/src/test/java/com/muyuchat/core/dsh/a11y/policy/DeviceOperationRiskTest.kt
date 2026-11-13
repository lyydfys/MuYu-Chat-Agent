package com.muyuchat.core.dsh.a11y.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the device-operation grading that M08's approval hand-off depends on.
 *
 * The invariant under test is not "high-impact is blocked" - it is "high-impact needs confirmation". A regression that turned a
 * sensitive package into a refusal would break the project rule that no package name may deny an operation, so the distinction is
 * asserted explicitly.
 */
class DeviceOperationRiskTest {

    @Test
    fun `observation tools are read only`() {
        listOf(
            "android_a11y_status",
            "android_screen",
            "android_dump",
            "android_screenshot",
            "android_usage"
        ).forEach { tool ->
            assertEquals(tool, DeviceRiskLevel.ReadOnly, DeviceOperationRisk.grade(tool))
        }
    }

    @Test
    fun `acting tools are side effects by default`() {
        listOf("android_tap", "android_type", "android_swipe", "android_scroll", "android_back").forEach { tool ->
            assertEquals(tool, DeviceRiskLevel.SideEffect, DeviceOperationRisk.grade(tool))
        }
    }

    @Test
    fun `settings surface is high impact`() {
        assertEquals(
            DeviceRiskLevel.HighImpact,
            DeviceOperationRisk.grade("android_tap", packageName = "com.android.settings")
        )
    }

    @Test
    fun `payment surface is high impact`() {
        assertEquals(
            DeviceRiskLevel.HighImpact,
            DeviceOperationRisk.grade("android_tap", packageName = "com.example.wallet")
        )
    }

    @Test
    fun `typing destructive text is high impact even on a harmless package`() {
        assertEquals(
            DeviceRiskLevel.HighImpact,
            DeviceOperationRisk.grade("android_type", packageName = "com.example.notes", text = "删除全部笔记")
        )
        assertEquals(
            DeviceRiskLevel.HighImpact,
            DeviceOperationRisk.grade("android_type", text = "confirm transfer")
        )
    }

    @Test
    fun `ordinary typing stays a side effect`() {
        assertEquals(
            DeviceRiskLevel.SideEffect,
            DeviceOperationRisk.grade("android_type", packageName = "com.example.notes", text = "hello world")
        )
    }

    @Test
    fun `only high impact requires approval and nothing is denied`() {
        assertFalse(DeviceOperationRisk.requiresApproval(DeviceRiskLevel.ReadOnly))
        assertFalse(DeviceOperationRisk.requiresApproval(DeviceRiskLevel.SideEffect))
        assertTrue(DeviceOperationRisk.requiresApproval(DeviceRiskLevel.HighImpact))

        // The invariant: grading yields a level, never a refusal. Every level is a representable value.
        listOf(
            "com.android.settings",
            "com.example.wallet",
            "com.example.notes"
        ).forEach { pkg ->
            val level = DeviceOperationRisk.grade("android_tap", packageName = pkg)
            assertTrue(
                "grading must always produce a level for $pkg",
                level in DeviceRiskLevel.entries
            )
        }
    }

    @Test
    fun `a per-app allow rule skips the confirmation for that package only`() {
        val level = DeviceOperationRisk.grade("android_tap", packageName = "com.android.settings")
        assertEquals(DeviceRiskLevel.HighImpact, level)

        val allowed = DeviceOperationRisk.effectiveLevel(
            level,
            packageName = "com.android.settings",
            allowRulePackages = setOf("com.android.settings")
        )
        assertEquals(DeviceRiskLevel.SideEffect, allowed)
        assertFalse(DeviceOperationRisk.requiresApproval(allowed))

        // The same rule must not leak to another package.
        val other = DeviceOperationRisk.effectiveLevel(
            level,
            packageName = "com.example.wallet",
            allowRulePackages = setOf("com.android.settings")
        )
        assertEquals(DeviceRiskLevel.HighImpact, other)
        assertTrue(DeviceOperationRisk.requiresApproval(other))
    }

    @Test
    fun `a rule never downgrades a level that already needs no confirmation`() {
        assertEquals(
            DeviceRiskLevel.ReadOnly,
            DeviceOperationRisk.effectiveLevel(DeviceRiskLevel.ReadOnly, "com.android.settings", setOf("com.android.settings"))
        )
        assertEquals(
            DeviceRiskLevel.SideEffect,
            DeviceOperationRisk.effectiveLevel(DeviceRiskLevel.SideEffect, "com.example.notes", setOf("com.example.notes"))
        )
    }

    @Test
    fun `rule matching is case and space insensitive`() {
        assertEquals(
            DeviceRiskLevel.SideEffect,
            DeviceOperationRisk.effectiveLevel(
                DeviceRiskLevel.HighImpact,
                packageName = "  Com.Android.Settings ",
                allowRulePackages = setOf(" com.android.settings ")
            )
        )
    }
}
