package com.muyuchat.feature.chat

import androidx.compose.foundation.Canvas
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
internal fun ChatDeviceUsageTrend(key: String, history: List<ChatDeviceUsageSample>, accent: Color) {
    if (key !in listOf("cpu", "memory", "gpu", "npu") || history.isEmpty()) return
    val points = history.map {
        when (key) {
            "cpu" -> it.cpuPercent to if (it.processCpu) R.string.chat_device_status_process else R.string.chat_device_status_load
            "gpu" -> it.gpuPercent to if (it.gpuEstimated) R.string.chat_device_status_estimate else R.string.chat_device_status_load
            "npu" -> it.npuPercent to if (it.npuEstimated) R.string.chat_device_status_estimate else R.string.chat_device_status_load
            else -> it.memoryPercent to R.string.chat_device_status_load
        }
    }
    val (value, source) = points.last()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (value == null) stringResource(R.string.chat_device_status_missing)
            else stringResource(source) + " " + value.roundToInt() + "%",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1.4f)
        )
        Canvas(Modifier.weight(1f).padding(horizontal = 3.dp).height(22.dp)) {
            val radius = 1.5.dp.toPx()
            drawLine(accent.copy(alpha = 0.2f), Offset(0f, center.y), Offset(size.width, center.y))
            var previous: Offset? = null
            points.forEachIndexed { index, (percent, kind) ->
                val point = percent?.takeIf { kind == source }?.let {
                    Offset(size.width * (30 - points.size + index) / 29f,
                        radius + (size.height - 2 * radius) * (1 - it.coerceIn(0f, 100f) / 100))
                }
                if (point != null) {
                    previous?.let { drawLine(accent, it, point, 1.5.dp.toPx()) }
                    drawCircle(accent, radius, point)
                }
                previous = point
            }
        }
    }
}
