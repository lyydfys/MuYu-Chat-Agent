package com.muyuchat.feature.modelhub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaTextField
import java.util.Locale

@Immutable
data class SafeTensorsLoraUiEntry(
    val uri: String,
    val name: String,
    val strength: Float = 0.8f
)

@Immutable
data class SafeTensorsConverterUiState(
    val converting: Boolean = false,
    val progressFraction: Float? = null,
    val progressDetail: String = "",
    val baseCheckpointName: String = "",
    val baseCheckpointUri: String? = null,
    val loraCheckpointName: String = "",
    val loraCheckpointUri: String? = null,
    val selectedLoras: List<SafeTensorsLoraUiEntry> = emptyList(),
    val templateBundlePath: String = "",
    val statusMessage: String? = null,
    val statusIsError: Boolean = false,
    val missingTemplateDetected: Boolean = false
)

class ModelHubSafeTensorsConverterPort(
    val state: SafeTensorsConverterUiState,
    val onPickBaseCheckpoint: () -> Unit,
    val onPickLoraCheckpoint: () -> Unit,
    val onClearLoraCheckpoint: () -> Unit,
    val onLoraStrengthChange: (index: Int, strength: Float) -> Unit = { _, _ -> },
    val onRemoveLoraAt: (index: Int) -> Unit = {},
    val onStartConversion: (
        bundleName: String,
        loraStrength: Float,
        fp16: Boolean,
        clipSkip: Int,
        quantBits: Int,
        templatePath: String
    ) -> Unit,
    val onCancelConversion: () -> Unit,
    val onImportDirectSdNative: (() -> Unit)? = null
)

val LocalModelHubSafeTensorsConverter =
    staticCompositionLocalOf<ModelHubSafeTensorsConverterPort?> { null }

@Composable
internal fun SafeTensorsConverterSection(
    port: ModelHubSafeTensorsConverterPort,
    modifier: Modifier = Modifier
) {
    val state = port.state
    var bundleName by rememberSaveable { mutableStateOf("") }
    var clipSkip by rememberSaveable { mutableIntStateOf(1) }
    var quantBits by rememberSaveable { mutableIntStateOf(8) }
    var templatePath by rememberSaveable(state.templateBundlePath) { mutableStateOf(state.templateBundlePath) }
    val loras = state.selectedLoras.ifEmpty {
        state.loraCheckpointUri?.let {
            listOf(SafeTensorsLoraUiEntry(it, state.loraCheckpointName.ifBlank { "LoRA" }, 0.8f))
        }.orEmpty()
    }

    CardBox(modifier = modifier) {
        Text(
            text = stringResource(R.string.modelhub_safetensors_converter_title),
            fontWeight = FontWeight.Bold
        )
        Text(
            text = stringResource(R.string.modelhub_safetensors_converter_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        McaTextField(
            value = bundleName,
            onValueChange = { bundleName = it },
            label = { Text(stringResource(R.string.modelhub_safetensors_bundle_name_label)) },
            placeholder = { Text(stringResource(R.string.modelhub_safetensors_bundle_name_placeholder)) },
            singleLine = true,
            enabled = !state.converting,
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = port.onPickBaseCheckpoint,
                enabled = !state.converting,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = state.baseCheckpointName.ifBlank {
                        stringResource(R.string.modelhub_safetensors_pick_base)
                    },
                    maxLines = 1
                )
            }
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = port.onPickLoraCheckpoint,
                enabled = !state.converting,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = stringResource(R.string.modelhub_safetensors_pick_lora_optional),
                    maxLines = 1
                )
            }
        }
        loras.forEachIndexed { index, lora ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${lora.name} · ${
                            stringResource(
                                R.string.modelhub_safetensors_lora_strength,
                                String.format(Locale.US, "%.2f", lora.strength)
                            )
                        }",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = { port.onRemoveLoraAt(index) },
                        enabled = !state.converting
                    ) {
                        Text(stringResource(R.string.modelhub_safetensors_remove_lora))
                    }
                }
                Slider(
                    value = lora.strength,
                    onValueChange = { port.onLoraStrengthChange(index, it) },
                    valueRange = 0.0f..2.0f,
                    enabled = !state.converting
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = quantBits == 8,
                onClick = { if (!state.converting) quantBits = 8 },
                label = { Text(stringResource(R.string.modelhub_safetensors_quant_int8)) }
            )
            FilterChip(
                selected = quantBits == 16,
                onClick = { if (!state.converting) quantBits = 16 },
                label = { Text(stringResource(R.string.modelhub_safetensors_quant_fp16)) }
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = clipSkip == 1,
                onClick = { if (!state.converting) clipSkip = 1 },
                label = { Text(stringResource(R.string.modelhub_safetensors_clip_skip_1)) }
            )
            FilterChip(
                selected = clipSkip == 2,
                onClick = { if (!state.converting) clipSkip = 2 },
                label = { Text(stringResource(R.string.modelhub_safetensors_clip_skip_2)) }
            )
        }
        McaTextField(
            value = templatePath,
            onValueChange = { templatePath = it },
            label = { Text(stringResource(R.string.modelhub_safetensors_template_dir_label)) },
            placeholder = { Text(stringResource(R.string.modelhub_safetensors_template_dir_placeholder)) },
            singleLine = true,
            enabled = !state.converting,
            modifier = Modifier.fillMaxWidth()
        )
        if (state.converting) {
            Spacer(Modifier.height(2.dp))
            val fraction = state.progressFraction
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.progressDetail.isNotBlank()) {
                Text(
                    text = state.progressDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        state.statusMessage?.takeIf { it.isNotBlank() }?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.statusIsError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        if (state.missingTemplateDetected && state.baseCheckpointUri != null && port.onImportDirectSdNative != null) {
            McaButton(
                style = McaButtonStyle.Outlined,
                onClick = port.onImportDirectSdNative,
                enabled = !state.converting,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.modelhub_safetensors_import_sdnative))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            McaButton(
                style = McaButtonStyle.Primary,
                onClick = {
                    val effectiveName = bundleName.trim().ifBlank {
                        state.baseCheckpointName.substringBeforeLast('.', state.baseCheckpointName)
                            .ifBlank { "Converted MNN Bundle" }
                    }
                    port.onStartConversion(
                        effectiveName,
                        loras.firstOrNull()?.strength ?: 0.8f,
                        quantBits == 16,
                        clipSkip,
                        quantBits,
                        templatePath.trim()
                    )
                },
                enabled = !state.converting && state.baseCheckpointUri != null,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.modelhub_safetensors_action_convert))
            }
            if (state.converting) {
                Spacer(Modifier.width(4.dp))
                McaButton(
                    style = McaButtonStyle.Outlined,
                    onClick = port.onCancelConversion,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(stringResource(R.string.modelhub_safetensors_action_cancel))
                }
            }
        }
    }
}
