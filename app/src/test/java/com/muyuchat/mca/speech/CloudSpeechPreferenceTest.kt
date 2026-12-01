package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 云端语音的值语义：开关编码、模型名/音色归一化与合法性判据。
 *
 * 存储本身（独立文件 `mca_cloud_speech.xml`、密文回读、坏值修复、与聊天配置互不影响）由
 * `CloudSpeechConfigStoreTest` 覆盖。这里只钉住“坏数据不能让应用起不来、不能让云端语音在用户
 * 没打开时偷偷联网”这一层纯规则。
 */
class CloudSpeechPreferenceTest {

    @Test
    fun `开关只认 true false 1 0 其余一律关闭`() {
        listOf("true", "TRUE", "  true  ", "1").forEach { raw ->
            assertTrue("$raw 应当被解析成开启", CloudSpeechPreference.parseSwitch(raw))
        }
        // 云端语音默认关闭是硬约束：任何“看起来像开启”的模糊值都不能让应用联网。
        listOf("false", "FALSE", "0", "", "   ", "yes", "on", "enabled", "2", "enabled:true").forEach { raw ->
            assertFalse("$raw 必须被解析成关闭", CloudSpeechPreference.parseSwitch(raw))
        }
        assertEquals("true", CloudSpeechPreference.encodeSwitch(true))
        assertEquals("false", CloudSpeechPreference.encodeSwitch(false))
    }

    @Test
    fun `字段合法性判据`() {
        assertTrue(CloudSpeechPreference.isFieldLegal("whisper-1"))
        assertTrue(CloudSpeechPreference.isFieldLegal("zz".repeat(CloudSpeechPreference.MAX_FIELD_LENGTH / 2)))
        assertTrue("首尾空白是可归一化的输入", CloudSpeechPreference.isFieldLegal("  alloy  "))
        assertFalse("空串不合法", CloudSpeechPreference.isFieldLegal(""))
        assertFalse("纯空白不合法", CloudSpeechPreference.isFieldLegal("   "))
        assertFalse(
            "超长不合法",
            CloudSpeechPreference.isFieldLegal("m".repeat(CloudSpeechPreference.MAX_FIELD_LENGTH + 1))
        )
        assertFalse("控制字符不合法", CloudSpeechPreference.isFieldLegal("tts\u0000-1"))
        assertFalse("换行不合法", CloudSpeechPreference.isFieldLegal("tts\n1"))
    }

    @Test
    fun `字段归一化把坏值回落到默认且不猜`() {
        assertEquals(
            CloudSpeechPreference.DEFAULT_ASR_MODEL,
            CloudSpeechPreference.normalizeField("   ", CloudSpeechPreference.DEFAULT_ASR_MODEL)
        )
        assertEquals(
            CloudSpeechPreference.DEFAULT_TTS_MODEL,
            CloudSpeechPreference.normalizeField(
                "x".repeat(CloudSpeechPreference.MAX_FIELD_LENGTH + 5),
                CloudSpeechPreference.DEFAULT_TTS_MODEL
            )
        )
        assertEquals(
            CloudSpeechPreference.DEFAULT_TTS_VOICE,
            CloudSpeechPreference.normalizeField("alloy\u0000", CloudSpeechPreference.DEFAULT_TTS_VOICE)
        )
        // 首尾空白不是坏值：修成规范值，而不是回落默认。
        assertEquals("alloy", CloudSpeechPreference.normalizeField("  alloy  ", "fallback"))
        assertEquals("whisper-1", CloudSpeechPreference.normalizeField(null, "whisper-1"))
    }
}
