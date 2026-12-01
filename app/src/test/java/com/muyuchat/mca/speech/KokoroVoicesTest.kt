package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kokoro 音色表的契约测试。
 *
 * 守的是「默认音色必须有文档依据」这条线：旧实现固定 speaker 0（`af_maple`，美式英语女声），
 * 中文朗读用的是非中文训练的音色。这里把官方 `kokoro-multi-lang-v1_1` 的 sid 区间钉死，
 * 防止后续有人凭感觉把默认值改回 0 或改到一个越界 id。
 *
 * 依据：<https://k2-fsa.github.io/sherpa/onnx/tts/all/Chinese-English/kokoro-multi-lang-v1_1.html>
 * （`af` 0–1、`bf` 2、`zf` 3–57、`zm` 58–102，合计 103）。
 */
class KokoroVoicesTest {

    @Test
    fun theDocumentedRangesCoverAllOneHundredAndThreeSpeakers() {
        val total = KokoroVoices.ENGLISH.count() +
            KokoroVoices.CHINESE_FEMALE.count() +
            KokoroVoices.CHINESE_MALE.count()

        assertEquals("官方文档声明 103 个音色", KokoroVoices.TOTAL_SPEAKERS, total)
    }

    @Test
    fun theRangesAreContiguousAndOrderedLikeTheOfficialMap() {
        assertEquals("英文音色是 sid 0..2", 0, KokoroVoices.ENGLISH.first)
        assertEquals(2, KokoroVoices.ENGLISH.last)
        assertEquals("中文女声从 3 开始，紧接英文区间", 3, KokoroVoices.CHINESE_FEMALE.first)
        assertEquals(57, KokoroVoices.CHINESE_FEMALE.last)
        assertEquals("中文男声从 58 开始，紧接女声区间", 58, KokoroVoices.CHINESE_MALE.first)
        assertEquals(
            "最后一个音色必须是 total - 1（否则有 id 被漏掉/多报）",
            KokoroVoices.TOTAL_SPEAKERS - 1,
            KokoroVoices.CHINESE_MALE.last
        )
    }

    @Test
    fun theDocumentedChineseRangeSizesMatchTheOfficialCounts() {
        assertEquals("zf 3..57 = 55 个", 55, KokoroVoices.CHINESE_FEMALE.count())
        assertEquals("zm 58..102 = 45 个", 45, KokoroVoices.CHINESE_MALE.count())
    }

    @Test
    fun chineseSpeakerIdsAreExactlyTheFemaleAndMaleRanges() {
        listOf(3, 57, 58, 102).forEach { id ->
            assertTrue("sid=$id 属于官方中文区间", KokoroVoices.isChinese(id))
        }
        listOf(-1, 0, 1, 2, 103).forEach { id ->
            assertFalse("sid=$id 不属于官方中文区间", KokoroVoices.isChinese(id))
        }
    }

    @Test
    fun theDefaultSpeakerIsTheFirstDocumentedChineseVoice() {
        assertEquals("默认音色必须是官方 zf_001（sid 3）", 3, KokoroVoices.DEFAULT_SPEAKER_ID)
        assertTrue(
            "默认音色必须落在中文区间，否则中文朗读又回到英文音色",
            KokoroVoices.isChinese(KokoroVoices.DEFAULT_SPEAKER_ID)
        )
        assertTrue("默认音色必须是模型真实支持的 id", KokoroVoices.isValid(KokoroVoices.DEFAULT_SPEAKER_ID))
    }

    @Test
    fun validIdsAreTheFullZeroToHundredTwoRange() {
        listOf(0, 2, 3, 57, 58, 102).forEach { id ->
            assertTrue("sid=$id 合法", KokoroVoices.isValid(id))
        }
        listOf(-1, 103, 1000, Int.MIN_VALUE, Int.MAX_VALUE).forEach {
            assertFalse("sid=$it 越界，绝不能交给 native", KokoroVoices.isValid(it))
        }
    }

    @Test
    fun resolveKeepsEveryValidIdAndNormalisesTheRestToTheDefault() {
        listOf(0, 1, 2, 3, 57, 58, 102).forEach { id ->
            assertEquals("合法 id 原样保留", id, KokoroVoices.resolve(id))
        }
        assertEquals("null 回落默认中文音色", KokoroVoices.DEFAULT_SPEAKER_ID, KokoroVoices.resolve(null))
        listOf(-1, -1000, 103, Int.MAX_VALUE).forEach { id ->
            assertEquals(
                "越界 id 必须回落默认音色，而不是传给 native",
                KokoroVoices.DEFAULT_SPEAKER_ID,
                KokoroVoices.resolve(id)
            )
        }
    }
}
