package com.muyuchat.feature.chat

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaColorMotion
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.mcaIconPlate
import com.muyuchat.core.designsystem.rememberMcaHaptics
import kotlinx.coroutines.delay
import java.util.UUID

/**
 * The composer's voice capability, as one value.
 *
 * A single field rather than two (`port` plus `available`) so a caller cannot offer the entry while
 * holding an [ChatVoiceInputPort.Unavailable]: exactly one spelling of "this host can listen", which
 * is what keeps a dead microphone button out of the composer.
 */
@Immutable
data class ChatVoiceInputUiState(
    val port: ChatVoiceInputPort = ChatVoiceInputPort.Unavailable
) {
    val available: Boolean get() = port !== ChatVoiceInputPort.Unavailable

    companion object {
        val Unavailable: ChatVoiceInputUiState = ChatVoiceInputUiState()
    }
}

/**
 * Hold-to-talk microphone button for the composer.
 *
 * ## Interaction
 *
 * Press and hold to listen, release to put the recognised words in the input box, slide up past
 * [CANCEL_SLIDE_DP] to drop the session. It never sends: the transcript is handed to [onTranscript]
 * and the user still presses send themselves, which is the behaviour the composer already teaches.
 *
 * ## Why the gesture is hand-rolled pointer handling
 *
 * The three states (holding, released, slid-up-and-cancelled) are one continuous pointer stream.
 * `detectTapGestures`/`detectDragGesturesAfterLongPress` each model only part of that stream, and
 * mixing them made "release without moving" and "cancel" differ by composition order. Reading the
 * events directly keeps cancel and release decided by the same loop, and lets the cancel threshold
 * be read once from density instead of inferred from a drag delta.
 *
 * ## Why nothing renders when [state] is unavailable
 *
 * A host without a recognizer has no honest response to a press, so the entry is absent (not
 * disabled, not an error on tap) — same rule as every other injected capability in this module.
 */
@Composable
internal fun ChatVoiceInputButton(
    state: ChatVoiceInputUiState,
    onTranscript: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    embedded: Boolean = false
) {
    if (!state.available) return

    val haptics = rememberMcaHaptics()
    var voiceState by rememberSaveable(stateSaver = ChatVoiceInputStateSaver) {
        mutableStateOf(ChatVoiceInputState())
    }
    // Read once: the pointer loop is not a composition, so the threshold is resolved here.
    val cancelSlidePx = with(LocalDensity.current) { CANCEL_SLIDE_DP.dp.toPx() }

    val holdLabel = stringResource(R.string.chat_voice_input_hold_to_talk)
    val listeningLabel = stringResource(R.string.chat_voice_input_listening)
    val cancelLabel = stringResource(R.string.chat_voice_input_slide_to_cancel)
    val noticeLabel = voiceState.notice?.let { notice -> voiceNoticeLabel(notice) }

    // 宿主在会话里传来的一句提示（例如“这次没有流式模型，已使用整段识别”）。与 notice
    // 分开：notice 失败即结束会话，而这条提示只解释“实时字幕为什么暂时不出现”，
    // 会话仍在正常录音。文案已由 :app 解析，feature:chat 不新增中文。
    var streamingHintText by remember { mutableStateOf("") }

    // A hint is one line of feedback, not a modal: it fades itself after a moment so it cannot
    // become a piece of chrome the user has to dismiss.
    LaunchedEffect(voiceState.notice) {
        if (voiceState.notice != null) {
            delay(NOTICE_VISIBLE_MILLIS)
            voiceState = voiceState.dismissNotice()
        }
    }

    val darkTheme = LocalMcaDarkTheme.current
    val softGlass = LocalMcaSoftGlassTheme.current
    val chatAccent = mcaChatAccent()
    val errorColor = MaterialTheme.colorScheme.error
    val plateDp = if (embedded) EMBEDDED_BUTTON_DP else BUTTON_DP
    val glyphDp = if (embedded) EMBEDDED_GLYPH_DP else GLYPH_DP
    var pressing by remember { mutableStateOf(false) }
    var cancelSlideProgress by remember { mutableFloatStateOf(0f) }
    val micScale = animateFloatAsState(
        targetValue = if (pressing) McaMotion.PRESS_SCALE_MICRO else 1f,
        animationSpec = McaMotion.press,
        label = "voiceMicPressScale"
    )
    val listeningPulse = if (voiceState.isListening) {
        rememberInfiniteTransition(label = "voiceMicPulse").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "voiceMicPulseRing"
        )
    } else {
        null
    }
    val cancelZone = cancelSlideProgress >= 0.6f
    val micContainerColor by animateColorAsState(
        targetValue = when {
            voiceState.isListening && cancelZone -> errorColor
            voiceState.isListening -> chatAccent
            embedded && softGlass && darkTheme -> Color.White.copy(alpha = 0.09f)
            embedded && softGlass -> Color.White.copy(alpha = 0.72f)
            embedded && darkTheme -> Color.White.copy(alpha = 0.08f)
            embedded -> Color.White.copy(alpha = 0.92f)
            darkTheme -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
            else -> McaInputIconSurface
        },
        animationSpec = McaColorMotion.state,
        label = "voiceMicContainer"
    )
    val micBorderColor = when {
        voiceState.isListening && cancelZone -> errorColor.copy(alpha = 0.55f)
        voiceState.isListening -> chatAccent.copy(alpha = 0.45f)
        embedded -> MaterialTheme.colorScheme.outlineVariant.copy(
            alpha = when {
                softGlass -> 0.22f
                darkTheme -> 0.42f
                else -> 0.36f
            }
        )
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (darkTheme) 0.45f else 0.32f)
    }

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .size(plateDp.dp)
                .testTag("chat.voice_mic")
                .alpha(if (enabled) 1f else 0.45f)
                .graphicsLayer {
                    val s = micScale.value
                    scaleX = s
                    scaleY = s
                }
                .drawBehind {
                    val p = listeningPulse?.value ?: return@drawBehind
                    val ringColor = if (cancelZone) errorColor else chatAccent
                    val pulseTravel = if (embedded) 4.dp.toPx() else 6.dp.toPx()
                    val radius = (size.minDimension * 0.5f) + p * pulseTravel
                    drawCircle(
                        color = ringColor.copy(alpha = (1f - p) * 0.38f),
                        radius = radius,
                        style = Stroke(width = 1.5.dp.toPx())
                    )
                }
                .mcaIconPlate(
                    size = plateDp.dp,
                    shape = CircleShape,
                    containerColor = micContainerColor,
                    borderColor = micBorderColor,
                    animateColors = false,
                )
                .pointerInput(state.port, enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        pressing = true
                        cancelSlideProgress = 0f
                        // 新会话从无提示开始：上一轮的“无实时字幕”解释不能残留到这次。
                        streamingHintText = ""
                        try {
                            val sessionId = "voice-" + UUID.randomUUID().toString()
                            when (state.port.start(sessionId, voiceListener(
                                sessionId = sessionId,
                                // The machine below is the only writer: the listener re-reads the live
                                // state on every callback instead of keeping a second copy of it.
                                current = { voiceState },
                                write = { next -> voiceState = next },
                                onHint = { text -> streamingHintText = text },
                                onSettle = { settled ->
                                    val transcript = settled.transcriptUnderstood()
                                    if (transcript == null) {
                                        voiceState = settled.failed(ChatVoiceInputNotice.NO_SPEECH)
                                    } else {
                                        voiceState = settled.consumeTranscript()
                                        onTranscript(transcript)
                                    }
                                }
                            ))) {
                                ChatVoiceInputStart.STARTED -> {
                                    haptics.tick()
                                    voiceState = voiceState.begin(sessionId)
                                }

                                ChatVoiceInputStart.NEEDS_PERMISSION ->
                                    voiceState = voiceState.startRefused(ChatVoiceInputNotice.PERMISSION_REQUIRED)

                                ChatVoiceInputStart.BUSY ->
                                    voiceState = voiceState.startRefused(ChatVoiceInputNotice.BUSY)

                                ChatVoiceInputStart.UNAVAILABLE ->
                                    voiceState = voiceState.startRefused(ChatVoiceInputNotice.UNAVAILABLE)
                            }
                            if (!voiceState.isListening) return@awaitEachGesture
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val upwardDelta = (down.position.y - change.position.y).coerceAtLeast(0f)
                                cancelSlideProgress = (upwardDelta / cancelSlidePx).coerceIn(0f, 1f)
                                val slidUp = upwardDelta > cancelSlidePx
                                if (!change.pressed) {
                                    // Released: ask the recognizer to settle, and let its callback decide
                                    // whether anything is worth inserting.
                                    state.port.stop(sessionId)
                                    voiceState = voiceState.release(sessionId)
                                    haptics.confirm()
                                    break
                                }
                                if (slidUp) {
                                    state.port.cancel(sessionId)
                                    voiceState = voiceState.slideToCancel(sessionId)
                                    haptics.reject()
                                    break
                                }
                            }
                        } finally {
                            pressing = false
                            cancelSlideProgress = 0f
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = McaIcons.Mic,
                contentDescription = if (voiceState.isListening) listeningLabel else holdLabel,
                modifier = Modifier.size(glyphDp.dp),
                tint = if (voiceState.isListening) {
                    if (cancelZone) MaterialTheme.colorScheme.onError else mcaChatOnAccent()
                } else {
                    chatAccent
                }
            )
        }

        // The live hint sits in a popup instead of inside the composer: the input row's geometry is
        // frozen, and growing a text line there would move the send button under the user's thumb.
        // 渲染逻辑在 [ChatVoiceLiveCaption]（纯 Composable）：JVM 测试渲染的就是这里调用的同一个
        // 函数，因此 partial/提示的显示规则不需要真机按住说话才能验证。
        ChatVoiceLiveCaption(
            visible = voiceState.isListening || noticeLabel != null,
            listening = voiceState.isListening,
            partialText = voiceState.partialText,
            hintText = streamingHintText,
            noticeLabel = noticeLabel,
            listeningLabel = listeningLabel,
            cancelLabel = cancelLabel
        )
    }
}

/**
 * Wraps the three platform callbacks into the state transitions this control owns.
 *
 * Created once per session and given readers instead of a snapshot: a late callback from a previous
 * session therefore acts on the *current* state, where the machine's own id check drops it. Holding a
 * copy of the state here instead would be a second writer that can resurrect a cancelled session.
 */
private fun voiceListener(
    sessionId: String,
    current: () -> ChatVoiceInputState,
    write: (ChatVoiceInputState) -> Unit,
    onHint: (String) -> Unit,
    onSettle: (ChatVoiceInputState) -> Unit
): ChatVoiceInputListener = object : ChatVoiceInputListener {

    override fun onPartial(text: String) {
        write(current().onPartial(sessionId, text))
    }

    override fun onFinal(text: String) {
        val settled = current().onFinal(sessionId, text)
        write(settled)
        onSettle(settled)
    }

    override fun onFailure(notice: ChatVoiceInputNotice) {
        write(current().failed(notice))
    }

    /** 只更新提示文案；不写会话状态，也不影响最终结果。 */
    override fun onHint(text: String) {
        onHint(text)
    }
}

/** The sentence for one typed notice; resolved here so Kotlin never carries user copy. */
@Composable
internal fun voiceNoticeLabel(notice: ChatVoiceInputNotice): String = when (notice) {
    ChatVoiceInputNotice.PERMISSION_REQUIRED -> stringResource(R.string.chat_voice_input_permission_required)
    ChatVoiceInputNotice.UNAVAILABLE -> stringResource(R.string.chat_voice_input_unavailable)
    ChatVoiceInputNotice.BUSY -> stringResource(R.string.chat_voice_input_busy)
    ChatVoiceInputNotice.NO_SPEECH -> stringResource(R.string.chat_voice_input_no_speech)
    ChatVoiceInputNotice.RECOGNIZER_ERROR -> stringResource(R.string.chat_voice_input_error)
    ChatVoiceInputNotice.INTERRUPTED -> stringResource(R.string.chat_voice_input_interrupted)
}

/** Diameter of the standalone microphone plate; matches the composer's `+` plate. */
private const val BUTTON_DP = 40

/** Concentric inner diameter (`20dp outer radius - 4dp inset = 16dp inner radius`) when embedded inside the 40dp input pill. */
private const val EMBEDDED_BUTTON_DP = 32

/** Glyph size inside the standalone 40dp plate. */
private const val GLYPH_DP = 19

/** Glyph size inside the embedded 32dp plate (`McaIconSize.S` = 18dp). */
private const val EMBEDDED_GLYPH_DP = 18

/** Vertical distance that turns a release into a cancel. */
private const val CANCEL_SLIDE_DP = 56

/** How long one notice stays on screen before it dismisses itself. */
private const val NOTICE_VISIBLE_MILLIS = 2_600L
