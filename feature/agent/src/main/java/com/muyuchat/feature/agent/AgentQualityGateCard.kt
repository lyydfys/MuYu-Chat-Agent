package com.muyuchat.feature.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle

/**
 * 30 题质量门禁入口。
 *
 * 只提供触发与说明：跑批由引擎流式口直接驱动，不经过聊天 UI，也不写聊天历史，
 * 因此这里不展示逐题明细（明细在 logs/mca-quality-gate.jsonl），上次结果由页面顶部的状态行给出。
 */
@Composable
internal fun QualityGateCard(
    enabled: Boolean,
    onRunQualityGate: () -> Unit
) {
    val title = stringResource(R.string.agent_quality_gate_title)
    val summary = stringResource(R.string.agent_quality_gate_summary)
    val cost = stringResource(R.string.agent_quality_gate_cost)
    val action = stringResource(R.string.agent_quality_gate_action)
    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SectionTitle(title)
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                cost,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = onRunQualityGate,
                enabled = enabled
            ) {
                Text(action)
            }
        }
    }
}
