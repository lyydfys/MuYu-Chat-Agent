package com.muyuchat.feature.dsh.workspace.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Baseline for the console's plugin block.
 *
 * This block had never been rendered, and it was still drawn the old way: a bare heading plus unpadded rows on the page
 * background. The capture exists to prove the conversion to a block heading with a card actually landed.
 *
 * The inventory is read from the test application's filesDir, which in Robolectric contains no plugin catalog, so the
 * block renders its "reading" and empty states. That is the honest content available here; a populated catalog would
 * require seeding a host directory this test does not own.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class DshPluginsGoldenTest {

    @Test
    public fun `插件块在浅色主题下的外观`() {
        consoleGolden(name = "dsh-plugins-light", dark = false) {
            DshPluginsSection(
                pluginAdminPort = null,
                availableIntents = emptySet(),
                onIntent = {}
            )
        }
    }

    @Test
    public fun `插件块在深色主题下的外观`() {
        consoleGolden(name = "dsh-plugins-dark", dark = true) {
            DshPluginsSection(
                pluginAdminPort = null,
                availableIntents = emptySet(),
                onIntent = {}
            )
        }
    }
}
