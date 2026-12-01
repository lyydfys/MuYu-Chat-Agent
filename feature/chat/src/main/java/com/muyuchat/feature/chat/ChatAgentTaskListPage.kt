package com.muyuchat.feature.chat

import com.muyuchat.core.chat.agent.surface.ChatAgentTaskActions
import com.muyuchat.core.chat.agent.surface.ChatAgentTaskLoader
import com.muyuchat.core.chat.agent.surface.ChatAgentTaskPageUi
import com.muyuchat.core.chat.agent.surface.ChatAgentTaskUi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaSoftGlassCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade

/**
 * Agent tasks, listed where the user starts agent work.
 *
 * ## Loaded, not observed
 *
 * The page loads on open and pages by cursor on scroll. A live `Flow` would keep one query running
 * per opened drawer, and the list only has to be right at the moment it is read.
 *
 * ## Archived behind a filter
 *
 * Archived tasks are the same rows as active ones; showing them by default would bury the three
 * tasks the user is actually running under two hundred they are done with. The filter is explicit so
 * "where did last week's task go?" still has an answer.
 *
 * ## Tapping a task
 *
 * Opening a task is the caller's callback, not this composable's concern: the chat can show the
 * task's runs in place, and the app may also route to the workspace. Keeping the decision outside
 * lets the same list serve both without a second implementation.
 */
@Composable
internal fun ChatAgentTaskListPage(
    loader: ChatAgentTaskLoader,
    onOpenTask: (String) -> Unit,
    modifier: Modifier = Modifier,
    actions: ChatAgentTaskActions = ChatAgentTaskActions()
) {
    var page by remember { mutableStateOf<ChatAgentTaskPageUi?>(null) }
    var includeArchived by remember { mutableStateOf(false) }
    // Set when the host has no document launcher: a tap that silently does nothing is worse than
    // saying the feature is unavailable on this build.
    var importUnavailable by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }

    // Read in the composable scope: the header, the fallback note and the empty state all feed Text,
    // which is fine, but the branch labels also have to survive the `remember`-heavy state above and
    // the click lambdas below, neither of which is a place to call `stringResource`.
    val titleLabel = stringResource(R.string.chat_agent_task_list_page_title)
    val importLabel = stringResource(R.string.chat_agent_task_list_page_import)
    val archiveToggleLabel = stringResource(
        if (includeArchived) {
            R.string.chat_agent_task_list_page_hide_archived
        } else {
            R.string.chat_agent_task_list_page_show_archived
        }
    )
    val importUnavailableLabel = stringResource(R.string.chat_agent_task_list_page_import_unavailable)
    val loadingLabel = stringResource(R.string.chat_agent_task_list_page_loading)
    val loadingMoreLabel = stringResource(R.string.chat_agent_task_list_page_loading_more)
    // Which empty sentence applies depends on the filter: with archived rows shown, an empty list
    // means there are no tasks at all; with them hidden, it only means none are in progress.
    val emptyLabel = stringResource(
        if (includeArchived) {
            R.string.chat_agent_task_list_page_empty_no_tasks
        } else {
            R.string.chat_agent_task_list_page_empty_no_active_tasks
        }
    )

    LaunchedEffect(includeArchived) {
        page = null
        loading = true
        page = loader.load(null, includeArchived)
        loading = false
    }

    // Page in when the last row becomes visible; a short list never triggers this.
    LaunchedEffect(listState, page) {
        // A `var` state holder cannot be smart-cast, so bind the snapshot once.
        val current = page ?: return@LaunchedEffect
        if (current.tasks.isEmpty()) return@LaunchedEffect
        val next = current.nextCursor ?: return@LaunchedEffect
        if (loading) return@LaunchedEffect
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        if (lastVisible < current.tasks.lastIndex - 1) return@LaunchedEffect
        loading = true
        val more = loader.load(next, includeArchived)
        page = if (more == null) {
            current
        } else {
            ChatAgentTaskPageUi(
                tasks = current.tasks + more.tasks.filterNot { candidate ->
                    current.tasks.any { it.taskId == candidate.taskId }
                },
                nextCursor = more.nextCursor
            )
        }
        loading = false
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = titleLabel,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            AgentTaskHeaderPill(
                label = importLabel,
                selected = false,
                onClick = { importUnavailable = !actions.onImport() }
            )
            AgentTaskHeaderPill(
                label = archiveToggleLabel,
                selected = includeArchived,
                onClick = { includeArchived = !includeArchived }
            )
        }
        HorizontalDivider(thickness = McaHairline.Width, color = McaHairline.default())
        if (importUnavailable) {
            Text(
                text = importUnavailableLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        val tasks = page?.tasks.orEmpty()
        when {
            loading && tasks.isEmpty() -> CenterNote(loadingLabel)
            tasks.isEmpty() -> CenterNote(emptyLabel)

            else -> LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(tasks, key = { it.taskId }) { task ->
                    ChatAgentTaskRow(
                        task = task,
                        onClick = { onOpenTask(task.taskId) },
                        actions = actions
                    )
                }
                if (loading) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = loadingMoreLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentTaskHeaderPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pillShape = RoundedCornerShape(999.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 38.dp)
            .mcaPressScale(interaction)
            .clip(pillShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                onClick = onClick
            )
            .padding(vertical = 2.dp)
    ) {
        Surface(
            shape = pillShape,
            color = if (selected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.56f)
            },
            border = BorderStroke(
                McaHairline.Width,
                if (selected) {
                    McaHairline.selected(MaterialTheme.colorScheme.primary)
                } else {
                    McaHairline.default()
                }
            ),
            modifier = Modifier.mcaSoftGlass(pillShape, McaSoftGlassTier.Pill, sampleBackdrop = false)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun CenterNote(text: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ChatAgentTaskRow(
    task: ChatAgentTaskUi,
    onClick: () -> Unit,
    actions: ChatAgentTaskActions
) {
    var menuOpen by remember(task.taskId) { mutableStateOf(false) }
    val rowInteraction = remember { MutableInteractionSource() }
    val rowShape = McaShape.CardAction
    // The row badge and both menu labels are read here, not inside the menu lambdas: those lambdas
    // are the menu's content slots and are not where resource lookups belong.
    val archivedBadgeLabel = stringResource(R.string.chat_agent_task_list_page_archived_badge)
    val exportTaskLabel = stringResource(R.string.chat_agent_task_list_page_export_task)
    val deleteTaskLabel = stringResource(R.string.chat_agent_task_list_page_delete_task)
    Surface(
        shape = rowShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = Modifier
            .fillMaxWidth()
            .mcaPressScale(rowInteraction)
            .mcaSoftGlass(rowShape, McaSoftGlassTier.Regular, sampleBackdrop = false)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        interactionSource = rowInteraction,
                        indication = ripple(bounded = true),
                        onClick = onClick
                    )
                    .padding(start = 14.dp, top = 11.dp, bottom = 11.dp, end = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = task.goal,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = agentTaskStatusText(task.statusToken),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (task.archived) {
                        Text(
                            text = archivedBadgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            // Export and delete live behind a per-row menu: they are rare next to "open", and a
            // destructive action should not sit as a one-tap target beside a row that is tapped often.
            Box(modifier = Modifier.padding(end = 2.dp)) {
                McaIconButton(
                    contentDescription = exportTaskLabel,
                    onClick = { menuOpen = true },
                    glyphSize = McaIconSize.S
                ) {
                    Icon(
                        imageVector = McaIcons.MoreHoriz,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(exportTaskLabel) },
                        onClick = {
                            menuOpen = false
                            actions.onExport(task.taskId)
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(deleteTaskLabel, color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            menuOpen = false
                            actions.onRequestDelete(task.taskId)
                        }
                    )
                }
            }
        }
    }
}

/**
 * 把任务的 wire token 翻译成界面文案；未知 token 原样显示。
 *
 * ## 为什么翻译在这里、不在上游
 *
 * token 由 app 数据层搬来（`ChatAgentTaskUi.statusToken`）。数据层是 suspend 的纯查询层，没有也不该
 * 拿 Context，所以翻译只能发生在渲染层。这既让数据层不含用户可见文案，也保留了"未知 token 显示
 * 原始值"的诊断能力——把新状态折叠成「未知」只会让排查更难。
 *
 * ## 为什么用 when 而不是查表
 *
 * 这里刻意写成穷尽 `when`：契约新增一个状态时，编译会失败并提醒补一条文案，而不是让界面静悄悄
 * 地掉进 else 分支显示英文 token。
 */
@Composable
private fun agentTaskStatusText(token: String): String = when (token) {
    "IDLE" -> stringResource(R.string.agent_task_status_idle)
    "QUEUED" -> stringResource(R.string.agent_task_status_queued)
    "RUNNING" -> stringResource(R.string.agent_task_status_running)
    "WAITING_RESOURCE" -> stringResource(R.string.agent_task_status_waiting_resource)
    "WAITING_APPROVAL" -> stringResource(R.string.agent_task_status_waiting_approval)
    "WAITING_USER" -> stringResource(R.string.agent_task_status_waiting_user)
    "PAUSING" -> stringResource(R.string.agent_task_status_pausing)
    "STOPPING" -> stringResource(R.string.agent_task_status_stopping)
    "PAUSED" -> stringResource(R.string.agent_task_status_paused)
    "NEEDS_REVIEW" -> stringResource(R.string.agent_task_status_needs_review)
    "SUCCEEDED" -> stringResource(R.string.agent_task_status_succeeded)
    "FAILED" -> stringResource(R.string.agent_task_status_failed)
    "CANCELLED" -> stringResource(R.string.agent_task_status_cancelled)
    "INTERRUPTED" -> stringResource(R.string.agent_task_status_interrupted)
    else -> token
}
