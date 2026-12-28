package com.muyuchat.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.chat.agent.surface.ChatAgentQueuedInterjectionUi

internal const val MAX_QUEUED_INTERJECTION_CHARS: Int = 2_000

/** Only entries still in `QUEUED` may be edited or withdrawn; `CLAIMED` entries are in-flight. */
internal fun canMutateQueuedInterjection(statusToken: String): Boolean = statusToken == "QUEUED"

/** Pure client-side validation matching runtime limits before invoking owner commands. */
internal fun validateQueuedInterjectionEdit(raw: String): QueuedInterjectionEditValidation {
    val trimmed = raw.trim()
    return when {
        trimmed.isEmpty() -> QueuedInterjectionEditValidation.Blank
        trimmed.length > MAX_QUEUED_INTERJECTION_CHARS -> QueuedInterjectionEditValidation.TooLong
        else -> QueuedInterjectionEditValidation.Valid(trimmed)
    }
}

internal sealed interface QueuedInterjectionEditValidation {
    data class Valid(val text: String) : QueuedInterjectionEditValidation
    data object Blank : QueuedInterjectionEditValidation
    data object TooLong : QueuedInterjectionEditValidation
}

/**
 * Displays queued/claimed user interjections inside [AgentLiveRunCard] with inline Edit and
 * Withdraw controls (`D06` / `ISS-V3-01`). Renders nothing when [entries] is empty.
 */
@Composable
internal fun AgentLiveRunQueuedInterjectionsSection(
    runId: String,
    expectedRunRevision: Long,
    entries: List<ChatAgentQueuedInterjectionUi>,
    onEdit: ((runId: String, expectedRunRevision: Long, interjectionId: String, text: String, onResult: (String?) -> Unit) -> Unit)?,
    onRetract: ((runId: String, expectedRunRevision: Long, interjectionId: String, onResult: (String?) -> Unit) -> Unit)?,
) {
    if (entries.isEmpty()) return
    val accent = MaterialTheme.colorScheme.primary
    val containerShape = RoundedCornerShape(14.dp)
    var editingId by remember(runId) { mutableStateOf<String?>(null) }
    var draftText by remember(runId) { mutableStateOf("") }
    var busyId by remember(runId) { mutableStateOf<String?>(null) }
    var errorText by remember(runId) { mutableStateOf<String?>(null) }
    val blankError = stringResource(R.string.agent_live_run_card_queued_blank_error)
    val tooLongError = stringResource(
        R.string.agent_live_run_card_queued_too_long_error,
        MAX_QUEUED_INTERJECTION_CHARS
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f), containerShape)
            .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), containerShape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = stringResource(R.string.agent_live_run_card_queued_title, entries.size),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        entries.forEach { entry ->
            val mutable = canMutateQueuedInterjection(entry.statusToken)
            val isEditing = editingId == entry.interjectionId
            val isBusy = busyId == entry.interjectionId
            if (isEditing && mutable) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = {
                            draftText = it
                            errorText = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isBusy,
                        singleLine = false,
                        maxLines = 4,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.agent_live_run_card_queued_edit_placeholder),
                                style = MaterialTheme.typography.bodySmall
                            )
                        },
                        textStyle = MaterialTheme.typography.bodySmall
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        QueuedActionPill(
                            label = stringResource(R.string.agent_live_run_card_queued_cancel),
                            backgroundColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                            textColor = MaterialTheme.colorScheme.onSurface,
                            enabled = !isBusy,
                            onClick = {
                                editingId = null
                                errorText = null
                            }
                        )
                        QueuedActionPill(
                            label = stringResource(R.string.agent_live_run_card_queued_save),
                            backgroundColor = accent.copy(alpha = 0.14f),
                            textColor = accent,
                            enabled = !isBusy && onEdit != null,
                            onClick = {
                                when (val v = validateQueuedInterjectionEdit(draftText)) {
                                    QueuedInterjectionEditValidation.Blank -> errorText = blankError
                                    QueuedInterjectionEditValidation.TooLong -> errorText = tooLongError
                                    is QueuedInterjectionEditValidation.Valid -> {
                                        busyId = entry.interjectionId
                                        errorText = null
                                        onEdit?.invoke(
                                            runId,
                                            expectedRunRevision,
                                            entry.interjectionId,
                                            v.text
                                        ) { err ->
                                            busyId = null
                                            if (err == null) {
                                                editingId = null
                                            } else {
                                                errorText = err
                                            }
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = entry.text,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!mutable) {
                        Text(
                            text = stringResource(R.string.agent_live_run_card_steering_claimed),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        if (onEdit != null) {
                            QueuedActionPill(
                                label = stringResource(R.string.agent_live_run_card_queued_edit),
                                backgroundColor = accent.copy(alpha = 0.12f),
                                textColor = accent,
                                enabled = !isBusy,
                                onClick = {
                                    editingId = entry.interjectionId
                                    draftText = entry.text
                                    errorText = null
                                }
                            )
                        }
                        if (onRetract != null) {
                            QueuedActionPill(
                                label = stringResource(R.string.agent_live_run_card_queued_retract),
                                backgroundColor = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                                textColor = MaterialTheme.colorScheme.error,
                                enabled = !isBusy,
                                onClick = {
                                    busyId = entry.interjectionId
                                    errorText = null
                                    onRetract.invoke(
                                        runId,
                                        expectedRunRevision,
                                        entry.interjectionId
                                    ) { err ->
                                        busyId = null
                                        if (err != null) {
                                            errorText = err
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
        errorText?.takeIf { it.isNotBlank() }?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun QueuedActionPill(
    label: String,
    backgroundColor: Color,
    textColor: Color,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val pillShape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics {
                role = Role.Button
                if (!enabled) disabled()
            }
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            modifier = Modifier
                .background(backgroundColor, pillShape)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            fontWeight = FontWeight.Medium,
            color = if (enabled) textColor else textColor.copy(alpha = 0.45f),
            maxLines = 1
        )
    }
}
