package com.muyuchat.feature.chat

import androidx.compose.foundation.Canvas
import androidx.compose.material3.TextButton
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun UsageTrendToggle(visible: Boolean, toggle: () -> Unit) {
    TextButton(onClick = toggle) {
        Text(
            stringResource(if (visible) R.string.chat_device_hide_charts else R.string.chat_device_show_charts),
            style = MaterialTheme.typography.labelMedium
        )
    }
}

@Composable
internal fun ChatDeviceUsageTrend(
    key: String, history: List<ChatDeviceUsageSample>, accent: Color, showBars: Boolean
) {
    if (key !in listOf("cpu", "memory", "gpu", "npu") || history.isEmpty()) return
    val points = history.takeLast(if (showBars) 30 else 1).map {
        when (key) {
            "cpu" -> it.cpuPercent to if (it.processCpu) R.string.chat_device_status_process else R.string.chat_device_status_load
            "gpu" -> it.gpuPercent to if (it.gpuEstimated) R.string.chat_device_status_estimate else R.string.chat_device_status_load
            "npu" -> it.npuPercent to if (it.npuEstimated) R.string.chat_device_status_estimate else R.string.chat_device_status_load
            else -> it.memoryPercent to R.string.chat_device_status_load
        }
    }
    val (raw, source) = points.last()
    val value = raw?.takeIf { it.isFinite() }?.coerceIn(0f, 100f)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (value == null) stringResource(R.string.chat_device_status_missing)
            else stringResource(source) + " " + value.roundToInt() + "%",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1.4f)
        )
        if (showBars) Canvas(
            Modifier.weight(2f).padding(horizontal = 3.dp).height(30.dp)
                .testTag("chat-device-bars-$key")
        ) {
            val step = size.width / 30f
            if (step <= 0f) return@Canvas
            val width = step * 0.68f
            val radius = CornerRadius(width / 2f)
            repeat(30) { slot ->
                val x = slot * step + (step - width) / 2f
                drawRoundRect(accent.copy(alpha = 0.07f), Offset(x, 0f), Size(width, size.height), radius)
                val (percent, kind) = points.getOrNull(slot + points.size - 30) ?: return@repeat
                if (kind != source || percent == null || !percent.isFinite()) return@repeat
                val height = (size.height * percent.coerceIn(0f, 100f) / 100f).coerceAtLeast(1.dp.toPx())
                val opacity = if (slot == 29) 1f else 0.36f + 0.42f * slot / 29f
                drawRoundRect(accent.copy(alpha = opacity), Offset(x, size.height - height),
                    Size(width, height), CornerRadius(minOf(width, height) / 2f))
            }
        }
    }
}
