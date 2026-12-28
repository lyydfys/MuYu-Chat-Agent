package com.muyuchat.mca.agent.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentFastGuiPolicyTest {

    @Test
    fun freezeFollowsPrecedenceExplicitOverTemplateOverGlobalDefault() {
        val settingsVirtual = AgentLiveSettings(fastGuiModeEnabled = true, preferVirtualScreen = true)
        val settingsMain = AgentLiveSettings(fastGuiModeEnabled = false, preferVirtualScreen = false)

        val fromGlobal = AgentTaskExecutionPolicy.freeze(settingsVirtual, frozenAtMillis = 100L)
        assertEquals(AgentExecutionSurfacePreference.VIRTUAL_SCREEN, fromGlobal.surfacePreference)
        assertEquals(AgentSurfaceSource.GLOBAL_DEFAULT, fromGlobal.surfaceSource)
        assertTrue(fromGlobal.fastGuiEnabled)
        assertEquals(100L, fromGlobal.frozenAtMillis)

        val fromTemplate = AgentTaskExecutionPolicy.freeze(
            globalSettings = settingsMain,
            templateSuggestion = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
            frozenAtMillis = 200L
        )
        assertEquals(AgentExecutionSurfacePreference.VIRTUAL_SCREEN, fromTemplate.surfacePreference)
        assertEquals(AgentSurfaceSource.TEMPLATE_SUGGESTION, fromTemplate.surfaceSource)
        assertFalse(fromTemplate.fastGuiEnabled)

        val fromExplicit = AgentTaskExecutionPolicy.freeze(
            globalSettings = settingsVirtual,
            explicitUserChoice = AgentExecutionSurfacePreference.MAIN_SCREEN,
            templateSuggestion = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
            frozenAtMillis = 300L
        )
        assertEquals(AgentExecutionSurfacePreference.MAIN_SCREEN, fromExplicit.surfacePreference)
        assertEquals(AgentSurfaceSource.EXPLICIT_USER_CHOICE, fromExplicit.surfaceSource)
        assertFalse(fromExplicit.preferVirtualScreen)
    }

    @Test
    fun frozenPolicyIgnoresGlobalDefaultChangesAndDrivesOverloads() {
        val richTree = buildString {
            appendLine("[0,0 1080x120] 设置页面标题文字长度足够丰富用于测试极速模式判定")
            appendLine("[0,120 1080x120] WLAN 网络与互联网开关选项已就绪")
        }
        val fastEnabledPolicy = AgentTaskExecutionPolicy(
            fastGuiEnabled = true,
            surfacePreference = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
            surfaceSource = AgentSurfaceSource.EXPLICIT_USER_CHOICE,
            frozenAtMillis = 1L
        )
        val fastDisabledPolicy = AgentTaskExecutionPolicy(
            fastGuiEnabled = false,
            surfacePreference = AgentExecutionSurfacePreference.MAIN_SCREEN,
            surfaceSource = AgentSurfaceSource.LEGACY_SNAPSHOT,
            frozenAtMillis = 2L
        )

        assertTrue(AgentFastGuiPolicy.shouldSkipFallbackScreenshot(richTree, fastEnabledPolicy))
        assertFalse(AgentFastGuiPolicy.shouldSkipFallbackScreenshot(richTree, fastDisabledPolicy))
        assertTrue(AgentFastGuiPolicy.fastGuiPromptDirective(fastEnabledPolicy).isNotEmpty())
        assertEquals("", AgentFastGuiPolicy.fastGuiPromptDirective(fastDisabledPolicy))
        assertTrue(AgentFastGuiPolicy.executionSurfaceDirective(fastEnabledPolicy).contains("device.virtual_screen"))
        assertTrue(AgentFastGuiPolicy.executionSurfaceDirective(fastDisabledPolicy).contains("device.screen"))
    }

    @Test
    fun overlayPermissionIsDistinguishedFromExecutionCapabilityAndNeverSilentlyDowngrades() {
        val virtualPolicy = AgentTaskExecutionPolicy(
            fastGuiEnabled = true,
            surfacePreference = AgentExecutionSurfacePreference.VIRTUAL_SCREEN,
            surfaceSource = AgentSurfaceSource.EXPLICIT_USER_CHOICE,
            frozenAtMillis = 10L
        )
        val mainPolicy = virtualPolicy.copy(surfacePreference = AgentExecutionSurfacePreference.MAIN_SCREEN)

        // Missing overlay permission MUST NOT block screen execution.
        val noOverlayVirtualReady = AgentScreenCapabilityState(
            overlayPermissionGranted = false,
            mainScreenExecutionReady = true,
            virtualScreenExecutionReady = true
        )
        val readyVirtual = AgentFastGuiPolicy.evaluateSurface(virtualPolicy, noOverlayVirtualReady)
        assertTrue(readyVirtual is AgentSurfaceCheckResult.Ready)
        readyVirtual as AgentSurfaceCheckResult.Ready
        assertEquals(AgentExecutionSurfacePreference.VIRTUAL_SCREEN, readyVirtual.surface)
        assertFalse(readyVirtual.overlayAvailable)

        val readyMain = AgentFastGuiPolicy.evaluateSurface(mainPolicy, noOverlayVirtualReady)
        assertTrue(readyMain is AgentSurfaceCheckResult.Ready)
        assertEquals(AgentExecutionSurfacePreference.MAIN_SCREEN, (readyMain as AgentSurfaceCheckResult.Ready).surface)

        // Unavailable virtual screen MUST NOT silently downgrade to main screen.
        val virtualDownMainUp = AgentScreenCapabilityState(
            overlayPermissionGranted = true,
            mainScreenExecutionReady = true,
            virtualScreenExecutionReady = false,
            unavailableReason = "builtin channel stopped"
        )
        val unavailable = AgentFastGuiPolicy.evaluateSurface(virtualPolicy, virtualDownMainUp)
        assertTrue(unavailable is AgentSurfaceCheckResult.Unavailable)
        unavailable as AgentSurfaceCheckResult.Unavailable
        assertEquals(AgentExecutionSurfacePreference.VIRTUAL_SCREEN, unavailable.requestedSurface)
        assertTrue(unavailable.canOfferMainScreenSwitch)
        assertEquals("builtin channel stopped", unavailable.reason)

        // Unavailable main screen reports cannot offer main switch.
        val mainDown = AgentScreenCapabilityState(
            overlayPermissionGranted = false,
            mainScreenExecutionReady = false,
            virtualScreenExecutionReady = false
        )
        val mainUnavailable = AgentFastGuiPolicy.evaluateSurface(mainPolicy, mainDown)
        assertTrue(mainUnavailable is AgentSurfaceCheckResult.Unavailable)
        assertFalse((mainUnavailable as AgentSurfaceCheckResult.Unavailable).canOfferMainScreenSwitch)
    }

    @Test
    fun legacySnapshotTagsSourceCorrectly() {
        val snap = AgentTaskExecutionPolicy.legacySnapshot(
            AgentLiveSettings(fastGuiModeEnabled = false, preferVirtualScreen = false),
            frozenAtMillis = 999L
        )
        assertEquals(AgentSurfaceSource.LEGACY_SNAPSHOT, snap.surfaceSource)
        assertEquals(AgentExecutionSurfacePreference.MAIN_SCREEN, snap.surfacePreference)
        assertFalse(snap.fastGuiEnabled)
    }
}
