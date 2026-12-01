package com.muyuchat.feature.settings.golden

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.designsystem.McaAmbientSoftLightField
import com.muyuchat.core.designsystem.McaGlassBackdropHost
import com.muyuchat.feature.settings.SettingsHubScreen
import com.muyuchat.feature.settings.SettingsSearchPage
import com.muyuchat.feature.settings.SettingsUiState
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Visual baselines for the settings hub and its search page, each in the light and the dark scheme.
 *
 * The hub is captured from a **default-constructed [SettingsUiState]**: every field of that state has
 * a default, so no ViewModel, store or running engine is involved, and the captured screen is the
 * same one a fresh install shows. The fourteen callbacks this screen requires without a default are
 * passed as no-ops; they are never invoked by a capture, and passing real ones would pull in wiring
 * this module does not own.
 *
 * Recording and reviewing these images is a deliberate human step: see `GOLDEN.md` in this directory.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class SettingsHubGoldenTest {

    /**
     * The dashboard itself: top bar, hero, the search entry, the "配置中心 / 7 个分区" row and the
     * seven section cards. This is the surface the original P2 ask named as "设置首页".
     */
    @Test
    public fun `设置首页在浅色主题下的外观`() {
        settingsGolden(name = "settings-hub-light", dark = false) {
            SettingsHubScreen(
                state = SettingsUiState(),
                onRefreshLogs = {},
                onRefreshDiagnostics = {},
                onExportDiagnostics = {},
                onClearChatHistory = {},
                onClearImageLibrary = {},
                onClearFileLibrary = {},
                onPersistentPrefixCacheEnabledChanged = { _ -> },
                onClearPersistentPrefixCache = {},
                onSaveWebSearchSettings = { _ -> },
                onPreflightWebSearch = { _ -> },
                onTestWebSearch = { _, _ -> },
                onTestWebSearchTurn = { _, _, _ -> },
                onClearWebSearchDiagnostics = {},
                onBack = {}
            )
        }
    }

    @Test
    public fun `设置首页在深色主题下的外观`() {
        settingsGolden(name = "settings-hub-dark", dark = true) {
            SettingsHubScreen(
                state = SettingsUiState(),
                onRefreshLogs = {},
                onRefreshDiagnostics = {},
                onExportDiagnostics = {},
                onClearChatHistory = {},
                onClearImageLibrary = {},
                onClearFileLibrary = {},
                onPersistentPrefixCacheEnabledChanged = { _ -> },
                onClearPersistentPrefixCache = {},
                onSaveWebSearchSettings = { _ -> },
                onPreflightWebSearch = { _ -> },
                onTestWebSearch = { _, _ -> },
                onTestWebSearchTurn = { _, _, _ -> },
                onClearWebSearchDiagnostics = {},
                onBack = {}
            )
        }
    }

    /**
     * The search page with a query typed in.
     *
     * Why this state and not the appearance sub-page: the hub keeps `searchOpen` and the open
     * `SettingsSection` in internal `rememberSaveable` state, so neither is reachable from outside the
     * composable -- the one externally drivable non-default state on [SettingsHubScreen] is
     * `startInWebSearch`. The search *page* is reachable directly instead, because
     * [SettingsSearchPage] is `internal` to this module and this test lives in the module's own test
     * source set. That gives a real, drivable "search expanded" capture.
     *
     * The appearance surface was deliberately not chosen for these two slots: it is already covered
     * by four design-system baselines (`appearance-section-*` in `:core:designsystem`), so capturing
     * it again would add a near-duplicate rather than new coverage.
     *
     * The query `检索` is one of the placeholder's suggested keywords and matches several rows across
     * two sections, so the captured page exercises the grouped-results layout rather than an empty
     * state.
     */
    @Test
    public fun `设置搜索页在浅色主题下展开的外观`() {
        settingsGolden(name = "settings-search-light", dark = false) {
            SettingsSearchPage(
                query = "检索",
                onQueryChange = {},
                onClose = {},
                onOpenSection = { _ -> }
            )
        }
    }

    @Test
    public fun `设置搜索页在深色主题下展开的外观`() {
        settingsGolden(name = "settings-search-dark", dark = true) {
            SettingsSearchPage(
                query = "检索",
                onQueryChange = {},
                onClose = {},
                onOpenSection = { _ -> }
            )
        }
    }

    @Test
    public fun `设置首页在浅色柔光玻璃主题下的外观`() {
        settingsGolden(name = "settings-hub-soft-glass-light", dark = false, softGlass = true) {
            SettingsHubScreen(
                state = SettingsUiState(),
                onRefreshLogs = {},
                onRefreshDiagnostics = {},
                onExportDiagnostics = {},
                onClearChatHistory = {},
                onClearImageLibrary = {},
                onClearFileLibrary = {},
                onPersistentPrefixCacheEnabledChanged = { _ -> },
                onClearPersistentPrefixCache = {},
                onSaveWebSearchSettings = { _ -> },
                onPreflightWebSearch = { _ -> },
                onTestWebSearch = { _, _ -> },
                onTestWebSearchTurn = { _, _, _ -> },
                onClearWebSearchDiagnostics = {},
                onBack = {}
            )
        }
    }

    @Test
    public fun `设置首页在深色柔光玻璃主题下的外观`() {
        settingsGolden(name = "settings-hub-soft-glass-dark", dark = true, softGlass = true) {
            SettingsHubScreen(
                state = SettingsUiState(),
                onRefreshLogs = {},
                onRefreshDiagnostics = {},
                onExportDiagnostics = {},
                onClearChatHistory = {},
                onClearImageLibrary = {},
                onClearFileLibrary = {},
                onPersistentPrefixCacheEnabledChanged = { _ -> },
                onClearPersistentPrefixCache = {},
                onSaveWebSearchSettings = { _ -> },
                onPreflightWebSearch = { _ -> },
                onTestWebSearch = { _, _ -> },
                onTestWebSearchTurn = { _, _, _ -> },
                onClearWebSearchDiagnostics = {},
                onBack = {}
            )
        }
    }

    @Test
    public fun `设置首页叠放在下层菜单页面之上时在浅色与深色柔光玻璃下均绝不透底串字`() {
        listOf(false to "light", true to "dark").forEach { (dark, suffix) ->
            val standaloneName = "settings-hub-soft-glass-$suffix"
            val stackedName = "settings-hub-stacked-soft-glass-$suffix"
            settingsGolden(name = standaloneName, dark = dark, softGlass = true) {
                DefaultSettingsHub()
            }
            settingsGolden(name = stackedName, dark = dark, softGlass = true) {
                // Reproduces the exact MainActivity overlay stack: an active underlying
                // McaGlassBackdropHost + dense high-contrast AppMenu rows directly underneath
                // SettingsHubScreen inside the same Box slot.
                McaGlassBackdropHost(
                    modifier = Modifier.fillMaxSize(),
                    backdrop = { McaAmbientSoftLightField(Modifier.fillMaxSize()) }
                ) {
                    Box(Modifier.fillMaxSize()) {
                        DenseAppMenuUnderlay()
                        DefaultSettingsHub()
                    }
                }
            }
            val standalone = BitmapFactory.decodeFile(settingsGoldenFile(standaloneName).absolutePath)
            val stacked = BitmapFactory.decodeFile(settingsGoldenFile(stackedName).absolutePath)
            assertTrue(
                "Stacked SettingsHubScreen ($suffix) must 100% occlude underlying AppMenu text with zero pixel bleed",
                standalone != null && stacked != null && standalone.sameAs(stacked)
            )
        }
    }
}

@Composable
private fun DefaultSettingsHub() {
    SettingsHubScreen(
        state = SettingsUiState(),
        onRefreshLogs = {},
        onRefreshDiagnostics = {},
        onExportDiagnostics = {},
        onClearChatHistory = {},
        onClearImageLibrary = {},
        onClearFileLibrary = {},
        onPersistentPrefixCacheEnabledChanged = { _ -> },
        onClearPersistentPrefixCache = {},
        onSaveWebSearchSettings = { _ -> },
        onPreflightWebSearch = { _ -> },
        onTestWebSearch = { _, _ -> },
        onTestWebSearchTurn = { _, _, _ -> },
        onClearWebSearchDiagnostics = {},
        onBack = {}
    )
}

@Composable
private fun DenseAppMenuUnderlay() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 18.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        listOf(
            "MCP 服务器、技能、工具包、记忆空间与工作流",
            "本机状态 · deepseek-v4.1-flash-eco · 0.0 token/s · CPU 后端",
            "图像任务 · 空闲 · 可进入图片页",
            "默认助手 · 记忆关 · 检索关",
            "下次发送时压缩 · 压缩较早对话，减少长上下文占用",
            "自动压缩阈值 · 80% · 达到模型上下文窗口比例后自动压缩",
            "摘要历史 · 当前对话尚无摘要"
        ).forEach { row ->
            Text(
                text = row,
                fontSize = 18.sp,
                fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
