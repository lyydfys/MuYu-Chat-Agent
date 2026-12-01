package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaTextField
// The application menu pages, moved verbatim out of ChatScreen.kt.
//
// ChatScreen.kt held four unrelated page domains. The image workspace and the assistant auxiliary
// screens have already left; this is the third -- the full-screen app menu, its cards and rows,
// the MCA logo mark, and the animated assistant mark that the chat header also uses. Nothing here
// is new code: one contiguous block was cut from ChatScreen.kt and pasted unchanged.
//
// Five declarations widened from private to internal because ChatScreen.kt still calls them, and
// two more widened the other way: displayModelName and ChatUiState.imageTaskSummary stayed in
// ChatScreen.kt but are called from here. Kotlin has no package-private scope, so either
// direction needs internal.
//
// This file is also where appMenuPageEnter lives, the slide-and-fade transition the menu pages
// use. It sat inside the block, so it travelled with it.
//
// The import list is the one from ChatScreen.kt, copied whole rather than trimmed: unused imports
// are warnings in Kotlin, and copying them keeps the move mechanical instead of making it a
// judgement call about which imports each declaration still needs.

import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaSoftGlassPageScope
import com.muyuchat.core.designsystem.mcaPressScale
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.mcaSoftGlassPageCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade

@Composable
internal fun McaAppMenuPage(
    onOpenQuickStart: () -> Unit,
    state: ChatUiState,
    onClose: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenPresets: () -> Unit,
    /** Opens the five Agent configuration surfaces (MCP / skills / tool packages / memory / workflows). */
    onOpenAgentSettings: () -> Unit,
    /**
     * 打开「最近任务」：聊天内的任务历史列表。
     *
     * 侧边栏只放工作区入口（图片/DSH/视频），任务历史是菜单里的一个动作，不是第四个页面入口；
     * 默认空实现在没有任务列表能力的宿主上让这一行安全地不存在成本。
     */
    onOpenAgentTasks: () -> Unit = {},
    onOpenAgent: () -> Unit,
    onOpenApi: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestContextCompression: () -> Unit,
    onUndoContextSummary: () -> Unit,
    onSearchContextSummarySources: (String) -> List<ContextSummaryEvidenceUiItem>,
    onSetContextCompressionThreshold: (Int) -> Unit,
    onSetContextSummaryModel: (String) -> Unit,
    onOpenImages: () -> Unit,
    onOpenAssistants: () -> Unit,
    onClearHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    var chooseCompressionThreshold by remember { mutableStateOf(false) }
    var chooseSummaryModel by remember { mutableStateOf(false) }
    var showSummaryHistory by remember { mutableStateOf(false) }
    // The locale is read from the composition (not Locale.getDefault()) so a locale change is an
    // observable dependency and re-renders this page, and the formatter is allocated once per locale
    // instead of once per summary-history row. Same pattern as MainActivity's timestamp formatting.
    val summaryTimestampLocale = androidx.compose.ui.platform.LocalLocale.current.platformLocale
    val summaryDateFormat = remember(summaryTimestampLocale) {
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", summaryTimestampLocale)
    }
    // i18n: stringResource 只能在 composable 作用域里取。下面这几条会被多处复用（图标按钮的
    // contentDescription 与两个对话框的关闭按钮），所以先在函数顶层解析成普通 String。
    val closeLabel = stringResource(R.string.app_menu_screens_close)
    val toggleOnLabel = stringResource(R.string.app_menu_screens_toggle_on)
    val toggleOffLabel = stringResource(R.string.app_menu_screens_toggle_off)
    val menuScrollState = rememberScrollState()
    McaSoftGlassPageScope(resetBackdrop = true, canvasOwned = true) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .mcaSoftGlassPageCanvas()
                .padding(horizontal = 18.dp, vertical = 16.dp)
                .navigationBarsPadding()
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // Shared icon button: same 48dp target and 24dp glyph as the previous IconButton,
                // now with the layer-phase press weight; the accessible name stays on the button.
                McaIconButton(
                    contentDescription = closeLabel,
                    onClick = onClose,
                    glyphSize = McaIconSize.L
                ) {
                    Icon(McaIcons.Close, contentDescription = null)
                }
                Spacer(modifier = Modifier.weight(1f))
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .mcaTopScrollEdgeFade(scrolled = menuScrollState.value > 0, fadeHeight = 20.dp)
                    .verticalScroll(menuScrollState)
            ) {
            Spacer(modifier = Modifier.height(22.dp))
            Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                McaLogoMark(size = 66.dp, cornerRadius = 18.dp)
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    "MuYu Chat Agent",
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                    fontWeight = FontWeight.Black
                )
            }
            Spacer(modifier = Modifier.height(28.dp))

            Text(
                "MCA",
                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AppMenuCard {
                AppMenuRow(
                    icon = { Icon(McaIcons.Psychology, null) },
                    title = stringResource(R.string.app_menu_screens_assistants_title),
                    subtitle = state.assistants.firstOrNull { it.selected }?.let {
                        stringResource(R.string.app_menu_screens_assistants_subtitle_selected, it.name)
                    } ?: stringResource(R.string.app_menu_screens_assistants_subtitle_default),
                    onClick = onOpenAssistants
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Layers, null) },
                    title = stringResource(R.string.app_menu_screens_models_title),
                    subtitle = stringResource(R.string.app_menu_screens_models_subtitle),
                    onClick = onOpenModels
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Tune, null) },
                    title = stringResource(R.string.app_menu_screens_presets_title),
                    subtitle = stringResource(R.string.app_menu_screens_presets_subtitle),
                    onClick = onOpenPresets
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.History, null) },
                    title = stringResource(R.string.app_menu_screens_agent_tasks_title),
                    subtitle = stringResource(R.string.app_menu_screens_agent_tasks_subtitle),
                    onClick = {
                        // 同 Agent 配置行：先导航、再关菜单，避免关闭动画与待处理跳转抢顺序。
                        onOpenAgentTasks()
                        onClose()
                    }
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Build, null) },
                    title = stringResource(R.string.app_menu_screens_agent_config_title),
                    subtitle = stringResource(R.string.app_menu_screens_agent_config_subtitle),
                    onClick = {
                        // Navigate first, then close. The tab page renders *behind* the menu, so the
                        // menu must be dismissed for the page to be visible -- but dismissing first
                        // runs the drawer's dismiss animation and the same recomposition also writes
                        // appMenuOpen, which can land after the pending tab change and leave the
                        // user on the previous tab. Navigation wins the ordering.
                        onOpenAgentSettings()
                        onClose()
                    }
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Speed, null) },
                    title = stringResource(R.string.app_menu_screens_agent_tuning_title),
                    subtitle = stringResource(R.string.app_menu_screens_agent_tuning_subtitle),
                    onClick = onOpenAgent
                )
                AppMenuDivider()
                // D3: 原先「MCA」卡与本机状态卡各有一行「本地 API」，副标题语义不同、易被当成
                // 两个功能。现在只保留这一行，并把本机启用状态折进副标题，信息不丢、入口唯一。
                AppMenuRow(
                    icon = { Icon(McaIcons.NetworkWifi, null) },
                    title = stringResource(R.string.app_menu_screens_local_api_title),
                    subtitle = stringResource(
                        if (state.apiEnabled || state.restEnabled) {
                            R.string.app_menu_screens_local_api_subtitle_enabled
                        } else {
                            R.string.app_menu_screens_local_api_subtitle_disabled
                        }
                    ),
                    onClick = onOpenApi
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Settings, null) },
                    title = stringResource(R.string.app_menu_screens_settings_title),
                    subtitle = stringResource(R.string.app_menu_screens_settings_subtitle),
                    onClick = onOpenSettings
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Info, null) },
                    title = stringResource(R.string.app_menu_screens_quick_start_title),
                    subtitle = stringResource(R.string.app_menu_screens_quick_start_subtitle),
                    onClick = onOpenQuickStart
                )
            }

            Spacer(modifier = Modifier.height(18.dp))
            Text(
                stringResource(R.string.app_menu_screens_device_status_section),
                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AppMenuCard {
                val darkMenu = LocalMcaDarkTheme.current
                AppMenuRow(
                    icon = {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (state.selectedModelName == null) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else if (darkMenu) {
                                        Color(0xFF81C995)
                                    } else {
                                        Color(0xFF188038)
                                    }
                                )
                        )
                    },
                    title = displayModelName(state.selectedModelName)
                        ?: stringResource(R.string.app_menu_screens_model_not_loaded),
                    subtitle = stringResource(
                        R.string.app_menu_screens_performance_subtitle,
                        "%.1f".format(state.stats.decodeTps),
                        state.stats.backend.uppercase()
                    ),
                    onClick = onOpenModels
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Image, null) },
                    title = stringResource(R.string.app_menu_screens_image_tasks_title),
                    subtitle = state.imageTaskSummary(),
                    onClick = onOpenImages
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Psychology, null) },
                    title = state.assistants.firstOrNull { it.selected }?.name
                        ?: stringResource(R.string.app_menu_screens_default_assistant),
                    subtitle = state.assistants.firstOrNull { it.selected }?.let {
                        stringResource(
                            R.string.app_menu_screens_assistant_capabilities,
                            if (it.memoryEnabled) toggleOnLabel else toggleOffLabel,
                            if (it.webSearchEnabled) toggleOnLabel else toggleOffLabel
                        )
                    } ?: stringResource(R.string.app_menu_screens_assistant_capabilities_unknown),
                    onClick = onOpenAssistants
                )
            }

            Spacer(modifier = Modifier.height(18.dp))
            Text(
                stringResource(R.string.app_menu_screens_conversation_section),
                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AppMenuCard {
                AppMenuRow(
                    icon = { Icon(McaIcons.Replay, null) },
                    title = stringResource(
                        if (state.contextCompressionPending) {
                            R.string.app_menu_screens_compress_scheduled_title
                        } else {
                            R.string.app_menu_screens_compress_next_send_title
                        }
                    ),
                    subtitle = stringResource(
                        if (state.contextCompressionPending) {
                            R.string.app_menu_screens_compress_scheduled_subtitle
                        } else {
                            R.string.app_menu_screens_compress_next_send_subtitle
                        }
                    ),
                    enabled = !state.conversationReadOnly,
                    onClick = onRequestContextCompression
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Settings, null) },
                    title = stringResource(
                        R.string.app_menu_screens_compress_threshold_title,
                        state.contextCompressionThresholdPercent
                    ),
                    subtitle = stringResource(R.string.app_menu_screens_compress_threshold_subtitle),
                    onClick = { chooseCompressionThreshold = true }
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Folder, null) },
                    title = stringResource(R.string.app_menu_screens_summary_history_title),
                    subtitle = if (state.contextSummaryHistory.isEmpty()) {
                        stringResource(R.string.app_menu_screens_summary_history_empty)
                    } else {
                        stringResource(
                            if (state.canUndoContextSummary) {
                                R.string.app_menu_screens_summary_history_versions_active
                            } else {
                                R.string.app_menu_screens_summary_history_versions_undone
                            },
                            state.contextSummaryHistory.size
                        )
                    },
                    onClick = { showSummaryHistory = true }
                )
                AppMenuDivider()
                AppMenuRow(
                    icon = { Icon(McaIcons.Settings, null) },
                    title = stringResource(R.string.app_menu_screens_summary_model_title),
                    subtitle = state.contextSummaryModels.firstOrNull {
                        it.id == state.contextSummaryModelSelection
                    }?.label ?: stringResource(R.string.app_menu_screens_summary_model_unavailable),
                    onClick = { chooseSummaryModel = true }
                )
            }

            Spacer(modifier = Modifier.height(18.dp))
            Text(
                stringResource(R.string.app_menu_screens_history_section),
                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AppMenuCard {
                // D1: 清空聊天记录只保留「设置 › 隐私与数据」这一个规范入口（含二次确认）。
                // 菜单里保留可发现性，但动作改为导航，避免两处确认文案、两处写库入口。
                AppMenuRow(
                    icon = { Icon(McaIcons.Delete, null, tint = MaterialTheme.colorScheme.error) },
                    title = stringResource(R.string.app_menu_screens_clear_history_title),
                    subtitle = stringResource(R.string.app_menu_screens_clear_history_subtitle),
                    contentColor = MaterialTheme.colorScheme.error,
                    onClick = onOpenSettings
                )
            }
        }
        }
    }


    if (chooseCompressionThreshold) {
        AlertDialog(
            onDismissRequest = { chooseCompressionThreshold = false },
            title = { Text(stringResource(R.string.app_menu_screens_compress_threshold_dialog_title)) },
            text = {
                // 2.0x font: keep the dialog's existing 420dp cap and make the option list
                // scrollable, so larger text cannot push the buttons off-screen.
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        stringResource(R.string.app_menu_screens_compress_threshold_dialog_hint),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    listOf(70, 80, 90).forEach { percent ->
                        McaButton(style = McaButtonStyle.Text,
                            onClick = {
                                onSetContextCompressionThreshold(percent)
                                chooseCompressionThreshold = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(
                                    if (percent == state.contextCompressionThresholdPercent) {
                                        R.string.app_menu_screens_compress_threshold_option_current
                                    } else {
                                        R.string.app_menu_screens_compress_threshold_option
                                    },
                                    percent
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            },
            confirmButton = {
                McaButton(style = McaButtonStyle.Text,onClick = { chooseCompressionThreshold = false }) {
                    Text(stringResource(R.string.app_menu_screens_cancel))
                }
            }
        )
    }
    if (chooseSummaryModel) {
        AlertDialog(
            onDismissRequest = { chooseSummaryModel = false },
            title = { Text(stringResource(R.string.app_menu_screens_summary_model_title)) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    state.contextSummaryModels.forEach { option ->
                        val optionInteraction = remember { MutableInteractionSource() }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = optionInteraction,
                                    indication = LocalIndication.current,
                                    enabled = !state.isGenerating
                                ) {
                                    onSetContextSummaryModel(option.id)
                                    chooseSummaryModel = false
                                }
                                .mcaPressScale(optionInteraction, enabled = !state.isGenerating)
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            androidx.compose.material3.RadioButton(
                                selected = option.id == state.contextSummaryModelSelection,
                                onClick = null,
                                enabled = !state.isGenerating
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                option.label,
                                modifier = Modifier.weight(1f),
                                // The row is disabled while generating: dim its label to match
                                // the shared disabled treatment instead of looking available.
                                color = if (state.isGenerating) {
                                    LocalContentColor.current.copy(alpha = 0.38f)
                                } else {
                                    LocalContentColor.current
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                McaButton(style = McaButtonStyle.Text,onClick = { chooseSummaryModel = false }) { Text(closeLabel) }
            }
        )
    }
    if (showSummaryHistory) {
        var summarySourceQuery by rememberSaveable(state.activeConversationId) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSummaryHistory = false },
            title = { Text(stringResource(R.string.app_menu_screens_summary_history_title)) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    McaTextField(
                        value = summarySourceQuery,
                        onValueChange = { summarySourceQuery = it },
                        label = { Text(stringResource(R.string.app_menu_screens_summary_source_search_label)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    if (summarySourceQuery.isNotBlank()) {
                        val sourceHits = onSearchContextSummarySources(summarySourceQuery)
                        if (sourceHits.isEmpty()) {
                            Text(
                                stringResource(R.string.app_menu_screens_summary_source_no_match),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        sourceHits.forEach { hit ->
                            SelectionContainer {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(hit.text, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        stringResource(
                                            R.string.app_menu_screens_summary_source_row,
                                            hit.kind,
                                            hit.sourceMessageId,
                                            hit.sourceOffset
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                    if (state.contextSummaryHistory.isEmpty()) {
                        Text(
                            stringResource(R.string.app_menu_screens_summary_history_empty_period),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    state.contextSummaryHistory.sortedByDescending(ContextSummaryUiItem::version)
                        .forEach { summary ->
                            val date = summaryDateFormat.format(java.util.Date(summary.createdAt))
                            Text(
                                stringResource(
                                    if (summary.active) {
                                        R.string.app_menu_screens_summary_version_active
                                    } else {
                                        R.string.app_menu_screens_summary_version_undone
                                    },
                                    summary.version,
                                    date
                                ),
                                style = MaterialTheme.typography.titleSmall
                            )
                            val summarySourceLabel = when (summary.source) {
                                "DETERMINISTIC" -> stringResource(R.string.app_menu_screens_summary_source_deterministic)
                                "LOCAL_MODEL" -> stringResource(R.string.app_menu_screens_summary_source_local_model)
                                "CLOUD_MODEL" -> stringResource(R.string.app_menu_screens_summary_source_cloud_model)
                                else -> summary.source
                            }
                            Text(
                                stringResource(
                                    R.string.app_menu_screens_summary_origin,
                                    summarySourceLabel,
                                    summary.sourceMessageIds.size
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            summary.modelIdentity?.let {
                                Text(
                                    stringResource(R.string.app_menu_screens_summary_model_identity, it),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            summary.diagnostic?.let {
                                Text(
                                    stringResource(R.string.app_menu_screens_summary_diagnostic, it),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (summary.coverageLimited) {
                                Text(
                                    stringResource(
                                        R.string.app_menu_screens_summary_coverage_limited,
                                        summary.evidenceCount,
                                        summary.omittedExcerptCount,
                                        summary.omittedCharacterCount
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SelectionContainer {
                                Text(summary.text, style = MaterialTheme.typography.bodyMedium)
                            }
                            if (summary.sourceMessageIds.isNotEmpty()) {
                                SelectionContainer {
                                    Text(
                                        stringResource(
                                            R.string.app_menu_screens_summary_source_ids,
                                            summary.sourceMessageIds.joinToString()
                                        ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                }
            },
            confirmButton = {
                // 2.0x font: the two long actions no longer fit one dialog line; FlowRow keeps
                // the 1.0x single row and wraps only when the type scale needs it.
                FlowRow {
                    McaButton(style = McaButtonStyle.Text,
                        onClick = {
                            onUndoContextSummary()
                            showSummaryHistory = false
                        },
                        enabled = state.canUndoContextSummary && !state.isGenerating && !state.conversationReadOnly
                    ) { Text(stringResource(R.string.app_menu_screens_summary_undo)) }
                    McaButton(style = McaButtonStyle.Text,
                        onClick = {
                            onRequestContextCompression()
                            showSummaryHistory = false
                        },
                        enabled = state.activeConversationId != null && !state.isGenerating && !state.conversationReadOnly
                    ) { Text(stringResource(R.string.app_menu_screens_summary_rebuild_next_send)) }
                }
            },
            dismissButton = {
                McaButton(style = McaButtonStyle.Text,onClick = { showSummaryHistory = false }) { Text(closeLabel) }
            }
        )
    }
}