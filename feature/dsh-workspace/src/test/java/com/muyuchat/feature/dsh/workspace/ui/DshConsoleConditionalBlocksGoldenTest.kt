package com.muyuchat.feature.dsh.workspace.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.dsh.contract.console.DshEmergencyRecoveryPort
import com.muyuchat.core.dsh.contract.console.DshRecoveryAdvice
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Baselines for the console's last two conditional blocks.
 *
 * Both are only composed when the host injects their owner, so they are the two a person sees least often - which is exactly
 * why they drifted unnoticed. The emergency block is given a port whose advice is a plain "nothing systematic to do", because
 * that branch needs no confirmation dialog and renders synchronously once the effect settles; the actionable branch draws a
 * confirmation flow this capture does not exercise.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class DshConsoleConditionalBlocksGoldenTest {

    @Test
    public fun `终端入口在浅色主题下的外观`() {
        consoleGolden(name = "dsh-terminal-entry-light", dark = false) { DshTerminalEntry(onOpen = {}) }
    }

    @Test
    public fun `终端入口在深色主题下的外观`() {
        consoleGolden(name = "dsh-terminal-entry-dark", dark = true) { DshTerminalEntry(onOpen = {}) }
    }

    @Test
    public fun `应急恢复块在浅色主题下的外观`() {
        consoleGolden(name = "dsh-emergency-recovery-light", dark = false) {
            DshEmergencyRecoveryBlock(port = StubRecoveryPort)
        }
    }

    @Test
    public fun `应急恢复块在深色主题下的外观`() {
        consoleGolden(name = "dsh-emergency-recovery-dark", dark = true) {
            DshEmergencyRecoveryBlock(port = StubRecoveryPort)
        }
    }
}

/** Reports "nothing systematic left to do", the branch that needs no confirmation. */
private object StubRecoveryPort : DshEmergencyRecoveryPort {
    override fun advice(): DshRecoveryAdvice =
        DshRecoveryAdvice.Unavailable(reason = "没有发现可以自动恢复的问题。")

    // Never reached by a capture (no button is pressed under a golden), but the port requires it.
    override suspend fun run(confirmed: Boolean): String = "未执行"
}
