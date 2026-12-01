package com.muyuchat.feature.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMarkdownStreamingSplitTest {

    @Test
    fun `incremental split matches full parse across all markdown constructs`() {
        val samples = listOf(
            "",
            "Single paragraph without newline",
            "First paragraph.\n\nSecond paragraph streaming",
            "# Heading\n\nParagraph text.\n\n- bullet 1\n- bullet 2\n\n1. ordered 1\n2. ordered 2\n\nTail",
            "> Quote line\n\n| A | B |\n| --- | --- |\n| 1 | 2 |\n\nAfter table",
            "Intro\n\n```kotlin\nfun demo() {\n    println(1)\n}\n```\n\nClosing paragraph",
            "Intro\n\n```kotlin\nfun unfinished() {\n    val x = 1\n\n    val y = 2",
            "Plain code:\n\n    val a = 1\n\n    val b = 2\n\nAfter plain code",
            "First\n\n---\n\nSecond\n\n",
            "# 《迟来的深情》\n\n深秋的雨夜，别墅的客厅里只亮着一盏落地灯。\n\n\n林清晚将签好字的协议放在茶几上。\n\n"
        )
        samples.forEach { sample ->
            val cache = IncrementalStreamingMarkdownCache()
            val expected = parseMarkdownBlocks(sample, sample)
            val actual = cache.resolve(sample)
            assertEquals("Mismatch for sample:\n$sample", expected, actual)
        }
    }

    @Test
    fun `character by character streaming matches full parse at every single step`() {
        val full = buildString {
            appendLine("# Title")
            appendLine()
            appendLine("Opening paragraph with **bold** and `inline`.")
            appendLine()
            appendLine("```kotlin")
            appendLine("fun greet(name: String) {")
            appendLine()
            appendLine("    println(name)")
            appendLine("}")
            appendLine("```")
            appendLine()
            appendLine("- item one")
            appendLine("- item two")
            appendLine()
            appendLine("| Col1 | Col2 |")
            appendLine("| --- | --- |")
            appendLine("| v1 | v2 |")
            appendLine()
            append("Final streaming sentence...")
        }
        val cache = IncrementalStreamingMarkdownCache()
        for (len in 1..full.length) {
            val prefix = full.substring(0, len)
            assertEquals(
                "Streaming mismatch at length $len",
                parseMarkdownBlocks(prefix, prefix),
                cache.resolve(prefix)
            )
        }
        val (settled, liveTail) = splitStableMarkdownPrefix(full)
        assertTrue("Expected settled prefix to absorb completed blocks", settled.length > full.length / 2)
        assertEquals("Final streaming sentence...", liveTail)
    }

    @Test
    fun `unclosed code fence never splits inside code body`() {
        val streamingCode = "Before.\n\n```python\ndef f():\n\n    return 1\n\n    # still typing"
        val (settled, tail) = splitStableMarkdownPrefix(streamingCode)
        assertEquals("Before.\n\n", settled)
        assertTrue(tail.startsWith("```python"))
        assertEquals(parseMarkdownBlocks(streamingCode, streamingCode), IncrementalStreamingMarkdownCache().resolve(streamingCode))
    }
}
