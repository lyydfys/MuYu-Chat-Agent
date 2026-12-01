package com.muyuchat.mca.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import com.muyuchat.core.designsystem.LocalMcaChatReading
import com.muyuchat.core.designsystem.LocalMcaChatReadingControl
import com.muyuchat.core.designsystem.McaChatReading
import com.muyuchat.core.designsystem.McaChatReadingControl
import com.muyuchat.core.designsystem.McaTheme
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearance
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearanceControl
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearance
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearanceControl
import com.muyuchat.feature.chat.ChatTextAppearancePreview
import com.muyuchat.feature.settings.SettingsChatTextAppearancePreviewCard

/**
 * 正文外观渲染预览：只用于真机取证，不参与产品流程，也不在发布变体里出现。
 *
 * XSpace（user 999）的窗口可以被 `screencap` 抓到，但 `adb shell input` 的触摸事件到不了它的
 * 窗口（MIUI 分身把输入通道留在机主空间），所以本机无法"点开外观页再截图"。这个入口把默认与
 * 已调整两套偏好并排画出来，一次截图就能对比——渲染路径与聊天页完全一致。
 *
 * 用法：
 * ```
 * adb shell am start -W --user 999 -n com.muyuchat.mca/.debug.AppearancePreviewActivity
 * adb shell screencap -p /sdcard/a.png && adb pull /sdcard/a.png
 * ```
 */
class AppearancePreviewActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            McaTheme {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp)
                ) {
                    ChatTextAppearancePreview()
                    SettingsCardPreview()
                }
            }
        }
    }

    /**
     * 外观页新增的两行（字号滑杆 + 颜色 + 朗读开关）在真机上的实际渲染。
     *
     * 写端口用 no-op 实现：这个入口只证明"画得出来、布局没炸"，不承担交互验证
     * （XSpace 的窗口收不到 adb 触摸事件，见 KDoc）。
     */
    @androidx.compose.runtime.Composable
    private fun SettingsCardPreview() {
        val textControl = object : McaChatTextAppearanceControl {
            override fun setScale(scale: Float) = Unit
            override fun setColor(argb: Int?) = Unit
        }
        val readingControl = object : McaChatReadingControl {
            override fun setAutoReadAloud(enabled: Boolean) = Unit
            override fun setSpeechRate(rate: Float) = Unit
        }
        CompositionLocalProvider(
            LocalMcaChatTextAppearance provides McaChatTextAppearance(
                scale = 1.2f,
                textColorArgb = 0xFF10456B.toInt()
            ),
            LocalMcaChatTextAppearanceControl provides textControl,
            LocalMcaChatReading provides McaChatReading(autoReadAloud = true, speechRate = 1.2f),
            LocalMcaChatReadingControl provides readingControl
        ) {
            SettingsChatTextAppearancePreviewCard(
                appearance = McaChatTextAppearance(scale = 1.2f, textColorArgb = 0xFF10456B.toInt()),
                reading = McaChatReading(autoReadAloud = true, speechRate = 1.2f)
            )
        }
    }
}
