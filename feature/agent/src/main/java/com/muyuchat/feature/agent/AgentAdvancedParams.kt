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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.LlamaAdvancedParams
import kotlin.math.roundToInt
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaTextField

@Composable
internal fun AdvancedParamsCard(
    params: GenerationParams,
    onParamsChange: (GenerationParams) -> Unit
) {
    // Resolved here in the composable scope: the `Text(if (expanded) ...)` toggle and the
    // McaTextField `label` / `supportingText` slots are lambdas, which is not a place to call
    // `stringResource`.
    val cardTitle = stringResource(R.string.agent_advanced_params_title)
    val cardDescription = stringResource(R.string.agent_advanced_params_description)
    val collapseLabel = stringResource(R.string.agent_advanced_params_toggle_collapse)
    val expandLabel = stringResource(R.string.agent_advanced_params_toggle_expand)
    val executionSummary = stringResource(
        R.string.agent_advanced_params_execution_summary,
        params.nCtx,
        params.nThreads,
        params.chatTemplateMode
    )
    val generationSummary = stringResource(
        R.string.agent_advanced_params_generation_summary,
        params.nPredict,
        "%.2f".format(params.temperature),
        "%.2f".format(params.topP)
    )

    var expanded by rememberSaveable { mutableStateOf(false) }
    val advancedResult = remember(params.advancedJson) {
        LlamaAdvancedParams.parse(params.advancedJson)
    }
    val advanced = advancedResult.params
    AgentSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(cardTitle, fontWeight = FontWeight.Bold)
                    Text(
                        cardDescription,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                McaButton(style = McaButtonStyle.Text, onClick = { expanded = !expanded }) {
                    Text(if (expanded) collapseLabel else expandLabel)
                    Icon(
                        if (expanded) McaIcons.ExpandLess else McaIcons.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(McaIconSize.S)
                    )
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    executionSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    generationSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!expanded) return@Column

            // The card body below is one composable scope; resolving the copy once here keeps every
            // structured control and section heading free of `stringResource` inside lambdas.
            val modelExecutionTitle = stringResource(R.string.agent_advanced_params_model_execution_title)
            val modelExecutionDescription =
                stringResource(R.string.agent_advanced_params_model_execution_description)
            val loadTitle = stringResource(R.string.agent_advanced_params_load_title)
            val loadDescription = stringResource(R.string.agent_advanced_params_load_description)
            val llamaOnlyNote = stringResource(R.string.agent_advanced_params_llama_only_note)
            val advancedJsonInvalid = stringResource(R.string.agent_advanced_params_advanced_json_invalid)
            val nBatchTitle = stringResource(R.string.agent_advanced_params_n_batch_title)
            val nUbatchTitle = stringResource(R.string.agent_advanced_params_n_ubatch_title)
            val speculativeDecodingTitle = stringResource(R.string.agent_advanced_params_spec_type_title)
            val specDraftMaxTitle = stringResource(R.string.agent_advanced_params_spec_draft_max_title)
            val nParallelTitle = stringResource(R.string.agent_advanced_params_n_parallel_title)
            val nParallelNote = stringResource(R.string.agent_advanced_params_n_parallel_note)
            val nGpuLayersTitle = stringResource(R.string.agent_advanced_params_n_gpu_layers_title)
            val gpuLayersAuto = stringResource(R.string.agent_advanced_params_gpu_layers_auto)
            val gpuLayersAll = stringResource(R.string.agent_advanced_params_gpu_layers_all)
            val mainGpuTitle = stringResource(R.string.agent_advanced_params_main_gpu_title)
            val splitModeTitle = stringResource(R.string.agent_advanced_params_split_mode_title)
            val nCpuMoeTitle = stringResource(R.string.agent_advanced_params_n_cpu_moe_title)
            val gpuMoeNote = stringResource(R.string.agent_advanced_params_gpu_moe_note)
            val perfTitle = stringResource(R.string.agent_advanced_params_perf_title)
            val mmapTitle = stringResource(R.string.agent_advanced_params_mmap_title)
            val mlockTitle = stringResource(R.string.agent_advanced_params_mlock_title)
            val hotExecutionTitle = stringResource(R.string.agent_advanced_params_hot_execution_title)
            val hotExecutionDescription =
                stringResource(R.string.agent_advanced_params_hot_execution_description)
            val nThreadsTitle = stringResource(R.string.agent_advanced_params_n_threads_title)
            val nThreadsBatchTitle = stringResource(R.string.agent_advanced_params_n_threads_batch_title)
            val cacheReuseTitle = stringResource(R.string.agent_advanced_params_cache_reuse_title)
            val templateGateTitle = stringResource(R.string.agent_advanced_params_template_gate_title)
            val templateGateDescription =
                stringResource(R.string.agent_advanced_params_template_gate_description)
            val chatTemplateModeLabel = stringResource(R.string.agent_advanced_params_chat_template_mode_label)
            val useJinjaTitle = stringResource(R.string.agent_advanced_params_use_jinja_title)
            val cacheReuseNote = stringResource(R.string.agent_advanced_params_cache_reuse_note)
            val advancedJsonLabel = stringResource(R.string.agent_advanced_params_advanced_json_label)
            val advancedJsonSupporting = stringResource(R.string.agent_advanced_params_advanced_json_supporting)
            val assistantParamsTitle = stringResource(R.string.agent_advanced_params_assistant_params_title)
            val assistantParamsDescription =
                stringResource(R.string.agent_advanced_params_assistant_params_description)
            val nPredictTitle = stringResource(R.string.agent_advanced_params_n_predict_title)
            val temperatureTitle = stringResource(R.string.agent_advanced_params_temperature_title)
            val topPTitle = stringResource(R.string.agent_advanced_params_top_p_title)
            val topKTitle = stringResource(R.string.agent_advanced_params_top_k_title)
            val minPTitle = stringResource(R.string.agent_advanced_params_min_p_title)
            val repeatPenaltyTitle = stringResource(R.string.agent_advanced_params_repeat_penalty_title)
            val presencePenaltyTitle = stringResource(R.string.agent_advanced_params_presence_penalty_title)
            val frequencyPenaltyTitle = stringResource(R.string.agent_advanced_params_frequency_penalty_title)

            ParameterLayerTitle(
                title = modelExecutionTitle,
                description = modelExecutionDescription
            )
            ParameterSubsectionTitle(
                title = loadTitle,
                description = loadDescription
            )
            ContextLengthEditor(params.nCtx) {
                onParamsChange(params.copy(nCtx = it))
            }
            Text(
                llamaOnlyNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (advanced == null) {
                Text(
                    advancedJsonInvalid,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else {
                val updateAdvanced: (LlamaAdvancedParams) -> Unit = { updated ->
                    onParamsChange(params.copy(advancedJson = updated.toJsonString()))
                }
                AdvancedChoiceChips(
                    title = nBatchTitle,
                    selected = (advanced.nBatch ?: 512).toString(),
                    choices = listOf("256", "512", "1024", "2048")
                ) { raw ->
                    val batch = raw.toInt()
                    val currentUbatch = advanced.nUbatch ?: 256
                    updateAdvanced(
                        advanced.copy(
                            nBatch = batch,
                            nUbatch = currentUbatch.coerceAtMost(batch)
                        )
                    )
                }
                val effectiveBatch = advanced.nBatch ?: 512
                AdvancedChoiceChips(
                    title = nUbatchTitle,
                    selected = (advanced.nUbatch ?: 256).toString(),
                    choices = listOf(32, 64, 128, 256, 512, 1024, 2048)
                        .filter { it <= effectiveBatch && effectiveBatch % it == 0 }
                        .map(Int::toString)
                ) { raw -> updateAdvanced(advanced.copy(nUbatch = raw.toInt())) }
                AdvancedChoiceChips(
                    title = "K Cache",
                    selected = advanced.cacheTypeK ?: "f16",
                    choices = listOf("f16", "q8_0", "q4_0")
                ) { updateAdvanced(advanced.copy(cacheTypeK = it)) }
                AdvancedChoiceChips(
                    title = "V Cache",
                    selected = advanced.cacheTypeV ?: "f16",
                    choices = listOf("f16", "q8_0", "q4_0")
                ) { updateAdvanced(advanced.copy(cacheTypeV = it)) }
                AdvancedChoiceChips(
                    title = "Flash Attention",
                    selected = advanced.flashAttn ?: "auto",
                    choices = listOf("auto", "on", "off")
                ) { updateAdvanced(advanced.copy(flashAttn = it)) }
                AdvancedChoiceChips(
                    title = speculativeDecodingTitle,
                    selected = advanced.specType ?: "none",
                    choices = listOf("none", "draft-mtp")
                ) { updateAdvanced(advanced.copy(specType = it)) }
                if (advanced.specType == "draft-mtp") {
                    CompactIntSlider(
                        specDraftMaxTitle,
                        advanced.specDraftNMax ?: 2,
                        0f..8f
                    ) { updateAdvanced(advanced.copy(specDraftNMax = it)) }
                }
                AdvancedChoiceChips(
                    title = nParallelTitle,
                    selected = (advanced.nParallel ?: 1).toString(),
                    choices = listOf("1")
                ) { updateAdvanced(advanced.copy(nParallel = it.toInt())) }
                Text(
                    nParallelNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AdvancedChoiceChips(
                    title = nGpuLayersTitle,
                    selected = (advanced.nGpuLayers ?: 0).toString(),
                    choices = listOf("0", "-1", "-2", "999"),
                    labels = mapOf("0" to "CPU", "-1" to gpuLayersAuto, "-2" to gpuLayersAll, "999" to "999")
                ) { updateAdvanced(advanced.copy(nGpuLayers = it.toInt())) }
                CompactIntSlider(
                    mainGpuTitle,
                    advanced.mainGpu ?: 0,
                    0f..3f
                ) { updateAdvanced(advanced.copy(mainGpu = it)) }
                AdvancedChoiceChips(
                    title = splitModeTitle,
                    selected = advanced.splitMode ?: "none",
                    choices = listOf("none", "layer", "row", "tensor")
                ) { updateAdvanced(advanced.copy(splitMode = it)) }
                CompactIntSlider(
                    nCpuMoeTitle,
                    advanced.nCpuMoe ?: 0,
                    0f..64f
                ) { updateAdvanced(advanced.copy(nCpuMoe = it)) }
                Text(
                    gpuMoeNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AdvancedBooleanChips(perfTitle, advanced.perf ?: true) {
                    updateAdvanced(advanced.copy(perf = it))
                }
                AdvancedBooleanChips(mmapTitle, advanced.mmap ?: true) {
                    updateAdvanced(advanced.copy(mmap = it))
                }
                AdvancedBooleanChips(mlockTitle, advanced.mlock ?: false) {
                    updateAdvanced(advanced.copy(mlock = it))
                }
            }

            ParameterSubsectionTitle(
                title = hotExecutionTitle,
                description = hotExecutionDescription
            )
            CompactIntSlider(nThreadsTitle, params.nThreads, 1f..16f) {
                onParamsChange(params.copy(nThreads = it))
            }
            if (advanced != null) {
                val updateAdvanced: (LlamaAdvancedParams) -> Unit = { updated ->
                    onParamsChange(params.copy(advancedJson = updated.toJsonString()))
                }
                CompactIntSlider(
                    nThreadsBatchTitle,
                    advanced.nThreadsBatch ?: params.nThreads,
                    1f..16f
                ) { updateAdvanced(advanced.copy(nThreadsBatch = it)) }
                AdvancedChoiceChips(
                    title = cacheReuseTitle,
                    selected = (advanced.cacheReuse ?: 0).toString(),
                    choices = listOf("0", "128", "256", "512")
                ) { updateAdvanced(advanced.copy(cacheReuse = it.toInt())) }
            }

            ParameterSubsectionTitle(
                title = templateGateTitle,
                description = templateGateDescription
            )
            McaTextField(
                value = params.chatTemplateMode,
                onValueChange = { onParamsChange(params.copy(chatTemplateMode = it.ifBlank { "auto" })) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text(chatTemplateModeLabel) }
            )
            if (advanced != null) {
                val updateAdvanced: (LlamaAdvancedParams) -> Unit = { updated ->
                    onParamsChange(params.copy(advancedJson = updated.toJsonString()))
                }
                AdvancedBooleanChips(useJinjaTitle, advanced.useJinja ?: true) {
                    updateAdvanced(advanced.copy(useJinja = it))
                }
            }
            Text(
                cacheReuseNote,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (advancedResult.issues.isNotEmpty()) {
                advancedResult.errorMessages.forEach { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            McaTextField(
                value = params.advancedJson,
                onValueChange = { onParamsChange(params.copy(advancedJson = it.ifBlank { "{}" })) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                label = { Text(advancedJsonLabel) },
                supportingText = { Text(advancedJsonSupporting) }
            )

            ParameterLayerTitle(
                title = assistantParamsTitle,
                description = assistantParamsDescription
            )
            CompactIntSlider(nPredictTitle, params.nPredict, 128f..65536f) {
                onParamsChange(params.copy(nPredict = it))
            }
            CompactFloatSlider(temperatureTitle, params.temperature, 0f..2f) {
                onParamsChange(params.copy(temperature = it))
            }
            CompactFloatSlider(topPTitle, params.topP, 0.1f..1f) {
                onParamsChange(params.copy(topP = it))
            }
            CompactIntSlider(topKTitle, params.topK, 0f..200f) {
                onParamsChange(params.copy(topK = it))
            }
            CompactFloatSlider(minPTitle, params.minP, 0f..1f) {
                onParamsChange(params.copy(minP = it))
            }
            CompactFloatSlider(repeatPenaltyTitle, params.repeatPenalty, 1.0f..1.3f) {
                onParamsChange(params.copy(repeatPenalty = it))
            }
            CompactFloatSlider(presencePenaltyTitle, params.presencePenalty, -2f..2f) {
                onParamsChange(params.copy(presencePenalty = it))
            }
            CompactFloatSlider(frequencyPenaltyTitle, params.frequencyPenalty, -2f..2f) {
                onParamsChange(params.copy(frequencyPenalty = it))
            }
        }
    }
}

@Composable
private fun ParameterLayerTitle(title: String, description: String) {
    Column(
        modifier = Modifier.padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ParameterSubsectionTitle(title: String, description: String) {
    Column(
        modifier = Modifier.padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
        Text(
            description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun AdvancedChoiceChips(
    title: String,
    selected: String,
    choices: List<String>,
    labels: Map<String, String> = emptyMap(),
    onSelected: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        choices.chunked(4).forEach { rowChoices ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                rowChoices.forEach { choice ->
                    McaChip(
                        selected = selected == choice,
                        onClick = { onSelected(choice) },
                        label = { Text(labels[choice] ?: choice) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AdvancedBooleanChips(
    title: String,
    value: Boolean,
    onValue: (Boolean) -> Unit
) {
    val onLabel = stringResource(R.string.agent_advanced_params_boolean_on)
    val offLabel = stringResource(R.string.agent_advanced_params_boolean_off)
    AdvancedChoiceChips(
        title = title,
        selected = if (value) "on" else "off",
        choices = listOf("on", "off"),
        labels = mapOf("on" to onLabel, "off" to offLabel)
    ) { onValue(it == "on") }
}

@Composable
private fun CompactIntSlider(
    title: String,
    value: Int,
    range: ClosedFloatingPointRange<Float>,
    onValue: (Int) -> Unit
) {
    val label = stringResource(R.string.agent_advanced_params_int_slider_label, title, value)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        McaSlider(
            value = value.toFloat().coerceIn(range.start, range.endInclusive),
            onValueChange = { onValue(it.toInt()) },
            valueRange = range
        )
    }
}

@Composable
private fun ContextLengthEditor(
    value: Int,
    onValue: (Int) -> Unit
) {
    val contextLengthLabel = stringResource(R.string.agent_advanced_params_context_length_label)
    val contextLengthSupporting = stringResource(R.string.agent_advanced_params_context_length_supporting)
    val shortcutHint = stringResource(R.string.agent_advanced_params_context_shortcut_hint)
    // Depends on `value`, so it is derived per recomposition rather than remembered.
    val shortcutValueText = stringResource(
        R.string.agent_advanced_params_context_shortcut_line,
        contextLengthShortcutValue(nearestContextLengthShortcutStep(value))
    )

    var exactText by remember { mutableStateOf(value.toString()) }
    val validation = validateContextLengthInput(exactText)

    LaunchedEffect(value) {
        if (validation.value != value) exactText = value.toString()
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        McaTextField(
            value = exactText,
            onValueChange = { input ->
                exactText = input
                validateContextLengthInput(input).value?.let { parsed ->
                    if (parsed != value) onValue(parsed)
                }
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            isError = validation.error != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            label = { Text(contextLengthLabel) },
            supportingText = {
                Text(
                    validation.error
                        ?: contextLengthSupporting
                )
            }
        )
        Text(
            shortcutValueText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        McaSlider(
            value = nearestContextLengthShortcutStep(value).toFloat(),
            onValueChange = { position ->
                val shortcut = contextLengthShortcutValue(position.roundToInt())
                exactText = shortcut.toString()
                if (shortcut != value) onValue(shortcut)
            },
            valueRange = 0f..(CONTEXT_SHORTCUT_STEP_COUNT - 1).toFloat(),
            steps = CONTEXT_SHORTCUT_STEP_COUNT - 2
        )
        Text(
            shortcutHint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CompactFloatSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValue: (Float) -> Unit
) {
    val label = stringResource(
        R.string.agent_advanced_params_float_slider_label,
        title,
        "%.2f".format(value)
    )
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
        McaSlider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValue,
            valueRange = range
        )
    }
}
