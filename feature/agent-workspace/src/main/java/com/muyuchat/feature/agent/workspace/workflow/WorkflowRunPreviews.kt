package com.muyuchat.feature.agent.workspace.workflow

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
 * Fixed-state previews for the workflow run surface.
 *
 * Previews are compile-time documentation only; device screenshots, TalkBack, IME and large-font
 * evidence stays NOT_RUN until a real device pass.
 *
 * The fixture builders are composable because every visible label reads its text from
 * `values/strings_agentw_workflow_run_previews.xml` (English in `values-en/`), and `stringResource`
 * needs a composition. Identifiers and codes (definition ids, run ids, version labels, error codes)
 * stay in code as arguments, and the clock literal stays locale-neutral. `@Preview(name = …)` is a
 * compile-time constant and cannot read a resource, so preview names are stable ASCII identifiers
 * for the IDE preview panel, never localised copy.
 */

@Composable
private fun previewDefinitions(): List<WorkflowRunDefinitionUi> = listOf(
    WorkflowRunDefinitionUi(
        definitionId = "recipe-weekly-review",
        displayName = stringResource(R.string.workflow_run_previews_definition_weekly_review_name),
        version = 3L,
        versionLabel = "v3",
        goalPreview = stringResource(R.string.workflow_run_previews_definition_weekly_review_goal),
        updatedLabel = stringResource(
            R.string.workflow_run_previews_definition_weekly_review_updated
        )
    ),
    WorkflowRunDefinitionUi(
        definitionId = "recipe-brief",
        displayName = stringResource(R.string.workflow_run_previews_definition_brief_name),
        version = 1L,
        versionLabel = "v1",
        goalPreview = stringResource(R.string.workflow_run_previews_definition_brief_goal),
        updatedLabel = null
    )
)

@Composable
private fun previewHistory(): List<WorkflowRunHistoryRowUi> {
    val completed = stringResource(R.string.workflow_run_previews_status_completed)
    val failed = stringResource(R.string.workflow_run_previews_status_failed)
    val manual = stringResource(R.string.workflow_run_previews_trigger_manual)
    return listOf(
        WorkflowRunHistoryRowUi(
            runId = "wfrun-2f4c9a1b",
            status = WorkflowRunStatus.COMPLETED,
            statusLabel = completed,
            triggerLabel = manual,
            trigger = WorkflowRunTrigger.MANUAL,
            timeLabel = stringResource(R.string.workflow_run_previews_time_two_minutes_ago),
            detailLabel = "recipe-weekly-review · v3"
        ),
        WorkflowRunHistoryRowUi(
            runId = "wfrun-8d3e0c77",
            status = WorkflowRunStatus.FAILED,
            statusLabel = failed,
            triggerLabel = manual,
            trigger = WorkflowRunTrigger.MANUAL,
            timeLabel = stringResource(R.string.workflow_run_previews_time_one_hour_ago),
            detailLabel = "recipe-brief · v1",
            errorCode = "WF_TOOL_NOT_REGISTERED"
        )
    )
}

@Composable
private fun loadedState(): WorkflowRunState = WorkflowRunState(
    definitions = previewDefinitions(),
    selectedDefinitionId = "recipe-weekly-review",
    history = previewHistory(),
    receipt = WorkflowRunReceiptUi(
        status = WorkflowRunReceiptStatus.COMPLETED,
        statusLabel = stringResource(R.string.workflow_run_previews_status_completed),
        runId = "wfrun-2f4c9a1b",
        finishedLabel = stringResource(R.string.workflow_run_previews_time_two_minutes_ago)
    ),
    lastRefreshLabel = "10:24"
)

@Preview(name = "workflow-run/loaded", showBackground = true, widthDp = 400, heightDp = 900)
@Composable
private fun WorkflowRunLoadedPreview() {
    McaTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            WorkflowRunScreen(state = loadedState(), actions = WorkflowRunActions())
        }
    }
}

@Preview(name = "workflow-run/empty", showBackground = true, widthDp = 400, heightDp = 700)
@Composable
private fun WorkflowRunEmptyPreview() {
    McaTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            WorkflowRunScreen(state = WorkflowRunState(), actions = WorkflowRunActions())
        }
    }
}

@Preview(name = "workflow-run/running", showBackground = true, widthDp = 400, heightDp = 800)
@Composable
private fun WorkflowRunRunningPreview() {
    McaTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            WorkflowRunScreen(
                state = loadedState().copy(
                    running = true,
                    receipt = null,
                    history = previewHistory().take(1)
                ),
                actions = WorkflowRunActions()
            )
        }
    }
}

@Preview(
    name = "workflow-run/error-replay",
    showBackground = true,
    widthDp = 400,
    heightDp = 900
)
@Composable
private fun WorkflowRunErrorPreview() {
    McaTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            WorkflowRunScreen(
                state = loadedState().copy(
                    actionError = WorkflowRunStateHolder.RUN_FAILED,
                    receipt = WorkflowRunReceiptUi(
                        status = WorkflowRunReceiptStatus.REJECTED,
                        statusLabel = stringResource(R.string.workflow_run_previews_status_rejected),
                        runId = null,
                        errorCode = "WF_VERSION_NOT_FOUND",
                        safeMessage = stringResource(
                            R.string.workflow_run_previews_receipt_version_not_found
                        ),
                        finishedLabel = stringResource(R.string.workflow_run_previews_time_just_now),
                        replay = true
                    )
                ),
                actions = WorkflowRunActions()
            )
        }
    }
}
