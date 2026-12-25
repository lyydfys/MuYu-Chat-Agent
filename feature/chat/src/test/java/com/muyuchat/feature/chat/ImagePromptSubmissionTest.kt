package com.muyuchat.feature.chat

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.designsystem.McaTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "zh-rCN-w360dp-h800dp-420dpi")
class ImagePromptSubmissionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun clickSendsTheEditorValueEvenBeforeParentEchoesTheEdit() {
        val submissions = mutableListOf<String>()
        compose.setContent {
            McaTheme(darkTheme = false) {
                ImagePromptBar(
                    prompt = "", onPromptChange = {}, modelId = null, onMeasureTokens = null,
                    onOpenPhoto = {}, onSubmit = { submissions.add(it) }
                )
            }
        }
        compose.onNodeWithTag("image.prompt.editor").performTextReplacement("保留原图构图，改成水彩")
        compose.onNodeWithTag("image.generate").performClick()
        compose.runOnIdle { assertEquals(listOf("保留原图构图，改成水彩"), submissions) }
    }
}
