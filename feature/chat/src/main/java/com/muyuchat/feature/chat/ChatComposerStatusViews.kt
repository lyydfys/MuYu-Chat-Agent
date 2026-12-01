package com.muyuchat.feature.chat
import com.muyuchat.core.designsystem.McaIcons

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField






import com.muyuchat.feature.chat.ImeAwareAlertDialog as AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import com.muyuchat.core.designsystem.McaIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import com.muyuchat.feature.chat.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.muyuchat.core.engine.ChatImageAttachment
import com.muyuchat.core.engine.visionDeduplicationKey
import com.muyuchat.core.engine.ReasoningMode
import com.muyuchat.core.engine.contract.error.StableErrorCode
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.muyuchat.core.designsystem.McaIconSize


/**
 * Whether a composer status row must render in the error colour.
 *
 * The answer comes from the shared structured failure classification, not from this row reading the
 * sentence: [guidanceFailureOf] decides from the cross-layer [StableErrorCode] when the producer
 * published one, from wire codes and HTTP statuses carried inside the message, and only after that
 * from the single transitional status-text source that `GuidanceNotice` uses as well. Cancellations
 * resolve to "no failure", so a stopped turn keeps the neutral colour.
 *
 * 已知缺陷残留：`statusMessage` 的生产方目前仍只发布本地化文案、不带 [StableErrorCode]，所以一条
 * 英文状态在没有任何 wire 码时仍拿不到“失败”这个事实。修法在生产端（码与文案一起发布），本文件
 * 不再自己猜措辞；调用方手里有码时通过 `code` 传入，结论与界面语种无关。
 */
internal fun composerStatusIsError(message: String, code: StableErrorCode? = null): Boolean =
    guidanceFailureOf(message, code) != null

@Composable
internal fun ComposerStatusMessage(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 是否为错误态。
     *
     * 传了就按传入值，不再从文案反推语义 —— 英文界面必须走这条路径，否则错误不会标红。
     * 传 null 表示调用方没有结构化标志，退回到 [composerStatusIsError] 的共享失败分类
     * （错误码 / wire 码优先，措辞只在那个唯一的过渡分类器里被读取一次）。
     */
    isError: Boolean? = null
) {
    val isError = isError ?: composerStatusIsError(message)
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = McaIcons.Info,
            contentDescription = null,
            modifier = Modifier.size(McaIconSize.Xs),
            tint = contentColor
        )
        Spacer(modifier = Modifier.width(7.dp))
        Text(
            text = message,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        McaIconButton(
            contentDescription = stringResource(R.string.chat_status_dismiss),
            onClick = onDismiss,
            modifier = Modifier.size(28.dp),
            size = 28.dp,
            glyphSize = McaIconSize.Xs
        ) {
            Icon(
                imageVector = McaIcons.Close,
                contentDescription = null,
                tint = contentColor
            )
        }
    }
}

@Composable
internal fun WebSearchStatusChip(
    message: String,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    val darkTheme = LocalMcaDarkTheme.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = if (active && !darkTheme) Color(0xFFEAF1FF) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        shape = CircleShape
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                McaIcons.Search,
                contentDescription = null,
                modifier = Modifier.size(McaIconSize.Xs),
                tint = if (active) mcaChatAccent() else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(8.dp))
            // Capsule status text changes (search started -> sources found, etc.) cross-fade with a
            // spring instead of hard-swapping. Crossfade draws alpha in the graphics layer, so no
            // animation value is read during composition.
            Crossfade(
                targetState = message,
                animationSpec = spring(
                    dampingRatio = ChatMotion.CONTROL_DAMPING_RATIO,
                    stiffness = ChatMotion.CONTROL_STIFFNESS
                ),
                label = "webSearchStatusCapsule"
            ) { statusText ->
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Agent 模式的常驻状态芯片。
 *
 * ## 为什么需要它（体验缺陷，2026-11-14）
 *
 * 此前 Agent 模式**没有任何可视状态**：唯一能看到它的地方是「+」菜单里的那一行文字
 * （开启后文案变成「退出 Agent 模式」）。也就是说，用户开启后关上菜单，
 * 界面上就再也看不出当前是不是 Agent 模式 —— 而它决定了这一条消息会走工具循环、
 * 会花云端 token、会把回复渲染成「Agent 总结」卡片。
 *
 * 同样的道理反过来：新用户不打开「+」菜单，根本不知道有这个模式，
 * 而"把 agent 页融入聊天页"要兑现的正是"用户能感知到 Agent 在这里"。
 *
 * 所以这里给一个和联网检索胶囊同款、同位置的常驻芯片：开启时出现，点一下退出。
 */
@Composable
internal fun AgentModeChip(
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val darkTheme = LocalMcaDarkTheme.current
    val label = stringResource(R.string.chat_composer_agent_mode_chip)
    val exitLabel = stringResource(R.string.chat_composer_agent_mode_chip_exit)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .clickable(onClick = onExit)
            .semantics { contentDescription = exitLabel },
        color = if (darkTheme) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
        } else {
            Color(0xFFEAF1FF)
        },
        shape = CircleShape
    ) {
        val accent = mcaChatAccent()
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                McaIcons.Build,
                contentDescription = null,
                modifier = Modifier.size(McaIconSize.Xs),
                tint = accent
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                color = accent,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = exitLabel,
                color = accent.copy(alpha = 0.72f),
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}
