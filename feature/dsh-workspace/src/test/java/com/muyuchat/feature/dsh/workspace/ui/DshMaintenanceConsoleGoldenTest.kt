package com.muyuchat.feature.dsh.workspace.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.dsh.contract.console.DshMaintenanceConsoleAvailability
import com.muyuchat.core.dsh.contract.console.DshMaintenanceConsoleIntent
import com.muyuchat.core.dsh.contract.console.DshMaintenanceConsoleSnapshot
import com.muyuchat.core.dsh.contract.console.DshMaintenanceOperationKind
import com.muyuchat.core.dsh.contract.console.DshMaintenanceUpgradePhase
import com.muyuchat.feature.dsh.workspace.DshConsoleRow
import com.muyuchat.feature.dsh.workspace.DshConsoleSection
import com.muyuchat.feature.dsh.workspace.DshConsoleTone
import com.muyuchat.feature.dsh.workspace.DshMaintenanceBackupUi
import com.muyuchat.feature.dsh.workspace.DshMaintenanceConsoleUiModel
import com.muyuchat.feature.dsh.workspace.DshMaintenanceConsoleUiState
import com.muyuchat.feature.dsh.workspace.DshMaintenanceSessionUi
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Visual baselines for the console's maintenance block.
 *
 * This block was the one part of the console rewritten into the shared card language without a picture to check it
 * against, so these goldens exist to answer a question the previous round could only answer with "it compiles": does
 * the maintenance block now look like the rest of the console?
 *
 * The fixtures are hand-built projections - no ViewModel, port or running runtime is involved.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class DshMaintenanceConsoleGoldenTest {

    @Test
    public fun `维护块在浅色主题下的外观`() {
        consoleGolden(name = "dsh-maintenance-light", dark = false) {
            DshMaintenanceConsoleSection(
                state = readyState(),
                onIntent = {},
                onRetry = {}
            )
        }
    }

    @Test
    public fun `维护块在深色主题下的外观`() {
        consoleGolden(name = "dsh-maintenance-dark", dark = true) {
            DshMaintenanceConsoleSection(
                state = readyState(),
                onIntent = {},
                onRetry = {}
            )
        }
    }

    @Test
    public fun `维护块加载态的外观`() {
        consoleGolden(name = "dsh-maintenance-loading", dark = false) {
            DshMaintenanceConsoleSection(
                state = DshMaintenanceConsoleUiState.Loading,
                onIntent = {},
                onRetry = {}
            )
        }
    }

    @Test
    public fun `维护块失败态的外观`() {
        consoleGolden(name = "dsh-maintenance-failure", dark = false) {
            DshMaintenanceConsoleSection(
                state = DshMaintenanceConsoleUiState.Failure(
                    code = "MAINTENANCE_UNAVAILABLE",
                    retryable = true
                ),
                onIntent = {},
                onRetry = {}
            )
        }
    }

    @Test
    public fun `维护块禁用态的外观`() {
        consoleGolden(name = "dsh-maintenance-disabled", dark = false) {
            DshMaintenanceConsoleSection(
                state = DshMaintenanceConsoleUiState.Disabled(
                    reason = "当前 DSH 宿主没有提供维护通道。"
                ),
                onIntent = {},
                onRetry = {}
            )
        }
    }

    private fun readyState(): DshMaintenanceConsoleUiState.Ready =
        DshMaintenanceConsoleUiState.Ready(
            snapshot = DshMaintenanceConsoleSnapshot(
                revision = 3L,
                capturedAtMillis = 1_700_000_000_000L,
                availability = DshMaintenanceConsoleAvailability.AVAILABLE,
                availableOperations = setOf(
                    DshMaintenanceOperationKind.LIST_BACKUPS,
                    DshMaintenanceOperationKind.CREATE_BACKUP,
                    DshMaintenanceOperationKind.LIST_SESSIONS,
                    DshMaintenanceOperationKind.RUN_SELF_CHECK,
                    DshMaintenanceOperationKind.EXPORT_DIAGNOSTICS
                )
            ),
            model = DshMaintenanceConsoleUiModel(
                revision = 3L,
                availabilityLabel = "可用",
                actionsEnabled = true,
                sections = listOf(
                    DshConsoleSection(
                        title = "维护状态",
                        rows = listOf(
                            DshConsoleRow("维护通道", "可用", DshConsoleTone.POSITIVE),
                            DshConsoleRow("安全模式", "未开启"),
                            DshConsoleRow("升级阶段", "IDLE")
                        )
                    )
                ),
                backups = listOf(
                    DshMaintenanceBackupUi(
                        backupId = "b1",
                        label = "备份 2026-11-17",
                        detail = "管理文件完整"
                    ),
                    DshMaintenanceBackupUi(
                        backupId = "b2",
                        label = "备份 2026-11-10",
                        detail = "管理文件完整"
                    )
                ),
                sessions = listOf(
                    DshMaintenanceSessionUi(
                        sessionId = "s1",
                        label = "会话 Alpha",
                        detail = "正常",
                        trashed = false
                    ),
                    DshMaintenanceSessionUi(
                        sessionId = "s2",
                        label = "会话 Beta",
                        detail = "已移入回收站",
                        trashed = true
                    )
                ),
                backupsNote = null,
                sessionsNote = null,
                safeModeActive = false,
                upgradePhase = DshMaintenanceUpgradePhase.IDLE
            ),
            availableIntents = setOf(
                DshMaintenanceConsoleIntent.ListBackups,
                DshMaintenanceConsoleIntent.ListSessions,
                DshMaintenanceConsoleIntent.RunSelfCheck,
                DshMaintenanceConsoleIntent.ExportDiagnostics,
                // The per-item actions are granted too: a baseline where every button is disabled (the first
                // version of this fixture) cannot show what the block looks like in the state people actually use.
                DshMaintenanceConsoleIntent.RestoreBackup("b1"),
                DshMaintenanceConsoleIntent.RestoreBackup("b2"),
                DshMaintenanceConsoleIntent.TrashSession("s1"),
                DshMaintenanceConsoleIntent.RepairSession("s1"),
                DshMaintenanceConsoleIntent.RestoreTrashedSession("s2"),
                DshMaintenanceConsoleIntent.PurgeTrashedSession("s2")
            ),
            busy = false,
            notice = null
        )
}
