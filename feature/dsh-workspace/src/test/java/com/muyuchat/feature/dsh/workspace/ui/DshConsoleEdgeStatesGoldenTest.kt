package com.muyuchat.feature.dsh.workspace.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.dsh.contract.DshRuntimePhase
import com.muyuchat.core.dsh.contract.console.DshConsoleIntent
import com.muyuchat.core.dsh.contract.console.DshConsoleRuntimeProjection
import com.muyuchat.core.dsh.contract.console.DshConsoleSnapshot
import com.muyuchat.core.dsh.contract.console.DshMaintenanceConsoleAvailability
import com.muyuchat.core.dsh.contract.console.DshMaintenanceConsoleSnapshot
import com.muyuchat.core.dsh.contract.console.DshMaintenanceUpgradePhase
import com.muyuchat.feature.dsh.workspace.DshConsoleRow
import com.muyuchat.feature.dsh.workspace.DshConsoleSection
import com.muyuchat.feature.dsh.workspace.DshConsoleSurfaceUi
import com.muyuchat.feature.dsh.workspace.DshConsoleTone
import com.muyuchat.feature.dsh.workspace.DshConsoleUiModel
import com.muyuchat.feature.dsh.workspace.DshConsoleUiState
import com.muyuchat.feature.dsh.workspace.DshMaintenanceConsoleUiModel
import com.muyuchat.feature.dsh.workspace.DshMaintenanceConsoleUiState
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Edge-state baselines: the console with nothing to show, and the console with copy long enough to wrap.
 *
 * Every baseline so far used tidy, short content. The two states a redesign breaks on are the empty one (does it still look
 * deliberate, or like a page that failed to load?) and the long one (does a value wrap, truncate, or push its label off the
 * card?). Both are captured here in light theme; the palette is already covered elsewhere.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class DshConsoleEdgeStatesGoldenTest {

    @Test
    public fun `控制台无内容时的外观`() {
        consoleGolden(name = "dsh-console-empty", dark = false) {
            DshConsoleScreen(
                state = DshConsoleUiState.Ready(
                    snapshot = runningSnapshot(),
                    model = DshConsoleUiModel(
                        revision = 7L,
                        capturedAtMillis = 1_700_000_000_000L,
                        sections = emptyList(),
                        surfaces = emptyList()
                    ),
                    availableIntents = setOf(DshConsoleIntent.Refresh)
                ),
                onIntent = {},
                onBack = {}
            )
        }
    }

    @Test
    public fun `控制台长文案时的外观`() {
        consoleGolden(name = "dsh-console-long-copy", dark = false) {
            DshConsoleScreen(
                state = DshConsoleUiState.Ready(
                    snapshot = runningSnapshot(),
                    model = DshConsoleUiModel(
                        revision = 7L,
                        capturedAtMillis = 1_700_000_000_000L,
                        sections = listOf(
                            DshConsoleSection(
                                title = "一个名字很长的分区标题，用来确认标题不会把卡片挤变形",
                                rows = listOf(
                                    DshConsoleRow(
                                        label = "本机回环地址与端口",
                                        value = "http://127.0.0.1:41234/a/very/long/path/that/" +
                                            "should/never/be/rendered",
                                        tone = DshConsoleTone.WARNING
                                    ),
                                    DshConsoleRow(
                                        label = "模型绑定状态说明",
                                        value = "已绑定到当前生成，但工具调用需要人工确认",
                                        tone = DshConsoleTone.POSITIVE
                                    )
                                )
                            )
                        ),
                        surfaces = listOf(
                            DshConsoleSurfaceUi(
                                com.muyuchat.core.dsh.contract.console.DshConsoleOfficialSurface.SETTINGS,
                                "一个很长的官方入口名称，用来确认行标题不会被右侧箭头挤掉"
                            )
                        )
                    ),
                    availableIntents = setOf(DshConsoleIntent.Refresh)
                ),
                onIntent = {},
                onBack = {}
            )
        }
    }

    @Test
    public fun `维护块无备份无会话时的外观`() {
        consoleGolden(name = "dsh-maintenance-empty-lists", dark = false) {
            DshMaintenanceConsoleSection(
                state = DshMaintenanceConsoleUiState.Ready(
                    snapshot = DshMaintenanceConsoleSnapshot(
                        revision = 3L,
                        capturedAtMillis = 1_700_000_000_000L,
                        availability = DshMaintenanceConsoleAvailability.AVAILABLE,
                        availableOperations = emptySet()
                    ),
                    model = DshMaintenanceConsoleUiModel(
                        revision = 3L,
                        availabilityLabel = "可用",
                        actionsEnabled = false,
                        sections = emptyList(),
                        backups = emptyList(),
                        sessions = emptyList(),
                        backupsNote = "还没有任何备份。",
                        sessionsNote = "还没有任何会话。",
                        safeModeActive = false,
                        upgradePhase = DshMaintenanceUpgradePhase.IDLE
                    ),
                    availableIntents = emptySet(),
                    busy = false,
                    notice = null
                ),
                onIntent = {},
                onRetry = {}
            )
        }
    }

    private fun runningSnapshot(): DshConsoleSnapshot = DshConsoleSnapshot(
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
}
