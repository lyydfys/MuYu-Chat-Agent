package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.Role
import com.muyuchat.core.engine.localContextWindowBudget
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

data class ContextAssemblyTrace(
    val rolePromptHash: String,
    val selectedWorldBookSources: List<WorldBookSource>,
    val skippedWorldBookSources: List<WorldBookSource>,
    val selectedKnowledgeSources: List<KnowledgeSource>,
    val skippedKnowledgeSources: List<KnowledgeSource>,
    val tokenBudget: Int,
    val assembledHash: String
) {
    fun toJsonString(): String {
        // Trace storage has its own budget; it must never grow with every skipped source.
        val budget = TraceStorageBudget()
        val selectedWorld = worldBookJson(selectedWorldBookSources, budget)
        val selectedKnowledge = knowledgeJson(selectedKnowledgeSources, budget)
        val skippedWorld = worldBookJson(skippedWorldBookSources, budget)
        val skippedKnowledge = knowledgeJson(skippedKnowledgeSources, budget)
        return JSONObject()
            .put("schemaVersion", 1)
            .put("retrievalType", "lexical")
            .put("rolePromptHash", rolePromptHash.take(64))
            .put("tokenBudget", tokenBudget)
            .put("assembledHash", assembledHash.take(64))
            .put("selectedWorldBookSources", selectedWorld)
            .put("skippedWorldBookSources", skippedWorld)
            .put("selectedKnowledgeSources", selectedKnowledge)
            .put("skippedKnowledgeSources", skippedKnowledge)
            .put("omittedSourceCount", selectedWorldBookSources.size.toLong() + skippedWorldBookSources.size +
                selectedKnowledgeSources.size + skippedKnowledgeSources.size -
                selectedWorld.length() - skippedWorld.length() - selectedKnowledge.length() - skippedKnowledge.length())
            .toString()
    }

    private fun worldBookJson(sources: List<WorldBookSource>, budget: TraceStorageBudget): JSONArray = JSONArray().apply {
        sources.take(64).forEach { source ->
            if (source.bookId.length <= 512 && source.entryId.length <= 512) {
                val json = JSONObject()
                    .put("bookId", source.bookId).put("entryId", source.entryId)
                    .put("scope", source.scope.wireName)
                    .put("estimatedTokens", source.estimatedTokens).put("reason", source.reason.take(256))
                // Persisted so the "上下文来源" panel names the book instead of printing its UUID,
                // and keeps naming it after the book was deleted. Omitted (never JSON null) when
                // the name is unknown, so the reader can tell "no name recorded" from "named null".
                boundedTraceName(source.bookName)?.let { json.put("bookName", it) }
                budget.append(this, source.excerpt, json)
            }
        }
    }

    private fun knowledgeJson(sources: List<KnowledgeSource>, budget: TraceStorageBudget): JSONArray = JSONArray().apply {
        sources.take(64).forEach { source ->
            if (source.knowledgeBaseId.length <= 512 && source.documentId.length <= 512 && source.chunkId.length <= 512) {
                val json = JSONObject()
                    .put("knowledgeBaseId", source.knowledgeBaseId).put("documentId", source.documentId)
                    .put("chunkId", source.chunkId)
                    .put("lexicalScore", source.lexicalScore).put("estimatedTokens", source.estimatedTokens)
                    .put("reason", source.reason.take(256))
                // Persisted like the world-book name: the panel names the base and the document, and
                // keeps naming them after either was deleted. Omitted (never JSON null) when unknown.
                boundedTraceName(source.baseName)?.let { json.put("knowledgeBaseName", it) }
                boundedTraceName(source.documentName)?.let { json.put("documentName", it) }
                budget.append(this, source.excerpt, json)
            }
        }
    }

    private class TraceStorageBudget {
        private var remainingBytes = 126 * 1024

        fun append(array: JSONArray, excerpt: String, source: JSONObject) {
            val end = minOf(excerpt.length, 2048).let { end ->
                if (end < excerpt.length && end > 0 && excerpt[end - 1].isHighSurrogate()) end - 1 else end
            }
            source.put("excerpt", excerpt.substring(0, end))
                .put("excerptTruncated", end < excerpt.length)
                .put("excerptLength", excerpt.length)
                .put("excerptSha256", MessageDigest.getInstance("SHA-256")
                    .digest(excerpt.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) })
            val bytes = source.toString().toByteArray(Charsets.UTF_8).size + 1
            if (bytes <= remainingBytes) {
                array.put(source)
                remainingBytes -= bytes
            }
        }
    }
}

/**
 * A book/base name as it may be stored inside a trace: one line, bounded, blank-collapsed.
 *
 * The trace is persisted per assistant message, so an unbounded or multi-line name would both
 * inflate storage and break the single-line detail row the panel renders.
 */
internal fun boundedTraceName(value: String?): String? = value
    ?.replace('\n', ' ')
    ?.replace('\r', ' ')
    ?.replace(Regex("\\s{2,}"), " ")
    ?.trim()
    ?.take(MCA_TRACE_NAME_MAX_CHARS)
    ?.takeIf { it.isNotBlank() }

/** Longest name kept in a trace; longer names are cut, never dropped. */
internal const val MCA_TRACE_NAME_MAX_CHARS = 120

/**
 * The projection of a chat transcript into the messages the model may see.
 *
 * Rules, in order:
 *  - `agentTrace == null` → the message is returned as the *same instance*, so a pure role-chat
 *    transcript comes back identical (no copy, no field touched, no state change).
 *  - `agentTrace.kind == "summary"` **and** a non-blank `finalSummary` → kept, with the raw content
 *    replaced by the summary. The trace itself is preserved so a later stage can still recognise
 *    the message as agent-produced.
 *  - everything else carrying a trace → dropped.
 *
 * The mapping is applied before budgets, retrieval and the trace hash, so every downstream rule
 * sees exactly the list the model sees.
 */
internal fun List<ChatMessage>.agentContextProjection(): List<ChatMessage> {
    if (none { it.agentTrace != null }) return this
    return mapNotNull { message ->
        val trace = message.agentTrace ?: return@mapNotNull message
        if (!trace.carriesContextSummary) return@mapNotNull null
        val summary = trace.finalSummary
        if (message.content == summary) message else message.copy(content = summary)
    }
}

data class ChatRuntimeContextPlan(
    val runtimeSystemContext: String = "",
    val worldBook: WorldBookSelection = WorldBookSelection(),
    val knowledge: KnowledgeRetrieval = KnowledgeRetrieval(),
    val tokenBudget: Int = 0,
    val trace: ContextAssemblyTrace? = null,
    /** Absolute-depth preset prompts, inserted into the request message list by the caller. */
    val presetDepthInjections: List<WorldBookDepthInjection> = emptyList(),
    /** World-book entries Tavern places before/after the character card. */
    val beforeCharacterContext: String = "",
    val afterCharacterContext: String = "",
    /** World-book entries around the author-note slot (MCA's long-term memory block). */
    val beforeAuthorNoteContext: String = "",
    val afterAuthorNoteContext: String = "",
    /** World-book entries around the card's example-dialogue section. */
    val beforeExamplesContext: String = "",
    val afterExamplesContext: String = "",
    /** Tavern preset `system_prompt`, placed before the role card by the request builder. */
    val presetSystemPrompt: String = "",
    /** Tavern preset `assistant_prefill`, appended as a trailing assistant turn for this request. */
    val presetAssistantPrefill: String = "",
    /** Tavern preset `wrap_in_quotes`, applied to user turns in this request. */
    val presetWrapInQuotes: Boolean = false,
    /** Tavern `use_sysprompt`; false omits the character-card system prompt. */
    val useSysprompt: Boolean = true,
    /** Tavern `continue_prefill`: keep the preset prefill when continuing a partial answer. */
    val presetContinuePrefill: Boolean = true
) {
    val hasContext: Boolean
        get() = runtimeSystemContext.isNotBlank()
}

/**
 * Keeps optional retrieval and lore under a bounded part of the actual loaded
 * context window. The plan stays request-scoped so it never inflates an
 * assistant's permanent system prompt or chat history.
 *
 * The sources arrive through [ChatContextSources], so this use case decides *how much* context may
 * be used and *in what order* it is combined, while storage decides *where* it comes from. It used
 * to take the two concrete stores, which is why it could not be tested without a real store.
 */
class ChatContextComposer(
    private val sources: ChatContextSources,
    private val activationStore: WorldBookActivationStore = WorldBookActivationStores.shared
) {
    internal fun compose(
        messages: List<ChatMessage>,
        params: GenerationParams,
        assistantId: String,
        chatSessionId: String?,
        knowledgeBaseIds: Set<String>,
        fileContextEnabled: Boolean = true,
        /** Active bound Tavern preset's expanded prompt bundle, or null when none applies. */
        presetPromptPlan: TavernPresetPromptPlan? = null
    ): ChatRuntimeContextPlan {
        // Agent turns are transcript, not conversation: a step/approval/question/artifact message
        // must never be replayed to the model, and a turn summary may replace its raw content.
        // The projection is applied only here, so every downstream rule (budgets, ordering, the
        // knowledge query, the trace) sees the same messages the model will see. Messages without
        // a trace are passed through unchanged: the role-chat path is byte-for-byte the same.
        val contextMessages = messages.agentContextProjection()
        val promptBudget = localContextWindowBudget(params.nCtx).promptBudgetTokens
        if (promptBudget <= 0) return ChatRuntimeContextPlan()
        // Tavern's default World Info budget is 25% of the usable context; knowledge retrieval is a
        // separate 10%. The old 12%/8% split (a fifth of the window, then 3:2) silently dropped
        // ordinary entries after one or two constant ones, which read as "the world book is dead".
        // These remain hard ceilings: the latest user turn and normal history keep the rest.
        val loreBudget = (promptBudget * WORLD_BOOK_BUDGET_PERCENT / 100)
            .coerceAtLeast(1)
            .coerceAtMost(promptBudget)
        val retrievalBudget = (promptBudget * KNOWLEDGE_BUDGET_PERCENT / 100)
            .coerceAtLeast(0)
            .coerceAtMost(promptBudget - loreBudget)
        val dynamicBudget = loreBudget + retrievalBudget
        val turnKey = contextMessages.asReversed()
            .firstOrNull { it.role == Role.USER }
            ?.let { "${it.createdAt}:${it.content.length}:${it.content.hashCode()}" }
        val books = sources.loadWorldBooks()
        val lore = activationStore.select(chatSessionId, turnKey) { activation ->
            WorldBookResolver.select(
                books = books,
                messages = contextMessages,
                assistantId = assistantId,
                chatSessionId = chatSessionId,
                tokenBudget = loreBudget,
                activation = activation
            )
        }
        val knowledge = if (fileContextEnabled) {
            val query = contextMessages.asReversed()
                .firstOrNull { it.role == Role.USER && it.content.isNotBlank() }
                ?.content
                ?.let(::boundedQuery)
                .orEmpty()
            sources.retrieveKnowledge(
                knowledgeBaseIds = knowledgeBaseIds,
                query = query,
                maxChunks = MAX_KNOWLEDGE_CHUNKS,
                tokenBudget = retrievalBudget
            )
        } else {
            // The role setting disables only document retrieval. World Book is
            // persona lore, so its scope and matching behavior stay unchanged.
            KnowledgeRetrieval()
        }
        val presetPrompt = presetPromptPlan?.render(
            worldBookContext = lore.context,
            maxChars = (promptBudget / 2).coerceIn(2_048, 24_000),
            includeSystemPrompt = false
        )
        val context = buildList {
            presetPrompt?.text?.takeIf { it.isNotBlank() }?.let(::add)
            // The preset may have placed world-book text at its own anchor. Only append the lore
            // block when no anchor did so, otherwise every world book would be sent twice.
            if (presetPrompt?.includesWorldBook != true) {
                lore.context.takeIf { it.isNotBlank() }?.let(::add)
            }
            knowledge.context.takeIf { it.isNotBlank() }?.let(::add)
        }.joinToString("\n\n")
        return ChatRuntimeContextPlan(
            runtimeSystemContext = context,
            worldBook = lore,
            knowledge = knowledge,
            tokenBudget = dynamicBudget,
            presetDepthInjections = presetPromptPlan?.depthInjections().orEmpty(),
            beforeCharacterContext = lore.beforeCharacterContext,
            afterCharacterContext = lore.afterCharacterContext,
            beforeAuthorNoteContext = lore.beforeAuthorNoteContext,
            afterAuthorNoteContext = lore.afterAuthorNoteContext,
            beforeExamplesContext = lore.beforeExamplesContext,
            afterExamplesContext = lore.afterExamplesContext,
            presetSystemPrompt = presetPromptPlan?.systemPrompt?.trim().orEmpty(),
            presetAssistantPrefill = presetPromptPlan?.assistantPrefill?.trim().orEmpty(),
            presetWrapInQuotes = presetPromptPlan?.wrapInQuotes == true,
            useSysprompt = presetPromptPlan?.useSysprompt ?: true,
            presetContinuePrefill = presetPromptPlan?.continuePrefill ?: true,
            trace = ContextAssemblyTrace(
                rolePromptHash = sha256(params.systemPrompt),
                selectedWorldBookSources = lore.selectedSources,
                skippedWorldBookSources = lore.skippedSources,
                selectedKnowledgeSources = knowledge.selectedSources,
                skippedKnowledgeSources = knowledge.skippedSources,
                tokenBudget = dynamicBudget,
                assembledHash = sha256(context)
            )
        )
    }

    private companion object {
        fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

        const val MAX_QUERY_CHARS = 8_192
        const val MAX_KNOWLEDGE_CHUNKS = 4
        /** Tavern's default World Info budget share of the usable prompt window. */
        const val WORLD_BOOK_BUDGET_PERCENT = 25
        /** Separate ceiling for lexical knowledge retrieval; never part of the lore budget. */
        const val KNOWLEDGE_BUDGET_PERCENT = 10

        fun boundedQuery(value: String): String {
            if (value.length <= MAX_QUERY_CHARS) return value
            val half = MAX_QUERY_CHARS / 2
            return value.take(half) + "\n…\n" + value.takeLast(half)
        }
    }
}
