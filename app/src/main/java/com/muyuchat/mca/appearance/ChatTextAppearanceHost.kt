package com.muyuchat.mca.appearance

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.muyuchat.core.designsystem.LocalMcaChatReading
import com.muyuchat.core.designsystem.LocalMcaChatReadingControl
import com.muyuchat.core.designsystem.McaChatReading
import com.muyuchat.core.designsystem.McaChatReadingControl
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearance
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearanceControl
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearance
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearanceControl
import kotlinx.coroutines.flow.StateFlow

/**
 * 把用户可调的正文外观接到聊天渲染上。
 *
 * ## 为什么是一个宿主而不是参数
 *
 * 正文渲染点在 `feature:chat`（Markdown 块、富文本块、用户气泡），写入入口在
 * `feature:settings` 的外观页，两边都不能依赖 `:app`。用 CompositionLocal 注入的话，
 * 中间的消息列表、气泡、操作行**一行都不用改**——这和 `ChatSpeechHost` 是同一套做法。
 *
 * ## 谁持有唯一实例
 *
 * [AppearanceController] 由 `FirstRunState` 持有（进程级、applicationContext），这里是**只读**
 * 投影加一个窄写端口。所以"正文字号"这件事只有一个权威来源：页面重组、旋转、换会话都不会
 * 造出第二份值。
 *
 * ## 默认值等于旧行为
 *
 * 控制器读不出偏好时回落到 `McaChatTextAppearance.Default`（倍数 1.0、颜色跟随主题），
 * 于是本宿主存在与否对默认用户的渲染结果没有影响。
 */
@Composable
internal fun ChatTextAppearanceHost(
    appearanceFlow: StateFlow<McaChatTextAppearance>,
    readingFlow: StateFlow<McaChatReading>,
    onScaleChange: (Float) -> Unit,
    onColorChange: (Int?) -> Unit,
    onAutoReadAloudChange: (Boolean) -> Unit,
    onSpeechRateChange: (Float) -> Unit,
    content: @Composable () -> Unit
) {
    // 必须收集而不是读 `.value`：滑杆拖动要在同一帧把新字号推到所有正文渲染点。
    val appearance by appearanceFlow.collectAsStateWithLifecycle()
    val control = remember(onScaleChange, onColorChange) {
        object : McaChatTextAppearanceControl {
            override fun setScale(scale: Float) {
                onScaleChange(scale)
            }

            override fun setColor(argb: Int?) {
                onColorChange(argb)
            }
        }
    }
    val reading by readingFlow.collectAsStateWithLifecycle()
    val readingControl = remember(onAutoReadAloudChange, onSpeechRateChange) {
        object : McaChatReadingControl {
            override fun setAutoReadAloud(enabled: Boolean) {
                onAutoReadAloudChange(enabled)
            }

            override fun setSpeechRate(rate: Float) {
                onSpeechRateChange(rate)
            }
        }
    }
    CompositionLocalProvider(
        LocalMcaChatTextAppearance provides appearance,
        LocalMcaChatTextAppearanceControl provides control,
        LocalMcaChatReading provides reading,
        LocalMcaChatReadingControl provides readingControl
    ) {
        content()
    }
}
