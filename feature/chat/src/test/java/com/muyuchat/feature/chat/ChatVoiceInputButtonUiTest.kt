package com.muyuchat.feature.chat

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.designsystem.McaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 真实语音控件 [ChatVoiceInputButton] 的端到端离线渲染测试。
 *
 * ## 为什么还要一个「真控件」测试
 *
 * `ChatVoiceLiveCaptionUiTest` 证明纯渲染函数画得对，但它不证明**生产控件把状态传对了**：
 * 只要 `ChatVoiceInputButton` 里少传一个参数（比如把 `voiceState.partialText` 传成常空串），
 * 纯渲染测试仍然全绿。这里按住真正的控件、用假 [ChatVoiceInputPort] 模拟识别器在会话开始后
 * 回调 `onPartial` / `onHint`，然后断言语义树 —— 走的是和线上完全相同的手势、状态机、
 * `streamingHintText`、`voiceNoticeLabel` 与字幕卡片。
 *
 * ## 端口时序与实际实现一致
 *
 * 生产端口（`McaVoiceInputPort`）把 hint/partial 投递到主 looper，因为 `start()` 返回前 UI 还没
 * 把会话置为 LISTENING（此时 partial 会被状态机的 id/phase 检查丢弃）。这里同样在 `start()`
 * 返回、`down` 之后才从测试线程回调，而不是在 `start()` 里同步回调。
 *
 * 真机上的触摸时序、实际识别器的 partial 节奏仍属真机项：验证设备 98a37aa7 不在 adb，记 NOT_RUN。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "zh-rCN-w411dp-h891dp-420dpi")
public class ChatVoiceInputButtonUiTest {

    @get:Rule
    public val composeRule: ComposeContentTestRule = createComposeRule()

    @Before
    public fun freezeSystemAnimations() {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Settings.Global.putFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f)
        Settings.Global.putFloat(resolver, Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
    }

    @Test
    public fun `按住麦克风后 partial 回调让输入区显示识别文本`() {
        val port = FakeVoicePort()

        composeRule.setContent { voiceButton(port) }

        composeRule.onNodeWithContentDescription(HOLD_TO_TALK).performTouchInput { down(center) }
        composeRule.waitForIdle()

        assertEquals("按下必须启动一次会话", 1, port.starts)
        // 会话开始、还没有 partial：显示「正在听…」，不是空白。
        composeRule.onNodeWithText(LISTENING_LABEL).assertExists()
        assertEquals(0, blankTextNodeCount())

        // 识别器在会话开始后送来 partial（生产端口同样投递到主线程）。
        composeRule.runOnIdle { port.listener?.onPartial(PARTIAL) }

        composeRule.onNodeWithText(PARTIAL).assertExists()
        composeRule.onNodeWithText(LISTENING_LABEL).assertDoesNotExist()
        assertEquals("partial 不能是空标签", 0, blankTextNodeCount())
        println("[voice-button:partial] " + composeRule.onNodeWithText(PARTIAL).printToString())
        returnToIdle(port)
    }

    @Test
    public fun `onHint 的未安装流式模型提示出现在输入区并被 partial 替换`() {
        val port = FakeVoicePort()
        val hint = "未安装流式模型，本次使用整段识别"

        composeRule.setContent { voiceButton(port) }

        composeRule.onNodeWithContentDescription(HOLD_TO_TALK).performTouchInput { down(center) }
        composeRule.waitForIdle()
        assertEquals(1, port.starts)

        // 宿主提示先到：它占用唯一文案槽位。
        composeRule.runOnIdle { port.listener?.onHint(hint) }
        composeRule.onNodeWithText(hint).assertExists()
        composeRule.onNodeWithText(LISTENING_LABEL).assertDoesNotExist()

        // partial 到达：提示被替换，不能两者同屏。
        composeRule.runOnIdle { port.listener?.onPartial(PARTIAL) }
        composeRule.onNodeWithText(PARTIAL).assertExists()
        composeRule.onNodeWithText(hint).assertDoesNotExist()
        assertEquals(0, blankTextNodeCount())
        returnToIdle(port)
    }

    @Test
    public fun `onHint 传空串时不渲染任何提示元素`() {
        val port = FakeVoicePort()

        composeRule.setContent { voiceButton(port) }

        composeRule.onNodeWithContentDescription(HOLD_TO_TALK).performTouchInput { down(center) }
        composeRule.waitForIdle()
        assertEquals(1, port.starts)

        composeRule.runOnIdle { port.listener?.onHint("") }

        // 空串等于「没有这句」：「正在听…」仍是唯一文案，且没有空白 Text。
        composeRule.onNodeWithText(LISTENING_LABEL).assertExists()
        assertEquals(0, blankTextNodeCount())
        returnToIdle(port)
    }

    /** 与 `ChatComposerScreens` 的调用点同形：真实控件 + 一个可用的假端口。 */
    @Composable
    private fun voiceButton(port: ChatVoiceInputPort) {
        McaTheme(darkTheme = false) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center
            ) {
                ChatVoiceInputButton(
                    state = ChatVoiceInputUiState(port = port),
                    onTranscript = {},
                    enabled = true
                )
            }
        }
    }

    /** 松开手指收尾：释放本次会话，避免测试结束时留下一个仍按下的指针。 */
    private fun returnToIdle(port: FakeVoicePort) {
        // 会话处于 LISTENING 时，麦克风的 contentDescription 已从「按住说话」切到「正在听…」，
        // 所以这里按当前语义找同一个按钮，而不是复用按下时的描述。
        composeRule.onNodeWithContentDescription(LISTENING_LABEL).performTouchInput { up() }
        composeRule.waitForIdle()
        assertTrue("松开必须要求识别器收尾一次", port.stops == 1)
    }

    private fun blankTextNodeCount(): Int = composeRule.onAllNodes(
        SemanticsMatcher("has a blank text") { node ->
            node.config.getOrNull(SemanticsProperties.Text)
                ?.any { text -> text.text.isBlank() } == true
        }
    ).fetchSemanticsNodes().size

    /**
     * 假端口：与生产端口同样在会话开始**之后**回调（不是 `start()` 内同步回调）。
     *
     * 只做投递记录，不碰识别器、权限或 AudioRecord。
     */
    private class FakeVoicePort : ChatVoiceInputPort {
        var listener: ChatVoiceInputListener? = null
            private set
        var starts: Int = 0
            private set
        var stops: Int = 0
            private set

        override fun start(
            inputId: String,
            listener: ChatVoiceInputListener
        ): ChatVoiceInputStart {
            starts += 1
            this.listener = listener
            return ChatVoiceInputStart.STARTED
        }

        override fun stop(inputId: String) {
            assertNotNull("stop 只能在 session 开始后调用", listener)
            stops += 1
        }

        override fun cancel(inputId: String) = Unit
    }

    private companion object {
        /** 与 `res/values/strings_chat_voice_input.xml` 的默认文案一致。 */
        const val HOLD_TO_TALK: String = "按住说话"
        const val LISTENING_LABEL: String = "正在听…"
        const val PARTIAL: String = "今天天气不错"
    }
}
