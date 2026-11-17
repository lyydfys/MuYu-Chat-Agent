package com.muyuchat.feature.dsh.workspace.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.feature.dsh.workspace.container.DshContainerInstallUi
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Baseline for the console's container block.
 *
 * Captured with no host state yet (both probe and probe-run absent, nothing installing), which is the state the type's own
 * defaults produce before the first refresh. Enough to show whether the block sits on the console's card line and how its
 * heading, rows and actions are laid out; it does not exercise a SUPPORTED report or a running install.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class DshContainerGoldenTest {

    @Test
    public fun `容器块在浅色主题下的外观`() {
        consoleGolden(name = "dsh-container-light", dark = false) {
            DshContainerSectionContent(
                state = null,
                probeRun = null,
                busy = false,
                install = DshContainerInstallUi(),
                onRefresh = {},
                onRunProbe = {},
                onInstall = {}
            )
        }
    }

    @Test
    public fun `容器块在深色主题下的外观`() {
        consoleGolden(name = "dsh-container-dark", dark = true) {
            DshContainerSectionContent(
                state = null,
                probeRun = null,
                busy = false,
                install = DshContainerInstallUi(),
                onRefresh = {},
                onRunProbe = {},
                onInstall = {}
            )
        }
    }
}
