package com.muyuchat.core.designsystem.appearance

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 用户可调的聊天正文字号与正文颜色。
 *
 * ## 为什么放在设计系统而不是 feature
 *
 * 这个偏好的**渲染**在 `feature:chat`（正文度量见 `ChatTextMetrics`），**编辑入口**在
 * `feature:settings` 的外观分区。两个 feature 不能互相依赖，所以共享的偏好类型必须落在
 * 它们都依赖的位置：`core:designsystem` 已经承载 `McaAppearanceThemeChoice` 等外观契约。
 * 这里只放**值、范围与线格式**，不放任何 Android 存储或 Compose 布局。
 *
 * ## 默认值必须等于旧行为
 *
 * [Default] 是 `scale = 1.0` + `textColorArgb = null`（= 跟随主题）。任何宿主没有提供
 * `LocalMcaChatTextAppearance` 时拿到的就是它，所以预览、golden 基线和未接线的调用点
 * 渲染结果与改动前逐像素一致。
 *
 * ## 为什么字号用倍数而不是绝对值
 *
 * 正文在项目里已经有唯一来源（`ChatTextMetrics.body()` 的 15sp/22sp），标题、代码、表格各有
 * 自己的档位。若改成"用户选 18sp"，就要为每一档重新定义绝对值，且以后调基础度量会把用户
 * 设置顶掉。倍数只做一次乘法，所有档位同步放大，行高比例不变。
 */
data class McaChatTextAppearance(
    /** 正文缩放倍数；写入前必须经 [clampScale] 归一。 */
    val scale: Float = DEFAULT_SCALE,
    /** 正文颜色 ARGB；`null` = 跟随主题（默认）。 */
    val textColorArgb: Int? = null
) {

    /** 归一后的倍数：任何来源的脏值都不会让正文缩到看不见或撑爆气泡。 */
    val normalizedScale: Float get() = clampScale(scale)

    /** 是否等价于默认值——宿主可据此跳过注入，保持与旧行为完全一致的组合路径。 */
    val isDefault: Boolean get() = normalizedScale == DEFAULT_SCALE && textColorArgb == null

    /** 按倍数换算一个以 sp 为单位的基准字号。 */
    fun scaledSp(baseSp: Float): Float = baseSp * normalizedScale

    /** 线格式：倍数字符串，例如 `1.05`。 */
    fun scaleWire(): String = formatScale(normalizedScale)

    /** 线格式：`#AARRGGBB`；无自定义颜色时为空串。 */
    fun colorWire(): String = textColorArgb?.let(::formatColorArgb).orEmpty()

    companion object {

        /** 下限：再小就低于系统最小可读字号，用户看不清的问题会反向恶化。 */
        const val MIN_SCALE: Float = 0.85f

        /** 上限：1.4 倍时 15sp 正文变 21sp，仍能在常见气泡宽度内正常换行。 */
        const val MAX_SCALE: Float = 1.4f

        /** 滑杆步进；也用于把任意输入量化到稳定值，避免 `1.0000001` 这类抖动进入存储。 */
        const val SCALE_STEP: Float = 0.05f

        const val DEFAULT_SCALE: Float = 1.0f

        val Default: McaChatTextAppearance = McaChatTextAppearance()

        /**
         * 把任意倍数收敛到 `[MIN_SCALE, MAX_SCALE]` 并按 [SCALE_STEP] 量化。
         *
         * `NaN` 与无穷大回落到默认值：手改偏好文件或旧版本残留都不该把排版算成 0 或无穷。
         */
        fun clampScale(raw: Float): Float {
            if (raw.isNaN() || raw.isInfinite()) return DEFAULT_SCALE
            val bounded = raw.coerceIn(MIN_SCALE, MAX_SCALE)
            val steps = kotlin.math.round(bounded / SCALE_STEP)
            val quantized = steps * SCALE_STEP
            return quantized.coerceIn(MIN_SCALE, MAX_SCALE)
        }

        /**
         * 从线格式还原。任一字段无法解析时**逐字段**回落到默认值，而不是整条记录作废：
         * 用户改了字号但颜色写坏时，字号仍然生效。
         */
        fun fromWire(scaleWire: String?, colorWire: String?): McaChatTextAppearance =
            McaChatTextAppearance(
                scale = clampScale(parseScale(scaleWire)),
                textColorArgb = parseColorArgb(colorWire)
            )

        /** 空串或非数字 → [DEFAULT_SCALE]。 */
        fun parseScale(raw: String?): Float {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return DEFAULT_SCALE
            return text.toFloatOrNull() ?: DEFAULT_SCALE
        }

        /**
         * 解析 `#RRGGBB` 或 `#AARRGGBB`。
         *
         * 不接受 8 位以下以外的自由格式，也不做"猜一个颜色"的兜底：解析失败即视为未设置，
         * 正文回到主题色——这比让正文变成透明或黑色更安全。
         */
        fun parseColorArgb(raw: String?): Int? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            val digits = text.removePrefix("#")
            if (digits.length != 6 && digits.length != 8) return null
            if (digits.any { it.digitToIntOrNull(16) == null }) return null
            val value = digits.toLong(16)
            val argb = if (digits.length == 6) (0xFF000000L or value) else value
            return argb.toInt()
        }

        fun formatColorArgb(argb: Int): String = "#%08X".format(argb)

        private fun formatScale(scale: Float): String {
            val percent = kotlin.math.round(scale * 100f).toInt()
            val whole = percent / 100
            val fraction = percent % 100
            return if (fraction == 0) "$whole" else "$whole.${fraction.toString().padStart(2, '0')}"
        }
    }
}

/**
 * 当前生效的聊天正文外观。
 *
 * 默认值是 [McaChatTextAppearance.Default]，也就是"没接线 = 旧行为"。宿主（`:app`）在根部
 * 提供一次，`ChatTextMetrics` 与正文渲染器各取一次，中间层不需要透传参数。
 */
val LocalMcaChatTextAppearance = staticCompositionLocalOf { McaChatTextAppearance.Default }

/**
 * 写入端口：外观页把用户的字号/颜色选择交给宿主。
 *
 * 与 [LocalMcaChatTextAppearance] 分开的原因：读是**每一帧都要**的值，写只在用户拖动滑杆或点色块时
 * 发生。合成一个对象会让每个正文渲染点都拿到写权限（违反"一个状态一个写入者"）。
 *
 * `null` 表示宿主没有接线，外观页据此**不渲染**这两行——不显示点了没反应的控件。
 */
interface McaChatTextAppearanceControl {

    /** 设置正文倍数；越界值由实现方归一，调用方不需要自己 clamp。 */
    fun setScale(scale: Float)

    /** 设置正文颜色；`null` = 回到跟随主题。 */
    fun setColor(argb: Int?)
}

val LocalMcaChatTextAppearanceControl = staticCompositionLocalOf<McaChatTextAppearanceControl?> { null }