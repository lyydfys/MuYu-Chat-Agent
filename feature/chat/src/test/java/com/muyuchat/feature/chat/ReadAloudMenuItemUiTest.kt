package com.muyuchat.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.designsystem.McaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 「朗读回答 / 停止朗读」菜单项的行为测试（真实生产 composable + 假 [ChatSpeech]）。
 *
 * ## 为什么必须渲染真组件
 *
 * 需求是「朗读中点开菜单能停止、播完自动变回朗读」；只测一个布尔或一个回调映射，
 * 证明不了 [ReadAloudMenuItem] 真的读了 `speaking` 状态并把它接到 [ChatSpeech.stop]/`speak`。
 * 这里用假实现记录调用，直接点生产菜单行：
 *
 * 1. `speaking == false` → 文案「朗读回答」，点击只调 `speak(正文)`；
 * 2. `speaking == true` → 文案「停止朗读」，点击只调 `stop()`，且 `speak` 不再被调用；
 * 3. 把状态从 true 翻回 false（模拟自然播完宿主投影更新）→ 行自动变回「朗读回答」；
 * 4. 无障碍名与可见文案同源（`contentDescription` 随状态切换）。
 *
 * 只渲染菜单行本身，不开 DropdownMenu/Popup：行为判据与菜单容器无关，Robolectric 下也稳定。
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "zh-rCN-w411dp-h891dp-420dpi")
public class ReadAloudMenuItemUiTest {

    @get:Rule
    public val composeRule: ComposeContentTestRule = createComposeRule()

    /** 记录调用并可控 `speaking` 的假朗读端口。 */
    private class FakeChatSpeech(speaking: Boolean = false) : ChatSpeech {
        val state = mutableStateOf(speaking)
        override val speaking: State<Boolean> = state
        val spokenTexts = mutableListOf<String>()
        var stopCalls = 0
        var speakCalls = 0

        override fun speak(text: String): Boolean {
            speakCalls += 1
            spokenTexts += text
            return true
        }

        override fun stop() {
            stopCalls += 1
        }
    }

    @Test
    public fun `not speaking renders read aloud and click speaks the answer`() {
        val speech = FakeChatSpeech()
        composeRule.setContent { show(speech) }

        composeRule.onNodeWithText(READ_ALOUD_LABEL).assertExists()
        composeRule.onNodeWithContentDescription(READ_ALOUD_LABEL).assertExists()
        composeRule.onNodeWithText(STOP_READ_ALOUD_LABEL).assertDoesNotExist()

        composeRule.onNodeWithText(READ_ALOUD_LABEL).performClick()
        composeRule.waitForIdle()

        assertEquals("点击朗读只调一次 speak", 1, speech.speakCalls)
        assertEquals(listOf(ANSWER_TEXT), speech.spokenTexts)
        assertEquals("未在朗读时点击不得误调 stop", 0, speech.stopCalls)
    }

    @Test
    public fun `speaking renders stop reading and click stops without re-speaking`() {
        val speech = FakeChatSpeech(speaking = true)
        composeRule.setContent { show(speech) }

        composeRule.onNodeWithText(STOP_READ_ALOUD_LABEL).assertExists()
        composeRule.onNodeWithContentDescription(STOP_READ_ALOUD_LABEL).assertExists()
        composeRule.onNodeWithText(READ_ALOUD_LABEL).assertDoesNotExist()

        composeRule.onNodeWithText(STOP_READ_ALOUD_LABEL).performClick()
        composeRule.waitForIdle()

        assertEquals("朗读中点击必须停止", 1, speech.stopCalls)
        assertEquals("停止不能重新入队朗读", 0, speech.speakCalls)
        assertTrue("停止后不得把已朗读文本再送一遍", speech.spokenTexts.isEmpty())
    }

    @Test
    public fun `finishing the answer flips the row back to read aloud`() {
        val speech = FakeChatSpeech(speaking = true)
        composeRule.setContent { show(speech) }

        composeRule.onNodeWithText(STOP_READ_ALOUD_LABEL).assertExists()

        // 生产里这是 ChatSpeechHost 的轮询在自然播完后把 speaking 置回 false 的那一帧。
        composeRule.runOnIdle { speech.state.value = false }

        composeRule.onNodeWithText(READ_ALOUD_LABEL).assertExists()
        composeRule.onNodeWithText(STOP_READ_ALOUD_LABEL).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(READ_ALOUD_LABEL).assertExists()
    }

    @Composable
    private fun show(speech: ChatSpeech) {
        McaTheme {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                ReadAloudMenuItem(
                    speech = speech,
                    text = ANSWER_TEXT,
                    onDismiss = {}
                )
            }
        }
    }

    private companion object {
        const val ANSWER_TEXT = "这是一条正在朗读的回答。"
        const val READ_ALOUD_LABEL = "朗读回答"
        const val STOP_READ_ALOUD_LABEL = "停止朗读"
    }
}
