package com.muyuchat.feature.dsh.workspace.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Baselines for the three console blocks that share the new DshConsoleBlock frame.
 *
 * Each is captured in its default state - no kernel switch made, no share attempted, no picture-in-picture entered - which is
 * the content Robolectric can produce without a running host. The point of these captures is the frame: that a block's heading
 * and its card land on the same inset, which is what the hand-written variants kept getting wrong.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class DshConsoleBlockFramesGoldenTest {

    @Test
    public fun `Web 内核块在浅色主题下的外观`() {
        consoleGolden(name = "dsh-web-kernel-light", dark = false) { DshWebKernelSection() }
    }

    @Test
    public fun `Web 内核块在深色主题下的外观`() {
        consoleGolden(name = "dsh-web-kernel-dark", dark = true) { DshWebKernelSection() }
    }

    @Test
    public fun `画中画块在浅色主题下的外观`() {
        consoleGolden(name = "dsh-pip-light", dark = false) { DshPictureInPictureSection() }
    }

    @Test
    public fun `画中画块在深色主题下的外观`() {
        consoleGolden(name = "dsh-pip-dark", dark = true) { DshPictureInPictureSection() }
    }

    @Test
    public fun `分享块在浅色主题下的外观`() {
        consoleGolden(name = "dsh-share-light", dark = false) { DshShareSection() }
    }

    @Test
    public fun `分享块在深色主题下的外观`() {
        consoleGolden(name = "dsh-share-dark", dark = true) { DshShareSection() }
    }
}
