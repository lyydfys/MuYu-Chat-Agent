package com.muyuchat.feature.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.designsystem.McaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "zh-rCN-w360dp-h800dp-420dpi")
class ChatHtmlPreviewTest {
    @get:Rule val compose = createComposeRule()

    private val svg = "<svg><circle r=\"7\"/></svg>\n"
    private val page = "<html><body>鹈鹕骑车 🚲</body></html>\n"
    private var content by mutableStateOf("~~~svg\n${svg}~~~\n~~~html\n${page}~~~")
    private var target by mutableStateOf(ChatMessageIdentity("first", "same-id"))

    private fun render(dark: Boolean) {
        compose.setContent {
            McaTheme(darkTheme = dark) { ChatHtmlPreviewActions(target, content) }
        }
    }

    private fun open(index: Int) {
        val tag = "chat.html.open.$index"
        compose.waitUntil(8000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag(tag).performClick()
        compose.onNodeWithTag("chat.html.dialog").assertExists()
    }

    @Test
    fun opensChosenBlockOnlyOnDemandAndClosesBackToAnswer() {
        render(dark = false)
        compose.onNodeWithTag("chat.html.dialog").assertDoesNotExist()
        open(1)
        compose.onNodeWithTag("chat.html.preview").assertIsSelected()
        compose.onNodeWithTag("chat.html.source").assertIsNotSelected().performClick()
        compose.onNodeWithTag("chat.html.source").assertIsSelected()
        compose.onNodeWithTag("chat.html.text").assertTextEquals(page)
        compose.onNodeWithTag("chat.html.preview").performClick()
        compose.onNodeWithTag("chat.html.restart").performClick()
        compose.onNodeWithTag("chat.html.close").performClick()
        compose.onNodeWithTag("chat.html.dialog").assertDoesNotExist()
        compose.onNodeWithTag("chat.html.open.1").assertExists()
    }

    @Test
    fun changingConversationOrEditingAnswerDropsOldPage() {
        render(dark = true)
        open(0)
        compose.onNodeWithTag("chat.html.source").performClick()
        compose.onNodeWithTag("chat.html.text").assertTextEquals(svg)
        compose.runOnIdle { target = target.copy(conversationId = "second") }
        compose.onNodeWithTag("chat.html.dialog").assertDoesNotExist()
        open(0)
        compose.runOnIdle { content = "新回答" }
        compose.onNodeWithTag("chat.html.dialog").assertDoesNotExist()
        compose.onNodeWithTag("chat.html.open.0").assertDoesNotExist()
    }
}
