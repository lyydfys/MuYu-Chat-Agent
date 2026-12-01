package com.muyuchat.mca

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.McaTonal
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.mca.priv.PrivChannelHints
import com.muyuchat.mca.priv.PrivChannelState
import com.muyuchat.mca.priv.PrivChannelGuideText

/**
 * 「内置特权通道」引导卡（M3）。
 *
 * 刻意做成**独立组件**：Agent 配置页目前是他人未提交的文件，把引导塞进那 500 行里既难审又容易
 * 冲突。这里只吃「状态 + 包名」，谁都能在需要的位置放一张。
 *
 * 三种状态对应三种**可执行动作**，而不是三段状态描述：
 * 就绪 → 什么都不用做；待启动 → 给一条可复制的命令；装配缺失 → 让用户重装（这是构建问题）。
 */
@Composable
internal fun PrivChannelGuideCard(
    state: PrivChannelState,
    packageName: String,
    /** 实际落盘的脚本路径；为 null 时退回按包名推算的规范路径。 */
    scriptPath: String? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val hint = remember(state) { PrivChannelHints.of(state) }
    var copied by remember(state) { mutableStateOf(false) }
    val command = remember(packageName, scriptPath) {
        PrivChannelGuideText.commandFor(scriptPath, packageName)
    }

    val softGlass = LocalMcaSoftGlassTheme.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false),
        shape = McaShape.Card,
        color = if (softGlass) MaterialTheme.colorScheme.surface else McaTonal.fill(),
        border = androidx.compose.foundation.BorderStroke(
            McaHairline.Width,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (softGlass) 0.34f else 0.6f)
        )
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                text = stringResource(R.string.priv_channel_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = when (hint.action) {
                    PrivChannelHints.Action.NONE ->
                        if (state == PrivChannelState.Probing) {
                            stringResource(R.string.priv_channel_probing)
                        } else {
                            stringResource(R.string.priv_channel_ready)
                        }
                    PrivChannelHints.Action.RUN_SCRIPT -> stringResource(R.string.priv_channel_awaiting)
                    PrivChannelHints.Action.REPORT_ASSET_MISSING ->
                        stringResource(R.string.priv_channel_asset_missing)
                    PrivChannelHints.Action.RETRY_OR_CHECK ->
                        stringResource(R.string.priv_channel_failed, hint.reasonCode)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (hint.action == PrivChannelHints.Action.RUN_SCRIPT) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = androidx.compose.foundation.BorderStroke(
                        McaHairline.Width,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f)
                    )
                ) {
                    Text(
                        text = command,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(
                                android.content.ClipData.newPlainText("MCA privileged channel", command)
                            )
                            copied = true
                        }
                    ) {
                        Text(stringResource(if (copied) R.string.priv_channel_copied else R.string.priv_channel_copy))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.priv_channel_why),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}