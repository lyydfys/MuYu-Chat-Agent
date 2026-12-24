package com.muyuchat.mca.overlay.live

import com.muyuchat.mca.agent.live.AgentLiveConfig
import com.muyuchat.mca.agent.live.AgentLiveController

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme

/**
 * 「实时副驾 & 极速模式」配置卡：
 * - Phase 1：主屏实时浮层（点击涟漪标注 + 急停条）与后台虚拟屏自动小窗；
 * - Phase 2：Fast GUI 极速模式（无障碍语义树优先、按需截屏、精简推理指令）；
 * - Phase 3：实时语音插话纠偏与口令急停。
 */
@Composable
internal fun AgentLiveCopilotSettingsCard(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        AgentLiveController.attachContext(context, AgentLiveOverlayService)
    }

    val settings by AgentLiveConfig.settings.collectAsState()
    val liveState by AgentLiveController.state.collectAsState()
    var overlayGranted by remember { mutableStateOf(AgentLiveController.hasOverlayPermission(context)) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayGranted = AgentLiveController.hasOverlayPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val softGlass = LocalMcaSoftGlassTheme.current
    val cardColor = if (softGlass) {
        MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = cardColor,
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "实时副驾与极速执行",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (overlayGranted) {
                            "悬浮窗权限已就绪 · 支持实时标注、虚拟屏小窗与语音插话"
                        } else {
                            "需先开启「显示在其他应用上层」权限才能展示实时浮层与虚拟屏小窗"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (overlayGranted) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!overlayGranted) {
                    FilledTonalButton(
                        onClick = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(intent) }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("去授权悬浮窗")
                    }
                } else {
                    FilledTonalButton(
                        onClick = {
                            if (liveState.overlayVisible) {
                                AgentLiveOverlayService.stop(context)
                            } else {
                                AgentLiveController.showOverlayPreview(context)
                            }
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.filledTonalButtonColors()
                    ) {
                        Text(if (liveState.overlayVisible) "关闭实时控制条" else "预览实时控制条")
                    }
                    if (liveState.virtualScreen != null) {
                        OutlinedButton(
                            onClick = { AgentLiveController.toggleVirtualScreenPip() }
                        ) {
                            Text(if (liveState.pipExpanded) "收起虚拟屏小窗" else "展开虚拟屏小窗")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            LiveToggleRow(
                title = "实时标注与悬浮控制条",
                subtitle = "执行时显示点击涟漪轨迹、当前动作状态与一键急停",
                checked = settings.liveOverlayEnabled,
                onCheckedChange = { enabled ->
                    AgentLiveConfig.update(context) { it.copy(liveOverlayEnabled = enabled) }
                    if (!enabled) {
                        AgentLiveOverlayService.stop(context)
                    }
                }
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))

            LiveToggleRow(
                title = "后台虚拟屏自动弹出小窗",
                subtitle = "开启后虚拟屏运行时自动展开可拖拽小窗，支持直接点击接管",
                checked = settings.virtualScreenPipAutoOpen,
                onCheckedChange = { enabled ->
                    AgentLiveConfig.update(context) { it.copy(virtualScreenPipAutoOpen = enabled) }
                }
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))

            LiveToggleRow(
                title = "Fast GUI 极速模式",
                subtitle = "优先使用无障碍语义树，文本充足时跳过冗余截屏，降低单步延迟",
                checked = settings.fastGuiModeEnabled,
                onCheckedChange = { enabled ->
                    AgentLiveConfig.update(context) { it.copy(fastGuiModeEnabled = enabled) }
                }
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))

            LiveToggleRow(
                title = "实时语音插话与口令急停",
                subtitle = "任务运行中点击浮层麦克风随时纠偏，说「停下 / 停止」立即中止",
                checked = settings.voiceSteeringEnabled,
                onCheckedChange = { enabled ->
                    AgentLiveConfig.update(context) { it.copy(voiceSteeringEnabled = enabled) }
                }
            )
        }
    }
}

@Composable
private fun LiveToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}
