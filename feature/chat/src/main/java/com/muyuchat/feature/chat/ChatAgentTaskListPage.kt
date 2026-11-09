package com.muyuchat.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaHairline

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
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Agent 任务",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            Text(
                text = "导入",
                modifier = Modifier
                    .clickable { importUnavailable = !actions.onImport() }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = if (includeArchived) "隐藏已归档" else "显示已归档",
                modifier = Modifier
                    .clickable { includeArchived = !includeArchived }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        HorizontalDivider(thickness = McaHairline.Width, color = McaHairline.default())
        if (importUnavailable) {
            Text(
                text = "这个构建没有接入文件选择器，无法导入任务包。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        val tasks = page?.tasks.orEmpty()
        when {
            loading && tasks.isEmpty() -> CenterNote("正在读取任务…")
            tasks.isEmpty() -> CenterNote(
                if (includeArchived) "还没有 Agent 任务。" else "还没有进行中的 Agent 任务。"
            )

            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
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
                                text = "正在读取更多…",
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
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onClick)
                .padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = task.goal,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = task.statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (task.archived) {
                    Text(
                        text = "已归档",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        // Export and delete live behind a per-row menu: they are rare next to "open", and a
        // destructive action should not sit as a one-tap target beside a row that is tapped often.
        Box {
            Text(
                text = "⋯",
                modifier = Modifier
                    .clickable { menuOpen = true }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("导出任务包") },
                    onClick = {
                        menuOpen = false
                        actions.onExport(task.taskId)
                    }
                )
                DropdownMenuItem(
                    text = { Text("删除任务", color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        menuOpen = false
                        actions.onRequestDelete(task.taskId)
                    }
                )
            }
        }
    }
}
