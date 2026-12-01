package com.muyuchat.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the "上下文来源" panel naming rules.
 *
 * The user reported the panel printing `958c34f-…` where a world book name belongs ("之前让你改了一
 * 次，你没有改彻底"), so these cases pin every branch of the id → name resolution: recorded name,
 * live lookup, a book that is no longer in the library, and a trace that predates recorded names.
 * A raw id must never be the title.
 *
 * The assertions read the machine readable verdict (enum branch + resource id + shortened id), not
 * the Chinese copy: control flow in [contextTraceOwnerLabel] must never depend on a localized label,
 * and pinning the resource id also proves the wording itself moved into `values` / `values-en`.
 */
class ContextTraceOwnerLabelTest {

    private val liveWorldBook = mapOf("958c34f0-1111-2222-3333-444444444444" to "雨夜世界书")
    private val liveKnowledgeBase = mapOf("kh-1" to "项目资料库")

    @Test
    fun `the name recorded in the trace wins over the live lookup`() {
        val source = worldSource(ownerId = "958c34f0-1111-2222-3333-444444444444", ownerName = "旧名字")

        val label = contextTraceOwnerLabel(source, isKnowledge = false, names = liveNames())

        // RECORDED, not LIVE_LIBRARY: the branch itself is pinned, which the old string check could
        // not distinguish once two libraries share a name.
        assertEquals(ContextTraceNameSource.RECORDED, label.nameSource)
        assertEquals(ContextTraceOwnerKind.WORLD_BOOK, label.kind)
        assertEquals("旧名字", label.ownerName)
        assertNull("a plain recorded name is printed verbatim, not through a template", label.titleRes)
        assertTrue(label.titleArgs.isEmpty())
        assertFalse(label.goneFromLibrary)
        val detail = label.detail as ContextTraceDetailLine.WorldBook
        assertEquals(R.string.chat_context_trace_detail_world_book, detail.template)
        assertEquals(R.string.chat_context_trace_scope_global, detail.scopeRes)
    }

    @Test
    fun `a deleted book still shows its recorded name instead of its uuid`() {
        val source = worldSource(ownerId = "deleted-book-id", ownerName = "雨夜世界书")

        val label = contextTraceOwnerLabel(source, isKnowledge = false, names = liveNames())

        assertEquals(ContextTraceNameSource.RECORDED, label.nameSource)
        assertTrue(label.goneFromLibrary)
        assertEquals(R.string.chat_context_trace_owner_gone, label.titleRes)
        assertEquals(listOf("雨夜世界书"), label.titleArgs)
        assertFalse(label.toString(), label.toString().contains("deleted-book-id"))
    }

    @Test
    fun `an old trace without a recorded name falls back to the live library`() {
        val source = worldSource(ownerId = "958c34f0-1111-2222-3333-444444444444", ownerName = null)

        val label = contextTraceOwnerLabel(source, isKnowledge = false, names = liveNames())

        assertEquals(ContextTraceNameSource.LIVE_LIBRARY, label.nameSource)
        assertEquals("雨夜世界书", label.ownerName)
        assertFalse("a live hit is not 'gone'", label.goneFromLibrary)
        assertNull(label.titleRes)
    }

    @Test
    fun `an unknown book is named readably and never by its raw id`() {
        val source = worldSource(ownerId = "958c34f0-9999-8888-7777-666666666666", ownerName = null)

        val label = contextTraceOwnerLabel(source, isKnowledge = false, names = liveNames())

        assertEquals(ContextTraceNameSource.ABSENT, label.nameSource)
        assertNull(label.ownerName)
        assertTrue(label.librarySupplied)
        assertEquals(R.string.chat_context_trace_owner_unnamed_world_book_no_recorded_name, label.titleRes)
        // The ids survive only as short breadcrumbs in the detail line.
        val detail = label.detail as ContextTraceDetailLine.WorldBook
        assertEquals("#000001", detail.entryShortId.value)
        assertFalse(label.toString(), label.toString().contains("958c34f0"))
        assertFalse(label.toString(), label.toString().contains("entry-958c34f0-0000"))
    }

    @Test
    fun `without any library at all the panel does not claim the book is gone`() {
        val source = worldSource(ownerId = "unknown-id", ownerName = "只存在于记录里的书")

        val label = contextTraceOwnerLabel(
            source,
            isKnowledge = false,
            names = ContextTraceLibraryNames()
        )

        assertEquals(ContextTraceNameSource.RECORDED, label.nameSource)
        assertEquals("只存在于记录里的书", label.ownerName)
        assertFalse(label.librarySupplied)
        assertFalse("an empty library must not mark the book gone", label.goneFromLibrary)
        assertNull(label.titleRes)

        val unnamed = contextTraceOwnerLabel(
            worldSource(ownerId = "unknown-id", ownerName = null),
            isKnowledge = false,
            names = ContextTraceLibraryNames()
        )
        assertEquals(ContextTraceOwnerKind.WORLD_BOOK, unnamed.kind)
        assertEquals(R.string.chat_context_trace_owner_unnamed_world_book, unnamed.titleRes)
        assertTrue(unnamed.titleArgs.isEmpty())
    }

    @Test
    fun `knowledge sources show the base name and cite document and chunk only as short ids`() {
        val source = knowledgeSource(
            ownerId = "kh-1",
            documentId = "doc-1234567890",
            chunkId = "chunk-abcdef123456"
        )

        val label = contextTraceOwnerLabel(source, isKnowledge = true, names = liveNames())

        assertEquals(ContextTraceOwnerKind.KNOWLEDGE_BASE, label.kind)
        assertEquals(ContextTraceNameSource.LIVE_LIBRARY, label.nameSource)
        assertEquals("项目资料库", label.ownerName)
        val detail = label.detail as ContextTraceDetailLine.Knowledge
        assertEquals(R.string.chat_context_trace_detail_knowledge, detail.template)
        assertNull("the document id is shown as a short id", detail.documentName)
        assertEquals("#567890", detail.documentShortId.value)
        assertEquals("#123456", detail.chunkShortId.value)
        assertFalse(label.toString(), label.toString().contains("doc-1234567890"))
    }

    @Test
    fun `a blank owner id never claims a library was searched and missed`() {
        // The suffix "记录中无名称" used to be reserved for traces that carried an id a library could
        // have matched; a trace without an id keeps the shorter unnamed title.
        val label = contextTraceOwnerLabel(
            worldSource(ownerId = "", ownerName = null),
            isKnowledge = false,
            names = liveNames()
        )

        assertEquals(ContextTraceNameSource.ABSENT, label.nameSource)
        assertTrue(label.librarySupplied)
        assertFalse(label.ownerIdKnown)
        assertEquals(R.string.chat_context_trace_owner_unnamed_world_book, label.titleRes)
    }

    @Test
    fun `scope markers stay readable in the detail line`() {
        val global = R.string.chat_context_trace_scope_global
        assertEquals(global, contextTraceScopeLabel("global"))
        assertEquals(R.string.chat_context_trace_scope_assistant, contextTraceScopeLabel("assistant"))
        assertEquals(R.string.chat_context_trace_scope_chat, contextTraceScopeLabel("chat"))
        assertEquals(R.string.chat_context_trace_scope_unknown, contextTraceScopeLabel(null))
        assertEquals(R.string.chat_context_trace_scope_unknown, contextTraceScopeLabel("   "))
        assertEquals(R.string.chat_context_trace_scope_other, contextTraceScopeLabel("imported"))
        // The branch key is the upstream wire value, so casing and padding must not matter.
        assertEquals(global, contextTraceScopeLabel("  GLOBAL "))
    }

    @Test
    fun `ids are shortened in detail lines and never printed blank`() {
        assertEquals("#444444", shortTraceId("958c34f0-1111-2222-3333-444444444444").value)
        assertEquals("#short", shortTraceId("short").value)
        // A missing id is a null value plus a resource id for the renderer; the word "未知" must not
        // be cooked into the pure function, which is what made it language dependent before.
        assertNull(shortTraceId(null).value)
        assertNull(shortTraceId("  ").value)
        assertEquals(R.string.chat_context_trace_id_unknown, ContextTraceShortId.MISSING_RES)
    }

    @Test
    fun `the parser reads the recorded book name and tolerates traces without one`() {
        val withName = parseContextAssemblyTrace(traceJson(bookName = "雨夜世界书"))
        val withoutName = parseContextAssemblyTrace(traceJson(bookName = null))

        assertEquals("雨夜世界书", withName?.selectedWorldBooks?.single()?.ownerName)
        assertNull(withoutName?.selectedWorldBooks?.single()?.ownerName)
        // Both traces still parse; only the optional name differs.
        assertEquals("entry-1", withoutName?.selectedWorldBooks?.single()?.sourceId)
    }

    @Test
    fun `a knowledge base uses its recorded name and the document title in the detail`() {
        val source = knowledgeSource(
            ownerId = "kh-1",
            documentId = "doc-1234567890",
            chunkId = "chunk-abcdef123456",
            baseName = "项目资料库",
            documentName = "部署说明.md"
        )

        val label = contextTraceOwnerLabel(source, isKnowledge = true, names = liveNames())

        assertEquals("项目资料库", label.ownerName)
        assertEquals(ContextTraceNameSource.RECORDED, label.nameSource)
        val detail = label.detail as ContextTraceDetailLine.Knowledge
        assertEquals(R.string.chat_context_trace_detail_knowledge, detail.template)
        assertEquals("部署说明.md", detail.documentName)
        // Even when a title exists the fallback id is only ever the 6 character breadcrumb.
        assertEquals("#567890", detail.documentShortId.value)
        assertFalse(
            "the document id must not be printed when a title exists",
            label.toString().contains("doc-1234567890")
        )
        assertEquals("#123456", detail.chunkShortId.value)
    }

    @Test
    fun `a deleted knowledge base still shows its recorded name instead of its uuid`() {
        val source = knowledgeSource(
            ownerId = "deleted-base-id",
            documentId = "doc-1",
            chunkId = "chunk-1",
            baseName = "旧资料库",
            documentName = "旧文档.md"
        )

        val label = contextTraceOwnerLabel(source, isKnowledge = true, names = liveNames())

        assertEquals(ContextTraceOwnerKind.KNOWLEDGE_BASE, label.kind)
        assertTrue(label.goneFromLibrary)
        assertEquals(R.string.chat_context_trace_owner_gone, label.titleRes)
        assertEquals(listOf("旧资料库"), label.titleArgs)
        assertFalse(label.toString(), label.toString().contains("deleted-base-id"))
        val detail = label.detail as ContextTraceDetailLine.Knowledge
        assertEquals("旧文档.md", detail.documentName)
    }

    @Test
    fun `an old knowledge trace without names falls back to the live base`() {
        val source = knowledgeSource(
            ownerId = "kh-1",
            documentId = "doc-1234567890",
            chunkId = "chunk-abcdef123456",
            baseName = null,
            documentName = null
        )

        val label = contextTraceOwnerLabel(source, isKnowledge = true, names = liveNames())

        assertEquals(ContextTraceNameSource.LIVE_LIBRARY, label.nameSource)
        assertEquals("项目资料库", label.ownerName)
        assertFalse("a live hit is not 'gone'", label.goneFromLibrary)
        assertNull(label.titleRes)
        val detail = label.detail as ContextTraceDetailLine.Knowledge
        assertEquals(
            "no document title recorded, so a short id stands in",
            "#567890",
            detail.documentShortId.value
        )
    }

    @Test
    fun `without any library a knowledge base is not marked gone`() {
        val withRecordedName = knowledgeSource(
            ownerId = "unknown-base",
            documentId = "doc-9",
            chunkId = "chunk-9",
            baseName = "只存在于记录里的资料库",
            documentName = null
        )
        val withoutName = knowledgeSource(
            ownerId = "unknown-base",
            documentId = "doc-9",
            chunkId = "chunk-9",
            baseName = null,
            documentName = null
        )

        val named = contextTraceOwnerLabel(
            withRecordedName,
            isKnowledge = true,
            names = ContextTraceLibraryNames()
        )
        assertEquals(ContextTraceNameSource.RECORDED, named.nameSource)
        assertEquals("只存在于记录里的资料库", named.ownerName)
        assertFalse(named.goneFromLibrary)

        val unnamed = contextTraceOwnerLabel(
            withoutName,
            isKnowledge = true,
            names = ContextTraceLibraryNames()
        )
        assertEquals(ContextTraceOwnerKind.KNOWLEDGE_BASE, unnamed.kind)
        assertEquals(R.string.chat_context_trace_owner_unnamed_knowledge_base, unnamed.titleRes)
    }

    @Test
    fun `the parser reads recorded knowledge names and tolerates traces without them`() {
        val withNames = parseContextAssemblyTrace(knowledgeTraceJson("项目资料库", "部署说明.md"))
        val withoutNames = parseContextAssemblyTrace(knowledgeTraceJson(null, null))

        val parsedWith = withNames?.selectedKnowledge?.single()
        val parsedWithout = withoutNames?.selectedKnowledge?.single()

        assertEquals("项目资料库", parsedWith?.ownerName)
        assertEquals("部署说明.md", parsedWith?.documentName)
        assertNull(parsedWithout?.ownerName)
        assertNull(parsedWithout?.documentName)
        // Both traces still parse; only the optional names differ.
        assertEquals("chunk-1", parsedWithout?.sourceId)
    }

    private fun liveNames() = ContextTraceLibraryNames(
        worldBookNames = liveWorldBook,
        knowledgeBaseNames = liveKnowledgeBase
    )

    private fun knowledgeTraceJson(baseName: String?, documentName: String?): String {
        val nameFields = buildString {
            if (baseName != null) append(",\"knowledgeBaseName\":\"").append(baseName).append('"')
            if (documentName != null) append(",\"documentName\":\"").append(documentName).append('"')
        }
        return "{" +
            "\"schemaVersion\":1,\"retrievalType\":\"lexical\"," +
            "\"rolePromptHash\":\"hash-role\",\"assembledHash\":\"hash-context\",\"tokenBudget\":1024," +
            "\"selectedWorldBookSources\":[],\"skippedWorldBookSources\":[]," +
            "\"selectedKnowledgeSources\":[{\"knowledgeBaseId\":\"kh-1\",\"documentId\":\"doc-1\"," +
            "\"chunkId\":\"chunk-1\",\"excerpt\":\"部署说明\",\"lexicalScore\":3,\"estimatedTokens\":12," +
            "\"reason\":\"lexical_match\"" + nameFields + "}]," +
            "\"skippedKnowledgeSources\":[],\"omittedSourceCount\":0}"
    }

    private fun worldSource(ownerId: String, ownerName: String?) = ContextTraceSource(
        sourceId = "entry-958c34f0-0000-0000-0000-000000000001",
        ownerId = ownerId,
        scope = "global",
        excerpt = "雨夜的旧城街道，霓虹招牌在积水里晃动。",
        estimatedTokens = 24,
        reason = "keyword",
        ownerName = ownerName
    )

    private fun knowledgeSource(
        ownerId: String,
        documentId: String,
        chunkId: String,
        baseName: String? = null,
        documentName: String? = null
    ) = ContextTraceSource(
        sourceId = chunkId,
        ownerId = ownerId,
        scope = documentId,
        excerpt = "第三章 部署说明",
        estimatedTokens = 12,
        reason = "lexical_match",
        lexicalScore = 3,
        ownerName = baseName,
        documentName = documentName
    )

    private fun traceJson(bookName: String?): String {
        val nameField = if (bookName == null) "" else ",\"bookName\":\"$bookName\""
        return "{" +
            "\"schemaVersion\":1,\"retrievalType\":\"lexical\"," +
            "\"rolePromptHash\":\"hash-role\",\"assembledHash\":\"hash-context\",\"tokenBudget\":1024," +
            "\"selectedWorldBookSources\":[{\"bookId\":\"958c34f0-1111-2222-3333-444444444444\"," +
            "\"entryId\":\"entry-1\",\"scope\":\"global\",\"excerpt\":\"雨夜\",\"estimatedTokens\":24," +
            "\"reason\":\"keyword\"" + nameField + "}]," +
            "\"skippedWorldBookSources\":[],\"selectedKnowledgeSources\":[],\"skippedKnowledgeSources\":[]," +
            "\"omittedSourceCount\":0}"
    }
}
