package com.muyuchat.feature.settings

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.designsystem.McaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Semantics/interaction contract for the speech card's voice and recognition-language sections.
 *
 * These are JVM tests: [createComposeRule] hosts the **real** `SettingsSpeechModelsCard` inside a
 * Robolectric `ComponentActivity`, so `onNodeWithText` reads the actual semantics tree the app
 * publishes and `performClick` dispatches through the chip's real `onClick`. No emulator and no
 * device are involved, which matters because the validation device (98a37aa7) is not on adb.
 *
 * Four rules are pinned, each in its own test so a single regression fails one method rather than
 * masking the others:
 *
 * 1. Kokoro installed -> the voice section and the current-voice sentence are in the semantics tree
 *    (positive half: a user with the model can see and pick a voice);
 * 2. Kokoro **not** installed -> no voice title, no current-voice sentence, no voice chip and no
 *    preview button, while the card itself and the language chips still render (guard against
 *    promising a voice choice for a model that cannot speak);
 * 3. the language chip row (自动 / 中文 / English) is visible and the "current language" line follows
 *    a state change (自动 -> English), so the host's projection cannot be ignored by the card;
 * 4. clicking a non-default voice chip and a language chip reports the exact stable ids the host
 *    persisted (`sid` 58 for `zm_009`, `en` for `English`) -- asserting the callback argument, not
 *    merely that "something was clicked";
 * 5. the extended six-chip language row (自动 / 中文 / English / 日本語 / 한국어 / 粵語) renders
 *    every label and moves the selected state to 日本語 when the host projects it;
 * 6. clicking the 日本語 chip reports its wire id `ja` (the new languages must travel the same
 *    label/id split as `en`, or the host would persist a label it cannot parse back).
 *
 * The fixed copy is supplied by the caller ([SpeechCardFixture]) exactly as `:app` does in
 * production; the `feature:settings` main sources gain no Chinese literal from these tests.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-420dpi")
public class SettingsSpeechModelsCardUiTest {

    @get:Rule
    public val composeRule: ComposeContentTestRule = createComposeRule()

    @Before
    public fun freezeSystemAnimations() {
        // The chips carry a press-scale animation; zeroing the platform animation scales keeps the
        // semantics stable while a click is being processed, exactly like the golden harness pins.
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Settings.Global.putFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f)
        Settings.Global.putFloat(resolver, Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
    }

    @Test
    public fun `Kokoro 已安装时音色区与当前音色出现在语义树`() {
        setCard(state = { SpeechCardFixture.kokoroInstalled() })

        composeRule.onNodeWithText("音色").assertExists()
        composeRule.onNodeWithText(SpeechCardFixture.CURRENT_VOICE_TEXT).assertExists()
        composeRule.onNodeWithText("zf_001").assertExists()
        composeRule.onNodeWithText("zm_009").assertExists()
        composeRule.onNodeWithText("试听").assertExists()
    }

    @Test
    public fun `Kokoro 未安装时音色区完全不出现在语义树`() {
        setCard(state = { SpeechCardFixture.kokoroMissing() })

        composeRule.onNodeWithText("音色").assertDoesNotExist()
        composeRule.onNodeWithText(SpeechCardFixture.CURRENT_VOICE_TEXT).assertDoesNotExist()
        composeRule.onNodeWithText("zf_001").assertDoesNotExist()
        composeRule.onNodeWithText("zm_009").assertDoesNotExist()
        composeRule.onNodeWithText("试听").assertDoesNotExist()

        // The card and the ASR-only parts must still render: "no voice section" must not be
        // confused with "the whole speech card failed to render".
        composeRule.onNodeWithText("语音模型").assertExists()
        composeRule.onNodeWithText(SpeechCardFixture.ASR_ROW_TITLE).assertExists()
        composeRule.onNodeWithText("识别语言").assertExists()
        composeRule.onNodeWithText("English").assertExists()
    }

    @Test
    public fun `语言 chip 行可见且当前语言文案随 state 变化`() {
        val state = mutableStateOf(SpeechCardFixture.kokoroInstalled())
        setCard(state = { state.value })

        composeRule.onNodeWithText("自动").assertExists()
        composeRule.onNodeWithText("中文").assertExists()
        composeRule.onNodeWithText("English").assertExists()
        composeRule.onNodeWithText("当前语言：自动").assertExists()

        composeRule.runOnIdle { state.value = SpeechCardFixture.kokoroInstalledEnglish() }

        composeRule.onNodeWithText("当前语言：English").assertExists()
        composeRule.onNodeWithText("当前语言：自动").assertDoesNotExist()
        composeRule.onNodeWithText("English").assertIsSelected()
    }

    @Test
    public fun `点击非默认音色 chip 回调拿到正确 sid`() {
        val selectedIds = mutableListOf<String>()
        setCard(
            state = { SpeechCardFixture.kokoroInstalled() },
            onSelectVoice = { id -> selectedIds += id }
        )

        // zf_001 is the default projection value and starts selected; zm_009 is a non-default
        // voice in another group, whose persisted id must be the official sid 58.
        composeRule.onNodeWithText("zf_001").assertIsSelected()
        composeRule.onNodeWithText("zm_009").assertIsNotSelected()

        composeRule.onNodeWithText("zm_009").performClick()

        composeRule.runOnIdle {
            assertEquals(listOf(SpeechCardFixture.SID_ZM_009), selectedIds.toList())
        }
    }

    @Test
    public fun `点击语言 chip 回调拿到 en`() {
        val selectedIds = mutableListOf<String>()
        setCard(
            state = { SpeechCardFixture.kokoroInstalled() },
            onSelectLanguage = { id -> selectedIds += id }
        )

        // The English label is the third chip; its persisted value is the SpeechLanguage wire name
        // "en", never the label. Asserting the argument is what catches a label/id swap.
        composeRule.onNodeWithText("English").performClick()

        composeRule.runOnIdle {
            assertEquals(listOf(SpeechCardFixture.LANGUAGE_ENGLISH), selectedIds.toList())
        }
    }

    @Test
    public fun `六个识别语言 chip 全部可见且切到日本語后选中态正确`() {
        val state = mutableStateOf(SpeechCardFixture.kokoroInstalledSixLanguages())
        setCard(state = { state.value })

        listOf("自动", "中文", "English", "日本語", "한국어", "粵語").forEach { label ->
            composeRule.onNodeWithText(label).assertExists()
        }
        composeRule.onNodeWithText("自动").assertIsSelected()
        composeRule.onNodeWithText("日本語").assertIsNotSelected()
        composeRule.onNodeWithText("当前语言：自动").assertExists()

        composeRule.runOnIdle { state.value = SpeechCardFixture.kokoroInstalledJapanese() }

        composeRule.onNodeWithText("日本語").assertIsSelected()
        composeRule.onNodeWithText("自动").assertIsNotSelected()
        composeRule.onNodeWithText("当前语言：日本語").assertExists()
        composeRule.onNodeWithText("当前语言：自动").assertDoesNotExist()
    }

    @Test
    public fun `点击日本語 chip 回调拿到 ja`() {
        val selectedIds = mutableListOf<String>()
        setCard(
            state = { SpeechCardFixture.kokoroInstalledSixLanguages() },
            onSelectLanguage = { id -> selectedIds += id }
        )

        composeRule.onNodeWithText("日本語").performClick()

        composeRule.runOnIdle {
            // 回调必须是持久化编码 `ja`，不是标签「日本語」。
            assertEquals(listOf(SpeechCardFixture.LANGUAGE_JAPANESE), selectedIds.toList())
        }
    }

    @Test
    public fun `点击试听按钮上调 onPreviewVoice`() {
        var previewClicks = 0
        setCard(
            state = { SpeechCardFixture.kokoroInstalled() },
            onPreviewVoice = { previewClicks += 1 }
        )

        composeRule.onNodeWithText("试听").performClick()

        composeRule.runOnIdle {
            assertTrue("试听按钮必须回调一次，实际 $previewClicks 次", previewClicks == 1)
        }
    }

    @Test
    public fun `多音色目录默认折叠且点击展开后可选择音色`() {
        val selectedIds = mutableListOf<String>()
        setCard(
            state = { SpeechCardFixture.kokoroInstalledLargeCatalog() },
            onSelectVoice = { id -> selectedIds += id }
        )

        // Header summary and preview stay immediately visible while individual voice chips start folded.
        composeRule.onNodeWithText("音色").assertExists()
        composeRule.onNodeWithText(SpeechCardFixture.CURRENT_VOICE_TEXT).assertExists()
        composeRule.onNodeWithText("试听").assertExists()
        composeRule.onNodeWithText("zm_008").assertDoesNotExist()

        composeRule.onNodeWithText("音色").performClick()
        composeRule.onNodeWithText("zm_008").assertExists().performClick()

        composeRule.runOnIdle {
            assertEquals(listOf("58"), selectedIds.toList())
        }
    }

    /** Composes the real card at the pinned device geometry with the fixed caller copy. */
    private fun setCard(
        state: () -> SettingsSpeechModelsUiState,
        onSelectVoice: (String) -> Unit = {},
        onSelectLanguage: (String) -> Unit = {},
        onPreviewVoice: () -> Unit = {}
    ) {
        composeRule.setContent {
            McaTheme(darkTheme = false) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                ) {
                    TestSpeechModelsCard(
                        state = state(),
                        onSelectVoice = onSelectVoice,
                        onSelectLanguage = onSelectLanguage,
                        onPreviewVoice = onPreviewVoice
                    )
                }
            }
        }
    }
}
