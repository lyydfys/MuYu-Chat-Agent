package com.muyuchat.feature.chat

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver

/**
 * What a hold-to-talk session is doing right now.
 *
 * [SENDING] means "the finger is up and the platform recognizer is settling the final text"; it is
 * named after the task's own vocabulary, but nothing is *sent* from [SENDING] — the transcript
 * becomes input-box text, which the user still has to send. [CANCELLED] is a terminal phase that
 * exists only long enough to tell the UI "this one was dropped", so a cancel is never silent.
 */
enum class ChatVoiceInputPhase {
    IDLE,
    LISTENING,
    SENDING,
    CANCELLED
}

/**
 * The hold-to-talk state machine, as pure data.
 *
 * ## Why it is not three booleans in the control
 *
 * "Is it recording", "do we have partial text", "was this cancelled" are one decision. Keeping them
 * apart is how a late partial from a cancelled session reaches the composer, or a stale release stops
 * the next session. Every transition here is total, ignores calls that do not apply, and is pinned by
 * a JVM test, which is the only way this survives without a device walkthrough per change.
 *
 * ## Why the transcript never auto-sends
 *
 * [transcriptUnderstood] is deliberately just a string. Filling the composer is the caller's next
 * step; a state machine that also sent would make "hold to talk" indistinguishable from "hold to
 * send", which is not this product's behaviour.
 */
@Immutable
data class ChatVoiceInputState(
    val phase: ChatVoiceInputPhase = ChatVoiceInputPhase.IDLE,
    /** The session this state belongs to; empty when nothing is running. */
    val inputId: String = "",
    /** The recognizer's latest partial, shown while listening. Never inserted by itself. */
    val partialText: String = "",
    /** One-shot hint for the user (permission, no speech, ...); cleared on the next session. */
    val notice: ChatVoiceInputNotice? = null
) {
    val isListening: Boolean get() = phase == ChatVoiceInputPhase.LISTENING

    /**
     * Starts a session.
     *
     * A blank id or an already-listening state is ignored: the control can fire the gesture twice
     * (pointer re-entry, a second finger) and must not restart the recognizer behind its own back.
     */
    fun begin(inputId: String): ChatVoiceInputState {
        if (inputId.isBlank()) return this
        if (phase == ChatVoiceInputPhase.LISTENING) return this
        return copy(
            phase = ChatVoiceInputPhase.LISTENING,
            inputId = inputId,
            partialText = "",
            notice = null
        )
    }

    /** Records that the start attempt was refused, with the reason shown once. */
    fun startRefused(notice: ChatVoiceInputNotice): ChatVoiceInputState = copy(
        phase = ChatVoiceInputPhase.IDLE,
        inputId = "",
        partialText = "",
        notice = notice
    )

    /** A partial result. Only a listening session of this id may move the visible words. */
    fun onPartial(inputId: String, text: String): ChatVoiceInputState {
        if (phase != ChatVoiceInputPhase.LISTENING || this.inputId != inputId) return this
        return copy(partialText = text)
    }

    /** The finger went up: wait for the final text. Ignored unless this session is listening. */
    fun release(inputId: String): ChatVoiceInputState {
        if (phase != ChatVoiceInputPhase.LISTENING || this.inputId != inputId) return this
        return copy(phase = ChatVoiceInputPhase.SENDING)
    }

    /** The user slid up to cancel: drop this session, keep nothing. */
    fun slideToCancel(inputId: String): ChatVoiceInputState {
        if (phase != ChatVoiceInputPhase.LISTENING || this.inputId != inputId) return this
        return copy(phase = ChatVoiceInputPhase.CANCELLED, inputId = "", partialText = "")
    }

    /**
     * The recognizer's final text arrived.
     *
     * Returns back to IDLE and keeps the words in [partialText] for exactly one read by
     * [transcriptUnderstood]; a cancelled or already-settled session accepts nothing, which is what
     * stops a slow final from a dropped session from filling the box after the user cancelled.
     */
    fun onFinal(inputId: String, text: String): ChatVoiceInputState {
        if (this.inputId != inputId) return this
        if (phase != ChatVoiceInputPhase.SENDING && phase != ChatVoiceInputPhase.LISTENING) return this
        return copy(
            phase = ChatVoiceInputPhase.IDLE,
            inputId = "",
            partialText = text,
            notice = null
        )
    }

    /** A failure ended the session; the reason is shown once. */
    fun failed(notice: ChatVoiceInputNotice): ChatVoiceInputState = copy(
        phase = ChatVoiceInputPhase.IDLE,
        inputId = "",
        partialText = "",
        notice = notice
    )

    /** Dismisses the shown hint. */
    fun dismissNotice(): ChatVoiceInputState = if (notice == null) this else copy(notice = null)

    /** Acknowledgement that the UI has consumed a finished transcript, so nothing re-inserts it. */
    fun consumeTranscript(): ChatVoiceInputState =
        if (phase == ChatVoiceInputPhase.IDLE && partialText.isEmpty()) this
        else if (phase == ChatVoiceInputPhase.CANCELLED) copy(phase = ChatVoiceInputPhase.IDLE)
        else copy(partialText = "")
}

/**
 * The text a finished session may put in the composer, or null when there is nothing worth inserting.
 *
 * Blank speech must not touch the draft: a short press that hears only noise would otherwise clear
 * whatever the user had typed, and "no words" is reported through [ChatVoiceInputNotice.NO_SPEECH]
 * instead of through an empty insert.
 */
internal fun ChatVoiceInputState.transcriptUnderstood(): String? =
    partialText.trim().takeIf { it.isNotEmpty() }

/**
 * Puts a transcript into the composer draft without sending it.
 *
 * Three deliberate cases: an empty draft simply becomes the transcript; an existing draft keeps its
 * words and gets the transcript appended after exactly one space (so "帮我写" + "一封信" cannot
 * glue into one token); a trailing space in the draft is not doubled.
 */
internal fun insertVoiceTranscript(draft: String, transcript: String): String {
    val spoken = transcript.trim()
    if (spoken.isEmpty()) return draft
    if (draft.isBlank()) return spoken
    return if (draft.last().isWhitespace()) draft + spoken else "$draft $spoken"
}

/**
 * A live session has no recognizer behind it after an activity recreation.
 *
 * Restoring `LISTENING`/`SENDING` verbatim would paint a session that no longer exists and would
 * let a never-arriving final keep the control busy, so a live phase comes back as IDLE with an
 * explicit "interrupted" hint. Captured partial words are dropped rather than silently inserted:
 * words the user did not release cannot be put in the box on their behalf.
 */
internal fun ChatVoiceInputState.afterRestore(): ChatVoiceInputState {
    if (phase == ChatVoiceInputPhase.IDLE) return this
    if (phase == ChatVoiceInputPhase.CANCELLED) return this
    return ChatVoiceInputState(
        phase = ChatVoiceInputPhase.IDLE,
        notice = ChatVoiceInputNotice.INTERRUPTED
    )
}

/**
 * Saved form: four scalars, in a fixed order.
 *
 * Split out as plain functions so the round trip can be unit-tested without a `SaverScope` (which
 * only exists inside a composition). The notice travels by name, and an unknown name restores to
 * "no notice" instead of crashing an app on a build downgrade.
 */
internal fun chatVoiceInputSavedForm(state: ChatVoiceInputState): List<String> = listOf(
    state.phase.name,
    state.inputId,
    state.partialText,
    state.notice?.name ?: ""
)

internal fun chatVoiceInputStateOf(saved: List<String>): ChatVoiceInputState {
    val phase = runCatching { ChatVoiceInputPhase.valueOf(saved[0]) }.getOrDefault(ChatVoiceInputPhase.IDLE)
    val notice = saved[3].takeIf { it.isNotEmpty() }
        ?.let { name -> runCatching { ChatVoiceInputNotice.valueOf(name) }.getOrNull() }
    return ChatVoiceInputState(
        phase = phase,
        inputId = saved[1],
        partialText = saved[2],
        notice = notice
    ).afterRestore()
}

/** Saveable across rotation; the live-session normalisation happens on restore (see [afterRestore]). */
internal val ChatVoiceInputStateSaver: Saver<ChatVoiceInputState, Any> = listSaver(
    save = { state -> chatVoiceInputSavedForm(state) },
    restore = { saved -> chatVoiceInputStateOf(saved) }
)
