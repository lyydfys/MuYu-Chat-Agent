package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaChip
import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.muyuchat.core.designsystem.McaDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaFeedbackPopup
import com.muyuchat.core.designsystem.rememberMcaFeedbackState
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import com.muyuchat.core.engine.contract.error.StableErrorCode
import com.muyuchat.feature.chat.R
import kotlinx.coroutines.launch

/**
 * Primary action offered by a notice. The button label is a resource id, not prose: an enum
 * constructor is outside composition and cannot call `stringResource`, so the call site resolves it
 * (see [GuidanceNotice]). Text lives in `strings_chat_user_guidance.xml` under `values` and
 * `values-en`.
 */
internal enum class GuidanceAction(@StringRes val labelRes: Int) {
    MODELS(R.string.user_guidance_action_models),
    EDIT(R.string.user_guidance_action_edit),
    DETAILS(R.string.user_guidance_action_details)
}

internal data class UserNotice(val problem: String, val nextStep: String, val action: GuidanceAction)

/**
 * Stable, non-localized classification of a turn that did not complete.
 *
 * Every branch that matters — which notice is shown, which primary button it offers, whether the
 * extra "details" button appears — switches on this enum. None of them may switch on the runtime
 * message text: that text is localized, so a `message.contains("失败")` test is true under
 * `values` and silently false under `values-en`, and the failure is then filed as "nothing to say"
 * instead of "needs attention".
 *
 * The evidence that produces a [GuidanceFailure] is machine-readable, in this order:
 *  1. [StableErrorCode] — the shared enum exchanged by Kotlin, JNI, C++, the workers and the
 *     Local API.
 *  2. Wire tokens carried inside a message (`MDL_CORRUPT_BUNDLE`, `HTTP 429`) — machine
 *     identifiers, identical in every locale.
 *  3. [failureForTransitionalStatusText] — the single transitional source, documented there.
 */
internal enum class GuidanceFailure {
    /** No usable model yet: pick an existing one, or download/import a complete package. */
    MODEL_NOT_READY,

    /** A package exists but is incomplete or failed component verification. */
    MODEL_INTEGRITY,

    /** The prompt does not fit what the current model accepts. */
    PROMPT_LANGUAGE,

    /** Generation parameters are outside the values the current model supports. */
    GENERATION_SETTINGS,

    /** The generation mode, or its input image / mask / control image, is not ready. */
    GENERATION_INPUT,

    /** The local inference process did not finish (native, worker, Binder, timeout). */
    LOCAL_PROCESS,

    /** A failure without a classified cause: keep the full diagnostic one tap away. */
    UNSPECIFIED;

    /** Primary action the notice offers; derived once here instead of at every call site. */
    val action: GuidanceAction
        get() = when (this) {
            MODEL_NOT_READY, MODEL_INTEGRITY -> GuidanceAction.MODELS
            PROMPT_LANGUAGE, GENERATION_SETTINGS, GENERATION_INPUT -> GuidanceAction.EDIT
            LOCAL_PROCESS, UNSPECIFIED -> GuidanceAction.DETAILS
        }
}

/**
 * Short, internals-free summary of a failed turn for the assistant body. The complete diagnostic
 * (stage, runtime, model, memory) stays in the status message and the "错误详情" dialog.
 *
 * [code] is the machine-readable cause whenever the producer has one; see [guidanceFailureOf].
 */
public fun failureSummaryLine(message: String, code: StableErrorCode? = null): String =
    userNotice(message, code)?.problem ?: "本次生成未完成"

// problem / nextStep 两组文案暂未抽取成资源：userNotice() 是纯函数，返回的文案被非 composable
// 调用方直接消费（app 模块的结算步骤、feature:chat 的状态判定），UserGuidanceTest 也断言 .problem
// 必须是中文原文；改成 @StringRes 会同时改坏这两处，属于把它们改成资源 id 的独立切片。
//
// 判据与文案在本文件里已经分开：下面的分支只判断 GuidanceFailure 枚举与 wire 码，不判断 message
// 的措辞；message 只作为用户可见的诊断正文原样传递。
internal fun userNotice(message: String, code: StableErrorCode? = null): UserNotice? =
    guidanceFailureOf(message, code)?.let(::noticeFor)

/** [userNotice] without the copy: the classification alone, for callers that only need the cause. */
internal fun guidanceFailureOf(message: String, code: StableErrorCode? = null): GuidanceFailure? {
    // A producer that knows the code is authoritative — including a cancellation, which maps to
    // null so that stopping a turn never pops a failure notice.
    if (code != null) return failureForCode(code)
    failureForWireText(message)?.let { return it }
    return failureForTransitionalStatusText(message)
}

/** The single place that maps a classified failure to its copy and primary action. */
internal fun noticeFor(failure: GuidanceFailure): UserNotice {
    val copy = when (failure) {
        GuidanceFailure.MODEL_NOT_READY ->
            "尚未准备好模型" to "选择已有模型，或下载一个推荐模型。"
        GuidanceFailure.MODEL_INTEGRITY ->
            "模型文件不完整或校验失败" to "在模型管理中检查缺失组件，再重新下载或导入。"
        GuidanceFailure.PROMPT_LANGUAGE ->
            "当前提示词不符合模型要求" to "请使用英文提示词，原输入已保留。"
        GuidanceFailure.GENERATION_SETTINGS ->
            "生成设置需要调整" to "返回生成页查看参数，使用当前模型支持的值。"
        GuidanceFailure.GENERATION_INPUT ->
            "生成方式或输入图片尚未就绪" to "选择支持的生成方式，并补齐原图、蒙版或控制图。"
        GuidanceFailure.LOCAL_PROCESS ->
            "本地推理进程未完成" to "等待进程恢复后重试；如果仍失败，请重新加载模型并查看详情。"
        GuidanceFailure.UNSPECIFIED ->
            "请求未完成" to "查看错误详情中的阶段和原因后重试；持续失败时重新加载模型或更换模型。"
    }
    return UserNotice(copy.first, copy.second, failure.action)
}

/**
 * Resolves the shared [StableErrorCode] from a raw wire code (`"MDL_CORRUPT_BUNDLE"`), the uppercase
 * identifier format Kotlin, JNI, C++, the workers and the Local API already exchange. Blank or
 * unknown input stays null: a string that is not a recognised code is never guessed into a cause.
 */
internal fun stableErrorCodeOf(raw: String?): StableErrorCode? {
    val token = raw?.trim()?.uppercase().orEmpty()
    if (token.isEmpty()) return null
    return StableErrorCode.entries.firstOrNull { it.name == token }
}

/** A code whose turn was stopped by the user rather than failed. */
private fun StableErrorCode?.isCancellation(): Boolean =
    this == StableErrorCode.CNC_USER_CANCELLED || this == StableErrorCode.CNC_ALREADY_CANCELLED

/**
 * Maps the cross-layer error taxonomy onto the guidance categories. Exhaustive on purpose: adding a
 * [StableErrorCode] forces a decision here instead of silently dropping the turn into "unknown".
 *
 * `null` means "this code needs no guidance": user cancellations are not failures.
 */
internal fun failureForCode(code: StableErrorCode?): GuidanceFailure? = when (code) {
    null -> null
    StableErrorCode.CNC_USER_CANCELLED, StableErrorCode.CNC_ALREADY_CANCELLED -> null

    StableErrorCode.MDL_CORRUPT_BUNDLE,
    StableErrorCode.MDL_CHECKSUM_MISMATCH,
    StableErrorCode.MDL_MISSING_REQUIRED_BINARY,
    StableErrorCode.MDL_INCOMPATIBLE_ARCHITECTURE,
    StableErrorCode.VAL_CORRUPT_PACKAGE,
    StableErrorCode.VAL_INVALID_FORMAT -> GuidanceFailure.MODEL_INTEGRITY

    StableErrorCode.MDL_NOT_FOUND,
    StableErrorCode.MDL_LOAD_FAILED,
    StableErrorCode.RT_INITIALIZATION_FAILED -> GuidanceFailure.MODEL_NOT_READY

    StableErrorCode.VAL_INVALID_INPUT,
    StableErrorCode.VAL_ILLEGAL_ARGUMENT,
    StableErrorCode.VAL_MISSING_REQUIRED_FIELD,
    StableErrorCode.CAP_UNSUPPORTED_OPERATION,
    StableErrorCode.CAP_PRECISION_UNSUPPORTED,
    StableErrorCode.CAP_DEVICE_FALLBACK_REQUIRED -> GuidanceFailure.GENERATION_SETTINGS

    StableErrorCode.RT_OUT_OF_MEMORY,
    StableErrorCode.RT_CRASHED,
    StableErrorCode.RT_DEVICE_LOST,
    StableErrorCode.RT_UNHEALTHY,
    StableErrorCode.RT_CONCURRENT_LIMIT_EXCEEDED,
    StableErrorCode.NAT_DSO_LOAD_FAILED,
    StableErrorCode.NAT_SYMBOL_NOT_FOUND,
    StableErrorCode.NAT_EXECUTION_FAULT,
    StableErrorCode.NAT_ABORTED,
    StableErrorCode.NAT_JNI_CALL_FAILED,
    StableErrorCode.TIM_LOAD_TIMEOUT,
    StableErrorCode.TIM_EXECUTION_TIMEOUT,
    StableErrorCode.TIM_DRAIN_TIMEOUT,
    StableErrorCode.TIM_HEARTBEAT_EXPIRED,
    StableErrorCode.CNC_DRAIN_TIMEOUT -> GuidanceFailure.LOCAL_PROCESS

    StableErrorCode.CAP_BACKEND_UNAVAILABLE,
    StableErrorCode.REQ_INVALID_STATE,
    StableErrorCode.REQ_DUPLICATE_TERMINAL,
    StableErrorCode.REQ_STALE_CALLBACK,
    StableErrorCode.REQ_REJECTED,
    StableErrorCode.REQ_NOT_FOUND,
    StableErrorCode.STR_READ_ERROR,
    StableErrorCode.STR_WRITE_ERROR,
    StableErrorCode.STR_DISK_FULL,
    StableErrorCode.STR_PERMISSION_DENIED,
    StableErrorCode.NET_CONNECT_FAILED,
    StableErrorCode.NET_TIMEOUT,
    StableErrorCode.NET_PROTOCOL_ERROR,
    StableErrorCode.AUTH_MISSING_KEY,
    StableErrorCode.AUTH_INVALID_KEY,
    StableErrorCode.AUTH_FORBIDDEN,
    StableErrorCode.INT_UNEXPECTED_EXCEPTION,
    StableErrorCode.INT_CORRUPTED_STATE -> GuidanceFailure.UNSPECIFIED
}

/** Wire code token, e.g. `MDL_CORRUPT_BUNDLE` / `TIM_EXECUTION_TIMEOUT`, as written by every layer. */
private val wireErrorCodeToken =
    Regex("\\b(?:VAL|CAP|MDL|RT|NAT|REQ|CNC|TIM|STR|NET|AUTH|INT)_[A-Z0-9_]+\\b")

/** HTTP status embedded in prose: `HTTP 429`, `status=503`, `code: 401`. */
private val httpStatusToken = Regex("(?i)\\b(?:http|status|statuscode|code)\\s*[:=]?\\s*[45]\\d{2}\\b")

/**
 * Evidence that survives translation: wire codes and HTTP statuses carried inside the message. Both
 * are machine identifiers, so the same turn classifies the same way in every locale.
 */
private fun failureForWireText(message: String): GuidanceFailure? {
    val codes = wireErrorCodeToken.findAll(message)
        .mapNotNull { stableErrorCodeOf(it.value) }
        .toList()
    if (codes.isNotEmpty()) {
        if (codes.any { it.isCancellation() }) return null
        // A recognised code proves the turn failed even when its category is "unknown".
        return codes.mapNotNull { failureForCode(it) }.firstOrNull() ?: GuidanceFailure.UNSPECIFIED
    }
    return if (httpStatusToken.containsMatchIn(message)) GuidanceFailure.UNSPECIFIED else null
}

// ---- 过渡期：仅剩的一处本地化取值来源 ------------------------------------------------
// `statusMessage` 的生产方目前在 app 模块里直接写 Kotlin 字面量（`statusMessage = "…"`），这些消息
// 既不携带 StableErrorCode，也不携带任何 wire 码。在它们改成“码 + 文案”一起发布之前，这组状态词
// 是它们留下的唯一证据。因此它被限制在这一个函数里：上面的分支只判断 GuidanceFailure，不判断措辞；
// 生产方一旦发出错误码，这个函数连同下面的词表一起删除。
private val statusFailureWords = listOf("失败", "不完整", "不可用", "不支持", "无效", "必须", "请先选择", "超过")
private val statusEnglishPromptWords = listOf("请使用英文")
private val statusEnglishPromptPrefixes = listOf("请使用英文", "当前模型仅支持英文")
private val statusModelNotReadyPrefixes = listOf("请先在模型")
private val statusModelNotReadyWords = listOf("未加载模型")
private val statusIntegrityWords = listOf("不完整", "组件校验失败")
private val statusSettingsWords = listOf("尺寸", "CFG", "Seed", "采样器", "强度", "参数")
private val statusInputWords = listOf("请先选择", "不支持此生成方式")
private val statusProcessWords = listOf("分词", "隔离进程", "超时", "卡住")
private val statusProcessIdentifiers = listOf("Binder", "worker")

private fun String.containsAnyOf(words: List<String>, ignoreCase: Boolean = false): Boolean =
    words.any { contains(it, ignoreCase = ignoreCase) }

private fun String.startsWithAnyOf(prefixes: List<String>): Boolean = prefixes.any { startsWith(it) }

/**
 * Transitional classification for messages that exist only as localized prose; see the note above.
 * Decision for decision, this is the localized `contains` chain it replaces, so no Chinese-locale
 * guidance is lost while producers migrate to codes. It never produces the copy: the notice itself
 * always comes from [noticeFor].
 */
private fun failureForTransitionalStatusText(message: String): GuidanceFailure? {
    if (message.startsWithAnyOf(statusModelNotReadyPrefixes) ||
        message.containsAnyOf(statusModelNotReadyWords)
    ) {
        return GuidanceFailure.MODEL_NOT_READY
    }
    val looksLikeFailure = message.containsAnyOf(statusFailureWords) ||
        message.containsAnyOf(statusEnglishPromptWords) ||
        message.startsWithAnyOf(statusEnglishPromptPrefixes) ||
        message.containsAnyOf(statusProcessWords) ||
        message.containsAnyOf(statusProcessIdentifiers, ignoreCase = true)
    if (!looksLikeFailure) return null
    return when {
        message.containsAnyOf(statusIntegrityWords) -> GuidanceFailure.MODEL_INTEGRITY
        message.startsWithAnyOf(statusEnglishPromptPrefixes) -> GuidanceFailure.PROMPT_LANGUAGE
        message.containsAnyOf(statusSettingsWords) -> GuidanceFailure.GENERATION_SETTINGS
        message.containsAnyOf(statusInputWords) -> GuidanceFailure.GENERATION_INPUT
        message.containsAnyOf(statusProcessWords) ||
            message.containsAnyOf(statusProcessIdentifiers, ignoreCase = true) ->
            GuidanceFailure.LOCAL_PROCESS
        else -> GuidanceFailure.UNSPECIFIED
    }
}

@Composable
internal fun GuidanceNotice(
    message: String,
    onModels: () -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Machine-readable cause when the producer has one. Pass it and the notice is chosen from the
     * code alone, so an English turn is classified exactly like a Chinese one; leave it null for
     * producers that still only publish text.
     */
    code: StableErrorCode? = null
) {
    val clipboard = LocalClipboard.current
    val notice = userNotice(message, code) ?: return
    // 文案在 composable 顶层解析：详情对话框的 onClick / onDismissRequest 回调不是 composable
    // 作用域，在那里调 stringResource 编译不过，所以先把要用的几条取出来。
    val actionLabel = stringResource(notice.action.labelRes)
    val detailsLabel = stringResource(R.string.user_guidance_details)
    val closeLabel = stringResource(R.string.user_guidance_close)
    val errorDetailsTitle = stringResource(R.string.user_guidance_error_details_title)
    val detailsCopiedNotice = stringResource(R.string.user_guidance_details_copied)
    val copyDetailsLabel = stringResource(R.string.user_guidance_copy_details)
    val backLabel = stringResource(R.string.user_guidance_back)
    var showDetails by rememberSaveable(message) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(notice.problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleSmall)
        Text(notice.nextStep, style = MaterialTheme.typography.bodySmall)
        Row {
            McaButton(style = McaButtonStyle.Text,onClick = {
                when (notice.action) {
                    GuidanceAction.MODELS -> onModels()
                    GuidanceAction.EDIT -> onEdit()
                    GuidanceAction.DETAILS -> showDetails = true
                }
            }) { Text(actionLabel) }
            if (notice.action != GuidanceAction.DETAILS) {
                McaButton(style = McaButtonStyle.Text,onClick = { showDetails = true }) { Text(detailsLabel) }
            }
            McaButton(style = McaButtonStyle.Text,onClick = onDismiss) { Text(closeLabel) }
        }
    }
    if (showDetails) {
        // This owner lives with the modal; root Activity feedback is behind its window.
        val detailsFeedback = rememberMcaFeedbackState()
        val scope = rememberCoroutineScope()
        McaDialog(
            onDismissRequest = { showDetails = false },
            title = { Text(errorDetailsTitle) },
            text = {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(message, modifier = Modifier.verticalScroll(rememberScrollState()))
                }
            },
            confirmButton = {
                Row {
                    McaButton(style = McaButtonStyle.Text,
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(
                                    ClipEntry(ClipData.newPlainText("MCA", message))
                                )
                                detailsFeedback.post(detailsCopiedNotice)
                            }
                        }
                    ) { Text(copyDetailsLabel) }
                    McaButton(style = McaButtonStyle.Text,onClick = { showDetails = false }) { Text(backLabel) }
                    McaFeedbackPopup(detailsFeedback)
                }
            }
        )
    }
}

@Composable
internal fun QuickStartDialog(onDismiss: () -> Unit, onChooseModel: () -> Unit) {
    var images by rememberSaveable { mutableStateOf(false) }
    McaDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.user_guidance_quick_start_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row {
                    McaChip(
                        selected = !images,
                        onClick = { images = false },
                        label = { Text(stringResource(R.string.user_guidance_mode_chat)) }
                    )
                    McaChip(
                        selected = images,
                        onClick = { images = true },
                        label = { Text(stringResource(R.string.user_guidance_mode_image)) }
                    )
                }
                Text(
                    if (images) stringResource(R.string.user_guidance_steps_image)
                    else stringResource(R.string.user_guidance_steps_chat)
                )
                Text(
                    if (images) stringResource(R.string.user_guidance_note_image)
                    else stringResource(R.string.user_guidance_note_chat)
                )
            }
        },
        confirmButton = {
            McaButton(style = McaButtonStyle.Text,onClick = onChooseModel) {
                Text(stringResource(R.string.user_guidance_open_recommendations))
            }
        },
        dismissButton = {
            McaButton(style = McaButtonStyle.Text,onClick = onDismiss) {
                Text(stringResource(R.string.user_guidance_close))
            }
        }
    )
}
