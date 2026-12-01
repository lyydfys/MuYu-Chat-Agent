package com.muyuchat.feature.agent.workspace.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaDialog
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.feature.agent.workspace.AgentWorkflowScheduleDraftUi
import com.muyuchat.feature.agent.workspace.AgentWorkflowScheduleKind
import com.muyuchat.feature.agent.workspace.AgentWorkflowScheduleUi
import com.muyuchat.feature.agent.workspace.AgentWorkflowScheduleUiState
import com.muyuchat.feature.agent.workspace.AgentWorkflowWeekday
import com.muyuchat.feature.agent.workspace.AgentWorkspaceActions
import com.muyuchat.feature.agent.workspace.R

/**
 * The one schedule dialog: create, edit, enable/disable and delete a plan for a pinned recipe
 * version. Copy never promises an exact run time; the platform may delay a wake and the host's
 * at-most-once claim stays authoritative.
 */
@Composable
internal fun WorkflowScheduleDialog(
    state: AgentWorkflowScheduleUiState,
    actions: AgentWorkspaceActions
) {
    if (!state.visible) return
    val settings = actions.settings
    val recipeName = state.recipeName
    val dialogTitle = if (recipeName != null) {
        stringResource(R.string.agent_workflow_schedule_dialog_title_with_recipe, recipeName)
    } else {
        stringResource(R.string.agent_workflow_schedule_dialog_title)
    }
    val loadingLabel = stringResource(R.string.agent_workflow_schedule_dialog_loading)
    val unavailableLabel = stringResource(R.string.agent_workflow_schedule_dialog_unavailable)
    val retryLabel = stringResource(R.string.agent_workflow_schedule_dialog_retry)
    val deleteLabel = stringResource(R.string.agent_workflow_schedule_dialog_delete)
    val closeLabel = stringResource(R.string.agent_workflow_schedule_dialog_close)
    val submitLabel = if (state.busy) {
        stringResource(R.string.agent_workflow_schedule_dialog_saving)
    } else {
        stringResource(R.string.agent_workflow_schedule_dialog_save)
    }
    McaDialog(
        modifier = Modifier.testTag("workflows.schedule.dialog"),
        onDismissRequest = { if (!state.busy) settings.onCloseWorkflowSchedule() },
        title = {
            Text(
                text = dialogTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                val schedule = state.schedule
                if (schedule != null) {
                    // Host-projected summary (shared non-composable helper in
                    // AgentWorkflowScheduleContracts.kt, outside this file's write set).
                    Text(
                        // 三段（计划 / 时区 / 状态）都走资源；拼接顺序也在资源里。
            text = com.muyuchat.feature.agent.workspace.ui.agentWorkflowScheduleSummary(
                schedule = schedule,
                intervalFallback = 60,
                timeFallback = "08:00"
            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("workflows.schedule.current")
                    )
                    val lastDelivered = schedule.lastDeliveredLabel
                    if (lastDelivered != null) {
                        Text(
                            text = stringResource(
                                R.string.agent_workflow_schedule_dialog_last_triggered,
                                lastDelivered
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(
                            R.string.agent_workflow_schedule_dialog_pinned_version,
                            schedule.definitionVersion
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    SchedulePreviewSection(schedule)
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(8.dp))
                }

                val draft = state.draft
                when {
                    state.loading -> Text(
                        text = loadingLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    draft == null -> Column {
                        Text(
                            text = state.error?.message ?: unavailableLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(8.dp))
                        McaButton(
                            style = McaButtonStyle.Outlined,
                            shape = ButtonDefaults.outlinedShape,
                            onClick = settings.onRetryWorkflowSchedule,
                            enabled = state.canRetry,
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .testTag("workflows.schedule.retry")
                        ) {
                            Text(retryLabel)
                        }
                    }

                    else -> ScheduleDraftFields(
                        draft = draft,
                        enabled = !state.busy,
                        actions = actions
                    )
                }

                val notice = state.notice
                if (notice != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                val error = state.error
                if (error != null && draft != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = error.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        dismissButton = {
            Row {
                if (state.schedule != null) {
                    McaButton(
                        style = McaButtonStyle.Text,
                        shape = ButtonDefaults.textShape,
                        onClick = settings.onDeleteWorkflowSchedule,
                        enabled = state.canDelete,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("workflows.schedule.delete")
                    ) {
                        Text(deleteLabel)
                    }
                }
                McaButton(
                    style = McaButtonStyle.Text,
                    shape = ButtonDefaults.textShape,
                    onClick = settings.onCloseWorkflowSchedule,
                    enabled = !state.busy,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("workflows.schedule.cancel")
                ) {
                    Text(closeLabel)
                }
            }
        },
        confirmButton = {
            McaButton(
                style = McaButtonStyle.Text,
                shape = ButtonDefaults.textShape,
                onClick = settings.onSubmitWorkflowSchedule,
                enabled = state.canSave,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("workflows.schedule.submit")
            ) {
                Text(submitLabel)
            }
        }
    )
}

@Composable
private fun ScheduleDraftFields(
    draft: AgentWorkflowScheduleDraftUi,
    enabled: Boolean,
    actions: AgentWorkspaceActions
) {
    val settings = actions.settings
    val triggerSectionLabel = stringResource(R.string.agent_workflow_schedule_dialog_trigger_section)
    val intervalLabel = stringResource(R.string.agent_workflow_schedule_dialog_interval_minutes_label)
    val timeLabel = stringResource(R.string.agent_workflow_schedule_dialog_time_label)
    val weekdaysLabel = stringResource(R.string.agent_workflow_schedule_dialog_weekdays_section)
    val zoneNoteLabel = stringResource(R.string.agent_workflow_schedule_dialog_zone_note, draft.zoneId)
    val statusLabel = if (draft.enabled) {
        stringResource(R.string.agent_workflow_schedule_dialog_status_enabled)
    } else {
        stringResource(R.string.agent_workflow_schedule_dialog_status_disabled)
    }
    Column {
        Text(
            text = triggerSectionLabel,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            AgentWorkflowScheduleKind.entries.forEach { kind ->
                val selected = draft.kind == kind
                McaButton(
                    style = if (selected) McaButtonStyle.Tonal else McaButtonStyle.Outlined,
                    shape = ButtonDefaults.outlinedShape,
                    onClick = { settings.onWorkflowScheduleKindChange(kind) },
                    enabled = enabled && !selected,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 4.dp)
                        .heightIn(min = 44.dp)
                        .testTag("workflows.schedule.kind.${kind.name}")
                ) {
                    Text(stringResource(kindLabelRes(kind)), maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        when (draft.kind) {
            AgentWorkflowScheduleKind.INTERVAL -> McaTextField(
                value = draft.everyMinutesText,
                onValueChange = settings.onWorkflowScheduleMinutesChange,
                label = { Text(intervalLabel) },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflows.schedule.minutes")
            )

            AgentWorkflowScheduleKind.DAILY, AgentWorkflowScheduleKind.WEEKLY -> McaTextField(
                value = draft.timeText,
                onValueChange = settings.onWorkflowScheduleTimeChange,
                label = { Text(timeLabel) },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflows.schedule.time")
            )
        }
        if (draft.kind == AgentWorkflowScheduleKind.WEEKLY) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = weekdaysLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                AgentWorkflowWeekday.entries.forEach { day ->
                    val selected = day in draft.weekdays
                    McaButton(
                        style = if (selected) McaButtonStyle.Tonal else McaButtonStyle.Outlined,
                        shape = ButtonDefaults.outlinedShape,
                        onClick = { settings.onWorkflowScheduleWeekdayToggle(day) },
                        enabled = enabled,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 2.dp)
                            .heightIn(min = 40.dp)
                            .testTag("workflows.schedule.day.${day.name}")
                    ) {
                        // Shared non-composable helper (AgentWorkflowScheduleContracts.kt); the
                        // weekday initials stay untranslated until that file's shard extracts them.
                        Text(
                    stringResource(
                        com.muyuchat.feature.agent.workspace.ui.agentWorkflowWeekdayRes(day)
                    ),
                    maxLines = 1
                )
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        McaButton(
            style = McaButtonStyle.Outlined,
            shape = ButtonDefaults.outlinedShape,
            onClick = { settings.onWorkflowScheduleEnabledChange(!draft.enabled) },
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .testTag("workflows.schedule.enabled")
        ) {
            Text(statusLabel)
        }
        Spacer(Modifier.height(8.dp))
        ScheduleGateFields(draft = draft, enabled = enabled, actions = actions)
        Spacer(Modifier.height(8.dp))
        Text(
            text = zoneNoteLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        val validation = draft.validationMessage
        // 新文案走资源文件（资源 id 优先）；旧的宿主内联消息仍按字符串显示，两者不会同时出现。
        val validationResId = draft.validationMessageResId
        if (validationResId != null) {
            Spacer(Modifier.height(8.dp))
            // 区间类文案带两个数字占位符；不带参数地调用会把 %1$d 原样显示出来。
            val params = draft.validationRangeParams
            val validationText = when (params.size) {
                1 -> stringResource(validationResId, params[0])
                2 -> stringResource(validationResId, params[0], params[1])
                else -> stringResource(validationResId)
            }
            Text(
                text = validationText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("workflows.schedule.error")
            )
        } else if (validation != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = validation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("workflows.schedule.error")
            )
        }
    }
}

/**
 * 条件门控的两个开关：变化量阈值（文本输入）与每天最多一次（开关）。
 *
 * 这里只改草稿，不判定、不预览：判定与预览都是宿主侧纯函数，页面若也实现一套，
 * 界面显示的时间就会与真实触发时间漂移。
 */
@Composable
private fun ScheduleGateFields(
    draft: AgentWorkflowScheduleDraftUi,
    enabled: Boolean,
    actions: AgentWorkspaceActions
) {
    val settings = actions.settings
    val sectionLabel = stringResource(R.string.agent_workflow_schedule_gates_section)
    val thresholdLabel = stringResource(R.string.agent_workflow_schedule_gates_threshold_label)
    val thresholdHint = stringResource(R.string.agent_workflow_schedule_gates_threshold_hint)
    val thresholdCd = stringResource(R.string.agent_workflow_schedule_gates_threshold_cd)
    val oncePerDayLabel = stringResource(R.string.agent_workflow_schedule_gates_once_per_day_label)
    val oncePerDayHint = stringResource(R.string.agent_workflow_schedule_gates_once_per_day_hint)
    val oncePerDayCd = stringResource(R.string.agent_workflow_schedule_gates_once_per_day_cd)
    Column {
        Text(
            text = sectionLabel,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(6.dp))
        McaTextField(
            value = draft.deltaThresholdText,
            onValueChange = settings.onWorkflowScheduleThresholdChange,
            label = { Text(thresholdLabel) },
            singleLine = true,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("workflows.schedule.threshold")
                .semantics { contentDescription = thresholdCd }
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = thresholdHint,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = oncePerDayLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = oncePerDayHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            McaSwitch(
                checked = draft.atMostOncePerDay,
                onCheckedChange = settings.onWorkflowScheduleOncePerDayChange,
                enabled = enabled,
                contentDescription = oncePerDayCd,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("workflows.schedule.oncePerDay")
            )
        }
    }
}

/**
 * 「下次三次」预览行。
 *
 * 文案与时间标签都由宿主给出（宿主用纯函数算好），这里只做渲染：
 * 不在 composable 里算时间、不读存储，重组不会触发任何调度或 IO。
 */
@Composable
private fun SchedulePreviewSection(schedule: AgentWorkflowScheduleUi) {
    val titleLabel = stringResource(R.string.agent_workflow_schedule_preview_title)
    val emptyLabel = stringResource(R.string.agent_workflow_schedule_preview_empty)
    val noteLabel = stringResource(R.string.agent_workflow_schedule_preview_note)
    Column {
        Text(
            text = titleLabel,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("workflows.schedule.preview.title")
        )
        if (schedule.nextOccurrenceLabels.isEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = emptyLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            schedule.nextOccurrenceLabels.forEach { label ->
                Spacer(Modifier.height(2.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("workflows.schedule.preview.item")
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = noteLabel,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Resource id of one trigger-kind label. The helper stays non-composable and returns an id, so the
 * caller resolves the text with `stringResource` at the composable call site.
 */
@StringRes
private fun kindLabelRes(kind: AgentWorkflowScheduleKind): Int = when (kind) {
    AgentWorkflowScheduleKind.INTERVAL -> R.string.agent_workflow_schedule_dialog_kind_interval
    AgentWorkflowScheduleKind.DAILY -> R.string.agent_workflow_schedule_dialog_kind_daily
    AgentWorkflowScheduleKind.WEEKLY -> R.string.agent_workflow_schedule_dialog_kind_weekly
}
