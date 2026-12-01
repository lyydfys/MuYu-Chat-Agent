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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties

/**
 * 「按住说话」时浮在输入区上方的实时字幕卡片。
 *
 * ## 为什么单独一个 Composable
 *
 * 这段文案之前直接写在 [ChatVoiceInputButton] 的 pointerInput 回调旁边，要验证「partial 真的
 * 显示在输入区」只能按住真机说话。现在把手势/会话状态机与**纯渲染**分开：这个函数的所有输入
 * （有没有会话、partial、宿主提示、失败文案、两个固定标签）都由参数传入，自己不读 Android
 * 服务、不持有状态、不发起识别，因此能在 JVM（Robolectric + Compose）上渲染并断言语义树。
 * 生产控件每次重组都调用**同一个**函数（不是测试副本），测试与线上共用一份显示逻辑。
 *
 * ## 显示优先级：一个槽位只放一句
 *
 * 1. [noticeLabel]：失败/权限类提示（会话已经结束，但必须让用户看到原因）；
 * 2. [partialText]：识别器当前听到的词；
 * 3. [hintText]：宿主解释「为什么这次没有实时字幕」（例如未安装流式模型，已改用整段识别）；
 * 4. [listeningLabel]：「正在听…」——partial 与提示都为空时的占位，**不许留空行**。
 *
 * 因为只有这一个 `Text` 槽位，partial 与 hint 不可能同时出现：partial 一到就顶掉提示，这正是
 * 用户看到的「实时字幕接管了说明文字」。空白串一律当作「没有这句」，不会被渲染成空标签。
 *
 * 卡片放在 [Popup] 而不是输入行内部：输入行几何是冻结的，在那里长出一行文字会把发送按钮推到
 * 用户拇指下面（见 [ChatVoiceInputButton] 的手势说明）。
 */
@Composable
internal fun ChatVoiceLiveCaption(
    /** 会话在听、或有一个需要显示的错误文案。false 时整张卡片不存在。 */
    visible: Boolean,
    /** 正在听：决定是否显示第二条「上滑取消」。 */
    listening: Boolean,
    partialText: String,
    hintText: String,
    noticeLabel: String?,
    listeningLabel: String,
    cancelLabel: String
) {
    if (!visible) return

    // 空白文案不能占住槽位：空串/纯空白与「没有这句话」等价。
    val notice = noticeLabel?.takeIf { it.isNotBlank() }
    val caption = notice
        ?: partialText.ifBlank { hintText.ifBlank { listeningLabel } }

    Popup(
        alignment = Alignment.TopCenter,
        properties = PopupProperties(focusable = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .background(
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f),
                    RoundedCornerShape(14.dp)
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (listening) {
                Text(
                    text = cancelLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
