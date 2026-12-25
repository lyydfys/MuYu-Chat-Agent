package com.muyuchat.feature.video.workspace.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaGroupedSection
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaHairline
import com.muyuchat.core.designsystem.McaMotion
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoExecutionResult
import com.muyuchat.core.video.contract.CloudVideoMode
import com.muyuchat.core.video.contract.CloudVideoModelCapabilities
import com.muyuchat.core.video.contract.CloudVideoModelOption
import com.muyuchat.core.video.contract.CloudVideoProbeResult
import com.muyuchat.core.video.contract.CloudVideoProgress
import com.muyuchat.core.video.contract.CloudVideoProtocol
import com.muyuchat.core.video.contract.CloudVideoStage
import com.muyuchat.core.video.contract.VideoDagPlanResult
import com.muyuchat.core.video.contract.VideoExecutionTarget
import com.muyuchat.feature.video.workspace.R

@Composable
internal fun cloudProtocolLabel(protocol: CloudVideoProtocol): String = when (protocol) {
    CloudVideoProtocol.OPENAI_COMPATIBLE -> stringResource(R.string.video_cloud_protocol_openai)
    CloudVideoProtocol.DASHSCOPE_WANX -> stringResource(R.string.video_cloud_protocol_dashscope)
    CloudVideoProtocol.VOLCENGINE_ARK -> stringResource(R.string.video_cloud_protocol_ark)
    CloudVideoProtocol.MINIMAX_HAILUO -> stringResource(R.string.video_cloud_protocol_minimax)
    CloudVideoProtocol.KLING_AI -> stringResource(R.string.video_cloud_protocol_kling)
    CloudVideoProtocol.SILICONFLOW -> stringResource(R.string.video_cloud_protocol_siliconflow)
    CloudVideoProtocol.GEMINI_VEO -> stringResource(R.string.video_cloud_protocol_veo)
    CloudVideoProtocol.CUSTOM_ASYNC_JSON -> stringResource(R.string.video_cloud_protocol_custom)
}

@Composable
internal fun VideoCloudConfigCard(
    config: CloudVideoConfig,
    models: List<CloudVideoModelOption>,
    modelsLoading: Boolean,
    probeResult: CloudVideoProbeResult?,
    probing: Boolean,
    initiallyExpanded: Boolean = !config.isConfigured,
    onSelectProtocol: (CloudVideoProtocol) -> Unit,
    onUpdateConfig: (CloudVideoConfig, Boolean) -> Unit,
    onFetchModels: () -> Unit,
    onProbe: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(config.isConfigured) { mutableStateOf(initiallyExpanded) }
    var showApiKey by remember(config.credentialScope) { mutableStateOf(false) }

    val activeProtocolLabel = cloudProtocolLabel(config.protocol)
    val summaryText = if (config.isConfigured) {
        stringResource(R.string.video_cloud_config_ready, activeProtocolLabel, config.modelId)
    } else {
        stringResource(R.string.video_cloud_config_unconfigured)
    }

    McaGroupedSection(
        modifier = modifier.testTag("video.cloud_config_card"),
        containerColor = MaterialTheme.colorScheme.surface,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .animateContentSize(McaMotion.sizeChangePx),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { expanded = !expanded }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.video_cloud_config_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (config.isConfigured) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (expanded) "▲" else "▼",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (expanded) {
                HorizontalDivider(
                    thickness = McaHairline.Width,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                )

                Text(
                    text = stringResource(R.string.video_cloud_protocol_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    CloudVideoProtocol.entries.forEach { protocol ->
                        val label = cloudProtocolLabel(protocol)
                        val selected = config.protocol == protocol
                        Surface(
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            },
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                width = if (selected) 1.dp else McaHairline.Width,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .heightIn(min = 48.dp)
                                .selectable(selected = selected, role = Role.RadioButton) { onSelectProtocol(protocol) }
                                .testTag("video.cloud_protocol_${protocol.id}"),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }

                McaTextField(
                    value = config.baseUrl,
                    onValueChange = { next ->
                        onUpdateConfig(config.copy(baseUrl = next), true)
                    },
                    label = { Text(stringResource(R.string.video_cloud_base_url_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("video.cloud_base_url"),
                )

                McaTextField(
                    value = config.apiKey,
                    onValueChange = { next ->
                        onUpdateConfig(config.copy(apiKey = next), false)
                    },
                    label = { Text(stringResource(R.string.video_cloud_api_key_label)) },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        Text(
                            text = if (showApiKey) "🙈" else "👁",
                            modifier = Modifier
                                .clickable { showApiKey = !showApiKey }
                                .padding(8.dp),
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("video.cloud_api_key"),
                )

                McaTextField(
                    value = config.modelId,
                    onValueChange = { next ->
                        onUpdateConfig(config.copy(modelId = next), false)
                    },
                    label = { Text(stringResource(R.string.video_cloud_model_id_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("video.cloud_model_id"),
                )

                if (models.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        models.take(12).forEach { opt ->
                            val selected = opt.id == config.modelId
                            Surface(
                                color = if (selected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                },
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onUpdateConfig(config.copy(modelId = opt.id), false) },
                            ) {
                                Text(
                                    text = opt.displayName,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }

                if (config.protocol == CloudVideoProtocol.CUSTOM_ASYNC_JSON) {
                    McaTextField(
                        value = config.customSubmitPath,
                        onValueChange = { onUpdateConfig(config.copy(customSubmitPath = it), false) },
                        label = { Text(stringResource(R.string.video_cloud_custom_submit_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    McaTextField(
                        value = config.customStatusPathTemplate,
                        onValueChange = { onUpdateConfig(config.copy(customStatusPathTemplate = it), false) },
                        label = { Text(stringResource(R.string.video_cloud_custom_status_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    McaButton(
                        onClick = onFetchModels,
                        style = McaButtonStyle.Outlined,
                        enabled = !modelsLoading && config.baseUrl.isNotBlank(),
                        modifier = Modifier.weight(1f).testTag("video.cloud_fetch_models"),
                    ) {
                        Text(
                            stringResource(
                                if (modelsLoading) R.string.video_cloud_fetching_models
                                else R.string.video_cloud_fetch_models,
                            ),
                        )
                    }
                    McaButton(
                        onClick = onProbe,
                        style = McaButtonStyle.Outlined,
                        enabled = !probing && config.baseUrl.isNotBlank(),
                        modifier = Modifier.weight(1f).testTag("video.cloud_probe"),
                    ) {
                        Text(
                            stringResource(
                                if (probing) R.string.video_cloud_probing
                                else R.string.video_cloud_probe_cta,
                            ),
                        )
                    }
                }

                probeResult?.let { probe ->
                    Text(
                        text = "${if (probe.reachable) "✓" else "✕"} ${probe.message} (${probe.latencyMs}ms)",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (probe.reachable) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.testTag("video.cloud_probe_result"),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SimpleCloudOptionsCard(
    cloudMode: CloudVideoMode,
    capabilities: CloudVideoModelCapabilities,
    aspectRatio: String,
    resolution: String,
    durationSec: Int,
    generateAudio: Boolean,
    progress: CloudVideoProgress,
    lastResult: CloudVideoExecutionResult?,
    onSelectMode: (CloudVideoMode) -> Unit,
    onSelectAspectRatio: (String) -> Unit,
    onSelectResolution: (String) -> Unit,
    onSelectDurationSec: (Int) -> Unit,
    onToggleAudio: (Boolean) -> Unit,
    onCancelCloud: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = McaShape.Card,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(McaShape.Card, McaSoftGlassTier.Regular, sampleBackdrop = false)
            .testTag("video.simple_cloud_options"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val modes = listOf(
                    CloudVideoMode.TEXT_TO_VIDEO to stringResource(R.string.video_cloud_mode_t2v),
                    CloudVideoMode.IMAGE_TO_VIDEO to stringResource(R.string.video_cloud_mode_i2v),
                    CloudVideoMode.FIRST_LAST_FRAME to stringResource(R.string.video_cloud_mode_fl2v),
                )
                modes.forEach { (m, label) ->
                    val enabled = m in capabilities.supportedModes
                    val selected = cloudMode == m
                    Surface(
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .heightIn(min = 48.dp)
                            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton) { onSelectMode(m) }
                            .testTag("video.cloud_mode_${m.name.lowercase()}"),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.45f)
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            OptionGroup(label = stringResource(R.string.video_cloud_aspect_label)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    capabilities.aspectRatios.forEach { ratio ->
                        PresetPill(
                            label = ratio,
                            selected = aspectRatio == ratio,
                            onClick = { onSelectAspectRatio(ratio) },
                        )
                    }
                }
            }

            OptionGroup(label = stringResource(R.string.video_cloud_resolution_label)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    capabilities.resolutions.forEach { res ->
                        PresetPill(
                            label = res,
                            selected = resolution == res,
                            onClick = { onSelectResolution(res) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            OptionGroup(label = stringResource(R.string.video_cloud_duration_label)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    capabilities.durationsSec.forEach { sec ->
                        val label = stringResource(R.string.video_cloud_duration_sec, sec)
                        PresetPill(
                            label = label,
                            selected = durationSec == sec,
                            onClick = { onSelectDurationSec(sec) },
                        )
                    }
                }
            }

            if (capabilities.supportsAudio) {
                OptionGroup(label = stringResource(R.string.video_cloud_audio_label)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PresetPill(
                            label = stringResource(R.string.video_cloud_audio_on),
                            selected = generateAudio,
                            onClick = { onToggleAudio(true) },
                            modifier = Modifier.weight(1f),
                        )
                        PresetPill(
                            label = stringResource(R.string.video_cloud_audio_off),
                            selected = !generateAudio,
                            onClick = { onToggleAudio(false) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.video_cloud_billing_notice),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val isRunning = progress.stage in setOf(
                CloudVideoStage.PREPARING,
                CloudVideoStage.SUBMITTING,
                CloudVideoStage.QUEUED,
                CloudVideoStage.GENERATING,
                CloudVideoStage.DOWNLOADING,
                CloudVideoStage.PUBLISHING,
            )
            if (isRunning) {
                val pct = (progress.progressFraction * 100f).toInt().coerceIn(0, 100)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(
                            R.string.video_cloud_status_running,
                            progress.detail.ifBlank { progress.stage.name },
                            pct,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    LinearProgressIndicator(
                        progress = { progress.progressFraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    McaButton(
                        onClick = onCancelCloud,
                        style = McaButtonStyle.Outlined,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.video_cloud_cancel_cta))
                    }
                }
            }

            when (lastResult) {
                is CloudVideoExecutionResult.Succeeded -> {
                    Text(
                        text = stringResource(R.string.video_cloud_status_succeeded, lastResult.localVideoPath),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                is CloudVideoExecutionResult.Failed -> {
                    Text(
                        text = stringResource(R.string.video_cloud_status_failed, lastResult.message),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                is CloudVideoExecutionResult.Canceled -> {
                    Text(
                        text = stringResource(R.string.video_cloud_status_canceled),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                null -> Unit
            }
        }
    }
}

@Composable
internal fun VideoHybridDagPanel(
    planResult: VideoDagPlanResult,
    targetOverrides: Map<String, VideoExecutionTarget>,
    onSetNodeTarget: (String, VideoExecutionTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    val autoLabel = stringResource(R.string.video_dag_target_auto)
    val localLabel = stringResource(R.string.video_dag_target_local)
    val cloudLabel = stringResource(R.string.video_dag_target_cloud)
    val comfyLabel = stringResource(R.string.video_dag_target_comfy)

    McaGroupedSection(
        modifier = modifier.testTag("video.hybrid_dag_panel"),
        containerColor = MaterialTheme.colorScheme.surface,
        border = BorderStroke(McaHairline.Width, McaHairline.default()),
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.video_dag_panel_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            when (planResult) {
                is VideoDagPlanResult.CycleDetected -> {
                    Text(
                        text = stringResource(
                            R.string.video_dag_cycle_error,
                            planResult.cycleNodeIds.joinToString(", "),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                is VideoDagPlanResult.MissingDependency -> {
                    Text(
                        text = "${planResult.nodeId} -> missing ${planResult.missingInputId}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                is VideoDagPlanResult.Planned -> {
                    Text(
                        text = stringResource(
                            R.string.video_dag_panel_summary,
                            planResult.plan.nodeCount,
                            planResult.plan.waveCount,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    planResult.plan.waves.forEachIndexed { idx, wave ->
                        val summary = wave.joinToString(" + ") { it.id }
                        Text(
                            text = stringResource(R.string.video_dag_wave_row, idx + 1, summary),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                        )
                        wave.forEach { node ->
                            val currentTarget = targetOverrides[node.id] ?: node.target
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "${node.id} (${node.typeId})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                val nextTarget = when (currentTarget) {
                                    VideoExecutionTarget.AUTO -> VideoExecutionTarget.LOCAL_NATIVE
                                    VideoExecutionTarget.LOCAL_NATIVE -> VideoExecutionTarget.CLOUD_API
                                    VideoExecutionTarget.CLOUD_API -> VideoExecutionTarget.REMOTE_COMFY
                                    VideoExecutionTarget.REMOTE_COMFY -> VideoExecutionTarget.AUTO
                                }
                                val targetText = when (currentTarget) {
                                    VideoExecutionTarget.AUTO -> autoLabel
                                    VideoExecutionTarget.LOCAL_NATIVE -> localLabel
                                    VideoExecutionTarget.CLOUD_API -> cloudLabel
                                    VideoExecutionTarget.REMOTE_COMFY -> comfyLabel
                                }
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .heightIn(min = 48.dp)
                                        .clickable(role = Role.Button) { onSetNodeTarget(node.id, nextTarget) }
                                        .testTag("video.dag_node_target_${node.id}"),
                                ) {
                                    Text(
                                        text = targetText,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
