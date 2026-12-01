package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.mcaSoftGlassPageCanvas
import com.muyuchat.core.engine.GenerationParams

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.muyuchat.core.designsystem.rememberMcaNotify
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaIconButton
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch
import com.muyuchat.core.designsystem.McaIconSize

/**
 * The assistant role page: the role screen, its cards and the assistant editor page.
 *
 * Cut verbatim out of ChatScreen.kt; layout, spacing, colours, iconography, wording and
 * interaction are unchanged. `AssistantRoleScreen` widens from private to internal because
 * ChatScreen.kt still calls it -- Kotlin has no package-private scope. The three declarations
 * only it calls stay private here, and MAX_ASSISTANT_SYSTEM_PROMPT_CHARS comes along because
 * both of its readers are in this file.
 */

@Composable
internal fun AssistantRoleScreen(
    assistants: List<AssistantUiItem>,
    assistantMemories: List<AssistantMemoryUiItem>,
    worldBooks: List<WorldBookUiItem>,
    knowledgeBases: List<KnowledgeBaseUiItem>,
    statusMessage: String?,
    importStatus: AssistantImportStatus?,
    /** Typed half of [statusMessage] for context-library operations; the page branches on it. */
    contextLibraryStatus: ContextLibraryStatus?,
    selectedAssistantId: String,
    hasActiveConversation: Boolean,
    selectedModelName: String?,
    selectedModelId: String?,
    selectedModelIsCloud: Boolean,
    modelGenerationPreset: GenerationParams,
    modelChoices: List<ChatModelChoice> = emptyList(),
    onSaveAssistant: (AssistantEditorDraft) -> Boolean,
    onUpsertAssistantMemory: (assistantId: String, id: String?, scope: String, content: String) -> Deferred<Boolean>,
    onDeleteAssistantMemory: (assistantId: String, id: String) -> Unit,
    onSelectAssistant: (String) -> Unit,
    onDeleteAssistant: (String) -> Unit,
    onImportAssistantCard: (String) -> Unit,
    onImportAssistantCardFile: () -> Unit,
    onImportWorldBookFile: (WorldBookImportScope) -> Unit,
    onDeleteWorldBook: (String) -> Unit,
    onSetWorldBookEnabled: (String, Boolean) -> Unit,
    onCreateKnowledgeBase: (String) -> Unit,
    onImportKnowledgeDocument: (String) -> Unit,
    onSetKnowledgeBaseSelected: (String, Boolean) -> Unit,
    onDeleteKnowledgeBase: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val notify = rememberMcaNotify()
    var editing by remember { mutableStateOf<AssistantUiItem?>(null) }
    var creating by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var managingContext by remember { mutableStateOf(false) }
    val selected = assistants.firstOrNull { it.id == selectedAssistantId } ?: assistants.firstOrNull()
    val editingAssistant = editing
    // i18n: 这些文案一旦写进 remember、事件回调或 Modifier 的语义块就不再是 composable 作用域，
    // 所以在页面顶层统一取值再引用。复制成功的两条提示正是事件回调里用的，只能走这条路。
    val closeLabel = stringResource(R.string.chat_screen_assistant_role_pages_close)
    val titleLabel = stringResource(R.string.chat_screen_assistant_role_pages_title)
    val subtitleLabel = stringResource(R.string.chat_screen_assistant_role_pages_subtitle)
    val newActionLabel = stringResource(R.string.chat_screen_assistant_role_pages_action_new)
    val contextLibraryEntryLabel = stringResource(R.string.chat_screen_assistant_role_pages_context_library_entry)
    val assistantListLabel = stringResource(R.string.chat_screen_assistant_role_pages_assistant_list)
    val assistantListEmptyLabel = stringResource(R.string.chat_screen_assistant_role_pages_assistant_list_empty)
    val importCardActionLabel = stringResource(R.string.chat_screen_assistant_role_pages_action_import_card)
    val copiedRoleCardJsonLabel = stringResource(R.string.chat_screen_assistant_role_pages_copied_role_card_json)
    val exportCurrentActionLabel = stringResource(R.string.chat_screen_assistant_role_pages_action_export_current)
    val copiedCurrentRoleCardLabel = stringResource(R.string.chat_screen_assistant_role_pages_copied_current_role_card)
    fun closeAssistantSubPage() {
        creating = false
        editing = null
        importing = false
        managingContext = false
    }

    Box(modifier = modifier.fillMaxSize().mcaSoftGlassPageCanvas()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 14.dp)
                .navigationBarsPadding()
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                // Shared icon button: same 48dp target and 24dp glyph as the previous IconButton,
                // now with the layer-phase press weight; the accessible name stays on the button.
                McaIconButton(
                    contentDescription = closeLabel,
                    onClick = onBack,
                    glyphSize = McaIconSize.L
                ) {
                    Icon(McaIcons.Close, contentDescription = null)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(titleLabel, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        subtitleLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                McaButton(style = McaButtonStyle.Text,onClick = { creating = true }) {
                    Text(newActionLabel)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            AssistantCurrentCard(
                assistant = selected,
                selectedModelName = selectedModelName,
                onEdit = { selected?.let { editing = it } },
                onExport = {
                    selected?.let { item ->
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("MCA assistant", item.exportJson)))
                            notify(copiedRoleCardJsonLabel)
                        }
                    }
                }
            )

            Spacer(modifier = Modifier.height(16.dp))
            McaButton(style = McaButtonStyle.Primary,
                onClick = { managingContext = true },
                // 2.0x font: keep the 48dp minimum but let the button grow instead of clipping.
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(McaIcons.Folder, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(contextLibraryEntryLabel)
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                assistantListLabel,
                modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 14.dp)
            ) {
                if (assistants.isEmpty()) {
                    // Empty state: without this the labelled list slot is an unexplained blank
                    // area on a fresh profile. Text-only, same list slot, no layout change.
                    item {
                        Text(
                            assistantListEmptyLabel,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
                items(assistants, key = { it.id }, contentType = { "assistant_card" }) { assistant ->
                    AssistantListCard(
                        assistant = assistant,
                        onSelect = { onSelectAssistant(assistant.id) },
                        onEdit = { editing = assistant },
                        onDelete = { onDeleteAssistant(assistant.id) }
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                McaButton(style = McaButtonStyle.Primary,onClick = { importing = true }, modifier = Modifier.weight(1f)) {
                    Text(importCardActionLabel)
                }
                McaButton(style = McaButtonStyle.Primary,
                    onClick = {
                        selected?.let { item ->
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("MCA assistant", item.exportJson)))
                                notify(copiedCurrentRoleCardLabel)
                            }
                        }
                    },
                    // No selected assistant means there is nothing to export; keep the action
                    // visibly disabled instead of leaving a dead tap that looks available.
                    enabled = selected != null,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(exportCurrentActionLabel)
                }
            }
        }

        SmoothRightToLeftPage(
            visible = creating || editingAssistant != null || importing || managingContext,
            onDismiss = ::closeAssistantSubPage
        ) { pageModifier, closePage ->
            when {
                managingContext -> ContextLibraryPage(
                    worldBooks = worldBooks,
                    knowledgeBases = knowledgeBases,
                    statusMessage = statusMessage,
                    contextLibraryStatus = contextLibraryStatus,
                    hasActiveConversation = hasActiveConversation,
                    onBack = closePage,
                    onImportWorldBook = onImportWorldBookFile,
                    onDeleteWorldBook = onDeleteWorldBook,
                    onSetWorldBookEnabled = onSetWorldBookEnabled,
                    onCreateKnowledgeBase = onCreateKnowledgeBase,
                    onImportKnowledgeDocument = onImportKnowledgeDocument,
                    onSetKnowledgeBaseSelected = onSetKnowledgeBaseSelected,
                    onDeleteKnowledgeBase = onDeleteKnowledgeBase,
                    modifier = pageModifier
                )
                creating -> AssistantEditorPage(
                    assistant = null,
                    onBack = closePage,
                    selectedModelName = selectedModelName,
                    selectedModelId = selectedModelId,
                    selectedModelIsCloud = selectedModelIsCloud,
                    modelGenerationPreset = modelGenerationPreset,
                    modelChoices = modelChoices,
                    onDelete = onDeleteAssistant,
                    onSave = onSaveAssistant,
                    modifier = pageModifier
                )
                editingAssistant != null -> AssistantEditorPage(
                    assistant = editingAssistant,
                    memories = assistantMemories.filter { it.assistantId == editingAssistant.id },
                    onBack = closePage,
                    selectedModelName = selectedModelName,
                    selectedModelId = selectedModelId,
                    selectedModelIsCloud = selectedModelIsCloud,
                    modelGenerationPreset = modelGenerationPreset,
                    modelChoices = modelChoices,
                    onDelete = { id ->
                        onDeleteAssistant(id)
                        closePage()
                    },
                    onSave = onSaveAssistant,
                    onUpsertMemory = onUpsertAssistantMemory,
                    onDeleteMemory = onDeleteAssistantMemory,
                    modifier = pageModifier
                )
                importing -> AssistantImportPage(
                    onBack = closePage,
                    onImportFile = onImportAssistantCardFile,
                    onImport = onImportAssistantCard,
                    statusMessage = statusMessage,
                    importStatus = importStatus,
                    modifier = pageModifier
                )
                else -> Unit
            }
        }
    }
}
