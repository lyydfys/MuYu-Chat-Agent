package com.muyuchat.feature.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.designsystem.McaActionLabels
import com.muyuchat.core.designsystem.McaAmbientSoftLightField
import com.muyuchat.core.designsystem.McaTheme
import com.muyuchat.core.designsystem.mcaSoftGlassCanvas
import com.muyuchat.core.engine.ReasoningMode
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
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
 * Verifies the concentric trailing-slot geometry, 8dp outer mirror symmetry, multiline bottom
 * baseline alignment, and end-to-end hold-to-talk wiring of [ChatInputBar].
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "zh-rCN-w411dp-h891dp-420dpi")
class ChatComposerVoiceLayoutTest {

    @get:Rule
    val composeRule: ComposeContentTestRule = createComposeRule()

    @Before
    fun freezeAnimations() {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        Settings.Global.putFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f)
        Settings.Global.putFloat(resolver, Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
    }

    @Test
    fun embeddedVoiceMicMaintainsConcentricNestingAndMirrorSymmetricOuterGaps() {
        var densityRef: Density? = null
        var moreDesc = ""
        var rootView: View? = null
        val port = StubComposerVoicePort()

        composeRule.setContent {
            densityRef = LocalDensity.current
            moreDesc = stringResource(R.string.chat_composer_screens_more_actions)
            rootView = LocalView.current
            McaTheme(darkTheme = false, softGlass = false) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .mcaSoftGlassCanvas(),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    TestComposerHost(
                        input = "",
                        voiceInput = ChatVoiceInputUiState(port = port)
                    )
                }
            }
        }
        composeRule.waitForIdle()
        maybeCapture(rootView, "composer-voice-light-empty.png")

        val density = requireNotNull(densityRef)
        val moreBounds = composeRule.onNodeWithContentDescription(moreDesc).fetchSemanticsNode().boundsInRoot
        val pillBounds = composeRule.onNodeWithTag("chat.editor_pill", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val editorBounds = composeRule.onNodeWithTag("chat.editor", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val micBounds = composeRule.onNodeWithTag("chat.voice_mic", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val sendBounds = composeRule.onNodeWithTag("chat.send_fab", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        with(density) {
            val leftGapDp = (pillBounds.left - moreBounds.right).toDp().value
            val rightGapDp = (sendBounds.left - pillBounds.right).toDp().value
            assertEquals("Left `+` <-> pill gap must be 8dp", 8f, leftGapDp, 0.6f)
            assertEquals("Right pill <-> Send gap must be 8dp", 8f, rightGapDp, 0.6f)
            assertEquals("Left and right outer gaps must be mirror-symmetric", leftGapDp, rightGapDp, 0.4f)

            val micWidthDp = micBounds.width.toDp().value
            val micHeightDp = micBounds.height.toDp().value
            assertEquals("Embedded mic diameter must be 32dp", 32f, micWidthDp, 0.6f)
            assertEquals("Embedded mic height must be 32dp", 32f, micHeightDp, 0.6f)

            val rightInsetDp = (pillBounds.right - micBounds.right).toDp().value
            val topInsetDp = (micBounds.top - pillBounds.top).toDp().value
            val bottomInsetDp = (pillBounds.bottom - micBounds.bottom).toDp().value
            assertEquals("Concentric right inset (20dp - 16dp) must be 4dp", 4f, rightInsetDp, 0.6f)
            assertEquals("Concentric top inset must be 4dp", 4f, topInsetDp, 0.6f)
            assertEquals("Concentric bottom inset must be 4dp", 4f, bottomInsetDp, 0.6f)

            val textToMicGapDp = (micBounds.left - editorBounds.right).toDp().value
            assertTrue("Editor text box must keep >= 5dp clearance from mic, actual=$textToMicGapDp", textToMicGapDp >= 5f)

            assertTrue(
                "`+` and embedded mic optical centers must align",
                abs(moreBounds.center.y - micBounds.center.y).toDp().value <= 0.6f
            )
            assertTrue(
                "Send and embedded mic optical centers must align",
                abs(sendBounds.center.y - micBounds.center.y).toDp().value <= 0.6f
            )
        }
    }

    @Test
    fun multilineInputAnchorsMoreMicAndSendAlongBottomBaseline() {
        var densityRef: Density? = null
        var moreDesc = ""
        var rootView: View? = null
        val port = StubComposerVoicePort()

        composeRule.setContent {
            densityRef = LocalDensity.current
            moreDesc = stringResource(R.string.chat_composer_screens_more_actions)
            rootView = LocalView.current
            McaTheme(darkTheme = true, softGlass = false) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .mcaSoftGlassCanvas(),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    TestComposerHost(
                        input = "第一行多行输入对齐验证\n第二行多行输入对齐验证\n第三行多行输入对齐验证",
                        voiceInput = ChatVoiceInputUiState(port = port)
                    )
                }
            }
        }
        composeRule.waitForIdle()
        maybeCapture(rootView, "composer-voice-dark-multiline.png")

        val density = requireNotNull(densityRef)
        val moreBounds = composeRule.onNodeWithContentDescription(moreDesc).fetchSemanticsNode().boundsInRoot
        val pillBounds = composeRule.onNodeWithTag("chat.editor_pill", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val micBounds = composeRule.onNodeWithTag("chat.voice_mic", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val sendBounds = composeRule.onNodeWithTag("chat.send_fab", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        with(density) {
            assertTrue("3-line pill must grow taller than single-line 40dp", pillBounds.height.toDp().value >= 72f)
            assertEquals("Embedded mic stays 4dp above pill bottom on multiline input", 4f, (pillBounds.bottom - micBounds.bottom).toDp().value, 0.6f)
            assertTrue(
                "Multiline `+` and mic optical centers stay aligned at 20dp above baseline",
                abs(moreBounds.center.y - micBounds.center.y).toDp().value <= 0.6f
            )
            assertTrue(
                "Multiline Send and mic optical centers stay aligned at 20dp above baseline",
                abs(sendBounds.center.y - micBounds.center.y).toDp().value <= 0.6f
            )
        }
    }

    @Test
    fun softGlassComposerRendersCleanly() {
        var rootView: View? = null
        val port = StubComposerVoicePort()

        composeRule.setContent {
            rootView = LocalView.current
            McaTheme(darkTheme = false, softGlass = true) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    McaAmbientSoftLightField(modifier = Modifier.matchParentSize())
                    TestComposerHost(
                        input = "",
                        voiceInput = ChatVoiceInputUiState(port = port)
                    )
                }
            }
        }
        composeRule.waitForIdle()
        maybeCapture(rootView, "composer-voice-soft-glass-light.png")
    }

    @Test
    fun unavailableVoiceRestoresTenDpGapsAndHidesMic() {
        var densityRef: Density? = null
        var moreDesc = ""

        composeRule.setContent {
            densityRef = LocalDensity.current
            moreDesc = stringResource(R.string.chat_composer_screens_more_actions)
            McaTheme(darkTheme = false, softGlass = false) {
                TestComposerHost(
                    input = "",
                    voiceInput = ChatVoiceInputUiState.Unavailable
                )
            }
        }
        composeRule.waitForIdle()
        assertTrue(
            composeRule.onAllNodesWithTag("chat.voice_mic", useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        )

        val density = requireNotNull(densityRef)
        val moreBounds = composeRule.onNodeWithContentDescription(moreDesc).fetchSemanticsNode().boundsInRoot
        val pillBounds = composeRule.onNodeWithTag("chat.editor_pill", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val sendBounds = composeRule.onNodeWithTag("chat.send_fab", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

        with(density) {
            assertEquals(10f, (pillBounds.left - moreBounds.right).toDp().value, 0.6f)
            assertEquals(10f, (sendBounds.left - pillBounds.right).toDp().value, 0.6f)
        }
    }

    @Test
    fun embeddedMicHoldAndReleaseDeliversTranscriptToComposerCallback() {
        val port = StubComposerVoicePort()
        var receivedTranscript: String? = null
        var holdDesc = ""
        var listeningDesc = ""

        composeRule.setContent {
            holdDesc = stringResource(R.string.chat_voice_input_hold_to_talk)
            listeningDesc = stringResource(R.string.chat_voice_input_listening)
            McaTheme(darkTheme = false) {
                TestComposerHost(
                    input = "",
                    voiceInput = ChatVoiceInputUiState(port = port),
                    onVoiceTranscript = { receivedTranscript = it }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription(holdDesc).performTouchInput { down(center) }
        composeRule.waitForIdle()
        assertEquals(1, port.starts)

        composeRule.onNodeWithContentDescription(listeningDesc).performTouchInput { up() }
        port.deliverFinal("你好世界")
        composeRule.waitForIdle()
        assertEquals("你好世界", receivedTranscript)
    }

    @Test
    fun taskShortcutsReserveOneTouchRow() {
        val task = androidx.compose.runtime.mutableStateOf(false)
        var measured = 0
        var density = 1f
        var root: View? = null
        val port = StubComposerVoicePort()
        composeRule.setContent {
            root = LocalView.current
            density = LocalDensity.current.density
            McaTheme(darkTheme = false, softGlass = true) {
                TestComposerHost(
                    input = "",
                    voiceInput = ChatVoiceInputUiState(port = port),
                    agentMode = task.value,
                    onMeasuredHeight = { measured = it }
                )
            }
        }
        val initial = composeRule.runOnIdle { measured }
        composeRule.runOnIdle { task.value = true }
        composeRule.waitForIdle()
        maybeCapture(root, "composer-task-empty.png")
        assertEquals(48f, (measured - initial) / density, 0.6f)
    }

    @Test
    fun ongoingTaskHidesStarterButKeepsExplicitScreenChoiceInMenu() {
        val starter = androidx.compose.runtime.mutableStateOf(true)
        val bridge = object : ChatAgentLiveBridge {
            override val preferVirtualScreen = kotlinx.coroutines.flow.MutableStateFlow(true)
            override val snapshot = kotlinx.coroutines.flow.MutableStateFlow(ChatAgentLiveSnapshot(null, null, ""))
            override fun selectExecutionSurface(virtual: Boolean) { preferVirtualScreen.value = virtual }
            override fun openVirtualScreenPip(runId: String) = Unit
        }
        val port = StubComposerVoicePort()
        var more = ""
        var task = ""
        var prompt = ""
        var switchToMain = ""
        var height = 0
        var density = 1f
        composeRule.setContent {
            density = LocalDensity.current.density
            more = stringResource(R.string.chat_composer_screens_more_actions)
            task = stringResource(R.string.chat_live_task)
            prompt = stringResource(R.string.chat_live_parcels)
            switchToMain = stringResource(R.string.chat_live_to_main)
            McaTheme(darkTheme = false, softGlass = false) {
                androidx.compose.runtime.CompositionLocalProvider(LocalChatAgentLiveBridge provides bridge) {
                    TestComposerHost(
                        input = "",
                        voiceInput = ChatVoiceInputUiState(port = port),
                        agentMode = true,
                        showModeSwitcher = starter.value,
                        onMeasuredHeight = { height = it }
                    )
                }
            }
        }
        composeRule.onNodeWithText(task).assertExists()
        composeRule.onNodeWithText(prompt).assertExists()
        val initial = composeRule.runOnIdle { height }
        composeRule.runOnIdle { starter.value = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(task).assertDoesNotExist()
        composeRule.onNodeWithText(prompt).assertDoesNotExist()
        assertEquals(96f, (initial - height) / density, 1f)
        composeRule.onNodeWithContentDescription(more).performClick()
        composeRule.onNodeWithText(switchToMain).assertExists()
        assertTrue(bridge.preferVirtualScreen.value)
        composeRule.onNodeWithText(switchToMain).performClick()
        composeRule.runOnIdle { assertTrue(!bridge.preferVirtualScreen.value) }
    }

    private fun maybeCapture(view: View?, fileName: String) {
        val outDir = (System.getenv("MCA_COMPOSER_CAPTURE_DIR") ?: System.getProperty("mca.composer.capture.dir"))
            ?.takeIf { it.isNotBlank() } ?: return
        val v = view ?: return
        if (v.width <= 0 || v.height <= 0) return
        val dir = File(outDir).apply { mkdirs() }
        val bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bitmap))
        FileOutputStream(File(dir, fileName)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }
}

@androidx.compose.runtime.Composable
private fun TestComposerHost(
    input: String,
    voiceInput: ChatVoiceInputUiState,
    agentMode: Boolean = false,
    showModeSwitcher: Boolean = true,
    onMeasuredHeight: (Int) -> Unit = {},
    onVoiceTranscript: (String) -> Unit = {}
) {
    ChatInputBar(
        onOpenModels = {},
        agentMode = agentMode,
        showModeSwitcher = showModeSwitcher,
        onMeasuredHeight = onMeasuredHeight,
        input = input,
        isGenerating = false,
        selectedImageModelName = null,
        selectedImageModelIsCloud = false,
        assistantImageToolAvailable = false,
        assistantImageToolUnavailableReason = "",
        assistantImageToolAutoApproval = false,
        assistantImageToolCanChange = false,
        imageGenerationBusy = false,
        statusMessage = null,
        onInputChange = {},
        onDismissStatusMessage = {},
        onSend = {},
        onSendImagePrompt = {},
        onSetAssistantImageToolAutoApproval = {},
        onStop = {},
        onOpenCamera = {},
        onOpenPhoto = {},
        onOpenFile = {},
        onOpenFileLibrary = {},
        reasoningMode = ReasoningMode.STANDARD,
        onReasoningModeChange = {},
        webSearchEnabled = false,
        webSearchConfigured = false,
        webSearchEnabledForTurn = false,
        webSearchStatusMessage = null,
        webSearchTurnModeLabel = "",
        webSearchResearchMode = "AUTO",
        webSearchResearchModeLabel = "",
        webSearchResearchOverridden = false,
        webSearchProviderLabel = "",
        webSearchIsPublicCheckSource = false,
        webSearchTriggerMode = ChatWebSearchTriggerMode.SMART,
        visionCapabilityLabel = "",
        visionCapabilityDetail = "",
        visionCapabilityReady = false,
        onToggleWebSearchForTurn = {},
        onSelectWebSearchResearchMode = {},
        onOpenWebSearchSettings = {},
        voiceInput = voiceInput,
        onVoiceTranscript = onVoiceTranscript
    )
}

private class StubComposerVoicePort : ChatVoiceInputPort {
    private val main = Handler(Looper.getMainLooper())
    private var listener: ChatVoiceInputListener? = null
    var starts: Int = 0
        private set

    override fun start(inputId: String, listener: ChatVoiceInputListener): ChatVoiceInputStart {
        starts++
        this.listener = listener
        return ChatVoiceInputStart.STARTED
    }

    override fun stop(inputId: String) = Unit
    override fun cancel(inputId: String) = Unit

    fun deliverFinal(text: String) {
        val target = requireNotNull(listener)
        main.post { target.onFinal(text) }
    }
}
