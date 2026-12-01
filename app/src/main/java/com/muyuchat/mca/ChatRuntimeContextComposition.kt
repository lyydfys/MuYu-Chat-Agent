package com.muyuchat.mca

/**
 * Builds the request-scoped runtime system block in Tavern's position order:
 *
 * `before_author_note` -> generic lore/preset/knowledge -> long-term memory ->
 * `after_author_note` -> web-search evidence -> tool instructions.
 *
 * Extracted so preflight and the real request cannot drift, and so the author-note ordering is
 * pinned by a pure test instead of a source-text assertion.
 */
internal fun buildRuntimeSystemContext(
    plan: ChatRuntimeContextPlan,
    characterMemory: String = "",
    webSearch: String = "",
    toolInstruction: String = ""
): String = listOf(
    plan.beforeAuthorNoteContext,
    plan.runtimeSystemContext,
    characterMemory,
    plan.afterAuthorNoteContext,
    webSearch,
    toolInstruction
)
    .filter { it.isNotBlank() }
    .distinct()
    .joinToString("\n\n")
