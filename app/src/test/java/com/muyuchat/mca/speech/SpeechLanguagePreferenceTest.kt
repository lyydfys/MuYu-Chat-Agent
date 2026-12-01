package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelLanguageScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语言偏好的持久化与语种判据契约。
 *
 * 守的是三件在真机上很难复现、错了又很难看的事：
 * 1. 升级路径：缺键/空串/未知值**绝不抛异常**，一律回落 `auto`，且绝不把老用户硬当成中文；
 * 2. 编码锁死：只写 `auto` / `zh` / `en` / `ja` / `ko` / `yue` 六个规范字符串（即 SenseVoice
 *    官方接受的取值，也是持久化契约）；
 * 3. 具名外语偏好（`en`/`ja`/`ko`/`yue`）下中文专用模型必须被排除——这是“选了日语就必须真的
 *    用能识别日语的模型”的落点，同一条 [SpeechLanguage.acceptsScope] 同时服务流式与整段选择。
 */
class SpeechLanguagePreferenceTest {

    @Test
    fun aMissingEmptyOrBlankKeyFallsBackToAuto() {
        assertEquals(SpeechLanguage.AUTO, SpeechLanguagePreference.fromWire(null))
        assertEquals(SpeechLanguage.AUTO, SpeechLanguagePreference.fromWire(""))
        assertEquals(SpeechLanguage.AUTO, SpeechLanguagePreference.fromWire("   "))
    }

    @Test
    fun unknownOrMisencodedValuesFallBackToAutoInsteadOfThrowing() {
        // 枚举名、旧版本可能写进的值、BCP-47 变体、大小写异常：都不得抛异常。
        listOf("en-US", "zh-CN", "zh_CN", "ENGLISH", "français", "中文", "jp", "yue-CN", "ko-KR")
            .forEach { raw ->
                assertEquals("坏值 [$raw] 必须回落 auto", SpeechLanguage.AUTO, SpeechLanguagePreference.fromWire(raw))
            }
        // 大小写归一化（AUTO -> auto）是刻意允许的；落盘仍写规范值。
        assertEquals(SpeechLanguage.AUTO, SpeechLanguagePreference.fromWire("AUTO"))
    }

    @Test
    fun canonicalWiresRoundTripAndAreTheOnlyAcceptedValues() {
        SpeechLanguage.entries.forEach { language ->
            assertEquals(language, SpeechLanguagePreference.fromWire(language.wireName))
            // 首尾空白是宽容读，不改变语义。
            assertEquals(language, SpeechLanguagePreference.fromWire(" ${language.wireName} "))
        }
        assertEquals(SpeechLanguage.ENGLISH, SpeechLanguagePreference.fromWire(" EN "))
        assertEquals(SpeechLanguage.JAPANESE, SpeechLanguagePreference.fromWire(" JA "))
        assertEquals(SpeechLanguage.KOREAN, SpeechLanguagePreference.fromWire("Ko"))
        assertEquals(SpeechLanguage.CANTONESE, SpeechLanguagePreference.fromWire(" yue "))
        assertEquals(
            "持久化 wire 编码是六个小写字符串，顺序与枚举一致",
            listOf("auto", "zh", "en", "ja", "ko", "yue"),
            SpeechLanguage.entries.map { SpeechLanguagePreference.toWire(it) }
        )
        // 未知值仍然只回落 auto，不会被 ja/ko/yue 的扩展“猜”成别的语言。
        assertEquals(SpeechLanguage.AUTO, SpeechLanguagePreference.fromWire("yue-Hant"))
        assertEquals(SpeechLanguage.AUTO, SpeechLanguagePreference.fromWire("japanese"))
    }

    @Test
    fun theDefaultIsAutoAndTheKeyNamesArePersistenceContracts() {
        // 默认改成 zh 等于把“没选过”的用户硬当成中文：原本能识别的英文语音会退化。
        assertEquals(SpeechLanguage.AUTO, SpeechLanguagePreference.default)
        assertEquals("speech_asr_language", SpeechLanguagePreference.KEY)
        assertEquals("auto", SpeechLanguagePreference.toWire(SpeechLanguagePreference.default))
        // 与 SpeechTierStore/SpeechVoiceStore 同一个偏好文件；改名会让老用户的档位被静默重置。
        assertEquals(
            "mca_speech",
            SharedPreferencesSpeechLanguageStore.PREFERENCES_NAME
        )
    }

    @Test
    fun senseVoiceLanguageCodeIsTheWireNameButKeptSeparatelyNamed() {
        // 持久化编码（wireName）与 sherpa 参数当前取值相同，但仍是两个契约：
        // 以后改其中任何一个都不该悄悄改掉另一个。
        assertEquals("auto", SpeechLanguage.AUTO.senseVoiceLanguageCode())
        assertEquals("zh", SpeechLanguage.CHINESE.senseVoiceLanguageCode())
        assertEquals("en", SpeechLanguage.ENGLISH.senseVoiceLanguageCode())
        assertEquals("ja", SpeechLanguage.JAPANESE.senseVoiceLanguageCode())
        assertEquals("ko", SpeechLanguage.KOREAN.senseVoiceLanguageCode())
        assertEquals("yue", SpeechLanguage.CANTONESE.senseVoiceLanguageCode())
        // SenseVoice 官方取值必须逐字对上，不能把 ja 写成 jp 之类。
        assertEquals(
            listOf("auto", "zh", "en", "ja", "ko", "yue"),
            SpeechLanguage.entries.map { it.senseVoiceLanguageCode() }
        )
        assertEquals(SpeechLanguage.AUTO.wireName, SpeechLanguage.AUTO.senseVoiceLanguageCode())
    }

    @Test
    fun japaneseKoreanAndCantoneseExcludeChineseOnlyModelsJustLikeEnglish() {
        // 唯一排除规则：中文专用模型只接受 auto/zh。日/韩/粤与 en 走同一个函数、同一条规则，
        // 因为流式 zipformer 是中文专用，把这三种音频交给它只会输出垃圾。
        listOf(
            SpeechLanguage.ENGLISH,
            SpeechLanguage.JAPANESE,
            SpeechLanguage.KOREAN,
            SpeechLanguage.CANTONESE
        ).forEach { language ->
            assertFalse(
                "$language + 中文专用模型必须被排除",
                language.acceptsScope(SpeechModelLanguageScope.CHINESE_ONLY)
            )
            assertTrue(
                "$language + 多语言模型（SenseVoice/Qwen3）必须放行",
                language.acceptsScope(SpeechModelLanguageScope.MULTILINGUAL)
            )
        }
        assertTrue(SpeechLanguage.AUTO.acceptsScope(SpeechModelLanguageScope.CHINESE_ONLY))
        assertTrue(SpeechLanguage.CHINESE.acceptsScope(SpeechModelLanguageScope.CHINESE_ONLY))
    }

    @Test
    fun englishOnlyModelsAcceptAutoAndEnglishButRejectChineseAndOtherLanguages() {
        // 英文专用模型与中文专用模型对称：`auto` 与自己的具名语言放行，其余具名语言排除。
        assertTrue(SpeechLanguage.AUTO.acceptsScope(SpeechModelLanguageScope.ENGLISH_ONLY))
        assertTrue(SpeechLanguage.ENGLISH.acceptsScope(SpeechModelLanguageScope.ENGLISH_ONLY))
        listOf(
            SpeechLanguage.CHINESE,
            SpeechLanguage.JAPANESE,
            SpeechLanguage.KOREAN,
            SpeechLanguage.CANTONESE
        ).forEach { language ->
            assertFalse(
                "$language + 英文专用模型必须被排除",
                language.acceptsScope(SpeechModelLanguageScope.ENGLISH_ONLY)
            )
        }
    }

    @Test
    fun theAcceptanceRuleMatchesTheRealCatalogEntries() {
        // 清单里的中文专用流式模型在具名外语偏好下必须被拒，在 auto/zh 下必须被接受。
        val streaming = SpeechModelCatalog.streamingZipformerCtc
        listOf(
            SpeechLanguage.ENGLISH,
            SpeechLanguage.JAPANESE,
            SpeechLanguage.KOREAN,
            SpeechLanguage.CANTONESE
        ).forEach { language ->
            assertFalse("$language + 中文流式模型必须被排除", language.acceptsScope(streaming.languageScope))
        }
        assertTrue(SpeechLanguage.AUTO.acceptsScope(streaming.languageScope))
        assertTrue(SpeechLanguage.CHINESE.acceptsScope(streaming.languageScope))

        // SenseVoice / Qwen3 是整段多语种模型：六种偏好都接受。
        listOf(SpeechModelCatalog.senseVoice, SpeechModelCatalog.qwen3Asr).forEach { entry ->
            SpeechLanguage.entries.forEach { language ->
                assertTrue("${entry.id} 在 $language 下不应被语种判据排除", language.acceptsScope(entry.languageScope))
            }
        }

        // 英文专用流式条目只接受 auto/en；中文与日/韩/粤必须排除。
        val english = SpeechModelCatalog.streamingZipformerEn
        assertTrue(SpeechLanguage.AUTO.acceptsScope(english.languageScope))
        assertTrue(SpeechLanguage.ENGLISH.acceptsScope(english.languageScope))
        listOf(
            SpeechLanguage.CHINESE,
            SpeechLanguage.JAPANESE,
            SpeechLanguage.KOREAN,
            SpeechLanguage.CANTONESE
        ).forEach { language ->
            assertFalse("$language + 英文流式模型必须被排除", language.acceptsScope(english.languageScope))
        }
    }
}
