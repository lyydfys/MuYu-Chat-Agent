package com.muyuchat.mca

import android.app.Application
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.Role
import com.muyuchat.feature.chat.ChatMessageIdentity
import java.util.UUID
import kotlinx.coroutines.Job

/**
 * Owns the "continue the previous answer" admission/persistence transaction.
 *
 * A continuation is not a regeneration: the last assistant turn stays in place, the request ends
 * with that partial text, and the streamed tokens are appended to it by the chat stream
 * accumulator. That is exactly what a Tavern preset's Continue action does, and unlike regenerate
 * it never throws away text the user already paid for.
 *
 * Admission is deliberately identical to [regenerateConversationResponseFor] so the two actions
 * can never interleave: one writer, one in-flight generation, one persisted mutation.
 */
internal fun continueConversationResponseFor(
    application: Application,
    store: UiStateWriter<ConversationRegenerationFields>,
    target: ChatMessageIdentity?,
    rejectWhileConversationMutationInProgress: () -> Boolean,
    discardPendingAssistantOutput: () -> Unit,
    reserveGeneration: () -> UiGenerationReservation?,
    cancelPendingReservation: (UiGenerationReservation) -> Unit,
    persistMutation: (List<ChatSessionRecord>, ConversationMutationRollbackState, () -> Unit, () -> Unit) -> Job,
    startGeneration: (List<ChatMessage>, UiGenerationReservation) -> Boolean,
) {
    val state = store.current
    if (rejectWhileConversationMutationInProgress()) return
    if (!state.canWriteToActiveAssistantSession()) return
    if (state.isGenerating) return
    // Continue only applies to the newest turn. An older answer has newer context after it, so
    // appending to it would rewrite history the user has already replied to.
    val last = state.messages.lastOrNull()
    if (last == null || last.role != Role.ASSISTANT) return
    if (target != null) {
        val targetIndex = target.resolveIndex(state.messages, state.activeChatSessionId)
        if (targetIndex == null || targetIndex != state.messages.lastIndex) return
    }
    val rollback = state.conversationMutationRollbackState()
    discardPendingAssistantOutput()
    // The partial answer is the placeholder the stream accumulator appends to; it must not be
    // touched here. Only the generation flags change.
    val kept = state.messages
    val reservation = reserveGeneration() ?: return
    val preparationLease = McaGenerationForegroundService.acquire(application, McaGenerationForegroundService.KIND_CHAT)
    val candidateSessionId = state.activeChatSessionId ?: UUID.randomUUID().toString()
    val occurredAt = System.currentTimeMillis()
    val sessionsToPersist = store.updateWithResult { fields ->
        val sessionId = fields.activeChatSessionId ?: candidateSessionId
        val sessions = fields.chatSessions.upsertSessionFor(
            state = fields.snapshot,
            occurredAt = occurredAt,
            sessionId = sessionId,
            messages = kept,
            assistantId = fields.selectedAssistantId,
            modelMode = fields.selectedChatBackend.bindingValue(),
            modelId = fields.snapshot.currentChatModelId(),
        )
        fields.copy(
            messages = kept,
            activeChatSessionId = sessionId,
            chatSessions = sessions,
            isGenerating = true,
            generationPhase = null,
            generationTokenProgress = null,
            generationStats = null,
            promptContextUsage = null,
            statusMessage = "正在继续生成上一条回答...",
        ) to sessions
    }
    val persistenceJob = persistMutation(
        sessionsToPersist,
        rollback,
        // The request keeps the partial assistant turn as its trailing prefill.
        { startGeneration(kept, reservation) },
        { cancelPendingReservation(reservation) },
    )
    persistenceJob.invokeOnCompletion {
        cancelPendingReservation(reservation)
        McaGenerationForegroundService.release(application, preparationLease)
    }
}
