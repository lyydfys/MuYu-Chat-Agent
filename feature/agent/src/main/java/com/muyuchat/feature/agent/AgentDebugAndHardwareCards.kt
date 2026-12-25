@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.muyuchat.feature.agent

import com.muyuchat.core.designsystem.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.deviceprofile.DeviceAccelerationAnalyzer
import com.muyuchat.core.deviceprofile.DeviceProfile
import com.muyuchat.core.designsystem.McaIconSize

// 本文件的界面文案全部来自 res/values(-en)/strings_agent_agent_debug_and_hardware_cards.xml，
// 资源名前缀 agent_debug_and_hardware_cards_。
// 约定：Text(...) 的参数、MetricCard(...) 的命名参数都属于组合作用域，可以直接调用
// stringResource；带变量的句子一律在函数顶层先取成 val，再传给下面的组合调用；
// 按值分支的 socText / temperatureText 是纯函数，单独改成 @Composable 才能读资源。

@Composable
internal fun AgentSurfaceCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val isDark = LocalMcaDarkTheme.current
    val containerColor = if (softGlass) {
        if (isDark) MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)
        else MaterialTheme.colorScheme.surface.copy(alpha = 0.84f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val border = if (softGlass) {
        mcaGlassCardBorder()
    } else {
        McaHairline.stroke()
    }
    Surface(
        modifier = modifier.mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false),
        color = containerColor,
        shape = McaShape.Card,
        border = border,
        shadowElevation = 0.dp,
        content = content
    )
}

@Composable
internal fun HardwareOverview(profile: DeviceProfile) {
    val platformTitle = stringResource(R.string.agent_debug_and_hardware_cards_platform_title)
    val modelDetail = stringResource(
        R.string.agent_debug_and_hardware_cards_model_detail,
        socDisplayName(profile)
    )
    val coresTitle = stringResource(R.string.agent_debug_and_hardware_cards_cores_title)
    val coresDetail = stringResource(R.string.agent_debug_and_hardware_cards_cores_detail)
    val memoryTitle = stringResource(R.string.agent_debug_and_hardware_cards_memory_title)
    // 温度文本依赖 batteryTemperatureC，先算成 String 再拼进带位置的资源条目。
    val temperatureLabel = temperatureText(profile.batteryTemperatureC)
    val memoryDetail = stringResource(
        R.string.agent_debug_and_hardware_cards_memory_detail,
        formatAgentBytes(profile.displayTotalRamBytes),
        formatAgentBytes(profile.modelMemoryBudgetBytes),
        temperatureLabel
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            MetricCard(
                title = platformTitle,
                value = socText(profile.socFamily.name),
                detail = modelDetail,
                modifier = Modifier.weight(1f)
            )
            MetricCard(
                title = coresTitle,
                value = "${profile.estimatedBigCores}/${profile.cpuCores}",
                detail = coresDetail,
                modifier = Modifier.weight(1f)
            )
        }
        AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(memoryTitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(formatAgentBytes(profile.availableRamBytes), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        memoryDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val progress = if (profile.displayTotalRamBytes > 0) {
                    (profile.availableRamBytes.toFloat() / profile.displayTotalRamBytes.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.size(52.dp),
                    strokeWidth = 6.dp,
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primaryContainer
                )
            }
        }
    }
}

@Composable
private fun MetricCard(title: String, value: String, detail: String, modifier: Modifier = Modifier) {
    AgentSurfaceCard(modifier = modifier) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun DebugSummaryCard(summary: AgentDebugSummaryPresentation) {
    val sectionTitle = stringResource(R.string.agent_debug_and_hardware_cards_this_run_title)
    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(sectionTitle)
            Text(
                summary.completionText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StaticStatusTag(summary.labels.speedText)
                StaticStatusTag(summary.labels.ttftText)
            }
            Text(
                summary.resourceText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            summary.errorText?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
internal fun DebugDetailsCard(presentation: AgentDebugDetailsPresentation) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    // 展开/收起是在 McaButton 的 content lambda 里渲染的，那里不能调 stringResource，
    // 所以在组合顶层先取好两条动作文案。
    val sectionTitle = stringResource(R.string.agent_debug_and_hardware_cards_details_title)
    val collapseLabel = stringResource(R.string.agent_debug_and_hardware_cards_action_collapse)
    val expandLabel = stringResource(R.string.agent_debug_and_hardware_cards_action_view)
    val threadSweepTitle = stringResource(R.string.agent_debug_and_hardware_cards_thread_sweep_title)
    val shortBenchmarkTitle = stringResource(R.string.agent_debug_and_hardware_cards_short_benchmark_title)
    val explanationTitle = stringResource(R.string.agent_debug_and_hardware_cards_explanation_title)
    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionTitle(sectionTitle)
                McaButton(style = McaButtonStyle.Text, onClick = { expanded = !expanded }) {
                    Text(if (expanded) collapseLabel else expandLabel)
                    Icon(
                        if (expanded) McaIcons.ExpandLess else McaIcons.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                }
            }
            if (!expanded) {
                Text(
                    presentation.collapsedText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                return@Column
            }

            if (presentation.trialRows.isNotEmpty()) {
                Text(threadSweepTitle, fontWeight = FontWeight.SemiBold)
                presentation.trialRows.forEach { trial ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            trial.headerText,
                            fontWeight = if (trial.selected) FontWeight.Bold else FontWeight.Normal
                        )
                        Text(
                            trial.speedText,
                            color = if (trial.selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (trial.selected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                    Text(
                        trial.detailText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Text(shortBenchmarkTitle, fontWeight = FontWeight.SemiBold)
                Text(
                    presentation.shortBenchmarkText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            presentation.explanationText?.let { explanation ->
                Text(explanationTitle, fontWeight = FontWeight.SemiBold)
                Text(
                    explanation,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
@Composable
internal fun BenchmarkHistoryCard(history: List<BenchmarkHistoryRowPresentation>, totalCount: Int) {
    val sectionTitle = stringResource(R.string.agent_debug_and_hardware_cards_history_title)
    val historySummary = stringResource(
        R.string.agent_debug_and_hardware_cards_history_summary,
        history.size,
        totalCount
    )
    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(sectionTitle)
            Text(
                historySummary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            history.forEach { item ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(item.titleText, fontWeight = FontWeight.Medium)
                    Text(
                        item.detailText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
internal fun AgentDecisionHistoryCard(history: List<AgentDecisionRowPresentation>) {
    val sectionTitle = stringResource(R.string.agent_debug_and_hardware_cards_decisions_title)
    val decisionsSummary = stringResource(
        R.string.agent_debug_and_hardware_cards_decisions_summary,
        history.size
    )
    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(sectionTitle)
            Text(
                decisionsSummary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            history.forEach { item ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(item.titleText, fontWeight = FontWeight.Medium)
                    Text(item.detailText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// 原来这里是纯函数，无法调用 stringResource；它只在组合作用域被调用一次，
// 因此改成 @Composable 后按值分支直接读资源，展示文本不变。
@Composable
private fun socText(value: String): String = when (value.lowercase()) {
    "snapdragon" -> stringResource(R.string.agent_debug_and_hardware_cards_soc_snapdragon)
    "dimensity" -> stringResource(R.string.agent_debug_and_hardware_cards_soc_dimensity)
    // Exynos、Tensor 是中英文写法一致的品牌专名，不需要资源条目。
    "exynos" -> "Exynos"
    "tensor" -> "Tensor"
    "kirin" -> stringResource(R.string.agent_debug_and_hardware_cards_soc_kirin)
    else -> stringResource(R.string.agent_debug_and_hardware_cards_soc_unknown)
}

private fun socDisplayName(profile: DeviceProfile): String {
    val raw = profile.accelerationProfile.chipsetCode.ifBlank {
        profile.socModel.ifBlank { profile.socManufacturer }
    }
    return DeviceAccelerationAnalyzer.publicChipsetDisplayName(raw, profile.socFamily)
}

// 说明：thermalText 目前在本模块内没有调用点（本次抽取前就是未使用的私有函数），
// 但为保证本文件不再残留中文界面文案，仍按同一规则改为 @Composable 并抽取资源。
@Composable
private fun thermalText(value: String): String {
    val unknownText = stringResource(R.string.agent_debug_and_hardware_cards_unknown)
    return when (value.lowercase()) {
        "none" -> stringResource(R.string.agent_debug_and_hardware_cards_thermal_normal)
        "light" -> stringResource(R.string.agent_debug_and_hardware_cards_thermal_light)
        "moderate" -> stringResource(R.string.agent_debug_and_hardware_cards_thermal_moderate)
        "severe" -> stringResource(R.string.agent_debug_and_hardware_cards_thermal_severe)
        "critical", "emergency", "shutdown" ->
            stringResource(R.string.agent_debug_and_hardware_cards_thermal_critical)
        else -> unknownText
    }
}

@Composable
private fun temperatureText(value: Float?): String {
    val unknownText = stringResource(R.string.agent_debug_and_hardware_cards_unknown)
    return value?.let { "%.1f°C".format(it) } ?: unknownText
}
