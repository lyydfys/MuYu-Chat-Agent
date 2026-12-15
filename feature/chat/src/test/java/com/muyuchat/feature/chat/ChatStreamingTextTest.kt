package com.muyuchat.feature.chat

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class ChatStreamingTextTest {
    private val motion = object : MotionDurationScale {
        override var scaleFactor by mutableFloatStateOf(0f)
    }

    @get:Rule
    val compose = createComposeRule(effectContext = motion)

    private var reply by mutableStateOf("")
    private var generating by mutableStateOf(true)
    private val identity = ChatMessageIdentity("session", "answer")

    private fun render() {
        compose.setContent {
            BasicText(rememberSmoothedStreamingText(reply, generating, identity))
        }
    }

    @Test
    fun disabledMotionShowsEachAppendBeforeCompletion() {
        render()
        for (chunk in listOf("开", "始", "记录 🌏", "\n下一段")) {
            compose.runOnIdle { reply += chunk }
            compose.onNodeWithText(reply).assertExists()
        }
    }

    @Test
    fun disablingMotionMidReplyShowsCurrentAndLaterChunks() {
        motion.scaleFactor = 1f
        reply = "开头"
        render()
        compose.onNodeWithText(reply).assertExists()
        compose.runOnIdle {
            motion.scaleFactor = 0f
            reply += "切换后"
        }
        compose.onNodeWithText(reply).assertExists()
        compose.runOnIdle { reply += "继续追加" }
        compose.onNodeWithText(reply).assertExists()
    }

    @Test
    fun completionShowsFinalContentWithMotionEnabled() {
        motion.scaleFactor = 1f
        reply = "第一段"
        render()
        compose.onNodeWithText(reply).assertExists()
        compose.runOnIdle {
            reply += "追加的完整结尾"
            generating = false
        }
        compose.onNodeWithText(reply).assertExists()
    }
}
