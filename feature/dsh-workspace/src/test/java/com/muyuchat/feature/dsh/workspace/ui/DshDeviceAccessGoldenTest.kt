package com.muyuchat.feature.dsh.workspace.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Baseline for the console's device-access block.
 *
 * Constructed from the state's own defaults: both channels are unprobed and unavailable, which is exactly what a fresh
 * host reports before anything has been clicked. That is the honest content this test can produce without inventing
 * probe results, and it is enough to show whether the block now sits on the console's card line.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class DshDeviceAccessGoldenTest {

    @Test
    public fun `设备权限块在浅色主题下的外观`() {
        consoleGolden(name = "dsh-device-access-light", dark = false) {
            DshDeviceAccessSectionContent(
                state = DshDeviceAccessUiState(),
                onProbeRoot = {},
                onProbeAdb = {},
                onConnectAdb = {},
                onDisconnectAdb = {},
                onSetAutoReconnect = { _ -> },
                onProvisionAdb = {},
                onAdbEndpointChange = { _ -> }
            )
        }
    }

    @Test
    public fun `设备权限块在深色主题下的外观`() {
        consoleGolden(name = "dsh-device-access-dark", dark = true) {
            DshDeviceAccessSectionContent(
                state = DshDeviceAccessUiState(),
                onProbeRoot = {},
                onProbeAdb = {},
                onConnectAdb = {},
                onDisconnectAdb = {},
                onSetAutoReconnect = { _ -> },
                onProvisionAdb = {},
                onAdbEndpointChange = { _ -> }
            )
        }
    }
}
