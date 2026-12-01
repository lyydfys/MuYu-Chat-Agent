package com.muyuchat.feature.settings.golden

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.feature.settings.LogsApiScreen
import com.muyuchat.feature.settings.PrivacyDataScreen
import com.muyuchat.feature.settings.RuntimeScreen
import com.muyuchat.feature.settings.SettingsDeviceScreen
import com.muyuchat.feature.settings.SettingsUiState
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Baselines for the settings *sub-pages*, not only the dashboard.
 *
 * The hub and the search page already had goldens, so a layout regression inside a section page -
 * where almost all of the 90-odd settings actually live - could pass review unnoticed. Each page is
 * rendered directly rather than driven through the dashboard: these composables are stateless and
 * every parameter is defaulted, so a page can be captured without an Activity, a store or a
 * navigation state. That also keeps a baseline honest about *that page* instead of about whatever
 * the hub happened to be showing.
 *
 * Pages chosen are the ones a user reaches by tapping a dashboard card; the appearance panel is
 * covered by the design-system goldens of its parts ([McaAppearanceSection]) plus the hub card, and
 * the about page is text-only and changes with every release note, so pinning it would produce churn
 * without catching layout regressions.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class SettingsPageGoldenTest {

    private val emptyState = SettingsUiState()

    @Test
    public fun `模型与运行页在浅色主题下的外观`() {
        settingsGolden(name = "settings-page-runtime-light", dark = false) {
            RuntimeScreen(state = emptyState)
        }
    }

    @Test
    public fun `模型与运行页在深色主题下的外观`() {
        settingsGolden(name = "settings-page-runtime-dark", dark = true) {
            RuntimeScreen(state = emptyState)
        }
    }

    @Test
    public fun `日志与排错页在浅色主题下的外观`() {
        settingsGolden(name = "settings-page-logs-light", dark = false) {
            LogsApiScreen(
                state = emptyState,
                onRefreshLogs = {},
                onRefreshDiagnostics = {},
                onExportDiagnostics = {}
            )
        }
    }

    @Test
    public fun `日志与排错页在深色主题下的外观`() {
        settingsGolden(name = "settings-page-logs-dark", dark = true) {
            LogsApiScreen(
                state = emptyState,
                onRefreshLogs = {},
                onRefreshDiagnostics = {},
                onExportDiagnostics = {}
            )
        }
    }

    @Test
    public fun `隐私与数据页在浅色主题下的外观`() {
        settingsGolden(name = "settings-page-privacy-light", dark = false) {
            PrivacyPage()
        }
    }

    @Test
    public fun `隐私与数据页在深色主题下的外观`() {
        settingsGolden(name = "settings-page-privacy-dark", dark = true) {
            PrivacyPage()
        }
    }

    @androidx.compose.runtime.Composable
    private fun PrivacyPage() {
        PrivacyDataScreen(
            state = emptyState,
            onClearChatHistory = {},
            onClearImageLibrary = {},
            onClearFileLibrary = {},
            onPersistentPrefixCacheEnabledChanged = {},
            onClearPersistentPrefixCache = {}
        )
    }

    @Test
    public fun `设备与外设页在浅色主题下的外观`() {
        settingsGolden(name = "settings-page-device-light", dark = false) {
            SettingsDeviceScreen()
        }
    }

    @Test
    public fun `设备与外设页在深色主题下的外观`() {
        settingsGolden(name = "settings-page-device-dark", dark = true) {
            SettingsDeviceScreen()
        }
    }

    @Test
    public fun `模型与运行页在浅色柔光玻璃主题下的外观`() {
        settingsGolden(name = "settings-page-runtime-soft-glass-light", dark = false, softGlass = true) {
            RuntimeScreen(state = emptyState)
        }
    }

    @Test
    public fun `模型与运行页在深色柔光玻璃主题下的外观`() {
        settingsGolden(name = "settings-page-runtime-soft-glass-dark", dark = true, softGlass = true) {
            RuntimeScreen(state = emptyState)
        }
    }

    @Test
    public fun `日志与排错页在浅色柔光玻璃主题下的外观`() {
        settingsGolden(name = "settings-page-logs-soft-glass-light", dark = false, softGlass = true) {
            LogsApiScreen(
                state = emptyState,
                onRefreshLogs = {},
                onRefreshDiagnostics = {},
                onExportDiagnostics = {},
                showStandaloneTitle = false
            )
        }
    }

    @Test
    public fun `隐私与数据页在浅色柔光玻璃主题下的外观`() {
        settingsGolden(name = "settings-page-privacy-soft-glass-light", dark = false, softGlass = true) {
            PrivacyDataScreen(
                state = emptyState,
                onClearChatHistory = {},
                onClearImageLibrary = {},
                onClearFileLibrary = {},
                onPersistentPrefixCacheEnabledChanged = {},
                onClearPersistentPrefixCache = {},
                showStandaloneTitle = false
            )
        }
    }

    @Test
    public fun `设备与外设页在浅色柔光玻璃主题下的外观`() {
        settingsGolden(name = "settings-page-device-soft-glass-light", dark = false, softGlass = true) {
            SettingsDeviceScreen(showStandaloneTitle = false)
        }
    }
}
