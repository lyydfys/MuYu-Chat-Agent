package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 朗读文本分块的契约测试。
 *
 * 分块不是排版细节：一次把 2000 字交给 Kokoro，等于让用户等整段合成完才听到第一个字
 * （RTF≈1）。这里守三件事：不丢字、单块不超限、纯标点碎片不送去合成。
 */
class OfflineTtsTextChunkerTest {

    @Test
    fun blankTextProducesNoChunks() {
        assertTrue(OfflineTtsTextChunker.chunk("   ").isEmpty())
        assertTrue(OfflineTtsTextChunker.chunk("\n\n").isEmpty())
    }

    @Test
    fun punctuationOnlyTextProducesNoChunks() {
        assertTrue(OfflineTtsTextChunker.chunk("。！？……").isEmpty())
    }

    @Test
    fun aShortSentenceStaysOneChunk() {
        val text = "你好，世界。"
        assertEquals(listOf(text), OfflineTtsTextChunker.chunk(text))
    }

    @Test
    fun sentencesAreSplitAtTerminatorsAndNeverExceedTheLimit() {
        val text = "第一句。第二句。第三句。"
        val chunks = OfflineTtsTextChunker.chunk(text, maxChars = 6)

        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= 6 })
        assertEquals("分块不得丢字", spoken(text), spoken(chunks.joinToString("")))
    }

    @Test
    fun aRunOnSentenceIsHardSplitWithoutLosingCharacters() {
        val text = "这是一段没有任何标点符号的长句子".repeat(6)
        val chunks = OfflineTtsTextChunker.chunk(text, maxChars = 10)

        assertTrue("标点不足时必须硬切，否则首块会无穷大", chunks.size > 1)
        assertTrue(chunks.all { it.length <= 10 })
        assertEquals(text, chunks.joinToString(""))
    }

    private fun spoken(text: String): String =
        text.filter { it.isLetterOrDigit() }
}
