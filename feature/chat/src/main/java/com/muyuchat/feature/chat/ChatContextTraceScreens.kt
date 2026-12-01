package com.muyuchat.feature.chat

import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource

// P9/S10：从 ChatChromeScreens.kt 等值移出的上下文装配追踪解析与展示簇。
// 原样逐字迁移，未做行为改动；跨区入口按协议提升为 internal。
// P9/S10: private→internal（作为提升入口函数的签名类型需要同等可见性）
internal data class ContextTraceSource(
    val sourceId: String,
    val ownerId: String,
    val scope: String?,
    val excerpt: String,
    val estimatedTokens: Int,
    val reason: String,
    val lexicalScore: Int? = null,
    val excerptTruncated: Boolean = false,
    val excerptSha256: String? = null,
    /**
     * Owner name recorded when the trace was written: the world-book name for lore sources, the
     * knowledge-base name for knowledge sources.
     *
     * This is what lets the panel name the source even after it was deleted: the persisted name is
     * the only fact left. Old traces have no name and fall back to the live library lookup, then to
     * a readable placeholder — never to the raw id.
     */
    val ownerName: String? = null,
    /**
     * Document title recorded with a knowledge source, so the detail line can print the file name
     * instead of a document id even when the document no longer exists.
     */
    val documentName: String? = null
)

/**
 * Live id → name lookups the panel may use when a trace carries no recorded name.
 *
 * Empty by default so every existing call site (previews, tests, older dialogs) keeps compiling and
 * simply degrades to the recorded name / placeholder copy.
 */
internal data class ContextTraceLibraryNames(
    val worldBookNames: Map<String, String> = emptyMap(),
    val knowledgeBaseNames: Map<String, String> = emptyMap()
) {
    fun nameOf(ownerId: String, isKnowledge: Boolean): String? =
        (if (isKnowledge) knowledgeBaseNames else worldBookNames)[ownerId]?.takeIf { it.isNotBlank() }

    val isEmpty: Boolean get() = worldBookNames.isEmpty() && knowledgeBaseNames.isEmpty()
}

/** Which library a trace source came from; it selects the detail template and the fallback copy. */
internal enum class ContextTraceOwnerKind {
    WORLD_BOOK,
    KNOWLEDGE_BASE
}

/** Where the printed owner name came from; ABSENT means neither the trace nor a library had one. */
internal enum class ContextTraceNameSource {
    RECORDED,
    LIVE_LIBRARY,
    ABSENT
}

/**
 * One shortened id in a detail line.
 *
 * [value] is the printable breadcrumb (`#123456`) or null when the trace carried no id at all. The
 * renderer prints [MISSING_RES] in that case, so the fallback word stays translated and no branch
 * here depends on localized copy.
 */
internal data class ContextTraceShortId(val value: String?) {
    companion object {
        /** Resource printed in place of an id the trace never carried. */
        @StringRes
        val MISSING_RES: Int = R.string.chat_context_trace_id_unknown
    }
}

/**
 * Detail line of one trace source, kept as structured parts instead of a finished sentence.
 *
 * The composable formats [template] with stringResource and the already-shortened ids, so the panel
 * cannot print a raw uuid and the branch that chose the line stays machine readable.
 */
internal sealed interface ContextTraceDetailLine {
    /** Detail template resource of this line. */
    @get:StringRes
    val template: Int

    /** World book line: a scope marker plus the entry breadcrumb. */
    data class WorldBook(
        @StringRes val scopeRes: Int,
        val entryShortId: ContextTraceShortId
    ) : ContextTraceDetailLine {
        override val template: Int get() = R.string.chat_context_trace_detail_world_book
    }

    /** Knowledge line: a recorded document title (or a short id) plus the chunk breadcrumb. */
    data class Knowledge(
        val documentName: String?,
        val documentShortId: ContextTraceShortId,
        val chunkShortId: ContextTraceShortId
    ) : ContextTraceDetailLine {
        override val template: Int get() = R.string.chat_context_trace_detail_knowledge
    }
}

/**
 * What the panel prints for one source: a title and a detail line, both resolved at render time.
 *
 * Nothing in this type is localized text. [ownerName] is user data copied from the trace or the live
 * library, ids are shortened breadcrumbs, and every fallback copy is a resource id in [titleRes] or
 * [ContextTraceShortId.MISSING_RES].
 */
internal data class ContextTraceOwnerLabel(
    val kind: ContextTraceOwnerKind,
    /** Where [ownerName] came from; see [ContextTraceNameSource]. */
    val nameSource: ContextTraceNameSource,
    /** Recorded or live library name: user data, never localized. Null only when [nameSource] is ABSENT. */
    val ownerName: String?,
    /** True when the trace has a name but the supplied live library no longer holds the owner id. */
    val goneFromLibrary: Boolean,
    /** True when the caller supplied a live library with at least one name. */
    val librarySupplied: Boolean,
    /** True when the trace carries a non-blank owner id, so a live library could have matched it. */
    val ownerIdKnown: Boolean,
    val detail: ContextTraceDetailLine
) {
    /**
     * Title template resource.
     *
     * Null means the title is [ownerName] printed verbatim: a plain recorded or live name is user
     * data and must not be routed through a format resource. Every other case, the unnamed fallbacks
     * included, is a resource id so the copy follows the UI language.
     */
    @get:StringRes
    val titleRes: Int?
        get() = when {
            goneFromLibrary -> R.string.chat_context_trace_owner_gone
            nameSource != ContextTraceNameSource.ABSENT -> null
            librarySupplied && ownerIdKnown -> when (kind) {
                ContextTraceOwnerKind.WORLD_BOOK ->
                    R.string.chat_context_trace_owner_unnamed_world_book_no_recorded_name
                ContextTraceOwnerKind.KNOWLEDGE_BASE ->
                    R.string.chat_context_trace_owner_unnamed_knowledge_base_no_recorded_name
            }
            else -> when (kind) {
                ContextTraceOwnerKind.WORLD_BOOK -> R.string.chat_context_trace_owner_unnamed_world_book
                ContextTraceOwnerKind.KNOWLEDGE_BASE ->
                    R.string.chat_context_trace_owner_unnamed_knowledge_base
            }
        }

    /** Values substituted into [titleRes] in order; empty when that template has no placeholder. */
    val titleArgs: List<String>
        get() = if (goneFromLibrary) listOf(ownerName.orEmpty()) else emptyList()
}

// P9/S10: private→internal（作为提升入口函数的签名类型需要同等可见性）
internal data class ContextTraceDetail(
    val rolePromptHash: String,
    val assembledHash: String,
    val tokenBudget: Int,
    val retrievalType: String,
    val selectedWorldBooks: List<ContextTraceSource>,
    val skippedWorldBooks: List<ContextTraceSource>,
    val selectedKnowledge: List<ContextTraceSource>,
    val skippedKnowledge: List<ContextTraceSource>,
    val omittedSourceCount: Int = 0
)

private fun JSONObject.traceText(key: String): String =
    (get(key) as? String)?.takeIf(String::isNotBlank) ?: error("Invalid context trace field: $key")

private fun JSONObject.traceCount(key: String): Int =
    ((get(key) as? Number)?.toInt() ?: error("Invalid context trace field: $key"))
        .also { require(it >= 0) }

// P9/S10: private→internal（跨文件被 ChatChromeScreens 复合区引用）
internal fun parseContextAssemblyTrace(raw: String?): ContextTraceDetail? {
    if (raw.isNullOrBlank() || raw.length > 4_000_000) return null
    return runCatching {
        val root = JSONObject(raw)
        require(root.traceCount("schemaVersion") == 1)
        fun worldSources(key: String): List<ContextTraceSource> {
            val array = root.getJSONArray(key)
            require(array.length() <= 4096)
            return List(array.length()) { index ->
                val source = array.getJSONObject(index)
                ContextTraceSource(
                    sourceId = source.traceText("entryId"),
                    ownerId = source.traceText("bookId"),
                    scope = source.traceText("scope"),
                    excerpt = source.traceText("excerpt"),
                    estimatedTokens = source.traceCount("estimatedTokens"),
                    reason = source.traceText("reason"),
                    excerptTruncated = source.optBoolean("excerptTruncated", false),
                    excerptSha256 = source.optString("excerptSha256").takeIf(String::isNotBlank),
                    // Absent in traces written before the name was persisted; optString returns ""
                    // for a missing key and must not become a "null" name.
                    ownerName = source.optString("bookName").takeIf(String::isNotBlank)
                )
            }
        }
        fun knowledgeSources(key: String): List<ContextTraceSource> {
            val array = root.getJSONArray(key)
            require(array.length() <= 4096)
            return List(array.length()) { index ->
                val source = array.getJSONObject(index)
                ContextTraceSource(
                    sourceId = source.traceText("chunkId"),
                    ownerId = source.traceText("knowledgeBaseId"),
                    scope = source.traceText("documentId"),
                    excerpt = source.traceText("excerpt"),
                    estimatedTokens = source.traceCount("estimatedTokens"),
                    reason = source.traceText("reason"),
                    lexicalScore = source.traceCount("lexicalScore"),
                    excerptTruncated = source.optBoolean("excerptTruncated", false),
                    excerptSha256 = source.optString("excerptSha256").takeIf(String::isNotBlank),
                    // Recorded names win so a deleted base/document still reads by name; absent in
                    // traces written before the names were persisted.
                    ownerName = source.optString("knowledgeBaseName").takeIf(String::isNotBlank),
                    documentName = source.optString("documentName").takeIf(String::isNotBlank)
                )
            }
        }
        ContextTraceDetail(
            rolePromptHash = root.traceText("rolePromptHash"),
            assembledHash = root.traceText("assembledHash"),
            tokenBudget = root.traceCount("tokenBudget"),
            retrievalType = root.traceText("retrievalType"),
            selectedWorldBooks = worldSources("selectedWorldBookSources"),
            skippedWorldBooks = worldSources("skippedWorldBookSources"),
            selectedKnowledge = knowledgeSources("selectedKnowledgeSources"),
            skippedKnowledge = knowledgeSources("skippedKnowledgeSources"),
            omittedSourceCount = root.optInt("omittedSourceCount", 0).coerceAtLeast(0)
        )
    }.getOrNull()
}

// i18n：这一簇纯函数只产出资源 id 与结构化字段（kind、nameSource、scopeRes、短 id），不产出任何
// 给人看的文案；中英文案都在 values/ 与 values-en/ 的同名条目里，渲染时才由 stringResource 解析。
// 判据一律是机器可读信号：记录名 / 现查名 / 上游 scope 键，换界面语言不会改变任何分支。
/**
 * Resolves the readable owner of one trace source.
 *
 * Order, and why: the name recorded in the trace wins — it is the only fact that survives the book
 * being deleted; otherwise the live library lookup is used; otherwise an unnamed-but-readable title
 * resource is used. The raw id never becomes the title; it is shortened into the detail line at
 * most, so the panel cannot show `958c34f-…` as if it were a name.
 */
internal fun contextTraceOwnerLabel(
    source: ContextTraceSource,
    isKnowledge: Boolean,
    names: ContextTraceLibraryNames = ContextTraceLibraryNames()
): ContextTraceOwnerLabel {
    val kind = if (isKnowledge) {
        ContextTraceOwnerKind.KNOWLEDGE_BASE
    } else {
        ContextTraceOwnerKind.WORLD_BOOK
    }
    val recorded = source.ownerName?.takeIf { it.isNotBlank() }
    val live = names.nameOf(source.ownerId, isKnowledge)
    val resolved = recorded ?: live
    val nameSource = when {
        recorded != null -> ContextTraceNameSource.RECORDED
        live != null -> ContextTraceNameSource.LIVE_LIBRARY
        else -> ContextTraceNameSource.ABSENT
    }
    val ownerIdKnown = source.ownerId.isNotBlank()
    // Only claim "gone" when a real library was supplied and this id is not in it; otherwise the
    // empty default would mark every historical trace as missing.
    val goneFromLibrary = recorded != null &&
        live == null &&
        !names.isEmpty &&
        ownerIdKnown
    val detail = if (isKnowledge) {
        ContextTraceDetailLine.Knowledge(
            documentName = source.documentName?.takeIf { it.isNotBlank() },
            documentShortId = shortTraceId(source.scope),
            chunkShortId = shortTraceId(source.sourceId)
        )
    } else {
        ContextTraceDetailLine.WorldBook(
            scopeRes = contextTraceScopeLabel(source.scope),
            entryShortId = shortTraceId(source.sourceId)
        )
    }
    return ContextTraceOwnerLabel(
        kind = kind,
        nameSource = nameSource,
        ownerName = resolved,
        goneFromLibrary = goneFromLibrary,
        librarySupplied = !names.isEmpty,
        ownerIdKnown = ownerIdKnown,
        detail = detail
    )
}

/**
 * `global/assistant/chat` → scope marker resource; unknown upstream values stay readable instead of
 * blank. The branch key is the backend scope string, never a translated label.
 */
@StringRes
internal fun contextTraceScopeLabel(scope: String?): Int = when (scope?.trim()?.lowercase()) {
    "global" -> R.string.chat_context_trace_scope_global
    "assistant" -> R.string.chat_context_trace_scope_assistant
    "chat" -> R.string.chat_context_trace_scope_chat
    null, "" -> R.string.chat_context_trace_scope_unknown
    else -> R.string.chat_context_trace_scope_other
}

/**
 * Shortens an id for a detail line: a UUID keeps only its last 6 characters behind a `#`, while an
 * already-short id is shown as is. A blank id yields a null [ContextTraceShortId.value] so the
 * renderer prints the translated [ContextTraceShortId.MISSING_RES] instead of "null".
 */
internal fun shortTraceId(id: String?): ContextTraceShortId {
    val trimmed = id?.trim().orEmpty()
    if (trimmed.isEmpty()) return ContextTraceShortId(null)
    val shortened = if (trimmed.length <= 12) "#$trimmed" else "#${trimmed.takeLast(6)}"
    return ContextTraceShortId(shortened)
}

@Composable
// P9/S10: private→internal（跨文件被 ChatChromeScreens 复合区引用）
internal fun ContextAssemblyTraceDialog(
    trace: ContextTraceDetail,
    onDismiss: () -> Unit,
    /** Live library names; empty means "only what the trace recorded". */
    names: ContextTraceLibraryNames = ContextTraceLibraryNames()
) {
    // i18n: 弹窗槽位 lambda、按钮和 LazyColumn 的 header 分处不同 composable 作用域，
    // 整屏文案先在本 composable 顶层取好，再作为普通 String 往下传；数值一律走位置占位符。
    val dialogTitle = stringResource(R.string.chat_context_trace_screens_dialog_title)
    val closeLabel = stringResource(R.string.chat_context_trace_screens_close)
    val retrievalLexical = stringResource(R.string.chat_context_trace_screens_retrieval_lexical)
    val retrievalLine = stringResource(
        R.string.chat_context_trace_screens_retrieval_label,
        if (trace.retrievalType == "lexical") retrievalLexical else trace.retrievalType
    )
    val budgetLine = stringResource(R.string.chat_context_trace_screens_budget, trace.tokenBudget)
    val omittedLine = pluralStringResource(R.plurals.chat_context_trace_screens_omitted_p, trace.omittedSourceCount, trace.omittedSourceCount)
    val rolePromptHashLine = stringResource(
        R.string.chat_context_trace_screens_role_prompt_hash, trace.rolePromptHash
    )
    val assembledHashLine = stringResource(
        R.string.chat_context_trace_screens_assembled_hash, trace.assembledHash
    )
    val selectedWorldBooksHeader = stringResource(
        R.string.chat_context_trace_screens_section_selected_world_books, trace.selectedWorldBooks.size
    )
    val skippedWorldBooksHeader = stringResource(
        R.string.chat_context_trace_screens_section_skipped_world_books, trace.skippedWorldBooks.size
    )
    val selectedKnowledgeHeader = stringResource(
        R.string.chat_context_trace_screens_section_selected_knowledge, trace.selectedKnowledge.size
    )
    val skippedKnowledgeHeader = stringResource(
        R.string.chat_context_trace_screens_section_skipped_knowledge, trace.skippedKnowledge.size
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(retrievalLine, style = MaterialTheme.typography.bodySmall)
                        Text(budgetLine, style = MaterialTheme.typography.bodySmall)
                        if (trace.omittedSourceCount > 0) {
                            Text(omittedLine, style = MaterialTheme.typography.bodySmall)
                        }
                        SelectionContainer {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(rolePromptHashLine, style = MaterialTheme.typography.labelSmall)
                                Text(assembledHashLine, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                contextTraceSection(selectedWorldBooksHeader, trace.selectedWorldBooks, isKnowledge = false, names = names)
                contextTraceSection(skippedWorldBooksHeader, trace.skippedWorldBooks, isKnowledge = false, names = names)
                contextTraceSection(selectedKnowledgeHeader, trace.selectedKnowledge, isKnowledge = true, names = names)
                contextTraceSection(skippedKnowledgeHeader, trace.skippedKnowledge, isKnowledge = true, names = names)
            }
        },
        confirmButton = { McaButton(style = McaButtonStyle.Text,onClick = onDismiss) { Text(closeLabel) } }
    )
}

private fun androidx.compose.foundation.lazy.LazyListScope.contextTraceSection(
    header: String,
    sources: List<ContextTraceSource>,
    isKnowledge: Boolean,
    names: ContextTraceLibraryNames
) {
    item {
        HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
        // item 的 content 本身是 @Composable，分区标题的计数文案已在弹窗侧解析好。
        Text(header, modifier = Modifier.padding(top = 8.dp),
            style = MaterialTheme.typography.titleSmall)
    }
    if (sources.isEmpty()) {
        item {
            Text(stringResource(R.string.chat_context_trace_screens_empty), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        itemsIndexed(
            items = sources,
            key = { index, source -> "$header:$index:${source.sourceId}:${source.ownerId}:${source.reason}" },
            contentType = { _, _ -> "context_trace_source" }
        ) { _, source ->
            // Resolved once per source: the panel used to print bookId/documentId, which is what
            // the user reported as "显示的是 UUID 不是名字".
            val ownerLabel = contextTraceOwnerLabel(source, isKnowledge, names)
            // i18n: 标题与详情行在 items 的 composable 作用域里解析；纯函数只给出资源 id 和短 id。
            val ownerTitle = contextTraceOwnerTitleText(ownerLabel)
            val ownerDetail = contextTraceDetailLineText(ownerLabel.detail)
            // i18n: 原因行在 items 的 composable 内容里解析；contextTraceReasonLabelRes 只把
            // 后端稳定英文键（constant、keyword 等）映射成资源 id，纯函数里不放文案。
            val reasonLabel = stringResource(contextTraceReasonLabelRes(source.reason))
            val lexicalScore = source.lexicalScore
            val reasonLine = if (lexicalScore != null) {
                stringResource(
                    R.string.chat_context_trace_screens_source_reason_lexical,
                    reasonLabel, source.reason, source.estimatedTokens, lexicalScore
                )
            } else {
                stringResource(
                    R.string.chat_context_trace_screens_source_reason,
                    reasonLabel, source.reason, source.estimatedTokens
                )
            }
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(ownerTitle,
                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(ownerDetail,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(reasonLine,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(source.excerpt, style = MaterialTheme.typography.bodySmall)
                        if (source.excerptTruncated) {
                            Text(
                                stringResource(
                                    R.string.chat_context_trace_screens_excerpt_truncated,
                                    source.excerptSha256.orEmpty()
                                ),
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

/**
 * 来源原因键到标签资源的映射。
 *
 * 分支判据是后端写入的稳定英文键（constant、keyword、budget、lexical_match、
 * budget_or_limit），不是中文文案，所以这里只做键到资源 id 的映射；真正取字留给
 * composable 作用域里的 `stringResource`，纯函数本身依旧不碰 Context。
 */
private fun contextTraceReasonLabelRes(reason: String): Int = when (reason) {
    "constant" -> R.string.chat_context_trace_screens_reason_constant
    "keyword" -> R.string.chat_context_trace_screens_reason_keyword
    "budget" -> R.string.chat_context_trace_screens_reason_budget
    "lexical_match" -> R.string.chat_context_trace_screens_reason_lexical_match
    "budget_or_limit" -> R.string.chat_context_trace_screens_reason_budget_or_limit
    else -> R.string.chat_context_trace_screens_reason_default
}

/**
 * Title of one source, resolved from the resource the pure function chose.
 *
 * A null [ContextTraceOwnerLabel.titleRes] means the title is the owner name itself, which is user
 * data rather than copy; every other title comes from a template plus [ContextTraceOwnerLabel.titleArgs].
 */
@Composable
private fun contextTraceOwnerTitleText(label: ContextTraceOwnerLabel): String {
    val template = label.titleRes ?: return label.ownerName.orEmpty()
    return stringResource(template, *label.titleArgs.toTypedArray())
}

/** Detail line of one source: the template picked above, formatted with its non-localized parts. */
@Composable
private fun contextTraceDetailLineText(detail: ContextTraceDetailLine): String = when (detail) {
    is ContextTraceDetailLine.WorldBook -> stringResource(
        detail.template,
        stringResource(detail.scopeRes),
        contextTraceShortIdText(detail.entryShortId)
    )
    is ContextTraceDetailLine.Knowledge -> stringResource(
        detail.template,
        detail.documentName ?: contextTraceShortIdText(detail.documentShortId),
        contextTraceShortIdText(detail.chunkShortId)
    )
}

/** Prints a shortened id, or the translated placeholder when the trace carried none. */
@Composable
private fun contextTraceShortIdText(id: ContextTraceShortId): String =
    id.value ?: stringResource(ContextTraceShortId.MISSING_RES)
