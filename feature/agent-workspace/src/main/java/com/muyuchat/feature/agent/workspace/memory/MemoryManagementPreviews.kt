package com.muyuchat.feature.agent.workspace.memory

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.muyuchat.core.designsystem.McaTheme
import com.muyuchat.feature.agent.workspace.R

/**
 * Fixed-state previews for the memory management surface.
 *
 * Previews are compile-time documentation only; they are not the device visual review. Screenshot,
 * TalkBack, IME and large-font evidence stays NOT_RUN until a real device pass.
 *
 * The fixture builders are composable because every visible label reads its text from
 * `values/strings_agentw_memory_management_previews.xml` (English in `values-en/`), and
 * `stringResource` needs a composition. Identifiers and codes (space ids, item ids, candidate ids,
 * rule id, model name, error code) stay in code as arguments, and the clock literal stays
 * locale-neutral.
 *
 * Preview panel labels are derived from the composable function names, not from a `name` argument:
 * `@Preview` takes compile-time constants only, so a name argument can never read a string resource
 * and any wording written there would be copy that no `values`/`values-en` catalog can translate.
 * Function names are ASCII identifiers, so the label stays language-independent by construction.
 */

@Composable
private fun previewSpaces(): List<MemorySpaceRowUi> {
    val localOnly = stringResource(R.string.memory_management_previews_egress_local_only)
    return listOf(
        MemorySpaceRowUi(
            spaceId = "space-preferences",
            displayName = stringResource(R.string.memory_management_previews_space_preferences_name),
            description = "",
            itemCount = 3,
            itemsLabel = stringResource(R.string.memory_management_previews_space_items_count, 3),
            egressLabel = localOnly,
            updatedLabel = "10:24"
        ),
        MemorySpaceRowUi(
            spaceId = "space-projects",
            displayName = stringResource(R.string.memory_management_previews_space_projects_name),
            description = stringResource(R.string.memory_management_previews_space_projects_description),
            itemCount = 12,
            itemsLabel = stringResource(R.string.memory_management_previews_space_items_count, 12),
            egressLabel = localOnly,
            updatedLabel = null
        )
    )
}

@Composable
private fun previewItems(): List<MemoryItemRowUi> {
    val meeting = stringResource(R.string.memory_management_previews_item_meeting_title)
    val tea = stringResource(R.string.memory_management_previews_item_tea_text)
    val revokedTitle = stringResource(R.string.memory_management_previews_item_revoked_title)
    return listOf(
        MemoryItemRowUi(
            spaceId = "space-preferences",
            itemId = "memory-1",
            title = meeting,
            excerpt = meeting,
            revision = 2L,
            sourceLabel = stringResource(R.string.memory_management_previews_source_auto_extracted),
        sourceKind = "USER_TEXT",
                updatedLabel = stringResource(R.string.memory_management_previews_updated_two_minutes_ago),
            revoked = false,
            hasSourceRef = true
        ),
        MemoryItemRowUi(
            spaceId = "space-preferences",
            itemId = "memory-2",
            title = tea,
            excerpt = tea,
            revision = 1L,
            sourceLabel = stringResource(R.string.memory_management_previews_source_manual),
        sourceKind = "USER_TEXT",
                updatedLabel = stringResource(R.string.memory_management_previews_updated_one_hour_ago),
            revoked = false,
            hasSourceRef = false
        ),
        MemoryItemRowUi(
            spaceId = "space-preferences",
            itemId = "memory-3",
            title = revokedTitle,
            excerpt = stringResource(R.string.memory_management_previews_item_revoked_excerpt),
            revision = 3L,
            sourceLabel = stringResource(R.string.memory_management_previews_source_file_import),
        sourceKind = "USER_TEXT",
                updatedLabel = stringResource(R.string.memory_management_previews_updated_three_days_ago),
            revoked = true,
            hasSourceRef = true
        )
    )
}

@Composable
private fun previewCandidates(): List<MemoryCandidateRowUi> {
    val ruleOrigin = stringResource(
        R.string.memory_management_previews_candidate_origin_rule,
        "remember_explicit"
    )
    val modelOrigin = stringResource(
        R.string.memory_management_previews_candidate_origin_model,
        "local-fake-v1"
    )
    return listOf(
        MemoryCandidateRowUi(
            candidateId = "candidate-1",
            title = stringResource(R.string.memory_management_previews_candidate_release_title),
            text = stringResource(R.string.memory_management_previews_candidate_release_text),
            confidenceLabel = stringResource(R.string.memory_management_previews_confidence_high),
        confidence = com.muyuchat.feature.agent.workspace.AgentMemoryCandidateConfidence.MEDIUM,
            originLabel = ruleOrigin,
            duplicateLabel = null
        ),
        MemoryCandidateRowUi(
            candidateId = "candidate-2",
            title = stringResource(R.string.memory_management_previews_candidate_tea_title),
            text = stringResource(R.string.memory_management_previews_item_tea_text),
            confidenceLabel = stringResource(R.string.memory_management_previews_confidence_medium),
        confidence = com.muyuchat.feature.agent.workspace.AgentMemoryCandidateConfidence.MEDIUM,
            originLabel = modelOrigin,
            duplicateLabel = stringResource(R.string.memory_management_previews_duplicate_in_space)
        )
    )
}

@Composable
private fun loadedState(
    includeRevoked: Boolean = false,
    items: List<MemoryItemRowUi> = previewItems()
): MemoryManagementState {
    val lexicalOnly =
        stringResource(R.string.memory_management_previews_semantic_label_lexical_only)
    return MemoryManagementState(
        spaces = previewSpaces(),
        selectedSpaceId = "space-preferences",
        query = "",
        includeRevoked = includeRevoked,
        items = items.filter { includeRevoked || !it.revoked },
        itemsTotal = if (includeRevoked) items.size else items.count { !it.revoked },
        hasMoreItems = true,
        candidates = previewCandidates(),
        candidatesSubmittedLabel =
            stringResource(R.string.memory_management_previews_candidates_submitted_just_now),
        semanticLabel = lexicalOnly
    )
}

private fun previewActions(): MemoryManagementActions = MemoryManagementActions()

@Preview(showBackground = true, widthDp = 400, heightDp = 900)
@Composable
private fun MemoryManagementLoadedPreview() {
    McaTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            MemoryManagementScreen(state = loadedState(), actions = previewActions())
        }
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 900)
@Composable
private fun MemoryManagementRevokedPreview() {
    McaTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            MemoryManagementScreen(
                state = loadedState(includeRevoked = true),
                actions = previewActions()
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 700)
@Composable
private fun MemoryManagementEmptyPreview() {
    val lexicalOnly =
        stringResource(R.string.memory_management_previews_semantic_label_lexical_only)
    McaTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            MemoryManagementScreen(
                state = MemoryManagementState(
                    spaces = previewSpaces(),
                    selectedSpaceId = "space-preferences",
                    items = emptyList(),
                    itemsTotal = 0,
                    semanticLabel = lexicalOnly
                ),
                actions = previewActions()
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 400, heightDp = 900)
@Composable
private fun MemoryManagementErrorEditorPreview() {
    val conflictMessage =
        stringResource(R.string.memory_management_previews_error_revision_conflict)
    val meeting = stringResource(R.string.memory_management_previews_item_meeting_title)
    val meetingBody = stringResource(R.string.memory_management_previews_editor_meeting_body)
    McaTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            MemoryManagementScreen(
                state = loadedState().copy(
                    actionError = MemoryManagementErrorUi(
                        code = "MEMORY_REVISION_CONFLICT",
                        message = conflictMessage
                    ),
                    editor = MemoryEditorUi(
                        itemId = "memory-1",
                        title = meeting,
                        text = meetingBody,
                        expectedRevision = 2L,
                        loading = false
                    )
                ),
                actions = previewActions()
            )
        }
    }
}
