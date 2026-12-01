package com.muyuchat.core.designsystem.appearance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 聊天正文外观偏好的契约。
 *
 * 这些用例钉的是**用户能感知的三件事**：
 *
 * 1. 默认值等于旧行为——没接线、没设置、偏好损坏时，正文排版必须和改动前一样；
 * 2. 脏值不能让排版失控——`NaN`、`0`、`99` 都必须收敛到可读区间，而不是把字缩成 0 或撑爆气泡；
 * 3. 两个字段互相独立——颜色写坏不该让已经调好的字号失效。
 */
class McaChatTextAppearanceTest {

    @Test
    fun `the default appearance is the behaviour every earlier build had`() {
        val default = McaChatTextAppearance.Default
        assertEquals(1.0f, default.normalizedScale, 0f)
        assertNull(default.textColorArgb)
        assertTrue(default.isDefault)
        // 默认值必须让换算成为恒等：15sp 仍是 15sp。
        assertEquals(15f, default.scaledSp(15f), 0.0001f)
    }

    @Test
    fun `scale is clamped into the readable window`() {
        assertEquals(McaChatTextAppearance.MIN_SCALE, McaChatTextAppearance.clampScale(0.1f), 0.0001f)
        assertEquals(McaChatTextAppearance.MIN_SCALE, McaChatTextAppearance.clampScale(-3f), 0.0001f)
        assertEquals(McaChatTextAppearance.MAX_SCALE, McaChatTextAppearance.clampScale(9f), 0.0001f)
        // 区间内的值原样保留（量化到步进）。
        assertEquals(1.2f, McaChatTextAppearance.clampScale(1.2f), 0.0001f)
    }

    @Test
    fun `non finite scales fall back to the default instead of poisoning layout`() {
        assertEquals(1.0f, McaChatTextAppearance.clampScale(Float.NaN), 0f)
        assertEquals(1.0f, McaChatTextAppearance.clampScale(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1.0f, McaChatTextAppearance.clampScale(Float.NEGATIVE_INFINITY), 0f)
    }

    @Test
    fun `scale is quantized to the slider step so stored values are stable`() {
        // 1.234 落在 1.25 与 1.20 之间，量化到最近的步进而不是存一长串浮点尾巴。
        val quantized = McaChatTextAppearance.clampScale(1.234f)
        assertEquals(0f, (quantized * 100f) % 5f, 0.001f)
        assertEquals(quantized, McaChatTextAppearance.clampScale(quantized), 0f)
    }

    @Test
    fun `scaling multiplies the base size and keeps the ratio`() {
        val larger = McaChatTextAppearance(scale = 1.25f)
        assertEquals(15f * 1.25f, larger.scaledSp(15f), 0.0001f)
        assertEquals(22f * 1.25f, larger.scaledSp(22f), 0.0001f)
        // 行高与字号同倍缩放，所以行高比例不变——放大后不会变成"字大了行距没变"的挤压。
        assertEquals(
            McaChatTextAppearance(scale = 1.25f).scaledSp(22f) /
                McaChatTextAppearance(scale = 1.25f).scaledSp(15f),
            22f / 15f,
            0.0001f
        )
    }

    @Test
    fun `scale wire format round trips without a float tail`() {
        assertEquals("1", McaChatTextAppearance(scale = 1.0f).scaleWire())
        assertEquals("1.05", McaChatTextAppearance(scale = 1.05f).scaleWire())
        // 有小数时固定两位：线格式稳定，跨版本读回来仍是同一个值。
        assertEquals("1.40", McaChatTextAppearance(scale = 1.4f).scaleWire())
        assertEquals(
            1.4f,
            McaChatTextAppearance.fromWire(McaChatTextAppearance(scale = 1.4f).scaleWire(), null)
                .normalizedScale,
            0.0001f
        )
        assertEquals(
            1.05f,
            McaChatTextAppearance.fromWire("1.05", null).normalizedScale,
            0.0001f
        )
    }

    @Test
    fun `colour wire format round trips six and eight digit values`() {
        val blue = McaChatTextAppearance(textColorArgb = 0xFF1A73E8.toInt())
        assertEquals("#FF1A73E8", blue.colorWire())
        assertEquals(0xFF1A73E8.toInt(), McaChatTextAppearance.parseColorArgb("#FF1A73E8"))
        // 六位输入按不透明补齐，否则自定义颜色会让正文半透明。
        assertEquals(0xFF1A73E8.toInt(), McaChatTextAppearance.parseColorArgb("#1A73E8"))
        assertEquals(0xFF1A73E8.toInt(), McaChatTextAppearance.parseColorArgb("1A73E8"))
    }

    @Test
    fun `an unreadable colour means follow the theme rather than paint nothing`() {
        assertNull(McaChatTextAppearance.parseColorArgb(null))
        assertNull(McaChatTextAppearance.parseColorArgb(""))
        assertNull(McaChatTextAppearance.parseColorArgb("#12345"))
        assertNull(McaChatTextAppearance.parseColorArgb("#GGGGGG"))
        assertNull(McaChatTextAppearance.parseColorArgb("red"))
        // 颜色缺失时 colorWire 是空串，宿主据此判断"没有自定义颜色"。
        assertEquals("", McaChatTextAppearance.Default.colorWire())
    }

    @Test
    fun `a corrupt colour does not discard the scale the user already chose`() {
        val restored = McaChatTextAppearance.fromWire("1.3", "not-a-colour")
        assertEquals(1.3f, restored.normalizedScale, 0.0001f)
        assertNull(restored.textColorArgb)
        assertFalse(restored.isDefault)
    }

    @Test
    fun `a corrupt scale does not discard the colour the user already chose`() {
        val restored = McaChatTextAppearance.fromWire("abc", "#FF00FF00")
        assertEquals(1.0f, restored.normalizedScale, 0f)
        assertEquals(0xFF00FF00.toInt(), restored.textColorArgb)
    }
}
