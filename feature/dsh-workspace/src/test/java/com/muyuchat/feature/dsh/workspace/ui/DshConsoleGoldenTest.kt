package com.muyuchat.feature.dsh.workspace.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.dsh.contract.DshRuntimePhase
import com.muyuchat.core.dsh.contract.console.DshConsoleIntent
import com.muyuchat.core.dsh.contract.console.DshConsoleOfficialSurface
import com.muyuchat.core.dsh.contract.console.DshConsoleRuntimeProjection
import com.muyuchat.core.dsh.contract.console.DshConsoleSnapshot
import com.muyuchat.feature.dsh.workspace.DshConsoleRow
import com.muyuchat.feature.dsh.workspace.DshConsoleSection
import com.muyuchat.feature.dsh.workspace.DshConsoleSurfaceUi
import com.muyuchat.feature.dsh.workspace.DshConsoleTone
import com.muyuchat.feature.dsh.workspace.DshConsoleUiModel
import com.muyuchat.feature.dsh.workspace.DshConsoleUiState
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Visual baselines for MCA's own DSH console (the Compose surface, not the official web UI).
 *
 * The fixtures are hand-built projections - no ViewModel, port or running runtime is involved - so
 * the capture shows exactly what the screen does with a representative state. The row copy mirrors
 * the sections the projector publishes (runtime, capabilities, account) so the baseline looks like
 * the screen a person actually sees.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class DshConsoleGoldenTest {

    @Test
    public fun `控制台在浅色主题下的外观`() {
        consoleGolden(name = "dsh-console-light", dark = false) {
            DshConsoleScreen(
                state = readyState(),
                onIntent = {},
                onBack = {}
            )
        }
    }

    @Test
    public fun `控制台在深色主题下的外观`() {
        consoleGolden(name = "dsh-console-dark", dark = true) {
            DshConsoleScreen(
                state = readyState(),
                onIntent = {},
                onBack = {}
            )
        }
    }

    @Test
    public fun `控制台加载态的外观`() {
        consoleGolden(name = "dsh-console-loading", dark = false) {
            DshConsoleScreen(
                state = DshConsoleUiState.Loading,
                onIntent = {},
                onBack = {}
            )
        }
    }

    @Test
    public fun `控制台失败态的外观`() {
        consoleGolden(name = "dsh-console-failure", dark = false) {
            DshConsoleScreen(
                state = DshConsoleUiState.Failure(code = "RUNTIME_UNAVAILABLE", retryable = true),
                onIntent = {},
                onBack = {}
            )
        }
    }

    /**
     * The console as a person actually meets it: its own sections, then the maintenance block inside the same scroll
     * column. Captured with a short projection so the maintenance block is inside the frame - the point is the
     * composition (two insets, one card language, one rhythm), not the number of rows.
     */
    @Test
    public fun `控制台连同维护块的外观`() {
        consoleGolden(name = "dsh-console-with-maintenance", dark = false) {
            DshConsoleScreen(
                state = DshConsoleUiState.Ready(
                    snapshot = snapshot(),
                    model = DshConsoleUiModel(
                        revision = 7L,
                        capturedAtMillis = 1_700_000_000_000L,
                        sections = listOf(
                            DshConsoleSection(
                                title = "运行时",
                                rows = listOf(
                                    DshConsoleRow("阶段", "READY", DshConsoleTone.POSITIVE),
                                    DshConsoleRow("首帧", "已渲染", DshConsoleTone.POSITIVE)
                                )
                            )
                        ),
                        surfaces = emptyList()
                    ),
                    availableIntents = setOf(
                        DshConsoleIntent.Refresh,
                        DshConsoleIntent.StopRuntime
                    )
                ),
                onIntent = {},
                onBack = {},
                maintenanceContent = {
                    DshMaintenanceConsoleSection(
                        state = maintenanceReadyState(),
                        onIntent = {},
                        onRetry = {}
                    )
                }
            )
        }
    }

    /**
     * The bottom half of the console: the official-entry rows and the host-action card. Captured with a short
     * projection so both blocks fall inside the frame - neither had ever been rendered before this baseline.
     */
    @Test
    public fun `控制台官方入口与宿主操作的外观`() {
        consoleGolden(name = "dsh-console-entries", dark = false) {
            DshConsoleScreen(
                state = DshConsoleUiState.Ready(
                    snapshot = snapshot(),
                    model = DshConsoleUiModel(
                        revision = 7L,
                        capturedAtMillis = 1_700_000_000_000L,
                        sections = listOf(
                            DshConsoleSection(
                                title = "运行时",
                                rows = listOf(
                                    DshConsoleRow("阶段", "READY", DshConsoleTone.POSITIVE)
                                )
                            )
                        ),
                        surfaces = listOf(
                            DshConsoleSurfaceUi(
                                DshConsoleOfficialSurface.SETTINGS,
                                "打开官方设置页"
                            ),
                            DshConsoleSurfaceUi(
                                DshConsoleOfficialSurface.PLUGINS,
                                "打开官方插件页"
                            ),
                            DshConsoleSurfaceUi(
                                DshConsoleOfficialSurface.MAINTENANCE,
                                "打开官方维护页",
                                available = false
                            )
                        )
                    ),
                    availableIntents = setOf(
                        DshConsoleIntent.Refresh,
                        DshConsoleIntent.RestartRuntime,
                        DshConsoleIntent.StopRuntime,
                        DshConsoleIntent.ExportDiagnostics,
                        DshConsoleIntent.OpenOfficialSurface(DshConsoleOfficialSurface.SETTINGS),
                        DshConsoleIntent.OpenOfficialSurface(DshConsoleOfficialSurface.PLUGINS)
                    )
                ),
                onIntent = {},
                onBack = {}
            )
        }
    }

    private fun readyState(): DshConsoleUiState.Ready = DshConsoleUiState.Ready(
        snapshot = snapshot(),
        model = model(),
        availableIntents = setOf(
            DshConsoleIntent.Refresh,
            DshConsoleIntent.RestartRuntime,
            DshConsoleIntent.StopRuntime,
            DshConsoleIntent.OpenOfficialSurface(DshConsoleOfficialSurface.SETTINGS),
            DshConsoleIntent.OpenOfficialSurface(DshConsoleOfficialSurface.PLUGINS)
        ),
        refreshing = false,
        busy = false
    )

    private fun snapshot(): DshConsoleSnapshot = DshConsoleSnapshot(
        revision = 7L,
        capturedAtMillis = 1_700_000_000_000L,
        runtime = DshConsoleRuntimeProjection(
            phase = DshRuntimePhase.READY,
            generation = 7L,
            origin = "http://127.0.0.1:41234",
            stopRequested = false,
            firstFrameRendered = true,
            failureCode = null,
            modelBound = true
        )
    )

    private fun model(): DshConsoleUiModel = DshConsoleUiModel(
        revision = 7L,
        capturedAtMillis = 1_700_000_000_000L,
        sections = listOf(
            DshConsoleSection(
                title = "运行时",
                rows = listOf(
                    DshConsoleRow("阶段", "READY", DshConsoleTone.POSITIVE),
                    DshConsoleRow("代数", "7"),
                    DshConsoleRow("本机回环", "127.0.0.1:41234"),
                    DshConsoleRow("首帧", "已渲染", DshConsoleTone.POSITIVE),
                    DshConsoleRow("模型绑定", "已绑定", DshConsoleTone.POSITIVE)
                )
            ),
            DshConsoleSection(
                title = "设备能力",
                rows = listOf(
                    DshConsoleRow("无障碍", "可用", DshConsoleTone.POSITIVE),
                    DshConsoleRow("悬浮窗", "可绘制", DshConsoleTone.POSITIVE),
                    DshConsoleRow("通知", "已授权", DshConsoleTone.POSITIVE),
                    DshConsoleRow("截屏授权", "未授权", DshConsoleTone.WARNING)
                )
            ),
            DshConsoleSection(
                title = "账号",
                rows = listOf(
                    DshConsoleRow("状态", "已登录", DshConsoleTone.POSITIVE),
                    DshConsoleRow("来源", "官方账号页")
                )
            )
        ),
        surfaces = listOf(
            DshConsoleSurfaceUi(DshConsoleOfficialSurface.SETTINGS, "打开官方设置页"),
            DshConsoleSurfaceUi(DshConsoleOfficialSurface.PLUGINS, "打开官方插件页"),
            DshConsoleSurfaceUi(
                DshConsoleOfficialSurface.MAINTENANCE,
                "打开官方维护页",
                available = false
            )
        )
    )
}
