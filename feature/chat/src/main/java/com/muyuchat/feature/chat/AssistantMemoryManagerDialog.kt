package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import com.muyuchat.core.designsystem.McaIcons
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
import com.muyuchat.core.designsystem.McaChip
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
import kotlinx.coroutines.Deferred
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

/**
 * 角色记忆保存失败的稳定分类。
 *
 * 编辑状态机、界面渲染与契约测试只依赖本枚举，不再依赖任何本地化文案：英文界面下分类不变，
 * “拒绝 / 取消 / 异常”三条分支不会因为界面语言而失效。
 */
internal enum class AssistantMemorySaveFailureKind {
    /** 提交返回 false：调用方拒绝写入，草稿保留，可重试。 */
    SUBMIT_REJECTED,

    /** 保存协程被取消：草稿保留，重试可继续。 */
    CANCELLED,

    /** 提交抛出异常：[AssistantMemorySaveFailure.detail] 携带原始异常文本，草稿保留。 */
    THROWN
}

/**
 * 一次保存失败的机器可读信号。
 *
 * [detail] 只承载异常自带的诊断文本（例如 "disk full"），不是界面文案；界面文案由资源按
 * [messageRes] 渲染，并在需要时把 [detail] 作为格式化参数插入。
 */
internal data class AssistantMemorySaveFailure(
    val kind: AssistantMemorySaveFailureKind,
    val detail: String? = null
) {
    /** 该失败对应的界面文案资源；带异常详情时使用带占位符的那条。 */
    fun messageRes(): Int = when (kind) {
        AssistantMemorySaveFailureKind.CANCELLED ->
            R.string.assistant_memory_manager_dialog_save_cancelled
        AssistantMemorySaveFailureKind.SUBMIT_REJECTED ->
            R.string.assistant_memory_manager_dialog_save_failed
        AssistantMemorySaveFailureKind.THROWN ->
            if (detail == null) R.string.assistant_memory_manager_dialog_save_failed
            else R.string.assistant_memory_manager_dialog_save_failed_with_detail
    }
}

internal data class AssistantMemoryEditorState(
    val editingId: String?,
    val scope: String,
    val content: String,
    val isSaving: Boolean = false,
    val saveError: AssistantMemorySaveFailure? = null
) {
    fun beginSave(): AssistantMemoryEditorState = copy(isSaving = true, saveError = null)

    fun applySaveResult(result: AssistantMemorySaveResult): AssistantMemoryEditorState = when (result) {
        AssistantMemorySaveResult.Saved -> copy(
            editingId = null,
            content = "",
            isSaving = false,
            saveError = null
        )
        is AssistantMemorySaveResult.Failed -> copy(isSaving = false, saveError = result.failure)
    }

    fun cancelSave(): AssistantMemoryEditorState = copy(
        isSaving = false,
        saveError = AssistantMemorySaveFailure(AssistantMemorySaveFailureKind.CANCELLED)
    )
}

internal sealed interface AssistantMemorySaveResult {
    data object Saved : AssistantMemorySaveResult
    data class Failed(val failure: AssistantMemorySaveFailure) : AssistantMemorySaveResult
}

internal suspend fun awaitAssistantMemorySave(submit: suspend () -> Boolean): AssistantMemorySaveResult =
    try {
        if (submit()) {
            AssistantMemorySaveResult.Saved
        } else {
            AssistantMemorySaveResult.Failed(
                AssistantMemorySaveFailure(AssistantMemorySaveFailureKind.SUBMIT_REJECTED)
            )
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // 异常自带的诊断文本只作为结构化载荷保留，界面文案在 Compose 层按资源渲染。
        val detail = error.message?.trim()?.takeIf(String::isNotBlank)
        AssistantMemorySaveResult.Failed(
            AssistantMemorySaveFailure(AssistantMemorySaveFailureKind.THROWN, detail)
        )
    }

/** 把机器可读的保存失败渲染成本地化文案；这是本文件唯一读取该文案的位置。 */
@Composable
private fun assistantMemorySaveFailureText(failure: AssistantMemorySaveFailure): String {
    val resId = failure.messageRes()
    val detail = failure.detail
    return if (detail != null && resId == R.string.assistant_memory_manager_dialog_save_failed_with_detail) {
        stringResource(resId, detail)
    } else {
        stringResource(resId)
    }
}

@Composable
internal fun AssistantMemoryManagerDialog(
    assistant: AssistantUiItem,
    memories: List<AssistantMemoryUiItem>,
    onDismiss: () -> Unit,
    onUpsert: (assistantId: String, id: String?, scope: String, content: String) -> Deferred<Boolean>,
    onDelete: (assistantId: String, id: String) -> Unit
) {
    var selectedScope by rememberSaveable(assistant.id) { mutableStateOf("user_profile") }
    var editingId by rememberSaveable(assistant.id) { mutableStateOf<String?>(null) }
    var content by rememberSaveable(assistant.id) { mutableStateOf("") }
    var saveErrorKind by rememberSaveable(assistant.id) {
        mutableStateOf<AssistantMemorySaveFailureKind?>(null)
    }
    var saveErrorDetail by rememberSaveable(assistant.id) { mutableStateOf<String?>(null) }
    var isSaving by remember(assistant.id) { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<AssistantMemoryUiItem?>(null) }
    val coroutineScope = rememberCoroutineScope()
    val visibleMemories = memories
        .filter {
            it.assistantId == assistant.id &&
                (it.scope == selectedScope || selectedScope == "role_progress" && it.scope == "auto_summary")
        }
        .sortedWith(compareByDescending<AssistantMemoryUiItem> { it.createdAt }.thenBy { it.id })

    fun applyEditorState(state: AssistantMemoryEditorState) {
        editingId = state.editingId
        selectedScope = state.scope
        content = state.content
        saveErrorKind = state.saveError?.kind
        saveErrorDetail = state.saveError?.detail
        isSaving = state.isSaving
    }

    fun clearEditor() {
        applyEditorState(
            AssistantMemoryEditorState(
                editingId = null,
                scope = selectedScope,
                content = ""
            )
        )
    }

    Dialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.88f).widthIn(max = 600.dp),
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.assistant_memory_manager_dialog_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(assistant.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    McaIconButton(contentDescription = stringResource(R.string.assistant_memory_manager_dialog_close_content_description), onClick = onDismiss, enabled = !isSaving, glyphSize = McaIconSize.L) {
                        Icon(McaIcons.Close, contentDescription = null)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    McaChip(
                        selected = selectedScope == "user_profile",
                        enabled = !isSaving,
                        onClick = {
                            selectedScope = "user_profile"
                            clearEditor()
                        },
                        label = { Text(stringResource(R.string.assistant_memory_manager_dialog_scope_user_profile)) }
                    )
                    McaChip(
                        selected = selectedScope == "role_progress",
                        enabled = !isSaving,
                        onClick = {
                            selectedScope = "role_progress"
                            clearEditor()
                        },
                        label = { Text(stringResource(R.string.assistant_memory_manager_dialog_scope_role_progress)) }
                    )
                }
                McaTextField(
                    value = content,
                    onValueChange = { content = it.take(4000) },
                    label = {
                        Text(
                            if (selectedScope == "user_profile") {
                                stringResource(R.string.assistant_memory_manager_dialog_scope_user_profile)
                            } else {
                                stringResource(R.string.assistant_memory_manager_dialog_scope_role_progress)
                            }
                        )
                    },
                    minLines = 3,
                    maxLines = 6,
                    readOnly = isSaving,
                    modifier = Modifier.fillMaxWidth()
                )
                saveErrorKind?.let { kind ->
                    Text(
                        text = assistantMemorySaveFailureText(
                            AssistantMemorySaveFailure(kind, saveErrorDetail)
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    McaButton(style = McaButtonStyle.Primary,
                        onClick = {
                            val attempt = AssistantMemoryEditorState(
                                editingId = editingId,
                                scope = selectedScope,
                                content = content
                            ).beginSave()
                            applyEditorState(attempt)
                            coroutineScope.launch {
                                try {
                                    val result = awaitAssistantMemorySave {
                                        onUpsert(
                                            assistant.id,
                                            attempt.editingId,
                                            attempt.scope,
                                            attempt.content.trim()
                                        ).await()
                                    }
                                    applyEditorState(attempt.applySaveResult(result))
                                } catch (cancelled: CancellationException) {
                                    applyEditorState(attempt.cancelSave())
                                    throw cancelled
                                } finally {
                                    if (isSaving) isSaving = false
                                }
                            }
                        },
                        enabled = content.isNotBlank() && !isSaving
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.assistant_memory_manager_dialog_saving))
                        } else {
                            Text(
                                if (editingId == null) {
                                    stringResource(R.string.assistant_memory_manager_dialog_add_memory)
                                } else {
                                    stringResource(R.string.assistant_memory_manager_dialog_save_changes)
                                }
                            )
                        }
                    }
                    if (editingId != null) {
                        McaButton(style = McaButtonStyle.Text,onClick = ::clearEditor, enabled = !isSaving) { Text(stringResource(R.string.assistant_memory_manager_dialog_cancel_edit)) }
                    }
                }
                HorizontalDivider()
                Text(
                    if (selectedScope == "user_profile") {
                        stringResource(R.string.assistant_memory_manager_dialog_saved_user_profile)
                    } else {
                        stringResource(R.string.assistant_memory_manager_dialog_saved_role_progress)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (visibleMemories.isEmpty()) {
                        item {
                            Text(stringResource(R.string.assistant_memory_manager_dialog_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    items(visibleMemories, key = { it.id }) { memory ->
                        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    when {
                                        memory.source.equals("manual", ignoreCase = true) ->
                                            stringResource(R.string.assistant_memory_manager_dialog_source_manual)
                                        memory.source.equals("automatic", ignoreCase = true) ->
                                            stringResource(R.string.assistant_memory_manager_dialog_source_auto_summary)
                                        else -> stringResource(R.string.assistant_memory_manager_dialog_source_saved)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                McaIconButton(contentDescription = stringResource(R.string.assistant_memory_manager_dialog_edit_content_description), onClick = {
                                    selectedScope = if (memory.scope == "auto_summary") "role_progress" else memory.scope
                                    editingId = memory.id
                                    content = memory.content
                                    saveErrorKind = null
                                    saveErrorDetail = null
                                }, enabled = !isSaving, glyphSize = McaIconSize.L) {
                                    Icon(McaIcons.Edit, contentDescription = null)
                                }
                                McaIconButton(contentDescription = stringResource(R.string.assistant_memory_manager_dialog_delete_content_description), onClick = { pendingDelete = memory }, enabled = !isSaving, glyphSize = McaIconSize.L, tint = MaterialTheme.colorScheme.error) {
                                    Icon(McaIcons.Delete, contentDescription = null)
                                }
                            }
                            Text(memory.content, style = MaterialTheme.typography.bodyMedium)
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
    pendingDelete?.let { memory ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.assistant_memory_manager_dialog_delete_title)) },
            text = { Text(memory.content.take(140)) },
            confirmButton = {
                McaButton(style = McaButtonStyle.Text,onClick = {
                    onDelete(assistant.id, memory.id)
                    if (editingId == memory.id) clearEditor()
                    pendingDelete = null
                }) { Text(stringResource(R.string.assistant_memory_manager_dialog_delete_confirm)) }
            },
            dismissButton = {
                McaButton(style = McaButtonStyle.Text,onClick = { pendingDelete = null }) { Text(stringResource(R.string.assistant_memory_manager_dialog_cancel)) }
            }
        )
    }
}
