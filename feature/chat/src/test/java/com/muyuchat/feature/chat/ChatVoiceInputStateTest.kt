package com.muyuchat.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hold-to-talk state machine and transcript insertion, pinned without a device or a composition.
 *
 * The rules that used to be "try it on the phone": one session at a time, a late partial from a
 * cancelled session must not reach the box, releasing asks for a final instead of sending anything,
 * and blank speech never rewrites the draft. Each one is a pure transition here, so a regression shows
 * up as a failed assertion instead of as a microphone behaving strangely.
 */
class ChatVoiceInputStateTest {

    // ---- starting a session ----------------------------------------------------------------

    @Test
    fun pressingStartsListening() {
        val state = ChatVoiceInputState().begin("voice-1")
        assertEquals(ChatVoiceInputPhase.LISTENING, state.phase)
        assertEquals("voice-1", state.inputId)
        assertTrue(state.isListening)
    }

    @Test
    fun blankSessionIdCannotStartASession() {
        val state = ChatVoiceInputState().begin("   ")
        assertEquals(ChatVoiceInputPhase.IDLE, state.phase)
        assertEquals("", state.inputId)
    }

    @Test
    fun aSecondBeginDoesNotRestartTheLiveSession() {
        val state = ChatVoiceInputState().begin("voice-1").begin("voice-2")
        assertEquals("voice-1", state.inputId)
        assertEquals(ChatVoiceInputPhase.LISTENING, state.phase)
    }

    // ---- partial results --------------------------------------------------------------------

    @Test
    fun partialTextOnlyMovesForTheLiveSession() {
        val listening = ChatVoiceInputState().begin("voice-1").onPartial("voice-1", "你好")
        assertEquals("你好", listening.partialText)
        // A stale id (a previous session) must not paint itself onto the live one.
        val stale = listening.onPartial("voice-0", "旧文本")
        assertEquals("你好", stale.partialText)
    }

    @Test
    fun partialTextIsIgnoredWhenNotListening() {
        val state = ChatVoiceInputState().onPartial("voice-1", "你好")
        assertEquals("", state.partialText)
    }

    // ---- release -> final -------------------------------------------------------------------

    @Test
    fun releasingWaitsForTheFinalTextInsteadOfSending() {
        val state = ChatVoiceInputState().begin("voice-1").release("voice-1")
        assertEquals(ChatVoiceInputPhase.SENDING, state.phase)
        // Nothing has been produced yet: release alone must never hand text to the composer.
        assertNull(state.transcriptUnderstood())
    }

    @Test
    fun aStaleReleaseCannotStopANewerSession() {
        val state = ChatVoiceInputState().begin("voice-2")
        assertEquals(ChatVoiceInputPhase.LISTENING, state.phase)
        assertEquals(ChatVoiceInputPhase.LISTENING, state.release("voice-1").phase)
    }

    @Test
    fun finalTextBecomesTheTranscriptThenClears() {
        val state = ChatVoiceInputState().begin("voice-1").release("voice-1").onFinal("voice-1", " 帮我写一封邮件 ")
        assertEquals(ChatVoiceInputPhase.IDLE, state.phase)
        assertEquals("", state.inputId)
        assertEquals("帮我写一封邮件", state.transcriptUnderstood())
        // Consuming it once is what stops a recomposition from inserting it twice.
        assertEquals("", state.consumeTranscript().transcriptUnderstood().orEmpty())
    }

    @Test
    fun blankFinalProducesNothingToInsert() {
        val state = ChatVoiceInputState().begin("voice-1").onFinal("voice-1", "   ")
        assertNull(state.transcriptUnderstood())
    }

    @Test
    fun aFinalAfterCancelCannotResurrectTheSession() {
        val cancelled = ChatVoiceInputState().begin("voice-1").slideToCancel("voice-1")
        assertEquals(ChatVoiceInputPhase.CANCELLED, cancelled.phase)
        val late = cancelled.onFinal("voice-1", "迟到的文本")
        assertNull(late.transcriptUnderstood())
        assertEquals(ChatVoiceInputPhase.CANCELLED, late.phase)
    }

    // ---- slide up to cancel -----------------------------------------------------------------

    @Test
    fun slideUpDropsTheSessionAndItsWords() {
        val state = ChatVoiceInputState().begin("voice-1").onPartial("voice-1", "你好").slideToCancel("voice-1")
        assertEquals(ChatVoiceInputPhase.CANCELLED, state.phase)
        assertEquals("", state.partialText)
        assertEquals("", state.inputId)
        assertNull(state.transcriptUnderstood())
        // And the control can start again afterwards.
        assertEquals(ChatVoiceInputPhase.LISTENING, state.consumeTranscript().begin("voice-2").phase)
    }

    @Test
    fun slideCancelOnlyAppliesToTheLiveSession() {
        val state = ChatVoiceInputState().begin("voice-2")
        // 别的会话的滑动手势不能取消当前会话。
        assertEquals(ChatVoiceInputPhase.LISTENING, state.slideToCancel("voice-1").phase)
        // 从未开始过的状态不因一次滑动变成"正在监听"：滑到取消只在活会话里成立。
        assertEquals(ChatVoiceInputPhase.IDLE, ChatVoiceInputState().slideToCancel("voice-1").phase)
    }

    // ---- notices ----------------------------------------------------------------------------

    @Test
    fun aRefusedStartShowsOneReasonAndTheNextSessionClearsIt() {
        val refused = ChatVoiceInputState().startRefused(ChatVoiceInputNotice.PERMISSION_REQUIRED)
        assertEquals(ChatVoiceInputPhase.IDLE, refused.phase)
        assertEquals(ChatVoiceInputNotice.PERMISSION_REQUIRED, refused.notice)
        val retried = refused.begin("voice-2")
        assertEquals(ChatVoiceInputPhase.LISTENING, retried.phase)
        assertNull(retried.notice)
        assertNull(refused.dismissNotice().notice)
    }

    @Test
    fun aFailureEndsTheSessionWithTheReason() {
        val failed = ChatVoiceInputState().begin("voice-1").failed(ChatVoiceInputNotice.NO_SPEECH)
        assertEquals(ChatVoiceInputPhase.IDLE, failed.phase)
        assertEquals("", failed.inputId)
        assertEquals(ChatVoiceInputNotice.NO_SPEECH, failed.notice)
    }

    // ---- activity recreation ----------------------------------------------------------------

    @Test
    fun aLiveSessionDoesNotSurviveRecreation() {
        // No recognizer outlives the activity: restoring LISTENING would paint a session that does
        // not exist, and its partial must not be inserted on the user's behalf.
        val restored = ChatVoiceInputState()
            .begin("voice-1")
            .onPartial("voice-1", "半句话")
            .afterRestore()
        assertEquals(ChatVoiceInputPhase.IDLE, restored.phase)
        assertEquals("", restored.partialText)
        assertEquals(ChatVoiceInputNotice.INTERRUPTED, restored.notice)
        assertNull(restored.transcriptUnderstood())
    }

    @Test
    fun settledPhasesSurviveRecreation() {
        assertEquals(ChatVoiceInputPhase.IDLE, ChatVoiceInputState().afterRestore().phase)
        val cancelled = ChatVoiceInputState(phase = ChatVoiceInputPhase.CANCELLED)
        assertEquals(ChatVoiceInputPhase.CANCELLED, cancelled.afterRestore().phase)
    }

    @Test
    fun theSavedFormRoundTripsSettledStates() {
        val idle = ChatVoiceInputState(notice = ChatVoiceInputNotice.BUSY)
        val roundTrip = chatVoiceInputStateOf(chatVoiceInputSavedForm(idle))
        assertEquals(idle.phase, roundTrip.phase)
        assertEquals(ChatVoiceInputNotice.BUSY, roundTrip.notice)

        val cancelled = ChatVoiceInputState(phase = ChatVoiceInputPhase.CANCELLED)
        assertEquals(ChatVoiceInputPhase.CANCELLED, chatVoiceInputStateOf(chatVoiceInputSavedForm(cancelled)).phase)
    }

    @Test
    fun theSavedFormNormalisesALiveSessionOnRestore() {
        val listening = ChatVoiceInputState().begin("voice-1").onPartial("voice-1", "半句话")
        val restored = chatVoiceInputStateOf(chatVoiceInputSavedForm(listening))
        assertEquals(ChatVoiceInputPhase.IDLE, restored.phase)
        assertEquals(ChatVoiceInputNotice.INTERRUPTED, restored.notice)
    }

    @Test
    fun anUnknownSavedNoticeRestoresToNoNotice() {
        val restored = chatVoiceInputStateOf(listOf("IDLE", "", "", "NOT_A_REAL_NOTICE"))
        assertNull(restored.notice)
        assertEquals(ChatVoiceInputPhase.IDLE, restored.phase)
    }

    // ---- insertion --------------------------------------------------------------------------

    @Test
    fun aTranscriptFillsAnEmptyDraft() {
        assertEquals("帮我写一封信", insertVoiceTranscript("", " 帮我写一封信 "))
        assertEquals("帮我写一封信", insertVoiceTranscript("   ", "帮我写一封信"))
    }

    @Test
    fun aTranscriptExtendsAnExistingDraftWithOneSpace() {
        assertEquals("写周报 发给团队", insertVoiceTranscript("写周报", "发给团队"))
        // A draft that already ends in whitespace must not gain a second separator.
        assertEquals("写周报 发给团队", insertVoiceTranscript("写周报 ", "发给团队"))
    }

    @Test
    fun blankSpeechNeverRewritesTheDraft() {
        assertEquals("已经打好的字", insertVoiceTranscript("已经打好的字", "   "))
        assertEquals("", insertVoiceTranscript("", ""))
    }
}
