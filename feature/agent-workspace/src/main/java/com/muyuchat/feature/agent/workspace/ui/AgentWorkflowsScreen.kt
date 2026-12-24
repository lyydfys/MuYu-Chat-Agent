package com.muyuchat.feature.agent.workspace.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.muyuchat.core.designsystem.McaIcons
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.feature.agent.workspace.AgentWorkflowDraftUi
import com.muyuchat.feature.agent.workspace.AgentWorkflowLaunchUiState
import com.muyuchat.feature.agent.workspace.AgentWorkflowOperationKind
import com.muyuchat.feature.agent.workspace.AgentWorkflowRecipeUi
import com.muyuchat.feature.agent.workspace.AgentWorkflowScheduleUiState
import com.muyuchat.feature.agent.workspace.AgentWorkflowsUiState
import com.muyuchat.feature.agent.workspace.AgentWorkspaceActions
import com.muyuchat.feature.agent.workspace.R

/**
 * Workflow recipe list with an explicit, separate schedule entry.
 *
 * Manual launch stays manual: one create dialog and one preview/create action over the existing
 * task/run owner. A plan is only authored inside [WorkflowScheduleDialog], one recipe at a time;
 * saving asks the host to persist it and install the platform wake. The page never computes a
 * next-run instant, never installs a wake and never starts a run from a schedule.
 */
@Composable
internal fun AgentWorkflowsScreen(
    state: AgentWorkflowsUiState,
    launch: AgentWorkflowLaunchUiState,
    schedule: AgentWorkflowScheduleUiState,
    actions: AgentWorkspaceActions,
    modifier: Modifier = Modifier,
    embeddedInSettingsHost: Boolean = false
) {
    val titleText = stringResource(R.string.agent_workflows_screen_title)
    val backDescription = stringResource(R.string.agent_workflows_screen_back_description)
    val creatingLabel = stringResource(R.string.agent_workflows_screen_creating)
    val recipesHeader = stringResource(R.string.agent_workflows_screen_recipes_header)
    val recipesTrailing = stringResource(
        R.string.agent_workflows_screen_recipes_trailing,
        state.recipes.size
    )
    val createLabel = stringResource(R.string.agent_workflows_screen_action_create)
    val openRunLabel = stringResource(R.string.agent_workflows_screen_action_open_run)
    val loadingLabel = stringResource(R.string.agent_workflows_screen_loading)
    val emptyTitle = stringResource(R.string.agent_workflows_screen_empty_title)
    val emptyBody = stringResource(R.string.agent_workflows_screen_empty_body)
    val scopeNote = stringResource(R.string.agent_workflows_screen_note)

    AgentSettingsScaffold(
        title = titleText,
        listTestTag = "agent.workflows",
        backDescription = backDescription,
        onBack = actions.settings.onCloseWorkflows,
        onRefresh = actions.settings.onRefreshWorkflows,
        refreshEnabled = state.canRefresh,
        modifier = modifier,
        embeddedInSettingsHost = embeddedInSettingsHost
    ) {
        val notice = state.notice
        if (notice != null) {
            item("workflows.notice") {
                AgentInlineBanner(
                    message = notice,
                    onDismiss = actions.settings.onDismissWorkflowStatus
                )
            }
        }
        val error = state.error
        if (error != null && state.createDraft == null) {
            item("workflows.error") {
                AgentInlineBanner(
                    message = error.message,
                    isError = true,
                    onDismiss = actions.settings.onDismissWorkflowStatus
                )
            }
        }
        if (state.busy == AgentWorkflowOperationKind.CREATING) {
            item("workflows.creating") { AgentStaticLoading(creatingLabel) }
        }

        item("workflows.header") {
            AgentSectionHeader(
                title = recipesHeader,
                trailing = recipesTrailing
            )
        }

        item("workflows.actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                McaButton(
                    style = McaButtonStyle.Primary,
                    shape = ButtonDefaults.shape,
                    onClick = actions.settings.onOpenWorkflowCreate,
                    enabled = state.canOpenCreate,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("workflows.create")
                ) {
                    Text(createLabel)
                }
                McaButton(
                    style = McaButtonStyle.Outlined,
                    shape = ButtonDefaults.outlinedShape,
                    onClick = actions.settings.onOpenWorkflowRun,
                    enabled = state.recipes.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("workflows.openRun")
                ) {
                    Text(openRunLabel)
                }
            }
        }

        when {
            state.loading && state.recipes.isEmpty() -> item("workflows.loading") {
                AgentStaticLoading(loadingLabel)
            }

            state.empty -> item("workflows.empty") {
                AgentSettingsEmptyState(
                    title = emptyTitle,
                    body = emptyBody,
                    icon = McaIcons.AccountTree
                )
            }

            else -> items(state.recipes, key = { it.recipeId }) { recipe ->
                WorkflowRecipeRow(
                    recipe = recipe,
                    selected = launch.selectedRecipeId == recipe.recipeId,
                    onClick = { actions.settings.onSelectWorkflow(recipe.recipeId) },
                    onOpenSchedule = {
                        actions.settings.onOpenWorkflowSchedule(recipe.recipeId, recipe.name)
                    }
                )
            }
        }

        item("workflows.launch") {
            AgentWorkflowLaunchSection(
                launch = launch,
                actions = actions,
                modifier = Modifier.padding(top = 8.dp, bottom = 8.dp)
            )
        }

        item("workflows.note") {
            AgentSettingsNote(text = scopeNote)
        }
    }

    WorkflowScheduleDialog(state = schedule, actions = actions)

    state.createDraft?.let { draft ->
        WorkflowCreateDialog(
            draft = draft,
            busy = state.busy == AgentWorkflowOperationKind.CREATING,
            enabled = state.canSubmitCreate,
            onNameChange = actions.settings.onWorkflowNameChange,
            onGoalChange = actions.settings.onWorkflowGoalChange,
            onSubmit = actions.settings.onSubmitWorkflowCreate,
            onDismiss = actions.settings.onDismissWorkflowCreate
        )
    }
}

@Composable
private fun WorkflowRecipeRow(
    recipe: AgentWorkflowRecipeUi,
    selected: Boolean,
    onClick: () -> Unit,
    onOpenSchedule: () -> Unit
) {
    val selectDescription = stringResource(
        R.string.agent_workflows_screen_select_recipe_a11y,
        recipe.name
    )
    val stateLabel = if (selected) {
        stringResource(R.string.agent_workflows_screen_state_selected)
    } else {
        stringResource(R.string.agent_workflows_screen_state_preview)
    }
    val scheduleLabel = stringResource(R.string.agent_workflows_screen_action_schedule)
    val updatedLabel = recipe.updatedLabel
    val updatedSuffix = if (updatedLabel != null) {
        stringResource(R.string.agent_workflows_screen_meta_updated, updatedLabel)
    } else {
        null
    }

    AgentSettingsCard(
        modifier = Modifier
            .testTag("workflows.item.${recipe.recipeId}")
            .clickable(onClickLabel = selectDescription, onClick = onClick),
        highlighted = selected
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = recipe.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = recipeMeta(recipe, updatedSuffix),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (recipe.goalTemplatePreview.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = recipe.goalTemplatePreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                AgentTag(text = stateLabel)
                Spacer(Modifier.height(4.dp))
                McaButton(
                    style = McaButtonStyle.Text,
                    shape = ButtonDefaults.textShape,
                    onClick = onOpenSchedule,
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .testTag("workflows.schedule.open.${recipe.recipeId}")
                ) {
                    Text(scheduleLabel)
                }
            }
        }
    }
}

/**
 * Manual / version / update labels of one recipe row.
 *
 * Pure on purpose: the localized update prefix is resolved by the caller in its composable scope
 * and passed in as [updatedSuffix], because stringResource cannot be called here.
 */
private fun recipeMeta(recipe: AgentWorkflowRecipeUi, updatedSuffix: String?): String = buildString {
    append(recipe.manualLabel).append(" · ").append(recipe.versionLabel)
    if (updatedSuffix != null) {
        append(" · ").append(updatedSuffix)
    }
}

@Composable
private fun WorkflowCreateDialog(
    draft: AgentWorkflowDraftUi,
    busy: Boolean,
    enabled: Boolean,
    onNameChange: (String) -> Unit,
    onGoalChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit
) {
    val dialogTitle = stringResource(R.string.agent_workflows_screen_create_dialog_title)
    val dialogBody = stringResource(R.string.agent_workflows_screen_create_dialog_body)
    val nameLabel = stringResource(R.string.agent_workflows_screen_label_recipe_name)
    val goalLabel = stringResource(R.string.agent_workflows_screen_label_task_goal)
    val cancelLabel = stringResource(R.string.agent_workflows_screen_action_cancel)
    val confirmLabel = if (busy) {
        stringResource(R.string.agent_workflows_screen_busy_creating)
    } else {
        stringResource(R.string.agent_workflows_screen_action_create_confirm)
    }

    McaDialog(
        modifier = Modifier.testTag("workflows.dialog"),
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(dialogTitle) },
        text = {
            Column {
                Text(
                    text = dialogBody,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                McaTextField(
                    value = draft.name,
                    onValueChange = onNameChange,
                    label = { Text(nameLabel) },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("workflows.name")
                )
                Spacer(Modifier.height(8.dp))
                McaTextField(
                    value = draft.goalTemplate,
                    onValueChange = onGoalChange,
                    label = { Text(goalLabel) },
                    minLines = 3,
                    maxLines = 6,
                    enabled = !busy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("workflows.goal")
                )
                val validation = draft.validationMessage
                if (validation != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = validation,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("workflows.dialog.error")
                    )
                }
            }
        },
        dismissButton = {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = onDismiss,
                enabled = !busy,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("workflows.cancel")
            ) {
                Text(cancelLabel)
            }
        },
        confirmButton = {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = onSubmit,
                enabled = enabled,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("workflows.submit")
            ) {
                Text(confirmLabel)
            }
        }
    )
}
