package com.muyuchat.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.muyuchat.core.designsystem.LocalMcaChatReading
import com.muyuchat.core.designsystem.LocalMcaChatReadingControl
import com.muyuchat.core.designsystem.LocalMcaSpeechEngineAvailable
import com.muyuchat.core.designsystem.McaChatReading
import com.muyuchat.core.designsystem.McaChatReadingControl
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearance
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearanceControl
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearance
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearanceControl

/**
 * 外观页新增卡片的真机渲染入口（仅 debug 变体）。
 *
 * `SettingsChatTextAppearanceCard` 是 `internal`，`:app` 的取证 Activity 访问不到；与其为了
 * 一个预览把产品 API 放宽成 public，不如在 debug 源集里加这一层薄包装：产品变体里不存在，
 * 预览能力也不会泄漏到发布包。
 *
 * 写端口是 no-op：本入口只证明"画得出来、布局没炸"，交互验证见 App 侧取证 Activity 的说明。
 */
@Composable
fun SettingsChatTextAppearancePreviewCard(
    appearance: McaChatTextAppearance = McaChatTextAppearance(
        scale = 1.2f,
        textColorArgb = 0xFF10456B.toInt()
    ),
    reading: McaChatReading = McaChatReading(autoReadAloud = true, speechRate = 1.2f),
    engineAvailable: Boolean? = null
) {
    val textControl = object : McaChatTextAppearanceControl {
        override fun setScale(scale: Float) = Unit
        override fun setColor(argb: Int?) = Unit
    }
    val readingControl = object : McaChatReadingControl {
        override fun setAutoReadAloud(enabled: Boolean) = Unit
        override fun setSpeechRate(rate: Float) = Unit
    }
    CompositionLocalProvider(
        LocalMcaChatTextAppearance provides appearance,
        LocalMcaChatTextAppearanceControl provides textControl,
        LocalMcaChatReading provides reading,
        LocalMcaChatReadingControl provides readingControl,
        LocalMcaSpeechEngineAvailable provides engineAvailable
    ) {
        SettingsChatTextAppearanceCard()
    }
}
