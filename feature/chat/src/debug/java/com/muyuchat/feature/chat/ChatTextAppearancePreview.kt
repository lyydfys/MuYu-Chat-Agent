package com.muyuchat.feature.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.appearance.LocalMcaChatTextAppearance
import com.muyuchat.core.designsystem.appearance.McaChatTextAppearance

/**
 * 正文外观的真机取证预览（仅 debug 变体，不进产品包）。
 *
 * ## 为什么要它
 *
 * XSpace（user 999）的窗口能被 `screencap` 抓到，但 `adb shell input` 的触摸事件到不了它的
 * 窗口（MIUI 分身把输入通道留在机主空间）。所以"点开外观页再截图"这条路在本机走不通；能验证的
 * 是**渲染结果**本身。这里把同一段文字按两套偏好各画一遍，一次截图即可对比。
 *
 * 两栏都走真实的 `ChatTextMetrics` 路径（`body()` / `userBody()` / `bodyColor()` / `code()`），
 * 所以字号、行高、颜色都是真机实测值，不是另写一份样式。
 */
@Composable
fun ChatTextAppearancePreview() {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("默认外观（1.0×，正文跟随主题）", style = MaterialTheme.typography.labelLarge)
        PreviewBubble(McaChatTextAppearance.Default)
        Text("已调整（1.3×，深蓝正文）", style = MaterialTheme.typography.labelLarge)
        PreviewBubble(
            McaChatTextAppearance(scale = 1.3f, textColorArgb = 0xFF10456B.toInt())
        )
    }
}

@Composable
private fun PreviewBubble(appearance: McaChatTextAppearance) {
    CompositionLocalProvider(LocalMcaChatTextAppearance provides appearance) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                "助手回复：手机本地运行大模型的聊天应用。这一段用来对比字号与行高，" +
                    "汉字会填满字身，放大后更容易看清，也不必一直凑近屏幕。",
                style = ChatTextMetrics.body(),
                color = ChatTextMetrics.bodyColor()
            )
            Text(
                "用户消息：这一段用气泡自己的 16sp/24sp 口径，同样跟随倍数缩放。",
                style = ChatTextMetrics.userBody(),
                color = MaterialTheme.colorScheme.onPrimaryContainer
            )
            Text(
                "代码与表格保持各自配色：val x = 1",
                style = ChatTextMetrics.code(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
