package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaSwitch
import com.muyuchat.core.designsystem.McaTextField

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.BatteryManager
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer























import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import com.muyuchat.core.designsystem.McaIconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.chat.R
import androidx.compose.ui.semantics.Role as SemanticsRole
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatImageAttachment
import com.muyuchat.core.engine.visionDeduplicationKey
import com.muyuchat.core.engine.ChatGeneratedImageRequest
import com.muyuchat.core.engine.ChatGeneratedImageOrigin
import com.muyuchat.core.engine.ChatGeneratedImageStatus
import com.muyuchat.core.engine.ChatImageToolContinuationStatus
import com.muyuchat.core.engine.ChatSourceReference
import com.muyuchat.core.engine.ChatWebSearchTrace
import com.muyuchat.core.engine.GenerationPhase
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.ReasoningMode
import com.muyuchat.core.engine.Role
import com.muyuchat.core.engine.RuntimeStats
import com.muyuchat.core.engine.PersistProgress
import com.muyuchat.core.engine.TokenProgress
import com.muyuchat.core.engine.PromptContextUsage
import com.muyuchat.core.engine.PromptMessageRetention
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Calendar
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import com.muyuchat.core.designsystem.SystemBackMotionHandler
import com.muyuchat.core.engine.isAsciiTriggerWordCharacter
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.mcaSoftGlassCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.res.pluralStringResource

/**
 * 上下文库操作结果的结构化信号（与给人看的本地化文案解耦）。
 *
 * 本页的状态行只显示世界书/知识库操作的结果，失败时标红。这两件事都必须由生产端在写文案的同一
 * 次状态更新里给出：`statusMessage` 会被翻译，也会被改写措辞，因此「这条状态是不是上下文库的」
 * 「这次操作成没成」不能从句子里的中文关键词反推——英文界面下 `contains("失败")` 恒不成立，失败
 * 不会标红，功能静默失效。
 *
 * 只有上下文库操作会发布本对象，所以对象存在本身就等于「这条状态属于本页」；[outcome] 决定颜色。
 * 禁止再退回任何针对文案的子串判据。
 */
enum class ContextLibraryStatusOutcome { INFO, FAILED }

/** 一次上下文库操作的结果：[outcome] 是判据，[message] 只是给用户看的文案。 */
data class ContextLibraryStatus(
    val outcome: ContextLibraryStatusOutcome,
    val message: String,
) {
    companion object {
        fun info(message: String) = ContextLibraryStatus(ContextLibraryStatusOutcome.INFO, message)

        fun failed(message: String) = ContextLibraryStatus(ContextLibraryStatusOutcome.FAILED, message)
    }
}

@Composable
internal fun ContextLibraryPage(
    worldBooks: List<WorldBookUiItem>,
    knowledgeBases: List<KnowledgeBaseUiItem>,
    statusMessage: String?,
    /**
     * 本页状态行的结构化信号，由生产端与 [statusMessage] 在同一次状态更新里发布。
     *
     * 是否显示、失败是否标红只看本对象；[statusMessage] 仍作为当前状态行的判据来源，用来确认这条
     * 结果仍是界面上正在显示的那条状态（别的流程覆盖了文案却没覆盖本对象时，旧结果不能继续生效）。
     */
    contextLibraryStatus: ContextLibraryStatus?,
    hasActiveConversation: Boolean,
    onBack: () -> Unit,
    onImportWorldBook: (WorldBookImportScope) -> Unit,
    onDeleteWorldBook: (String) -> Unit,
    onSetWorldBookEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onCreateKnowledgeBase: (String) -> Unit,
    onImportKnowledgeDocument: (String) -> Unit,
    onSetKnowledgeBaseSelected: (String, Boolean) -> Unit,
    onDeleteKnowledgeBase: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var knowledgeBaseName by rememberSaveable { mutableStateOf("") }
    var worldBookScopeMenuOpen by rememberSaveable { mutableStateOf(false) }
    var showUsageGuide by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    Column(
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .padding(horizontal = 18.dp, vertical = 14.dp)
            .navigationBarsPadding()
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            McaIconButton(
                contentDescription = stringResource(R.string.context_library_page_back_content_description),
                onClick = onBack,
                modifier = Modifier.size(48.dp),
                glyphSize = McaIconSize.L
            ) {
                Icon(McaIcons.Back, contentDescription = null)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.context_library_page_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    stringResource(R.string.context_library_page_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            McaButton(style = McaButtonStyle.Text,onClick = { showUsageGuide = true }) {
                Icon(McaIcons.Info, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                Spacer(modifier = Modifier.width(5.dp))
                Text(stringResource(R.string.context_library_page_usage_guide))
            }
        }
        // 结构化信号：本页只渲染上下文库操作发布的状态行——是否显示由「生产端是否发布了本对象」
        // 决定，失败标红读 outcome，两者都不再看文案措辞。notice.message 必须仍等于当前
        // statusMessage，否则说明这条结果已被别的状态覆盖，属于过期信号，不能继续显示。
        contextLibraryStatus
            ?.takeIf { it.message == statusMessage }
            ?.let { status ->
                Text(
                    text = status.message,
                    color = when (status.outcome) {
                        ContextLibraryStatusOutcome.FAILED -> MaterialTheme.colorScheme.error
                        ContextLibraryStatusOutcome.INFO -> MaterialTheme.colorScheme.primary
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp)
                )
            }
        Spacer(modifier = Modifier.height(14.dp))
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 18.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.context_library_page_section_world_books),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Box {
                        McaButton(style = McaButtonStyle.Text,onClick = { worldBookScopeMenuOpen = true }) {
                            Icon(McaIcons.Folder, contentDescription = null, modifier = Modifier.size(McaIconSize.S))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.context_library_page_import))
                        }
                        DropdownMenu(
                            expanded = worldBookScopeMenuOpen,
                            onDismissRequest = { worldBookScopeMenuOpen = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.context_library_page_import_scope_global)) },
                                onClick = {
                                    worldBookScopeMenuOpen = false
                                    onImportWorldBook(WorldBookImportScope.GLOBAL)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.context_library_page_import_scope_assistant)) },
                                onClick = {
                                    worldBookScopeMenuOpen = false
                                    onImportWorldBook(WorldBookImportScope.ASSISTANT)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.context_library_page_import_scope_chat)) },
                                enabled = hasActiveConversation,
                                onClick = {
                                    worldBookScopeMenuOpen = false
                                    onImportWorldBook(WorldBookImportScope.CHAT)
                                }
                            )
                        }
                    }
                }
            }
            item {
                Text(
                    stringResource(R.string.context_library_page_world_book_format_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
                )
            }
            if (worldBooks.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.context_library_page_world_book_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                    )
                }
            } else {
                items(worldBooks, key = { it.id }) { book ->
                    // 摘要文案在列表项 composable 顶层取出；buildString 内只做拼接。
                    val entryCountText = pluralStringResource(R.plurals.context_library_page_entry_count_p, book.entryCount, book.entryCount)
                    val constantEntryCountText =
                        pluralStringResource(R.plurals.context_library_page_constant_entry_count_p, book.constantEntryCount, book.constantEntryCount)
                    val keywordEntryCountText =
                        pluralStringResource(R.plurals.context_library_page_keyword_entry_count_p, book.keywordEntryCount, book.keywordEntryCount)
                    val disabledText = stringResource(R.string.context_library_page_entry_state_disabled)
                    val worldBookHintText = when {
                        !book.enabled -> stringResource(R.string.context_library_page_world_book_hint_disabled)
                        book.constantEntryCount > 0 -> stringResource(R.string.context_library_page_world_book_hint_constant)
                        else -> stringResource(R.string.context_library_page_world_book_hint_keyword)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                book.name,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (book.enabled) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Text(
                                buildString {
                                    append(book.scopeLabel).append(" · ").append(entryCountText)
                                    if (book.constantEntryCount > 0) {
                                        append(" · ").append(constantEntryCountText)
                                    }
                                    if (book.keywordEntryCount > 0) {
                                        append(" · ").append(keywordEntryCountText)
                                    }
                                    if (!book.enabled) append(" · ").append(disabledText)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                worldBookHintText,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        McaSwitch(
                            checked = book.enabled,
                            onCheckedChange = { enabled -> onSetWorldBookEnabled(book.id, enabled) },
                            contentDescription = if (book.enabled) {
                                stringResource(R.string.context_library_page_disable_world_book, book.name)
                            } else {
                                stringResource(R.string.context_library_page_enable_world_book, book.name)
                            }
                        )
                        McaIconButton(
                            contentDescription = stringResource(R.string.context_library_page_delete_world_book),
                            onClick = { onDeleteWorldBook(book.id) },
                            glyphSize = McaIconSize.L
                        ) {
                            Icon(McaIcons.Delete, contentDescription = null)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                }
            }
            item {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    stringResource(R.string.context_library_page_section_knowledge_bases),
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    stringResource(R.string.context_library_page_knowledge_base_format_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    McaTextField(
                        value = knowledgeBaseName,
                        onValueChange = { knowledgeBaseName = it.take(96) },
                        label = { Text(stringResource(R.string.context_library_page_knowledge_base_name_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    McaIconButton(
                        contentDescription = stringResource(R.string.context_library_page_create_knowledge_base),
                        onClick = {
                            val name = knowledgeBaseName.trim()
                            if (name.isNotEmpty()) {
                                onCreateKnowledgeBase(name)
                                knowledgeBaseName = ""
                            }
                        },
                        enabled = knowledgeBaseName.isNotBlank(),
                        glyphSize = McaIconSize.L
                    ) {
                        Icon(McaIcons.Add, contentDescription = null)
                    }
                }
            }
            if (knowledgeBases.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.context_library_page_knowledge_base_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                    )
                }
            } else {
                items(knowledgeBases, key = { it.id }) { knowledgeBase ->
                    // 摘要文案在列表项 composable 顶层取出；buildList 内只做拼接。
                    val documentCountText =
                        pluralStringResource(R.plurals.context_library_page_document_count_p, knowledgeBase.documentCount, knowledgeBase.documentCount)
                    val importingText = stringResource(R.string.context_library_page_importing)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = knowledgeBase.selected,
                            onCheckedChange = { selected ->
                                onSetKnowledgeBaseSelected(knowledgeBase.id, selected)
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                knowledgeBase.name,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                buildList {
                                    knowledgeBase.description.takeIf { it.isNotBlank() }?.let(::add)
                                    add(documentCountText)
                                    add(if (knowledgeBase.importing) importingText else knowledgeBase.indexStateLabel)
                                }.joinToString(" · "),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        McaIconButton(
                            contentDescription = stringResource(R.string.context_library_page_import_knowledge_document),
                            onClick = { onImportKnowledgeDocument(knowledgeBase.id) },
                            enabled = !knowledgeBase.importing,
                            glyphSize = McaIconSize.L
                        ) {
                            if (knowledgeBase.importing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(McaIcons.Folder, contentDescription = null)
                            }
                        }
                        McaIconButton(
                            contentDescription = stringResource(R.string.context_library_page_delete_knowledge_base),
                            onClick = { onDeleteKnowledgeBase(knowledgeBase.id) },
                            glyphSize = McaIconSize.L
                        ) {
                            Icon(McaIcons.Delete, contentDescription = null)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                }
            }
        }
    }
    if (showUsageGuide) {
        AlertDialog(
            onDismissRequest = { showUsageGuide = false },
            title = { Text(stringResource(R.string.context_library_page_guide_title)) },
            text = {
                Column(
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(stringResource(R.string.context_library_page_guide_world_book))
                    Text(stringResource(R.string.context_library_page_guide_tavern))
                    Text(stringResource(R.string.context_library_page_guide_knowledge_base))
                    Text(stringResource(R.string.context_library_page_guide_verification))
                    Text(stringResource(R.string.context_library_page_guide_limits))
                }
            },
            confirmButton = {
                McaButton(style = McaButtonStyle.Text,onClick = { showUsageGuide = false }) {
                    Text(stringResource(R.string.context_library_page_guide_confirm))
                }
            }
        )
    }
}
